package org.metricshub.engine.strategy.detection;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2025 MetricsHub
 * ჻჻჻჻჻჻
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 * ╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱
 */

import static org.metricshub.engine.common.helpers.MetricsHubConstants.THREAD_TIMEOUT;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * The {@code AutomaticDetection} class represents a strategy for automatically detecting connectors based on predefined criteria.
 * It extends the {@link AbstractConnectorProcessor} class and implements the connector detection logic.
 *
 * <p>
 * The automatic detection process involves filtering connectors based on various criteria such as device kind,
 * accepted sources, and exclusion tags. The results of the detection are stored in {@link ConnectorTestResult} objects.
 * </p>
 *
 * <p>
 * The detection process includes device kind filtering and accepted sources filtering.
 * It also checks if auto-detection is disabled for connectors.
 * </p>
 */
@Slf4j
@NoArgsConstructor
public class AutomaticDetection extends AbstractConnectorProcessor {

	/**
	 * The criteria results of the candidates tested by the last {@link #run()}, the ones it does not keep included. A
	 * deferred last resort connector is not tested when another connector reports its monitor types.
	 */
	@Getter
	private List<ConnectorTestResult> candidateResults = List.of();

	/**
	 * Whether every candidate the last {@link #run()} had to test has its result: not when the threads pool lost some (its
	 * timeout, a failure), nor when the timeout left no time for the needed last resort connectors
	 */
	@Getter
	private boolean complete = true;

	/**
	 * The connectors that the matching connectors of the last {@link #run()} supersede, in lower case. A last resort
	 * connector that a regular connector replaces supersedes nothing.
	 */
	@Getter
	private Set<String> supersededConnectorIds = Set.of();

	/**
	 * Constructs a new {@code AutomaticDetection} instance using the provided telemetry manager and clients executor.
	 *
	 * @param telemetryManager The telemetry manager responsible for managing telemetry-related operations.
	 * @param clientsExecutor  The executor for managing clients used in the strategy.
	 * @param connectorIds     The set of connector identifiers that represent the connectors involved in the automatic detection.
	 * @param extensionManager The extension manager where all the required extensions are handled.
	 */
	public AutomaticDetection(
		@NonNull final TelemetryManager telemetryManager,
		@NonNull final ClientsExecutor clientsExecutor,
		@NonNull final Set<String> connectorIds,
		@NonNull final ExtensionManager extensionManager
	) {
		super(telemetryManager, clientsExecutor, connectorIds, extensionManager, false);
	}

