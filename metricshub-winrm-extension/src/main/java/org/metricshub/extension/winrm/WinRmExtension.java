package org.metricshub.extension.winrm;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub WinRm Extension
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

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.helpers.NetworkHelper;
import org.metricshub.engine.common.helpers.TextTableHelper;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.identity.criterion.ServiceCriterion;
import org.metricshub.engine.connector.model.identity.criterion.WmiCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.EventLogSource;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.WmiSource;
import org.metricshub.engine.extension.IFileTransportExtension;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.source.file.FileTools;
import org.metricshub.engine.strategy.source.file.FileTransport;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolResult;
import org.metricshub.engine.tool.ToolTable;
import org.metricshub.engine.tool.ToolText;
import org.metricshub.extension.win.IWinConfiguration;
import org.metricshub.extension.win.IWinRequestExecutor;
import org.metricshub.extension.win.WinCommandService;
import org.metricshub.extension.win.WmiRecorder;
import org.metricshub.extension.win.detection.WinCommandLineCriterionProcessor;
import org.metricshub.extension.win.detection.WinServiceCriterionProcessor;
import org.metricshub.extension.win.detection.WmiCriterionProcessor;
import org.metricshub.extension.win.detection.WmiDetectionService;
import org.metricshub.extension.win.source.EventLogSourceProcessor;
import org.metricshub.extension.win.source.WinCommandLineSourceProcessor;
import org.metricshub.extension.win.source.WmiSourceProcessor;

/**
 * This class implements the {@link IProtocolExtension} contract, reports the supported features,
 * processes WMI sources and criteria through WinRm.
 */
@Slf4j
public class WinRmExtension implements IProtocolExtension, IFileTransportExtension {

	/**
	 * The identifier for the WinRm protocol.
	 */
	public static final String IDENTIFIER = "winrm";

	private WinRmRequestExecutor winRmRequestExecutor;
	private WmiDetectionService wmiDetectionService;
	private WinCommandService winCommandService;

	/**
	 * Creates a new instance of the {@link WinRmExtension} implementation.
	 */
	public WinRmExtension() {
		winRmRequestExecutor = new WinRmRequestExecutor();
		wmiDetectionService = new WmiDetectionService(winRmRequestExecutor);
		winCommandService = new WinCommandService(winRmRequestExecutor);
	}

	@Override
	public boolean isValidConfiguration(IConfiguration configuration) {
		return configuration instanceof WinRmConfiguration;
	}

	@Override
	public Set<Class<? extends Source>> getSupportedSources() {
		return Set.of(
			WmiSource.class,
			CommandLineSource.class,
			EventLogSource.class,
			ListFilesSource.class,
			ReadFileSource.class
		);
	}

	@Override
	public Map<Class<? extends IConfiguration>, Set<Class<? extends Source>>> getConfigurationToSourceMapping() {
		return Map.of(
			WinRmConfiguration.class,
			Set.of(WmiSource.class, EventLogSource.class, ListFilesSource.class, ReadFileSource.class)
		);
	}

	@Override
	public Set<Class<? extends Criterion>> getSupportedCriteria() {
		return Set.of(WmiCriterion.class, ServiceCriterion.class, CommandLineCriterion.class);
	}

	/**
	 * WinRM is the remote management of Windows systems.
	 */
	@Override
	public Set<DeviceKind> detectHostTypes(final TelemetryManager telemetryManager) {
		return Set.of(DeviceKind.WINDOWS);
	}

