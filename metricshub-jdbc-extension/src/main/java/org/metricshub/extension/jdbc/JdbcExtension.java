package org.metricshub.extension.jdbc;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub JDBC Extension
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
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.helpers.KnownMonitorType;
import org.metricshub.engine.common.helpers.MetricsHubConstants;
import org.metricshub.engine.common.helpers.NetworkHelper;
import org.metricshub.engine.common.helpers.TextTableHelper;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.identity.ConnectorIdentity;
import org.metricshub.engine.connector.model.identity.DriverInfo;
import org.metricshub.engine.connector.model.identity.JdbcInfo;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.identity.criterion.SqlCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.SqlSource;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.RequestStats;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolResult;
import org.metricshub.engine.tool.ToolTable;
import org.metricshub.extension.jdbc.client.JdbcClient;
import org.metricshub.extension.jdbc.client.JdbcClient.RequestNotSentException;
import org.metricshub.extension.jdbc.driver.DriverResolutionException;
import org.metricshub.extension.jdbc.driver.JdbcDriverRegistryHolder;
import org.metricshub.extension.jdbc.driver.JdbcDriverSelection;

/**
 * This class implements the {@link IProtocolExtension} contract, reports the supported features,
 * processes SQL sources and criteria.
 */
@Slf4j
public class JdbcExtension implements IProtocolExtension {

	/**
	 * The identifier for jdbc.
	 */
	public static final String IDENTIFIER = "jdbc";

	/**
	 * The database types (and URL schemes) of MySQL and MariaDB, which have no connectivity probe.
	 */
	private static final Set<String> MYSQL_TYPES = Set.of("mysql", "mariadb");

	private SqlRequestExecutor sqlRequestExecutor;

	/**
	 * Creates a new instance of the {@link JdbcExtension} implementation.
	 */
	public JdbcExtension() {
		sqlRequestExecutor = new SqlRequestExecutor();
	}

	@Override
	public boolean isValidConfiguration(IConfiguration configuration) {
		return configuration instanceof JdbcConfiguration;
	}

	@Override
	public Set<Class<? extends Source>> getSupportedSources() {
		return Set.of(SqlSource.class);
	}

	@Override
	public Map<Class<? extends IConfiguration>, Set<Class<? extends Source>>> getConfigurationToSourceMapping() {
		return Map.of(JdbcConfiguration.class, Set.of(SqlSource.class));
	}

	@Override
	public Set<Class<? extends Criterion>> getSupportedCriteria() {
		return Set.of(SqlCriterion.class);
	}

	/**
	 * The query that reads the current time of the database server in seconds since the epoch (UTC, whatever the
	 * time zone of the session), by the subprotocol of the JDBC URL.
	 */
	private static final Map<String, String> TIME_QUERIES = Map.of(
		"postgresql",
		"SELECT EXTRACT(EPOCH FROM CURRENT_TIMESTAMP)",
		"h2",
		"SELECT EXTRACT(EPOCH FROM CURRENT_TIMESTAMP)",
		"mysql",
		"SELECT UNIX_TIMESTAMP()",
		"mariadb",
		"SELECT UNIX_TIMESTAMP()",
		"oracle",
		"SELECT (CAST(SYS_EXTRACT_UTC(SYSTIMESTAMP) AS DATE) - DATE '1970-01-01') * 86400 FROM DUAL",
		"sqlserver",
		"SELECT DATEDIFF_BIG(SECOND, '1970-01-01', SYSUTCDATETIME())",
		"informix-sqli",
		"SELECT DBINFO('utc_current') FROM sysmaster:sysdual",
		"clickhouse",
		"SELECT toUnixTimestamp(now())"
	);

	/**
	 * Returns the query that reads the time of the database server of a JDBC URL.
	 *
	 * @param url the JDBC URL, such as <code>jdbc:postgresql://host:5432/db</code>
	 * @return the query, or {@code null} for a database whose time is not read
	 */
	static String timeQuery(final String url) {
		final String[] parts = url.split(":", 3);
		return parts.length < 3 ? null : TIME_QUERIES.get(parts[1].toLowerCase());
	}

