package org.metricshub.extension.ipmi;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Ipmi Extension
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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.helpers.LoggingHelper;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.identity.criterion.IpmiCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.IpmiRawSource;
import org.metricshub.engine.connector.model.monitor.task.source.IpmiSelSource;
import org.metricshub.engine.connector.model.monitor.task.source.IpmiSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.deserialization.TimeDeserializer;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.extension.recorder.AbstractRecorder;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.ConnectorNamespace;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.RequestStats;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolResult;
import org.metricshub.engine.tool.ToolTable;
import org.metricshub.engine.tool.ToolText;
import org.metricshub.extension.ipmi.IpmiRequestExecutor.SelRead;
import org.metricshub.ipmi.client.BmcCapabilities;
import org.metricshub.ipmi.client.IpmiAuthenticationException;
import org.metricshub.ipmi.client.IpmiClientException;
import org.metricshub.ipmi.client.IpmiConnectionException;
import org.metricshub.ipmi.client.IpmiTimeoutException;
import org.metricshub.ipmi.client.SelEntry;
import org.metricshub.ipmi.core.coding.commands.chassis.PowerCommand;
import org.metricshub.ipmi.core.coding.payload.CompletionCode;
import org.metricshub.ipmi.core.coding.payload.lan.IPMIException;
import org.metricshub.ipmi.core.connection.Ipmi20UnsupportedException;

/**
 * The IpmiExtension class implements the IProtocolExtension interface to provide support for the IPMI (Intelligent Platform Management Interface) protocol in the MetricsHub engine.
 */
@Slf4j
public class IpmiExtension implements IProtocolExtension {

	/**
	 * The identifier for the Ipmi protocol.
	 */
	public static final String IDENTIFIER = "ipmi";

	/**
	 * The power actions of the chassis query, in the wording of the ipmi-java CLI
	 */
	private static final Map<String, PowerCommand> POWER_COMMANDS = Map.of(
		"on",
		PowerCommand.PowerUp,
		"off",
		PowerCommand.PowerDown,
		"cycle",
		PowerCommand.PowerCycle,
		"reset",
		PowerCommand.HardReset,
		"soft",
		PowerCommand.SoftShutdown,
		"diag",
		PowerCommand.DiagnosticInterrupt
	);

	/**
	 * How long the chassis identify stays on when the query gives no duration
	 */
	private static final String DEFAULT_IDENTIFY_SECONDS = "15";

	private IpmiRequestExecutor ipmiRequestExecutor = new IpmiRequestExecutor();

	@Override
	public boolean isValidConfiguration(IConfiguration configuration) {
		return configuration instanceof IpmiConfiguration;
	}

	@Override
	public Set<Class<? extends Source>> getSupportedSources() {
		return Set.of(IpmiSource.class, IpmiSelSource.class, IpmiRawSource.class);
	}

	@Override
	public Map<Class<? extends IConfiguration>, Set<Class<? extends Source>>> getConfigurationToSourceMapping() {
		return Map.of(IpmiConfiguration.class, getSupportedSources());
	}

	@Override
	public Set<Class<? extends Criterion>> getSupportedCriteria() {
		return Set.of(IpmiCriterion.class);
	}

