package org.metricshub.extension.http.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Authentication against a local server: a refused password is sent once per request, a request only uses the
 * credentials it was given, and redirects, proxies and Digest keep working.
 * <p>
 * Surefire runs these tests against the classes directory, which holds the Java 8 variant of
 * {@link ThreadSafeNoCacheAuthenticator}. Failsafe runs them again against the multi-release jar, which gives the
 * Java 21+ variant on Java 21 and later.
 * </p>
 */
class HttpClientAuthenticationTest {

	/**
	 * Whether the Java 21+ variant of the authenticator is loaded, from META-INF/versions/21 of the jar
	 */
	private static final boolean JAVA21_VARIANT =
		ThreadSafeNoCacheAuthenticator.class.getResource("ThreadSafeNoCacheAuthenticator.class")
			.toString()
			.contains("META-INF/versions/21");

	private static final String BASIC_REALM = "probe";
	private static final String DIGEST_REALM = "digest";

	/**
	 * The accounts of the server: username to password
	 */
	private static final Map<String, String> ACCOUNTS = new ConcurrentHashMap<>();

	private static final AtomicInteger REQUESTS = new AtomicInteger();
	private static final AtomicInteger REFUSED = new AtomicInteger();
	private static final AtomicInteger CREDENTIALS_TO_OTHER_HOST = new AtomicInteger();
	private static final List<String> ACCEPTED = Collections.synchronizedList(new ArrayList<>());

	private static volatile boolean digestStale;
	private static volatile boolean digestStaleSent;
	private static volatile boolean loopVisited;

	private static HttpServer server;
	private static HttpServer otherServer;
	private static String baseUrl;
	private static int port;

	@BeforeAll
	static void startServers() throws IOException {
		otherServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		otherServer.createContext(
			"/",
			exchange -> {
				REQUESTS.incrementAndGet();
				if (exchange.getRequestHeaders().getFirst("Authorization") != null) {
					CREDENTIALS_TO_OTHER_HOST.incrementAndGet();
				}
				challenge(exchange, "other");
			}
		);
		otherServer.start();

		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", HttpClientAuthenticationTest::handle);
		server.start();
		port = server.getAddress().getPort();
		baseUrl = "http://127.0.0.1:" + port;
	}

	@AfterAll
	static void stopServers() {
		server.stop(0);
		otherServer.stop(0);
	}

	@BeforeEach
	void resetCounters() {
		REQUESTS.set(0);
		REFUSED.set(0);
		CREDENTIALS_TO_OTHER_HOST.set(0);
		ACCEPTED.clear();
		digestStale = false;
		digestStaleSent = false;
		loopVisited = false;
	}

	/**
	 * Handles a request of the main server, according to its path, or as a proxy for an absolute URI
	 *
	 * @param exchange The HTTP exchange
	 * @throws IOException when the response cannot be sent
	 */
	private static void handle(HttpExchange exchange) throws IOException {
		REQUESTS.incrementAndGet();
		final String path = exchange.getRequestURI().getPath();
		final String authorization = exchange.getRequestHeaders().getFirst("Authorization");
		if (exchange.getRequestURI().isAbsolute()) {
			// Acting as a proxy: the proxy credentials first, then the server credentials
			final String proxyAuthorization = exchange.getRequestHeaders().getFirst("Proxy-Authorization");
			if (!basic("proxy-user", "proxy-pass").equals(proxyAuthorization)) {
				if (proxyAuthorization != null) {
					REFUSED.incrementAndGet();
				}
				exchange.getResponseHeaders().add("Proxy-Authenticate", "Basic realm=\"proxy\"");
				send(exchange, 407);
			} else if (path.equals("/loop") && !loopVisited) {
				// No server authentication: /loop redirects to /loop/back, which redirects back to /loop
				loopVisited = true;
				exchange.getResponseHeaders().add("Location", "/loop/back");
				send(exchange, 302);
			} else if (path.equals("/loop/back")) {
				exchange.getResponseHeaders().add("Location", "/loop");
				send(exchange, 302);
			} else if (path.equals("/loop")) {
				send(exchange, 200);
			} else {
				basicAuth(exchange, authorization, 200);
			}
		} else if (path.startsWith("/basic/")) {
			basicAuth(exchange, authorization, 200);
		} else if (path.equals("/redirect-same")) {
			if (basicAuth(exchange, authorization, 302)) {
				return;
			}
		} else if (path.equals("/redirect-other")) {
			exchange.getResponseHeaders().add("Location", "http://localhost:" + otherServer.getAddress().getPort() + "/y");
			send(exchange, 302);
		} else if (path.equals("/no-challenge")) {
			if (authorization != null) {
				REFUSED.incrementAndGet();
			}
			send(exchange, 401);
		} else if (path.equals("/token")) {
			if ("Bearer good".equals(authorization)) {
				ACCEPTED.add("token");
				send(exchange, 200);
			} else {
				challenge(exchange, "token");
			}
		} else if (path.equals("/digest")) {
			digestAuth(exchange);
		} else {
			send(exchange, 404);
		}
	}