	/**
	 * Reads the time of the database server, with a query of its SQL dialect.
	 */
	@Override
	public Optional<Long> getHostTime(final TelemetryManager telemetryManager) {
		final JdbcConfiguration jdbcConfiguration = (JdbcConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(JdbcConfiguration.class);
		if (jdbcConfiguration == null || jdbcConfiguration.getUrl() == null) {
			return Optional.empty();
		}
		final String query = timeQuery(String.valueOf(jdbcConfiguration.getUrl()));
		if (query == null) {
			return Optional.empty();
		}
		try {
			final List<List<String>> result = sqlRequestExecutor.executeSql(
				jdbcConfiguration.getHostname(),
				jdbcConfiguration,
				query,
				false,
				telemetryManager,
				resolveHealthCheckSelection(jdbcConfiguration, telemetryManager)
			);
			return Optional.of((long) Double.parseDouble(result.get(0).get(0)));
		} catch (Exception e) {
			return Optional.empty();
		}
	}

	/**
	 * Opens a TCP connection to the database port, without logging in. Empty when the URL does not connect to the
	 * configured hostname and port (a URL-only configuration, a URL to another host or port), and for MySQL and
	 * MariaDB, whose server counts a bare connection toward {@code max_connect_errors} and then blocks the host:
	 * {@link #checkProtocol} reports their connectivity.
	 *
	 * @param telemetryManager The telemetry manager of the host.
	 * @return Whether the database port accepts a connection, or empty when there is no probe.
	 */
	@Override
	public Optional<Boolean> checkConnectivity(final TelemetryManager telemetryManager) {
		final JdbcConfiguration jdbcConfiguration = getJdbcConfiguration(telemetryManager);
		// A thread already interrupted (an expired deadline of its job) connects to nothing and counts nothing
		if (!hasConnectivityProbe(jdbcConfiguration) || Thread.currentThread().isInterrupted()) {
			return Optional.empty();
		}
		final String hostname = jdbcConfiguration.getHostname();
		final int port = jdbcConfiguration.getPort();
		final int timeoutMillis = (int) Math.min(
			Integer.MAX_VALUE,
			TimeUnit.SECONDS.toMillis(jdbcConfiguration.getTimeout())
		);
		final boolean answers;
		try {
			answers = ThreadHelper.executeInterruptibly(() -> NetworkHelper.connectTcp(hostname, port, timeoutMillis));
		} catch (InterruptedException e) {
			// An interrupt that came before the probe started sent nothing
			if (!ThreadHelper.neverStarted(e)) {
				SqlRequestExecutor.recordOutcome(telemetryManager.getRequestStats(), RequestOutcome.TIMEOUT);
			}
			return Optional.empty();
		} catch (ExecutionException e) {
			throw new IllegalStateException("TCP probe of port " + port + " failed on hostname " + hostname, e.getCause());
		}
		// A refused connection, a timeout and an unknown host alike: counted as failed
		SqlRequestExecutor.recordOutcome(
			telemetryManager.getRequestStats(),
			answers ? RequestOutcome.COMPLETED : RequestOutcome.FAILED
		);
		return Optional.of(answers);
	}

	/**
	 * Logs in and validates the connection. When {@link #checkConnectivity} has a probe, this is the authentication
	 * check: {@code false} only when the database refuses the credentials, empty on any other failure. Otherwise it
	 * reports the connectivity: {@code false} whenever the database is not usable.
	 *
	 * @param telemetryManager The telemetry manager of the host.
	 * @return The verdict, or empty when there is none.
	 */
	@Override
	public Optional<Boolean> checkProtocol(TelemetryManager telemetryManager) {
		final JdbcConfiguration jdbcConfiguration = getJdbcConfiguration(telemetryManager);

		// Stop the health check if there is not an SQL configuration
		if (jdbcConfiguration == null) {
			return Optional.empty();
		}

		// Retrieve the hostname from the SqlConfiguration
		final String hostname = jdbcConfiguration.getHostname();
		log.info("Hostname {} - Performing {} health check.", hostname, getIdentifier());

		// Retrieve connection details
		final char[] url = jdbcConfiguration.getUrl();
		final String jdbcUrl = url != null ? String.valueOf(url) : null;
		final String username = jdbcConfiguration.getUsername();
		final char[] password = jdbcConfiguration.getPassword();
		final long timeout = jdbcConfiguration.getTimeout();

		// Pre-resolve a driver selection so the health check uses the same driver as collection:
		// resource-level configuration first, then any connector monitor advertising a driver.
		final JdbcDriverSelection selection = resolveHealthCheckSelection(jdbcConfiguration, telemetryManager);

		// Check database availability using Connection.isValid()
		final Optional<Boolean> isAlive = isDatabaseAlive(
			jdbcUrl,
			username,
			password,
			timeout,
			selection,
			telemetryManager.getRequestStats()
		);

		if (Boolean.FALSE.equals(isAlive.orElse(null))) {
			log.warn("Hostname {} - The database refused the credentials of {}", hostname, username);
		}

		return hasConnectivityProbe(jdbcConfiguration) ? isAlive : Optional.of(isAlive.orElse(false));
	}

	/**
	 * Gets the JDBC configuration of the host.
	 *
	 * @param telemetryManager The telemetry manager of the host.
	 * @return The JDBC configuration, {@code null} when there is none.
	 */
	private static JdbcConfiguration getJdbcConfiguration(final TelemetryManager telemetryManager) {
		return (JdbcConfiguration) telemetryManager.getHostConfiguration().getConfigurations().get(JdbcConfiguration.class);
	}

	/**
	 * Whether {@link #checkConnectivity} probes this configuration:
	 * <ul>
	 * <li>its URL connects to its hostname and port, as a generated URL always does: the port of a configuration
	 * with a URL is not validated and may not be the one the URL uses;</li>
	 * <li>its URL names no other endpoint (a comma, as in {@code //primary:5432,standby:5432}, or a SQL Server
	 * {@code failoverPartner}): the driver could connect through another host when this one is down;</li>
	 * <li>it is neither MySQL nor MariaDB, by type or by a URL scheme that names them
	 * ({@code jdbc:mysql+srv:}, {@code jdbc:aws-wrapper:mysql:}...).</li>
	 * </ul>
	 *
	 * @param jdbcConfiguration The JDBC configuration, may be {@code null}.
	 * @return {@code true} when the database port is probed.
	 */
	static boolean hasConnectivityProbe(final JdbcConfiguration jdbcConfiguration) {
		if (
			jdbcConfiguration == null ||
				jdbcConfiguration.getHostname() == null ||
				jdbcConfiguration.getPort() == null ||
				jdbcConfiguration.getPort() < 1 ||
				jdbcConfiguration.getPort() > 65535 ||
				jdbcConfiguration.getUrl() == null
		) {
			return false;
		}
		final String jdbcUrl = String.valueOf(jdbcConfiguration.getUrl()).toLowerCase(Locale.ROOT);
		final String hostAndPort = (jdbcConfiguration.getHostname() + ":" + jdbcConfiguration.getPort()).toLowerCase(
			Locale.ROOT
		);
		// The address of the URL (after "//", or "@" for Oracle thin) is the host and port, not a longer port number
		final boolean urlUsesHostAndPort = Pattern.compile("(?<=//|@)" + Pattern.quote(hostAndPort) + "(?!\\d)")
			.matcher(jdbcUrl)
			.find();
		final String type = jdbcConfiguration.getType() == null ? "" : jdbcConfiguration.getType().toLowerCase(Locale.ROOT);
		final int schemeEnd = jdbcUrl.indexOf("//");
		final String scheme = schemeEnd < 0 ? jdbcUrl : jdbcUrl.substring(0, schemeEnd);
		final boolean singleEndpoint = jdbcUrl.indexOf(',') < 0 && !jdbcUrl.contains("failoverpartner=");
		return (urlUsesHostAndPort &&
			singleEndpoint &&
			!MYSQL_TYPES.contains(type) &&
			MYSQL_TYPES.stream().noneMatch(scheme::contains));
	}

	@Override
	public CriterionTestResult processCriterion(
		Criterion criterion,
		String connectorId,
		TelemetryManager telemetryManager,
		boolean logMode
	) {
		if (criterion instanceof SqlCriterion sqlCriterion) {
			final JdbcDriverSelection selection = ensureDeclaredDriver(connectorId, telemetryManager);
			return new SqlCriterionProcessor(sqlRequestExecutor, logMode, selection).process(sqlCriterion, telemetryManager);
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
		if (source instanceof SqlSource sqlSource) {
			final JdbcDriverSelection selection = ensureDeclaredDriver(connectorId, telemetryManager);
			return new SqlSourceProcessor(sqlRequestExecutor, connectorId, selection).process(sqlSource, telemetryManager);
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
	 * Resolves the JDBC driver selection to use for SQL execution.
	 *
	 * <p>Priority order:
	 * <ol>
	 *   <li>Resource-level {@link JdbcConfiguration#getDriver()} configuration driver block, when set.</li>
	 *   <li>Connector-level {@link ConnectorIdentity#getJdbc()} identity jdbc block, when set.</li>
	 *   <li>Best-effort URL-based lookup via {@link JdbcDriverRegistryHolder#findSelectionForUrl(String)}.</li>
	 * </ol>
	 *
	 * @param connectorId      identifier of the connector whose source or criterion is being
	 *                         processed; may be {@code null} or unknown to the store.
	 * @param telemetryManager telemetry manager carrying host configuration and connector store;
	 *                         may be {@code null}.
	 * @return the resolved {@link JdbcDriverSelection}, or {@code null} when {@code telemetryManager}
	 *         is {@code null} or when no suitable driver can be determined.
	 */
	private JdbcDriverSelection ensureDeclaredDriver(final String connectorId, final TelemetryManager telemetryManager) {
		if (telemetryManager == null) {
			return null;
		}

		// First priority: resource-level JdbcConfiguration.driver.
		final DriverInfo driverInfo = resolveConfigurationJdbcInfo(telemetryManager);
		if (driverInfo != null) {
			return JdbcDriverRegistryHolder.resolveSelection(driverInfo);
		}

		// Second priority: connector-level ConnectorIdentity.jdbc.
		final JdbcDriverSelection connectorSelection = JdbcDriverRegistryHolder.resolveSelection(
			resolveConnectorJdbcInfo(connectorId, telemetryManager)
		);
		if (connectorSelection != null) {
			return connectorSelection;
		}

		// Final fallback: pick a registered descriptor whose driver accepts this resource's URL.
		// Catches enterprise distributions where the driver JAR is on the agent classpath but the
		// connector and the resource configuration both omit jdbc.driver.
		return JdbcDriverRegistryHolder.findSelectionForUrl(resolveConfigurationUrl(telemetryManager));
	}

	/**
	 * Reads the JDBC URL from the resource-level {@link JdbcConfiguration}, returning {@code null}
	 * when no JDBC configuration is registered or the URL is missing.
	 *
	 * @param telemetryManager telemetry manager carrying the host configuration; may be {@code null}.
	 * @return the JDBC URL as a string, or {@code null} when absent.
	 */
	private String resolveConfigurationUrl(final TelemetryManager telemetryManager) {
		if (telemetryManager == null || telemetryManager.getHostConfiguration() == null) {
			return null;
		}
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations = telemetryManager.getHostConfiguration()
			.getConfigurations();
		if (configurations == null) {
			return null;
		}
		if (configurations.get(JdbcConfiguration.class) instanceof JdbcConfiguration jdbcConfig) {
			final char[] url = jdbcConfig.getUrl();
			return url == null ? null : String.valueOf(url);
		}
		return null;
	}

	/**
	 * Reads the {@link JdbcConfiguration#getDriver() driver} block from the host's JDBC configuration,
	 * if any.
	 *
	 * @param telemetryManager telemetry manager carrying the host configuration; must not be {@code null}.
	 * @return the configuration-level {@link DriverInfo} or {@code null} when absent.
	 */
	private DriverInfo resolveConfigurationJdbcInfo(final TelemetryManager telemetryManager) {
		if (telemetryManager.getHostConfiguration() == null) {
			return null;
		}
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations = telemetryManager.getHostConfiguration()
			.getConfigurations();
		if (configurations == null) {
			return null;
		}
		final IConfiguration raw = configurations.get(JdbcConfiguration.class);
		if (raw instanceof JdbcConfiguration jdbcConfig) {
			return jdbcConfig.getDriver();
		}
		return null;
	}

	/**
	 * Reads the {@link ConnectorIdentity#getJdbc() jdbc} block declared by the connector identified
	 * by {@code connectorId}, if any.
	 *
	 * @param connectorId      identifier of the connector; may be {@code null} or unknown.
	 * @param telemetryManager telemetry manager carrying the connector store; must not be {@code null}.
	 * @return the connector-level {@link DriverInfo} or {@code null} when absent.
	 */
	private DriverInfo resolveConnectorJdbcInfo(final String connectorId, final TelemetryManager telemetryManager) {
		if (connectorId == null) {
			return null;
		}
		final ConnectorStore store = telemetryManager.getConnectorStore();
		if (store == null || store.getStore() == null) {
			return null;
		}
		final Connector connector = store.getStore().get(connectorId);
		if (connector == null) {
			return null;
		}
		final ConnectorIdentity identity = connector.getConnectorIdentity();
		if (identity == null) {
			return null;
		}
		final JdbcInfo jdbcInfo = identity.getJdbc();
		return jdbcInfo == null ? null : jdbcInfo.getDriver();
	}

	@Override
	public boolean isSupportedConfigurationType(String configurationType) {
		return IDENTIFIER.equalsIgnoreCase(configurationType);
	}

	@Override
	public IConfiguration buildConfiguration(String configurationType, JsonNode jsonNode, UnaryOperator<char[]> decrypt)
		throws InvalidConfigurationException {
		try {
			final JdbcConfiguration jdbcConfiguration = newObjectMapper().treeToValue(jsonNode, JdbcConfiguration.class);

			if (decrypt != null) {
				char[] password = jdbcConfiguration.getPassword();
				char[] url = jdbcConfiguration.getUrl();
				if (password != null) {
					jdbcConfiguration.setPassword(decrypt.apply(password));
				}
				if (url != null) {
					jdbcConfiguration.setUrl(decrypt.apply(url));
				}
			}
			return jdbcConfiguration;
		} catch (Exception e) {
			final String errorMessage = String.format(
				"Error while reading JDBC Configuration: %s. Error: %s",
				jsonNode,
				e.getMessage()
			);
			log.error(errorMessage);
			log.debug("Error while reading JDBC Configuration: {}. Stack trace:", jsonNode, e);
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
			JdbcRecorder.flushAndRemoveInstance(recordOutputDirectory);
		}
	}

	/**
	 * Disposes the JDBC driver registry — closing every isolated driver class loader it owns — when
	 * this extension's hosting extension manager is shut down, so external driver jars are released
	 * before the extension's own class loader is closed.
	 */
	@Override
	public void onShutdown() {
		JdbcDriverRegistryHolder.shutdown();
	}

	@Override
	public String executeQuery(final IConfiguration configuration, final JsonNode queryNode) throws Exception {
		final ToolTable table = executeSql(configuration, queryNode);
		return TextTableHelper.generateTextTable(table.columns(), table.rows());
	}

	/**
	 * Executes the SQL statement of a query node.
	 *
	 * @param configuration the JDBC configuration of the host
	 * @param queryNode     the node holding the {@code query}
	 * @return the result, under the names of the columns the statement selects
	 * @throws Exception if the statement fails
	 */
	private ToolTable executeSql(final IConfiguration configuration, final JsonNode queryNode) throws Exception {
		final String sqlQuery = queryNode.get("query").asText();
		final JdbcConfiguration jdbcConfiguration = (JdbcConfiguration) configuration;
		return ToolTable.ofQuery(
			sqlQuery,
			sqlRequestExecutor.executeSql(
				configuration.getHostname(),
				jdbcConfiguration,
				sqlQuery,
				false,
				null,
				resolveSelection(jdbcConfiguration)
			)
		);
	}

	/**
	 * Checks if the database is reachable using {@link Connection#isValid(int)}, through the connection setup of the
	 * queries ({@link JdbcClient#openConnection}).
	 *
	 * @param jdbcUrl   The JDBC URL of the database
	 * @param username  The database username
	 * @param password  The database password
	 * @param timeout   The timeout duration in seconds
	 * @param selection Pre-resolved driver selection; may be {@code null} to fall back to the first registered
	 *                  driver that accepts the URL (nothing is sent when there is none).
	 * @param requestStats The request counters of the monitored resource, which receive the outcome of the
	 *                     attempt; {@code null} to record nothing.
	 * @return {@code true} when the connection is valid, {@code false} only when the database refused the credentials
	 *         ({@link SqlRequestExecutor#isLoginRefused}), empty on any other failure: nothing sent, a connection
	 *         error, a timeout, an invalid connection
	 */
	static Optional<Boolean> isDatabaseAlive(
		final String jdbcUrl,
		final String username,
		final char[] password,
		final long timeout,
		final JdbcDriverSelection selection,
		final RequestStats requestStats
	) {
		// Built-in and external drivers alike (classpath, drivers directory), when nothing declared one
		final JdbcDriverSelection effective = selection != null
			? selection
			: JdbcDriverRegistryHolder.findSelectionForUrl(jdbcUrl);
		if (effective == null) {
			log.warn(
				"isDatabaseAlive: no JDBC driver accepts URL {}; declare jdbc.driver.className on the resource " +
					"or install the driver JAR (operator-default drivers directory or agent classpath).",
				jdbcUrl
			);
			return Optional.empty();
		}
		// The driver is loaded on this thread, before the request: loading its JAR sends nothing, and an interrupt
		// meanwhile is caught by the check below; openConnection then finds it in the cache of the registry
		try {
			JdbcDriverRegistryHolder.get().resolve(effective.driverClass(), effective.explicitJarPath());
		} catch (DriverResolutionException e) {
			log.warn(
				"isDatabaseAlive: failed to resolve declared JDBC driver {} (jarPath={}) for URL {}: {}",
				effective.driverClass(),
				effective.explicitJarPath(),
				jdbcUrl,
				e.getMessage()
			);
			return Optional.empty();
		}
		// A thread already interrupted (an expired deadline of its job) connects to nothing and counts nothing
		if (Thread.currentThread().isInterrupted()) {
			return Optional.empty();
		}
		// One attempt: connect, isValid and close, on the thread of the request
		final boolean isValid;
		try {
			isValid = ThreadHelper.executeInterruptibly(() -> {
				try (Connection connection = JdbcClient.openConnection(jdbcUrl, username, password, effective)) {
					return connection.isValid((int) timeout);
				}
			});
		} catch (InterruptedException e) {
			// An interrupt that came before the check started sent nothing
			if (!ThreadHelper.neverStarted(e)) {
				SqlRequestExecutor.recordOutcome(requestStats, RequestOutcome.TIMEOUT);
			}
			return Optional.empty();
		} catch (ExecutionException e) {
			final SQLException cause = SqlRequestExecutor.sqlCause(e);
			if (cause instanceof RequestNotSentException) {
				// The driver could not be resolved or did not accept the URL: nothing was sent
				log.warn("isDatabaseAlive: {}", cause.getMessage());
				return Optional.empty();
			}
			SqlRequestExecutor.recordOutcome(requestStats, SqlRequestExecutor.classify(cause));
			log.debug("isDatabaseAlive: connection to {} failed: {}", jdbcUrl, cause.getMessage());
			return SqlRequestExecutor.isLoginRefused(cause) ? Optional.of(false) : Optional.empty();
		}
		// isValid returns false on a failed validation and on a timeout alike: counted as failed, no verdict
		SqlRequestExecutor.recordOutcome(requestStats, isValid ? RequestOutcome.COMPLETED : RequestOutcome.FAILED);
		return isValid ? Optional.of(true) : Optional.empty();
	}

	/**
	 * Pre-resolves the JDBC driver selection used by the health check.
	 *
	 * <p>Priority order:
	 * <ol>
	 *   <li>Resource-level {@link JdbcConfiguration#getDriver()} configuration driver.</li>
	 *   <li>Any connector monitor in the {@link TelemetryManager} whose connector identity advertises a {@link DriverInfo}.</li>
	 *   <li>Best-effort URL-based lookup via {@link JdbcDriverRegistryHolder#findSelectionForUrl(String)}.</li>
	 * </ol>
	 *
	 * @param jdbcConfiguration the resource-level configuration; never {@code null}.
	 * @param telemetryManager  the telemetry manager carrying connector monitors and the connector store; never {@code null}.
	 * @return a resolved {@link JdbcDriverSelection}, or {@code null} when no suitable driver can be determined.
	 */
	private JdbcDriverSelection resolveHealthCheckSelection(
		final JdbcConfiguration jdbcConfiguration,
		final TelemetryManager telemetryManager
	) {
		final DriverInfo configurationDriver = jdbcConfiguration.getDriver();
		if (configurationDriver != null) {
			return JdbcDriverRegistryHolder.resolveSelection(configurationDriver);
		}
		final DriverInfo connectorDriver = discoverDriverFromConnectorMonitors(telemetryManager);
		if (connectorDriver != null) {
			return JdbcDriverRegistryHolder.resolveSelection(connectorDriver);
		}
		// Final fallback: pick a registered descriptor whose driver accepts this URL. Catches
		// enterprise distributions where the driver JAR is bundled on the agent classpath without
		// any explicit jdbc.driver declaration in the connector or the resource configuration.
		final char[] url = jdbcConfiguration.getUrl();
		return url == null ? null : JdbcDriverRegistryHolder.findSelectionForUrl(String.valueOf(url));
	}

	/**
	 * Walks every connector monitor in {@code telemetryManager} and returns the first non-null
	 * {@link DriverInfo} declared by the matching {@link Connector} in the
	 * {@link ConnectorStore}.
	 *
	 * <p>This makes the health check honour database connectors that ship a connector-level
	 * driver (for instance JTOpen, Oracle), at least once detection has populated the connector
	 * monitors. On the very first cycle, before detection runs, no connector monitor exists yet
	 * and this method returns {@code null}; the caller then falls back to URL-based inference.
	 * </p>
	 * @param telemetryManager the telemetry manager; may be {@code null}.
	 * @return the first non-null connector-level {@link DriverInfo} found, or {@code null}.
	 */
	private DriverInfo discoverDriverFromConnectorMonitors(final TelemetryManager telemetryManager) {
		if (telemetryManager == null) {
			return null;
		}
		final Map<String, Monitor> connectorMonitors = telemetryManager.findMonitorsByType(
			KnownMonitorType.CONNECTOR.getKey()
		);
		if (connectorMonitors == null || connectorMonitors.isEmpty()) {
			return null;
		}
		final ConnectorStore store = telemetryManager.getConnectorStore();
		if (store == null || store.getStore() == null) {
			return null;
		}
		for (final Monitor monitor : connectorMonitors.values()) {
			final String connectorId = monitor.getAttribute(MetricsHubConstants.MONITOR_ATTRIBUTE_CONNECTOR_ID);
			if (connectorId == null) {
				continue;
			}
			final Connector connector = store.getStore().get(connectorId);
			if (connector == null) {
				continue;
			}
			final ConnectorIdentity identity = connector.getConnectorIdentity();
			if (identity == null) {
				continue;
			}
			final JdbcInfo jdbcInfo = identity.getJdbc();
			if (jdbcInfo != null && jdbcInfo.getDriver() != null) {
				return jdbcInfo.getDriver();
			}
		}
		return null;
	}

	@Override
	public List<ToolDefinition> getTools() {
		return List.of(
			ToolDefinition.builder(
				"query",
				"Runs an SQL statement on a database host with the host's configured JDBC settings and returns the result as a table."
			)
				.requiredParameter("query", "The SQL statement, e.g. SELECT name, state FROM pg_stat_activity")
				.destructive()
				.build()
		);
	}

	@Override
	public ToolResult executeTool(final String toolName, final IConfiguration configuration, final JsonNode arguments)
		throws Exception {
		if (!"query".equals(toolName)) {
			throw new IllegalArgumentException("Unknown JDBC tool: " + toolName);
		}
		// A protocol tool knows no connector: the driver must come from the host's configuration or its URL
		if (resolveSelection((JdbcConfiguration) configuration) == null) {
			throw new IllegalArgumentException(
				"No JDBC driver found for " +
					configuration.getHostname() +
					": set the driver in the host's JDBC configuration, or a URL of a known database"
			);
		}
		return executeSql(configuration, arguments);
	}

	/**
	 * Resolves the driver to use for a configuration, without the connector-declared drivers monitoring may use.
	 *
	 * @param jdbcConfiguration the host's JDBC configuration
	 * @return the driver selected from the configuration's driver, then from its URL; {@code null} when none
	 */
	private static JdbcDriverSelection resolveSelection(final JdbcConfiguration jdbcConfiguration) {
		final DriverInfo configurationDriver = jdbcConfiguration.getDriver();
		JdbcDriverSelection selection = null;
		if (configurationDriver != null) {
			selection = JdbcDriverRegistryHolder.resolveSelection(configurationDriver);
		}
		if (selection == null) {
			final char[] url = jdbcConfiguration.getUrl();
			selection = url == null ? null : JdbcDriverRegistryHolder.findSelectionForUrl(String.valueOf(url));
		}
		return selection;
	}
}
