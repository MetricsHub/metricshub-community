package org.metricshub.extension.wmi;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub WMI Extension
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2026 MetricsHub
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

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.exception.NoCredentialProvidedException;
import org.metricshub.engine.common.helpers.LocalOsHandler;
import org.metricshub.engine.common.helpers.NetworkHelper;
import org.metricshub.engine.common.helpers.TextTableHelper;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.identity.criterion.ProcessCriterion;
import org.metricshub.engine.connector.model.identity.criterion.ServiceCriterion;
import org.metricshub.engine.connector.model.identity.criterion.WmiCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.EventLogSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.WmiSource;
import org.metricshub.engine.extension.ICommandTransportExtension;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.command.CommandTransport;
import org.metricshub.engine.strategy.command.LocalCommandTransport;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolResult;
import org.metricshub.engine.tool.ToolTable;
import org.metricshub.engine.tool.ToolText;
import org.metricshub.extension.win.IWinConfiguration;
import org.metricshub.extension.win.IWinRequestExecutor;
import org.metricshub.extension.win.WinCommandTransport;
import org.metricshub.extension.win.WmiRecorder;
import org.metricshub.extension.win.detection.WinProcessCriterionProcessor;
import org.metricshub.extension.win.detection.WinServiceCriterionProcessor;
import org.metricshub.extension.win.detection.WmiCriterionProcessor;
import org.metricshub.extension.win.detection.WmiDetectionService;
import org.metricshub.extension.win.source.EventLogSourceProcessor;
import org.metricshub.extension.win.source.WmiSourceProcessor;

/**
 * This class implements the {@link IProtocolExtension} contract, reports the supported features,
 * processes WMI sources and criteria.
 */
@Slf4j
public class WmiExtension implements IProtocolExtension, ICommandTransportExtension {

	/**
	 * The identifier for the Wmi protocol.
	 */
	public static final String IDENTIFIER = "wmi";

	/**
	 * The TCP port of the DCOM endpoint mapper, the connectivity probe of WMI.
	 */
	static final int DCOM_PORT = 135;

	private WmiRequestExecutor wmiRequestExecutor;
	private WmiDetectionService wmiDetectionService;

	/**
	 * Creates a new instance of the {@link WmiExtension} implementation.
	 */
	public WmiExtension() {
		wmiRequestExecutor = new WmiRequestExecutor();
		wmiDetectionService = new WmiDetectionService(wmiRequestExecutor);
	}

	@Override
	public boolean isValidConfiguration(IConfiguration configuration) {
		return configuration instanceof WmiConfiguration;
	}

	@Override
	public Set<Class<? extends Source>> getSupportedSources() {
		return Set.of(WmiSource.class, CommandLineSource.class, EventLogSource.class);
	}

	@Override
	public Map<Class<? extends IConfiguration>, Set<Class<? extends Source>>> getConfigurationToSourceMapping() {
		return Map.of(WmiConfiguration.class, Set.of(WmiSource.class, EventLogSource.class));
	}

	@Override
	public Set<Class<? extends Criterion>> getSupportedCriteria() {
		return Set.of(WmiCriterion.class, ServiceCriterion.class, CommandLineCriterion.class);
	}

	/**
	 * WMI runs on Windows systems only.
	 */
	@Override
	public Set<DeviceKind> detectHostTypes(final TelemetryManager telemetryManager) {
		return Set.of(DeviceKind.WINDOWS);
	}

