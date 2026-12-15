package org.metricshub.agent.fleet;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Agent
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2026 MetricsHub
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

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.agent.config.CentralConfig;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.fleet.AgentCredentialStore.LocalIdentity;
import org.metricshub.agent.fleet.AgentCredentialStore.Status;
import org.metricshub.opamp.client.retry.RetrySchedule;

/**
 * Gives the channels toward Central the token of the enrolled agent. One per process: it survives the restarts of the
 * agent context.
 * <p>
 * The agent never enrolls itself: the {@code enroll} command does ({@link AgentEnrollment}). It writes the identity and
 * {@code security/bootstrap.json}, which {@link CentralBootstrap} turns into the {@code central} configuration when
 * the agent context is built. Without them, nothing here runs: the agent behaves as before.
 * </p>
 * <p>
 * Once the identity is read, it owns the process's {@link CentralTokenProvider}: a worker obtains the first token,
 * after which the recovery proof of the enrollment leaves the KeyStore (retried after the next token when that
 * deletion fails). It also keeps the token file renewed for the embedded collector, when the agent does not send its
 * metrics to Central itself.
 * </p>
 * <p>
 * Neither the recovery proof, the client secret nor a request or answer body is ever logged.
 * </p>
 */
@Slf4j
public class EnrollmentCoordinator {

	private static EnrollmentCoordinator global;

	/**
	 * Where the tokens come from.
	 *
	 * @param issuerUrl       Central's issuer URL
	 * @param certificateFile the PEM file that verifies Central, or {@code null}
	 */
	record Settings(String issuerUrl, String certificateFile) {}

	private final Supplier<AgentCredentialStore> storeFactory;
	private AgentCredentialStore store;
	private final RetrySchedule retrySchedule;

	private volatile boolean ready;
	/**
	 * Whether the configuration still asks for the agent's tokens: nothing is written once a reload turned Central off.
	 */
	private volatile boolean configured;

	/**
	 * Whether the token file is written: only when the agent does not send its metrics to Central itself
	 * ({@code central.metrics.enabled: false}), so the embedded collector exports them instead, never both.
	 */
	private volatile boolean tokenFileWanted;
	/** The worker's backoff waits on it; a new issuer or key wakes it up. */
	private final Object backoff = new Object();
	private boolean settingsChanged;
	private volatile Settings settings;
	private Thread worker;
	/** The last worker stopped by a reload, until it ends (tests wait for it). */
	private Thread stopping;
	private CentralTokenProvider tokenProvider;
	private volatile boolean recoveryCleared;
	private volatile String agentUid;
	private volatile long tokenGeneration;
	/** Whether the worker got the first token, or learnt there will be none (a revoked agent). */
	private volatile boolean firstTokenDone;
	/** Runs when the worker has decided to end, before it does (tests). */
	volatile Runnable beforeWorkerEnds = () -> {};
	/** Receives each delay the worker's backoff waits (tests). */
	volatile Consumer<Duration> beforePause = delay -> {};
	/** The token the token file holds, {@code null} before the first write. */
	private String writtenToken;
	/** The collector launch waiting for the token file, and the configuration it was launched with. */
	private Consumer<Path> pendingLaunch;
	private CentralConfig pendingCentral;
	/** Keeps the token file renewed, and a failed write retried, whatever the channels do. */
	private ScheduledExecutorService tokenFileRefresher;
	/** How often the refresher asks for the token (tests shorten it). */
	Duration tokenFileRefresh = Duration.ofSeconds(30);

	/**
	 * Creates a coordinator (tests).
	 *
	 * @param storeFactory creates the credential store, the first time an enrolled agent is configured
	 * @param baseBackoff the first delay of the backoff
	 * @param random      the jitter's random source
	 */
	EnrollmentCoordinator(
		final Supplier<AgentCredentialStore> storeFactory,
		final Duration baseBackoff,
		final Random random
	) {
		this.storeFactory = storeFactory;
		this.retrySchedule = new RetrySchedule(baseBackoff, AgentEnrollment.MAX_BACKOFF, random);
	}

