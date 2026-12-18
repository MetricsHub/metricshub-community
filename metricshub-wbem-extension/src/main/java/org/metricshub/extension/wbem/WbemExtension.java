package org.metricshub.extension.wbem;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Wbem Extension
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.helpers.NetworkHelper;
import org.metricshub.engine.common.helpers.TextTableHelper;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.identity.criterion.WbemCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.WbemSource;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolResult;
import org.metricshub.engine.tool.ToolTable;

/**
 * The {@code WbemExtension} class implements the {@link IProtocolExtension} interface to provide
 * support for the Web-Based Enterprise Management (WBEM) protocol in the MetricsHub engine.
 * It includes methods for validating configurations, processing criteria and sources, and performing protocol health checks.
 */
@Slf4j
public class WbemExtension implements IProtocolExtension {

	/**
	 * INTEROP WBEM namespace
	 */
	private static final String INTEROP_LOWER_CASE = "interop";

	/**
	 * Namespaces queried by the WBEM credentials check
	 */
	public static final List<String> WBEM_UP_TEST_NAMESPACES = List.of(
		"root/Interop",
		INTEROP_LOWER_CASE,
		"root/PG_Interop",
		"PG_Interop"
	);

	/**
	 * WQL query of the WBEM credentials check
	 */
	public static final String WBEM_TEST_QUERY = "SELECT Name FROM CIM_NameSpace";

	/**
	 * The current time of the host, which the WBEM client gives in milliseconds since the epoch
	 */
	static final String TIME_QUERY = "SELECT LocalDateTime FROM CIM_OperatingSystem";

	/**
	 * The namespace of {@link #TIME_QUERY}
	 */
	static final String TIME_NAMESPACE = "root/cimv2";

	/**
	 * The identifier for the Wbem protocol.
	 */
	public static final String IDENTIFIER = "wbem";

	private WbemRequestExecutor wbemRequestExecutor;

	/**
	 * Creates a new instance of the {@link WbemExtension} implementation.
	 */
	public WbemExtension() {
		wbemRequestExecutor = new WbemRequestExecutor();
	}

	@Override
	public boolean isValidConfiguration(IConfiguration configuration) {
		return configuration instanceof WbemConfiguration;
	}

	@Override
	public Set<Class<? extends Source>> getSupportedSources() {
		return Set.of(WbemSource.class);
	}

	@Override
	public Map<Class<? extends IConfiguration>, Set<Class<? extends Source>>> getConfigurationToSourceMapping() {
		return Map.of(WbemConfiguration.class, Set.of(WbemSource.class));
	}

	@Override
	public Set<Class<? extends Criterion>> getSupportedCriteria() {
		return Set.of(WbemCriterion.class);
	}

