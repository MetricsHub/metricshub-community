package org.metricshub.extension.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.KnownMonitorType.HOST;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.common.HttpMethod;
import org.metricshub.engine.connector.model.common.ResultContent;
import org.metricshub.engine.connector.model.identity.criterion.HttpCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.extension.HttpResult;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.http.utils.HttpRequest;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class HttpExtensionTest {

	@Mock
	private HttpRequestExecutor httpRequestExecutorMock;

	@InjectMocks
	private HttpExtension httpExtension;

	private TelemetryManager telemetryManager;

	private static final String TEST_URL = "/test";
	private static final String HTTP_CRITERION_TYPE = "http";
	private static final String HOST_NAME = "test-host" + UUID.randomUUID().toString();
	private static final String CONNECTOR_ID = "connector";
	private static final String TEST_BODY = "test body";
	private static final String RESULT = "result";
	private static final String ERROR = "error";
	private static final String HTTP_GET = "GET";
	private static final String TEST_HEADER = "Content-Type: application/xml";
	private static final String HTTP_SUCCESSFUL_RESPONSE = "Successful HTTP query";

	/**
	 * Creates a TelemetryManager instance with an HTTP configuration.
	 */
	void initHttp() {
		final Monitor hostMonitor = Monitor.builder().type(HOST.getKey()).isEndpoint(true).build();

		final Map<String, Map<String, Monitor>> monitors = new HashMap<>(
			Map.of(HOST.getKey(), Map.of(HOST_NAME, hostMonitor))
		);

		final HttpConfiguration httpConfiguration = HttpConfiguration.builder().hostname(HOST_NAME).build();

		final Connector connector = Connector.builder().build();

		final Map<String, Connector> store = Map.of(CONNECTOR_ID, connector);

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(store);

		telemetryManager = TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOST_NAME)
					.hostId(HOST_NAME)
					.hostType(DeviceKind.LINUX)
					.configurations(Map.of(HttpConfiguration.class, httpConfiguration))
					.build()
			)
			.connectorStore(connectorStore)
			.build();
	}

	@Test
	void testCheckHttpDownHealth() {
		initHttp();

		// Mock the response of the connectivity probe
		doReturn(null).when(httpRequestExecutorMock)
			.executeHttp(any(HttpRequest.class), anyBoolean(), any(TelemetryManager.class));

		Optional<Boolean> result = httpExtension.checkConnectivity(telemetryManager);

		// Assert the result
		assertFalse(result.get());
	}

	@Test
	void testGetHostTime() {
		initHttp();
		final HttpConfiguration httpConfiguration = (HttpConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(HttpConfiguration.class);
		httpConfiguration.setUsername("user");
		httpConfiguration.setPassword("pass".toCharArray());
		final ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
		// A 401 has a Date header too
		doReturn(new HttpResult(401, "Server: x\ndate: Sat, 12 Dec 2026 10:30:05 GMT\n", "")).when(httpRequestExecutorMock)
			.executeHttpRequest(request.capture(), eq(false), eq(telemetryManager));

		assertEquals(Optional.of(1797071405L), httpExtension.getHostTime(telemetryManager));
		// Anonymous: the configured credentials are not sent
		assertNull(request.getValue().getHttpConfiguration().getUsername());
		assertEquals("/", request.getValue().getPath());
		assertEquals("user", httpConfiguration.getUsername());

		assertEquals(Optional.empty(), HttpExtension.parseDateHeader("Server: x\n"));
		assertEquals(Optional.empty(), HttpExtension.parseDateHeader("Date: yesterday\n"));
		assertEquals(Optional.empty(), HttpExtension.parseDateHeader(null));
	}

	@Test
	void testCheckHttpUpHealth() {
		initHttp();

		// Mock the response of the connectivity probe
		doReturn("success").when(httpRequestExecutorMock)
			.executeHttp(any(HttpRequest.class), anyBoolean(), any(TelemetryManager.class));

		Optional<Boolean> result = httpExtension.checkConnectivity(telemetryManager);

		// Assert the result
		assertTrue(result.get());
	}

	@Test
	void testCheckConnectivitySendsNoAuthorizationHeader() throws IOException {
		final List<String> authorizations = new CopyOnWriteArrayList<>();
		final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			authorizations.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
			exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"device\"");
			exchange.sendResponseHeaders(401, -1);
			exchange.close();
		});
		server.start();
		try {
			final HttpConfiguration httpConfiguration = HttpConfiguration.builder()
				.hostname("127.0.0.1")
				.https(false)
				.port(server.getAddress().getPort())
				.username("user")
				.password("secret".toCharArray())
				.build();
			final TelemetryManager manager = TelemetryManager.builder()
				.hostConfiguration(
					HostConfiguration.builder()
						.hostname("127.0.0.1")
						.hostId("127.0.0.1")
						.hostType(DeviceKind.LINUX)
						.configurations(Map.of(HttpConfiguration.class, httpConfiguration))
						.build()
				)
				.build();

			// The 401 is an answer: the service answers
			assertEquals(Optional.of(true), new HttpExtension(new HttpRequestExecutor()).checkConnectivity(manager));

			// One request, without an Authorization header, although the configuration has credentials
			assertEquals(List.of("null"), authorizations);
		} finally {
			server.stop(0);
		}
	}

	@Test
	void testCheckProtocolGivesNoVerdict() {
		initHttp();

		assertEquals(Optional.empty(), httpExtension.checkProtocol(telemetryManager));
	}

	@Test
	void testIsValidConfiguration() {
		assertTrue(httpExtension.isValidConfiguration(HttpConfiguration.builder().build()));
		assertFalse(httpExtension.isValidConfiguration(new IConfiguration() {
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
		assertFalse(httpExtension.getSupportedSources().isEmpty());
		assertTrue(httpExtension.getSupportedSources().contains(HttpSource.class));
	}

	@Test
	void testGetSupportedCriteria() {
		assertFalse(httpExtension.getSupportedCriteria().isEmpty());
		assertTrue(httpExtension.getSupportedCriteria().contains(HttpCriterion.class));
	}

	@Test
	void testGetConfigurationToSourceMapping() {
		assertFalse(httpExtension.getConfigurationToSourceMapping().isEmpty());
	}

	@Test
	void testIsSupportedConfigurationType() {
		assertTrue(httpExtension.isSupportedConfigurationType(HTTP_CRITERION_TYPE));
		assertFalse(httpExtension.isSupportedConfigurationType("snmp"));
	}

	@Test
	void testBuildConfiguration() throws InvalidConfigurationException {
		final ObjectNode configuration = JsonNodeFactory.instance.objectNode();
		configuration.set("https", BooleanNode.FALSE);
		configuration.set("username", new TextNode("username"));
		configuration.set("password", new TextNode("password"));
		configuration.set("port", new IntNode(443));
		configuration.set("timeout", new TextNode("120"));

		assertEquals(
			HttpConfiguration.builder()
				.https(false)
				.username("username")
				.password("password".toCharArray())
				.port(443)
				.timeout(120L)
				.build(),
			httpExtension.buildConfiguration(HTTP_CRITERION_TYPE, configuration, value -> value)
		);

		assertEquals(
			HttpConfiguration.builder()
				.https(false)
				.username("username")
				.password("password".toCharArray())
				.port(443)
				.timeout(120L)
				.build(),
			httpExtension.buildConfiguration(HTTP_CRITERION_TYPE, configuration, null)
		);
	}

	@Test
	void testProcessCriterionNullTest() {
		initHttp();

		final HttpCriterion httpCriterion = null;

		assertThrows(
			IllegalArgumentException.class,
			() -> httpExtension.processCriterion(httpCriterion, CONNECTOR_ID, telemetryManager, true)
		);
	}

	@Test
	void testProcessCriterionConfigurationNullTest() {
		initHttp();

		telemetryManager.getHostConfiguration().setConfigurations(Map.of());

		final HttpCriterion httpCriterion = HttpCriterion.builder()
			.type(HTTP_CRITERION_TYPE)
			.method(HttpMethod.GET)
			.url(TEST_URL)
			.body(TEST_BODY)
			.resultContent(ResultContent.ALL)
			.expectedResult(RESULT)
			.errorMessage(ERROR)
			.build();

		assertEquals(
			CriterionTestResult.empty(),
			httpExtension.processCriterion(httpCriterion, CONNECTOR_ID, telemetryManager, true)
		);
	}

	@Test
	void testProcessCriterionNoHostConfiguration() {
		initHttp();

		telemetryManager.setHostConfiguration(null);

		final HttpCriterion httpCriterion = HttpCriterion.builder()
			.type(HTTP_CRITERION_TYPE)
			.method(HttpMethod.GET)
			.url(TEST_URL)
			.body(TEST_BODY)
			.resultContent(ResultContent.ALL)
			.expectedResult(RESULT)
			.errorMessage(ERROR)
			.build();

		assertEquals(
			CriterionTestResult.empty(),
			httpExtension.processCriterion(httpCriterion, CONNECTOR_ID, telemetryManager, true)
		);
	}

	@Test
	void testProcessCriterionRequestWrongResultTest() {
		initHttp();

		final HttpCriterion httpCriterion = HttpCriterion.builder()
			.type(HTTP_CRITERION_TYPE)
			.method(HttpMethod.GET)
			.url(TEST_URL)
			.body(TEST_BODY)
			.resultContent(ResultContent.ALL)
			.expectedResult(RESULT)
			.errorMessage(ERROR)
			.build();

		final String result = "Something went Wrong";
		final HttpRequest httpRequest = HttpRequest.builder()
			.hostname(HOST_NAME)
			.method(HTTP_GET)
			.url(httpCriterion.getUrl())
			.header(httpCriterion.getHeader(), Map.of(), CONNECTOR_ID, HOST_NAME)
			.body(httpCriterion.getBody(), Map.of(), CONNECTOR_ID, HOST_NAME)
			.httpConfiguration(
				(HttpConfiguration) telemetryManager.getHostConfiguration().getConfigurations().get(HttpConfiguration.class)
			)
			.resultContent(httpCriterion.getResultContent())
			.authenticationToken(httpCriterion.getAuthenticationToken())
			.build();
		doReturn(result).when(httpRequestExecutorMock).executeHttp(httpRequest, false, telemetryManager);

		final String message = String.format(
			"Hostname %s - HTTP test failed - " +
				"The result (%s) returned by the HTTP test did not match the expected result (%s)." +
				"Expected value: %s - returned value %s.",
			HOST_NAME,
			result,
			RESULT,
			RESULT,
			result
		);
		final CriterionTestResult criterionTestResult = httpExtension.processCriterion(
			httpCriterion,
			CONNECTOR_ID,
			telemetryManager,
			false
		);

		assertEquals(result, criterionTestResult.getResult());
		assertFalse(criterionTestResult.isSuccess());
		assertEquals(message, criterionTestResult.getMessage());
		assertNull(criterionTestResult.getException());
	}

	@Test
	void testProcessCriterionOk() {
		// Test case where the HTTP request is executed successfully and matches the
		// expected result
		{
			initHttp();

			final HttpCriterion httpCriterion = HttpCriterion.builder()
				.type(HTTP_CRITERION_TYPE)
				.method(HttpMethod.GET)
				.url(TEST_URL)
				.body(TEST_BODY)
				.resultContent(ResultContent.ALL)
				.expectedResult(RESULT)
				.errorMessage(ERROR)
				.build();

			final HttpRequest httpRequest = HttpRequest.builder()
				.hostname(HOST_NAME)
				.method(HTTP_GET)
				.url(httpCriterion.getUrl())
				.header(httpCriterion.getHeader(), Map.of(), CONNECTOR_ID, HOST_NAME)
				.body(httpCriterion.getBody(), Map.of(), CONNECTOR_ID, HOST_NAME)
				.httpConfiguration(
					(HttpConfiguration) telemetryManager.getHostConfiguration().getConfigurations().get(HttpConfiguration.class)
				)
				.resultContent(httpCriterion.getResultContent())
				.authenticationToken(httpCriterion.getAuthenticationToken())
				.build();
			doReturn(RESULT).when(httpRequestExecutorMock).executeHttp(httpRequest, true, telemetryManager);

			final String message = String.format("Hostname %s - HTTP test succeeded. Returned result: result.", HOST_NAME);
			final CriterionTestResult criterionTestResult = httpExtension.processCriterion(
				httpCriterion,
				CONNECTOR_ID,
				telemetryManager,
				true
			);

			assertEquals(RESULT, criterionTestResult.getResult());
			assertTrue(criterionTestResult.isSuccess());
			assertEquals(message, criterionTestResult.getMessage());
			assertNull(criterionTestResult.getException());
		}
		// Test case where the HTTP request is executed successfully and there is no expected matching result
		{
			initHttp();

			final HttpCriterion httpCriterion = HttpCriterion.builder()
				.type(HTTP_CRITERION_TYPE)
				.method(HttpMethod.GET)
				.url(TEST_URL)
				.body(TEST_BODY)
				.resultContent(ResultContent.ALL)
				.expectedResult(null)
				.errorMessage(ERROR)
				.build();

			final HttpRequest httpRequest = HttpRequest.builder()
				.hostname(HOST_NAME)
				.method(HTTP_GET)
				.url(httpCriterion.getUrl())
				.header(httpCriterion.getHeader(), Map.of(), CONNECTOR_ID, HOST_NAME)
				.body(httpCriterion.getBody(), Map.of(), CONNECTOR_ID, HOST_NAME)
				.httpConfiguration(
					(HttpConfiguration) telemetryManager.getHostConfiguration().getConfigurations().get(HttpConfiguration.class)
				)
				.resultContent(httpCriterion.getResultContent())
				.authenticationToken(httpCriterion.getAuthenticationToken())
				.build();
			doReturn(RESULT).when(httpRequestExecutorMock).executeHttp(httpRequest, false, telemetryManager);

			final String message = String.format("Hostname %s - HTTP test succeeded. Returned result: result.", HOST_NAME);
			final CriterionTestResult criterionTestResult = httpExtension.processCriterion(
				httpCriterion,
				CONNECTOR_ID,
				telemetryManager,
				false
			);

			assertEquals(RESULT, criterionTestResult.getResult());
			assertTrue(criterionTestResult.isSuccess());
			assertEquals(message, criterionTestResult.getMessage());
			assertNull(criterionTestResult.getException());
		}
	}

	@Test
	void testProcessCriterionNullResultKo() {
		initHttp();

		final HttpCriterion httpCriterion = HttpCriterion.builder()
			.type(HTTP_CRITERION_TYPE)
			.method(HttpMethod.GET)
			.url(TEST_URL)
			.body(TEST_BODY)
			.resultContent(ResultContent.ALL)
			.expectedResult(null)
			.errorMessage(ERROR)
			.build();

		final HttpRequest httpRequest = HttpRequest.builder()
			.hostname(HOST_NAME)
			.method(HTTP_GET)
			.url(httpCriterion.getUrl())
			.header(httpCriterion.getHeader(), Map.of(), CONNECTOR_ID, HOST_NAME)
			.body(httpCriterion.getBody(), Map.of(), CONNECTOR_ID, HOST_NAME)
			.httpConfiguration(
				(HttpConfiguration) telemetryManager.getHostConfiguration().getConfigurations().get(HttpConfiguration.class)
			)
			.resultContent(httpCriterion.getResultContent())
			.authenticationToken(httpCriterion.getAuthenticationToken())
			.build();
		doReturn(null).when(httpRequestExecutorMock).executeHttp(httpRequest, false, telemetryManager);

		final CriterionTestResult criterionTestResult = httpExtension.processCriterion(
			httpCriterion,
			CONNECTOR_ID,
			telemetryManager,
			true
		);

		assertFalse(criterionTestResult.isSuccess());
	}

	/**
	 * A criterion that verifies the credentials: accepted when it passes, refused on any answer that fails it (a 401
	 * or a 403 whatever its text), no verdict without an answer. Other criteria give no verdict.
	 */
	@Test
	void testProcessCriterionAuthenticationVerdict() {
		initHttp();
		final HttpCriterion httpCriterion = HttpCriterion.builder()
			.type(HTTP_CRITERION_TYPE)
			.method(HttpMethod.GET)
			.url(TEST_URL)
			.resultContent(ResultContent.BODY)
			.expectedResult(RESULT)
			.authenticationCheck(true)
			.build();

		final Map<HttpResult, Boolean> verdicts = new HashMap<>();
		verdicts.put(new HttpResult(200, "", RESULT), true);
		verdicts.put(new HttpResult(200, "", "other"), false);
		verdicts.put(new HttpResult(401, "", RESULT), false);
		verdicts.put(new HttpResult(403, "", RESULT), false);
		verdicts.put(new HttpResult(404, "", RESULT), false);
		verdicts.put(new HttpResult(500, "", RESULT), false);
		verdicts.forEach((response, accepted) -> {
			doReturn(response).when(httpRequestExecutorMock)
				.executeHttpResponse(any(HttpRequest.class), anyBoolean(), any(TelemetryManager.class));
			final CriterionTestResult result = httpExtension.processCriterion(
				httpCriterion,
				CONNECTOR_ID,
				telemetryManager,
				true
			);
			assertEquals(accepted, result.getAuthentication(), response.toString());
			// The extension names the protocol of its verdict
			assertEquals("http", result.getAuthenticationProtocol(), response.toString());
			// Only a 401 or a 403 is a refusal of the credentials, the other failures are not
			assertEquals(
				response.statusCode() == 401 || response.statusCode() == 403,
				result.isCredentialsRefused(),
				response.toString()
			);
		});

		// A refusal whose text matches is still a refusal
		final HttpCriterion withStatus = HttpCriterion.builder()
			.type(HTTP_CRITERION_TYPE)
			.method(HttpMethod.GET)
			.url(TEST_URL)
			.resultContent(ResultContent.ALL_WITH_STATUS)
			.expectedResult("Status")
			.authenticationCheck(true)
			.build();
		for (final int status : new int[] { 401, 403 }) {
			doReturn(new HttpResult(status, "", "")).when(httpRequestExecutorMock)
				.executeHttpResponse(any(HttpRequest.class), anyBoolean(), any(TelemetryManager.class));
			final CriterionTestResult refused = httpExtension.processCriterion(
				withStatus,
				CONNECTOR_ID,
				telemetryManager,
				true
			);
			assertTrue(refused.isSuccess());
			assertFalse(refused.getAuthentication(), "Status " + status);
			assertTrue(refused.isCredentialsRefused(), "Status " + status);
		}

		// No answer: no verdict
		doReturn(null).when(httpRequestExecutorMock)
			.executeHttpResponse(any(HttpRequest.class), anyBoolean(), any(TelemetryManager.class));
		final CriterionTestResult unanswered = httpExtension.processCriterion(
			httpCriterion,
			CONNECTOR_ID,
			telemetryManager,
			true
		);
		assertFalse(unanswered.isSuccess());
		assertNull(unanswered.getAuthentication());
		assertNull(unanswered.getAuthenticationProtocol());
		assertFalse(unanswered.isCredentialsRefused());

		// A criterion that does not verify the credentials gives no verdict
		doReturn(RESULT).when(httpRequestExecutorMock)
			.executeHttp(any(HttpRequest.class), anyBoolean(), any(TelemetryManager.class));
		final CriterionTestResult other = httpExtension.processCriterion(
			HttpCriterion.builder()
				.type(HTTP_CRITERION_TYPE)
				.method(HttpMethod.GET)
				.url(TEST_URL)
				.resultContent(ResultContent.BODY)
				.expectedResult(RESULT)
				.build(),
			CONNECTOR_ID,
			telemetryManager,
			true
		);
		assertTrue(other.isSuccess());
		assertNull(other.getAuthentication());

		// Without HTTP configuration: no verdict
		telemetryManager.getHostConfiguration().setConfigurations(Map.of());
		assertNull(httpExtension.processCriterion(httpCriterion, CONNECTOR_ID, telemetryManager, true).getAuthentication());
	}

	@Test
	void testProcessHttpSourceOk() {
		initHttp();

		doReturn(SourceResult.ofText(RESULT)).when(httpRequestExecutorMock)
			.executeHttpSource(any(HttpRequest.class), eq(true), any(TelemetryManager.class));
		final SourceResult actual = httpExtension.processSource(
			HttpSource.builder().url(TEST_URL).method(HttpMethod.GET).build(),
			CONNECTOR_ID,
			telemetryManager
		);

		final SourceResult expected = SourceResult.ofText(RESULT);
		assertEquals(expected, actual);
	}

	@Test
	void testProcessHttpSourceThrowsException() {
		initHttp();

		doThrow(new RuntimeException("exception")).when(httpRequestExecutorMock)
			.executeHttpSource(any(HttpRequest.class), eq(true), any(TelemetryManager.class));
		final SourceResult actual = httpExtension.processSource(
			HttpSource.builder().url(TEST_URL).method(HttpMethod.GET).build(),
			CONNECTOR_ID,
			telemetryManager
		);

		assertEquals(SourceResult.failed("HTTP GET " + TEST_URL + ": RuntimeException: exception"), actual);
	}

	@Test
	void testProcessHttpSourceEmptyResultAndRefusal() {
		initHttp();

		// An empty body is an answer
		doReturn(SourceResult.ofText("")).when(httpRequestExecutorMock)
			.executeHttpSource(any(HttpRequest.class), eq(true), any(TelemetryManager.class));
		assertEquals(
			SourceResult.ofText(""),
			httpExtension.processSource(
				HttpSource.builder().url(TEST_URL).method(HttpMethod.GET).build(),
				CONNECTOR_ID,
				telemetryManager
			)
		);

		// A refused request fails, with the request in its error
		doReturn(SourceResult.failed("The server answered with the status 401.")).when(httpRequestExecutorMock)
			.executeHttpSource(any(HttpRequest.class), eq(true), any(TelemetryManager.class));
		assertEquals(
			SourceResult.failed("HTTP GET " + TEST_URL + ": The server answered with the status 401."),
			httpExtension.processSource(
				HttpSource.builder().url(TEST_URL).method(HttpMethod.GET).build(),
				CONNECTOR_ID,
				telemetryManager
			)
		);

		// A source that gives a path instead of a URL is named by its path
		assertEquals(
			SourceResult.failed("HTTP GET /redfish/v1/Systems: The server answered with the status 401."),
			httpExtension.processSource(
				HttpSource.builder().path("/redfish/v1/Systems").method(HttpMethod.GET).build(),
				CONNECTOR_ID,
				telemetryManager
			)
		);
	}

	@Test
	void testProcessHttpSourceNoHttpConfiguration() {
		initHttp();

		telemetryManager.getHostConfiguration().setConfigurations(Map.of());

		assertEquals(
			SourceResult.failed("HTTP GET " + TEST_URL + ": HTTP is not configured on the host."),
			httpExtension.processSource(
				HttpSource.builder().url(TEST_URL).method(HttpMethod.GET).build(),
				CONNECTOR_ID,
				telemetryManager
			)
		);
	}

	@Test
	void testExecuteQuery() {
		initHttp();
		HttpConfiguration httpConfiguration = (HttpConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(HttpConfiguration.class);
		ObjectNode httpQueryConfiguration = JsonNodeFactory.instance.objectNode();
		httpQueryConfiguration.set("hostname", new TextNode(HOST_NAME));
		httpQueryConfiguration.set("method", new TextNode("GET"));
		httpQueryConfiguration.set("url", new TextNode(TEST_URL));
		httpQueryConfiguration.set("header", new TextNode(TEST_HEADER));
		httpQueryConfiguration.set("body", new TextNode(TEST_BODY));

		HttpRequest httpRequest = HttpRequest.builder()
			.hostname(HOST_NAME)
			.httpConfiguration(httpConfiguration)
			.method(HTTP_GET)
			.url(TEST_URL)
			.header(TEST_HEADER, Map.of(), "", HOST_NAME)
			.body(TEST_BODY, Map.of(), "", HOST_NAME)
			.resultContent(ResultContent.detect(ResultContent.ALL_WITH_STATUS.getName()))
			.build();

		// Mock HTTP Client response
		doReturn(HTTP_SUCCESSFUL_RESPONSE).when(httpRequestExecutorMock)
			.executeHttp(eq(httpRequest), anyBoolean(), any(TelemetryManager.class));

		final String result = httpExtension.executeQuery(httpConfiguration, httpQueryConfiguration);
		assertEquals(HTTP_SUCCESSFUL_RESPONSE, result);
	}

	/**
	 * Runs the Redfish probe of the host type on a host, configured with credentials, that answers the given result.
	 *
	 * @param httpResult The answer to GET /redfish/v1/.
	 * @return The types the probe tells
	 */
	private Set<DeviceKind> detectHostTypesFromRedfishAnswer(final HttpResult httpResult) {
		final HttpConfiguration httpConfiguration = HttpConfiguration.builder()
			.hostname(HOST_NAME)
			.username("admin")
			.password("secret".toCharArray())
			.build();
		final TelemetryManager tm = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOST_NAME)
					.hostId(HOST_NAME)
					.configurations(Map.of(HttpConfiguration.class, httpConfiguration))
					.build()
			)
			.build();
		doReturn(httpResult).when(httpRequestExecutorMock)
			.executeHttpRequest(any(HttpRequest.class), anyBoolean(), any(TelemetryManager.class));
		return httpExtension.detectHostTypes(tm);
	}

	@Test
	void testDetectHostTypesSendsNoCredentials() {
		final HttpConfiguration httpConfiguration = HttpConfiguration.builder()
			.hostname(HOST_NAME)
			.port(8443)
			.username("admin")
			.password("secret".toCharArray())
			.build();
		final TelemetryManager tm = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOST_NAME)
					.hostId(HOST_NAME)
					.configurations(Map.of(HttpConfiguration.class, httpConfiguration))
					.build()
			)
			.build();
		final ArgumentCaptor<HttpRequest> requestCaptor = ArgumentCaptor.forClass(HttpRequest.class);
		doReturn(new HttpResult(401, "", "")).when(httpRequestExecutorMock)
			.executeHttpRequest(requestCaptor.capture(), anyBoolean(), any(TelemetryManager.class));

		httpExtension.detectHostTypes(tm);

		final HttpRequest request = requestCaptor.getValue();
		assertEquals("GET", request.getMethod());
		assertEquals(HttpExtension.REDFISH_SERVICE_ROOT, request.getPath());
		assertEquals(8443, request.getHttpConfiguration().getPort());
		assertNull(request.getHttpConfiguration().getUsername());
		assertNull(request.getHttpConfiguration().getPassword());
		// The configuration of the host keeps its credentials
		assertEquals("admin", httpConfiguration.getUsername());
		assertEquals("secret", new String(httpConfiguration.getPassword()));
	}

	@Test
	void testDetectHostTypesRedfishIsManagementCard() {
		assertEquals(
			Set.of(DeviceKind.OOB),
			detectHostTypesFromRedfishAnswer(
				new HttpResult(200, "", "{\"@odata.id\": \"/redfish/v1/\", \"RedfishVersion\": \"1.15.0\", \"Systems\": {}}")
			)
		);
	}

	@Test
	void testDetectHostTypesSwordfishIsStorage() {
		assertEquals(
			Set.of(DeviceKind.STORAGE),
			detectHostTypesFromRedfishAnswer(
				new HttpResult(200, "", "{\"RedfishVersion\": \"1.8.0\", \"StorageServices\": {\"@odata.id\": \"/x\"}}")
			)
		);
		assertEquals(
			Set.of(DeviceKind.STORAGE),
			detectHostTypesFromRedfishAnswer(
				new HttpResult(200, "", "{\"RedfishVersion\": \"1.8.0\", \"StorageSystems\": {\"@odata.id\": \"/y\"}}")
			)
		);
	}

	@Test
	void testDetectHostTypesNonRedfishAnswerTellsNothing() {
		// A web server runs on any system
		assertEquals(Set.of(), detectHostTypesFromRedfishAnswer(new HttpResult(200, "", "<html>Welcome</html>")));
		assertEquals(Set.of(), detectHostTypesFromRedfishAnswer(new HttpResult(404, "", null)));
		assertEquals(Set.of(), detectHostTypesFromRedfishAnswer(new HttpResult(404, "", "Not Found")));
	}

	@Test
	void testDetectHostTypesEmptyWithoutAnswer() {
		assertTrue(detectHostTypesFromRedfishAnswer(null).isEmpty());
	}

	@Test
	void testDetectHostTypesEmptyWithoutHttpConfiguration() {
		final TelemetryManager tm = TelemetryManager.builder()
			.hostConfiguration(HostConfiguration.builder().hostname(HOST_NAME).configurations(Map.of()).build())
			.build();
		assertTrue(httpExtension.detectHostTypes(tm).isEmpty());
	}
}