	/**
	 * @return the coordinator of this process, on the MetricsHub {@code security} directory
	 */
	public static synchronized EnrollmentCoordinator global() {
		if (global == null) {
			global = new EnrollmentCoordinator(AgentCredentialStore::standard, Duration.ofSeconds(1), new Random());
		}
		return global;
	}

	/**
	 * Says whether the channels toward Central may open, and starts the worker that obtains the first token of an
	 * enrolled agent. Without an enrolled identity, or with Central disabled, nothing is needed: the agent behaves as
	 * before.
	 *
	 * @param agentContext the current agent context
	 * @return {@code true} when the agent does not authenticate with an enrolled identity, or its identity is read
	 */
	public boolean ready(final AgentContext agentContext) {
		return ready(agentContext.getAgentConfig().getCentral());
	}

	/**
	 * {@link #ready(AgentContext)} with the {@code central} configuration.
	 *
	 * @param central the {@code central} configuration
	 * @return {@code true} when the agent does not authenticate with an enrolled identity, or its identity is read
	 */
	synchronized boolean ready(final CentralConfig central) {
		if (!isConfigured(central)) {
			configured = false;
			// Not renewed meanwhile: when Central comes back, a collector launch waits for a token written then
			writtenToken = null;
			if (worker != null && worker.isAlive()) {
				log.info("MetricsHub Central is no longer configured: the agent stops asking for its first token.");
				worker.interrupt();
				// Forgotten at once: if Central comes back while it is still ending, a new worker starts
				stopping = worker;
				worker = null;
			}
			return true;
		}
		configured = true;
		final Settings latest = new Settings(central.getIssuerUrl(), central.getCertificateFile());
		final Settings previous = settings;
		final boolean issuerMoved = previous != null && !latest.equals(previous);
		if (store == null) {
			store = storeFactory.get();
		}
		applyTokenFileRule(central);
		// Published before the worker is woken: it reads the new settings when it goes on
		settings = latest;
		if (issuerMoved && worker != null && worker.isAlive()) {
			// Wakes the worker from a backoff the former issuer or certificate earned: the new ones are used at once
			synchronized (backoff) {
				settingsChanged = true;
				backoff.notifyAll();
			}
		}
		if (!ready) {
			// CentralBootstrap found a complete identity when the context was built: read here for its uid
			try {
				final LocalIdentity identity = store.read();
				wipe(identity.secret());
				wipe(identity.recoverySecret());
				if (identity.status() != Status.READY) {
					// Retried at the next tick of the channels
					return false;
				}
				agentUid = identity.agentUid();
				ready = true;
				log.info("The agent is enrolled into MetricsHub Central as {}.", agentUid);
			} catch (IOException e) {
				log.debug("Cannot read the agent identity yet: {}", e.getMessage());
				return false;
			}
		} else if (issuerMoved) {
			// A reload moved the issuer or its certificate: the next token comes from there
			if (tokenProvider != null) {
				tokenProvider.shutdown();
			}
			tokenProvider = null;
			tokenGeneration++;
			// The file holds the former issuer's token: a collector launched for the new one waits for its first
			writtenToken = null;
			if (!recoveryCleared) {
				// The recovery proof goes after the first token of the new issuer
				firstTokenDone = false;
			}
		}
		if (!firstTokenDone && (worker == null || !worker.isAlive())) {
			// The first token, after which a recovery proof left by the enrollment goes; also resumed when a reload
			// turned Central off before it came
			startWorker();
		}
		return true;
	}

	/**
	 * Writes the token file only when the agent does not send its metrics to Central itself: a file left by a
	 * configuration that wanted it is deleted, and a collector launch waiting for it is dropped (the collector of this
	 * configuration launches at once).
	 *
	 * @param central the {@code central} configuration of an enrolled agent
	 */
	private void applyTokenFileRule(final CentralConfig central) {
		final boolean wasWanted = tokenFileWanted;
		tokenFileWanted = !exportsMetrics(central);
		if (tokenFileWanted) {
			if (!wasWanted && ready) {
				// Switched from the agent's own export once enrolled: the first token came already, and no channel may ask
				// for another soon, so the file is written now
				tokenFileRefresher().execute(this::refreshTokenFile);
			}
			return;
		}
		writtenToken = null;
		pendingLaunch = null;
		pendingCentral = null;
		final Path file = store.tokenFile();
		if (CentralBootstrap.delete(file)) {
			log.info("Deleted {}: the agent sends its metrics to MetricsHub Central itself.", file);
		}
	}

