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
import java.net.http.HttpClient;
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
import org.metricshub.agent.config.CentralAuthConfig;
import org.metricshub.agent.config.CentralConfig;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.fleet.AgentCredentialStore.LocalIdentity;
import org.metricshub.agent.fleet.AgentCredentialStore.Status;
import org.metricshub.opamp.client.retry.RetrySchedule;

/**
 * Enrolls the agent into Central once, at its first start, when {@code central.auth} is configured or the installer
 * wrote {@code security/metricshub-enrollment.json} ({@link CentralBootstrap}), before any OpAMP or tunnel connection
 * (spec 02 §8, §9.1). One per process: it survives the restarts of the agent context.
 * <p>
 * With no local identity, it records a new attempt (an {@code attempt_id} and a {@code recovery_secret}) in the
 * {@link AgentCredentialStore} first, then calls {@code POST /v1/agents/enroll} with the enrollment key. With an
 * attempt already recorded (an answer lost, a crash between two writes), it recovers the same attempt with its
 * recovery proof, and enrolls again under the same {@code attempt_id} when Central has nothing to recover: never a
 * second identity. A refusal of the key or the attempt stops it until the key changes; a network error, a
 * {@code 429} or a {@code 5xx} is retried with an exponential backoff, {@code Retry-After} honoured.
 * </p>
 * <p>
 * Central's answer carries a {@code bootstrap}: its issuer, which must be the one the agent enrolled with, and the
 * channels' endpoints. The agent writes it to {@code security/bootstrap.json} before it stores the identity, deletes
 * {@code security/metricshub-enrollment.json} once enrolled, and asks for one restart of the agent context, which
 * connects the channels to these endpoints.
 * </p>
 * <p>
 * Once enrolled, it owns the process's {@link CentralTokenProvider}: no token is requested before, and the recovery
 * proof leaves the KeyStore after the first token (retried after the next one when that deletion fails). A key in
 * {@code central.auth} is never removed from {@code metricshub.yaml}, which the agent never rewrites.
 * </p>
 * <p>
 * Neither the key, the recovery proof, the client secret nor a request or answer body is ever logged.
 * </p>
 */
@Slf4j
public class EnrollmentCoordinator {

	private static final Duration MAX_RETRY_AFTER = Duration.ofHours(1);
	private static final String NOT_COMPLETED = "The enrollment into MetricsHub Central did not complete";

	private static EnrollmentCoordinator global;

	/**
	 * What one enrollment runs with. Its {@code toString()} never shows the key.
	 *
	 * @param issuerUrl       Central's issuer URL
	 * @param enrollmentKey   the enrollment key, or {@code null}
	 * @param certificateFile the PEM file that verifies Central, or {@code null}
	 * @param description     what the agent declares about its host
	 */
	record Settings(String issuerUrl, String enrollmentKey, String certificateFile, Map<String, String> description) {
		@Override
		public String toString() {
			return "Settings[issuerUrl=" + issuerUrl + "]";
		}
	}

	private final Supplier<AgentCredentialStore> storeFactory;
	private AgentCredentialStore store;
	private final AgentStatus status;
	private final RetrySchedule retrySchedule;

	private volatile boolean ready;
	/**
	 * Whether the configuration still asks for the enrollment: an answer is never stored once a reload removed
	 * {@code central.auth}.
	 */
	private volatile boolean enrollmentWanted;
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
	private Settings stoppedWith;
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
	/** Requests the restart of the agent context that applies a bootstrap written in this process. */
	private Runnable bootstrapRestart;
	/** Whether a bootstrap was written before {@link #bootstrapRestart} was set. */
	private boolean bootstrapPending;
	/** Keeps the token file renewed, and a failed write retried, whatever the channels do. */
	private ScheduledExecutorService tokenFileRefresher;
	/** How often the refresher asks for the token (tests shorten it). */
	Duration tokenFileRefresh = Duration.ofSeconds(30);

