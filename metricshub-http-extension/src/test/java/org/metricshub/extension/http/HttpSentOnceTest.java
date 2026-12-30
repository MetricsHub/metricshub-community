package org.metricshub.extension.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.helpers.MetricsHubConstants;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.common.HttpMethod;
import org.metricshub.engine.connector.model.common.ResultContent;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.HttpResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.tool.ToolStrategy;
import org.metricshub.engine.telemetry.MonitorFactory;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.http.client.HttpClient;
import org.metricshub.extension.http.client.HttpResponse;
import org.metricshub.engine.tool.ToolText;

/**
 * How many times a request reaches a local server that counts them, when it closes the connection without a response
 * or answers 503: once for the operation of a destructive tool, while the monitoring keeps its retries.
 */
class HttpSentOnceTest {

	private static final String CONNECTOR_ID = "TestDestructiveHttpTool";
	private static final String OPERATION = "/operation";
	private static final String UNAVAILABLE = "503 Service Unavailable";
	private static final Pattern CONTENT_LENGTH = Pattern.compile("(?im)^content-length: *(\\d+)");

	/**
	 * What a server that closes the connection without a response answers
	 */
	private static final String CLOSED = "";

	private static final String BASIC_CHALLENGE = "401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"test\"";

	/**
	 * user:pass
	 */
	private static final String BASIC_CREDENTIALS = "Authorization: Basic dXNlcjpwYXNz";

	private final HttpExtension httpExtension = new HttpExtension();

	/**
	 * The requests received, each as its header and its body
	 */
	private final List<String> requests = new CopyOnWriteArrayList<>();

	/**
	 * The status of the answer to a request and its additional headers, empty to close the connection without a response
	 */
	private volatile UnaryOperator<String> answer;

	private ServerSocket server;

	@BeforeEach
	void startServer() throws IOException {
		server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
		Thread.ofVirtual().start(() -> {
			while (!server.isClosed()) {
				try (Socket socket = server.accept()) {
					handle(socket);
				} catch (IOException _) {
					// The server is stopped, or the client is gone
				}
			}
		});
	}

	@AfterEach
	void stopServer() throws IOException {
		server.close();
	}

	/**
	 * Reads one request and answers it, or not.
	 *
	 * @param socket The connection
	 * @throws IOException when the connection is lost
	 */
	private void handle(final Socket socket) throws IOException {
		final InputStream input = socket.getInputStream();
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		String header = "";
		while (!header.endsWith("\r\n\r\n")) {
			final int next = input.read();
			if (next < 0) {
				return;
			}
			bytes.write(next);
			header = bytes.toString(StandardCharsets.UTF_8);
		}
		final Matcher length = CONTENT_LENGTH.matcher(header);
		final int bodyLength = length.find() ? Integer.parseInt(length.group(1)) : 0;
		final String request = header + new String(input.readNBytes(bodyLength), StandardCharsets.UTF_8);
		requests.add(request);

		final String status = answer.apply(request);
		if (!status.isEmpty()) {
			socket.getOutputStream()
				.write(
					("HTTP/1.1 " + status + "\r\nContent-Length: 4\r\nConnection: close\r\n\r\ndone").getBytes(
						StandardCharsets.UTF_8
					)
				);
		}
	}

	private long received(final String path) {
		return requests.stream()
			.filter(request -> request.lines().findFirst().orElse("").contains(" " + path + " "))
			.count();
	}

	private HttpConfiguration configuration() {
		return HttpConfiguration.builder()
			.hostname("127.0.0.1")
			.port(server.getLocalPort())
			.https(false)
			.timeout(10L)
			.username("user")
			.password("pass".toCharArray())
			.build();
	}

