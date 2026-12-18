package org.metricshub.extension.snmp;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub SNMP Extension Common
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
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.helpers.TextTableHelper;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.identity.criterion.SnmpGetCriterion;
import org.metricshub.engine.connector.model.identity.criterion.SnmpGetNextCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpGetSource;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpTableSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.detection.HostTypeDetector;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.RequestStats;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolResult;
import org.metricshub.engine.tool.ToolTable;
import org.metricshub.engine.tool.ToolText;
import org.metricshub.extension.snmp.detection.SnmpGetCriterionProcessor;
import org.metricshub.extension.snmp.detection.SnmpGetNextCriterionProcessor;
import org.metricshub.extension.snmp.source.SnmpGetSourceProcessor;
import org.metricshub.extension.snmp.source.SnmpTableSourceProcessor;
import uk.co.westhawk.snmp.stack.AgentException;

/**
 * An abstract base class for SNMP protocol extensions.
 * Provides common methods and functionality for handling SNMP sources, criteria, and configurations.
 */
@Slf4j
public abstract class AbstractSnmpExtension implements IProtocolExtension {

	/**
	 * The SNMP OID value to use in the health check test
	 */
	public static final String SNMP_OID = "1.3.6.1";

	/**
	 * HOST-RESOURCES-MIB::hrSystemDate.0, the current time of the host as a DateAndTime
	 */
	static final String HR_SYSTEM_DATE_OID = "1.3.6.1.2.1.25.1.2.0";

	/**
	 * The description of the system (MIB-2 sysDescr), which names the operating system of a computer
	 */
	public static final String SYS_DESCR_OID = "1.3.6.1.2.1.1.1.0";

	public static final String GET = "get";
	public static final String GET_NEXT = "getnext";
	public static final String WALK = "walk";
	public static final String TABLE = "table";

	/**
	 * Returns the SNMP request executor used for executing SNMP requests.
	 * @return The SNMP request executor.
	 */
	protected abstract AbstractSnmpRequestExecutor getRequestExecutor();

	/**
	 * Returns the class type of the SNMP configuration.
	 * @return The SNMP configuration class type.
	 */
	protected abstract Class<? extends ISnmpConfiguration> getConfigurationClass();

	@Override
	public Set<Class<? extends Source>> getSupportedSources() {
		return Set.of(SnmpTableSource.class, SnmpGetSource.class);
	}

	@Override
	public Set<Class<? extends Criterion>> getSupportedCriteria() {
		return Set.of(SnmpGetCriterion.class, SnmpGetNextCriterion.class);
	}