	@Override
	public List<ConnectorTestResult> run() {
		final HostConfiguration hostConfiguration = telemetryManager.getHostConfiguration();
		if (hostConfiguration == null) {
			log.error("Empty host configuration, aborting detection job.");
			return Collections.emptyList();
		}

		final String hostname = hostConfiguration.getHostname();
		log.debug("Hostname {} - Start automatic detection.", hostname);

		final ConnectorStore telemetryManagerConnectorStore = telemetryManager.getConnectorStore();
		if (telemetryManagerConnectorStore == null) {
			log.error("Hostname {} - No connectorStore found. Stopping detection operation.", hostname);
			return Collections.emptyList();
		}

		final Map<String, Connector> connectorStore = telemetryManagerConnectorStore.getStore();
		if (connectorStore == null) {
			log.error("Hostname {} - No connectorStore found. Stopping detection operation.", hostname);
			return Collections.emptyList();
		}

		// The declared type, or the types the host may be
		final Set<DeviceKind> hostTypes = hostConfiguration.getHostTypes();

		final boolean isLocalhost = telemetryManager.getHostProperties().isLocalhost();
		final Set<Class<? extends Source>> acceptedSources = hostConfiguration.determineAcceptedSources(
			isLocalhost,
			extensionManager
		);

		// executeLocally runs a utility on the agent's machine to reach another host, often with the credentials in its
		// arguments. Never for localhost. Without a declared type, a host may be of many types, and the utilities of
		// other products would get its ssh password: only localCommand accepts commands on the agent's machine then
		final boolean acceptsExecuteLocally = !isLocalhost &&
			(hostConfiguration.getHostType() != null ||
				hostConfiguration.getConfigurations()
					.values()
					.stream()
					.anyMatch(configuration -> configuration.isCorrespondingProtocol("localcommand")));

		if (connectorStore.isEmpty()) {
			log.error("Hostname {} - No connector to detect. Stopping detection operation.", hostname);
			return new ArrayList<>();
		}

		final List<Connector> connectors = connectorStore.entrySet()
			.stream()
			.filter(connectorEntry -> connectorIds.contains(connectorEntry.getKey()))
			.filter(connectorEntry -> connectorEntry.getValue().getConnectorIdentity().getDetection() != null)
			// No Auto Detection and executeLocally Filtering, except for a connector that the user named
			.filter(
				connectorEntry -> isNamed(hostConfiguration, connectorEntry.getKey()) ||
					(!connectorEntry.getValue().getConnectorIdentity().getDetection().isDisableAutoDetection() &&
						(acceptsExecuteLocally || !executesLocally(connectorEntry.getValue())))
			)
			.map(Entry::getValue)
			// DeviceKind Filtering
			.filter(
				connector -> connector.getConnectorIdentity()
					.getDetection()
					.getAppliesTo()
					.stream()
					.anyMatch(hostTypes::contains)
			)
			// Accepted Sources Filtering
			.filter(connector -> hasMatchingSourceTypeInAcceptedSources(connector.getSourceTypes(), acceptedSources))
			// The commands of localhost run on the system itself, not in the shell of its management card
			.filter(
				connector -> !isLocalhost ||
					!connector.getSourceTypes().contains(CommandLineSource.class) ||
					Set.of(DeviceKind.OOB).equals(hostTypes) ||
					connector.getConnectorIdentity()
						.getDetection()
						.getAppliesTo()
						.stream()
						.anyMatch(type -> type != DeviceKind.OOB && hostTypes.contains(type))
			)
			.collect(Collectors.toList()); //NOSONAR

		// A last resort connector that supersedes nothing changes nothing when another connector reports its monitor type:
		// it is tested last, and only when it may be kept
		final List<Connector> regularConnectors = connectors.stream()
			.filter(connector -> !isDeferredLastResort(connector))
			.toList();
		final List<Connector> deferredConnectors = connectors.stream()
			.filter(AutomaticDetection::isDeferredLastResort)
			.toList();

		final long start = System.nanoTime();
		final List<ConnectorTestResult> candidates = new ArrayList<>(
			runAllConnectorsDetectionCriteria(regularConnectors.stream(), hostConfiguration).toList()
		);
		boolean allResults = candidates.size() == regularConnectors.size();

		// Keep Only Success Connectors
		final List<ConnectorTestResult> matchingConnectorTestResults = new ArrayList<>(
			candidates.stream().filter(ConnectorTestResult::isSuccess).toList()
		);

		// Filter Superseded connectors
		final List<ConnectorTestResult> connectorTestResults = removeSuperseded(matchingConnectorTestResults, hostname);
		final Set<String> supersedes = supersedesOf(matchingConnectorTestResults);
		supersededConnectorIds = Set.copyOf(supersedes);

		// The deferred last resort connectors whose monitor types no regular connector reports
		final List<Connector> neededLastResortConnectors = deferredConnectors.stream()
			.filter(connector -> !supersedes.contains(connector.getConnectorIdentity().getCompiledFilename().toLowerCase()))
			.filter(
				connector -> connectorTestResults.stream()
					.map(ConnectorTestResult::getConnector)
					.filter(regular -> !isLastResort(regular))
					.noneMatch(regular -> replaces(regular, connector))
			)
			.toList();
		if (neededLastResortConnectors.size() < deferredConnectors.size()) {
			log.debug(
				"Hostname {} - {} last resort connector(s) not tested: other connectors report their monitors.",
				hostname,
				deferredConnectors.size() - neededLastResortConnectors.size()
			);
		}
		// The connectors run simultaneously share one timeout: the last resort ones get what the others left
		final long remainingMillis = TimeUnit.SECONDS.toMillis(THREAD_TIMEOUT) -
			TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
		if (!neededLastResortConnectors.isEmpty() && (hostConfiguration.isSequential() || remainingMillis > 0)) {
			final List<ConnectorTestResult> lastResortResults = runAllConnectorsDetectionCriteria(
				neededLastResortConnectors.stream(),
				hostConfiguration,
				remainingMillis
			).toList();
			candidates.addAll(lastResortResults);
			allResults &= lastResortResults.size() == neededLastResortConnectors.size();
			lastResortResults.stream().filter(ConnectorTestResult::isSuccess).forEach(connectorTestResults::add);
			// The last resort filter keeps the first of several last resort connectors of a type: the order of the store
			connectorTestResults.sort(Comparator.comparingInt(result -> connectors.indexOf(result.getConnector())));
		} else if (!neededLastResortConnectors.isEmpty()) {
			log.warn(
				"Hostname {} - The detection took the whole timeout: {} last resort connector(s) not tested.",
				hostname,
				neededLastResortConnectors.size()
			);
			allResults = false;
		}
		// A last resort connector not tested because another connector reports its monitor type is not a lost result
		candidateResults = List.copyOf(candidates);
		complete = allResults;

		// Filter onLastResort Connectors
		filterLastResortConnectors(connectorTestResults, hostname);

		return connectorTestResults;
	}

