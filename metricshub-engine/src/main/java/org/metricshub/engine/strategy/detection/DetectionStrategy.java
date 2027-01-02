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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.MONITOR_ATTRIBUTE_APPLIES_TO_OS;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.MONITOR_ATTRIBUTE_ID;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.MONITOR_ATTRIBUTE_NAME;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.MONITOR_ATTRIBUTE_PARENT_ID;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.helpers.KnownMonitorType;
import org.metricshub.engine.common.helpers.MetricsHubConstants;
import org.metricshub.engine.common.helpers.ProtocolPropertyReferenceHelper;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.ConnectorIdentity;
import org.metricshub.engine.connector.model.identity.Detection;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.strategy.AbstractStrategy;
import org.metricshub.engine.strategy.collect.ProtocolHealthCheckStrategy;
import org.metricshub.engine.strategy.detection.ConnectorStagingManager.StagedConnectorIdentifiers;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.MonitorFactory;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * The {@code DetectionStrategy} class represents the strategy for detecting and creating monitors based on the configuration and connector detection results.
 * It is responsible for running connector detection, creating monitors for the detected connectors, and updating the status of configured connectors.
 *
 * <p>
 * The class extends {@link AbstractStrategy} and implements the detection and creation logic for monitors based on connector detection results.
 * It uses the TelemetryManager to manage monitors and metrics associated with connectors.
 * </p>
 */
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
@Slf4j
public class DetectionStrategy extends AbstractStrategy {

	/**
	 * Whether the last run ended with every candidate's result and without an interrupt. False while it runs, and after
	 * it was abandoned on timeout: its caller may run it again.
	 */
	@Getter
	@EqualsAndHashCode.Exclude
	private volatile boolean complete;

	/**
	 * Builder for constructing instances of {@code DetectionStrategy}.
	 *
	 * @param telemetryManager The telemetry manager for managing monitors and metrics.
	 * @param strategyTime     The time at which the detection strategy is executed.
	 * @param clientsExecutor  The executor for running connector clients.
	 * @param extensionManager The extension manager where all the required extensions are handled.
	 */
	@Builder
	public DetectionStrategy(
		@NonNull final TelemetryManager telemetryManager,
		@NonNull final Long strategyTime,
		@NonNull final ClientsExecutor clientsExecutor,
		@NonNull final ExtensionManager extensionManager
	) {
		super(telemetryManager, strategyTime, clientsExecutor, extensionManager);
	}

	@Override
	public void run() {
		final HostConfiguration hostConfiguration = telemetryManager.getHostConfiguration();
		final HostProperties hostProperties = telemetryManager.getHostProperties();
		if (hostConfiguration == null) {
			log.error("No host configuration provided. Skip detection.");
			return;
		}

		final String hostname = hostConfiguration.getHostname();
		log.debug("Hostname {} - Start detection strategy.", hostname);

		// Create the host monitor before any connector test, so it exists even when the detection fails or times out:
		// the next strategies and the CLI collect metrics on it. Its labels name the host type known so far
		final DeviceKind knownHostType = hostConfiguration.getEffectiveHostType();
		createEndpointHostMonitor();

		final Map<Class<? extends IConfiguration>, IConfiguration> configurations = hostConfiguration.getConfigurations();
		if (configurations == null || configurations.isEmpty()) {
			log.error(
				"Hostname {} - No protocol configuration provided. Please check the protocol configuration for resource {}.",
				hostname,
				hostname
			);
			return;
		}

		// Detect if we monitor localhost then set the localhost property in the HostProperties instance
		hostProperties.setLocalhost(hostConfiguration.targetsLocalhost());
		warnIgnoredWmiCredentials();

		// Without a declared type, the types the host may be choose the connectors to test
		detectHostTypes();

		// Get the configured connector
		final String configuredConnectorId = hostConfiguration.getConfiguredConnectorId();

		// Initialize a new manager to stage connectors
		final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager(hostname);

		// Stage connector identifiers
		final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
			telemetryManager.getConnectorStore(),
			hostConfiguration.getConnectors(),
			hostConfiguration.getAdditionalConnectors()
		);