	private void startWorker() {
		retrySchedule.reset();
		synchronized (backoff) {
			// A wake-up meant for a former worker never cuts this one's first backoff
			settingsChanged = false;
		}
		worker = new Thread(this::run, "metricshub-central-first-token");
		worker.setDaemon(true);
		worker.start();
	}

	/**
	 * Returns the agent's access token, once the agent is enrolled. The recovery proof of the enrollment is deleted
	 * after the first token of the process: Central no longer recovers that attempt once the agent authenticated.
	 *
	 * @return the access token
	 * @throws CentralTokenProvider.InvalidClientException when Central refused the agent's credential
	 * @throws IOException                                 when the agent is not enrolled, or no token is available yet
	 * @throws InterruptedException                        when interrupted while waiting for Central
	 */
	public String currentToken() throws IOException, InterruptedException {
		final CentralTokenProvider provider = tokenProvider();
		final String token;
		try {
			token = provider.currentToken();
		} catch (CentralTokenProvider.InvalidClientException e) {
			// Under the lock ready() replaces the provider with: a refusal of a replaced provider never ends the work
			// the new one has to do
			synchronized (this) {
				if (provider != currentProvider()) {
					// The former issuer refused: the new one is asked next
					throw new IOException("The issuer changed while its token was asked.");
				}
				// Revoked: there will be no first token, and nothing is retried
				firstTokenDone = true;
				// The worker ends on it: a reload that follows starts another one for the next issuer
				detachWorker();
			}
			throw e;
		}
		// Defence: Central binds each token to the agent uid; a channel never presents another agent's
		final String tokenUid = CentralTokenProvider.claims(token).path("agent_uid").asText(null);
		if (!agentUid.equals(tokenUid)) {
			// This very token: a valid one another channel got meanwhile is kept
			provider.invalidate(token);
			// The claim is not quoted: an unverified value, which may echo anything
			log.error(
				"MetricsHub Central issued a token for another agent to agent {}: it is refused and nothing connects with it.",
				agentUid
			);
			throw new IOException("The token Central issued is not this agent's.");
		}
		// Under the lock ready() replaces the provider with: the check and the deletion of the recovery proof below are
		// one step, so a reload never falls between them
		final Runnable launch;
		synchronized (this) {
			if (provider != currentProvider()) {
				// Obtained from the former issuer: neither used nor counted as the first token of the new one
				throw new IOException("The issuer changed while its token was asked.");
			}
			clearRecoveryOnce();
			launch = writeTokenFile(provider, token);
		}
		if (launch != null) {
			// Never on a channel's thread: the launch waits for the collector to start
			final Thread launcher = new Thread(launch, "otelcol-deferred-launch");
			launcher.setDaemon(true);
			launcher.start();
		}
		return token;
	}

	/**
	 * Writes a new token to the token file, for the collector; a failure is retried at the next token request.
	 *
	 * @param provider the provider that handed it out
	 * @param token    the token just handed out
	 * @return the collector launch that waited for the first file, or {@code null}
	 */
	synchronized Runnable writeTokenFile(final CentralTokenProvider provider, final String token) {
		// A token a 401 or a 4004 invalidated meanwhile, maybe replaced and written already, is never written over it
		if (token.equals(writtenToken) || !configured || !tokenFileWanted || !provider.isCurrent(token)) {
			// A token request that ends after Central was turned off writes nothing: a later launch waits for a token
			// written once it is back
			return null;
		}
		// Started before the first write succeeds: a failed one is retried even when no channel asks for a token
		tokenFileRefresher();
		try {
			store.writeToken(token);
		} catch (IOException e) {
			// The message names the file, never the token
			log.warn("Cannot write the agent token file yet: {}. Retried at the next token request.", e.getMessage());
			return null;
		}
		writtenToken = token;
		final Consumer<Path> waiting = pendingLaunch;
		// A token of the former issuer, renewed before ready() reconciled the one the launch waits for, releases nothing
		if (waiting == null || !isReadyFor(pendingCentral)) {
			return null;
		}
		pendingLaunch = null;
		pendingCentral = null;
		final Path file = store.tokenFile();
		return () -> waiting.accept(file);
	}

