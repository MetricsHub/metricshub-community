package org.metricshub.engine.configuration;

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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.DEFAULT_CLOCK_OFFSET_PERIOD;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.DEFAULT_JOB_TIMEOUT;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Builder.Default;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import org.metricshub.engine.alert.AlertInfo;
import org.metricshub.engine.common.helpers.NetworkHelper;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.WmiSource;
import org.metricshub.engine.extension.ExtensionManager;

/**
 * The HostConfiguration class represents the configuration for a host in the MetricsHub engine.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@EqualsAndHashCode
public class HostConfiguration {

	private String hostname;
	private String hostId;

	/**
	 * The type of the host declared by the user, <code>null</code> when it is to be detected.
	 */
	private DeviceKind hostType;

	/**
	 * The types the host may be, as detected when no type is declared: <code>null</code> until a detection gives an
	 * answer. An immutable set, replaced whole, as the jobs of the host read it from other threads.
	 */
	@EqualsAndHashCode.Exclude
	private volatile Set<DeviceKind> detectedHostTypes;

	private boolean resolveHostnameToFqdn;
	private Map<String, String> attributes;

	@Default
	private long strategyTimeout = DEFAULT_JOB_TIMEOUT;

	// Period of the measurement of the clock offset of the host, in seconds; 0 disables it
	@Default
	private long clockOffsetPeriod = DEFAULT_CLOCK_OFFSET_PERIOD;

	private Set<String> connectors;

	/**
	 * The additional connectors of the host that the connector store resolved, by identifier. They are added to what
	 * the connector directives select.
	 */
	@Default
	private Map<String, AdditionalConnector> additionalConnectors = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

	private boolean sequential;

	@Default
	private boolean enableSelfMonitoring = true;

	@Default
	private boolean logFileSourceDetails = false;

	private Consumer<AlertInfo> alertTrigger;
	private long retryDelay;

	private Set<String> includedMonitors;
	private Set<String> excludedMonitors;

	// The map of connector variables. The key is the connector ID.
	private Map<String, ConnectorVariables> connectorVariables;

	@Default
	private Map<Class<? extends IConfiguration>, IConfiguration> configurations = new HashMap<>();

	private String configuredConnectorId;

	/**
	 * Gives the types the host may be: the declared type, otherwise the detected types, otherwise every type.
	 *
	 * @return An immutable set of at least one type
	 */
	public Set<DeviceKind> getHostTypes() {
		if (hostType != null) {
			return Set.of(hostType);
		}
		final Set<DeviceKind> detected = detectedHostTypes;
		return detected != null && !detected.isEmpty() ? detected : DeviceKind.DEVICE_KINDS;
	}

	/**
	 * Gives the type of the host when it is known: the declared type, otherwise the detected type when the detection
	 * found only one. A management card found beside a system (OOB next to one other type) does not change the type of
	 * the system.
	 *
	 * @return The type of the host, <code>null</code> when it is not known
	 */
	public DeviceKind getEffectiveHostType() {
		final Set<DeviceKind> hostTypes = getHostTypes();
		if (hostTypes.size() == 1) {
			return hostTypes.iterator().next();
		}
		if (hostTypes.size() == 2 && hostTypes.contains(DeviceKind.OOB)) {
			return hostTypes.stream().filter(hostType -> hostType != DeviceKind.OOB).findFirst().orElse(null);
		}
		return null;
	}

	/**
	 * Tells whether the host is known to be a Windows system.
	 *
	 * @return <code>true</code> when the host is a Windows system for sure
	 */
	public boolean isWindows() {
		return DeviceKind.WINDOWS == getEffectiveHostType();
	}

	/**
	 * Tells whether the host may be a Windows system: declared or detected as Windows, or not known yet. The Windows
	 * protocols and criteria are tried on such a host; they fail on another system.
	 *
	 * @return <code>true</code> when Windows is one of the types the host may be
	 */
	public boolean mayBeWindows() {
		return getHostTypes().contains(DeviceKind.WINDOWS);
	}

	/**
	 * Finds the configuration of a protocol.
	 *
	 * @param protocol The protocol, in any case
	 * @return the configuration, <code>null</code> when the host does not have this protocol
	 */
	public IConfiguration findConfiguration(final String protocol) {
		return configurations == null
			? null
			: configurations.values()
				.stream()
				.filter(configuration -> configuration.isCorrespondingProtocol(protocol))
				.findFirst()
				.orElse(null);
	}

	/**
	 * Tells whether a recording stands for the host: nothing runs, neither on the host nor on the collector.
	 *
	 * @return whether one of the configurations is an emulation
	 */
	public boolean isEmulated() {
		return configurations != null && !configurations.values().stream().allMatch(IConfiguration::resolvesHostname);
	}

	/**
	 * Tells whether the host is the collector itself: every protocol targets the collector or, when only
	 * <code>localCommand</code> or <code>wmi</code> can run its commands, the host and these two do. The other protocols may
	 * then target something else, such as <code>ipmi</code> the management card of the machine.
	 * <code>ssh</code> and <code>winrm</code> are excluded from the second case: they reach the machine as another user,
	 * who keeps running its commands.
	 *
	 * @return whether the host is the collector itself
	 */
	public boolean targetsLocalhost() {
		if (targetsOnlyLocalhost()) {
			return true;
		}
		final List<IConfiguration> localProtocols = Stream.of("localcommand", "wmi")
			.map(this::findConfiguration)
			.filter(Objects::nonNull)
			.toList();
		return (!localProtocols.isEmpty() &&
			!isEmulated() &&
			findConfiguration("ssh") == null &&
			findConfiguration("winrm") == null &&
			localProtocols.stream().allMatch(HostConfiguration::isLocal) &&
			NetworkHelper.isLocalhost(hostname));
	}

	/**
	 * @return whether every protocol targets the collector
	 */
	public boolean targetsOnlyLocalhost() {
		return configurations == null || configurations.values().stream().allMatch(HostConfiguration::isLocal);
	}

	private static boolean isLocal(final IConfiguration configuration) {
		return NetworkHelper.isLocalhost(configuration.getHostname(), configuration.resolvesHostname());
	}

	/**
	 * Tells whether the engine runs a command of a connector itself, on the collector. Otherwise the extension of a
	 * protocol runs it, if any: see {@link ExtensionManager#openCommandTransport}. This is the job of
	 * <code>localCommand</code>, and:
	 * <ul>
	 * <li>on localhost, <code>ssh</code> and <code>wmi</code> stand for it: the commands do not go through SSH, nor through
	 * WMI, which refuses credentials there. WinRM runs the commands of localhost as its own user;</li>
	 * <li>a command with <code>executeLocally</code> also runs with <code>ssh</code> only, up to MetricsHub 5.0.00, and with
	 * <code>winrm</code> only on localhost, as the user of the agent.</li>
	 * </ul>
	 *
	 * @param isLocalhost    Whether the host is the collector itself
	 * @param executeLocally Whether the connector asks for the command to run on the collector, whatever the host
	 * @return whether the command runs on the collector
	 */
	public boolean runsCommandsLocally(final boolean isLocalhost, final boolean executeLocally) {
		if (isEmulated()) {
			return false;
		}
		if (findConfiguration("localcommand") != null || findConfiguration("ssh") != null) {
			return isLocalhost || executeLocally;
		}
		final boolean winRm = findConfiguration("winrm") != null;
		return isLocalhost &&
			(executeLocally ? winRm || findConfiguration("wmi") != null : !winRm && findConfiguration("wmi") != null);
	}

	/**
	 * Determine the accepted sources that can be executed using the current engine configuration
	 *
	 * @param isLocalhost      Whether the host should be localhost or not.
	 * @param extensionManager Where all the extensions are managed.
	 * @return {@link Set} of accepted source types
	 */
	public Set<Class<? extends Source>> determineAcceptedSources(
		final boolean isLocalhost,
		final ExtensionManager extensionManager
	) {
		// Retrieve the configuration to Source mapping through the available extensions
		// @formatter:off
		final Map<Class<? extends IConfiguration>, Set<Class<? extends Source>>> configurationToSourceMappingFromExtensions =
			extensionManager.findConfigurationToSourceMapping();
		// @formatter:on

		final Map<Class<? extends IConfiguration>, Set<Class<? extends Source>>> configurationToSourceMapping = new HashMap<>();

		configurationToSourceMapping.putAll(configurationToSourceMappingFromExtensions);

		// protocolConfigurations and host cannot never be null
		final Set<Class<? extends IConfiguration>> protocolTypes = configurations.keySet();

		final Set<Class<? extends Source>> sources = configurationToSourceMapping.entrySet()
			.stream()
			.filter(protocolEntry -> protocolTypes.contains(protocolEntry.getKey()))
			.flatMap(v -> v.getValue().stream())
			.collect(Collectors.toSet());

		// WMI and WinRM run the commands of a Windows host, and WMI stands for localCommand on localhost: see
		// runsCommandsLocally. A localhost with none of these protocols runs no command
		if (sources.contains(WmiSource.class) && (isLocalhost || isWindows())) {
			sources.add(CommandLineSource.class);
		}

		// Remove WMI for a host that cannot be Windows
		if (!mayBeWindows()) {
			sources.remove(WmiSource.class);
		}

		// Handle localhost protocols
		if (isLocalhost) {
			// The files of the collector are read by the engine itself
			sources.add(ListFilesSource.class);
			sources.add(ReadFileSource.class);
		}

		return sources;
	}

	/**
	 * Creates a copy of the current HostConfiguration instance.
	 *
	 * @return a new HostConfiguration instance with the same properties as this one
	 */
	public HostConfiguration copy() {
		return HostConfiguration.builder()
			.hostname(hostname)
			.hostId(hostId)
			.hostType(hostType)
			.detectedHostTypes(detectedHostTypes)
			.resolveHostnameToFqdn(resolveHostnameToFqdn)
			.strategyTimeout(strategyTimeout)
			.connectors(connectors)
			.additionalConnectors(additionalConnectors)
			.sequential(sequential)
			.enableSelfMonitoring(enableSelfMonitoring)
			.logFileSourceDetails(logFileSourceDetails)
			.clockOffsetPeriod(clockOffsetPeriod)
			.alertTrigger(alertTrigger)
			.retryDelay(retryDelay)
			.includedMonitors(includedMonitors)
			.excludedMonitors(excludedMonitors)
			.connectorVariables(connectorVariables != null ? new HashMap<>(connectorVariables) : null)
			.configurations(configurations != null ? new HashMap<>(configurations) : null)
			.configuredConnectorId(configuredConnectorId)
			.attributes(attributes != null ? new HashMap<>(attributes) : null)
			.build();
	}
}