		// Initialize the connector test results
		final List<ConnectorTestResult> connectorTestResults = new ArrayList<>();

		// Process forced connectors
		boolean forcedComplete = true;
		if (stagedConnectorIdentifiers.isForcedStaging()) {
			final List<ConnectorTestResult> forcedResults = new ConnectorSelection(
				telemetryManager,
				clientsExecutor,
				stagedConnectorIdentifiers.getForcedConnectorIds(),
				extensionManager,
				true
			).run();
			connectorTestResults.addAll(forcedResults);
			// A forced connector without a result: the timeout of the threads pool
			forcedComplete = forcedResults.size() == stagedConnectorIdentifiers.getForcedConnectorIds().size();
		}

		// Process automatic detection if connectors are staged for automatic detection.
		// If a custom connector has been created then the automatic detection is skipped.
		final Set<String> automaticCandidates = new HashSet<>();
		final List<ConnectorTestResult> automaticDetectionResults = new ArrayList<>();
		final List<ConnectorTestResult> candidateResults = new ArrayList<>();
		final Set<String> supersededCandidates = new HashSet<>();
		boolean candidatesComplete = true;
		if (stagedConnectorIdentifiers.isAutoDetectionStaged() && configuredConnectorId == null) {
			// By the identifiers of the connectors: a directive may name one in another case
			final Map<String, Connector> store = telemetryManager.getConnectorStore().getStore();
			stagedConnectorIdentifiers.getAutoDetectionConnectorIds()
				.stream()
				.map(store::get)
				.filter(Objects::nonNull)
				.map(Connector::getCompiledFilename)
				.forEach(automaticCandidates::add);
			final AutomaticDetection automaticDetection = new AutomaticDetection(
				telemetryManager,
				clientsExecutor,
				stagedConnectorIdentifiers.getAutoDetectionConnectorIds(),
				extensionManager
			);
			automaticDetectionResults.addAll(automaticDetection.run());
			connectorTestResults.addAll(automaticDetectionResults);
			candidateResults.addAll(automaticDetection.getCandidateResults());
			supersededCandidates.addAll(automaticDetection.getSupersededConnectorIds());
			candidatesComplete = automaticDetection.isComplete();
		}
		// A candidate without a result (the timeout of the threads pool, a failure) proves nothing
		final boolean complete = candidatesComplete;
		if (!complete) {
			log.warn(
				"Hostname {} - Automatic detection is incomplete: a candidate without a result keeps its authentication verdict.",
				hostname
			);
		}

