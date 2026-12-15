package org.metricshub.agent.fleet;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.WriterAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.agent.config.CentralConfig;
import org.metricshub.agent.config.CentralMetricsConfig;
import org.metricshub.agent.config.OpAmpConfig;
import org.metricshub.agent.config.TunnelConfig;
import org.metricshub.agent.fleet.AgentCredentialStore.LocalIdentity;
import org.metricshub.agent.fleet.AgentCredentialStore.Status;
import org.metricshub.engine.security.SecurityManager;

/**
 * The tokens of an agent the {@code enroll} command enrolled, against a stub of Central's issuer.
 */
@Timeout(60)
class EnrollmentCoordinatorTest {

	/** The identity of {@link #directory}. */
	private static final String AGENT_UID = "0192a6f4-7c1e-7b3a-9f20-4d5e6a7b8c91";

	@TempDir
	Path directory;

	@TempDir
	Path otherDirectory;

	private HttpServer server;
	private String issuer;
	private final List<EnrollmentCoordinator> coordinators = new ArrayList<>();
	private final AtomicInteger tokenRequests = new AtomicInteger();
	private final AtomicInteger metadataRequests = new AtomicInteger();
	private volatile String tokenAgentUid;
	private volatile boolean tokensUnavailable;
	private volatile boolean tokensRefused;
	private volatile CountDownLatch holdTokenAnswer = new CountDownLatch(0);
	private final List<String> tokensHandedOut = new CopyOnWriteArrayList<>();