	/**
	 * Creates a coordinator (tests).
	 *
	 * @param storeFactory creates the credential store, the first time an enrollment is configured
	 * @param baseBackoff the first delay of the backoff
	 * @param random      the jitter's random source
	 * @param status      the agent status file
	 */
	EnrollmentCoordinator(
		final Supplier<AgentCredentialStore> storeFactory,
		final Duration baseBackoff,
		final Random random,
		final AgentStatus status
	) {
		this.storeFactory = storeFactory;
		this.retrySchedule = new RetrySchedule(baseBackoff, AgentEnrollment.MAX_BACKOFF, random);
		this.status = status;
	}

	/**
	 * @return the coordinator of this process, on the MetricsHub {@code security} directory
	 */
	public static synchronized EnrollmentCoordinator global() {
		if (global == null) {
			global = new EnrollmentCoordinator(
				AgentCredentialStore::standard,
				Duration.ofSeconds(1),
				new Random(),
				AgentStatus.global()
			);
		}
		return global;
	}

	/**
	 * Sets what restarts the agent context once the enrollment wrote {@code security/bootstrap.json} in this process:
	 * the context was built without the channels' endpoints. Run at once when it was written already.
	 *
	 * @param restart requests the restart, without waiting for it
	 */
	public void whenBootstrapWritten(final Runnable restart) {
		final boolean pending;
		synchronized (this) {
			bootstrapRestart = restart;
			pending = bootstrapPending;
			bootstrapPending = false;
		}
		if (pending) {
			requestRestart(restart);
		}
	}

	private void requestRestart(final Runnable restart) {
		log.info("The agent is enrolled: restarting the agent context to apply {}.", store.bootstrapFile());
		try {
			restart.run();
		} catch (RuntimeException e) {
			log.warn(
				"Cannot restart the agent context: {}. Restart the agent to connect to MetricsHub Central.",
				e.getMessage()
			);
		}
	}

	/**
	 * Says whether the channels toward Central may open, and starts the enrollment in the background when it is
	 * needed and not running. Without {@code central.auth}, or with Central disabled, nothing is needed: the agent
	 * behaves as before.
	 *
	 * @param agentContext the current agent context
	 * @return {@code true} when no enrollment is configured or the agent is enrolled
	 */
	public boolean ready(final AgentContext agentContext) {
		final CentralConfig central = agentContext.getAgentConfig().getCentral();
		if (!isConfigured(central)) {
			// Stops an enrollment that a reload no longer asks for
			return ready(central, Map.of());
		}
		final Map<String, String> description = AgentEnrollment.description(agentContext.getAgentInfo());
		return ready(central, description);
	}