		// A detection cut short proves nothing: the connector monitors and their status are left as they are
		if (Thread.currentThread().isInterrupted()) {
			log.warn("Hostname {} - Thread interrupted: the connector monitors are left unchanged.", hostname);
		} else {
			connectorTestResults.forEach(result -> {
				final Detection detection = result.getConnector().getConnectorIdentity().getDetection();
				collectAuthenticationVerdict(result, detection == null ? null : detection.getCriteria());
			});
			// Automatic detection returns only the connectors it keeps. A candidate it drops (its credentials refused, for
			// one) has no verdict, unless an earlier detection established it: its connector monitor stays, and so does
			// its verdict, the one of this detection (0 after a password rotation)
			connectorTestResults.forEach(result -> automaticCandidates.remove(result.getConnector().getCompiledFilename()));
			// A candidate that a matching connector supersedes, detected earlier: the other connector reports its
			// entities, its monitors would report them twice. Its verdict goes below, with its connector monitor
			if (complete) {
				removeSupersededConnectors(supersededCandidates, automaticCandidates);
			}
			final Map<String, ConnectorTestResult> droppedResults = candidateResults.stream()
				.filter(result -> automaticCandidates.contains(result.getConnector().getCompiledFilename()))
				.collect(Collectors.toMap(result -> result.getConnector().getCompiledFilename(), Function.identity()));
			automaticCandidates.forEach(connectorId -> {
				final ConnectorTestResult droppedResult = droppedResults.get(connectorId);
				if (droppedResult != null && hasConnectorMonitor(connectorId)) {
					final Detection detection = droppedResult.getConnector().getConnectorIdentity().getDetection();
					collectAuthenticationVerdict(droppedResult, detection == null ? null : detection.getCriteria());
				} else if (droppedResult != null || complete) {
					removeAuthenticationVerdict(connectorId);
				}
			});

			// The connectors that matched may tell which of the detected types the host is
			narrowHostTypes(automaticDetectionResults);

			// Create monitors
			createConnectorMonitors(connectorTestResults);

			// Create configured connector monitor
			createConfiguredConnectorMonitor(configuredConnectorId);

			// The labels of the host monitor name the type found by this detection
			if (hostConfiguration.getEffectiveHostType() != knownHostType) {
				createEndpointHostMonitor();
			}

			// The host-level 0 of a protocol is only for a host where no connector uses it: one that does tells by its
			// own verdict, or tells nothing about the credentials
			final Set<String> refusedProtocols = credentialsRefusedProtocols(
				candidateResults,
				complete,
				stagedConnectorIdentifiers.getForcedConnectorIds()
			);
			// The host-level 0 of an earlier detection that is not the current verdict: removed now, not at the next
			// protocol check, after the discovery
			hostProperties.getCredentialsRefusedProtocols()
				.stream()
				.filter(protocol -> !refusedProtocols.contains(protocol))
				.forEach(
					protocol -> telemetryManager.getEndpointHostMonitor()
						.getMetrics()
						.remove(
							ProtocolHealthCheckStrategy.UP_METRIC_FORMAT.formatted(
								protocol,
								ProtocolHealthCheckStrategy.AUTHENTICATION
							)
						)
				);
			hostProperties.setCredentialsRefusedProtocols(refusedProtocols);
		}

		// Collect per-host request metrics (completed/timeout by operation type)
		collectRequestMetrics();