	@BeforeEach
	void startServer() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.setExecutor(Executors.newCachedThreadPool());
		issuer = "http://127.0.0.1:" + server.getAddress().getPort();
		server.createContext("/.well-known/oauth-authorization-server", exchange -> {
			metadataRequests.incrementAndGet();
			respond(exchange, 200, "{\"issuer\":\"" + issuer + "\",\"token_endpoint\":\"" + issuer + "/oauth2/token\"}");
		});
		server.createContext("/oauth2/token", this::token);
		server.start();
		// What the enroll command leaves: a complete identity, with the recovery proof of its attempt
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		store.beginAttempt(UUID.randomUUID().toString(), randomSecret().getBytes(StandardCharsets.US_ASCII));
		store.complete(AGENT_UID, randomSecret().toCharArray());
	}

	@AfterEach
	void stopServer() throws InterruptedException {
		// No worker outlives its test: one still asking would reach the next test's stub
		for (final EnrollmentCoordinator coordinator : coordinators) {
			coordinator.ready(CentralConfig.builder().enabled(true).build());
			coordinator.awaitWorker();
		}
		server.stop(0);
	}

	private void token(final HttpExchange exchange) throws IOException {
		final int request = tokenRequests.incrementAndGet();
		try {
			holdTokenAnswer.await();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		final String basic = exchange.getRequestHeaders().getFirst("Authorization").substring("Basic ".length());
		final String clientId = new String(Base64.getDecoder().decode(basic), StandardCharsets.UTF_8).split(":")[0];
		final String agentUid = tokenAgentUid == null ? clientId : tokenAgentUid;
		if (tokensUnavailable) {
			respond(exchange, 503, "{}");
			return;
		}
		if (tokensRefused) {
			respond(exchange, 401, "{\"error\":\"invalid_client\"}");
			return;
		}
		final long iat = System.currentTimeMillis() / 1000;
		final Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
		final String jwt = encoder.encodeToString("{\"alg\":\"RS256\"}".getBytes(StandardCharsets.UTF_8)) +
			"." +
			encoder.encodeToString(
				("{\"agent_uid\":\"" +
					agentUid +
					"\",\"jti\":\"jti-" +
					request +
					"\",\"iat\":" +
					iat +
					",\"exp\":" +
					(iat + 900) +
					"}").getBytes(StandardCharsets.UTF_8)
			) +
			".c2lnbmF0dXJl" +
			request;
		tokensHandedOut.add(jwt);
		respond(exchange, 200, "{\"access_token\":\"" + jwt + "\",\"token_type\":\"Bearer\",\"expires_in\":900}");
	}

	private byte[] recoveryProofIn(final Path in) throws Exception {
		return SecurityManager.readSecret(
			in.resolve(SecurityManager.METRICSHUB_KEY_STORE_FILE_NAME).toFile(),
			AgentCredentialStore.RECOVERY_ALIAS
		);
	}

	@Test
	void theFirstTokenShouldDeleteTheRecoveryProof() throws Exception {
		assertTrue(recoveryProofIn(directory) != null);
		assertTrue(started(coordinator(new AgentCredentialStore(directory)), central()));
		assertEquals(1, tokenRequests.get());
		assertTrue(recoveryProofIn(directory) == null, "the recovery proof is gone after the first token");
	}

	@Test
	void theChannelsShouldPresentTheEnrolledAgentsToken() throws Exception {
		final EnrollmentCoordinator coordinator = coordinator(new AgentCredentialStore(directory));
		assertTrue(started(coordinator, central()));

		final Map<String, String> headers = coordinator.headers(Map.of("X-Site", "a"), coordinator.tokenGeneration());

		assertEquals("a", headers.get("X-Site"));
		assertEquals("Bearer " + tokensHandedOut.get(tokensHandedOut.size() - 1), headers.get("Authorization"));
		assertEquals(storedUid(directory), coordinator.agentUid());
	}

	@Test
	void aChannelOfTheFormerIssuerShouldGetNoTokenOfTheNewOne() throws Exception {
		final EnrollmentCoordinator coordinator = coordinator(new AgentCredentialStore(directory));
		assertTrue(started(coordinator, central()));
		final long former = coordinator.tokenGeneration();

		final CentralConfig moved = central();
		moved.setIssuerUrl(issuer + "/");
		assertTrue(coordinator.ready(moved));
		coordinator.awaitWorker();
		final int tokens = tokenRequests.get();

		assertThrows(UncheckedIOException.class, () -> coordinator.headers(Map.of(), former));
		assertEquals(tokens, tokenRequests.get(), "not even asked");
		assertTrue(coordinator.headers(Map.of(), coordinator.tokenGeneration()).get("Authorization").startsWith("Bearer "));
	}

	@Test
	void aTokenForAnotherAgentShouldBeRefused() throws Exception {
		tokenAgentUid = "0192a6f4-7c1e-7b3a-9f20-000000000000";
		final EnrollmentCoordinator coordinator = coordinator(new AgentCredentialStore(directory));
		// Not awaited: the worker keeps asking for a token that is this agent's
		coordinator.ready(central());
		while (!coordinator.isReady()) {
			Thread.sleep(10);
		}

		assertThrows(IOException.class, coordinator::currentToken);
		final UncheckedIOException refused = assertThrows(
			UncheckedIOException.class,
			() -> coordinator.headers(Map.of(), coordinator.tokenGeneration())
		);
		assertTrue(refused.getCause().getMessage().contains("not this agent's"));
	}

	@Test
	void theUidClaimOfAnotherAgentsTokenShouldNotBeLogged() throws Throwable {
		tokenAgentUid = "echoed-client-secret";
		final String logs = logged(() -> {
			final EnrollmentCoordinator coordinator = coordinator(new AgentCredentialStore(directory));
			coordinator.ready(central());
			while (!coordinator.isReady()) {
				Thread.sleep(10);
			}
			assertThrows(IOException.class, coordinator::currentToken);
		});

		assertTrue(logs.contains("issued a token for another agent"), logs);
		assertFalse(logs.contains("echoed-client-secret"), logs);
	}

	/**
	 * @param run what to run with the whole fleet package logged at TRACE
	 * @return what it logged
	 */
	static String logged(final Executable run) throws Throwable {
		final StringWriter written = new StringWriter();
		final WriterAppender appender = WriterAppender.newBuilder()
			.setName("enrollment")
			.setTarget(written)
			.setLayout(PatternLayout.newBuilder().withPattern("%m%n").build())
			.build();
		appender.start();
		final LoggerContext context = (LoggerContext) LogManager.getContext(false);
		// The whole flow at TRACE: the coordinator, the store and the token provider share this package
		final String fleet = EnrollmentCoordinator.class.getPackageName();
		final LoggerConfig logger = new LoggerConfig(fleet, Level.TRACE, false);
		logger.addAppender(appender, Level.TRACE, null);
		context.getConfiguration().addLogger(fleet, logger);
		context.updateLoggers();
		try {
			run.execute();
		} finally {
			context.getConfiguration().removeLogger(fleet);
			context.updateLoggers();
			appender.stop();
		}
		return written.toString();
	}

	@Test
	void eachNewTokenShouldBeWrittenForTheCollectorWhichWaitsForTheFirst() throws Exception {
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		final EnrollmentCoordinator coordinator = coordinator(store);
		final List<Path> launches = new CopyOnWriteArrayList<>();

		assertTrue(coordinator.whenTokenFileWritten(central(), launches::add), "deferred before the identity is read");
		assertTrue(started(coordinator, central()));

		await().atMost(10, TimeUnit.SECONDS).until(() -> launches.size() == 1);
		assertEquals(store.tokenFile(), launches.get(0));
		final String first = tokensHandedOut.get(tokensHandedOut.size() - 1);
		assertEquals(first, Files.readString(store.tokenFile()));

		// A 401, or a 4004 close, drops the token: the one that replaces it is written too
		coordinator.invalidateToken();
		final String next = coordinator.currentToken();
		assertNotEquals(first, next);
		assertEquals(next, Files.readString(store.tokenFile()));
		assertEquals(1, launches.size(), "launched once");

		// Written already: a later launch (a restart of the collector) runs at once
		assertFalse(coordinator.whenTokenFileWritten(central(), launches::add));
		assertEquals(List.of(store.tokenFile(), store.tokenFile()), launches);
	}

	@Test
	void aFailedTokenFileWriteShouldBeRetriedWithoutLoggingTheToken() throws Throwable {
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		// A directory in the way: the move over it fails
		Files.createDirectories(store.tokenFile().resolve("in-the-way"));
		final EnrollmentCoordinator coordinator = coordinator(store);
		coordinator.tokenFileRefresh = Duration.ofMillis(50);
		final List<Path> launches = new CopyOnWriteArrayList<>();
		coordinator.whenTokenFileWritten(central(), launches::add);

		final String logs = logged(() -> {
			assertTrue(started(coordinator, central()));
			assertTrue(launches.isEmpty(), "no collector without its token file");
		});

		assertTrue(logs.contains("Cannot write the agent token file"), logs);
		for (final String token : tokensHandedOut) {
			assertFalse(logs.contains(token.substring(token.indexOf('.') + 1)), logs);
		}
		Files.delete(store.tokenFile().resolve("in-the-way"));
		Files.delete(store.tokenFile());

		// No channel asks for a token: the refresher retries the write, which launches the collector
		await().atMost(10, TimeUnit.SECONDS).until(() -> launches.size() == 1);
		assertEquals(tokensHandedOut.get(tokensHandedOut.size() - 1), Files.readString(store.tokenFile()));
	}

	@Test
	void aDeletedTokenFileShouldBeWrittenAgainWithTheSameToken() throws Exception {
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		final EnrollmentCoordinator coordinator = coordinator(store);
		coordinator.tokenFileRefresh = Duration.ofMillis(50);
		assertTrue(started(coordinator, central()));
		final String token = coordinator.currentToken();
		final int requests = tokenRequests.get();

		Files.delete(store.tokenFile());

		await().atMost(10, TimeUnit.SECONDS).until(() -> store.holdsToken(token));
		assertEquals(requests, tokenRequests.get(), "the same token, not a new one");
	}

	@Test
	void anInvalidatedTokenShouldNeverBeWrittenOverItsReplacement() throws Exception {
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		final EnrollmentCoordinator coordinator = coordinator(store);
		assertTrue(started(coordinator, central()));
		final String refused = coordinator.currentToken();
		coordinator.invalidateToken();
		final String replacement = coordinator.currentToken();

		// A call that obtained the refused token reaches the write after the replacement was written
		coordinator.writeTokenFile(coordinator.currentProvider(), refused);

		assertEquals(replacement, Files.readString(store.tokenFile()));
	}

	@Test
	void aTokenOfTheFormerIssuerShouldNotReleaseALaunchForTheNewOne() throws Exception {
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		final EnrollmentCoordinator coordinator = coordinator(store);
		assertTrue(started(coordinator, central()));
		final CentralConfig moved = central();
		moved.setIssuerUrl(issuer + "/");
		final List<Path> launches = new CopyOnWriteArrayList<>();
		assertTrue(coordinator.whenTokenFileWritten(moved, launches::add));

		// The former issuer renews before ready() reconciles the new one
		coordinator.invalidateToken();
		coordinator.currentToken();
		Thread.sleep(200);
		assertTrue(launches.isEmpty(), "not launched with the former issuer's token");

		assertTrue(coordinator.ready(moved));
		final String token = coordinator.currentToken();
		await().atMost(10, TimeUnit.SECONDS).until(() -> launches.size() == 1);
		assertEquals(token, Files.readString(store.tokenFile()));
	}

	@Test
	void aTokenObtainedAfterCentralWasTurnedOffShouldNotCountAsWritten() throws Exception {
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		final EnrollmentCoordinator coordinator = coordinator(store);
		assertTrue(started(coordinator, central()));
		coordinator.currentToken();

		assertTrue(coordinator.ready(CentralConfig.builder().enabled(true).build()));
		// A token request that ends after Central was turned off
		coordinator.invalidateToken();
		coordinator.currentToken();
		assertTrue(coordinator.ready(central()));

		assertTrue(coordinator.whenTokenFileWritten(central(), path -> {}), "waits for a token written now");
	}

	@Test
	void aCollectorLaunchedWhenCentralComesBackShouldWaitForAFreshToken() throws Exception {
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		final EnrollmentCoordinator coordinator = coordinator(store);
		assertTrue(started(coordinator, central()));
		coordinator.currentToken();
		final List<Path> launches = new CopyOnWriteArrayList<>();

		// Central turned off, then back with the same issuer: the file was not renewed meanwhile
		assertTrue(coordinator.ready(CentralConfig.builder().enabled(true).build()));
		assertTrue(coordinator.ready(central()));
		assertTrue(coordinator.whenTokenFileWritten(central(), launches::add), "waits for a token written now");
		final String token = coordinator.currentToken();

		await().atMost(10, TimeUnit.SECONDS).until(() -> launches.size() == 1);
		assertEquals(token, Files.readString(store.tokenFile()));
	}

	@Test
	void aCollectorLaunchedForAnotherIssuerShouldWaitForItsToken() throws Exception {
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		final EnrollmentCoordinator coordinator = coordinator(store);
		assertTrue(started(coordinator, central()));
		final String former = coordinator.currentToken();
		final CentralConfig moved = central();
		moved.setIssuerUrl(issuer + "/");
		final List<Path> launches = new CopyOnWriteArrayList<>();

		// The reloaded collector is launched before the coordinator reconciled the new issuer
		assertTrue(coordinator.whenTokenFileWritten(moved, launches::add));
		assertTrue(coordinator.ready(moved));
		assertTrue(launches.isEmpty(), "never launched with the former issuer's token");
		// Reconciled, but the file still holds the former issuer's token: a launch waits too
		assertTrue(coordinator.whenTokenFileWritten(moved, launches::add));
		final String next = coordinator.currentToken();

		await().atMost(10, TimeUnit.SECONDS).until(() -> launches.size() == 1);
		assertNotEquals(former, next);
		assertEquals(next, Files.readString(store.tokenFile()));
		// The new issuer's token is written: a later launch runs at once
		assertFalse(coordinator.whenTokenFileWritten(moved, launches::add));
		assertEquals(2, launches.size());
	}

	@Test
	void aReplacedTokenProviderShouldReleaseItsHttpClient() throws Exception {
		final EnrollmentCoordinator coordinator = coordinator(new AgentCredentialStore(directory));
		assertTrue(started(coordinator, central()));
		final CentralTokenProvider former = coordinator.currentProvider();

		final CentralConfig moved = central();
		moved.setIssuerUrl(issuer + "/");
		assertTrue(coordinator.ready(moved));

		await().atMost(10, TimeUnit.SECONDS).until(() -> former.httpClient().isTerminated());
	}

	@Test
	void aReloadMovingTheIssuerShouldTakeTheNextTokenFromThere() throws Exception {
		final EnrollmentCoordinator coordinator = coordinator(new AgentCredentialStore(directory));
		assertTrue(started(coordinator, central()));
		assertEquals(1, metadataRequests.get());

		// Another issuer string (the same stub here)
		final CentralConfig moved = central();
		moved.setIssuerUrl(issuer + "/");
		assertTrue(coordinator.ready(moved));
		coordinator.invalidateToken();
		coordinator.currentToken();

		assertEquals(2, metadataRequests.get(), "the token provider was rebuilt for the new issuer");
	}

	@Test
	void turningCentralOffShouldStopAskingForTheFirstToken() throws Exception {
		tokensUnavailable = true;
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		// A long backoff: the worker waits in it when Central is turned off
		final EnrollmentCoordinator coordinator = tracked(
			new EnrollmentCoordinator(() -> store, Duration.ofSeconds(20), new Random(0))
		);
		coordinator.ready(central());
		while (tokenRequests.get() == 0) {
			Thread.sleep(10);
		}

		final long removedAt = System.nanoTime();
		assertTrue(coordinator.ready(CentralConfig.builder().enabled(true).build()));
		coordinator.awaitWorker();
		assertTrue(
			Duration.ofNanos(System.nanoTime() - removedAt).toSeconds() < 5,
			"stopped at once, not after its backoff"
		);
		final int asked = tokenRequests.get();
		Thread.sleep(300);

		assertEquals(asked, tokenRequests.get(), "nothing is asked any more");
	}

	@Test
	void aRefusedCredentialShouldEndTheFirstTokenWork() throws Exception {
		tokensRefused = true;
		final EnrollmentCoordinator coordinator = coordinator(new AgentCredentialStore(directory));

		assertTrue(started(coordinator, central()));

		assertTrue(coordinator.isFirstTokenDone(), "revoked: no worker is started again for it");
		assertEquals(1, tokenRequests.get());
	}

	@Test
	void anotherIssuerAfterARefusedCredentialShouldGetTheFirstTokenThere() throws Exception {
		tokensRefused = true;
		final EnrollmentCoordinator coordinator = coordinator(new AgentCredentialStore(directory));
		assertTrue(started(coordinator, central()));
		assertTrue(recoveryProofIn(directory) != null, "no token, the proof stays");

		// Another issuer string (the same stub here), which accepts the credential
		tokensRefused = false;
		final CentralConfig moved = central();
		moved.setIssuerUrl(issuer + "/");
		assertTrue(coordinator.ready(moved));
		coordinator.awaitWorker();

		assertTrue(recoveryProofIn(directory) == null, "the first token of the new issuer came, and the proof went");
	}

	@Test
	void anotherIssuerRightAfterARefusedCredentialShouldGetTheFirstTokenThere() throws Exception {
		tokensRefused = true;
		final EnrollmentCoordinator coordinator = coordinator(new AgentCredentialStore(directory));
		final CountDownLatch decided = new CountDownLatch(1);
		final CountDownLatch reloaded = new CountDownLatch(1);
		coordinator.beforeWorkerEnds = () -> {
			decided.countDown();
			try {
				reloaded.await();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		};
		assertTrue(coordinator.ready(central()));
		decided.await();

		// Another issuer lands after the worker took the refusal, before it ended
		coordinator.beforeWorkerEnds = () -> {};
		tokensRefused = false;
		final CentralConfig moved = central();
		moved.setIssuerUrl(issuer + "/");
		assertTrue(coordinator.ready(moved));
		reloaded.countDown();
		coordinator.awaitWorker();

		assertTrue(
			recoveryProofIn(directory) == null,
			"the new issuer is asked for the first token without another reload"
		);
	}

	@Test
	void aTokenOfTheFormerIssuerShouldNotCountAsTheFirstToken() throws Exception {
		holdTokenAnswer = new CountDownLatch(1);
		final EnrollmentCoordinator coordinator = coordinator(new AgentCredentialStore(directory));
		coordinator.ready(central());
		while (tokenRequests.get() == 0) {
			Thread.sleep(10);
		}

		// The issuer moves while its token is being asked
		final CentralConfig moved = central();
		moved.setIssuerUrl(issuer + "/");
		assertTrue(coordinator.ready(moved));
		holdTokenAnswer.countDown();
		coordinator.awaitWorker();

		assertEquals(2, metadataRequests.get(), "the new issuer was asked");
		assertEquals(2, tokenRequests.get());
		assertTrue(recoveryProofIn(directory) == null);
	}

	@Test
	void aFailedDeletionOfTheRecoveryProofShouldBeRetried() throws Exception {
		final File keyStore = directory.resolve(SecurityManager.METRICSHUB_KEY_STORE_FILE_NAME).toFile();
		// The KeyStore cannot be written: the deletion after the first token fails
		assertTrue(keyStore.setWritable(false));
		final EnrollmentCoordinator coordinator = coordinator(new AgentCredentialStore(directory));
		coordinator.ready(central());
		while (tokenRequests.get() == 0) {
			Thread.sleep(10);
		}
		Thread.sleep(300);
		assertTrue(recoveryProofIn(directory) != null);
		assertTrue(keyStore.setWritable(true));
		coordinator.awaitWorker();
		assertTrue(recoveryProofIn(directory) == null, "deleted once the KeyStore could be written again");
	}

	@Test
	void aNewIssuerShouldNotWaitForTheFormerOnesBackoff() throws Exception {
		tokensUnavailable = true;
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		// A long backoff: the worker waits in it when the issuer moves
		final EnrollmentCoordinator coordinator = tracked(
			new EnrollmentCoordinator(() -> store, Duration.ofSeconds(20), new Random(0))
		);
		coordinator.ready(central());
		while (tokenRequests.get() == 0) {
			Thread.sleep(10);
		}
		Thread.sleep(200);
		// Another issuer string (the same stub here), which answers
		tokensUnavailable = false;
		final long movedAt = System.nanoTime();
		final CentralConfig moved = central();
		moved.setIssuerUrl(issuer + "/");
		assertTrue(coordinator.ready(moved));
		coordinator.awaitWorker();
		assertTrue(recoveryProofIn(directory) == null, "the first token of the new issuer came");
		assertTrue(Duration.ofNanos(System.nanoTime() - movedAt).toSeconds() < 10, "not after the former backoff");
	}

	@Test
	void turningCentralBackOnShouldResumeTheFirstToken() throws Exception {
		tokensUnavailable = true;
		final EnrollmentCoordinator coordinator = coordinator(new AgentCredentialStore(directory));
		coordinator.ready(central());
		while (tokenRequests.get() == 0) {
			Thread.sleep(10);
		}
		assertTrue(coordinator.ready(CentralConfig.builder().enabled(true).build()));
		coordinator.awaitWorker();

		// Back, with Central answering again
		tokensUnavailable = false;
		assertTrue(coordinator.ready(central()));
		coordinator.awaitWorker();

		assertTrue(recoveryProofIn(directory) == null, "the first token came, and the recovery proof went");
	}

	@Test
	void noTokenShouldBeRequestedBeforeTheIdentityIsComplete() throws Exception {
		// An enroll command that did not finish
		final AgentCredentialStore store = new AgentCredentialStore(otherDirectory);
		store.beginAttempt(UUID.randomUUID().toString(), randomSecret().getBytes(StandardCharsets.US_ASCII));
		final EnrollmentCoordinator coordinator = coordinator(store);
		assertFalse(started(coordinator, central()));
		assertFalse(coordinator.isReady());
		assertThrows(IOException.class, coordinator::currentToken);
		assertEquals(0, metadataRequests.get() + tokenRequests.get(), "nothing reaches the token endpoint");
	}

	private static String randomSecret() {
		final byte[] bytes = new byte[32];
		new Random().nextBytes(bytes);
		return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private static void respond(final HttpExchange exchange, final int status, final String body) throws IOException {
		final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.sendResponseHeaders(status, bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}

	/**
	 * @return the {@code central} of an enrolled agent whose metrics the embedded collector exports
	 *         ({@code central.metrics.enabled: false}), so the token file is written
	 */
	private CentralConfig central() {
		final CentralConfig central = exporting();
		central.setMetrics(CentralMetricsConfig.builder().enabled(false).build());
		return central;
	}

	/**
	 * @return the {@code central} of an enrolled agent whose metrics the agent sends itself: no token file
	 */
	private CentralConfig exporting() {
		return CentralConfig.builder().enabled(true).issuerUrl(issuer).build();
	}

	@Test
	void noTokenFileShouldBeWrittenWhileTheAgentSendsItsMetricsItself() throws Exception {
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		final EnrollmentCoordinator coordinator = coordinator(store);
		coordinator.tokenFileRefresh = Duration.ofMillis(20);

		assertTrue(started(coordinator, exporting()));
		coordinator.currentToken();
		Thread.sleep(200);

		assertFalse(Files.exists(store.tokenFile()), "neither at the first token nor by the refresher");
		assertTrue(tokenRequests.get() > 0);
	}

	@Test
	void aReloadThatTurnsTheAgentsExportOffShouldWriteTheTokenFileWithoutAnyChannel() throws Exception {
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		final EnrollmentCoordinator coordinator = coordinator(store);
		assertTrue(started(coordinator, exporting()));
		coordinator.awaitWorker();
		assertFalse(Files.exists(store.tokenFile()));

		// No channel asks for a token: the switch to noop alone writes the file the collector waits for
		assertTrue(coordinator.ready(central()));

		await().atMost(10, TimeUnit.SECONDS).until(() -> Files.exists(store.tokenFile()));
		assertEquals(tokensHandedOut.get(tokensHandedOut.size() - 1), Files.readString(store.tokenFile()));
	}

	@Test
	void aReloadThatTurnsTheAgentsExportOnShouldDeleteTheTokenFile() throws Exception {
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		final EnrollmentCoordinator coordinator = coordinator(store);
		assertTrue(started(coordinator, central()));
		coordinator.currentToken();
		assertTrue(Files.exists(store.tokenFile()), "written for the collector with noop");

		assertTrue(coordinator.ready(exporting()));

		assertFalse(Files.exists(store.tokenFile()));
		coordinator.currentToken();
		assertFalse(Files.exists(store.tokenFile()), "not written again");
	}

	private EnrollmentCoordinator tracked(final EnrollmentCoordinator coordinator) {
		coordinators.add(coordinator);
		return coordinator;
	}

	private EnrollmentCoordinator coordinator(final AgentCredentialStore store) {
		return tracked(new EnrollmentCoordinator(() -> store, Duration.ofMillis(10), new Random(0)));
	}

	/**
	 * Gives the coordinator its configuration, and waits for the first token work to end.
	 *
	 * @return whether the enrolled identity is read
	 */
	private boolean started(final EnrollmentCoordinator coordinator, final CentralConfig central)
		throws InterruptedException {
		final boolean ready = coordinator.ready(central);
		coordinator.awaitWorker();
		return ready;
	}

	private String storedUid(final Path in) throws IOException {
		final LocalIdentity identity = new AgentCredentialStore(in).read();
		assertEquals(Status.READY, identity.status());
		return identity.agentUid();
	}

	@Test
	void withoutAnEnrolledIdentityNothingShouldBeNeeded() {
		final EnrollmentCoordinator coordinator = new EnrollmentCoordinator(() -> {
			throw new AssertionError("no store without an enrolled identity");
		}, Duration.ofMillis(10), new Random(0));
		assertTrue(coordinator.ready(CentralConfig.builder().enabled(true).url(issuer).build()));
		assertTrue(coordinator.ready((CentralConfig) null));
		assertEquals(0, metadataRequests.get() + tokenRequests.get());
		EnrollmentCoordinator.checkConfiguration(
			CentralConfig.builder().enabled(true).headers(Map.of("Authorization", "Bearer x")).build()
		);
	}

	@Test
	void anAuthorizationHeaderWithoutValueShouldNotRefuseTheStartup() {
		final CentralConfig central = central();
		final Map<String, String> headers = new HashMap<>();
		headers.put("Authorization", null);
		central.setHeaders(headers);
		EnrollmentCoordinator.checkConfiguration(central);
	}

	@Test
	void aChannelShouldOpenOnlyForTheCentralTheCoordinatorRunsWith() throws Exception {
		final EnrollmentCoordinator coordinator = coordinator(new AgentCredentialStore(directory));
		assertTrue(started(coordinator, central()));
		final CentralConfig moved = central();
		moved.setIssuerUrl(issuer + "/");
		final CentralConfig recertified = central();
		recertified.setCertificateFile("");

		assertTrue(coordinator.isReadyFor(central()));
		assertFalse(coordinator.isReadyFor(moved), "not reconciled with the new issuer yet");
		assertFalse(coordinator.isReadyFor(recertified), "nor with the new certificate");

		assertTrue(coordinator.ready(moved));
		assertTrue(coordinator.isReadyFor(moved));
	}

	@Test
	void aStaticAuthorizationHeaderShouldRefuseTheStartupOfAnEnrolledAgent() {
		final CentralConfig shared = central();
		shared.setHeaders(Map.of("authorization", "Bearer x"));
		final CentralConfig opamp = central();
		opamp.setOpamp(OpAmpConfig.builder().headers(Map.of("AUTHORIZATION", "Bearer x")).build());
		final CentralConfig tunnel = central();
		tunnel.setTunnel(TunnelConfig.builder().headers(Map.of("Authorization", "Bearer x")).build());
		final List<CentralConfig> configurations = List.of(shared, opamp, tunnel);
		for (final CentralConfig central : configurations) {
			final IllegalStateException refusal = assertThrows(
				IllegalStateException.class,
				() -> EnrollmentCoordinator.checkConfiguration(central)
			);
			assertTrue(refusal.getMessage().contains("enrolled"), refusal.getMessage());
			assertTrue(refusal.getMessage().contains("Authorization"), refusal.getMessage());
		}
	}
}
