package org.metricshub.extension.wbem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.KnownMonitorType.HOST;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.AUTOMATIC_NAMESPACE;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockStatic;

import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URL;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.helpers.StringHelper;
import org.metricshub.engine.common.helpers.TextTableHelper;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.configuration.TransportProtocols;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.criterion.WbemCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.WbemSource;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.wbem.client.WbemExecutor;
import org.metricshub.wbem.client.WbemQueryResult;
import org.metricshub.wbem.javax.wbem.WBEMException;
import org.mockito.InjectMocks;
import org.mockito.MockedStatic;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.stubbing.OngoingStubbing;

@ExtendWith(MockitoExtension.class)
class WbemExtensionTest {

	private static final String CONNECTOR_ID = "connector";
	private static final String HOST_NAME = "test-host" + UUID.randomUUID();
	private static final String USERNAME = "testUser";
	private static final String PASSWORD = "testPassword";
	private static final String WBEM_CRITERION_TYPE = "wbem";
	private static final String WBEM_TEST_NAMESPACE = "namespace";
	public static final String WBEM_TEST_QUERY = "SELECT Name, SerialNumber FROM CIM_NameSpace";

	public static final List<List<String>> EXECUTE_WBEM_RESULT = Arrays.asList(
		Arrays.asList("value1a", "value2a", "value3a"),
		Arrays.asList("value1b", "value2b", "value3b")
	);

	@Spy
	private WbemRequestExecutor wbemRequestExecutorSpy;

	@InjectMocks
	private WbemExtension wbemExtension;

	private TelemetryManager telemetryManager;

	private void initWbem() {
		initWbem(WbemConfiguration.builder().username(USERNAME).password(PASSWORD.toCharArray()).timeout(120L).build());
	}

