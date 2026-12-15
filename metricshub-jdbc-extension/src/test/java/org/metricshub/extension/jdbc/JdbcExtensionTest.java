package org.metricshub.extension.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.h2.tools.Server;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.helpers.StringHelper;
import org.metricshub.engine.common.helpers.TextTableHelper;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.identity.criterion.SqlCriterion;
import org.metricshub.engine.connector.model.identity.criterion.WbemCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.SqlSource;
import org.metricshub.engine.connector.model.monitor.task.source.WbemSource;
import org.metricshub.engine.strategy.collect.ProtocolCheckResult;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class JdbcExtensionTest {

	private static final String HOST_NAME = "test-host";
	private static final String CONNECTOR_ID = "connector_id";
	private static final char[] PASSWORD = "".toCharArray();
	private static final String USERNAME = "sa";
	private static final String SQL_QUERY = "SELECT 1";
	private static final String JDBC_URL = "jdbc:h2:mem:testdb";
	public static final List<List<String>> SQL_RESULT = Arrays.asList(
		Arrays.asList("value1a", "value2a", "value3a"),
		Arrays.asList("value1b", "value2b", "value3b")
	);

	@Mock
	private SqlRequestExecutor sqlRequestExecutorMock;

	@InjectMocks
	private JdbcExtension jdbcExtension;

	private TelemetryManager telemetryManager;

	/**
	 * Creates and returns a TelemetryManager instance with an SQL configuration.
	 *
	 * @return A TelemetryManager instance configured with an SQL configuration.
	 */
	private void initSql(String jdbcUrl) {
		final Monitor hostMonitor = Monitor.builder().type("HOST").isEndpoint(true).build();
		final Map<String, Map<String, Monitor>> monitors = new HashMap<>(Map.of("HOST", Map.of(HOST_NAME, hostMonitor)));

		final JdbcConfiguration jdbcConfiguration = JdbcConfiguration.builder()
			.hostname("hostname")
			.username(USERNAME)
			.password(PASSWORD)
			.url(jdbcUrl.toCharArray())
			.timeout(30L)
			.build();

		final Connector connector = Connector.builder().build();
		final Map<String, Connector> store = Map.of(CONNECTOR_ID, connector);
		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(store);

		telemetryManager = TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOST_NAME)
					.configurations(Map.of(JdbcConfiguration.class, jdbcConfiguration))
					.build()
			)
			.connectorStore(connectorStore)
			.strategyTime(System.currentTimeMillis())
			.build();
	}

	@Test
	void testCheckSqlUpHealth() throws Exception {
		initSql(JDBC_URL);
		final Optional<Boolean> result = jdbcExtension.checkProtocol(telemetryManager);
		assertTrue(result.get());
		// Recorded in the resource, although the JDBC configuration overrides its hostname
		assertEquals(
			Map.of(
				SqlRequestExecutor.OPERATION_TYPE,
				Map.of(RequestOutcome.COMPLETED, 1L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 0L)
			),
			telemetryManager.getRequestStats().snapshot()
		);
	}

	@Test
	void testGetHostTime() {
		// A real H2 database: the query of its dialect runs
		initSql(JDBC_URL);
		final long now = System.currentTimeMillis() / 1000;
		final long hostTime = new JdbcExtension().getHostTime(telemetryManager).orElseThrow();
		assertTrue(Math.abs(hostTime - now) <= 2, () -> "H2 time " + hostTime + ", now " + now);

		assertEquals("SELECT UNIX_TIMESTAMP()", JdbcExtension.timeQuery("jdbc:mariadb://db:3306/app"));
		assertEquals(
			"SELECT DATEDIFF_BIG(SECOND, '1970-01-01', SYSUTCDATETIME())",
			JdbcExtension.timeQuery("jdbc:sqlserver://db:1433;decrypt=true")
		);
		assertEquals(null, JdbcExtension.timeQuery("jdbc:derby://db:1527/app"));
		assertEquals(null, JdbcExtension.timeQuery("not a url"));
	}

	@Test
	void testCheckSqlDownHealth() throws Exception {
		initSql("jdbc:h2:invalidUrl");
		final Optional<Boolean> result = jdbcExtension.checkProtocol(telemetryManager);
		assertFalse(result.get());
		assertEquals(
			Map.of(
				SqlRequestExecutor.OPERATION_TYPE,
				Map.of(RequestOutcome.COMPLETED, 0L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 1L)
			),
			telemetryManager.getRequestStats().snapshot()
		);
	}

	@Test
	void testCheckSqlDownHealthNullUrl() throws Exception {
		initSql("jdbc:h2:invalidUrl");
		final JdbcConfiguration configuration = (JdbcConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(JdbcConfiguration.class);
		configuration.setUrl(null);
		final Optional<Boolean> result = jdbcExtension.checkProtocol(telemetryManager);
		assertFalse(result.get());
		assertEquals(Map.of(), telemetryManager.getRequestStats().snapshot());
	}

	@Test
	void testH2TcpServerChecks() throws Exception {
		final Server server = Server.createTcpServer("-tcpPort", String.valueOf(freePort()), "-ifNotExists").start();
		final int port = server.getPort();
		try {
			initSql("jdbc:h2:tcp://localhost:" + port + "/mem:checks;DB_CLOSE_DELAY=-1");
			final JdbcConfiguration configuration = jdbcConfiguration();
			configuration.setHostname("localhost");
			configuration.setPort(port);
			assertEquals(Optional.of(true), jdbcExtension.checkConnectivity(telemetryManager));
			assertEquals(Optional.of(true), jdbcExtension.checkProtocol(telemetryManager));

			// H2 refuses a wrong password with SQLState 28000
			configuration.setPassword("wrong".toCharArray());
			assertEquals(Optional.of(false), jdbcExtension.checkProtocol(telemetryManager));

			// An unknown host is no verdict on the credentials
			configuration.setHostname("unknown-host.invalid");
			configuration.setUrl(("jdbc:h2:tcp://unknown-host.invalid:" + port + "/mem:checks").toCharArray());
			assertEquals(Optional.empty(), jdbcExtension.checkProtocol(telemetryManager));
		} finally {
			server.stop();
		}
		jdbcConfiguration().setHostname("localhost");
		jdbcConfiguration().setUrl(("jdbc:h2:tcp://localhost:" + port + "/mem:checks").toCharArray());

		// The port is closed
		assertEquals(Optional.of(false), jdbcExtension.checkConnectivity(telemetryManager));
		assertEquals(
			Map.of(
				SqlRequestExecutor.OPERATION_TYPE,
				Map.of(RequestOutcome.COMPLETED, 2L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 3L)
			),
			telemetryManager.getRequestStats().snapshot()
		);
	}

	@Test
	void testUrlOnlyDatabaseDownIsConnectivityZeroWithoutAuthentication() throws Exception {
		initSql("jdbc:h2:tcp://localhost:" + freePort() + "/mem:down");
		assertEquals(Optional.empty(), jdbcExtension.checkConnectivity(telemetryManager));

		final ProtocolCheckResult result = ProtocolCheckResult.check(jdbcExtension, telemetryManager);
		assertEquals(false, result.connectivity());
		assertNull(result.authentication());
	}

	@Test
	void testMysqlAndMariadbHaveNoConnectivityProbe() {
		initSql("jdbc:mysql://localhost:3306/db");
		final JdbcConfiguration configuration = jdbcConfiguration();
		configuration.setHostname("localhost");
		configuration.setPort(3306);
		assertEquals(Optional.empty(), jdbcExtension.checkConnectivity(telemetryManager));
		assertEquals(Map.of(), telemetryManager.getRequestStats().snapshot());

		assertFalse(JdbcExtension.hasConnectivityProbe(configuration));
		for (final String url : List.of(
			"JDBC:MariaDB://localhost:3306/db",
			"jdbc:mysql+srv://localhost:3306/db",
			"jdbc:aws-wrapper:mysql://localhost:3306/db",
			"jdbc:mysql:loadbalance://localhost:3306,other:3306/db"
		)) {
			configuration.setUrl(url.toCharArray());
			assertFalse(JdbcExtension.hasConnectivityProbe(configuration), url);
		}
		configuration.setUrl("jdbc:postgresql://localhost:3306/db".toCharArray());
		assertTrue(JdbcExtension.hasConnectivityProbe(configuration));
		configuration.setType("MySQL");
		assertFalse(JdbcExtension.hasConnectivityProbe(configuration));
		configuration.setType("mariadb");
		assertFalse(JdbcExtension.hasConnectivityProbe(configuration));
		configuration.setType("postgresql");
		assertTrue(JdbcExtension.hasConnectivityProbe(configuration));
		assertFalse(JdbcExtension.hasConnectivityProbe(null));
	}

	@Test
	void testNoConnectivityProbeWhenTheUrlUsesAnotherEndpoint() {
		initSql("jdbc:postgresql://db.example.com:5432/postgres");
		final JdbcConfiguration configuration = jdbcConfiguration();
		configuration.setHostname("db.example.com");
		configuration.setPort(5432);
		assertTrue(JdbcExtension.hasConnectivityProbe(configuration));
		configuration.setHostname("DB.example.com");
		assertTrue(JdbcExtension.hasConnectivityProbe(configuration));
		configuration.setUrl("jdbc:oracle:thin:@db.example.com:5432:ORCL".toCharArray());
		assertTrue(JdbcExtension.hasConnectivityProbe(configuration));
		configuration.setUrl("jdbc:oracle:thin:@//db.example.com:5432/service".toCharArray());
		assertTrue(JdbcExtension.hasConnectivityProbe(configuration));
		configuration.setUrl("jdbc:postgresql://user@db.example.com:5432/postgres".toCharArray());
		assertTrue(JdbcExtension.hasConnectivityProbe(configuration));

		// Another port, another host, a longer host name or port number, the endpoint in a parameter, another endpoint
		// to fail over to, no URL
		for (final String url : List.of(
			"jdbc:postgresql://db.example.com:5432,standby.example.com:5432/postgres",
			"jdbc:sqlserver://db.example.com:5432;failoverPartner=standby.example.com",
			"jdbc:postgresql://db.example.com:5433/postgres",
			"jdbc:postgresql://vip.example.com:5432/postgres",
			"jdbc:postgresql://mydb.example.com:5432/postgres",
			"jdbc:postgresql://db.example.com:54320/postgres",
			"jdbc:postgresql://vip.example.com:5432/postgres?ApplicationName=db.example.com:5432"
		)) {
			configuration.setUrl(url.toCharArray());
			assertFalse(JdbcExtension.hasConnectivityProbe(configuration), url);
		}
		configuration.setUrl(null);
		assertFalse(JdbcExtension.hasConnectivityProbe(configuration));

		// The port of a configuration with a URL is not validated
		configuration.setUrl("jdbc:postgresql://db.example.com:0/postgres".toCharArray());
		configuration.setPort(0);
		assertFalse(JdbcExtension.hasConnectivityProbe(configuration));
		configuration.setUrl("jdbc:postgresql://db.example.com:65536/postgres".toCharArray());
		configuration.setPort(65536);
		assertFalse(JdbcExtension.hasConnectivityProbe(configuration));
		// A URL-only configuration has no port to probe
		configuration.setPort(null);
		assertFalse(JdbcExtension.hasConnectivityProbe(configuration));
	}

	@Test
	void testConnectivityOnAnInterruptedThreadSendsAndCountsNothing() throws Exception {
		try (ServerSocket listener = new ServerSocket(0)) {
			initSql("jdbc:h2:tcp://localhost:" + listener.getLocalPort() + "/mem:interrupted");
			final JdbcConfiguration configuration = jdbcConfiguration();
			configuration.setHostname("localhost");
			configuration.setPort(listener.getLocalPort());
			assertEquals(Optional.of(true), jdbcExtension.checkConnectivity(telemetryManager));

			Thread.currentThread().interrupt();
			try {
				assertEquals(Optional.empty(), jdbcExtension.checkConnectivity(telemetryManager));
				assertTrue(Thread.currentThread().isInterrupted());
			} finally {
				Thread.interrupted();
			}
		}
		assertEquals(
			Map.of(
				SqlRequestExecutor.OPERATION_TYPE,
				Map.of(RequestOutcome.COMPLETED, 1L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 0L)
			),
			telemetryManager.getRequestStats().snapshot()
		);
	}

	/**
	 * Gets the JDBC configuration of the host.
	 *
	 * @return The JDBC configuration.
	 */
	private JdbcConfiguration jdbcConfiguration() {
		return (JdbcConfiguration) telemetryManager.getHostConfiguration().getConfigurations().get(JdbcConfiguration.class);
	}

	/**
	 * Finds a TCP port that nothing listens on.
	 *
	 * @return The port.
	 * @throws IOException when no port can be opened
	 */
	private static int freePort() throws IOException {
		try (ServerSocket socket = new ServerSocket(0)) {
			return socket.getLocalPort();
		}
	}

	@Test
	void testIsValidConfiguration() {
		assertTrue(jdbcExtension.isValidConfiguration(JdbcConfiguration.builder().build()));

		assertFalse(jdbcExtension.isValidConfiguration(new IConfiguration() {
			@Override
			public void validateConfiguration(String resourceKey) throws InvalidConfigurationException {}

			@Override
			public String getHostname() {
				return null;
			}

			@Override
			public void setHostname(String hostname) {}

			@Override
			public IConfiguration copy() {
				return null;
			}

			@Override
			public void setTimeout(Long timeout) {}

			@Override
			public String getProperty(String property) {
				return null;
			}

			@Override
			public boolean isCorrespondingProtocol(String protocol) {
				return false;
			}
		}));
	}

	@Test
	void testGetSupportedSources() {
		assertEquals(Set.of(SqlSource.class), jdbcExtension.getSupportedSources());
	}

	@Test
	void testGetSupportedCriteria() {
		assertEquals(Set.of(SqlCriterion.class), jdbcExtension.getSupportedCriteria());
	}

	@Test
	void testSqlCriterionReturnsSuccessWithResults() throws Exception {
		initSql(JDBC_URL);
		final SqlCriterion sqlCriterion = SqlCriterion.builder().query(SQL_QUERY).build();

		doReturn(List.of(List.of("1"))).when(sqlRequestExecutorMock)
			.executeSql(anyString(), any(JdbcConfiguration.class), anyString(), anyBoolean(), any(), any());

		final CriterionTestResult result = jdbcExtension.processCriterion(
			sqlCriterion,
			CONNECTOR_ID,
			telemetryManager,
			true
		);

		assertTrue(result.isSuccess());
	}

	@Test
	void testSqlCriterionFailureNoResults() throws Exception {
		initSql(JDBC_URL);
		final SqlCriterion sqlCriterion = SqlCriterion.builder().query(SQL_QUERY).build();

		doReturn(List.of()).when(sqlRequestExecutorMock)
			.executeSql(anyString(), any(JdbcConfiguration.class), anyString(), anyBoolean(), any(), any());

		final CriterionTestResult result = jdbcExtension.processCriterion(
			sqlCriterion,
			CONNECTOR_ID,
			telemetryManager,
			true
		);

		assertFalse(result.isSuccess());
		assertEquals("Hostname hostname - SQL test failed - The SQL test did not return any result.", result.getMessage());
	}

	@Test
	void testSqlCriterionFailureWithException() throws Exception {
		initSql(JDBC_URL);
		final SqlCriterion sqlCriterion = SqlCriterion.builder().query(SQL_QUERY).build();

		doThrow(new ClientException("SQL query failed")).when(sqlRequestExecutorMock)
			.executeSql(anyString(), any(JdbcConfiguration.class), anyString(), anyBoolean(), any(), any());

		final CriterionTestResult result = jdbcExtension.processCriterion(
			sqlCriterion,
			CONNECTOR_ID,
			telemetryManager,
			true
		);

		assertFalse(result.isSuccess());
	}

	@Test
	void testSqlCriterionFailureWithNullCriterion() {
		initSql(JDBC_URL);

		final SqlCriterion sqlCriterion = null;

		final IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, () -> {
			jdbcExtension.processCriterion(sqlCriterion, CONNECTOR_ID, telemetryManager, true);
		});

		assertEquals("Hostname test-host - Cannot process criterion <null>.", exception.getMessage());
	}

	@Test
	void testSqlCriterionSuccessWithCsvFormatting() throws Exception {
		initSql(JDBC_URL);
		final SqlCriterion sqlCriterion = SqlCriterion.builder().query(SQL_QUERY).build();

		doReturn(List.of(List.of("value1", "value2"))).when(sqlRequestExecutorMock)
			.executeSql(anyString(), any(JdbcConfiguration.class), anyString(), anyBoolean(), any(), any());

		CriterionTestResult result = jdbcExtension.processCriterion(sqlCriterion, CONNECTOR_ID, telemetryManager, true);

		assertTrue(result.isSuccess());
		assertEquals("value1;value2;", result.getResult().trim());
	}

	@Test
	void testProcessSourceThrowsIllegalArgumentException() {
		initSql(JDBC_URL);
		final WbemSource wbemSource = WbemSource.builder().query("SELECT Name FROM testDb").build();
		assertThrows(
			IllegalArgumentException.class,
			() -> jdbcExtension.processSource(wbemSource, CONNECTOR_ID, telemetryManager)
		);
	}

	@Test
	void testProcessCriterionThrowsIllegalArgumentException() {
		initSql(JDBC_URL);

		final WbemCriterion wbemCriterion = WbemCriterion.builder().query("SELECT Name FROM testDB").build();

		assertThrows(IllegalArgumentException.class, () -> {
			jdbcExtension.processCriterion(wbemCriterion, CONNECTOR_ID, telemetryManager, true);
		});
	}

	@Test
	void testBuildConfigurationWithDecrypt() throws InvalidConfigurationException {
		final ObjectNode configuration = JsonNodeFactory.instance.objectNode();
		configuration.set("password", new TextNode("testPassword"));
		configuration.set("url", new TextNode("jdbc:mysql://localhost:3306/dbname"));
		configuration.set("timeout", new TextNode("2m"));
		configuration.set("username", new TextNode("testUser"));
		configuration.set("port", new IntNode(161));

		assertEquals(
			JdbcConfiguration.builder()
				.password("testPassword".toCharArray())
				.url("jdbc:mysql://localhost:3306/dbname".toCharArray())
				.timeout(120L)
				.port(161)
				.username("testUser")
				.build(),
			jdbcExtension.buildConfiguration("sql", configuration, value -> value)
		);
		assertEquals(
			JdbcConfiguration.builder()
				.password("testPassword".toCharArray())
				.url("jdbc:mysql://localhost:3306/dbname".toCharArray())
				.timeout(120L)
				.port(161)
				.username("testUser")
				.build(),
			jdbcExtension.buildConfiguration("sql", configuration, null)
		);
		assertEquals(
			JdbcConfiguration.builder()
				.password("testPassword".toCharArray())
				.url("jdbc:mysql://localhost:3306/dbname".toCharArray())
				.timeout(120L)
				.port(161)
				.username("testUser")
				.build(),
			jdbcExtension.buildConfiguration("sql", configuration, null)
		);
	}

	@Test
	void testGetIdentifier() {
		assertEquals("jdbc", jdbcExtension.getIdentifier());
	}

	@Test
	void testProcessSourceWithNullSource() {
		initSql(JDBC_URL);

		final IllegalArgumentException exception = assertThrows(
			IllegalArgumentException.class,
			() -> jdbcExtension.processSource(null, CONNECTOR_ID, telemetryManager)
		);

		assertEquals("Hostname test-host - Cannot process source <null>.", exception.getMessage());
	}

	@Test
	void testIsSupportedConfigurationTypeForUnsupportedType() {
		assertFalse(jdbcExtension.isSupportedConfigurationType("unsupported_type"));
	}

	@Test
	void testOnRecordingSessionEndFlushesRecorder(@TempDir final Path tempDir) {
		final String recordOutputDirectory = tempDir.toString();
		JdbcRecorder.getInstance(recordOutputDirectory).record("SELECT 1", List.of(List.of("1")));

		jdbcExtension.onRecordingSessionEnd(
			TelemetryManager.builder().recordOutputDirectory(recordOutputDirectory).build()
		);

		assertTrue(Files.isRegularFile(tempDir.resolve(JdbcRecorder.JDBC_SUBDIR).resolve(JdbcRecorder.IMAGE_YAML)));
	}

	@Test
	void tesExecuteQuery() throws Exception {
		doReturn(SQL_RESULT).when(sqlRequestExecutorMock)
			.executeSql(anyString(), any(JdbcConfiguration.class), anyString(), anyBoolean(), any(), any());

		final ObjectNode queryNode = JsonNodeFactory.instance.objectNode();
		queryNode.set("query", new TextNode(SQL_QUERY));
		JdbcConfiguration configuration = JdbcConfiguration.builder()
			.hostname(HOST_NAME)
			.username(USERNAME)
			.password(PASSWORD)
			.timeout(120L)
			.build();
		final String result = jdbcExtension.executeQuery(configuration, queryNode);
		final String expectedResult = TextTableHelper.generateTextTable(StringHelper.extractColumns(SQL_QUERY), SQL_RESULT);
		assertEquals(expectedResult, result);
	}

	@Test
	void tesExecuteQueryThrow() throws Exception {
		doThrow(ClientException.class).when(sqlRequestExecutorMock)
			.executeSql(anyString(), any(JdbcConfiguration.class), anyString(), anyBoolean(), any(), any());

		final ObjectNode queryNode = JsonNodeFactory.instance.objectNode();
		queryNode.set("query", new TextNode(SQL_QUERY));
		JdbcConfiguration configuration = JdbcConfiguration.builder()
			.hostname(HOST_NAME)
			.username(USERNAME)
			.password(PASSWORD)
			.timeout(120L)
			.build();
		assertThrows(ClientException.class, () -> jdbcExtension.executeQuery(configuration, queryNode));
	}
}