	/**
	 * Whether the WinRM service answers a {@code POST /wsman} sent without credentials, to the URL of the WinRM
	 * requests: any HTTP status, 401 included, means it answers; an answer that is not HTTP does not. The configured
	 * {@code trustAllCertificates} applies, so a strict TLS configuration that cannot be met reads as not answering.
	 * Counted under {@value #IDENTIFIER}. A hostname that cannot form a URL, or a job that runs out of time, gets no
	 * verdict and counts nothing.
	 */
	@Override
	public Optional<Boolean> checkConnectivity(final TelemetryManager telemetryManager) {
		final WinRmConfiguration winRmConfiguration = (WinRmConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(WinRmConfiguration.class);
		if (winRmConfiguration == null) {
			return Optional.empty();
		}

		final String hostname = telemetryManager.getHostname(List.of(WinRmConfiguration.class));
		// The same URL as the WinRM requests (WinRMEndpoint of winrm-java)
		final URI uri;
		try {
			uri = new URI(
				String.format("%s://%s:%d/wsman", winRmConfiguration.getProtocol(), hostname, winRmConfiguration.getPort())
			);
		} catch (URISyntaxException e) {
			// Nothing was sent: no verdict
			log.debug("Hostname {} - Checking WinRM connectivity. Invalid hostname: ", hostname, e);
			return Optional.empty();
		}

		log.info("Hostname {} - Checking WinRM connectivity. Sending POST {} without credentials.", hostname, uri);
		try {
			final int status = NetworkHelper.postWithoutCredentials(
				uri,
				TimeUnit.SECONDS.toMillis(winRmConfiguration.getTimeout()),
				winRmConfiguration.isTrustAllCertificates()
			);
			IWinRequestExecutor.record(telemetryManager.getRequestStats(), IDENTIFIER, RequestOutcome.COMPLETED);
			log.debug("Hostname {} - Checking WinRM connectivity. HTTP status {}.", hostname, status);
			return Optional.of(true);
		} catch (IOException e) {
			if (ThreadHelper.isCancelled()) {
				// Not started, or given up by its job: no verdict
				return Optional.empty();
			}
			IWinRequestExecutor.record(telemetryManager.getRequestStats(), IDENTIFIER, RequestOutcome.of(e));
			log.debug("Hostname {} - Checking WinRM connectivity. No HTTP answer to POST {}: ", hostname, uri, e);
			return Optional.of(false);
		}
	}

	@Override
	public Optional<Boolean> checkProtocol(final TelemetryManager telemetryManager) {
		final WinRmConfiguration winRmConfiguration = (WinRmConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(WinRmConfiguration.class);
		if (winRmConfiguration == null) {
			return Optional.empty();
		}

		final String hostname = telemetryManager.getHostname(List.of(WinRmConfiguration.class));
		log.info("Hostname {} - Checking WinRM authentication. Sending a WQL SELECT request.", hostname);
		return winRmRequestExecutor.checkWqlCredentials(hostname, winRmConfiguration, telemetryManager);
	}

	@Override
	public Optional<Long> getHostTime(final TelemetryManager telemetryManager) {
		final WinRmConfiguration winRmConfiguration = (WinRmConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(WinRmConfiguration.class);
		return winRmConfiguration == null
			? Optional.empty()
			: winRmRequestExecutor.readHostTime(
				telemetryManager.getHostname(List.of(WinRmConfiguration.class)),
				winRmConfiguration,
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
			.get(WinRmConfiguration.class);

		if (criterion instanceof WmiCriterion wmiCriterion) {
			return new WmiCriterionProcessor(wmiDetectionService, configurationRetriever, connectorId, logMode).process(
				wmiCriterion,
				telemetryManager
			);
		} else if (criterion instanceof ServiceCriterion serviceCriterion) {
			return new WinServiceCriterionProcessor(wmiDetectionService, configurationRetriever).process(
				serviceCriterion,
				telemetryManager,
				connectorId,
				logMode
			);
		} else if (criterion instanceof CommandLineCriterion commandLineCriterion) {
			return new WinCommandLineCriterionProcessor(winCommandService, configurationRetriever, connectorId).process(
				commandLineCriterion,
				telemetryManager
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
	public SourceResult processSource(Source source, String connectorId, TelemetryManager telemetryManager) {
		final Function<TelemetryManager, IWinConfiguration> configurationRetriever = manager -> (IWinConfiguration) manager
			.getHostConfiguration()
			.getConfigurations()
			.get(WinRmConfiguration.class);

		if (source instanceof WmiSource wmiSource) {
			return new WmiSourceProcessor(winRmRequestExecutor, configurationRetriever, connectorId).process(
				wmiSource,
				telemetryManager
			);
		} else if (source instanceof CommandLineSource commandLineSource) {
			return new WinCommandLineSourceProcessor(winCommandService, configurationRetriever, connectorId).process(
				commandLineSource,
				telemetryManager
			);
		} else if (source instanceof EventLogSource eventLogSource) {
			return new EventLogSourceProcessor(winRmRequestExecutor, configurationRetriever, connectorId).process(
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

	/**
	 * Opens the files of the host: one WinRM connection, which the engine closes.
	 */
	@Override
	public FileTransport openFileTransport(final TelemetryManager telemetryManager) {
		return winRmRequestExecutor.openFileTransport(
			telemetryManager.getHostname(List.of(WinRmConfiguration.class)),
			(WinRmConfiguration) telemetryManager.getHostConfiguration().getConfigurations().get(WinRmConfiguration.class),
			telemetryManager.getRequestStats()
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
			final WinRmConfiguration winRmConfiguration = newObjectMapper().treeToValue(jsonNode, WinRmConfiguration.class);

			if (decrypt != null) {
				final char[] password = winRmConfiguration.getPassword();
				if (password != null) {
					// Decrypt the password
					winRmConfiguration.setPassword(decrypt.apply(password));
				}
			}

			return winRmConfiguration;
		} catch (Exception e) {
			final String errorMessage = String.format("Error while reading WinRm Configuration. Error: %s", e.getMessage());
			log.error(errorMessage);
			log.debug("Error while reading WinRm Configuration. Stack trace:", e);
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

	/**
	 * Closes the pooled WinRM clients.
	 */
	@Override
	public void onShutdown() {
		winRmRequestExecutor.close();
	}

	@Override
	public String executeQuery(final IConfiguration configuration, final JsonNode queryNode) throws Exception {
		final String query = queryNode.get("query").asText();
		final String queryType = queryNode.get("queryType").asText();
		final WinRmConfiguration winRmConfiguration = (WinRmConfiguration) configuration;
		final String namespace = winRmConfiguration.getNamespace();
		final String hostname = configuration.getHostname();

		if ("wmi".equals(queryType)) {
			log.warn("Hostname {} - Query type \"wmi\" is deprecated, use \"wql\".", hostname);
		} else if ("winremote".equals(queryType)) {
			log.warn("Hostname {} - Query type \"winremote\" is deprecated, use \"command\".", hostname);
		}

		return switch (queryType) {
			case "wql", "wmi" ->
				textTable(winRmRequestExecutor.executeWqlQuery(hostname, winRmConfiguration, query, namespace));
			case "command", "winremote" ->
				winRmRequestExecutor.executeWinRemoteCommand(hostname, winRmConfiguration, query, null, null, null);
			default ->
				throw new IllegalArgumentException(
					String.format("Query type %s is not supported over WinRM (supported: wql, command).", queryType)
				);
		};
	}

	private static String textTable(final ToolTable table) {
		return TextTableHelper.generateTextTable(table.columns(), table.rows());
	}

	@Override
	public List<ToolDefinition> getTools() {
		final List<ToolDefinition> tools = new ArrayList<>();
		Collections.addAll(
			tools,
			ToolDefinition.builder(
				"wql",
				"Runs a WQL query on a Windows host through WinRM and returns the result as a table."
			)
				.requiredParameter("query", "The WQL query, e.g. SELECT Name, State FROM Win32_Service")
				.parameter(
					"namespace",
					"The WMI namespace. Defaults to the host's configured namespace, root\\CIMv2 unless set."
				)
				.build(),
			ToolDefinition.builder(
				"runCommand",
				"Runs a Windows command (CMD) on a Windows host through WinRM and returns its output."
			).requiredParameter("commandLine", "The command line to run").destructive().build()
		);
		tools.addAll(
			FileTools.definitions(
				"through WinRM",
				"C:\\Windows\\System32\\drivers\\etc\\hosts",
				"C:\\inetpub\\logs\\LogFiles\\*\\*.log"
			)
		);
		return tools;
	}

	@Override
	public ToolResult executeTool(final String toolName, final IConfiguration configuration, final JsonNode arguments)
		throws Exception {
		final WinRmConfiguration winRmConfiguration = (WinRmConfiguration) configuration;
		final String hostname = configuration.getHostname();
		return switch (toolName) {
			case "wql" -> {
				if (arguments.hasNonNull("namespace")) {
					winRmConfiguration.setNamespace(arguments.get("namespace").asText());
				}
				yield winRmRequestExecutor.executeWqlQuery(
					hostname,
					winRmConfiguration,
					arguments.get("query").asText(),
					winRmConfiguration.getNamespace()
				);
			}
			case "runCommand" ->
				new ToolText(
					winRmRequestExecutor.executeWinRemoteCommand(
						hostname,
						winRmConfiguration,
						arguments.get("commandLine").asText(),
						null,
						null,
						null
					)
				);
			case FileTools.READ_FILE, FileTools.LIST_FILES -> executeFileTool(toolName, winRmConfiguration, arguments);
			default -> throw new IllegalArgumentException("Unknown WinRM tool: " + toolName);
		};
	}

	/**
	 * Runs a file tool over one WinRM connection.
	 *
	 * @param toolName           {@link FileTools#READ_FILE} or {@link FileTools#LIST_FILES}
	 * @param winRmConfiguration The configuration of the host
	 * @param arguments          The arguments of the tool
	 * @return the text of the file, or the table of the files
	 * @throws IOException When the host cannot be reached, or the file does not exist or cannot be read
	 */
	private ToolResult executeFileTool(
		final String toolName,
		final WinRmConfiguration winRmConfiguration,
		final JsonNode arguments
	) throws IOException {
		final String hostname = winRmConfiguration.getHostname();
		try (WinRmFileTransport transport = winRmRequestExecutor.openFileTransport(hostname, winRmConfiguration, null)) {
			return FileTools.execute(
				toolName,
				transport,
				arguments,
				() -> winRmRequestExecutor.readHostTime(hostname, winRmConfiguration, null)
					.orElseGet(() -> System.currentTimeMillis() / 1000),
				hostname
			);
		}
	}
}