	private TelemetryManager host(final boolean destructiveTool) {
		return TelemetryManager.builder()
			.connectorStore(new ConnectorStore(Path.of("src", "test", "resources", "test-files", "tool")))
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId("127.0.0.1")
					.hostname("127.0.0.1")
					.hostType(DeviceKind.LINUX)
					.configurations(Map.of(HttpConfiguration.class, configuration()))
					.retryDelay(0)
					.build()
			)
			.destructiveTool(destructiveTool)
			.build();
	}

	private static HttpSource source(final HttpMethod method, final String body) {
		return HttpSource.builder()
			.type("http")
			.key("operation")
			.method(method)
			.path(OPERATION)
			.body(body)
			.resultContent(ResultContent.BODY)
			.build();
	}

	private SourceResult runTool(final String toolName) {
		final TelemetryManager telemetryManager = host(false);
		MonitorFactory.builder()
			.telemetryManager(telemetryManager)
			.discoveryTime(System.currentTimeMillis())
			.keys(new HashSet<>(Set.of(MetricsHubConstants.HOST_NAME)))
			.build()
			.createEndpointHostMonitor();
		final ToolStrategy strategy = ToolStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(System.currentTimeMillis())
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(httpExtension)).build())
			.connector(telemetryManager.getConnectorStore().getStore().get(CONNECTOR_ID))
			.toolName(toolName)
			.arguments(Collections.emptyMap())
			.build();
		strategy.run();
		assertFalse(telemetryManager.isDestructiveTool());
		return strategy.getResult();
	}

	@Test
	void testDestructiveToolSendsItsOperationOnce() {
		// A proxy answers 503: the server may have executed the operation. The login and the logout are retried as usual
		answer = _ -> UNAVAILABLE;
		assertTrue(runTool("reset").getError().contains("503"));
		assertEquals(1, received(OPERATION));
		assertEquals(2, received("/login"));
		assertEquals(2, received("/logout"));

		// The connection closes before the response
		requests.clear();
		answer = request -> request.contains(OPERATION) ? CLOSED : "200 OK";
		assertTrue(runTool("reset").isFailed());
		assertEquals(1, received(OPERATION));
	}

	@Test
	void testOtherToolIsRetried() {
		answer = request -> request.contains(OPERATION) ? UNAVAILABLE : "200 OK";
		assertTrue(runTool("search").isFailed());
		assertEquals(2, received(OPERATION));
	}

	@ParameterizedTest
	@CsvSource(
		{ // With and without a body: neither is sent again
			"POST, {}",
			"POST, ''",
			"PUT, {}",
			"PUT, ''",
			"DELETE, {}",
			"DELETE, ''" }
	)
	void testDestructiveToolSendsEachMethodOnce(final HttpMethod method, final String body) {
		for (final String status : List.of(CLOSED, UNAVAILABLE)) {
			answer = _ -> status;

			// An http source, then executeHttpRequest and executeHttpJsonRequest of AWK
			requests.clear();
			assertTrue(httpExtension.processSource(source(method, body), CONNECTOR_ID, host(true)).isFailed());
			assertEquals(1, requests.size());

			requests.clear();
			final HttpResult result = httpExtension.executeHttpRequest(source(method, body), CONNECTOR_ID, host(true));
			if (status.isEmpty()) {
				assertNull(result);
			} else {
				assertEquals(503, result.statusCode());
			}
			assertEquals(1, requests.size());
			assertTrue(requests.get(0).endsWith("\r\n\r\n" + body), requests.get(0));
		}
	}

	@ParameterizedTest
	@EnumSource(HttpMethod.class)
	void testMonitoringSourceIsRetriedOnErrorStatus(final HttpMethod method) {
		answer = _ -> UNAVAILABLE;
		assertTrue(httpExtension.processSource(source(method, null), CONNECTOR_ID, host(false)).isFailed());
		assertEquals(2, requests.size());
	}

	@ParameterizedTest
	@CsvSource({ "GET, 2", "PUT, 2", "DELETE, 2", "POST, 1" })
	void testMonitoringSourceOnClosedConnection(final HttpMethod method, final int expected) {
		// The JDK sends the request again, except a POST
		answer = _ -> CLOSED;
		assertTrue(httpExtension.processSource(source(method, null), CONNECTOR_ID, host(false)).isFailed());
		assertEquals(expected, requests.size());
	}

	@ParameterizedTest
	@CsvSource({ "POST", "PUT", "DELETE" })
	void testDestructiveToolStillAuthenticates(final HttpMethod method) {
		answer = request -> request.contains(BASIC_CREDENTIALS) ? "200 OK" : BASIC_CHALLENGE;

		assertEquals("done", httpExtension.processSource(source(method, "{}"), CONNECTOR_ID, host(true)).asText());

		assertEquals(2, requests.size());
		assertTrue(requests.get(1).startsWith(method + " " + OPERATION + " "), requests.get(1));
		assertTrue(requests.get(1).endsWith("{}"), requests.get(1));
	}

	@ParameterizedTest
	@CsvSource({ "POST", "PUT", "DELETE" })
	void testAuthenticatedOperationIsSentOnce(final HttpMethod method) {
		// The server closes the connection after the request that it accepted: a lost connection, not a wrong password
		answer = request -> request.contains(BASIC_CREDENTIALS) ? CLOSED : BASIC_CHALLENGE;

		final SourceResult result = httpExtension.processSource(source(method, "{}"), CONNECTOR_ID, host(true));

		assertTrue(result.getError().contains("No response"), result.getError());
		assertEquals(1, requests.stream().filter(request -> request.contains(BASIC_CREDENTIALS)).count());
	}

	@ParameterizedTest
	@CsvSource(
		delimiter = ';',
		value = { // Only the charset parameter counts, as for the JDK
			"realm=\"utf-8 devices\"; ISO-8859-1",
			"realm=\"a, charset=utf-8\"; ISO-8859-1",
			"realm=\"test\", charset=\"UTF-8\"; UTF-8",
			"charset=utf-8, realm=\"test\"; UTF-8" }
	)
	void testCharsetOfTheBasicCredentials(final String parameters, final String charset) throws Exception {
		final String expected = "Authorization: Basic " + Base64.getEncoder().encodeToString("usér:pass".getBytes(charset));
		answer = request -> request.contains(expected)
			? "200 OK"
			: "401 Unauthorized\r\nWWW-Authenticate: Basic " + parameters;

		for (final String method : List.of("PUT", "PATCH")) {
			final HttpResponse response = HttpClient.sendRequest(
				"http://127.0.0.1:" + server.getLocalPort() + OPERATION,
				method,
				"usér",
				"pass".toCharArray(),
				null,
				null,
				10,
				true,
				true
			);
			assertEquals(200, response.getStatusCode());
		}
	}

	@Test
	void testPasswordIsNotSentInClearWhenTheServerKnowsDigest() {
		// The JDK prefers Digest too
		answer = request -> request.contains("Authorization: Digest ")
			? "200 OK"
			: BASIC_CHALLENGE + "\r\nWWW-Authenticate: Digest realm=\"test\", qop=\"auth\", algorithm=SHA-256, nonce=\"1\"";

		assertEquals("done", httpExtension.processSource(source(HttpMethod.PUT, "{}"), CONNECTOR_ID, host(true)).asText());

		assertTrue(requests.stream().noneMatch(request -> request.contains(BASIC_CREDENTIALS)));
	}

	@ParameterizedTest
	@CsvSource({ "302, GET", "303, GET", "307, POST" })
	void testDestructivePostFollowsARedirection(final int status, final String expectedMethod) {
		answer = request -> request.contains(" " + OPERATION + " ") ? status + " Redirect\r\nLocation: /moved" : "200 OK";

		assertEquals("done", httpExtension.processSource(source(HttpMethod.POST, "{}"), CONNECTOR_ID, host(true)).asText());

		assertEquals(2, requests.size());
		assertTrue(requests.get(1).startsWith(expectedMethod + " /moved "), requests.get(1));
	}

	@ParameterizedTest
	@CsvSource(
		{
			"PUT, 301, true",
			"PUT, 302, true",
			"DELETE, 303, true",
			"PUT, 307, false",
			"DELETE, 307, false",
			"DELETE, 308, false",
			"POST, 308, false" }
	)
	void testDestructiveToolReportsARedirection(final HttpMethod method, final int status, final boolean mayHaveRun) {
		answer = _ -> status + " Redirect\r\nLocation: http://localhost:1/moved";

		final SourceResult result = httpExtension.processSource(source(method, "{}"), CONNECTOR_ID, host(true));

		assertEquals(1, requests.size());
		assertEquals(
			"HTTP " +
				method +
				" /operation: The server answered with the status " +
				status +
				", a redirection that was not followed. " +
				(mayHaveRun
					? "The operation may have been executed: check before sending it again."
					: "The operation was not executed.") +
				"\nlocation: http://localhost:1/moved",
			result.getError()
		);

		// Who asks for the status gets it
		final HttpSource source = source(method, "{}");
		source.setResultContent(ResultContent.HTTP_STATUS);
		assertEquals(String.valueOf(status), httpExtension.processSource(source, CONNECTOR_ID, host(true)).asText());
	}

	@Test
	void testMonitoringSourceStillFollowsARedirection() {
		answer = request -> request.contains(" " + OPERATION + " ") ? "302 Found\r\nLocation: /moved" : "200 OK";
		assertEquals("done", httpExtension.processSource(source(HttpMethod.PUT, "{}"), CONNECTOR_ID, host(false)).asText());
		assertEquals(2, requests.size());

		// The JDK does not know this status: its answer is still the result
		answer = _ -> "308 Permanent Redirect\r\nLocation: /moved";
		assertEquals("done", httpExtension.processSource(source(HttpMethod.GET, null), CONNECTOR_ID, host(false)).asText());
	}

	@Test
	void testRequestToolSendsOnceAndGetToolIsRetried() throws Exception {
		answer = _ -> UNAVAILABLE;
		assertThrows(IllegalStateException.class, () -> runHttpTool("get", null, "all"));
		assertEquals(2, requests.size());

		requests.clear();
		assertThrows(IllegalStateException.class, () -> runHttpTool("request", "POST", "all"));
		assertEquals(1, requests.size());
	}

	private String runHttpTool(final String toolName, final String method, final String resultContent) throws Exception {
		final var arguments = JsonNodeFactory.instance.objectNode()
			.put("path", OPERATION)
			.put("header", "X-Test: value\nHost: ignored")
			.put("body", "{\"é\":1}")
			.put("resultContent", resultContent);
		if (method != null) {
			arguments.put("method", method);
		}
		return ((ToolText) httpExtension.executeTool(toolName, configuration(), arguments)).text();
	}

	@ParameterizedTest
	@CsvSource({ "get, GET", "request, POST", "request, PATCH" })
	void testHttpToolsReportAnErrorStatus(final String toolName, final String method) throws Exception {
		answer = _ -> "404 Not Found";

		// The body of the answer says why, often
		for (final String resultContent : List.of("body", "header", "all")) {
			assertEquals(
				"The server answered with the status 404.\ndone",
				assertThrows(IllegalStateException.class, () -> runHttpTool(toolName, method, resultContent)).getMessage()
			);
		}

		// Who asks for the status gets it
		assertEquals("404", runHttpTool(toolName, method, "http_status"));
	}

	@Test
	void testRequestToolSendsPatch() throws Exception {
		answer = _ -> "200 OK\r\nContent-Type: text/plain; charset=UTF-8";

		assertEquals("done", runHttpTool("request", "PATCH", "body"));

		assertEquals(1, requests.size());
		final String request = requests.get(0);
		assertTrue(request.startsWith("PATCH /operation HTTP/1.1\r\n"), request);
		assertTrue(request.contains("X-Test: value\r\n"), request);
		assertFalse(request.contains("ignored"), request);
		assertTrue(request.endsWith("{\"é\":1}"), request);
	}

	@ParameterizedTest
	@CsvSource({ "PUT", "DELETE", "PATCH" })
	void testUnauthorizedAnswerKeepsItsBody(final String method) throws Exception {
		// Without a username: a token in a header, for example. Without a timeout too
		answer = _ -> "401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"test\"";

		final HttpResponse response = HttpClient.sendRequest(
			"http://127.0.0.1:" + server.getLocalPort() + OPERATION,
			method,
			null,
			null,
			Map.of("X-Auth-Token", "token"),
			"{}",
			0,
			true,
			true
		);

		assertEquals(401, response.getStatusCode());
		assertEquals("done", response.getBody());
		assertEquals(1, requests.size());
	}

	@Test
	void testPatchIsSentOnce() {
		answer = _ -> UNAVAILABLE;
		assertThrows(IllegalStateException.class, () -> runHttpTool("request", "PATCH", "body"));
		assertEquals(1, requests.size());

		requests.clear();
		answer = _ -> CLOSED;
		assertThrows(IllegalStateException.class, () -> runHttpTool("request", "PATCH", "body"));
		assertEquals(1, requests.size());
	}

	@Test
	void testPatchAuthenticatesWithBasic() throws Exception {
		answer = request -> request.contains("Authorization: Basic dXNlcjpwYXNz")
			? "200 OK"
			: "401 Unauthorized\r\nWWW-Authenticate: Digest realm=\"test\", nonce=\"1\"\r\nWWW-Authenticate: Basic realm=\"test\"";
		assertEquals("done", runHttpTool("request", "PATCH", "body"));
		assertEquals(2, requests.size());

		// A refused password is sent once
		requests.clear();
		answer = _ -> "401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"test\"";
		assertThrows(IllegalStateException.class, () -> runHttpTool("request", "PATCH", "body"));
		assertEquals(1, requests.stream().filter(request -> request.contains("Authorization: ")).count());

		// Basic after another scheme of the same header
		requests.clear();
		answer = request -> request.contains("Authorization: Basic dXNlcjpwYXNz")
			? "200 OK"
			: "401 Unauthorized\r\nWWW-Authenticate: Bearer realm=\"a, b\", error=\"none\", Basic realm=\"test\"";
		assertEquals("done", runHttpTool("request", "PATCH", "body"));
		assertEquals(2, requests.size());

		// No password for a scheme that is not supported
		requests.clear();
		answer = _ -> "401 Unauthorized\r\nWWW-Authenticate: Digest realm=\"a, Basic b\", basic=\"1\", nonce=\"1\"";
		assertThrows(IllegalStateException.class, () -> runHttpTool("request", "PATCH", "body"));
		assertEquals(1, requests.size());
	}

	@ParameterizedTest
	@CsvSource({ "PATCH, 301", "PATCH, 303", "PUT, 302", "DELETE, 303" })
	void testRequestToolReportsARedirectionAfterTheOperation(final String method, final int status) throws Exception {
		answer = _ -> status + " Redirect\r\nLocation: /jobs/42";

		// Not an error: the host may have executed the operation
		assertEquals(
			"The server answered with the status " +
				status +
				", a redirection that was not followed. " +
				"The operation may have been executed: check before sending it again.\nlocation: /jobs/42\ndone",
			runHttpTool("request", method, "body")
		);
		assertEquals(String.valueOf(status), runHttpTool("request", method, "http_status"));
		assertEquals(2, requests.size());
	}

	@ParameterizedTest
	@CsvSource(
		{
			"request, PATCH, 307, ' The operation was not executed.'",
			"request, DELETE, 308, ' The operation was not executed.'",
			"request, POST, 308, ' The operation was not executed.'",
			"request, GET, 308, ''",
			"get, GET, 308, ''" }
	)
	void testHttpToolsFailOnARedirectionThatExecutedNothing(
		final String toolName,
		final String method,
		final int status,
		final String operation
	) {
		answer = _ -> status + " Redirect\r\nLocation: /moved";

		assertEquals(
			"The server answered with the status " +
				status +
				", a redirection that was not followed." +
				operation +
				"\nlocation: /moved\ndone",
			assertThrows(IllegalStateException.class, () -> runHttpTool(toolName, method, "body")).getMessage()
		);
		assertEquals(1, requests.size());
	}
}