	/**
	 * Accepts the request with the given status if its Basic credentials match an account, otherwise challenges it
	 *
	 * @param exchange      The HTTP exchange
	 * @param authorization The Authorization header of the request
	 * @param status        The status of an accepted request: 200, or 302 to redirect to /basic/target
	 * @return whether the request was accepted
	 * @throws IOException when the response cannot be sent
	 */
	private static boolean basicAuth(HttpExchange exchange, String authorization, int status) throws IOException {
		final String account = ACCOUNTS
			.entrySet()
			.stream()
			.filter(e -> basic(e.getKey(), e.getValue()).equals(authorization))
			.map(Map.Entry::getKey)
			.findFirst()
			.orElse(null);
		if (account == null) {
			challenge(exchange, BASIC_REALM);
			return false;
		}
		ACCEPTED.add(account);
		if (status == 302) {
			exchange.getResponseHeaders().add("Location", "/basic/target");
		}
		send(exchange, status);
		return true;
	}

	private static void challenge(HttpExchange exchange, String realm) throws IOException {
		if (exchange.getRequestHeaders().getFirst("Authorization") != null) {
			REFUSED.incrementAndGet();
		}
		exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"" + realm + "\"");
		send(exchange, 401);
	}

	private static void digestAuth(HttpExchange exchange) throws IOException {
		final String nonce = digestStale ? "nonce-2" : "nonce-1";
		if (digestStale && !digestStaleSent) {
			if (digestValid(exchange, "nonce-1")) {
				// The credentials are right, but the nonce expired in between
				digestStaleSent = true;
				digestChallenge(exchange, "nonce-2", true);
			} else {
				digestChallenge(exchange, "nonce-1", false);
			}
		} else if (digestValid(exchange, nonce)) {
			ACCEPTED.add("digest");
			send(exchange, 200);
		} else {
			digestChallenge(exchange, nonce, false);
		}
	}

	private static void digestChallenge(HttpExchange exchange, String nonce, boolean stale) throws IOException {
		if (exchange.getRequestHeaders().getFirst("Authorization") != null && !stale) {
			REFUSED.incrementAndGet();
		}
		exchange
			.getResponseHeaders()
			.add(
				"WWW-Authenticate",
				"Digest realm=\"" +
				DIGEST_REALM +
				"\", qop=\"auth\", algorithm=SHA-256, nonce=\"" +
				nonce +
				"\"" +
				(stale ? ", stale=true" : "")
			);
		send(exchange, 401);
	}

	private static boolean digestValid(HttpExchange exchange, String nonce) {
		final String authorization = exchange.getRequestHeaders().getFirst("Authorization");
		if (authorization == null || !authorization.startsWith("Digest ")) {
			return false;
		}
		final Map<String, String> params = new HashMap<>();
		final Matcher matcher = Pattern.compile("(\\w+)=(\"([^\"]*)\"|[^,\\s]*)").matcher(authorization);
		while (matcher.find()) {
			params.put(matcher.group(1), matcher.group(3) != null ? matcher.group(3) : matcher.group(2));
		}
		final String password = ACCOUNTS.get(params.get("username"));
		if (password == null || !nonce.equals(params.get("nonce"))) {
			return false;
		}
		final String ha1 = sha256(params.get("username") + ":" + DIGEST_REALM + ":" + password);
		final String ha2 = sha256(exchange.getRequestMethod() + ":" + params.get("uri"));
		final String expected = sha256(
			ha1 + ":" + nonce + ":" + params.get("nc") + ":" + params.get("cnonce") + ":" + params.get("qop") + ":" + ha2
		);
		return expected.equals(params.get("response"));
	}

	private static void send(HttpExchange exchange, int status) throws IOException {
		exchange.sendResponseHeaders(status, -1);
		exchange.close();
	}

	private static String basic(String username, String password) {
		return "Basic " + Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
	}

	private static String sha256(String text) {
		try {
			return HexFormat
				.of()
				.formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static HttpResponse get(String url, String username, String password) throws IOException {
		return request(url, username, password, null, null);
	}

	private static HttpResponse request(
		String url,
		String username,
		String password,
		String proxyPassword,
		Map<String, String> headers
	) throws IOException {
		final boolean proxy = proxyPassword != null;
		return HttpClient.sendRequest(
			url,
			"GET",
			null,
			username,
			password == null ? null : password.toCharArray(),
			proxy ? "127.0.0.1" : null,
			proxy ? port : 0,
			proxy ? "proxy-user" : null,
			proxy ? proxyPassword.toCharArray() : null,
			null,
			headers,
			null,
			10,
			null
		);
	}

	@Test
	void testVariantExpectedByTheBuild() {
		// Failsafe sets this property when it runs these tests on Java 21+ against the jar
		if (Boolean.getBoolean("simplehttp.expectJava21Variant")) {
			assertTrue(JAVA21_VARIANT, "The Java 21+ variant of the authenticator must be loaded from the jar");
		}
	}

	@Test
	void testWrongPasswordIsSentOnce() throws IOException {
		ACCOUNTS.put("wrong-user", "right");

		assertEquals(401, get(baseUrl + "/basic/x", "wrong-user", "wrong").getStatusCode());
		assertEquals(2, REQUESTS.get(), "The challenge, then one request with the password");
		assertEquals(1, REFUSED.get(), "A refused password must be sent once");
	}

	@Test
	void testRightPassword() throws IOException {
		ACCOUNTS.put("right-user", "right");

		assertEquals(200, get(baseUrl + "/basic/x", "right-user", "right").getStatusCode());
		assertEquals(2, REQUESTS.get(), "The challenge, then the request with the password");

		REQUESTS.set(0);
		assertEquals(200, get(baseUrl + "/basic/x", "right-user", "right").getStatusCode());
		// The Java 21+ variant reuses the credentials that worked for the same host and username;
		// the Java 8 variant disables the authentication cache of the JDK
		assertEquals(JAVA21_VARIANT ? 1 : 2, REQUESTS.get());
		assertEquals(0, REFUSED.get());
	}

	@Test
	void testWrongPasswordAfterTheRightOne() throws IOException {
		ACCOUNTS.put("cache-user", "right");
		assertEquals(200, get(baseUrl + "/basic/x", "cache-user", "right").getStatusCode());

		resetCounters();
		assertEquals(
			401,
			get(baseUrl + "/basic/x", "cache-user", "wrong").getStatusCode(),
			"A request must not use the credentials of another request"
		);
		assertEquals(1, REFUSED.get());
	}

	@Test
	void testSecondAccountOnTheSameHost() throws IOException {
		ACCOUNTS.put("admin-user", "admin-pass");
		ACCOUNTS.put("read-only-user", "read-only-pass");
		assertEquals(200, get(baseUrl + "/basic/x", "admin-user", "admin-pass").getStatusCode());

		resetCounters();
		assertEquals(200, get(baseUrl + "/basic/x", "read-only-user", "read-only-pass").getStatusCode());
		assertEquals(List.of("read-only-user"), ACCEPTED, "The server must see the account of the request");
	}

	@Test
	void testPasswordRotation() throws IOException {
		ACCOUNTS.put("rotation-user", "old-pass");
		assertEquals(200, get(baseUrl + "/basic/x", "rotation-user", "old-pass").getStatusCode());

		// The server changes the password, the client still sends the old one
		ACCOUNTS.put("rotation-user", "new-pass");
		resetCounters();
		assertEquals(401, get(baseUrl + "/basic/x", "rotation-user", "old-pass").getStatusCode());
		// The Java 8 variant caches nothing between requests: 1 refused login.
		// With the Java 21+ variant, the JDK sends the password cached by the previous request twice before it drops
		// it and asks the authenticator, which hands it out once: 3 refused logins, on the first request only.
		assertEquals(JAVA21_VARIANT ? 3 : 1, REFUSED.get(), "Refused logins on the first request after the rotation");

		resetCounters();
		assertEquals(401, get(baseUrl + "/basic/x", "rotation-user", "old-pass").getStatusCode());
		assertEquals(1, REFUSED.get(), "Then 1 refused login per request");

		// The client gets the new password
		resetCounters();
		assertEquals(200, get(baseUrl + "/basic/x", "rotation-user", "new-pass").getStatusCode());
		assertEquals(0, REFUSED.get());
	}

	@Test
	void testRedirectOnTheSameRealm() throws IOException {
		ACCOUNTS.put("redirect-user", "right");

		assertEquals(200, get(baseUrl + "/redirect-same", "redirect-user", "right").getStatusCode());
		assertEquals(List.of("redirect-user", "redirect-user"), ACCEPTED);
		assertEquals(0, REFUSED.get());
	}

	@Test
	void testRedirectToAnotherHost() throws IOException {
		assertEquals(401, get(baseUrl + "/redirect-other", "other-user", "right").getStatusCode());
		assertEquals(1, CREDENTIALS_TO_OTHER_HOST.get(), "A refused password must be sent once to the other host too");
	}

	@Test
	void testProxyThenServer() throws IOException {
		ACCOUNTS.put("proxied-user", "right");

		assertEquals(200, request("http://example.invalid/x", "proxied-user", "right", "proxy-pass", null).getStatusCode());
		assertEquals(List.of("proxied-user"), ACCEPTED);
		assertEquals(0, REFUSED.get());
	}

	@Test
	void testWrongProxyPassword() throws IOException {
		ACCOUNTS.put("proxied-user-2", "right");

		assertEquals(407, request("http://example.invalid/x", "proxied-user-2", "right", "wrong", null).getStatusCode());
		// The Java 8 variant hands the proxy credentials out at each ask, as nothing is cached:
		// the JDK resends a refused proxy password until its retry limit
		assertEquals(JAVA21_VARIANT ? 1 : 19, REFUSED.get());
	}

	@Test
	void testProxiedRedirectBackToTheSameUrl() throws IOException {
		assertEquals(200, request("http://example.invalid/loop", null, null, "proxy-pass", null).getStatusCode());
		assertEquals(0, REFUSED.get());
	}

	@Test
	void testDigest() throws IOException {
		ACCOUNTS.put("digest-user", "right");

		assertEquals(200, get(baseUrl + "/digest", "digest-user", "right").getStatusCode());
		assertEquals(0, REFUSED.get());

		resetCounters();
		assertEquals(401, get(baseUrl + "/digest", "digest-user", "wrong").getStatusCode());
		assertEquals(1, REFUSED.get(), "A refused password must be sent once");
	}

	@Test
	void testDigestStaleNonce() throws IOException {
		ACCOUNTS.put("stale-user", "right");
		digestStale = true;

		assertEquals(200, get(baseUrl + "/digest", "stale-user", "right").getStatusCode());
		assertEquals(0, REFUSED.get());
	}

	@Test
	void testUnauthorizedWithoutChallenge() throws IOException {
		assertEquals(401, get(baseUrl + "/no-challenge", "any-user", "any").getStatusCode());
		assertEquals(1, REQUESTS.get(), "Without WWW-Authenticate, the request is sent once");
	}

	@Test
	void testNoCredentials() throws IOException {
		assertEquals(401, get(baseUrl + "/basic/x", null, null).getStatusCode());
		assertEquals(1, REQUESTS.get());
	}

	@Test
	void testTokenRefusedWithBasicChallenge() throws IOException {
		final Map<String, String> headers = new HashMap<>();
		headers.put("Authorization", "Bearer bad");

		assertEquals(401, request(baseUrl + "/token", "token-user", "any", null, headers).getStatusCode());
		assertEquals(2, REFUSED.get(), "The token, then the Basic credentials once");
	}

	@Test
	void testConcurrentRequestsWithDifferentPasswords() throws InterruptedException {
		ACCOUNTS.put("parallel-user", "right");
		final AtomicInteger wrongAccepted = new AtomicInteger();
		final AtomicInteger rightRefused = new AtomicInteger();
		final Thread right = new Thread(() -> {
			for (int i = 0; i < 30; i++) {
				try {
					if (get(baseUrl + "/basic/parallel", "parallel-user", "right").getStatusCode() != 200) {
						rightRefused.incrementAndGet();
					}
				} catch (IOException e) {
					rightRefused.incrementAndGet();
				}
			}
		});
		final Thread wrong = new Thread(() -> {
			for (int i = 0; i < 30; i++) {
				try {
					if (get(baseUrl + "/basic/parallel", "parallel-user", "wrong").getStatusCode() == 200) {
						wrongAccepted.incrementAndGet();
					}
				} catch (IOException e) {
					// A failed request is not an accepted one
				}
			}
		});
		right.start();
		wrong.start();
		right.join();
		wrong.join();

		assertEquals(0, wrongAccepted.get(), "A wrong password must never be accepted");
		assertEquals(0, rightRefused.get(), "The right password must always be accepted");
	}

	@Test
	void testNoUsernameAndUsernameNull() throws IOException {
		ACCOUNTS.put("null", "null-pass");
		assertEquals(200, get(baseUrl + "/basic/x", "null", "null-pass").getStatusCode());

		resetCounters();
		assertEquals(401, get(baseUrl + "/basic/x", null, "null-pass").getStatusCode());
		assertEquals(List.of(), ACCEPTED, "A request without username must not use the account named null");
	}

	@Test
	void testTwoCopiesOfTheLibrary() throws Exception {
		// Two copies of the library in one JVM, as when two libraries shade it: the JDK keeps a single
		// authentication cache slot, which the copy initialized last owns
		ACCOUNTS.put("copies-user", "right");
		final URL library = HttpClient.class.getProtectionDomain().getCodeSource().getLocation();
		try (
			URLClassLoader first = new URLClassLoader(new URL[] { library }, null);
			URLClassLoader second = new URLClassLoader(new URL[] { library }, null)
		) {
			assertEquals(200, copyGet(first, "copies-user", "right"));
			assertEquals(401, copyGet(second, "copies-user", "wrong"));
			assertEquals(200, copyGet(first, "copies-user", "right"));

			assertEquals(
				401,
				copyGet(first, "copies-user", "wrong"),
				"A copy must not use the credentials of another request"
			);
			assertEquals(401, copyGet(first, null, null), "A copy must not use the credentials of another request");
		}
	}

	/**
	 * Sends a GET request with the HttpClient of a copy of the library
	 *
	 * @param loader   The class loader of the copy
	 * @param username The username, or null
	 * @param password The password, or null
	 * @return the status of the response
	 * @throws ReflectiveOperationException when the copy cannot be called
	 */
	private static int copyGet(ClassLoader loader, String username, String password) throws ReflectiveOperationException {
		final Class<?> client = Class.forName(HttpClient.class.getName(), true, loader);
		final Object response = client
			.getMethod(
				"sendRequest",
				String.class,
				String.class,
				String[].class,
				String.class,
				char[].class,
				String.class,
				int.class,
				String.class,
				char[].class,
				String.class,
				Map.class,
				String.class,
				int.class,
				String.class
			)
			.invoke(
				null,
				baseUrl + "/basic/copies",
				"GET",
				null,
				username,
				password == null ? null : password.toCharArray(),
				null,
				0,
				null,
				null,
				null,
				null,
				null,
				10,
				null
			);
		return (int) response.getClass().getMethod("getStatusCode").invoke(response);
	}
}
