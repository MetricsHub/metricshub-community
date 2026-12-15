package org.metricshub.extension.emulation.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.common.ResultContent;
import org.metricshub.engine.extension.HttpResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.emulation.EmulationConfiguration;
import org.metricshub.extension.emulation.EmulationImageCacheManager;
import org.metricshub.extension.emulation.EmulationRoundRobinManager;
import org.metricshub.extension.http.HttpConfiguration;
import org.metricshub.extension.http.utils.HttpRequest;

/**
 * Tests for {@link EmulationHttpRequestExecutor}.
 */
class EmulationHttpRequestExecutorTest {

	private static final String HOSTNAME = "test-host";

	private final EmulationHttpRequestExecutor executor = new EmulationHttpRequestExecutor(
		new EmulationRoundRobinManager(),
		new EmulationImageCacheManager()
	);

	/**
	 * Creates a TelemetryManager with the given emulation input directory.
	 */
	private TelemetryManager buildTelemetryManager(final String emulationInputDir) {
		return TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOSTNAME)
					.hostId(HOSTNAME)
					.hostType(DeviceKind.LINUX)
					.configurations(
						Map.of(
							EmulationConfiguration.class,
							EmulationConfiguration.builder()
								.hostname(HOSTNAME)
								.http(
									new HttpEmulationConfig(HttpConfiguration.builder().hostname(HOSTNAME).build(), emulationInputDir)
								)
								.build()
						)
					)
					.build()
			)
			.build();
	}

	/**
	 * Creates a basic HttpRequest with the given method and path.
	 */
	private HttpRequest buildHttpRequest(final String method, final String path) {
		return HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method(method)
			.path(path)
			.resultContent(ResultContent.BODY)
			.build();
	}

	/**
	 * Writes a standard image.yaml and response files directly under the given base directory.
	 */
	private void writeStandardImage(final Path baseDir) throws IOException {
		Files.createDirectories(baseDir);

		Files.writeString(baseDir.resolve("image.yaml"), """
			image:
			  - request:
			      method: GET
			      path: /api/v1/status
			    response:
			      file: get-status-response.txt
			      resultContent: body
			  - request:
			      method: POST
			      path: /api/v1/data
			      body: '{"action": "query"}'
			      headers:
			        Content-Type: application/json
			        Accept: text/plain
			    response:
			      file: post-data-response.json
			      resultContent: body
			  - request:
			      method: GET
			      path: /api/v1/status
			    response:
			      file: get-status-httpstatus.txt
			      resultContent: httpStatus
			  - request:
			      method: GET
			      path: /api/v1/headers
			    response:
			      file: get-headers-response.txt
			      resultContent: header
			  - request:
			      method: DELETE
			      path: /api/v1/item/42
			    response:
			      file: delete-response.txt
			      resultContent: body
			""", StandardCharsets.UTF_8);

		Files.writeString(
			baseDir.resolve("get-status-response.txt"),
			"{\"status\":\"OK\",\"version\":\"1.0\"}",
			StandardCharsets.UTF_8
		);
		Files.writeString(
			baseDir.resolve("post-data-response.json"),
			"{\"result\":\"success\",\"data\":[1,2,3]}",
			StandardCharsets.UTF_8
		);
		Files.writeString(baseDir.resolve("get-status-httpstatus.txt"), "200", StandardCharsets.UTF_8);
		Files.writeString(
			baseDir.resolve("get-headers-response.txt"),
			"X-Custom-Header: custom-value",
			StandardCharsets.UTF_8
		);
		Files.writeString(baseDir.resolve("delete-response.txt"), "deleted", StandardCharsets.UTF_8);
	}

	// ---- Null / blank emulation input directory ----

	@Test
	void testExecuteHttpNullEmulationInputDirectory() {
		final TelemetryManager tm = buildTelemetryManager(null);
		final HttpRequest request = buildHttpRequest("GET", "/api/v1/status");

		assertNull(executor.executeHttp(request, false, tm));
	}

	@Test
	void testExecuteHttpBlankEmulationInputDirectory() {
		final TelemetryManager tm = buildTelemetryManager("   ");
		final HttpRequest request = buildHttpRequest("GET", "/api/v1/status");

		assertNull(executor.executeHttp(request, false, tm));
	}

	// ---- Missing index file ----

	@Test
	void testExecuteHttpMissingIndexFile(@TempDir Path tempDir) {
		// Empty temp dir, no http/image.yaml
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = buildHttpRequest("GET", "/api/v1/status");

		assertNull(executor.executeHttp(request, false, tm));
	}

	// ---- Malformed YAML ----

	@Test
	void testExecuteHttpMalformedYaml(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), "this: is: [not: valid: yaml: {{{{", StandardCharsets.UTF_8);

		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = buildHttpRequest("GET", "/something");

		assertNull(executor.executeHttp(request, false, tm));
	}

	// ---- Empty image ----

	@Test
	void testExecuteHttpEmptyImage(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), "image: []\n", StandardCharsets.UTF_8);

		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = buildHttpRequest("GET", "/something");

		assertNull(executor.executeHttp(request, false, tm));
	}

	// ---- Successful GET match ----

	@Test
	void testExecuteHttpGetMatch(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = buildHttpRequest("GET", "/api/v1/status");

		final String result = executor.executeHttp(request, false, tm);
		assertEquals("{\"status\":\"OK\",\"version\":\"1.0\"}", result);
	}

	/**
	 * A criterion that verifies the credentials replays its recording as an answer, without the network: the host of
	 * the test does not exist.
	 */
	@Test
	void testExecuteHttpResponseReplaysTheRecording(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());

		assertEquals(
			new HttpResult(200, "", "{\"status\":\"OK\",\"version\":\"1.0\"}"),
			executor.executeHttpResponse(buildHttpRequest("GET", "/api/v1/status"), false, tm)
		);
		// Not recorded: no answer
		assertNull(executor.executeHttpResponse(buildHttpRequest("GET", "/api/v1/unknown"), false, tm));
	}

	// ---- Method defaults to GET when null ----

	@Test
	void testExecuteHttpNullMethodDefaultsToGet(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method(null)
			.path("/api/v1/status")
			.resultContent(ResultContent.BODY)
			.build();

		final String result = executor.executeHttp(request, false, tm);
		assertEquals("{\"status\":\"OK\",\"version\":\"1.0\"}", result);
	}

	// ---- POST with body and headers ----

	@Test
	void testExecuteHttpPostWithBodyAndHeaders(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("POST")
			.path("/api/v1/data")
			.body("{\"action\": \"query\"}", Map.of(), "connector", HOSTNAME)
			.header("Content-Type: application/json\nAccept: text/plain", Map.of(), "connector", HOSTNAME)
			.resultContent(ResultContent.BODY)
			.build();

		final String result = executor.executeHttp(request, false, tm);
		assertEquals("{\"result\":\"success\",\"data\":[1,2,3]}", result);
	}

	// ---- ResultContent matching: same path, different resultContent ----

	@Test
	void testExecuteHttpResultContentMatchBody(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = buildHttpRequest("GET", "/api/v1/status");

		final String result = executor.executeHttp(request, false, tm);
		assertEquals("{\"status\":\"OK\",\"version\":\"1.0\"}", result);
	}

	@Test
	void testExecuteHttpResultContentMatchHttpStatus(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("GET")
			.path("/api/v1/status")
			.resultContent(ResultContent.HTTP_STATUS)
			.build();

		final String result = executor.executeHttp(request, false, tm);
		assertEquals("200", result);
	}

	@Test
	void testExecuteHttpResultContentMatchHeader(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("GET")
			.path("/api/v1/headers")
			.resultContent(ResultContent.HEADER)
			.build();

		final String result = executor.executeHttp(request, false, tm);
		assertEquals("X-Custom-Header: custom-value", result);
	}

	// ---- DELETE method match ----

	@Test
	void testExecuteHttpDeleteMatch(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("DELETE")
			.path("/api/v1/item/42")
			.resultContent(ResultContent.BODY)
			.build();

		final String result = executor.executeHttp(request, false, tm);
		assertEquals("deleted", result);
	}

	// ---- No matching entry ----

	/**
	 * The response itself is read back from the recording made with its status, whatever the result content of the
	 * request.
	 */
	@Test
	void testExecuteHttpRequest(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request:
			      method: GET
			      path: /api/v1/status
			    response:
			      file: body.txt
			      resultContent: body
			  - request:
			      method: GET
			      path: /api/v1/status
			    response:
			      file: all.txt
			      resultContent: all_with_status
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("body.txt"), "{}", StandardCharsets.UTF_8);
		Files.writeString(
			tempDir.resolve("all.txt"),
			"Status: 401\nContent-Type: application/json\n\n{\"error\":\"bad token\"}",
			StandardCharsets.UTF_8
		);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());

		assertEquals(
			new HttpResult(401, "Content-Type: application/json\n", "{\"error\":\"bad token\"}"),
			executor.executeHttpRequest(buildHttpRequest("GET", "/api/v1/status"), false, tm)
		);

		// Nothing was recorded
		assertNull(executor.executeHttpRequest(buildHttpRequest("GET", "/api/v1/other"), false, tm));
	}

	/**
	 * A response recorded as its body only, for an <code>http</code> source, is served with the status 200.
	 */
	@Test
	void testExecuteHttpRequestOnARecordedBody(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request:
			      method: GET
			      path: /api/v1/status
			    response:
			      file: header.txt
			      resultContent: header
			  - request:
			      method: GET
			      path: /api/v1/status
			    response:
			      file: body.txt
			      resultContent: body
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("header.txt"), "Content-Type: application/json", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("body.txt"), "{\"state\":\"ok\"}", StandardCharsets.UTF_8);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());

		assertEquals(
			new HttpResult(200, "", "{\"state\":\"ok\"}"),
			executor.executeHttpRequest(buildHttpRequest("GET", "/api/v1/status"), false, tm)
		);

		// A recorded body that looks like a response with its status is still the body
		Files.writeString(tempDir.resolve("body.txt"), "Status: 503", StandardCharsets.UTF_8);
		assertEquals(
			new HttpResult(200, "", "Status: 503"),
			executor.executeHttpRequest(buildHttpRequest("GET", "/api/v1/status"), false, tm)
		);
	}

	@Test
	void testExecuteHttpNoMatchingEntry(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = buildHttpRequest("GET", "/nonexistent/path");

		assertNull(executor.executeHttp(request, false, tm));
		// A request that failed or was refused is not recorded: an http source fails, as it did
		assertEquals(SourceResult.failed("No recorded response."), executor.executeHttpSource(request, false, tm));
	}

	// ---- Method mismatch ----

	@Test
	void testExecuteHttpMethodMismatch(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = buildHttpRequest("PUT", "/api/v1/status");

		assertNull(executor.executeHttp(request, false, tm));
	}

	// ---- Body mismatch ----

	@Test
	void testExecuteHttpBodyMismatch(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("POST")
			.path("/api/v1/data")
			.body("{\"action\": \"different\"}", Map.of(), "connector", HOSTNAME)
			.header("Content-Type: application/json\nAccept: text/plain", Map.of(), "connector", HOSTNAME)
			.resultContent(ResultContent.BODY)
			.build();

		assertNull(executor.executeHttp(request, false, tm));
	}

	// ---- Headers mismatch ----

	@Test
	void testExecuteHttpHeadersMismatch(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("POST")
			.path("/api/v1/data")
			.body("{\"action\": \"query\"}", Map.of(), "connector", HOSTNAME)
			.header("Content-Type: text/xml", Map.of(), "connector", HOSTNAME)
			.resultContent(ResultContent.BODY)
			.build();

		assertNull(executor.executeHttp(request, false, tm));
	}

	// ---- Null request entry is skipped ----

	@Test
	void testExecuteHttpNullRequestEntrySkipped(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request:
			    response:
			      file: something.txt
			  - request:
			      method: GET
			      path: /valid
			    response:
			      file: valid-response.txt
			      resultContent: body
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("valid-response.txt"), "valid answer", StandardCharsets.UTF_8);

		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = buildHttpRequest("GET", "/valid");

		final String result = executor.executeHttp(request, false, tm);
		assertEquals("valid answer", result);
	}

	// ---- Missing response file ----

	@Test
	void testExecuteHttpMissingResponseFile(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request:
			      method: GET
			      path: /missing-file
			    response:
			      file: this-file-does-not-exist.txt
			      resultContent: body
			""", StandardCharsets.UTF_8);

		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = buildHttpRequest("GET", "/missing-file");

		assertNull(executor.executeHttp(request, false, tm));
	}

	// ---- Case insensitive method matching ----

	@Test
	void testExecuteHttpMethodCaseInsensitive(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = buildHttpRequest("get", "/api/v1/status");

		final String result = executor.executeHttp(request, false, tm);
		assertEquals("{\"status\":\"OK\",\"version\":\"1.0\"}", result);
	}

	// ---- Request with no body, entry with no body (strict null==null) ----

	@Test
	void testExecuteHttpNoBodyMatchesNullBody(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		// GET /api/v1/status has no body in the YAML, request has no body set
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("GET")
			.path("/api/v1/status")
			.resultContent(ResultContent.BODY)
			.build();

		final String result = executor.executeHttp(request, false, tm);
		assertEquals("{\"status\":\"OK\",\"version\":\"1.0\"}", result);
	}

	// ---- Request with body but entry has no body → mismatch (strict) ----

	@Test
	void testExecuteHttpBodyPresentButEntryHasNone(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("GET")
			.path("/api/v1/status")
			.body("unexpected-body", Map.of(), "connector", HOSTNAME)
			.resultContent(ResultContent.BODY)
			.build();

		assertNull(executor.executeHttp(request, false, tm));
	}

	// ---- Request with headers but entry has no headers → mismatch ----

	@Test
	void testExecuteHttpHeadersPresentButEntryHasNone(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("GET")
			.path("/api/v1/status")
			.header("X-Extra: value", Map.of(), "connector", HOSTNAME)
			.resultContent(ResultContent.BODY)
			.build();

		assertNull(executor.executeHttp(request, false, tm));
	}

	// ---- ResultContent mismatch ----

	@Test
	void testExecuteHttpResultContentMismatch(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		// The first GET /api/v1/status entry has resultContent=body, requesting ALL should not match it
		// The second has httpStatus. So requesting ALL should find no match.
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("GET")
			.path("/api/v1/status")
			.resultContent(ResultContent.ALL)
			.build();

		assertNull(executor.executeHttp(request, false, tm));
	}

	// ---- logMode=true still works ----

	@Test
	void testExecuteHttpLogModeTrue(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = buildHttpRequest("GET", "/api/v1/status");

		final String result = executor.executeHttp(request, true, tm);
		assertEquals("{\"status\":\"OK\",\"version\":\"1.0\"}", result);
	}

	// ---- Authentication token resolver (with macros) ----

	@Test
	void testExecuteHttpWithAuthenticationToken(@TempDir Path tempDir) throws IOException {
		writeStandardImage(tempDir);
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("GET")
			.path("/api/v1/status")
			.authenticationToken("some-token")
			.resultContent(ResultContent.BODY)
			.build();

		// Should still match GET /api/v1/status with BODY
		final String result = executor.executeHttp(request, false, tm);
		assertEquals("{\"status\":\"OK\",\"version\":\"1.0\"}", result);
	}

	// ---- No http subdirectory at all ----

	@Test
	void testExecuteHttpNoHttpSubdirectory(@TempDir Path tempDir) {
		// Empty temp dir, no http/ subdirectory at all
		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = buildHttpRequest("GET", "/something");

		assertNull(executor.executeHttp(request, false, tm));
	}

	// ---- URL-based matching ----

	@Test
	void testExecuteHttpUrlMatch(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request:
			      method: GET
			      url: http://host:1234/full
			    response:
			      file: url-response.txt
			      resultContent: body
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("url-response.txt"), "url answer", StandardCharsets.UTF_8);

		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("GET")
			.url("http://host:1234/full")
			.resultContent(ResultContent.BODY)
			.build();

		final String result = executor.executeHttp(request, false, tm);
		assertEquals("url answer", result);
	}

	@Test
	void testExecuteHttpUrlMismatch(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request:
			      method: GET
			      url: http://host:1234/full
			    response:
			      file: url-response.txt
			      resultContent: body
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("url-response.txt"), "url answer", StandardCharsets.UTF_8);

		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("GET")
			.url("http://host:1234/different")
			.resultContent(ResultContent.BODY)
			.build();

		assertNull(executor.executeHttp(request, false, tm));
	}

	@Test
	void testExecuteHttpPathOnlyEntryNotMatchedByUrlOnlyRequest(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request:
			      method: GET
			      path: /api/v1/status
			    response:
			      file: response.txt
			      resultContent: body
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("response.txt"), "answer", StandardCharsets.UTF_8);

		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());
		// Request only sets url, the entry only sets path → no match (strict equality on both)
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("GET")
			.url("http://host:1234/api/v1/status")
			.resultContent(ResultContent.BODY)
			.build();

		assertNull(executor.executeHttp(request, false, tm));
	}

	@Test
	void testExecuteHttpPathAndUrlBothMatch(@TempDir Path tempDir) throws IOException {
		// A single entry carrying both path and url fields is what the recorder
		// produces when both are set on the request.
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request:
			      method: GET
			      path: /api/v1/data
			      url: http://host:1234
			    response:
			      file: combined.txt
			      resultContent: body
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("combined.txt"), "combined answer", StandardCharsets.UTF_8);

		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());

		// Request supplies both path and url and matches the entry
		final HttpRequest request = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("GET")
			.path("/api/v1/data")
			.url("http://host:1234")
			.resultContent(ResultContent.BODY)
			.build();
		assertEquals("combined answer", executor.executeHttp(request, false, tm));
	}

	@Test
	void testExecuteHttpPathAndUrlMismatchWhenOnlyOneMatches(@TempDir Path tempDir) throws IOException {
		// Entry has both path and url. Request must match BOTH (strict equality).
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request:
			      method: GET
			      path: /api/v1/data
			      url: http://host:1234
			    response:
			      file: combined.txt
			      resultContent: body
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("combined.txt"), "combined answer", StandardCharsets.UTF_8);

		final TelemetryManager tm = buildTelemetryManager(tempDir.toString());

		// Path matches but url does not → no match
		final HttpRequest pathOnlyRequest = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("GET")
			.path("/api/v1/data")
			.resultContent(ResultContent.BODY)
			.build();
		assertNull(executor.executeHttp(pathOnlyRequest, false, tm));

		// Url matches but path does not → no match
		final HttpRequest urlOnlyRequest = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("GET")
			.url("http://host:1234")
			.resultContent(ResultContent.BODY)
			.build();
		assertNull(executor.executeHttp(urlOnlyRequest, false, tm));

		// Path matches but url differs → no match
		final HttpRequest mismatchUrlRequest = HttpRequest.builder()
			.hostname(HOSTNAME)
			.httpConfiguration(HttpConfiguration.builder().build())
			.method("GET")
			.path("/api/v1/data")
			.url("http://other-host:9999")
			.resultContent(ResultContent.BODY)
			.build();
		assertNull(executor.executeHttp(mismatchUrlRequest, false, tm));
	}
}