	/**
	 * Whether the configuration of the host names the connector: in its connectors, not through a category, or as an
	 * additional connector.
	 *
	 * @param hostConfiguration The configuration of the host.
	 * @param connectorId       The identifier of the connector.
	 * @return <code>true</code> when the user asked for this very connector
	 */
	private static boolean isNamed(final HostConfiguration hostConfiguration, final String connectorId) {
		final Set<String> directives = hostConfiguration.getConnectors();
		return (hostConfiguration.getAdditionalConnectors().containsKey(connectorId) ||
			(directives != null && directives.stream().anyMatch(connectorId::equalsIgnoreCase)));
	}

	/**
	 * Whether a criterion of the connector runs a utility on the agent's machine to reach the host.
	 *
	 * @param connector The connector, with a detection.
	 * @return <code>true</code> when at least one command line criterion has <code>executeLocally: true</code>
	 */
	private static boolean executesLocally(final Connector connector) {
		final List<Criterion> criteria = connector.getConnectorIdentity().getDetection().getCriteria();
		return (criteria != null &&
			criteria.stream()
				.anyMatch(
					criterion -> criterion instanceof CommandLineCriterion command &&
						Boolean.TRUE.equals(command.getExecuteLocally())
				));
	}

	/**
	 * A last resort connector that supersedes no connector: whether it matches or not changes nothing when another
	 * connector reports its monitor type, so it is tested only when none does.
	 *
	 * @param connector The connector.
	 * @return <code>true</code> when the connector is a last resort that supersedes nothing
	 */
	private static boolean isDeferredLastResort(final Connector connector) {
		return isLastResort(connector) && connector.getConnectorIdentity().getDetection().getSupersedes().isEmpty();
	}

	/**
	 * The matching connectors that no matching connector supersedes. A last resort connector that one of them replaces
	 * (it discovers one of its last resort monitor types) is removed from the matching connectors first, and supersedes
	 * nothing: when a tape library connector reports the enclosure, MIB2Switch is left out, and MIB2, which it
	 * supersedes, reports the ports.
	 *
	 * @param matchingConnectorTestResults The connectors that match the host. The replaced last resort connectors are
	 *                                     removed from it.
	 * @param hostname                     The name of the host currently discovered
	 * @return the connectors that are not superseded, in the order of the matching connectors
	 */
	private List<ConnectorTestResult> removeSuperseded(
		final List<ConnectorTestResult> matchingConnectorTestResults,
		final String hostname
	) {
		while (true) {
			final Set<String> supersedes = supersedesOf(matchingConnectorTestResults);
			final List<ConnectorTestResult> remaining = matchingConnectorTestResults.stream()
				.filter(result -> !supersedes.contains(result.getConnector().getCompiledFilename().toLowerCase()))
				.collect(Collectors.toList());
			final List<Connector> regular = remaining.stream()
				.map(ConnectorTestResult::getConnector)
				.filter(connector -> !isLastResort(connector))
				.toList();

			// A connector a replaced one superseded may replace other last resort connectors: until nothing changes
			final List<ConnectorTestResult> replaced = matchingConnectorTestResults.stream()
				.filter(result -> isLastResort(result.getConnector()))
				.filter(result -> {
					final Optional<Connector> replacing = regular.stream()
						.filter(connector -> replaces(connector, result.getConnector()))
						.findFirst();
					replacing.ifPresent(connector -> logReplaced(hostname, result.getConnector(), connector));
					return replacing.isPresent();
				})
				.toList();
			if (replaced.isEmpty()) {
				return remaining;
			}
			matchingConnectorTestResults.removeAll(replaced);
		}
	}

	/**
	 * The connectors that the given connectors supersede, in lower case.
	 *
	 * @param connectorTestResults The connectors that match the host
	 * @return the lower-case identifiers of the superseded connectors
	 */
	private Set<String> supersedesOf(final List<ConnectorTestResult> connectorTestResults) {
		final Set<String> supersedes = new HashSet<>();
		connectorTestResults.forEach(connectorTestResult -> updateSupersedes(supersedes, connectorTestResult));
		return supersedes;
	}

	/**
	 * A connector that fails a criterion does not match: its next criteria, and the credentials they may carry, are not
	 * sent, which spares the host the requests of the connectors of other products.
	 */
	@Override
	protected boolean stopsAtFirstFailedCriterion() {
		return true;
	}

	/**
	 * Checks if there is a matching connector source type in the set of accepted sources.
	 *
	 * @param connectorSourceTypes The set of source types associated with the connector.
	 * @param acceptedSources      The set of accepted sources to check for matching source types.
	 * @return True if there is a matching connector source type in the accepted sources, false otherwise.
	 */
	private boolean hasMatchingSourceTypeInAcceptedSources(
		final Set<Class<? extends Source>> connectorSourceTypes,
		final Set<Class<? extends Source>> acceptedSources
	) {
		return acceptedSources.stream().anyMatch(connectorSourceTypes::contains);
	}
}