	/**
	 * @return the executor that keeps the token file renewed, started the first time
	 */
	private synchronized ScheduledExecutorService tokenFileRefresher() {
		if (tokenFileRefresher == null) {
			tokenFileRefresher = Executors.newSingleThreadScheduledExecutor(runnable -> {
				final Thread thread = new Thread(runnable, "metricshub-agent-token-file");
				thread.setDaemon(true);
				return thread;
			});
			tokenFileRefresher.scheduleWithFixedDelay(
				this::refreshTokenFile,
				tokenFileRefresh.toMillis(),
				tokenFileRefresh.toMillis(),
				TimeUnit.MILLISECONDS
			);
		}
		return tokenFileRefresher;
	}

	/**
	 * Asks for the current token, which renews it and its file when due: the file stays valid when no channel asks.
	 */
	private void refreshTokenFile() {
		if (!configured || !tokenFileWanted || !ready) {
			return;
		}
		synchronized (this) {
			// Deleted or changed by someone else: the next token request writes it again, the same token included
			if (writtenToken != null && !store.holdsToken(writtenToken)) {
				log.debug("The agent token file no longer holds the current token: it is written again.");
				writtenToken = null;
			}
		}
		try {
			currentToken();
		} catch (IOException | RuntimeException e) {
			log.debug("The agent token file is not renewed: {}", e.getMessage());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	/**
	 * Runs a collector launch with the token file's path once the file holds a token of the given configuration's
	 * issuer: at once when it does, else after the next write. A launch still waiting is replaced.
	 *
	 * @param central the {@code central} configuration the collector is launched with
	 * @param launch  the launch, given the token file's path
	 * @return whether the launch waits for the token file
	 */
	public boolean whenTokenFileWritten(final CentralConfig central, final Consumer<Path> launch) {
		final Path file;
		synchronized (this) {
			// Before ready() reconciled a reload, the file may hold the former issuer's token: the reconciliation
			// drops it, and the first token of the new issuer launches the collector
			if (writtenToken == null || !isReadyFor(central)) {
				pendingLaunch = launch;
				pendingCentral = central;
				return true;
			}
			file = store.tokenFile();
		}
		launch.accept(file);
		return false;
	}

	/**
	 * Deletes the recovery proof after the first token; a failure is retried after the next one.
	 */
	private void clearRecoveryOnce() {
		if (!recoveryCleared) {
			try {
				store.clearRecovery();
				recoveryCleared = true;
			} catch (IOException e) {
				log.warn("Cannot delete the enrollment recovery proof yet: {}. Retried after the next token.", e.getMessage());
			}
		}
	}

	/**
	 * @return whether the first token came, or a refusal said none ever will (tests)
	 */
	boolean isFirstTokenDone() {
		return firstTokenDone;
	}

	synchronized CentralTokenProvider currentProvider() {
		return tokenProvider;
	}

	/**
	 * Drops the cached token, so the next {@link #currentToken()} requests a new one (after a {@code 401}). Does
	 * nothing before the first token.
	 */
	public synchronized void invalidateToken() {
		invalidateToken(null);
	}

	/**
	 * Drops the token Central refused, when it is still the cached one: a session opened with an older token never
	 * discards a newer one.
	 *
	 * @param authorization the {@code Authorization} value Central refused, or {@code null} for the cached token
	 */
	public synchronized void invalidateToken(final String authorization) {
		if (tokenProvider != null) {
			tokenProvider.invalidate(
				authorization != null && authorization.startsWith("Bearer ")
					? authorization.substring("Bearer ".length())
					: null
			);
		}
	}

	/**
	 * @return the generation of the token provider, which changes when a reload moves the issuer or its certificate
	 */
	public long tokenGeneration() {
		return tokenGeneration;
	}

	/**
	 * The headers of a request to Central: the given ones with {@code Authorization: Bearer <current token>}.
	 * For the channels' header suppliers, which cannot throw a checked exception.
	 *
	 * @param headers    the channel's static headers
	 * @param generation the {@link #tokenGeneration()} the channel was built with: once the issuer moved, a channel
	 *                   still open toward the former Central gets no token of the new one, until it is rebuilt
	 * @return a new map with the bearer token
	 * @throws UncheckedIOException when no token is available, its cause a
	 *                              {@link CentralTokenProvider.InvalidClientException} when the agent is revoked
	 */
	public Map<String, String> headers(final Map<String, String> headers, final long generation) {
		if (generation != tokenGeneration) {
			throw new UncheckedIOException(new IOException("The issuer changed: the channel is rebuilt for it."));
		}
		try {
			final String token = currentToken();
			// Checked again once the token is there: a reload may have replaced the provider while it was asked, and a
			// token of the new issuer never goes to a channel still open toward the former Central
			if (generation != tokenGeneration) {
				throw new IOException("The issuer changed: the channel is rebuilt for it.");
			}
			final Map<String, String> result = new HashMap<>(headers);
			result.put("Authorization", "Bearer " + token);
			return result;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new UncheckedIOException(new InterruptedIOException("Interrupted while waiting for a token."));
		}
	}

	/**
	 * @param token a token {@link #currentToken()} returned
	 * @return when that very token expires, on the local clock, or {@code null} when it is no longer the cached one
	 */
	public synchronized Instant tokenExpiresAt(final String token) {
		return tokenProvider == null ? null : tokenProvider.expiresAt(token);
	}

	/**
	 * @return the uid the agent was enrolled with, or {@code null} before {@link #isReady()}
	 */
	public String agentUid() {
		return agentUid;
	}

	/**
	 * @param agentContext the current agent context
	 * @return whether the channels toward Central authenticate with the enrolled identity's token
	 */
	public static boolean usesToken(final AgentContext agentContext) {
		return isConfigured(agentContext.getAgentConfig().getCentral());
	}

	/**
	 * @return the process's token provider, created the first time the agent is enrolled, and again after a reload
	 *         changed the issuer or its certificate
	 * @throws IOException when the agent is not enrolled, or the certificate file cannot be read
	 */
	private synchronized CentralTokenProvider tokenProvider() throws IOException {
		if (!ready || store == null) {
			throw new IOException("The agent is not enrolled into MetricsHub Central yet.");
		}
		if (tokenProvider == null) {
			// Built from the current settings; ready() drops it when a reload changes them
			final Settings current = settings;
			tokenProvider = new CentralTokenProvider(
				current.issuerUrl().trim(),
				AgentEnrollment.credentials(store),
				current.certificateFile()
			);
		}
		return tokenProvider;
	}

	/**
	 * Waits for the background enrollment to stop (tests).
	 *
	 * @throws InterruptedException when interrupted
	 */
	void awaitWorker() throws InterruptedException {
		final Thread current;
		final Thread stopped;
		synchronized (this) {
			current = worker;
			stopped = stopping;
		}
		if (stopped != null) {
			stopped.join();
		}
		if (current != null) {
			current.join();
		}
	}

	/**
	 * @return whether the agent is enrolled
	 */
	public boolean isReady() {
		return ready;
	}

	/**
	 * @param central the {@code central} configuration a channel is about to open with
	 * @return whether the agent is enrolled and the coordinator already runs with that configuration's issuer and
	 *         certificate: a channel never opens for a Central the coordinator has not reconciled yet
	 */
	public boolean isReadyFor(final CentralConfig central) {
		final Settings current = settings;
		return (ready &&
			current != null &&
			central != null &&
			Objects.equals(current.issuerUrl(), central.getIssuerUrl()) &&
			Objects.equals(current.certificateFile(), central.getCertificateFile()));
	}

	/**
	 * Refuses a configuration an enrolled agent cannot run with, naming the key to fix. Called when the agent context
	 * is built, so a wrong configuration refuses the startup.
	 *
	 * @param central the {@code central} configuration
	 * @throws CentralConfigurationException when the configuration is refused
	 */
	public static void checkConfiguration(final CentralConfig central) {
		if (
			isConfigured(central) &&
				(central.opamp().getHeaders().get("Authorization") != null ||
					central.tunnel().getHeaders().get("Authorization") != null)
		) {
			throw new CentralConfigurationException(
				"This agent is enrolled into MetricsHub Central and authenticates with its own identity: remove the static " +
					"Authorization header (central.headers, central.opamp.headers or central.tunnel.headers)."
			);
		}
	}

	/**
	 * What of the agent's authentication a channel reconnects for: the issuer and Central's certificate.
	 *
	 * @param central the {@code central} configuration
	 * @return the values to compare, {@code null} when the agent does not authenticate with an enrolled identity
	 */
	public static List<String> authState(final CentralConfig central) {
		if (central == null || central.getIssuerUrl() == null) {
			return null;
		}
		return Arrays.asList(central.getIssuerUrl(), central.getCertificateFile());
	}

	/**
	 * @param central the {@code central} configuration
	 * @return whether the agent sends its metrics to Central itself: it is enrolled and
	 *         {@code central.metrics.enabled} is not {@code false}
	 */
	public static boolean exportsMetrics(final CentralConfig central) {
		return isConfigured(central) && central.metrics().isEnabled();
	}

	/**
	 * @param central the {@code central} configuration
	 * @return whether the agent authenticates with its enrolled identity: Central is enabled and
	 *         {@code security/bootstrap.json} gave its issuer ({@link CentralBootstrap})
	 */
	public static boolean isConfigured(final CentralConfig central) {
		return central != null && central.isEnabled() && central.getIssuerUrl() != null;
	}

	/**
	 * The worker: the first token of the enrolled agent.
	 */
	private void run() {
		try {
			firstToken();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	/**
	 * Obtains the first token, which deletes the recovery proof, retrying with the token provider's own backoff
	 * until Central answers or refuses the credential, and until the proof is gone.
	 */
	private void firstToken() throws InterruptedException {
		retrySchedule.reset();
		while (configured) {
			try {
				currentToken();
				if (recoveryCleared) {
					firstTokenDone = true;
					return;
				}
				// The deletion failed: retried with the next token
				pause("The enrollment recovery proof is not deleted yet", "the KeyStore could not be written");
			} catch (CentralTokenProvider.InvalidClientException e) {
				// Logged by the provider, recorded by currentToken(): the agent is revoked, nothing is retried
				beforeWorkerEnds.run();
				return;
			} catch (IOException e) {
				// The provider schedules its next attempt itself and names its failures without quoting an answer
				pause("The agent has no token from MetricsHub Central yet", e.getMessage());
			}
		}
	}

	/**
	 * Forgets the calling worker, under the lock its decision to end was taken with: a reload that follows starts a
	 * new one when its settings need it, instead of counting on a worker that is ending.
	 */
	private synchronized void detachWorker() {
		if (worker == Thread.currentThread()) {
			stopping = worker;
			worker = null;
		}
	}

	private void pause(final String step, final String failure) throws InterruptedException {
		final Duration delay = retrySchedule.nextDelayAfterFailure(null);
		log.warn("{}: {}. Next attempt in {}.", step, failure, delay);
		beforePause.accept(delay);
		final long until = System.nanoTime() + delay.toNanos();
		synchronized (backoff) {
			long left;
			while (!settingsChanged && (left = until - System.nanoTime()) > 0) {
				TimeUnit.NANOSECONDS.timedWait(backoff, left);
			}
			if (settingsChanged) {
				// A new issuer owes nothing to the former one's backoff
				settingsChanged = false;
				retrySchedule.reset();
			}
		}
	}

	private static void wipe(final byte[] secret) {
		if (secret != null) {
			Arrays.fill(secret, (byte) 0);
		}
	}

	private static void wipe(final char[] secret) {
		if (secret != null) {
			Arrays.fill(secret, '\0');
		}
	}
}
