package org.metricshub.agent.fleet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class AgentEnrollmentTest {

	private static final String KEY = "enroll-key-0123456789";
	private static final Map<String, String> DESCRIPTION = Map.of("hostname", "host-1");
	private static final Duration BUDGET = Duration.ofSeconds(5);
	private static final ObjectMapper JSON = new ObjectMapper();

	private record Answer(int status, String body, String retryAfter) {}

	@TempDir
	Path directory;

	private HttpServer server;
	private String issuer;
	private final Deque<Answer> enrollScript = new ConcurrentLinkedDeque<>();
	private final Deque<Answer> recoverScript = new ConcurrentLinkedDeque<>();
	private final Deque<Answer> tokenScript = new ConcurrentLinkedDeque<>();
	private final List<String> attemptIds = new CopyOnWriteArrayList<>();
	private final List<String> recovered = new CopyOnWriteArrayList<>();
	private final List<String> secrets = new CopyOnWriteArrayList<>();

	@BeforeEach
	void startServer() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		issuer = "http://127.0.0.1:" + server.getAddress().getPort();
		server.createContext("/v1/agents/enroll", this::enroll);
		server.createContext("/v1/enrollment-attempts/", exchange -> {
			recovered.add(exchange.getRequestURI().getPath().split("/")[3]);
			answer(exchange, recoverScript.poll(), () -> new Answer(401, "{\"code\":\"recovery_not_authorized\"}", null));
		});
		server.createContext(
			"/.well-known/oauth-authorization-server",
			exchange -> respond(
				exchange,
				200,
				"{\"issuer\":\"" + issuer + "\",\"token_endpoint\":\"" + issuer + "/oauth2/token\"}",
				null
			)
		);
		server.createContext("/oauth2/token", exchange -> answer(exchange, tokenScript.poll(), AgentEnrollmentTest::token));
		server.start();
	}

	@AfterEach
	void stopServer() {
		server.stop(0);
	}

	private void enroll(final HttpExchange exchange) throws IOException {
		final String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		attemptIds.add(JSON.readTree(body).path("attempt_id").asText());
		answer(exchange, enrollScript.poll(), this::identity);
	}

	private void answer(
		final HttpExchange exchange,
		final Answer scripted,
		final java.util.function.Supplier<Answer> otherwise
	) throws IOException {
		final Answer answer = scripted == null ? otherwise.get() : scripted;
		respond(exchange, answer.status(), answer.body(), answer.retryAfter());
	}

	private Answer identity() {
		final byte[] bytes = new byte[32];
		new Random().nextBytes(bytes);
		final String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		secrets.add(secret);
		return new Answer(
			200,
			"{\"agent_uid\":\"" +
				UUID.randomUUID() +
				"\",\"client_secret\":\"" +
				secret +
				"\",\"bootstrap\":{\"issuer_url\":\"" +
				issuer +
				"\",\"opamp_url\":\"" +
				issuer +
				"/v1/opamp\",\"tunnel_url\":\"" +
				issuer.replaceFirst("^http", "ws") +
				"/ws/agent\",\"metrics_url\":\"" +
				issuer +
				"/v1/metrics\"}}",
			null
		);
	}

	private static Answer token() {
		final long now = System.currentTimeMillis() / 1000;
		final String claims = "{\"iat\":" + now + ",\"exp\":" + (now + 600) + "}";
		final String jwt = "e30." +
			Base64.getUrlEncoder().withoutPadding().encodeToString(claims.getBytes(StandardCharsets.UTF_8)) +
			".x";
		return new Answer(200, "{\"access_token\":\"" + jwt + "\",\"token_type\":\"Bearer\",\"expires_in\":600}", null);
	}

	private static void respond(final HttpExchange exchange, final int status, final String body, final String retryAfter)
		throws IOException {
		final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		if (retryAfter != null) {
			exchange.getResponseHeaders().add("Retry-After", retryAfter);
		}
		exchange.sendResponseHeaders(status, bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}

	/**
	 * Runs the command, checking that its line never quotes the key or a secret.
	 */
	private AgentEnrollment.Outcome run(final String issuerUrl, final String key, final Duration budget) {
		final AgentEnrollment.Outcome outcome = AgentEnrollment.run(
			issuerUrl,
			key,
			directory,
			System.getProperty("user.name"),
			DESCRIPTION,
			budget
		);
		assertFalse(outcome.line().contains(KEY), outcome.line());
		secrets.forEach(secret -> assertFalse(outcome.line().contains(secret), outcome.line()));
		return outcome;
	}

	private AgentEnrollment.Outcome run() {
		return run(issuer, KEY, BUDGET);
	}

	private AgentCredentialStore.Status status() throws IOException {
		return new AgentCredentialStore(directory).read().status();
	}

	@Test
	void testEnrolls() throws IOException {
		final AgentEnrollment.Outcome outcome = run();

		assertEquals(AgentEnrollment.ENROLLED, outcome.exitCode(), outcome.line());
		assertTrue(outcome.line().startsWith("enrolled agent_uid="), outcome.line());
		assertEquals(AgentCredentialStore.Status.READY, status());
		assertTrue(Files.exists(directory.resolve(AgentCredentialStore.BOOTSTRAP_FILENAME)));
	}

	@Test
	void testAlreadyEnrolledVerifiesWithoutTheKey() {
		assertEquals(AgentEnrollment.ENROLLED, run().exitCode());

		final AgentEnrollment.Outcome again = run(issuer, null, BUDGET);

		assertEquals(AgentEnrollment.ENROLLED, again.exitCode(), again.line());
		assertTrue(again.line().startsWith("already enrolled agent_uid="), again.line());
		assertEquals(1, attemptIds.size());
	}

	@Test
	void testAlreadyEnrolledElsewhere() {
		assertEquals(AgentEnrollment.ENROLLED, run().exitCode());

		final AgentEnrollment.Outcome other = run("https://central.example.com", KEY, BUDGET);

		assertEquals(AgentEnrollment.LOCAL_ERROR, other.exitCode(), other.line());
		assertTrue(other.line().contains("already enrolled into " + issuer), other.line());
	}

	@Test
	void testRevoked() {
		assertEquals(AgentEnrollment.ENROLLED, run().exitCode());
		tokenScript.add(new Answer(401, "{\"error\":\"invalid_client\"}", null));

		final AgentEnrollment.Outcome revoked = run();

		assertEquals(AgentEnrollment.REVOKED, revoked.exitCode(), revoked.line());
	}

	@Test
	void testRefused() throws IOException {
		enrollScript.add(new Answer(410, "{\"code\":\"enrollment_expired\"}", null));

		final AgentEnrollment.Outcome outcome = run();

		assertEquals(AgentEnrollment.REFUSED, outcome.exitCode(), outcome.line());
		assertTrue(outcome.line().startsWith("refused reason=enrollment_expired: "), outcome.line());
		assertEquals(AgentCredentialStore.Status.PENDING, status());
	}

	@Test
	void testUnreachableWithinTheBudget() {
		enrollScript.add(new Answer(503, "{}", null));
		enrollScript.add(new Answer(503, "{}", null));

		final AgentEnrollment.Outcome outcome = run(issuer, KEY, Duration.ofMillis(1200));

		assertEquals(AgentEnrollment.UNREACHABLE, outcome.exitCode(), outcome.line());
		assertTrue(outcome.line().startsWith("unreachable reason=central_unavailable: "), outcome.line());
	}

	@Test
	void testRetriesWithinTheBudget() {
		enrollScript.add(new Answer(503, "{}", null));

		final AgentEnrollment.Outcome outcome = run();

		assertEquals(AgentEnrollment.ENROLLED, outcome.exitCode(), outcome.line());
		assertEquals(2, attemptIds.size());
	}

	@Test
	@Timeout(10)
	void testRetryAfterBeyondTheBudget() {
		enrollScript.add(new Answer(429, "{}", "3600"));

		final AgentEnrollment.Outcome outcome = run();

		assertEquals(AgentEnrollment.UNREACHABLE, outcome.exitCode(), outcome.line());
	}

	@Test
	void testResumesAPendingAttempt() throws IOException {
		final String attemptId = UUID.randomUUID().toString();
		new AgentCredentialStore(directory).beginAttempt(attemptId, "proof".getBytes(StandardCharsets.US_ASCII));
		recoverScript.add(identity());

		final AgentEnrollment.Outcome outcome = run();

		assertEquals(AgentEnrollment.ENROLLED, outcome.exitCode(), outcome.line());
		assertEquals(List.of(attemptId), recovered);
		assertTrue(attemptIds.isEmpty());
	}

	@Test
	void testResumesWithoutTheKey() throws IOException {
		new AgentCredentialStore(directory).beginAttempt(
			UUID.randomUUID().toString(),
			"proof".getBytes(StandardCharsets.US_ASCII)
		);
		recoverScript.add(identity());

		final AgentEnrollment.Outcome outcome = run(issuer, null, BUDGET);

		assertEquals(AgentEnrollment.ENROLLED, outcome.exitCode(), outcome.line());
	}

	@Test
	@Timeout(9)
	void testStalledCentralEndsWithTheBudget() {
		server.removeContext("/v1/agents/enroll");
		server.createContext("/v1/agents/enroll", exchange -> {
			try {
				Thread.sleep(10_000);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
		});

		final AgentEnrollment.Outcome outcome = run(issuer, KEY, Duration.ofSeconds(1));

		assertEquals(AgentEnrollment.UNREACHABLE, outcome.exitCode(), outcome.line());
	}

	@Test
	void testAbandonsAStaleAttempt() throws IOException {
		final String attemptId = UUID.randomUUID().toString();
		new AgentCredentialStore(directory).beginAttempt(attemptId, "proof".getBytes(StandardCharsets.US_ASCII));
		enrollScript.add(new Answer(410, "{\"code\":\"attempt_closed\"}", null));

		final AgentEnrollment.Outcome outcome = run();

		assertEquals(AgentEnrollment.ENROLLED, outcome.exitCode(), outcome.line());
		assertEquals(2, attemptIds.size());
		assertEquals(attemptId, attemptIds.get(0));
		assertNotEquals(attemptId, attemptIds.get(1));
	}

	@Test
	void testLocalErrors() {
		assertEquals(AgentEnrollment.LOCAL_ERROR, run(null, KEY, BUDGET).exitCode());
		assertEquals(AgentEnrollment.LOCAL_ERROR, run("http://central.example.com", KEY, BUDGET).exitCode());
		assertEquals(AgentEnrollment.LOCAL_ERROR, run(issuer, null, BUDGET).exitCode());
		final AgentEnrollment.Outcome invalid = run(issuer, "a key", BUDGET);
		assertEquals(AgentEnrollment.LOCAL_ERROR, invalid.exitCode());
		assertFalse(invalid.line().contains("a key"), invalid.line());
		assertTrue(attemptIds.isEmpty());
	}

	@Test
	@DisabledOnOs(OS.WINDOWS)
	void testSecurityDirectoryOfAnotherUser() {
		final AgentEnrollment.Outcome outcome = AgentEnrollment.run(
			issuer,
			KEY,
			directory,
			"someone-else",
			DESCRIPTION,
			BUDGET
		);

		assertEquals(AgentEnrollment.LOCAL_ERROR, outcome.exitCode(), outcome.line());
		assertTrue(outcome.line().contains("run enroll as " + System.getProperty("user.name")), outcome.line());
		assertTrue(attemptIds.isEmpty());
	}

	@Test
	void testAbandonKeepsACompleteIdentity() {
		assertEquals(AgentEnrollment.ENROLLED, run().exitCode());

		assertThrows(IOException.class, () -> new AgentCredentialStore(directory).abandon());
	}
}