	/**
	 * {@link #ready(AgentContext)} with the description already built.
	 *
	 * @param central     the {@code central} configuration
	 * @param description what the agent declares about its host
	 * @return {@code true} when no enrollment is configured or the agent is enrolled
	 */
	synchronized boolean ready(final CentralConfig central, final Map<String, String> description) {
		if (!isConfigured(central)) {
			enrollmentWanted = false;
			status.disabled();
			// Not renewed meanwhile: when central.auth comes back, a collector launch waits for a token written then
			writtenToken = null;
			// The enrollment, or the first token after it
			if (worker != null && worker.isAlive()) {
				log.info("central.auth is no longer configured: the enrollment into MetricsHub Central stops.");
				worker.interrupt();
				// Forgotten at once: if central.auth comes back while it is still ending, a new worker starts
				stopping = worker;
				worker = null;
			}
			return true;
		}
		enrollmentWanted = true;
		final CentralAuthConfig auth = central.getAuth();
		final Settings latest = new Settings(
			auth.getIssuerUrl(),
			auth.getEnrollmentKey(),
			central.getCertificateFile(),
			Map.copyOf(description)
		);
		final Settings previous = settings;
		final boolean issuerMoved = previous != null &&
			(!Objects.equals(latest.issuerUrl(), previous.issuerUrl()) ||
				!Objects.equals(latest.certificateFile(), previous.certificateFile()));
		// Before the transitions below: the first one written already says what this configuration does, never a
		// refusal or a revocation of other settings
		status.activate(auth.getIssuerUrl(), description.get("agent_version"), ready ? issuerMoved : !refusedAgain(latest));
		if (store == null) {
			store = storeFactory.get();
		}
		applyTokenFileRule(central);
		// Published before the worker is woken: it reads the new settings when it goes on
		settings = latest;
		if (
			worker != null &&
				worker.isAlive() &&
				previous != null &&
				(!Objects.equals(previous.issuerUrl(), latest.issuerUrl()) ||
					!Objects.equals(previous.enrollmentKey(), latest.enrollmentKey()) ||
					!Objects.equals(previous.certificateFile(), latest.certificateFile()))
		) {
			// Wakes the worker (enrolling, or waiting for the first token) from a backoff the former issuer, key or
			// certificate earned: the new ones are used at once
			synchronized (backoff) {
				settingsChanged = true;
				backoff.notifyAll();
			}
		}
		if (ready) {
			if (issuerMoved) {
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
				// Stopped by a reload that removed central.auth before the first token: resumed now it is back
				startWorker();
			}
			return true;
		}
		if (worker == null) {
			// A restart of an enrolled agent opens its channels at once, without waiting for the worker
			try {
				final LocalIdentity identity = store.read();
				wipe(identity.secret());
				wipe(identity.recoverySecret());
				if (identity.status() == Status.READY) {
					agentUid = identity.agentUid();
					ready = true;
					status.enrolled(agentUid);
					// Still started, for the first token: a recovery proof left by a crash goes after it
					startWorker();
					return true;
				}
			} catch (IOException e) {
				log.debug("Cannot read the agent identity yet: {}", e.getMessage());
			}
			if (refusedAgain(latest)) {
				// Stopped by a refusal of these very settings: only new ones ask again
				return false;
			}
		} else if (worker.isAlive()) {
			if (readyAgentUid() != null) {
				// Another process sharing the security directory completed the identity: the worker's next pass sees it
				// at once, not after its backoff
				synchronized (backoff) {
					settingsChanged = true;
					backoff.notifyAll();
				}
			}
			return false;
		} else if (refusedAgain(latest)) {
			// Stopped by a refusal that only a new configuration (a new key) can change, unless another process sharing
			// the security directory completed the identity meanwhile
			final String storedUid = readyAgentUid();
			if (storedUid != null) {
				agentUid = storedUid;
				ready = true;
				status.enrolled(agentUid);
				// As at a restart: the first token, and the recovery proof after it
				startWorker();
				return true;
			}
			return false;
		}
		status.enrolling("", "");
		startWorker();
		return false;
	}