	private void initWbem(final WbemConfiguration wbemConfiguration) {
		final Monitor hostMonitor = Monitor.builder().type(HOST.getKey()).isEndpoint(true).build();

		final Map<String, Map<String, Monitor>> monitors = new HashMap<>(
			Map.of(HOST.getKey(), Map.of(HOST_NAME, hostMonitor))
		);

		telemetryManager = TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOST_NAME)
					.hostId(HOST_NAME)
					.hostType(DeviceKind.OOB)
					.configurations(Map.of(WbemConfiguration.class, wbemConfiguration))
					.build()
			)
			.build();
	}

	@Test
	void testCheckProtocolUp() throws ClientException {
		{
			initWbem();

			// Mock a positive WBEM protocol health check response
			doReturn(EXECUTE_WBEM_RESULT).when(wbemRequestExecutorSpy)
				.doWbemQuery(anyString(), any(WbemConfiguration.class), anyString(), anyString(), any());

			// Start the WBEM Health Check strategy
			Optional<Boolean> result = wbemExtension.checkProtocol(telemetryManager);

			assertTrue(result.get());
		}

		{
			initWbem();

			doThrow(new RuntimeException(new WBEMException(WBEMException.CIM_ERR_INVALID_NAMESPACE))).when(
				wbemRequestExecutorSpy
			).doWbemQuery(anyString(), any(WbemConfiguration.class), anyString(), anyString(), any());

			doCallRealMethod().when(wbemRequestExecutorSpy).isAcceptableException(any());

			// Start the WBEM Health Check strategy
			Optional<Boolean> result = wbemExtension.checkProtocol(telemetryManager);

			assertTrue(result.get());
		}
	}

	@Test
	void testGetHostTime() throws ClientException {
		initWbem();
		doReturn(List.of(List.of("1797071405123"))).when(wbemRequestExecutorSpy)
			.doWbemQuery(
				anyString(),
				any(WbemConfiguration.class),
				eq(WbemExtension.TIME_QUERY),
				eq(WbemExtension.TIME_NAMESPACE),
				any()
			);
		assertEquals(Optional.of(1797071405L), wbemExtension.getHostTime(telemetryManager));

		doThrow(new ClientException("CIM_ERR_INVALID_CLASS")).when(wbemRequestExecutorSpy)
			.doWbemQuery(anyString(), any(WbemConfiguration.class), anyString(), anyString(), any());
		assertEquals(Optional.empty(), wbemExtension.getHostTime(telemetryManager));
	}

	/**
	 * Returns the WBEM request counts of the telemetry manager, by outcome.
	 *
	 * @return The counts, or {@code null} when no WBEM request was counted
	 */
	private Map<RequestOutcome, Long> wbemRequestCounts() {
		return telemetryManager.getRequestStats().snapshot().get(WbemRequestExecutor.WBEM_OPERATION_TYPE);
	}

	/**
	 * Stubs any call to {@link WbemExecutor#executeWql}.
	 *
	 * @param wbemExecutorMock The static mock of {@link WbemExecutor}
	 * @return The stubbing to complete
	 */
	private static OngoingStubbing<WbemQueryResult> whenExecuteWql(final MockedStatic<WbemExecutor> wbemExecutorMock) {
		return wbemExecutorMock.when(() -> WbemExecutor.executeWql(any(), any(), any(), any(), any(), anyInt(), any()));
	}

	@Test
	void testCheckProtocolStopsAtTheFirstAnswer() {
		initWbem();
		try (MockedStatic<WbemExecutor> wbemExecutorMock = mockStatic(WbemExecutor.class)) {
			whenExecuteWql(wbemExecutorMock).thenReturn(new WbemQueryResult(List.of("Name"), List.of(List.of("value"))));

			assertTrue(wbemExtension.checkProtocol(telemetryManager).get());
		}
		// The first namespace answered: one query
		assertEquals(
			Map.of(RequestOutcome.COMPLETED, 1L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 0L),
			wbemRequestCounts()
		);
	}

	@Test
	void testCheckProtocolStopsAtTheFirstRefusedLogin() {
		initWbem();
		try (MockedStatic<WbemExecutor> wbemExecutorMock = mockStatic(WbemExecutor.class)) {
			// How wbem-java reports an HTTP 401
			whenExecuteWql(wbemExecutorMock).thenThrow(
				new WBEMException(WBEMException.CIM_ERR_ACCESS_DENIED, "HTTP 401 - Unauthorized")
			);

			assertFalse(wbemExtension.checkProtocol(telemetryManager).get());
		}
		// The login is refused on every namespace: sent once
		assertEquals(
			Map.of(RequestOutcome.COMPLETED, 0L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 1L),
			wbemRequestCounts()
		);
	}

	@Test
	void testCheckProtocolTriesTheNextNamespaceAfterAnAuthorizationError() {
		initWbem();
		try (MockedStatic<WbemExecutor> wbemExecutorMock = mockStatic(WbemExecutor.class)) {
			// A CIM error in the answer: the login was accepted, but not on this namespace
			whenExecuteWql(wbemExecutorMock).thenThrow(
				new WBEMException(WBEMException.CIM_ERR_ACCESS_DENIED, "Access denied to namespace root/Interop")
			).thenThrow(new WBEMException(WBEMException.CIM_ERR_INVALID_NAMESPACE));

			assertTrue(wbemExtension.checkProtocol(telemetryManager).get());
		}
		assertEquals(
			Map.of(RequestOutcome.COMPLETED, 0L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 2L),
			wbemRequestCounts()
		);
	}

	@Test
	void testCheckProtocolRefusedWhenEveryNamespaceDeniesAccess() {
		initWbem();
		try (MockedStatic<WbemExecutor> wbemExecutorMock = mockStatic(WbemExecutor.class)) {
			// A CIM server checking the credentials after the HTTP layer (Hitachi VSP SMI-S): HTTP 200, CIM error 2
			whenExecuteWql(wbemExecutorMock).thenThrow(
				new WBEMException(WBEMException.CIM_ERR_ACCESS_DENIED, "Access denied.")
			);

			assertFalse(wbemExtension.checkProtocol(telemetryManager).get());
		}
		// Denied on one namespace is only an authorization error: every namespace is queried
		assertEquals(
			Map.of(RequestOutcome.COMPLETED, 0L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 4L),
			wbemRequestCounts()
		);
	}

	@Test
	void testCheckProtocolDeniedOnSomeNamespaces() {
		initWbem();
		try (MockedStatic<WbemExecutor> wbemExecutorMock = mockStatic(WbemExecutor.class)) {
			final WBEMException denied = new WBEMException(WBEMException.CIM_ERR_ACCESS_DENIED, "Access denied.");

			// Another namespace answers: the credentials are accepted
			whenExecuteWql(wbemExecutorMock).thenThrow(denied, denied)
				.thenReturn(new WbemQueryResult(List.of("Name"), List.of(List.of("value"))));
			assertTrue(wbemExtension.checkProtocol(telemetryManager).get());

			// Another namespace times out: no verdict
			whenExecuteWql(wbemExecutorMock).thenThrow(denied, denied, denied).thenThrow(new TimeoutException());
			assertEquals(Optional.empty(), wbemExtension.checkProtocol(telemetryManager));
		}
	}

	@Test
	void testCheckProtocolTriesTheNextNamespaceAfterAnotherError() {
		initWbem();
		try (MockedStatic<WbemExecutor> wbemExecutorMock = mockStatic(WbemExecutor.class)) {
			whenExecuteWql(wbemExecutorMock).thenThrow(new WBEMException(WBEMException.CIM_ERR_FAILED))
				.thenReturn(new WbemQueryResult(List.of("Name"), List.of(List.of("value"))));

			assertTrue(wbemExtension.checkProtocol(telemetryManager).get());
		}
		// The first namespace failed, the second answered
		assertEquals(
			Map.of(RequestOutcome.COMPLETED, 1L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 1L),
			wbemRequestCounts()
		);
	}

	@Test
	void testCheckProtocolAcceptedErrorCountsFailed() {
		initWbem();
		try (MockedStatic<WbemExecutor> wbemExecutorMock = mockStatic(WbemExecutor.class)) {
			whenExecuteWql(wbemExecutorMock).thenThrow(new WBEMException(WBEMException.CIM_ERR_INVALID_NAMESPACE));

			// The CIM server answered with an error: the protocol is up, but the request failed
			assertTrue(wbemExtension.checkProtocol(telemetryManager).get());
		}
		assertEquals(
			Map.of(RequestOutcome.COMPLETED, 0L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 1L),
			wbemRequestCounts()
		);
	}

	@Test
	void testCheckProtocolNoVerdictCountsEveryFailedQuery() {
		initWbem();
		try (MockedStatic<WbemExecutor> wbemExecutorMock = mockStatic(WbemExecutor.class)) {
			whenExecuteWql(wbemExecutorMock).thenThrow(new WBEMException(WBEMException.CIM_ERR_FAILED));

			// Not a refusal: no verdict on the credentials
			assertEquals(Optional.empty(), wbemExtension.checkProtocol(telemetryManager));
		}
		// An error other than a refused login does not stop the check: every namespace is queried
		assertEquals(
			Map.of(RequestOutcome.COMPLETED, 0L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 4L),
			wbemRequestCounts()
		);
	}

	@Test
	void testCheckProtocolNoVerdictOnTimeoutOrConnectionError() {
		initWbem();
		try (MockedStatic<WbemExecutor> wbemExecutorMock = mockStatic(WbemExecutor.class)) {
			whenExecuteWql(wbemExecutorMock).thenThrow(new TimeoutException());
			assertEquals(Optional.empty(), wbemExtension.checkProtocol(telemetryManager));

			// wbem-java reports a connection error as a CIM_ERR_FAILED caused by the IOException
			whenExecuteWql(wbemExecutorMock).thenThrow(
				new WBEMException(WBEMException.CIM_ERR_FAILED, "Connection reset", null, new IOException("Connection reset"))
			);
			assertEquals(Optional.empty(), wbemExtension.checkProtocol(telemetryManager));
		}
	}

	/**
	 * Initializes the telemetry manager with a WBEM configuration over HTTP on the given local port.
	 *
	 * @param port The port of the CIM server
	 */
	private void initLocalWbem(final int port) {
		initWbem(
			WbemConfiguration.builder()
				.hostname("127.0.0.1")
				.protocol(TransportProtocols.HTTP)
				.port(port)
				.username(USERNAME)
				.password(PASSWORD.toCharArray())
				.timeout(5L)
				.build()
		);
	}

	@Test
	void testCheckConnectivityAnswers() throws IOException {
		for (final int status : new int[] { 401, 200 }) {
			final List<String> requests = new CopyOnWriteArrayList<>();
			final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.createContext("/cimom", exchange -> {
				requests.add(exchange.getRequestMethod() + " " + exchange.getRequestHeaders().getFirst("Authorization"));
				exchange.sendResponseHeaders(status, -1);
				exchange.close();
			});
			server.start();
			try {
				initLocalWbem(server.getAddress().getPort());
				assertEquals(Optional.of(true), wbemExtension.checkConnectivity(telemetryManager));
			} finally {
				server.stop(0);
			}
			// One POST /cimom without credentials, counted once
			assertEquals(List.of("POST null"), requests);
			assertEquals(
				Map.of(RequestOutcome.COMPLETED, 1L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 0L),
				wbemRequestCounts()
			);
		}
	}

	@Test
	void testCheckConnectivityHostnameWithUnderscore() {
		// Accepted by the WBEM queries: the probe is sent (the name does not resolve)
		initWbem(
			WbemConfiguration.builder()
				.hostname("cim_server.invalid")
				.username(USERNAME)
				.password(PASSWORD.toCharArray())
				.timeout(5L)
				.build()
		);
		assertEquals(Optional.of(false), wbemExtension.checkConnectivity(telemetryManager));
		assertEquals(
			Map.of(RequestOutcome.COMPLETED, 0L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 1L),
			wbemRequestCounts()
		);
	}

	@Test
	void testCheckConnectivityClosedPort() throws IOException {
		final int port;
		try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			port = socket.getLocalPort();
		}
		initLocalWbem(port);
		assertEquals(Optional.of(false), wbemExtension.checkConnectivity(telemetryManager));
		assertEquals(
			Map.of(RequestOutcome.COMPLETED, 0L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 1L),
			wbemRequestCounts()
		);
	}

	@Test
	void testProcessWbemSourceCountsOnTheResourceOfAnOverriddenHostname() {
		initWbem();
		final WbemConfiguration configuration = (WbemConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(WbemConfiguration.class);
		configuration.setHostname("override-host");

		try (MockedStatic<WbemExecutor> wbemExecutorMock = mockStatic(WbemExecutor.class)) {
			whenExecuteWql(wbemExecutorMock).thenReturn(new WbemQueryResult(List.of("Name"), List.of(List.of("value"))));

			assertEquals(
				SourceResult.ofTable(List.of(List.of("value"))),
				wbemExtension.processSource(
					WbemSource.builder().query(WBEM_TEST_QUERY).namespace(WBEM_TEST_NAMESPACE).build(),
					CONNECTOR_ID,
					telemetryManager
				)
			);
			// The request goes to the overridden hostname
			wbemExecutorMock.verify(
				() -> WbemExecutor.executeWql(
					argThat((URL url) -> "override-host".equals(url.getHost())),
					any(),
					any(),
					any(),
					any(),
					anyInt(),
					any()
				)
			);
		}
		// The count goes to the resource
		assertEquals(
			Map.of(RequestOutcome.COMPLETED, 1L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 0L),
			wbemRequestCounts()
		);
	}

	@Test
	void testIsValidConfiguration() {
		assertTrue(wbemExtension.isValidConfiguration(WbemConfiguration.builder().build()));
		assertFalse(wbemExtension.isValidConfiguration(new IConfiguration() {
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
		assertFalse(wbemExtension.getSupportedSources().isEmpty());
		assertTrue(wbemExtension.getSupportedSources().contains(WbemSource.class));
	}

	@Test
	void testGetSupportedCriteria() {
		assertFalse(wbemExtension.getSupportedCriteria().isEmpty());
		assertTrue(wbemExtension.getSupportedCriteria().contains(WbemCriterion.class));
	}

	@Test
	void testGetConfigurationToSourceMapping() {
		assertFalse(wbemExtension.getConfigurationToSourceMapping().isEmpty());
	}

	@Test
	void testIsSupportedConfigurationType() {
		assertTrue(wbemExtension.isSupportedConfigurationType("wbem"));
		assertFalse(wbemExtension.isSupportedConfigurationType("snmp"));
	}

	@Test
	void testBuildConfiguration() throws InvalidConfigurationException {
		final ObjectNode configuration = JsonNodeFactory.instance.objectNode();
		configuration.set("username", new TextNode(USERNAME));
		configuration.set("password", new TextNode(PASSWORD));
		configuration.set("timeout", new TextNode("120"));
		configuration.set("port", new TextNode("5989"));
		configuration.set("vcenter", new TextNode("vcenter"));
		configuration.set("skipAuth", BooleanNode.valueOf(false));

		assertEquals(
			WbemConfiguration.builder()
				.username(USERNAME)
				.password(PASSWORD.toCharArray())
				.port(5989)
				.vCenter("vcenter")
				.timeout(120L)
				.build(),
			wbemExtension.buildConfiguration(WBEM_CRITERION_TYPE, configuration, value -> value)
		);

		assertEquals(
			WbemConfiguration.builder()
				.username(USERNAME)
				.password(PASSWORD.toCharArray())
				.port(5989)
				.vCenter("vcenter")
				.timeout(120L)
				.build(),
			wbemExtension.buildConfiguration(WBEM_CRITERION_TYPE, configuration, null)
		);
	}

	@Test
	void testProcessCriterionConfigurationNullTest() {
		initWbem();

		telemetryManager.getHostConfiguration().setConfigurations(Map.of());

		final WbemCriterion wbemCriterion = WbemCriterion.builder()
			.type(WBEM_CRITERION_TYPE)
			.query(WBEM_TEST_QUERY)
			.build();

		assertFalse(wbemExtension.processCriterion(wbemCriterion, CONNECTOR_ID, telemetryManager, true).isSuccess());
	}

	@Test
	void testProcessCriterionNullResultTest() throws ClientException {
		initWbem();

		final WbemCriterion wbemCriterion = WbemCriterion.builder()
			.type(WBEM_CRITERION_TYPE)
			.query(WBEM_TEST_QUERY)
			.build();

		doReturn(null).when(wbemRequestExecutorSpy)
			.doWbemQuery(anyString(), any(WbemConfiguration.class), anyString(), anyString(), any());

		final CriterionTestResult criterionTestResult = wbemExtension.processCriterion(
			wbemCriterion,
			CONNECTOR_ID,
			telemetryManager,
			true
		);

		assertEquals("No result.", criterionTestResult.getResult());
		assertFalse(criterionTestResult.isSuccess());
		assertTrue(criterionTestResult.getMessage().contains("No result."));
		assertNull(criterionTestResult.getException());
	}

	@Test
	void testProcessCriterionOk() throws ClientException {
		final Monitor hostMonitor = Monitor.builder().type(HOST.getKey()).isEndpoint(true).build();

		final Map<String, Map<String, Monitor>> monitors = new HashMap<>(
			Map.of(HOST.getKey(), Map.of(HOST_NAME, hostMonitor))
		);

		final WbemConfiguration wbemConfiguration = WbemConfiguration.builder()
			.username(USERNAME)
			.password(PASSWORD.toCharArray())
			.timeout(120L)
			.build();

		telemetryManager = TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOST_NAME)
					.hostId(HOST_NAME)
					.hostType(DeviceKind.OOB)
					.configurations(Map.of(WbemConfiguration.class, wbemConfiguration))
					.build()
			)
			.build();

		final WbemCriterion wbemCriterion = WbemCriterion.builder()
			.type(WBEM_CRITERION_TYPE)
			.namespace("namespace")
			.query(WBEM_TEST_QUERY)
			.build();

		doReturn(EXECUTE_WBEM_RESULT).when(wbemRequestExecutorSpy)
			.doWbemQuery(anyString(), any(WbemConfiguration.class), anyString(), anyString(), any());

		final String message = "WbemCriterion test succeeded:";
		final CriterionTestResult criterionTestResult = wbemExtension.processCriterion(
			wbemCriterion,
			CONNECTOR_ID,
			telemetryManager,
			true
		);

		assertEquals(SourceResult.tableToCsv(EXECUTE_WBEM_RESULT, ";", false), criterionTestResult.getResult());
		assertTrue(criterionTestResult.isSuccess());
		assertTrue(criterionTestResult.getMessage().contains(message));
		assertNull(criterionTestResult.getException());
	}

	@Test
	void testProcessCriterionOkEmptyPossibleNamespaces() throws ClientException {
		final Monitor hostMonitor = Monitor.builder().type(HOST.getKey()).isEndpoint(true).build();

		final Map<String, Map<String, Monitor>> monitors = new HashMap<>(
			Map.of(HOST.getKey(), Map.of(HOST_NAME, hostMonitor))
		);

		final WbemConfiguration wbemConfiguration = WbemConfiguration.builder()
			.username(USERNAME)
			.password(PASSWORD.toCharArray())
			.timeout(120L)
			.build();

		telemetryManager = TelemetryManager.builder()
			.monitors(monitors)
			.hostProperties(HostProperties.builder().possibleWbemNamespaces(new HashSet<>()).build())
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOST_NAME)
					.hostId(HOST_NAME)
					.hostType(DeviceKind.OOB)
					.configurations(Map.of(WbemConfiguration.class, wbemConfiguration))
					.build()
			)
			.build();

		final WbemCriterion wbemCriterion = WbemCriterion.builder()
			.type(WBEM_CRITERION_TYPE)
			.namespace(AUTOMATIC_NAMESPACE)
			.query(WBEM_TEST_QUERY)
			.build();

		doReturn(EXECUTE_WBEM_RESULT).when(wbemRequestExecutorSpy)
			.doWbemQuery(anyString(), any(WbemConfiguration.class), anyString(), anyString(), any());

		final String message = "WbemCriterion test succeeded:";
		final CriterionTestResult criterionTestResult = wbemExtension.processCriterion(
			wbemCriterion,
			CONNECTOR_ID,
			telemetryManager,
			true
		);

		assertEquals(SourceResult.tableToCsv(EXECUTE_WBEM_RESULT, ";", false), criterionTestResult.getResult());
		assertTrue(criterionTestResult.isSuccess());
		assertTrue(criterionTestResult.getMessage().contains(message));
		assertNull(criterionTestResult.getException());
	}

	@Test
	void testProcessCriterionOkWithVcenter() throws ClientException {
		try (MockedStatic<ThreadHelper> threadHelperMock = mockStatic(ThreadHelper.class)) {
			final Monitor hostMonitor = Monitor.builder().type(HOST.getKey()).isEndpoint(true).build();

			final Map<String, Map<String, Monitor>> monitors = new HashMap<>(
				Map.of(HOST.getKey(), Map.of(HOST_NAME, hostMonitor))
			);

			final WbemConfiguration wbemConfiguration = WbemConfiguration.builder()
				.username(USERNAME)
				.password(PASSWORD.toCharArray())
				.vCenter("vcenter")
				.timeout(120L)
				.build();

			telemetryManager = TelemetryManager.builder()
				.monitors(monitors)
				.hostConfiguration(
					HostConfiguration.builder()
						.hostname(HOST_NAME)
						.hostId(HOST_NAME)
						.hostType(DeviceKind.OOB)
						.configurations(Map.of(WbemConfiguration.class, wbemConfiguration))
						.build()
				)
				.build();

			final WbemCriterion wbemCriterion = WbemCriterion.builder()
				.type(WBEM_CRITERION_TYPE)
				.query(WBEM_TEST_QUERY)
				.build();

			{
				doReturn(EXECUTE_WBEM_RESULT).when(wbemRequestExecutorSpy)
					.doWbemQuery(anyString(), any(WbemConfiguration.class), anyString(), anyString(), any());

				{
					final String message = "vCenter refresh ticket query failed on";

					final CriterionTestResult criterionTestResult = wbemExtension.processCriterion(
						wbemCriterion,
						CONNECTOR_ID,
						telemetryManager,
						true
					);

					assertTrue(criterionTestResult.getMessage().contains(message));
				}

				{
					threadHelperMock.when(() -> ThreadHelper.execute(any(), anyLong())).thenReturn("ticket");

					final String message = "WbemCriterion test succeeded:";

					final CriterionTestResult criterionTestResult = wbemExtension.processCriterion(
						wbemCriterion,
						CONNECTOR_ID,
						telemetryManager,
						true
					);

					assertEquals(SourceResult.tableToCsv(EXECUTE_WBEM_RESULT, ";", false), criterionTestResult.getResult());
					assertTrue(criterionTestResult.isSuccess());
					assertTrue(criterionTestResult.getMessage().contains(message));
					assertNull(criterionTestResult.getException());
				}
			}
		}
	}

	@Test
	void testProcessCriterionOkWithVcenterWithTicket() throws ClientException {
		try (MockedStatic<ThreadHelper> threadHelperMock = mockStatic(ThreadHelper.class)) {
			final Monitor hostMonitor = Monitor.builder().type(HOST.getKey()).isEndpoint(true).build();

			final Map<String, Map<String, Monitor>> monitors = new HashMap<>(
				Map.of(HOST.getKey(), Map.of(HOST_NAME, hostMonitor))
			);

			final WbemConfiguration wbemConfiguration = WbemConfiguration.builder()
				.username(USERNAME)
				.password(PASSWORD.toCharArray())
				.vCenter("vcenter")
				.timeout(120L)
				.build();

			HostProperties hostProperties = HostProperties.builder().vCenterTicket("ticket").build();

			telemetryManager = TelemetryManager.builder()
				.monitors(monitors)
				.hostProperties(hostProperties)
				.hostConfiguration(
					HostConfiguration.builder()
						.hostname(HOST_NAME)
						.hostId(HOST_NAME)
						.hostType(DeviceKind.OOB)
						.configurations(Map.of(WbemConfiguration.class, wbemConfiguration))
						.build()
				)
				.build();

			final WbemCriterion wbemCriterion = WbemCriterion.builder()
				.type(WBEM_CRITERION_TYPE)
				.query(WBEM_TEST_QUERY)
				.build();

			threadHelperMock.when(() -> ThreadHelper.execute(any(), anyLong())).thenReturn("ticket");

			{
				doReturn(EXECUTE_WBEM_RESULT).when(wbemRequestExecutorSpy)
					.doWbemQuery(anyString(), any(WbemConfiguration.class), anyString(), anyString(), any());

				final String message = "WbemCriterion test succeeded:";
				final CriterionTestResult criterionTestResult = wbemExtension.processCriterion(
					wbemCriterion,
					CONNECTOR_ID,
					telemetryManager,
					true
				);

				assertEquals(SourceResult.tableToCsv(EXECUTE_WBEM_RESULT, ";", false), criterionTestResult.getResult());
				assertTrue(criterionTestResult.isSuccess());
				assertTrue(criterionTestResult.getMessage().contains(message));
				assertNull(criterionTestResult.getException());
			}

			{
				ClientException clientException = new ClientException(new WBEMException("error"));

				doThrow(clientException).when(wbemRequestExecutorSpy)
					.doWbemQuery(anyString(), any(WbemConfiguration.class), anyString(), anyString(), any());

				final CriterionTestResult criterionTestResult = wbemExtension.processCriterion(
					wbemCriterion,
					CONNECTOR_ID,
					telemetryManager,
					true
				);

				assertNull(criterionTestResult.getResult());
			}

			{}
		}
	}

	@Test
	void testProcessCriterionAutomaticNamespace() throws ClientException {
		final Monitor hostMonitor = Monitor.builder().type(HOST.getKey()).isEndpoint(true).build();

		final Map<String, Map<String, Monitor>> monitors = new HashMap<>(
			Map.of(HOST.getKey(), Map.of(HOST_NAME, hostMonitor))
		);

		final WbemConfiguration wbemConfiguration = WbemConfiguration.builder()
			.username(USERNAME)
			.password(PASSWORD.toCharArray())
			.namespace(AUTOMATIC_NAMESPACE)
			.timeout(120L)
			.build();

		telemetryManager = TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOST_NAME)
					.hostId(HOST_NAME)
					.hostType(DeviceKind.OOB)
					.configurations(Map.of(WbemConfiguration.class, wbemConfiguration))
					.build()
			)
			.build();

		final WbemCriterion wbemCriterion = WbemCriterion.builder()
			.type(WBEM_CRITERION_TYPE)
			.query(WBEM_TEST_QUERY)
			.namespace(AUTOMATIC_NAMESPACE)
			.build();

		doReturn(EXECUTE_WBEM_RESULT).when(wbemRequestExecutorSpy)
			.doWbemQuery(anyString(), any(WbemConfiguration.class), anyString(), anyString(), any());

		final String message = "WbemCriterion test succeeded:";
		final CriterionTestResult criterionTestResult = wbemExtension.processCriterion(
			wbemCriterion,
			CONNECTOR_ID,
			telemetryManager,
			false
		);

		assertEquals(SourceResult.tableToCsv(EXECUTE_WBEM_RESULT, ";", false), criterionTestResult.getResult());
		assertTrue(criterionTestResult.isSuccess());
		assertTrue(criterionTestResult.getMessage().contains(message));
		assertNull(criterionTestResult.getException());
	}

	@Test
	void testProcessWbemSourceOk() throws ClientException {
		initWbem();

		final WbemConfiguration configuration = (WbemConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(WbemConfiguration.class);

		doReturn(EXECUTE_WBEM_RESULT).when(wbemRequestExecutorSpy)
			.executeWbem(HOST_NAME, configuration, WBEM_TEST_QUERY, WBEM_TEST_NAMESPACE, telemetryManager);
		final SourceResult actual = wbemExtension.processSource(
			WbemSource.builder().query(WBEM_TEST_QUERY).namespace(WBEM_TEST_NAMESPACE).build(),
			CONNECTOR_ID,
			telemetryManager
		);

		final SourceResult expected = SourceResult.ofTable(EXECUTE_WBEM_RESULT);
		assertEquals(expected, actual);
	}

	@Test
	void testProcessWbemSourceThrowsException() throws ClientException {
		initWbem();

		final WbemConfiguration configuration = (WbemConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(WbemConfiguration.class);

		doThrow(new RuntimeException("exception")).when(wbemRequestExecutorSpy)
			.executeWbem(anyString(), eq(configuration), eq(WBEM_TEST_QUERY), eq(WBEM_TEST_NAMESPACE), eq(telemetryManager));
		final SourceResult actual = wbemExtension.processSource(
			WbemSource.builder().query(WBEM_TEST_QUERY).build(),
			CONNECTOR_ID,
			telemetryManager
		);

		assertTrue((actual).isFailed());
	}

	@Test
	void testProcessWbemSourceEmptyResult() throws ClientException {
		initWbem();

		final WbemConfiguration configuration = (WbemConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(WbemConfiguration.class);

		{
			doReturn(null).when(wbemRequestExecutorSpy)
				.executeWbem(HOST_NAME, configuration, WBEM_TEST_QUERY, WBEM_TEST_NAMESPACE, telemetryManager);
			final SourceResult actual = wbemExtension.processSource(
				WbemSource.builder().query(WBEM_TEST_QUERY).namespace(WBEM_TEST_NAMESPACE).build(),
				CONNECTOR_ID,
				telemetryManager
			);

			final SourceResult expected = SourceResult.empty();
			assertEquals(expected, actual);
		}

		{
			doReturn(Collections.emptyList()).when(wbemRequestExecutorSpy)
				.executeWbem(HOST_NAME, configuration, WBEM_TEST_QUERY, WBEM_TEST_NAMESPACE, telemetryManager);
			final SourceResult actual = wbemExtension.processSource(
				WbemSource.builder().query(WBEM_TEST_QUERY).namespace(WBEM_TEST_NAMESPACE).build(),
				CONNECTOR_ID,
				telemetryManager
			);

			final SourceResult expected = SourceResult.empty();
			assertEquals(expected, actual);
		}
	}

	@Test
	void testProcessWbemSourceNoWbemConfiguration() {
		initWbem();

		telemetryManager.getHostConfiguration().setConfigurations(Map.of());

		assertTrue(
			(wbemExtension.processSource(
				WbemSource.builder().query(WBEM_TEST_NAMESPACE).build(),
				CONNECTOR_ID,
				telemetryManager
			)).isFailed()
		);
	}

	@Test
	void tesExecuteQuery() throws Exception {
		initWbem();

		doReturn(EXECUTE_WBEM_RESULT).when(wbemRequestExecutorSpy)
			.executeWbem(anyString(), any(WbemConfiguration.class), anyString(), anyString(), any(TelemetryManager.class));

		final ObjectNode queryNode = JsonNodeFactory.instance.objectNode();
		queryNode.set("query", new TextNode(WBEM_TEST_QUERY));
		WbemConfiguration configuration = WbemConfiguration.builder()
			.hostname(HOST_NAME)
			.username(USERNAME)
			.password(PASSWORD.toCharArray())
			.timeout(120L)
			.namespace(WBEM_TEST_NAMESPACE)
			.vCenter("vcenter")
			.protocol(TransportProtocols.HTTPS)
			.build();
		final String result = wbemExtension.executeQuery(configuration, queryNode);
		final String expectedResult = TextTableHelper.generateTextTable(
			StringHelper.extractColumns(WBEM_TEST_QUERY),
			EXECUTE_WBEM_RESULT
		);
		assertEquals(expectedResult, result);
	}

	@Test
	void tesExecuteQueryThrow() throws Exception {
		initWbem();

		doThrow(ClientException.class).when(wbemRequestExecutorSpy)
			.executeWbem(anyString(), any(WbemConfiguration.class), anyString(), anyString(), any(TelemetryManager.class));

		final ObjectNode queryNode = JsonNodeFactory.instance.objectNode();
		queryNode.set("query", new TextNode(WBEM_TEST_QUERY));
		WbemConfiguration configuration = WbemConfiguration.builder()
			.hostname(HOST_NAME)
			.username(USERNAME)
			.password(PASSWORD.toCharArray())
			.timeout(120L)
			.namespace(WBEM_TEST_NAMESPACE)
			.vCenter("vcenter")
			.protocol(TransportProtocols.HTTPS)
			.build();
		assertThrows(ClientException.class, () -> wbemExtension.executeQuery(configuration, queryNode));
	}
}