	/**
	 * Whether the DCOM endpoint mapper accepts a TCP connection on port {@value #DCOM_PORT}, counted under
	 * {@value #IDENTIFIER}: completed when accepted, timeout when the configured timeout elapsed, failed otherwise.
	 * WMI calls also use dynamic ports, which a firewall may still block. A job that runs out of time gets no verdict
	 * and counts nothing, and so does the local host, whose WMI requests use no network.
	 */
	@Override
	public Optional<Boolean> checkConnectivity(final TelemetryManager telemetryManager) {
		final WmiConfiguration wmiConfiguration = (WmiConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(WmiConfiguration.class);
		if (wmiConfiguration == null) {
			return Optional.empty();
		}

		final String hostname = telemetryManager.getHostname(List.of(WmiConfiguration.class));
		// Local WMI requests go through COM, with no network (WmiRequestExecutor.executeWmi): there is nothing to probe,
		// so no verdict here, and the WQL check of checkProtocol reports the connectivity
		if (NetworkHelper.isLocalhost(hostname)) {
			return Optional.empty();
		}
		log.info("Hostname {} - Checking WMI connectivity. Connecting to TCP port {}.", hostname, DCOM_PORT);
		final int timeoutMillis = (int) TimeUnit.SECONDS.toMillis(wmiConfiguration.getTimeout());
		final long start = System.nanoTime();
		boolean accepted;
		try {
			// A connection ignores interrupts: a job that runs out of time stops waiting for it
			accepted = ThreadHelper.executeInterruptibly(() -> connectToEndpointMapper(hostname, timeoutMillis));
		} catch (InterruptedException e) {
			// Not started, or given up by its job: no verdict
			return Optional.empty();
		} catch (ExecutionException e) {
			accepted = false;
		}
		final RequestOutcome outcome;
		if (accepted) {
			outcome = RequestOutcome.COMPLETED;
		} else {
			// ponytail: connectTcp tells no timeout from a refusal; elapsed time does, a typed result if it ever matters
			outcome = System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
				? RequestOutcome.TIMEOUT
				: RequestOutcome.FAILED;
		}
		IWinRequestExecutor.record(telemetryManager.getRequestStats(), IDENTIFIER, outcome);
		return Optional.of(accepted);
	}

	/**
	 * Opens a TCP connection to the DCOM endpoint mapper of a host and closes it, without sending anything.
	 *
	 * @param hostname      The host
	 * @param timeoutMillis The connection timeout, in milliseconds
	 * @return whether the connection was accepted
	 */
	boolean connectToEndpointMapper(final String hostname, final int timeoutMillis) {
		return NetworkHelper.connectTcp(hostname, DCOM_PORT, timeoutMillis);
	}

	@Override
	public Optional<Boolean> checkProtocol(final TelemetryManager telemetryManager) {
		final WmiConfiguration wmiConfiguration = (WmiConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(WmiConfiguration.class);
		if (wmiConfiguration == null) {
			return Optional.empty();
		}

		final String hostname = telemetryManager.getHostname(List.of(WmiConfiguration.class));
		log.info("Hostname {} - Checking WMI authentication. Sending a WQL SELECT request.", hostname);
		final Optional<Boolean> verdict = wmiRequestExecutor.checkWqlCredentials(
			hostname,
			wmiConfiguration,
			telemetryManager
		);
		// The local host has no probe: this check reports its connectivity, and a WQL query that fails is down
		return NetworkHelper.isLocalhost(hostname) ? Optional.of(verdict.orElse(false)) : verdict;
	}

	@Override
	public Optional<Long> getHostTime(final TelemetryManager telemetryManager) {
		final WmiConfiguration wmiConfiguration = (WmiConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(WmiConfiguration.class);
		return wmiConfiguration == null
			? Optional.empty()
			: wmiRequestExecutor.readHostTime(
				telemetryManager.getHostname(List.of(WmiConfiguration.class)),
				wmiConfiguration,
				telemetryManager.getRequestStats()
			);
	}

	@Override
	public CriterionTestResult processCriterion(
		Criterion criterion,
		String connectorId,
		TelemetryManager telemetryManager,
		boolean logMode
	) {
		final Function<TelemetryManager, IWinConfiguration> configurationRetriever = manager -> (IWinConfiguration) manager
			.getHostConfiguration()
			.getConfigurations()
			.get(WmiConfiguration.class);

		if (criterion instanceof WmiCriterion wmiCriterion) {
			return new WmiCriterionProcessor(wmiDetectionService, configurationRetriever, connectorId, logMode).process(
				wmiCriterion,
				telemetryManager
			);
		} else if (criterion instanceof ServiceCriterion serviceCriterion) {
			// WMI connects from a Windows system only (WinRM and emulation run on any system)
			if (!LocalOsHandler.isWindows()) {
				return CriterionTestResult.error(serviceCriterion, "Local OS is not Windows. Skipping this test.");
			}
			return new WinServiceCriterionProcessor(wmiDetectionService, configurationRetriever).process(
				serviceCriterion,
				telemetryManager,
				connectorId,
				logMode
			);
		} else if (criterion instanceof ProcessCriterion processCriterion) {
			// The local WQL query is counted in the statistics of the resource whose detection runs it
			return new WinProcessCriterionProcessor(wmiDetectionService).process(
				processCriterion,
				WmiConfiguration.builder().username(null).password(null).timeout(30L).build(),
				connectorId,
				logMode,
				telemetryManager == null ? null : telemetryManager.getRecordOutputDirectory(),
				telemetryManager == null ? null : telemetryManager.getRequestStats()
			);
		}

		throw new IllegalArgumentException(
			String.format(
				"Hostname %s - Cannot process criterion %s.",
				telemetryManager.getHostname(),
				criterion != null ? criterion.getClass().getSimpleName() : "<null>"
			)
		);
	}

	@Override
	public CommandTransport openCommandTransport(final TelemetryManager telemetryManager)
		throws NoCredentialProvidedException {
		return WinCommandTransport.open(wmiRequestExecutor, WmiConfiguration.class, telemetryManager);
	}

	@Override
	public SourceResult processSource(Source source, String connectorId, TelemetryManager telemetryManager) {
		final Function<TelemetryManager, IWinConfiguration> configurationRetriever = manager -> (IWinConfiguration) manager
			.getHostConfiguration()
			.getConfigurations()
			.get(WmiConfiguration.class);

		if (source instanceof WmiSource wmiSource) {
			return new WmiSourceProcessor(wmiRequestExecutor, configurationRetriever, connectorId).process(
				wmiSource,
				telemetryManager
			);
		} else if (source instanceof EventLogSource eventLogSource) {
			return new EventLogSourceProcessor(wmiRequestExecutor, configurationRetriever, connectorId).process(
				eventLogSource,
				telemetryManager
			);
		}

		throw new IllegalArgumentException(
			String.format(
				"Hostname %s - Cannot process source %s.",
				telemetryManager.getHostname(),
				source != null ? source.getClass().getSimpleName() : "<null>"
			)
		);
	}

	@Override
	public boolean isSupportedConfigurationType(String configurationType) {
		return IDENTIFIER.equalsIgnoreCase(configurationType);
	}

	@Override
	public IConfiguration buildConfiguration(
		@NonNull String configurationType,
		@NonNull JsonNode jsonNode,
		UnaryOperator<char[]> decrypt
	) throws InvalidConfigurationException {
		try {
			final WmiConfiguration wmiConfiguration = newObjectMapper().treeToValue(jsonNode, WmiConfiguration.class);

			if (decrypt != null) {
				final char[] password = wmiConfiguration.getPassword();
				if (password != null) {
					// Decrypt the password
					wmiConfiguration.setPassword(decrypt.apply(password));
				}
			}

			return wmiConfiguration;
		} catch (Exception e) {
			final String errorMessage = String.format("Error while reading WMI Configuration. Error: %s", e.getMessage());
			log.error(errorMessage);
			log.debug("Error while reading WMI Configuration. Stack trace:", e);
			throw new InvalidConfigurationException(errorMessage, e);
		}
	}

	/**
	 * Creates and configures a new instance of the Jackson ObjectMapper for handling YAML data.
	 *
	 * @return A configured ObjectMapper instance.
	 */
	public static JsonMapper newObjectMapper() {
		return JsonMapper.builder(new YAMLFactory())
			.enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
			.enable(SerializationFeature.INDENT_OUTPUT)
			.configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false)
			.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
			.configure(DeserializationFeature.FAIL_ON_INVALID_SUBTYPE, false)
			.build();
	}

	@Override
	public String getIdentifier() {
		return IDENTIFIER;
	}

	/**
	 * Flushes and releases recorder resources at the end of a recording session.
	 *
	 * @param telemetryManager telemetry manager that carries the recording output directory
	 */
	@Override
	public void onRecordingSessionEnd(final TelemetryManager telemetryManager) {
		final String recordOutputDirectory = telemetryManager.getRecordOutputDirectory();
		if (recordOutputDirectory != null && !recordOutputDirectory.isBlank()) {
			WmiRecorder.flushAndRemoveInstance(recordOutputDirectory);
		}
	}

	@Override
	public String executeQuery(final IConfiguration configuration, final JsonNode queryNode) throws Exception {
		final String query = queryNode.get("query").asText();
		final String queryType = queryNode.get("queryType").asText();
		final WmiConfiguration wmiConfiguration = (WmiConfiguration) configuration;
		final String namespace = wmiConfiguration.getNamespace();
		final String hostname = configuration.getHostname();

		if ("wmi".equals(queryType)) {
			log.warn("Hostname {} - Query type \"wmi\" is deprecated, use \"wql\".", hostname);
		} else if ("winremote".equals(queryType)) {
			log.warn("Hostname {} - Query type \"winremote\" is deprecated, use \"command\".", hostname);
		}

		return switch (queryType) {
			case "wql", "wmi" -> {
				final ToolTable table = wmiRequestExecutor.executeWqlQuery(hostname, wmiConfiguration, query, namespace);
				yield TextTableHelper.generateTextTable(table.columns(), table.rows());
			}
			case "command", "winremote" ->
				// On localhost, the command runs as those of the connectors do: WMI does not run it
				NetworkHelper.isLocalhost(hostname)
					? new LocalCommandTransport(null, null).run(query, wmiConfiguration.getTimeout(), query)
					: wmiRequestExecutor.executeWinRemoteCommand(hostname, wmiConfiguration, query, null, null, null);
			default ->
				throw new IllegalArgumentException(
					String.format("Query type %s is not supported over WMI (supported: wql, command).", queryType)
				);
		};
	}

	@Override
	public List<ToolDefinition> getTools() {
		return List.of(
			ToolDefinition.builder("wql", "Runs a WQL query on a Windows host through WMI and returns the result as a table.")
				.requiredParameter("query", "The WQL query, e.g. SELECT Name, State FROM Win32_Service")
				.parameter(
					"namespace",
					"The WMI namespace. Defaults to the host's configured namespace, root\\CIMv2 unless set."
				)
				.build(),
			ToolDefinition.builder(
				"runCommand",
				"Runs a Windows command (CMD) on a Windows host through WMI and returns its output."
			).requiredParameter("commandLine", "The command line to run").destructive().build()
		);
	}

	@Override
	public ToolResult executeTool(final String toolName, final IConfiguration configuration, final JsonNode arguments)
		throws Exception {
		final WmiConfiguration wmiConfiguration = (WmiConfiguration) configuration;
		final String hostname = configuration.getHostname();
		return switch (toolName) {
			case "wql" -> {
				if (arguments.hasNonNull("namespace")) {
					wmiConfiguration.setNamespace(arguments.get("namespace").asText());
				}
				yield wmiRequestExecutor.executeWqlQuery(
					hostname,
					wmiConfiguration,
					arguments.get("query").asText(),
					wmiConfiguration.getNamespace()
				);
			}
			case "runCommand" ->
				new ToolText(
					wmiRequestExecutor.executeWinRemoteCommand(
						hostname,
						wmiConfiguration,
						arguments.get("commandLine").asText(),
						null,
						null,
						null
					)
				);
			default -> throw new IllegalArgumentException("Unknown WMI tool: " + toolName);
		};
	}
}