	/**
	 * Writes the token file only when the agent does not send its metrics to Central itself: a file left by a
	 * configuration that wanted it is deleted, and a collector launch waiting for it is dropped (the collector of this
	 * configuration launches at once).
	 *
	 * @param central the {@code central} configuration, with {@code central.auth}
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
		// A refusal is final for the settings it answered only until another enrollment ran: they are asked again then
		stoppedWith = null;
		synchronized (backoff) {
			// A wake-up meant for a former worker never cuts this one's first backoff
			settingsChanged = false;
		}
		worker = new Thread(this::run, "metricshub-central-enrollment");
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
				status.revoked(e.getMessage());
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
		if (token.equals(writtenToken) || !enrollmentWanted || !tokenFileWanted || !provider.isCurrent(token)) {
			// A token request that ends after central.auth was removed writes nothing: a later launch waits for a token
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
		if (!enrollmentWanted || !tokenFileWanted || !ready) {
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
				current.certificateFile(),
				status
			);
			status.tokenProvider(tokenProvider);
		}
		return tokenProvider;
	}

	/**
	 * @return the agent uid of the complete identity the shared store holds, which another process may have written, or
	 *         {@code null}
	 */
	private String readyAgentUid() {
		try {
			final LocalIdentity identity = store.read();
			wipe(identity.secret());
			wipe(identity.recoverySecret());
			return identity.status() == Status.READY ? identity.agentUid() : null;
		} catch (IOException e) {
			log.debug("Cannot read the agent identity: {}", e.getMessage());
			return null;
		}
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
			central.getAuth() != null &&
			Objects.equals(current.issuerUrl(), central.getAuth().getIssuerUrl()) &&
			Objects.equals(current.certificateFile(), central.getCertificateFile()));
	}

	/**
	 * Refuses a {@code central.auth} the agent cannot run with, naming the key to fix. Called when the agent context
	 * is built, so a wrong configuration refuses the startup.
	 *
	 * @param central the {@code central} configuration
	 * @param store   the credential store, created only when {@code central.auth} is configured
	 * @throws IOException              when the local identity cannot be read
	 * @throws CentralConfigurationException when the configuration is refused
	 */
	public static void checkConfiguration(final CentralConfig central, final Supplier<AgentCredentialStore> store)
		throws IOException {
		if (!isConfigured(central)) {
			return;
		}
		final CentralAuthConfig auth = central.getAuth();
		final String issuerUrl = auth.getIssuerUrl();
		if (issuerUrl == null || issuerUrl.isBlank()) {
			throw new CentralConfigurationException(
				AgentStatus.INVALID_CONFIGURATION,
				"central.auth.issuerUrl is required when central.auth is configured."
			);
		}
		CentralBootstrap.checkIssuer(issuerUrl, "central.auth.issuerUrl");
		if (
			central.opamp().getHeaders().get("Authorization") != null ||
				central.tunnel().getHeaders().get("Authorization") != null
		) {
			throw new CentralConfigurationException(
				AgentStatus.INVALID_CONFIGURATION,
				"The enrollment (central.auth, or security/metricshub-enrollment.json) and a static Authorization header " +
					"(central.headers, central.opamp.headers or central.tunnel.headers) cannot both be configured: remove the " +
					"Authorization header."
			);
		}
		final LocalIdentity identity = store.get().read();
		wipe(identity.secret());
		wipe(identity.recoverySecret());
		if (identity.status() == Status.INCOMPLETE && identity.attemptId() == null) {
			throw new CentralConfigurationException(
				AgentStatus.IDENTITY_INCOMPLETE,
				"The agent identity in " +
					store.get().uidFile().getParent() +
					" is incomplete and no enrollment attempt can be resumed: delete the agent identity from that directory, " +
					"then: " +
					AgentEnrollment.NEW_COMMAND
			);
		}
		final String key = auth.getEnrollmentKey();
		// Only a key the agent may still send: once enrolled, it is ignored, whatever it holds
		if (identity.status() != Status.READY && key != null && !key.isBlank() && !key.trim().matches("[!-~]+")) {
			// Never quoted: it is a secret
			throw new CentralConfigurationException(
				AgentStatus.INVALID_CONFIGURATION,
				"central.auth.enrollmentKey is not a valid key: it may only hold printable characters, without spaces. " +
					AgentEnrollment.NEW_COMMAND
			);
		}
		if (identity.status() == Status.ABSENT && (key == null || key.isBlank())) {
			throw new CentralConfigurationException(
				AgentStatus.NO_ENROLLMENT_KEY,
				"central.auth.enrollmentKey is required: this agent is not enrolled into Central yet. " +
					AgentEnrollment.NEW_COMMAND
			);
		}
	}

	/**
	 * What of {@code central.auth} a channel reconnects for: the issuer and Central's certificate, and, until the agent
	 * is enrolled, the enrollment key too, so a new key reaches the enrollment whatever the channels. Once enrolled,
	 * the key is ignored: replacing or removing it reconnects nothing.
	 *
	 * @param central  the {@code central} configuration
	 * @param enrolled whether the agent is enrolled
	 * @return the values to compare, {@code null} without {@code central.auth}
	 */
	public static List<String> authState(final CentralConfig central, final boolean enrolled) {
		if (central == null || central.getAuth() == null) {
			return null;
		}
		final CentralAuthConfig auth = central.getAuth();
		return Arrays.asList(auth.getIssuerUrl(), central.getCertificateFile(), enrolled ? null : auth.getEnrollmentKey());
	}

	/**
	 * @param latest the settings now configured
	 * @return whether Central refused the enrollment with the same issuer and key: only a new key, or another issuer,
	 *         asks again
	 */
	private boolean refusedAgain(final Settings latest) {
		return (stoppedWith != null &&
			Objects.equals(latest.issuerUrl(), stoppedWith.issuerUrl()) &&
			Objects.equals(latest.enrollmentKey(), stoppedWith.enrollmentKey()) &&
			Objects.equals(latest.certificateFile(), stoppedWith.certificateFile()));
	}

	/**
	 * @param central the {@code central} configuration
	 * @return whether the agent sends its metrics to Central itself: {@code central.auth} is configured and
	 *         {@code central.metrics.enabled} is not {@code false}
	 */
	public static boolean exportsMetrics(final CentralConfig central) {
		return isConfigured(central) && central.metrics().isEnabled();
	}

	/**
	 * @param central the {@code central} configuration
	 * @return whether it asks the agent to authenticate with its enrolled identity ({@code central.auth})
	 */
	public static boolean isConfigured(final CentralConfig central) {
		return central != null && central.isEnabled() && central.getAuth() != null;
	}

	/**
	 * Runs the enrollment until it is done or refused, waiting the backoff after each failure.
	 */
	private void run() {
		try {
			while (true) {
				final Settings current = settings;
				try (HttpClient httpClient = CentralTokenProvider.httpClient(current.certificateFile())) {
					final String agentUid = enrollment(current).enroll(httpClient);
					this.agentUid = agentUid;
					ready = true;
					status.enrolled(agentUid);
					log.info("The agent is enrolled into MetricsHub Central as {}.", agentUid);
					firstToken();
					return;
				} catch (AgentEnrollment.RefusedException e) {
					if (stopUnlessReplaced(current, e)) {
						beforeWorkerEnds.run();
						return;
					}
				} catch (AgentEnrollment.RetryableException e) {
					retry(e.reason, e.getMessage(), e.floor);
				} catch (IOException e) {
					// The store's failures and the certificate file's, which quote no answer
					retry(AgentStatus.LOCAL_ERROR, e.getMessage(), null);
				} catch (RuntimeException e) {
					retry(AgentStatus.LOCAL_ERROR, e.getClass().getSimpleName(), null);
				}
			}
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
		while (enrollmentWanted) {
			try {
				currentToken();
				if (recoveryCleared) {
					firstTokenDone = true;
					return;
				}
				// The deletion failed: retried with the next token
				pause("The enrollment recovery proof is not deleted yet", "the KeyStore could not be written", null);
			} catch (CentralTokenProvider.InvalidClientException e) {
				// Logged by the provider, recorded by currentToken(): the agent is revoked, nothing is retried
				beforeWorkerEnds.run();
				return;
			} catch (IOException e) {
				// The provider schedules its next attempt itself and names its failures without quoting an answer
				pause("The agent has no token from MetricsHub Central yet", e.getMessage(), null);
			}
		}
	}

	/**
	 * @param current settings a pass ran with
	 * @return whether the issuer, the key and the certificate are still the configured ones
	 */
	private synchronized boolean isCurrent(final Settings current) {
		return (Objects.equals(current.issuerUrl(), settings.issuerUrl()) &&
			Objects.equals(current.enrollmentKey(), settings.enrollmentKey()) &&
			Objects.equals(current.certificateFile(), settings.certificateFile()));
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

	/**
	 * Stops the worker after a refusal, or a lack of key, that answered the settings still configured. When a reload
	 * replaced the issuer, the key or the certificate meanwhile, the worker goes on at once with the new ones instead,
	 * that reload's wake-up used up: it must not cut the backoff the new ones may earn.
	 *
	 * @param current the settings the stopped pass ran with
	 * @param refusal the refusal
	 * @return whether the worker stops
	 */
	private boolean stopUnlessReplaced(final Settings current, final AgentEnrollment.RefusedException refusal) {
		synchronized (this) {
			if (isCurrent(current)) {
				stoppedWith = current;
				// Under the lock a reload starts a new worker with: never written over the enrolling it writes
				status.refused(refusal.reason, refusal.getMessage());
				detachWorker();
				return true;
			}
		}
		synchronized (backoff) {
			settingsChanged = false;
		}
		// The new settings owe nothing to the failures of the former ones
		retrySchedule.reset();
		return false;
	}

	/**
	 * Records a retried failure of the enrollment, then waits the backoff.
	 */
	private void retry(final String reason, final String failure, final Duration floor) throws InterruptedException {
		status.enrolling(reason, NOT_COMPLETED + ": " + failure + ".");
		pause(NOT_COMPLETED, failure, floor);
	}

	private void pause(final String step, final String failure, final Duration floor) throws InterruptedException {
		// A server's Retry-After is bounded: any value, however large, must stay a delay the worker can wait
		final Duration bounded = floor == null || floor.compareTo(MAX_RETRY_AFTER) <= 0 ? floor : MAX_RETRY_AFTER;
		final Duration delay = retrySchedule.nextDelayAfterFailure(bounded);
		log.warn("{}: {}. Next attempt in {}.", step, failure, delay);
		beforePause.accept(delay);
		final long until = System.nanoTime() + delay.toNanos();
		synchronized (backoff) {
			long left;
			while (!settingsChanged && (left = until - System.nanoTime()) > 0) {
				TimeUnit.NANOSECONDS.timedWait(backoff, left);
			}
			if (settingsChanged) {
				// A new issuer or key owes nothing to the former one's backoff
				settingsChanged = false;
				retrySchedule.reset();
			}
		}
	}

	/**
	 * @param current the settings of a pass
	 * @return the pass, whose answer is stored under the lock {@link #ready} changes the settings with, and only while
	 *         they still ask for it
	 */
	private AgentEnrollment enrollment(final Settings current) {
		return new AgentEnrollment(store, current.issuerUrl(), current.enrollmentKey(), current.description()) {
			@Override
			void beforeEnrollAgain() throws IOException {
				if (!isCurrent(current)) {
					// A reload replaced the issuer, key or certificate during the recovery: neither the key nor the proof goes to
					// the configuration the operator left; the attempt is resumed with the new one
					throw new AgentEnrollment.RetryableException(
						AgentStatus.LOCAL_ERROR,
						"central.auth changed during the recovery",
						null
					);
				}
			}

			@Override
			void commit(final String enrolledUid, final AgentCredentialStore.LockedAction<Void> writes) throws IOException,
				InterruptedException {
				final Runnable restart;
				// Under the lock ready() takes to change the settings, so no reload falls between the check and the write
				synchronized (EnrollmentCoordinator.this) {
					if (!enrollmentWanted) {
						throw new InterruptedException("central.auth is no longer configured");
					}
					if (
						!current.issuerUrl().equals(settings.issuerUrl()) ||
							!Objects.equals(current.certificateFile(), settings.certificateFile())
					) {
						// The configuration moved to another issuer, or trusts another certificate, meanwhile: never keep an
						// identity of the server it left; the same attempt is resumed there
						throw new AgentEnrollment.RetryableException(
							AgentStatus.LOCAL_ERROR,
							"central.auth.issuerUrl or central.certificateFile changed during the enrollment",
							null
						);
					}
					writes.run();
					// Published under the same lock: a reload cannot fall between the write and the readiness, and a channel
					// never sees the readiness without the uid
					agentUid = enrolledUid;
					ready = true;
					restart = bootstrapRestart;
					bootstrapPending = restart == null;
				}
				// Whatever the settings came from: the key is void once enrolled
				if (CentralBootstrap.delete(store.enrollmentFile())) {
					log.info("Deleted {}: the agent is enrolled.", store.enrollmentFile());
				}
				if (restart != null) {
					requestRestart(restart);
				}
			}
		};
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