		this.complete = complete && forcedComplete && !Thread.currentThread().isInterrupted();
	}

	/**
	 * @param candidateResults   The criteria results of all the candidates of automatic detection, empty when it did
	 *                           not run
	 * @param complete           Whether every candidate has its result: a detection cut short keeps the refusals of
	 *                           the last complete one, unless a candidate accepted the credentials or a connector uses
	 *                           the protocol
	 * @param forcedConnectorIds The connectors forced by the directives of the host
	 * @return the protocols whose credentials a candidate had refused by a criterion that verifies them, while no
	 *         candidate accepted them (a superseded, last-resort or failed one included: it proves they are right),
	 *         and no connector of the host, detected or forced, uses the protocol
	 */
	private Set<String> credentialsRefusedProtocols(
		final List<ConnectorTestResult> candidateResults,
		final boolean complete,
		final Set<String> forcedConnectorIds
	) {
		final Set<String> previouslyRefused = telemetryManager.getHostProperties().getCredentialsRefusedProtocols();
		final Stream<String> refused = complete
			? candidateResults.stream().flatMap(result -> result.getRefusedProtocols().stream())
			: previouslyRefused.stream();
		return refused.filter(
			protocol -> candidateResults.stream().noneMatch(result -> result.isCredentialsAccepted(protocol)) &&
				!hasConnectorUsing(protocol, forcedConnectorIds)
		).collect(Collectors.toUnmodifiableSet());
	}

	/**
	 * Removes the monitors of the dropped candidates that a matching candidate supersedes, their connector monitor
	 * included. A candidate dropped for another reason (a failed criterion, refused credentials) keeps them.
	 *
	 * @param superseded        The connectors that the matching candidates supersede, in lower case, as automatic
	 *                          detection applied it: a last resort connector that a regular one replaces supersedes nothing
	 * @param droppedCandidates The candidates that automatic detection did not keep
	 */
	private void removeSupersededConnectors(final Set<String> superseded, final Set<String> droppedCandidates) {
		droppedCandidates.stream()
			.filter(connectorId -> superseded.contains(connectorId.toLowerCase()))
			.forEach(connectorId -> {
				final int removed = telemetryManager.removeConnectorMonitors(connectorId);
				if (removed > 0) {
					log.info(
						"Hostname {} - Connector {} is superseded by a matching connector: removed its {} monitor(s).",
						telemetryManager.getHostname(),
						connectorId,
						removed
					);
				}
			});
	}

	/**
	 * @param connectorId The compiled file name of a connector
	 * @return whether the host has its connector monitor
	 */
	private boolean hasConnectorMonitor(final String connectorId) {
		final String monitorId = String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), connectorId);
		return telemetryManager.findMonitorByTypeAndId(KnownMonitorType.CONNECTOR.getKey(), monitorId) != null;
	}

	/**
	 * @param forcedConnectorIds The connectors forced by the directives of the host: one cut short by the timeout of the
	 *                           threads pool has no connector monitor yet
	 * @param protocol           A protocol, as <code>metricshub.host.up</code> names it
	 * @return whether a connector of the host, forced or with a connector monitor whatever its status, uses the
	 *         protocol
	 */
	private boolean hasConnectorUsing(final String protocol, final Set<String> forcedConnectorIds) {
		if (telemetryManager.getConnectorStore() == null) {
			return false;
		}
		final Map<String, Monitor> connectorMonitors = telemetryManager.findMonitorsByType(
			KnownMonitorType.CONNECTOR.getKey()
		);
		final Map<String, Connector> store = telemetryManager.getConnectorStore().getStore();
		return Stream.concat(
			connectorMonitors == null
				? Stream.empty()
				: connectorMonitors.values().stream().map(monitor -> monitor.getAttribute(MONITOR_ATTRIBUTE_ID)),
			forcedConnectorIds.stream()
		)
			.filter(Objects::nonNull)
			.map(store::get)
			.filter(Objects::nonNull)
			.anyMatch(connector -> uses(connector, protocol));
	}

	/**
	 * @param connector A connector
	 * @param protocol  A protocol, as <code>metricshub.host.up</code> names it
	 * @return whether one of its sources, detection criteria or health checks is of a type that the extension of this
	 *         protocol processes
	 */
	private boolean uses(final Connector connector, final String protocol) {
		final ConnectorIdentity connectorIdentity = connector.getConnectorIdentity();
		final Detection detection = connectorIdentity.getDetection();
		final Set<Class<?>> types = Stream.concat(
			connector.getSourceTypes() == null ? Stream.empty() : connector.getSourceTypes().stream(),
			Stream.of(detection == null ? null : detection.getCriteria(), connectorIdentity.getHealthChecks())
				.filter(Objects::nonNull)
				.flatMap(List::stream)
				.map(Object::getClass)
		).collect(Collectors.toSet());
		return extensionManager.getProtocolExtensions()
			.stream()
			.filter(extension -> protocol.equals(extension.getIdentifier(telemetryManager)))
			.anyMatch(
				extension -> Stream.concat(extension.getSupportedSources().stream(), extension.getSupportedCriteria().stream())
					.anyMatch(types::contains)
			);
	}

	/**
	 * Creates the endpoint host monitor, or updates its labels.
	 */
	private void createEndpointHostMonitor() {
		MonitorFactory.builder()
			.telemetryManager(telemetryManager)
			.discoveryTime(strategyTime)
			.keys(new HashSet<>(Set.of(MetricsHubConstants.HOST_NAME)))
			.build()
			.createEndpointHostMonitor();
	}

	/**
	 * Detects the types the host may be, when its type is not declared and no detection gave an answer yet. A host
	 * that did not answer is probed again at the next discovery.
	 */
	void detectHostTypes() {
		final HostConfiguration hostConfiguration = telemetryManager.getHostConfiguration();
		if (hostConfiguration.getHostType() != null || hostConfiguration.getDetectedHostTypes() != null) {
			return;
		}

		final Set<DeviceKind> detectedHostTypes = HostTypeDetector.detect(telemetryManager, extensionManager);
		if (detectedHostTypes.isEmpty() || Thread.currentThread().isInterrupted()) {
			log.debug(
				"Hostname {} - The type of the host could not be detected: the connectors of every type are tested.",
				hostConfiguration.getHostname()
			);
			return;
		}

		hostConfiguration.setDetectedHostTypes(detectedHostTypes);
		log.info(
			"Hostname {} - The host type is not declared. Detected type: {}.",
			hostConfiguration.getHostname(),
			detectedHostTypes.stream().map(DeviceKind::getDisplayName).sorted().collect(Collectors.joining(", "))
		);
	}

	/**
	 * When the type of the host is not declared and the host may be several types, keeps the type that every connector
	 * the automatic detection matched applies to, when there is only one. The next detections test the connectors of
	 * this type only. A connector that applies only to out-of-band management is a management card beside the system,
	 * as in {@link HostTypeDetector}: it does not take part in the choice. OOB stays next to the type chosen when the probes allow it, whether the
	 * connectors of the management card matched or not.
	 *
	 * @param automaticDetectionResults The connectors the automatic detection matched.
	 */
	void narrowHostTypes(final List<ConnectorTestResult> automaticDetectionResults) {
		final HostConfiguration hostConfiguration = telemetryManager.getHostConfiguration();
		// Only the types the probes detected are narrowed: while they did not answer, the matching connectors may be
		// those of a management card beside the system, and narrowing to its type would stop the detection
		final Set<DeviceKind> hostTypes = hostConfiguration.getHostTypes();
		if (
			hostConfiguration.getHostType() != null ||
				hostConfiguration.getDetectedHostTypes() == null ||
				hostTypes.size() < 2
		) {
			return;
		}

		final Set<DeviceKind> managementCard = Set.of(DeviceKind.OOB);
		final Set<DeviceKind> agreedHostTypes = new HashSet<>(hostTypes);
		boolean matchedSystem = false;
		for (final ConnectorTestResult connectorTestResult : automaticDetectionResults) {
			if (!connectorTestResult.isSuccess()) {
				continue;
			}
			final Set<DeviceKind> appliesTo = connectorTestResult.getConnector()
				.getConnectorIdentity()
				.getDetection()
				.getAppliesTo();
			if (!managementCard.equals(appliesTo)) {
				matchedSystem = true;
				agreedHostTypes.retainAll(appliesTo);
			}
		}

		// Only management connectors matched: the system connectors may have failed this time (a timeout), and narrowing
		// to the management card would stop testing them for good. The candidates stay.
		if (!matchedSystem || agreedHostTypes.size() != 1) {
			return;
		}

		// A management card the probes allow stays, whether its connectors matched this time or not: they may have
		// failed this time too
		final DeviceKind agreedHostType = agreedHostTypes.iterator().next();
		if (hostTypes.contains(DeviceKind.OOB)) {
			agreedHostTypes.add(DeviceKind.OOB);
		}
		if (agreedHostTypes.equals(hostTypes)) {
			return;
		}

		hostConfiguration.setDetectedHostTypes(Set.copyOf(agreedHostTypes));
		log.info(
			"Hostname {} - The connectors that match the host apply to one type: {}{}.",
			hostConfiguration.getHostname(),
			agreedHostType.getDisplayName(),
			agreedHostTypes.size() > 1 ? ", with an out-of-band management card" : ""
		);
	}

	/**
	 * Create a new connector monitor for the configured connector
	 *
	 * @param configuredConnectorId the unique identifier of the connector
	 */
	void createConfiguredConnectorMonitor(final String configuredConnectorId) {
		if (configuredConnectorId == null) {
			return;
		}

		final String hostname = telemetryManager.getHostname();

		// Set monitor attributes
		final Map<String, String> monitorAttributes = new HashMap<>();
		monitorAttributes.put(MONITOR_ATTRIBUTE_ID, configuredConnectorId);
		monitorAttributes.put(
			MONITOR_ATTRIBUTE_NAME,
			telemetryManager.getConnectorStore().getStore().get(configuredConnectorId).getConnectorIdentity().getDisplayName()
		);
		monitorAttributes.put(MONITOR_ATTRIBUTE_PARENT_ID, hostname);

		// Create the monitor factory
		final MonitorFactory monitorFactory = MonitorFactory.builder()
			.telemetryManager(telemetryManager)
			.monitorType(KnownMonitorType.CONNECTOR.getKey())
			.attributes(monitorAttributes)
			.connectorId(configuredConnectorId)
			.discoveryTime(strategyTime)
			.build();

		// Create or update the monitor by calling monitor factory
		final Monitor monitor = monitorFactory.createOrUpdateMonitor(
			String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), configuredConnectorId)
		);

		collectConnectorStatus(true, configuredConnectorId, monitor);
	}

	/**
	 * This method creates monitors in TelemetryManager for the given list of ConnectorTestResult
	 *
	 * @param connectorTestResultList List of ConnectorTestResult
	 */
	void createConnectorMonitors(final List<ConnectorTestResult> connectorTestResultList) {
		connectorTestResultList.forEach(connectorTestResult -> {
			// Create the connector monitor
			createConnectorMonitor(connectorTestResult);

			// Verify SSH for each connector
			verifySsh(connectorTestResult.getConnector());
		});
	}

	/**
	 * This method creates a connector monitor in TelemetryManager for the given ConnectorTestResult instance
	 *
	 * @param connectorTestResult The result of testing criteria for a connector during the detection process
	 */
	public void createConnectorMonitor(final ConnectorTestResult connectorTestResult) {
		// Get the connector
		final Connector connector = connectorTestResult.getConnector();

		// Set monitor attributes
		final Map<String, String> monitorAttributes = new HashMap<>();
		final String hostname = telemetryManager.getHostname();
		final String connectorId = connector.getCompiledFilename();
		final String connectorName = connector.getConnectorIdentity().getDisplayName();

		monitorAttributes.put(MONITOR_ATTRIBUTE_ID, connectorId);
		monitorAttributes.put(MONITOR_ATTRIBUTE_NAME, connectorName);
		monitorAttributes.put("filename", connectorId + ".yaml");

		monitorAttributes.put(
			MONITOR_ATTRIBUTE_APPLIES_TO_OS,
			connector.getConnectorIdentity()
				.getDetection()
				.getAppliesTo()
				.stream()
				.map(deviceKind -> deviceKind.toString().toLowerCase())
				.sorted()
				.collect(Collectors.joining(MetricsHubConstants.COMMA))
		);

		monitorAttributes.put(MONITOR_ATTRIBUTE_PARENT_ID, hostname);

		// Create the monitor factory
		final MonitorFactory monitorFactory = MonitorFactory.builder()
			.telemetryManager(telemetryManager)
			.monitorType(KnownMonitorType.CONNECTOR.getKey())
			.attributes(monitorAttributes)
			.connectorId(connectorId)
			.discoveryTime(strategyTime)
			.build();

		// Create or update the monitor by calling monitor factory
		final Monitor monitor = monitorFactory.createOrUpdateMonitor(
			String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), connectorId)
		);

		collectConnectorStatus(connectorTestResult.isSuccess(), connectorId, monitor);
	}

	/**
	 * Verify the given set of sources instances to check if they are CommandLineSources
	 *
	 * @param sourceTypes Connector source types
	 */
	void verifySshSources(final Set<Class<? extends Source>> sourceTypes) {
		if (sourceTypes.contains(CommandLineSource.class)) {
			telemetryManager.getHostProperties().setMustCheckSshStatus(true);
		}
	}

	/**
	 * Verify the given list of criterion instances to check if they will run locally or remotely
	 *
	 * @param criteria Connector detection criteria list
	 */
	void verifySshCriteria(final List<Criterion> criteria) {
		boolean commandExecuteLocally = false;
		boolean commandExecuteRemotely = false;

		for (final Criterion criterion : criteria) {
			if (criterion instanceof CommandLineCriterion commandLineCriterion) {
				boolean executeLocally = commandLineCriterion.getExecuteLocally();

				// if commandExecuteLocally is false, it will take the executeLocally value
				commandExecuteLocally |= executeLocally;

				// if commandExecuteRemotely is false, it will take the executeLocally's opposite value
				commandExecuteRemotely |= !executeLocally;
			}

			// Stop if both variables are true
			if (commandExecuteLocally && commandExecuteRemotely) {
				break;
			}
		}

		// Store the values in the Host Properties
		telemetryManager.getHostProperties().setCommandExecutesLocally(commandExecuteLocally);
		telemetryManager.getHostProperties().setCommandExecutesRemotely(commandExecuteRemotely);
	}

	/**
	 * Warns, at each detection, that the credentials of <code>wmi</code> do nothing on localhost.
	 */
	private void warnIgnoredWmiCredentials() {
		// Read by protocol: an emulation configuration answers only that way
		final String username = ProtocolPropertyReferenceHelper.getProtocolProperty("wmi.username", telemetryManager);
		if (telemetryManager.getHostProperties().isLocalhost() && username != null && !username.isBlank()) {
			log.warn(
				"Hostname {} - The WMI username and password are ignored: Windows accepts no credentials on a local connection." +
					" The requests run as the user of the MetricsHub agent. Remove them from the configuration.",
				telemetryManager.getHostname()
			);
		}
	}

	/**
	 * Warns, at each detection, that a connector of a remote host runs commands on the collector with <code>ssh</code>
	 * only: MetricsHub 5.0.00 will require <code>localCommand</code>.
	 *
	 * @param connector A connector the detection keeps
	 * @param criteria  Its criteria
	 */
	private void warnWithoutLocalCommand(final Connector connector, final List<Criterion> criteria) {
		final HostConfiguration hostConfiguration = telemetryManager.getHostConfiguration();
		final boolean runsLocalCommands = Stream.concat(sources(connector), criteria.stream())
			.anyMatch(
				request -> request instanceof CommandLineSource source && Boolean.TRUE.equals(source.getExecuteLocally()) ||
					request instanceof CommandLineCriterion criterion && Boolean.TRUE.equals(criterion.getExecuteLocally())
			);
		if (
			runsLocalCommands &&
				!telemetryManager.getHostProperties().isLocalhost() &&
				!hostConfiguration.isEmulated() &&
				hostConfiguration.findConfiguration("ssh") != null &&
				hostConfiguration.findConfiguration("localcommand") == null
		) {
			log.warn(
				"Hostname {} - Connector {} runs commands on the MetricsHub agent with the credentials of ssh. Add localCommand" +
					" (username, password, timeout) to the protocols of the resource: MetricsHub 5.0.00 will require it.",
				telemetryManager.getHostname(),
				connector.getCompiledFilename()
			);
		}
	}

	/**
	 * Verify SSH on the given connector so that the {@code metricshub.host.up}
	 * metric collect can properly assess whether commands are working or not.
	 *
	 * @param connector {@link Connector} instance defining sources and criteria
	 */
	void verifySsh(final Connector connector) {
		// Verify SSH Sources
		verifySshSources(connector.getSourceTypes());

		// Get the connector identity
		ConnectorIdentity connectorIdentity = connector.getConnectorIdentity();

		if (connectorIdentity != null) {
			final List<Criterion> criteria = new ArrayList<>();

			// Test if there are connector detection criteria
			if (connectorIdentity.getDetection() != null && connectorIdentity.getDetection().getCriteria() != null) {
				criteria.addAll(connectorIdentity.getDetection().getCriteria());
			}
			// Test if there are connector lightweight health checks
			if (connectorIdentity.getHealthChecks() != null) {
				criteria.addAll(connectorIdentity.getHealthChecks());
			}

			warnWithoutLocalCommand(connector, criteria);

			if (!criteria.isEmpty()) {
				final HostProperties hostProperties = telemetryManager.getHostProperties();

				// Preserve directions required by previously processed connectors
				final boolean executesLocally = hostProperties.isCommandExecutesLocally();
				final boolean executesRemotely = hostProperties.isCommandExecutesRemotely();

				// Verify SSH Criteria
				verifySshCriteria(criteria);

				// Accumulate this connector's directions with the existing host-wide directions
				hostProperties.setCommandExecutesLocally(executesLocally || hostProperties.isCommandExecutesLocally());
				hostProperties.setCommandExecutesRemotely(executesRemotely || hostProperties.isCommandExecutesRemotely());
			}
		}
	}
}