	/**
	 * Asks the BMC for its authentication capabilities (Get Channel Authentication Capabilities, then Get Channel
	 * Cipher Suites), sessionless requests without credentials: any answer of the BMC, an error included, means the
	 * BMC answers; a timeout or a connection error means it does not; any other error gives no verdict. A
	 * {@link IpmiConfiguration#isSkipAuth() skipAuth} BMC is not asked: the option is for BMCs whose sessions are
	 * opened without these requests, so {@link #checkProtocol(TelemetryManager)} keeps its legacy meaning there.
	 */
	@Override
	public Optional<Boolean> checkConnectivity(final TelemetryManager telemetryManager) {
		final IpmiConfiguration ipmiConfiguration = (IpmiConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(IpmiConfiguration.class);

		if (ipmiConfiguration == null || ipmiConfiguration.isSkipAuth()) {
			return Optional.empty();
		}

		// Retrieve the hostname from the IpmiConfiguration, otherwise from the telemetryManager
		final String hostname = telemetryManager.getHostname(List.of(IpmiConfiguration.class));

		log.info(
			"Hostname {} - Checking IPMI connectivity. Sending a sessionless 'Get Channel Authentication Capabilities' request.",
			hostname
		);

		try {
			final BmcCapabilities capabilities = send(
				telemetryManager,
				() -> ipmiRequestExecutor.checkCapabilities(hostname, ipmiConfiguration)
			);
			log.debug("Hostname {} - IPMI capabilities: {}", hostname, capabilities);
			return Optional.of(true);
		} catch (IpmiTimeoutException | IpmiConnectionException e) {
			log.debug("Hostname {} - The BMC does not answer the IPMI capabilities request: ", hostname, e);
			return Optional.of(false);
		} catch (Exception e) {
			log.debug("Hostname {} - IPMI exception when requesting the capabilities of the BMC: ", hostname, e);
			// An error completion code, or a reply without IPMI 2.0 support, is an answer
			return cause(e, IPMIException.class) != null || cause(e, Ipmi20UnsupportedException.class) != null
				? Optional.of(true)
				: Optional.empty();
		}
	}

	/**
	 * Checks the credentials with one light request in a session (Get Chassis Status): {@code true} when it succeeds,
	 * {@code false} when the BMC refuses the login, no verdict on any other error. Without the connectivity probe
	 * ({@link IpmiConfiguration#isSkipAuth() skipAuth}), this is the legacy check: {@code false} on any error.
	 */
	@Override
	public Optional<Boolean> checkProtocol(final TelemetryManager telemetryManager) {
		final IpmiConfiguration ipmiConfiguration = (IpmiConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(IpmiConfiguration.class);

		if (ipmiConfiguration == null) {
			return Optional.empty();
		}

		// Retrieve the hostname from the IpmiConfiguration, otherwise from the telemetryManager
		final String hostname = telemetryManager.getHostname(List.of(IpmiConfiguration.class));

		log.info(
			"Hostname {} - Checking the IPMI credentials. Sending a IPMI 'Get Chassis Status' request in a session.",
			hostname
		);

		try {
			send(telemetryManager, () -> ipmiRequestExecutor.executeIpmiDetection(hostname, ipmiConfiguration));
			return Optional.of(true);
		} catch (Exception e) {
			log.debug("Hostname {} - IPMI exception when checking the credentials: ", hostname, e);
			return ipmiConfiguration.isSkipAuth() || refusedLogin(e) ? Optional.of(false) : Optional.empty();
		}
	}

	/**
	 * Reads the time of the BMC: its SEL time, in UTC.
	 */
	@Override
	public Optional<Long> getHostTime(final TelemetryManager telemetryManager) {
		final IpmiConfiguration ipmiConfiguration = (IpmiConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(IpmiConfiguration.class);
		if (ipmiConfiguration == null) {
			return Optional.empty();
		}
		final String hostname = telemetryManager.getHostname(List.of(IpmiConfiguration.class));
		try {
			return send(telemetryManager, () -> ipmiRequestExecutor.executeIpmiSelTime(hostname, ipmiConfiguration));
		} catch (Exception e) {
			log.debug("Hostname {} - Unable to read the time of the BMC: {}", hostname, e.getMessage());
			return Optional.empty();
		}
	}

	/**
	 * IPMI over the network is the interface of a baseboard management controller.
	 */
	@Override
	public Set<DeviceKind> detectHostTypes(final TelemetryManager telemetryManager) {
		return Set.of(DeviceKind.OOB);
	}

	/**
	 * @param exception The error of a request
	 * @return whether the error, or one of its causes, is a login refused by the BMC. ipmi-java reports a BMC that
	 *         has no session left for the role as a refused login: it is not one.
	 */
	private static boolean refusedLogin(final Throwable exception) {
		final IpmiAuthenticationException refused = cause(exception, IpmiAuthenticationException.class);
		return refused != null && refused.statusCode() != CompletionCode.InsufficientResourcesForRole;
	}

	/**
	 * @param <T>       The type of the cause
	 * @param exception The error of a request
	 * @param type      The type of the cause
	 * @return the error, or the first of its causes, of the given type, {@code null} when there is none
	 */
	private static <T extends Throwable> T cause(final Throwable exception, final Class<T> type) {
		for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
			if (type.isInstance(cause)) {
				return type.cast(cause);
			}
		}
		return null;
	}

	@Override
	public SourceResult processSource(Source source, String connectorId, TelemetryManager telemetryManager) {
		final IpmiConfiguration ipmiConfiguration = (IpmiConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(IpmiConfiguration.class);

		if (ipmiConfiguration == null) {
			return SourceResult.failed("IPMI-over-LAN: IPMI is not configured on the host.");
		}

		// Retrieve the hostname from the IpmiConfiguration, otherwise from the telemetryManager
		final String hostname = telemetryManager.getHostname(List.of(IpmiConfiguration.class));

		try {
			if (source instanceof IpmiRawSource rawSource) {
				return processRawSource(rawSource, hostname, ipmiConfiguration, telemetryManager);
			}
			if (source instanceof IpmiSelSource selSource) {
				return processSelSource(selSource, connectorId, hostname, ipmiConfiguration, telemetryManager);
			}

			final String result = send(
				telemetryManager,
				() -> ipmiRequestExecutor.executeIpmiGetSensors(hostname, ipmiConfiguration)
			);

			if (result != null) {
				record(telemetryManager, IpmiRecorder.GET_SENSORS_REQUEST, null, result);
				return SourceResult.ofText(result);
			}
			return SourceResult.failed("IPMI-over-LAN: no result.");
		} catch (Exception e) {
			LoggingHelper.logSourceError(connectorId, source.getKey(), "IPMI-over-LAN", hostname, e);
			return SourceResult.failed("IPMI-over-LAN", e);
		}
	}

	/**
	 * Sends the raw command of the source and returns its one-row table: {@code completionCode;data}.
	 *
	 * @param source            The ipmiRaw source
	 * @param hostname          The host name or IP address of the BMC
	 * @param ipmiConfiguration The IPMI configuration of the host
	 * @param telemetryManager  The telemetry manager, for the recording directory
	 * @return the one-row table
	 */
	private SourceResult processRawSource(
		final IpmiRawSource source,
		final String hostname,
		final IpmiConfiguration ipmiConfiguration,
		final TelemetryManager telemetryManager
	) {
		// Decodes the request first: a source that does not hold valid numbers sends nothing and counts nothing
		final String rawQuery = IpmiRequestExecutor.rawQuery(source);
		final String result = send(
			telemetryManager,
			() -> ipmiRequestExecutor.executeIpmiRaw(hostname, ipmiConfiguration, source),
			IpmiExtension::rawOutcome
		);
		record(telemetryManager, IpmiRecorder.RAW_REQUEST, rawQuery, result);
		return SourceResult.ofTable(List.of(IpmiResultConverter.rawRow(result)));
	}

	/**
	 * Returns the SEL entries added since the previous poll of the source, at most {@code maxEventsPerPoll} of
	 * them (the others wait for the next poll), and none on the first poll, which only locates the end of the log.
	 *
	 * @param source            The ipmiSel source
	 * @param connectorId       The connector, whose namespace keeps the cursor
	 * @param hostname          The host name or IP address of the BMC
	 * @param ipmiConfiguration The IPMI configuration of the host
	 * @param telemetryManager  The telemetry manager, for the cursor and the recording directory
	 * @return the table of new entries
	 */
	private SourceResult processSelSource(
		final IpmiSelSource source,
		final String connectorId,
		final String hostname,
		final IpmiConfiguration ipmiConfiguration,
		final TelemetryManager telemetryManager
	) {
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(connectorId);
		final String sourceKey = source.getKey();
		// The last entry returned, empty when the log was empty, null before the first poll
		@SuppressWarnings("unchecked")
		final Optional<SelEntry> cursor = (Optional<SelEntry>) namespace.getSourceCursor(sourceKey);

		if (cursor == null) {
			// The first poll locates the end of the log without reading it, and reports no backlog
			final Optional<SelEntry> end = send(
				telemetryManager,
				() -> ipmiRequestExecutor.executeIpmiSelEnd(hostname, ipmiConfiguration)
			);
			namespace.setSourceCursor(sourceKey, end);
			log.info(
				"Hostname {} - First IPMI SEL poll of source {}: cursor at record {}",
				hostname,
				sourceKey,
				end.map(SelEntry::id).orElse(0)
			);
			record(telemetryManager, IpmiRecorder.GET_SEL_REQUEST, null, "");
			return SourceResult.empty();
		}

		final SelRead read = send(
			telemetryManager,
			() -> ipmiRequestExecutor.executeIpmiSel(
				hostname,
				ipmiConfiguration,
				cursor.orElse(null),
				true,
				source.getMaxEventsPerPoll()
			)
		);
		final List<SelEntry> entries = read.entries();
		final int cursorId = cursor.map(SelEntry::id).orElse(0);

		if (cursorId > 0 && !entries.isEmpty() && entries.get(0).id() <= cursorId) {
			log.info(
				"Hostname {} - The IPMI System Event Log was cleared since the previous poll of source {}: reading it from its first entry.",
				hostname,
				sourceKey
			);
		}

		// The cursor stops at the last entry returned: the read stops at maxEventsPerPoll, the next poll goes on
		if (!entries.isEmpty()) {
			namespace.setSourceCursor(sourceKey, Optional.of(entries.get(entries.size() - 1)));
		}

		log.info(
			"Hostname {} - IPMI SEL poll of source {}: {} entries returned, cursor at record {}",
			hostname,
			sourceKey,
			entries.size(),
			entries.isEmpty() ? cursorId : entries.get(entries.size() - 1).id()
		);

		final List<List<String>> rows = IpmiResultConverter.convertSel(entries, read.sensors());
		record(
			telemetryManager,
			IpmiRecorder.GET_SEL_REQUEST,
			null,
			SourceResult.tableToCsv(rows, AbstractRecorder.CSV_SEPARATOR, true)
		);
		return SourceResult.ofTable(rows);
	}

	/**
	 * Records a response when a recording session is on.
	 *
	 * @param telemetryManager The telemetry manager, for the recording directory
	 * @param requestType      The request type
	 * @param query            The request bytes of a raw command, {@code null} otherwise
	 * @param response         The response
	 */
	private static void record(
		final TelemetryManager telemetryManager,
		final String requestType,
		final String query,
		final String response
	) {
		final String recordOutputDirectory = telemetryManager.getRecordOutputDirectory();
		if (recordOutputDirectory != null && !recordOutputDirectory.isBlank()) {
			IpmiRecorder.getInstance(recordOutputDirectory).record(requestType, query, response);
		}
	}

	/**
	 * Sends one request of the resource, completed when it returns: see {@link #send(TelemetryManager, Supplier, Function)}.
	 *
	 * @param <T>              The type of the result
	 * @param telemetryManager The telemetry manager of the resource, which counts the request
	 * @param request          The executor call: one IPMI session
	 * @return the result of the request
	 */
	private static <T> T send(final TelemetryManager telemetryManager, final Supplier<T> request) {
		return send(telemetryManager, request, result -> RequestOutcome.COMPLETED);
	}

	/**
	 * Sends one request of the resource and counts its outcome in the request statistics of the resource, as soon as
	 * the request returns or throws: before its result is recorded or converted, and before an error becomes an empty
	 * result. A timeout of ipmi-java, or an interrupted wait (the engine cancelling the request on its deadline), is a
	 * timeout, and so is any error thrown while the thread is interrupted; any other error, a malformed answer of the
	 * BMC included, is a failure. A thread that was already interrupted (an expired deadline of its job) when the
	 * request began sends nothing and counts nothing: an {@link IpmiClientException} caused by an
	 * {@link InterruptedException} is thrown, the interrupt status is kept.
	 *
	 * @param <T>              The type of the result
	 * @param telemetryManager The telemetry manager of the resource, which counts the request
	 * @param request          The executor call: one IPMI session
	 * @param outcome          The outcome of a result
	 * @return the result of the request
	 */
	private static <T> T send(
		final TelemetryManager telemetryManager,
		final Supplier<T> request,
		final Function<T, RequestOutcome> outcome
	) {
		final RequestStats requestStats = telemetryManager.getRequestStats();
		// A caller already interrupted (an expired deadline of its job) must not start a request it will not wait for:
		// ipmi-java submits the request to its worker before it waits
		// ponytail: an interrupt that comes after this check but before the ipmi-java worker starts the request counts a
		// timeout for a request never sent; only ipmi-java knows (a start gate there, like ThreadHelper.StartGate)
		if (Thread.currentThread().isInterrupted()) {
			throw new IpmiClientException("Interrupted before the IPMI request started", new InterruptedException());
		}
		final T result;
		try {
			result = request.get();
		} catch (IpmiTimeoutException e) {
			requestStats.record(IDENTIFIER, RequestOutcome.TIMEOUT);
			throw e;
		} catch (RuntimeException e) {
			// ipmi-java gives up a SEL, sensor or FRU read interrupted by the deadline with an exception without cause:
			// the interrupt status of the thread is the signal
			requestStats.record(
				IDENTIFIER,
				Thread.currentThread().isInterrupted() ? RequestOutcome.TIMEOUT : RequestOutcome.of(e)
			);
			throw e;
		}
		requestStats.record(IDENTIFIER, outcome.apply(result));
		return result;
	}

	/**
	 * @param result The result of a raw command: {@code completionCode;data}, see {@link IpmiResultConverter#rawRow(String)}
	 * @return completed when the BMC answered with the completion code 00, failed on an error completion code
	 */
	private static RequestOutcome rawOutcome(final String result) {
		return result != null && "00".equals(IpmiResultConverter.rawRow(result).get(0))
			? RequestOutcome.COMPLETED
			: RequestOutcome.FAILED;
	}

	@Override
	public CriterionTestResult processCriterion(
		Criterion criterion,
		String connectorId,
		TelemetryManager telemetryManager,
		boolean logMode
	) {
		final IpmiConfiguration configuration = (IpmiConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(IpmiConfiguration.class);

		if (configuration == null) {
			if (logMode) {
				log.debug(
					"Hostname {} - The IPMI credentials are not configured for this host. Cannot process IPMI-over-LAN detection.",
					telemetryManager.getHostname()
				);
			}
			return CriterionTestResult.empty();
		}

		// Retrieve the hostname from the IpmiConfiguration, otherwise from the telemetryManager
		final String hostname = telemetryManager.getHostname(List.of(IpmiConfiguration.class));

		try {
			final String result = send(
				telemetryManager,
				() -> ipmiRequestExecutor.executeIpmiDetection(hostname, configuration)
			);
			if (result == null) {
				return CriterionTestResult.builder()
					.message("Received <null> result after connecting to the IPMI BMC chip with the IPMI-over-LAN interface.")
					.build();
			}

			record(telemetryManager, IpmiRecorder.IPMI_DETECTION_REQUEST, null, result);

			return CriterionTestResult.builder()
				.result(result)
				.message("Successfully connected to the IPMI BMC chip with the IPMI-over-LAN interface.")
				.success(true)
				.build();
		} catch (final Exception e) {
			// NOSONAR on interruption
			final String message = String.format(
				"Hostname %s - Cannot execute IPMI-over-LAN command to get the chassis status. Exception: %s",
				hostname,
				e.getMessage()
			);
			if (logMode) {
				log.error(message);
				log.debug(message, e);
			}
			return CriterionTestResult.builder().message(message).build();
		}
	}

	@Override
	public boolean isSupportedConfigurationType(String configurationType) {
		return IDENTIFIER.equalsIgnoreCase(configurationType);
	}

	@Override
	public IConfiguration buildConfiguration(String configurationType, JsonNode jsonNode, UnaryOperator<char[]> decrypt)
		throws InvalidConfigurationException {
		try {
			final IpmiConfiguration ipmiConfiguration = newObjectMapper().treeToValue(jsonNode, IpmiConfiguration.class);

			if (decrypt != null) {
				final char[] password = ipmiConfiguration.getPassword();
				if (password != null) {
					// Decrypt the password
					ipmiConfiguration.setPassword(decrypt.apply(password));
				}
			}

			return ipmiConfiguration;
		} catch (Exception e) {
			final String errorMessage = String.format("Error while reading IPMI Configuration. Error: %s", e.getMessage());
			log.error(errorMessage);
			log.debug("Error while reading IPMI Configuration. Stack trace:", e);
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
			IpmiRecorder.flushAndRemoveInstance(recordOutputDirectory);
		}
	}

	/**
	 * Runs the query of the MCP tool or the CLI: {@code sensors} (the default, the chassis status, FRUs and
	 * sensors text), {@code sel} (the System Event Log as CSV with a header line, the entries of the last
	 * {@code since} duration or the whole log), {@code raw} (a raw command with {@code netFn}, {@code command}
	 * and {@code data}) or {@code chassis} (an {@code action}: {@code status}, {@code on}, {@code off},
	 * {@code cycle}, {@code reset}, {@code soft}, {@code diag} or {@code identify} with {@code seconds}).
	 *
	 * @param configuration The IPMI configuration of the host
	 * @param query         The query, {@code null} for the sensors
	 * @return the result text
	 * @throws Exception If the query is unknown or the BMC fails it
	 */
	@Override
	public String executeQuery(final IConfiguration configuration, final JsonNode query) throws Exception {
		final String hostname = configuration.getHostname();
		final IpmiConfiguration ipmiConfiguration = (IpmiConfiguration) configuration;
		final String type = text(query, "query");
		return switch (type == null ? "sensors" : type.trim().toLowerCase()) {
			case "sensors" -> ipmiRequestExecutor.executeIpmiGetSensors(hostname, ipmiConfiguration);
			case "sel" ->
				IpmiResultConverter.SEL_HEADER +
					NEW_LINE +
					SourceResult.tableToCsv(
						selRows(hostname, ipmiConfiguration, text(query, "since")),
						IpmiResultConverter.SEPARATOR,
						true
					);
			case "raw" ->
				ipmiRequestExecutor.executeIpmiRaw(
					hostname,
					ipmiConfiguration,
					IpmiRawSource.builder()
						.netFn(text(query, "netFn"))
						.command(text(query, "command"))
						.data(text(query, "data"))
						.build()
				);
			case "chassis" -> chassisQuery(hostname, ipmiConfiguration, text(query, "action"), text(query, "seconds"));
			default ->
				throw new IllegalArgumentException("Unknown IPMI query '" + type + "': expected sensors, sel, raw or chassis");
		};
	}

	/**
	 * Reads the System Event Log for a query.
	 *
	 * @param hostname          The host name or IP address of the BMC
	 * @param ipmiConfiguration The IPMI configuration of the host
	 * @param since             A duration ({@code 30m}, {@code 1h}, {@code 2d}, or seconds) to keep only the entries
	 *                          logged since then; {@code null} or blank for the whole log
	 * @return one row per entry, with the columns of {@link IpmiResultConverter#SEL_HEADER}
	 */
	private List<List<String>> selRows(
		final String hostname,
		final IpmiConfiguration ipmiConfiguration,
		final String since
	) {
		final SelRead read = ipmiRequestExecutor.executeIpmiSel(hostname, ipmiConfiguration, null, true, 0);
		List<SelEntry> entries = read.entries();
		if (since != null && !since.isBlank()) {
			// On the clock of the BMC, which dates the entries. An entry logged before the BMC had the time cannot be
			// dated: it is left out
			final Instant from = bmcTime(hostname, ipmiConfiguration).minusSeconds(
				TimeDeserializer.interpretValueOf(since.trim())
			);
			entries = entries.stream().filter(entry -> entry.timestamp().map(from::isBefore).orElse(false)).toList();
		}
		return IpmiResultConverter.convertSel(entries, read.sensors());
	}

	/**
	 * @param hostname          The host name or IP address of the BMC
	 * @param ipmiConfiguration The IPMI configuration of the host
	 * @return the time of the BMC, the time of the collector when the BMC does not tell it
	 */
	private Instant bmcTime(final String hostname, final IpmiConfiguration ipmiConfiguration) {
		try {
			return ipmiRequestExecutor.executeIpmiSelTime(hostname, ipmiConfiguration)
				.map(Instant::ofEpochSecond)
				.orElseGet(Instant::now);
		} catch (IpmiClientException e) {
			log.debug("Hostname {} - Unable to read the time of the BMC: {}", hostname, e.getMessage());
			return Instant.now();
		}
	}

	/**
	 * Runs a chassis action for a query.
	 *
	 * @param hostname          The host name or IP address of the BMC
	 * @param ipmiConfiguration The IPMI configuration of the host
	 * @param action            {@code status} (the default), a power command ({@code on}, {@code off},
	 *                          {@code cycle}, {@code reset}, {@code soft}, {@code diag}) or {@code identify}
	 * @param seconds           For {@code identify}: how long the LED stays on (default 15), {@code 0} to turn it
	 *                          off, {@code forever} until turned off
	 * @return the power state after a power command, or what was done
	 */
	private String chassisQuery(
		final String hostname,
		final IpmiConfiguration ipmiConfiguration,
		final String action,
		final String seconds
	) {
		final String resolvedAction = action == null || action.isBlank() ? "status" : action.trim().toLowerCase();
		if ("identify".equals(resolvedAction)) {
			final String duration = seconds == null || seconds.isBlank() ? DEFAULT_IDENTIFY_SECONDS : seconds.trim();
			final boolean forever = "forever".equalsIgnoreCase(duration);
			return ipmiRequestExecutor.executeIpmiChassisIdentify(
				hostname,
				ipmiConfiguration,
				forever ? 0 : Integer.parseInt(duration),
				forever
			);
		}
		final PowerCommand command = POWER_COMMANDS.get(resolvedAction);
		if (command != null) {
			return ipmiRequestExecutor.executeIpmiChassisControl(hostname, ipmiConfiguration, command);
		}
		if ("status".equals(resolvedAction)) {
			return ipmiRequestExecutor.executeIpmiDetection(hostname, ipmiConfiguration);
		}
		throw new IllegalArgumentException(
			"Unknown IPMI chassis action '" + action + "': expected status, on, off, cycle, reset, soft, diag or identify"
		);
	}

	/**
	 * @param query The query node, possibly {@code null}
	 * @param field The field name
	 * @return the text of the field, {@code null} when absent
	 */
	private static String text(final JsonNode query, final String field) {
		return query != null && query.hasNonNull(field) ? query.get(field).asText() : null;
	}

	@Override
	public List<ToolDefinition> getTools() {
		return List.of(
			ToolDefinition.builder("sensors", "Reads the chassis status, the FRUs and the sensors of a server through IPMI.")
				.build(),
			ToolDefinition.builder(
				"sel",
				"Reads the System Event Log of a server through IPMI, as a table. Reading a large log takes" +
					" several seconds per hundred entries: raise the timeout accordingly."
			)
				.parameter(
					"since",
					"Only the entries of the last duration on the clock of the BMC, e.g. 30m, 1h, 2d, or seconds." +
						" Default: the whole log."
				)
				.build(),
			ToolDefinition.builder("chassisStatus", "Reads the power state of a server's chassis through IPMI.").build(),
			ToolDefinition.builder(
				"chassisAction",
				"Acts on a server's chassis through IPMI: powers it on, off, cycles or resets it, requests a soft shutdown" +
					" or a diagnostic interrupt, or lights the identify LED."
			)
				.requiredParameter("action", "One of on, off, cycle, reset, soft, diag or identify")
				.parameter(
					"seconds",
					"For identify: how long the LED stays on in seconds (default 15), 0 to turn it off, or forever"
				)
				.destructive()
				.build(),
			ToolDefinition.builder(
				"raw",
				"Sends one raw IPMI command to a server's BMC and returns completionCode;data in hex."
			)
				.requiredParameter("netFn", "The network function, decimal or 0x hex, e.g. 0x06")
				.requiredParameter("command", "The command byte, e.g. 0x01")
				.parameter("data", "The request bytes separated with spaces, e.g. 0x00 0x01")
				.destructive()
				.build()
		);
	}

	@Override
	public ToolResult executeTool(final String toolName, final IConfiguration configuration, final JsonNode arguments)
		throws Exception {
		if ("sel".equals(toolName)) {
			return new ToolTable(
				List.of(IpmiResultConverter.SEL_HEADER.split(IpmiResultConverter.SEPARATOR)),
				selRows(configuration.getHostname(), (IpmiConfiguration) configuration, text(arguments, "since"))
			);
		}
		// The other tools return a text: the sensors come as lines of several layouts, one per kind of line
		final ObjectNode query = JsonNodeFactory.instance.objectNode();
		if (arguments instanceof ObjectNode argumentsNode) {
			query.setAll(argumentsNode);
		}
		switch (toolName) {
			case "sensors", "raw" -> query.put("query", toolName);
			case "chassisStatus" -> query.put("query", "chassis").put("action", "status");
			case "chassisAction" -> query.put("query", "chassis");
			default -> throw new IllegalArgumentException("Unknown IPMI tool: " + toolName);
		}
		return new ToolText(executeQuery(configuration, query));
	}
}