	/**
	 * Sends {@code POST /cimom} without credentials: any HTTP answer (a 401, or a 200 from a Dell EMC Unity) means
	 * the CIM server answers.
	 */
	@Override
	public Optional<Boolean> checkConnectivity(final TelemetryManager telemetryManager) {
		final WbemConfiguration wbemConfiguration = (WbemConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(WbemConfiguration.class);

		if (wbemConfiguration == null) {
			return Optional.empty();
		}

		final String hostname = telemetryManager.getHostname(List.of(WbemConfiguration.class));

		// The same URL as the WBEM queries (WbemRequestExecutor.doWbemQuery), on /cimom
		final URI uri;
		try {
			uri = new URI(
				String.format("%s://%s:%d/cimom", wbemConfiguration.getProtocol(), hostname, wbemConfiguration.getPort())
			);
		} catch (URISyntaxException e) {
			// Nothing was sent: no verdict
			log.debug("Hostname {} - Checking WBEM connectivity. Invalid hostname: ", hostname, e);
			return Optional.empty();
		}

		log.info("Hostname {} - Checking WBEM connectivity. Sending POST {} without credentials.", hostname, uri);

		try {
			final int status = NetworkHelper.postWithoutCredentials(uri, wbemConfiguration.getTimeout() * 1000, true);
			WbemRequestExecutor.record(telemetryManager.getRequestStats(), RequestOutcome.COMPLETED);
			log.debug("Hostname {} - Checking WBEM connectivity. HTTP status {}.", hostname, status);
			return Optional.of(true);
		} catch (IOException e) {
			// A probe cancelled before it started sent nothing
			if (!ThreadHelper.neverStarted(e)) {
				WbemRequestExecutor.record(telemetryManager.getRequestStats(), RequestOutcome.of(e));
			}
			log.debug("Hostname {} - Checking WBEM connectivity. No answer to POST {}: ", hostname, uri, e);
			return Optional.of(false);
		}
	}

	/**
	 * Reads the time of the host from <code>CIM_OperatingSystem.LocalDateTime</code>.
	 */
	@Override
	public Optional<Long> getHostTime(final TelemetryManager telemetryManager) {
		final WbemConfiguration wbemConfiguration = (WbemConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(WbemConfiguration.class);
		if (wbemConfiguration == null) {
			return Optional.empty();
		}
		// ponytail: root/cimv2 only (Windows, ESXi, OpenPegasus); a storage array whose operating system is in its
		// vendor namespace gets no offset, try the namespaces its connectors detected if one is needed
		try {
			final List<List<String>> result = wbemRequestExecutor.executeWbem(
				telemetryManager.getHostname(List.of(WbemConfiguration.class)),
				wbemConfiguration,
				TIME_QUERY,
				TIME_NAMESPACE,
				telemetryManager
			);
			return Optional.of(Long.parseLong(result.get(0).get(0)) / 1000);
		} catch (Exception e) {
			return Optional.empty();
		}
	}

	/**
	 * Checks the credentials with a WQL query on the interop namespaces: {@code true} when the CIM server answers
	 * (an acceptable error included), {@code false} when it refuses the login
	 * ({@link WbemRequestExecutor#isLoginRefused(Throwable)}) or denies access on every namespace
	 * ({@link WbemRequestExecutor#isAccessDeniedAnswer(Throwable)}: one namespace denied is only an authorization
	 * error), empty for any other error (timeout, connection error). A CIM server that authorizes namespaces before
	 * checking that they exist (OpenPegasus with {@code enableNamespaceAuthorization}) also gives {@code false} to a user
	 * granted no interop namespace: without one, the namespaces of the host cannot be discovered either.
	 */
	@Override
	public Optional<Boolean> checkProtocol(TelemetryManager telemetryManager) {
		// Retrieve the hostname from the WbemConfiguration, otherwise from the telemetryManager.
		final String hostname = telemetryManager.getHostname(List.of(WbemConfiguration.class));

		// Retrieve WBEM configuration from the telemetry manager
		final WbemConfiguration wbemConfiguration = (WbemConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(WbemConfiguration.class);

		// Stop the WBEM check if there is not an WBEM configuration
		if (wbemConfiguration == null) {
			return Optional.empty();
		}

		log.info(
			"Hostname {} - Checking WBEM credentials. Sending a WQL SELECT request on different namespaces.",
			hostname
		);

		int deniedNamespaces = 0;
		for (final String wbemNamespace : WBEM_UP_TEST_NAMESPACES) {
			try {
				log.info(
					"Hostname {} - Checking WBEM credentials. Sending a WQL SELECT request on {} namespace.",
					hostname,
					wbemNamespace
				);
				wbemRequestExecutor.executeWbem(hostname, wbemConfiguration, WBEM_TEST_QUERY, wbemNamespace, telemetryManager);
				// The CIM server answered: no other namespace to query
				return Optional.of(true);
			} catch (Exception e) {
				if (wbemRequestExecutor.isAcceptableException(e)) {
					return Optional.of(true);
				}
				log.debug(
					"Hostname {} - Checking WBEM credentials. WBEM exception when performing a WQL SELECT query on '{}' namespace: ",
					hostname,
					wbemNamespace,
					e
				);
				// A refused login is refused on every namespace: do not send it again
				if (wbemRequestExecutor.isLoginRefused(e)) {
					return Optional.of(false);
				}
				if (wbemRequestExecutor.isAccessDeniedAnswer(e)) {
					deniedNamespaces++;
				}
			}
		}
		// Access denied on every namespace: the CIM server refuses the credentials themselves
		if (deniedNamespaces == WBEM_UP_TEST_NAMESPACES.size()) {
			log.debug("Hostname {} - Checking WBEM credentials. Access denied on every namespace.", hostname);
			return Optional.of(false);
		}
		// No namespace answered, and the credentials were not refused: no verdict
		return Optional.empty();
	}

	@Override
	public CriterionTestResult processCriterion(
		Criterion criterion,
		String connectorId,
		TelemetryManager telemetryManager,
		boolean logMode
	) {
		if (criterion instanceof WbemCriterion wbemCriterion) {
			return new WbemCriterionProcessor(wbemRequestExecutor, connectorId, logMode).process(
				wbemCriterion,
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
		if (source instanceof WbemSource wbemSource) {
			return new WbemSourceProcessor(wbemRequestExecutor, connectorId).process(wbemSource, telemetryManager);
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
	public IConfiguration buildConfiguration(String configurationType, JsonNode jsonNode, UnaryOperator<char[]> decrypt)
		throws InvalidConfigurationException {
		try {
			final WbemConfiguration wbemConfiguration = newObjectMapper().treeToValue(jsonNode, WbemConfiguration.class);

			if (decrypt != null) {
				// Decrypt the password
				final char[] passwordDecrypted = decrypt.apply(wbemConfiguration.getPassword());
				wbemConfiguration.setPassword(passwordDecrypted);
			}

			return wbemConfiguration;
		} catch (Exception e) {
			final String errorMessage = String.format("Error while reading WBEM Configuration. Error: %s", e.getMessage());
			log.error(errorMessage);
			log.debug("Error while reading WBEM Configuration. Stack trace:", e);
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
			WbemRecorder.flushAndRemoveInstance(recordOutputDirectory);
		}
	}

	@Override
	public String executeQuery(final IConfiguration configuration, final JsonNode queryNode) throws Exception {
		// return a text table containing the WBEM query result.
		final ToolTable table = executeWql(configuration, queryNode);
		return TextTableHelper.generateTextTable(table.columns(), table.rows());
	}

	/**
	 * Executes the WQL query of a query node.
	 *
	 * @param configuration the WBEM configuration of the host
	 * @param queryNode     the node holding the {@code query}
	 * @return the result, under the names of the properties the query selects
	 * @throws Exception if the query fails
	 */
	private ToolTable executeWql(final IConfiguration configuration, final JsonNode queryNode) throws Exception {
		final WbemConfiguration wbemConfiguration = (WbemConfiguration) configuration;
		final String query = queryNode.get("query").asText();
		return ToolTable.ofQuery(
			query,
			wbemRequestExecutor.executeWbem(
				configuration.getHostname(),
				wbemConfiguration,
				query,
				wbemConfiguration.getNamespace(),
				new TelemetryManager()
			)
		);
	}

	@Override
	public List<ToolDefinition> getTools() {
		return List.of(
			ToolDefinition.builder("wql", "Runs a WQL query on a WBEM host (SMI-S, CIM) and returns the result as a table.")
				.requiredParameter("query", "The WQL query, e.g. SELECT Name, OperationalStatus FROM CIM_ComputerSystem")
				.parameter(
					"namespace",
					"The CIM namespace. Defaults to the host's configured namespace, root/cimv2 unless set."
				)
				.build()
		);
	}

	@Override
	public ToolResult executeTool(final String toolName, final IConfiguration configuration, final JsonNode arguments)
		throws Exception {
		if (!"wql".equals(toolName)) {
			throw new IllegalArgumentException("Unknown WBEM tool: " + toolName);
		}
		if (arguments.hasNonNull("namespace")) {
			((WbemConfiguration) configuration).setNamespace(arguments.get("namespace").asText());
		}
		return executeWql(configuration, arguments);
	}
}
