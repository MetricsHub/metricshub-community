package org.metricshub.extension.http.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.zip.GZIPOutputStream;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Reading of the response body, and sending of a PATCH, against a local server
 */
class HttpClientTest {

	private static final String TEXT = "{\"name\":\"café 中 😀\",\"list\":[1,2,3]}";

	private static HttpServer server;
	private static String baseUrl;

	@BeforeAll
	static void startServer() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		respond("/length", 200, "application/json", null, TEXT.getBytes(StandardCharsets.UTF_8), false);
		respond("/chunked", 200, "application/json", null, TEXT.getBytes(StandardCharsets.UTF_8), true);
		respond(
			"/latin1",
			200,
			"text/plain; charset=ISO-8859-1",
			null,
			"café".getBytes(StandardCharsets.ISO_8859_1),
			false
		);
		respond("/gzip", 200, "application/json", "gzip", gzip(TEXT.getBytes(StandardCharsets.UTF_8)), true);
		respond("/empty", 200, "application/json", null, new byte[0], false);
		respond("/no-content", 204, "application/json", "gzip", new byte[0], false);
		server.createContext("/echo", exchange -> {
			final byte[] uri = exchange.getRequestURI().toString().getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, uri.length);
			exchange.getResponseBody().write(uri);
			exchange.close();
		});
		respond(
			"/crlf",
			200,
			"text/plain",
			null,
			"first\r\nsecond\r\r\nlone\rcr\r\n".getBytes(StandardCharsets.UTF_8),
			false
		);
		respond("/error", 404, "text/plain", null, "not found".getBytes(StandardCharsets.UTF_8), false);
		// A redirection to a login page that does not answer (port 1 refuses the connection)
		server.createContext("/redirect", exchange -> {
			exchange.getResponseHeaders().add("Location", "http://127.0.0.1:1/login");
			exchange.sendResponseHeaders(302, -1);
			exchange.close();
		});
		server.start();
		baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
	}

	@AfterAll
	static void stopServer() {
		server.stop(0);
	}

	private static void respond(
		String path,
		int status,
		String contentType,
		String contentEncoding,
		byte[] content,
		boolean chunked
	) {
		server.createContext(path, exchange -> {
			exchange.getResponseHeaders().add("Content-Type", contentType);
			if (contentEncoding != null) {
				exchange.getResponseHeaders().add("Content-Encoding", contentEncoding);
			}
			// Length 0 means chunked, -1 means no body
			exchange.sendResponseHeaders(status, chunked ? 0 : content.length == 0 ? -1 : content.length);
			try (OutputStream os = exchange.getResponseBody()) {
				if (content.length > 0) {
					os.write(content);
				}
			}
		});
	}

	private static byte[] gzip(byte[] content) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
			gzip.write(content);
		}
		return out.toByteArray();
	}

	private static HttpResponse get(String path) throws IOException {
		return HttpClient.sendRequest(baseUrl + path, "GET", null, null, null, null, 10);
	}

	@Test
	void testPatchOverHttpsWithAnyCertificate(@TempDir final Path directory) throws Exception {
		// Self-signed, and for another hostname
		final Path keystore = directory.resolve("test.p12");
		final Process keytool = new ProcessBuilder(
			Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
			"-genkeypair",
			"-keyalg",
			"EC",
			"-dname",
			"CN=other",
			"-storetype",
			"PKCS12",
			"-storepass",
			"changeit",
			"-keystore",
			keystore.toString()
		).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
		assertEquals(0, keytool.waitFor());
		final KeyStore store = KeyStore.getInstance(keystore.toFile(), "changeit".toCharArray());
		final KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
		keys.init(store, "changeit".toCharArray());
		final SSLContext context = SSLContext.getInstance("TLS");
		context.init(keys.getKeyManagers(), null, null);

		final HttpsServer httpsServer = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		httpsServer.setHttpsConfigurator(new HttpsConfigurator(context));
		httpsServer.createContext("/", exchange -> {
			// The answer: the request, compressed
			exchange.getResponseHeaders().set("Content-Encoding", "gzip");
			exchange.sendResponseHeaders(200, 0);
			try (OutputStream output = new GZIPOutputStream(exchange.getResponseBody())) {
				output.write(
					(exchange.getRequestMethod() + " " + exchange.getRequestURI() + "\r\n").getBytes(StandardCharsets.UTF_8)
				);
				exchange.getRequestBody().transferTo(output);
			}
		});
		httpsServer.start();
		try {
			final HttpResponse response = HttpClient.sendRequest(
				// Characters that a URI refuses, and one already encoded
				"https://127.0.0.1:" + httpsServer.getAddress().getPort() + "/a b?filter={c|d}&e=%20",
				"PATCH",
				null,
				null,
				null,
				"body",
				10
			);
			assertEquals(200, response.getStatusCode());
			assertEquals("PATCH /a%20b?filter=%7Bc%7Cd%7D&e=%20\nbody", response.getBody());
		} finally {
			httpsServer.stop(0);
		}
	}

	@Test
	void testPatchTimesOut() throws IOException {
		// A server that accepts the connection and never answers
		try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
			final String url = "http://127.0.0.1:" + silent.getLocalPort() + "/";
			assertThrows(SocketTimeoutException.class, () -> HttpClient.sendRequest(url, "PATCH", null, null, null, null, 1));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "PATCH", "PUT", "DELETE" })
	void testSentOnceWithAnEmptyCompressedAnswer(final String method) throws IOException {
		final HttpResponse response = sendOnce(baseUrl + "/no-content", method);
		assertEquals(204, response.getStatusCode());
		assertEquals("", response.getBody());
	}

	@ParameterizedTest
	@ValueSource(strings = { "PATCH", "PUT", "DELETE" })
	void testSentOnceToAUrlThatIsNotAUri(final String method) throws IOException {
		// Brackets are only valid in a query, and a percent sign only before two hexadecimal digits
		assertEquals(
			"/echo/a%5B1%5D/100%25?b[0]=%20&c=5%25",
			sendOnce(baseUrl + "/echo/a[1]/100%?b[0]=%20&c=5%", method).getBody()
		);
	}

	@Test
	void testSentOnceToAnIpv6Address() throws IOException {
		final HttpServer ipv6Server;
		try {
			ipv6Server = HttpServer.create(new InetSocketAddress("::1", 0), 0);
		} catch (IOException e) {
			assumeTrue(false, "No IPv6 on this computer: " + e.getMessage());
			return;
		}
		ipv6Server.createContext("/", exchange -> {
			exchange.sendResponseHeaders(204, -1);
			exchange.close();
		});
		ipv6Server.start();
		try {
			// The brackets of the address stay, with a path and without one
			final String url = "http://[::1]:" + ipv6Server.getAddress().getPort();
			assertEquals(204, sendOnce(url + "/a[1]", "PATCH").getStatusCode());
			assertEquals(204, sendOnce(url, "PATCH").getStatusCode());
		} finally {
			ipv6Server.stop(0);
		}
	}

	/**
	 * Sends a PATCH to the URL and prints the status. Run in its own JVM, whose hosts file knows the hostname.
	 */
	static class PatchMain {

		public static void main(final String[] args) throws IOException {
			System.out.print(HttpClient.sendRequest(args[0], "PATCH", null, null, null, null, 10).getStatusCode());
		}
	}

	@Test
	void testPatchToAHostnameWithAnUnderscore(@TempDir final Path directory) throws Exception {
		final Path hosts = Files.writeString(directory.resolve("hosts"), "127.0.0.1 my_server\n");
		final Process process = new ProcessBuilder(
			Path.of(System.getProperty("java.home"), "bin", "java").toString(),
			"-Djdk.net.hosts.file=" + hosts,
			"-cp",
			classes(HttpClient.class) + File.pathSeparator + classes(PatchMain.class),
			PatchMain.class.getName(),
			baseUrl.replace("127.0.0.1", "my_server") + "/length"
		).redirectErrorStream(true).start();
		assertEquals("200", new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
	}

	private static Path classes(final Class<?> type) throws URISyntaxException {
		return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
	}

	private static HttpResponse sendOnce(final String url, final String method) throws IOException {
		return HttpClient.sendRequest(url, method, null, null, null, null, 10, true, true);
	}

	@Test
	void testPatchRefusesAnInvalidUrl() {
		assertThrows(MalformedURLException.class, () -> HttpClient.sendRequest("nope", "PATCH", null, null, null, null, 1));
		assertThrows(
			MalformedURLException.class,
			() -> HttpClient.sendRequest("http:///path", "PATCH", null, null, null, null, 1)
		);
	}

	@Test
	void testRedirectionIsTheResponseWhenNotFollowed() throws IOException {
		// Not followed (the connectivity probe): the 302 itself is the answer of the service
		final HttpResponse response = HttpClient.sendRequest(
			baseUrl + "/redirect",
			"GET",
			null,
			null,
			null,
			null,
			10,
			false,
			false
		);
		assertEquals(302, response.getStatusCode());
		// Followed (the default): the request goes on to the login page, which does not answer
		assertThrows(IOException.class, () -> get("/redirect"));
	}

	@Test
	void testBodyWithContentLength() throws IOException {
		HttpResponse response = get("/length");
		assertEquals(200, response.getStatusCode());
		assertEquals(TEXT, response.getBody());
	}

	@Test
	void testBodyChunked() throws IOException {
		assertEquals(TEXT, get("/chunked").getBody());
	}

	@Test
	void testBodyCharsetFromContentType() throws IOException {
		assertEquals("café", get("/latin1").getBody());
	}

	@Test
	void testBodyGzip() throws IOException {
		assertEquals(TEXT, get("/gzip").getBody());
	}

	@Test
	void testBodyCrlfConvertedToLf() throws IOException {
		assertEquals("first\nsecond\nlone\rcr\n", get("/crlf").getBody());
	}

	@Test
	void testBodyEmpty() throws IOException {
		assertEquals("", get("/empty").getBody());
	}

	@Test
	void testBodyOfError() throws IOException {
		HttpResponse response = get("/error");
		assertEquals(404, response.getStatusCode());
		assertEquals("not found", response.getBody());
		assertEquals(response.getHeader() + "\nnot found", response.toString());
	}
}