	/**
	 * Reads the time of the host from <code>hrSystemDate.0</code>, when the agent implements it with its time zone.
	 */
	@Override
	public Optional<Long> getHostTime(final TelemetryManager telemetryManager) {
		final Class<? extends ISnmpConfiguration> configurationClass = getConfigurationClass();
		final ISnmpConfiguration configuration = (ISnmpConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(configurationClass);
		if (configuration == null) {
			return Optional.empty();
		}
		try {
			return parseDateAndTime(
				getRequestExecutor().executeSNMPGet(
					HR_SYSTEM_DATE_OID,
					configuration,
					telemetryManager.getHostname(List.of(configurationClass)),
					false,
					telemetryManager.getRequestStats()
				)
			);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return Optional.empty();
		} catch (Exception e) {
			return Optional.empty();
		}
	}

	/**
	 * Reads a SNMPv2-TC DateAndTime with its time zone, as the SNMP client gives it: its 11 bytes in hexadecimal
	 * (<code>07 ea 0c 0c 0a 1e 05 00 2b 01 00</code>).
	 *
	 * @param value the value of the OID
	 * @return the time in seconds since the epoch, empty when the value is not a DateAndTime with its time zone (a
	 *         date without it is a local time, of an unknown time zone)
	 */
	static Optional<Long> parseDateAndTime(final String value) {
		final String[] hexBytes = value == null ? new String[0] : value.trim().split("\\s+");
		if (hexBytes.length != 11) {
			return Optional.empty();
		}
		try {
			final int[] bytes = new int[hexBytes.length];
			for (int i = 0; i < bytes.length; i++) {
				bytes[i] = Integer.parseInt(hexBytes[i], 16);
			}
			final int sign = bytes[8] == '+' ? 1 : bytes[8] == '-' ? -1 : 0;
			if (sign == 0) {
				return Optional.empty();
			}
			return Optional.of(
				LocalDateTime.of(bytes[0] * 256 + bytes[1], bytes[2], bytes[3], bytes[4], bytes[5], bytes[6])
					.toEpochSecond(ZoneOffset.ofHoursMinutes(sign * bytes[9], sign * bytes[10]))
			);
		} catch (RuntimeException e) {
			return Optional.empty();
		}
	}

	/**
	 * The description of the system (sysDescr) names the operating system of a computer. A system that names none is
	 * a device, and Linux may also be one: many appliances run it.
	 */
	@Override
	public Set<DeviceKind> detectHostTypes(final TelemetryManager telemetryManager) {
		final ISnmpConfiguration configuration = getConfiguration(telemetryManager);
		if (configuration == null) {
			return Set.of();
		}

		final String hostname = telemetryManager.getHostname(List.of(getConfigurationClass()));
		try {
			return HostTypeDetector.fromSystemDescription(
				getRequestExecutor().executeSNMPGet(
					SYS_DESCR_OID,
					configuration,
					hostname,
					false,
					telemetryManager.getRequestStats()
				)
			);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (Exception e) {
			log.debug("Hostname {} - The SNMP probe of the host type failed.", hostname, e);
		}
		return null;
	}

	/**
	 * Sends the credential-free SNMPv3 discovery message: an answer means the agent answers. When it gets no answer
	 * (Windows SNMP Service, SNMPv3 filtered), the configured GETNEXT decides.
	 */
	@Override
	public Optional<Boolean> checkConnectivity(final TelemetryManager telemetryManager) {
		final ISnmpConfiguration configuration = getConfiguration(telemetryManager);
		if (configuration == null) {
			return Optional.empty();
		}

		final String hostname = telemetryManager.getHostname(List.of(getConfigurationClass()));
		final RequestStats requestStats = telemetryManager.getRequestStats();

		log.info(
			"Hostname {} - Checking {} connectivity. Sending an SNMPv3 discovery message without credentials.",
			hostname,
			getIdentifier()
		);
		if (
			SnmpDiscoveryProbe.answers(
				hostname,
				configuration.getPort(),
				outcome -> getRequestExecutor().recordRequest(requestStats, outcome)
			)
		) {
			return Optional.of(true);
		}

		log.info(
			"Hostname {} - Checking {} connectivity. No answer to the discovery message, sending Get Next request on {}.",
			hostname,
			getIdentifier(),
			SNMP_OID
		);
		final Throwable error = sendGetNext(configuration, hostname, telemetryManager);
		return Optional.of(error == null || AbstractSnmpRequestExecutor.isAgentAnswer(error));
	}

	/**
	 * Sends the configured GETNEXT (community or SNMPv3 user): an answer, without a value or with an error status
	 * included, means the credentials are accepted; a timeout or a usmStats Report naming an unknown user, a wrong
	 * digest or a decryption error means they are refused. Any other error gives no verdict.
	 */
	@Override
	public Optional<Boolean> checkProtocol(final TelemetryManager telemetryManager) {
		final ISnmpConfiguration configuration = getConfiguration(telemetryManager);
		if (configuration == null) {
			return Optional.empty();
		}

		final String hostname = telemetryManager.getHostname(List.of(getConfigurationClass()));

		log.info(
			"Hostname {} - Checking {} authentication. Sending Get Next request on {}.",
			hostname,
			getIdentifier(),
			SNMP_OID
		);
		final Throwable error = sendGetNext(configuration, hostname, telemetryManager);
		if (error == null) {
			return Optional.of(true);
		}
		if (
			AbstractSnmpRequestExecutor.isCredentialRefusal(error) ||
				AbstractSnmpRequestExecutor.classify(error) == RequestOutcome.TIMEOUT
		) {
			return Optional.of(false);
		}
		// An error status (genErr, noAccess...) answers the configured community or user
		return error instanceof AgentException ? Optional.of(true) : Optional.empty();
	}

	/**
	 * Returns the SNMP configuration of the host.
	 *
	 * @param telemetryManager The telemetry manager of the host.
	 * @return The SNMP configuration, or {@code null} when the host has none.
	 */
	private ISnmpConfiguration getConfiguration(final TelemetryManager telemetryManager) {
		return (ISnmpConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(getConfigurationClass());
	}

	/**
	 * Sends the GETNEXT of the protocol check with the configured community or SNMPv3 user.
	 *
	 * @param configuration    The SNMP configuration.
	 * @param hostname         The host of the SNMP agent.
	 * @param telemetryManager The telemetry manager of the host, for the request counters.
	 * @return {@code null} when the agent answered with a value or without one (noSuchName, endOfMibView), the
	 *         exception that ended the request otherwise (the cause of an {@link ExecutionException}).
	 */
	private Throwable sendGetNext(
		final ISnmpConfiguration configuration,
		final String hostname,
		final TelemetryManager telemetryManager
	) {
		try {
			getRequestExecutor().executeSNMPGetNext(
				SNMP_OID,
				configuration,
				hostname,
				true,
				telemetryManager.getRequestStats()
			);
			return null;
		} catch (ExecutionException e) {
			log.debug("Hostname {} - SNMP exception when performing a SNMP Get Next query on {}: ", hostname, SNMP_OID, e);
			return e.getCause() != null ? e.getCause() : e;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return e;
		} catch (Exception e) {
			log.debug("Hostname {} - SNMP exception when performing a SNMP Get Next query on {}: ", hostname, SNMP_OID, e);
			return e;
		}
	}

	@Override
	public SourceResult processSource(Source source, String connectorId, TelemetryManager telemetryManager) {
		final Function<TelemetryManager, ISnmpConfiguration> configurationRetriever = manager -> (ISnmpConfiguration) manager
			.getHostConfiguration()
			.getConfigurations()
			.get(getConfigurationClass());

		if (source instanceof SnmpTableSource snmpTableSource) {
			return new SnmpTableSourceProcessor(getRequestExecutor(), configurationRetriever).process(
				snmpTableSource,
				connectorId,
				telemetryManager
			);
		} else if (source instanceof SnmpGetSource snmpGetSource) {
			return new SnmpGetSourceProcessor(getRequestExecutor(), configurationRetriever).process(
				snmpGetSource,
				connectorId,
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
	public CriterionTestResult processCriterion(
		Criterion criterion,
		String connectorId,
		TelemetryManager telemetryManager,
		boolean logMode
	) {
		final Function<TelemetryManager, ISnmpConfiguration> configurationRetriever = manager -> (ISnmpConfiguration) manager
			.getHostConfiguration()
			.getConfigurations()
			.get(getConfigurationClass());

		if (criterion instanceof SnmpGetCriterion snmpGetCriterion) {
			return new SnmpGetCriterionProcessor(getRequestExecutor(), configurationRetriever, logMode).process(
				snmpGetCriterion,
				connectorId,
				telemetryManager
			);
		} else if (criterion instanceof SnmpGetNextCriterion snmpGetNextCriterion) {
			return new SnmpGetNextCriterionProcessor(getRequestExecutor(), configurationRetriever, logMode).process(
				snmpGetNextCriterion,
				connectorId,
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
	public Map<Class<? extends IConfiguration>, Set<Class<? extends Source>>> getConfigurationToSourceMapping() {
		return Map.of(getConfigurationClass(), Set.of(SnmpTableSource.class, SnmpGetSource.class));
	}

	@Override
	public boolean isSupportedConfigurationType(String configurationType) {
		return getIdentifier().equalsIgnoreCase(configurationType);
	}

	@Override
	public String executeQuery(final IConfiguration configuration, final JsonNode queryNode) {
		final ISnmpConfiguration snmpConfiguration = (ISnmpConfiguration) configuration;
		final String hostname = configuration.getHostname();
		String result = "Failed Executing SNMP query";
		final String action = queryNode.get("action").asText();
		final String oId = queryNode.get("oid").asText();

		final AbstractSnmpRequestExecutor executor = getRequestExecutor();
		try {
			switch (action.toLowerCase()) {
				case GET:
					result = executor.executeSNMPGet(oId, snmpConfiguration, hostname, false, null);
					break;
				case GET_NEXT:
					result = executor.executeSNMPGetNext(oId, snmpConfiguration, hostname, false, null);
					break;
				case WALK:
					result = executor.executeSNMPWalk(oId, snmpConfiguration, hostname, false, null);
					break;
				case TABLE:
					final String[] columns = new ObjectMapper().convertValue(queryNode.get("columns"), String[].class);
					final List<List<String>> resultList = executor.executeSNMPTable(
						oId,
						columns,
						snmpConfiguration,
						hostname,
						false,
						null
					);
					result = TextTableHelper.generateTextTable(columns, resultList);
					break;
				default:
					throw new IllegalArgumentException(String.format("Hostname %s - Invalid SNMP Operation", hostname));
			}
		} catch (Exception e) {
			log.debug("Hostname {} - Error while executing SNMP {} query. Message: {}", hostname, action, e);
		}
		return result;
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
	public List<ToolDefinition> getTools() {
		return List.of(
			ToolDefinition.builder("get", "Reads one SNMP OID on a host (SNMP GET).")
				.requiredParameter("oid", "The OID, e.g. 1.3.6.1.2.1.1.1.0")
				.build(),
			ToolDefinition.builder("getNext", "Reads the OID following the given one on a host (SNMP GETNEXT).")
				.requiredParameter("oid", "The OID, e.g. 1.3.6.1.2.1.1")
				.build(),
			ToolDefinition.builder("walk", "Walks an SNMP subtree on a host and returns every OID and value under it.")
				.requiredParameter("oid", "The root OID of the subtree, e.g. 1.3.6.1.2.1.2.2")
				.build(),
			ToolDefinition.builder("table", "Reads an SNMP table on a host and returns the selected columns as a table.")
				.requiredParameter("oid", "The OID of the table, e.g. 1.3.6.1.2.1.2.2.1")
				.requiredParameter("columns", "Comma-separated column numbers to select, ID for the row index, e.g. ID,2,8")
				.build()
		);
	}

	@Override
	public ToolResult executeTool(final String toolName, final IConfiguration configuration, final JsonNode arguments)
		throws Exception {
		final ISnmpConfiguration snmpConfiguration = (ISnmpConfiguration) configuration;
		final String hostname = configuration.getHostname();
		final AbstractSnmpRequestExecutor executor = getRequestExecutor();
		final String oid = arguments.path("oid").asText();
		return switch (toolName) {
			case GET -> new ToolText(done(executor.executeSNMPGet(oid, snmpConfiguration, hostname, false, null)));
			case "getNext" -> new ToolText(done(executor.executeSNMPGetNext(oid, snmpConfiguration, hostname, false, null)));
			// A text, not a table of OID, type and value: a value may hold tabs and line breaks
			case WALK -> new ToolText(done(executor.executeSNMPWalk(oid, snmpConfiguration, hostname, false, null)));
			case TABLE -> {
				final String[] columns = Stream.of(arguments.path("columns").asText().split(","))
					.map(String::trim)
					.filter(s -> !s.isEmpty())
					.toArray(String[]::new);
				yield new ToolTable(
					List.of(columns),
					done(executor.executeSNMPTable(oid, columns, snmpConfiguration, hostname, false, null))
				);
			}
			default -> throw new IllegalArgumentException("Unknown SNMP tool: " + toolName);
		};
	}

	/**
	 * The text of an answer: an OID without a value (noSuchName, noSuchObject, noSuchInstance, endOfMibView) is an
	 * empty text, the failures of the request are thrown by the executor.
	 *
	 * @param result what the request executor returned, {@code null} for an OID without a value
	 * @return the result, an empty text for {@code null}
	 */
	private static String done(final String result) {
		return result == null ? "" : result;
	}

	/**
	 * The rows of an answer, see {@link #done(String)}.
	 *
	 * @param result what the request executor returned, {@code null} for no value
	 * @return the rows, none for {@code null}
	 */
	private static List<List<String>> done(final List<List<String>> result) {
		return result == null ? List.of() : result;
	}
}
