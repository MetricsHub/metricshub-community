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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.agent.security.PasswordEncrypt;

/**
 * The agent's local status file, {@value AgentCredentialStore#STATUS_FILENAME} in the security directory: what the
 * installers ({@code install.sh}, {@code install.ps1}) poll to end the install command with a verdict, and what an
 * operator reads to know where the agent stands with MetricsHub Central. It holds no secret.
 * <p>
 * One flat JSON object, compact, its values strings or integers, {@code message} last, so {@code sed} reads it:
 * </p>
 *
 * <pre>
 * {"state":"connected","reason":"","opamp":"connected","tunnel":"connected","agent_uid":"&lt;uid&gt;",
 *  "issuer_url":"https://&lt;issuer&gt;","agent_version":"&lt;version&gt;","pid":1234,"started_at":1764579600,
 *  "updated_at":1764579641,"message":""}
 * </pre>
 *
 * <h2>States ({@code state})</h2>
 * <ul>
 * <li>{@value #ENROLLING}: not enrolled yet, the enrollment runs; a failure it retries is its {@code reason};</li>
 * <li>{@value #ENROLLED}: enrolled, the channels not all connected;</li>
 * <li>{@value #CONNECTED}: enrolled, at least one channel connected and the others connected, disabled or without
 * an endpoint;</li>
 * <li>{@value #REFUSED}: the enrollment stopped on a refusal of the current settings, until they change;</li>
 * <li>{@value #REVOKED}: Central refused the agent's credential: nothing is retried, both channels
 * {@value #STOPPED};</li>
 * <li>{@value #DISABLED}: Central turned off in the configuration, the identity kept;</li>
 * <li>{@value #STARTUP_FAILED}: the agent did not start.</li>
 * </ul>
 * <h2>Channels ({@code opamp}, {@code tunnel})</h2>
 * {@value #WAITING} (not enrolled yet), {@value #CONNECTING}, {@value #CHANNEL_CONNECTED}, {@value #CHANNEL_DISABLED},
 * {@value #NO_ENDPOINT}, {@value #STOPPED} (revoked).
 * <h2>Reason codes ({@code reason}, {@code ""} when none)</h2>
 * <ul>
 * <li>{@value #REFUSED}: Central's refusal code ({@code invalid_request}, {@code enrollment_not_authorized},
 * {@code enrollment_expired}, {@code enrollment_limit_reached}, {@code idempotency_conflict},
 * {@code attempt_closed}, {@code recovery_not_authorized}, {@code too_many_requests}, {@code unavailable}, else
 * {@code unknown}), {@value #BOOTSTRAP_ISSUER_MISMATCH}, {@value #INVALID_BOOTSTRAP}, {@value #NO_ENROLLMENT_KEY},
 * {@value #IDENTITY_INCOMPLETE};</li>
 * <li>{@value #ENROLLING}, retried: {@value #CENTRAL_UNREACHABLE}, {@value #CENTRAL_UNAVAILABLE},
 * {@value #UNEXPECTED_ANSWER}, {@value #LOCAL_ERROR};</li>
 * <li>{@value #ENROLLED}: {@value #WORKSPACE_SUSPENDED} (retried), {@value #SUPERSEDED} (the same uid registered its
 * tunnel elsewhere);</li>
 * <li>{@value #REVOKED}: {@value #INVALID_CLIENT};</li>
 * <li>{@value #STARTUP_FAILED}: {@value #INVALID_CONFIGURATION}, {@value #NO_ENROLLMENT_KEY},
 * {@value #IDENTITY_INCOMPLETE}, else {@value #STARTUP_FAILED}.</li>
 * </ul>
 * <p>
 * Written only while Central is active ({@code central.enabled} with {@code central.auth}), plus
 * {@value #DISABLED} and {@value #STARTUP_FAILED} where the file, or the installer's enrollment file, exists already:
 * a standalone agent never creates it. Written at each transition, when its content (but {@code updated_at})
 * changes, on a thread of its own: no channel callback waits for the disk. A failed write is retried until the latest
 * content lands. The file is replaced atomically and restricted like the other files of the security directory.
 * </p>
 */
@Slf4j
public final class AgentStatus {

	/** State: the enrollment runs. */
	public static final String ENROLLING = "enrolling";
	/** State: enrolled, the channels not all connected. */
	public static final String ENROLLED = "enrolled";
	/** State: enrolled and connected. */
	public static final String CONNECTED = "connected";
	/** State: the enrollment stopped on a refusal. */
	public static final String REFUSED = "refused";
	/** State: the agent's credential was refused. */
	public static final String REVOKED = "revoked";
	/** State: Central is turned off. */
	public static final String DISABLED = "disabled";
	/** State, and reason: the agent did not start. */
	public static final String STARTUP_FAILED = "startup_failed";

	/** Channel: waits for the enrollment. */
	public static final String WAITING = "waiting";
	/** Channel: started, not connected. */
	public static final String CONNECTING = "connecting";
	/** Channel: connected. */
	public static final String CHANNEL_CONNECTED = "connected";
	/** Channel: turned off in the configuration. */
	public static final String CHANNEL_DISABLED = "disabled";
	/** Channel: enabled, without an endpoint. */
	public static final String NO_ENDPOINT = "no_endpoint";
	/** Channel: stopped, the agent revoked. */
	public static final String STOPPED = "stopped";

	/** Reason: not enrolled, and no enrollment key. */
	public static final String NO_ENROLLMENT_KEY = "no_enrollment_key";
	/** Reason: an incomplete identity with no attempt to resume. */
	public static final String IDENTITY_INCOMPLETE = "identity_incomplete";
	/** Reason: a Central setting, or a file of the security directory, is refused. */
	public static final String INVALID_CONFIGURATION = "invalid_configuration";
	/** Reason: Central's answer names another issuer than the one the agent enrolled with. */
	public static final String BOOTSTRAP_ISSUER_MISMATCH = "bootstrap_issuer_mismatch";
	/** Reason: Central's answer has no valid bootstrap. */
	public static final String INVALID_BOOTSTRAP = "invalid_bootstrap";
	/** Reason: Central cannot be reached. */
	public static final String CENTRAL_UNREACHABLE = "central_unreachable";
	/** Reason: Central answered {@code 429} or {@code 5xx}. */
	public static final String CENTRAL_UNAVAILABLE = "central_unavailable";
	/** Reason: an answer the agent cannot accept. */
	public static final String UNEXPECTED_ANSWER = "unexpected_answer";
	/** Reason: a local failure (the security directory, the certificate file, settings changed meanwhile). */
	public static final String LOCAL_ERROR = "local_error";
	/** Reason: the agent was revoked or deleted. */
	public static final String INVALID_CLIENT = "invalid_client";
	/** Reason: the agent's workspace is suspended. */
	public static final String WORKSPACE_SUSPENDED = "workspace_suspended";
	/** Reason: the same uid registered its tunnel elsewhere, a cloned identity. */
	public static final String SUPERSEDED = "superseded";

	/**
	 * A channel toward Central.
	 */
	public enum Channel {
		/** OpAMP. */
		OPAMP,
		/** The tunnel. */
		TUNNEL
	}

	private static final ObjectMapper JSON = new ObjectMapper();

	private final Supplier<AgentCredentialStore> storeFactory;
	private final long pid = ProcessHandle.current().pid();
	private final long startedAt = epochSeconds();
	/** Between two attempts of a failed write (tests shorten it). */
	Duration retry = Duration.ofSeconds(5);

	/** Guards the snapshot below. */
	private final Object lock = new Object();
	/** Serializes the writes, which render the latest snapshot: an older one never lands after it. */
	private final Object writeLock = new Object();
	private AgentCredentialStore store;
	private ScheduledExecutorService writer;
	/** Whether the file is written: Central active, or the conditions of {@link #disabled()}. */
	private boolean writing;
	/** {@link #ENROLLING}, {@link #ENROLLED}, {@link #REFUSED}, {@link #REVOKED}, {@link #DISABLED} or {@link #STARTUP_FAILED}. */
	private String phase = ENROLLING;
	private String reason = "";
	private String message = "";
	private String opamp = WAITING;
	private String tunnel = WAITING;
	private String agentUid = "";
	private String issuerUrl = "";
	private String agentVersion = "";
	private long updatedAt;
	/** The content last asked to be written, {@code updated_at} left out. */
	private Map<String, Object> asked;
	/** Counts the changes, so a write knows whether a newer one came meanwhile. */
	private long changes;
	private boolean scheduled;
	private boolean failing;

	/**
	 * @param storeFactory the store of the security directory, opened at the first write or check
	 */
	public AgentStatus(final Supplier<AgentCredentialStore> storeFactory) {
		this.storeFactory = storeFactory;
	}

	/**
	 * @return the status of the MetricsHub {@code security} directory, which locating creates nothing
	 */
	static AgentStatus standard() {
		return new AgentStatus(
			() -> new AgentCredentialStore(PasswordEncrypt.getKeyStoreFile(false).toPath().toAbsolutePath().getParent())
		);
	}

	/**
	 * The enrollment runs (a new worker, new settings): the file is written from now on.
	 *
	 * @param issuer  the issuer the agent enrolls with
	 * @param version the agent version
	 */
	void enrolling(final String issuer, final String version) {
		synchronized (lock) {
			if (STARTUP_FAILED.equals(phase)) {
				return;
			}
			writing = true;
			identify(issuer, version, null);
			set(ENROLLING, "", "");
		}
	}

	/**
	 * The enrollment failed and is retried.
	 *
	 * @param code    the reason code
	 * @param logged  what the agent logged, never a secret
	 */
	void retrying(final String code, final String logged) {
		synchronized (lock) {
			if (ENROLLING.equals(phase)) {
				set(ENROLLING, code, logged);
			}
		}
	}

	/**
	 * The enrollment stopped on a refusal of the current settings.
	 *
	 * @param code   the reason code
	 * @param logged what the agent logged, never a secret
	 */
	void refused(final String code, final String logged) {
		synchronized (lock) {
			if (writing && !STARTUP_FAILED.equals(phase)) {
				set(REFUSED, code, logged);
			}
		}
	}

	/**
	 * The agent is enrolled: at the enrollment, at the restart of an enrolled agent, or after a reload. Leaves a
	 * revoked agent revoked, and an enrolled one's reason as it is.
	 *
	 * @param issuer  the issuer the agent authenticates with
	 * @param version the agent version, {@code null} to keep it
	 * @param uid     the agent uid
	 */
	void enrolled(final String issuer, final String version, final String uid) {
		synchronized (lock) {
			if (STARTUP_FAILED.equals(phase)) {
				return;
			}
			writing = true;
			identify(issuer, version, uid);
			if (REVOKED.equals(phase) || ENROLLED.equals(phase)) {
				changed();
			} else {
				set(ENROLLED, "", "");
			}
		}
	}

	/**
	 * Central refused the agent's credential: terminal.
	 */
	void revoked() {
		synchronized (lock) {
			if (writing && !STARTUP_FAILED.equals(phase)) {
				set(
					REVOKED,
					INVALID_CLIENT,
					"Central refused the credential of the agent (invalid_client): it was revoked or deleted."
				);
			}
		}
	}

	/**
	 * Central refused a token: the agent's workspace is suspended, retried.
	 */
	void suspended() {
		synchronized (lock) {
			if (ENROLLED.equals(phase)) {
				set(ENROLLED, WORKSPACE_SUSPENDED, "Central refused a token: the workspace of the agent is suspended.");
			}
		}
	}

	/**
	 * Central handed out a token: a suspension is over, and a credential refused by a former issuer is accepted by
	 * the current one.
	 */
	void tokenAccepted() {
		synchronized (lock) {
			if (REVOKED.equals(phase) || (ENROLLED.equals(phase) && WORKSPACE_SUSPENDED.equals(reason))) {
				set(ENROLLED, "", "");
			}
		}
	}

	/**
	 * Central is turned off: written only where this process wrote the file, or a former one did, the identity kept.
	 */
	void disabled() {
		synchronized (lock) {
			if (STARTUP_FAILED.equals(phase) || DISABLED.equals(phase)) {
				return;
			}
			if (!writing) {
				if (!Files.exists(store().statusFile())) {
					return;
				}
				readPrevious();
				writing = true;
			}
			set(DISABLED, "", "");
		}
	}

	/**
	 * Records a channel's state. Never waits for the disk: OpAMP and tunnel callbacks call it.
	 *
	 * @param channel the channel
	 * @param value   {@link #WAITING}, {@link #CONNECTING}, {@link #CHANNEL_CONNECTED}, {@link #CHANNEL_DISABLED} or
	 *                {@link #NO_ENDPOINT}
	 */
	public void channel(final Channel channel, final String value) {
		synchronized (lock) {
			if (channel == Channel.OPAMP) {
				opamp = value;
			} else {
				tunnel = value;
				if (CHANNEL_CONNECTED.equals(value) && SUPERSEDED.equals(reason)) {
					reason = "";
					message = "";
				}
			}
			changed();
		}
	}

	/**
	 * The tunnel was closed because the same uid registered elsewhere: a cloned identity.
	 */
	public void superseded() {
		synchronized (lock) {
			if (ENROLLED.equals(phase)) {
				set(
					ENROLLED,
					SUPERSEDED,
					"Another agent instance registered its tunnel with the same agent uid: check for a copied security directory."
				);
			}
		}
	}

	/**
	 * Records a failed startup, on the calling thread, before the startup failure is rethrown. Written when a Central
	 * setting was refused, or over an existing status file, or next to the installer's enrollment file; a standalone
	 * agent creates nothing. The former {@code agent_uid} and {@code issuer_url} are kept.
	 *
	 * @param failure the startup failure
	 */
	public void startupFailed(final Throwable failure) {
		try {
			final CentralConfigurationException refusal = refusal(failure);
			synchronized (lock) {
				final AgentCredentialStore current = store();
				if (
					refusal == null && !writing && !Files.exists(current.statusFile()) && !Files.exists(current.enrollmentFile())
				) {
					return;
				}
				if (!writing) {
					readPrevious();
				}
				writing = true;
				set(
					STARTUP_FAILED,
					refusal == null ? STARTUP_FAILED : refusal.getReason(),
					refusal == null ? "" : refusal.getMessage()
				);
			}
			// Here: the process is about to end, and the writer's thread may never run
			write();
		} catch (IOException | RuntimeException e) {
			log.warn("Cannot write the agent status file: {}", e.getMessage());
		}
	}

	/**
	 * @param failure a failure
	 * @return the Central configuration refusal of its cause chain, or {@code null}
	 */
	private static CentralConfigurationException refusal(final Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof CentralConfigurationException refused) {
				return refused;
			}
			if (cause.getCause() == cause) {
				break;
			}
		}
		return null;
	}

	/**
	 * @return the content the file holds, or would hold while Central is not active, {@code updated_at} included
	 */
	public Map<String, Object> content() {
		synchronized (lock) {
			return content(updatedAt);
		}
	}

	/**
	 * Waits for the pending writes (tests).
	 *
	 * @throws InterruptedException when interrupted
	 */
	void awaitWrites() throws InterruptedException {
		while (true) {
			synchronized (lock) {
				if (!scheduled) {
					return;
				}
			}
			Thread.sleep(10);
		}
	}

	private void identify(final String issuer, final String version, final String uid) {
		if (issuer != null) {
			issuerUrl = issuer.trim();
		}
		if (version != null) {
			agentVersion = version;
		}
		if (uid != null) {
			agentUid = uid;
		}
	}

	private void set(final String newPhase, final String newReason, final String newMessage) {
		phase = newPhase;
		reason = newReason;
		message = newMessage == null ? "" : newMessage;
		changed();
	}

	/**
	 * Asks for a write when the content changed, under {@link #lock}.
	 */
	private void changed() {
		if (!writing) {
			return;
		}
		final Map<String, Object> content = content(0);
		if (content.equals(asked)) {
			return;
		}
		asked = content;
		updatedAt = epochSeconds();
		changes++;
		if (STARTUP_FAILED.equals(phase)) {
			// Written by startupFailed() itself, on its own thread
			return;
		}
		if (!scheduled) {
			scheduled = true;
			writer().execute(this::drain);
		}
	}

	/**
	 * Writes the latest content until no newer one is asked; a failure is retried after {@link #retry}.
	 */
	private void drain() {
		while (true) {
			final long written;
			synchronized (lock) {
				written = changes;
			}
			try {
				write();
			} catch (IOException | RuntimeException e) {
				if (!failing) {
					failing = true;
					log.warn(
						"Cannot write the agent status file: {}. Retried every {} seconds until it is written.",
						e.getMessage(),
						retry.toSeconds()
					);
				}
				writer().schedule(this::drain, retry.toMillis(), TimeUnit.MILLISECONDS);
				return;
			}
			if (failing) {
				failing = false;
				log.info("The agent status file is written again.");
			}
			synchronized (lock) {
				if (changes == written) {
					scheduled = false;
					return;
				}
			}
		}
	}

	/**
	 * Writes the latest content.
	 *
	 * @throws IOException when the file cannot be written
	 */
	private void write() throws IOException {
		synchronized (writeLock) {
			final byte[] bytes;
			final AgentCredentialStore current;
			synchronized (lock) {
				bytes = JSON.writeValueAsBytes(content(updatedAt));
				current = store();
			}
			current.writeStatus(bytes);
		}
	}

	/**
	 * @param updated the {@code updated_at} value
	 * @return the content, in the file's order: {@code message} last
	 */
	private Map<String, Object> content(final long updated) {
		final boolean stopped = REVOKED.equals(phase);
		final boolean off = DISABLED.equals(phase);
		final Map<String, Object> content = new LinkedHashMap<>();
		content.put("state", ENROLLED.equals(phase) && connected() ? CONNECTED : phase);
		content.put("reason", reason);
		content.put("opamp", stopped ? STOPPED : off ? CHANNEL_DISABLED : opamp);
		content.put("tunnel", stopped ? STOPPED : off ? CHANNEL_DISABLED : tunnel);
		content.put("agent_uid", agentUid);
		content.put("issuer_url", issuerUrl);
		content.put("agent_version", agentVersion);
		content.put("pid", pid);
		content.put("started_at", startedAt);
		content.put("updated_at", updated);
		content.put("message", message);
		return content;
	}

	/**
	 * @return whether a channel is connected and none is still to connect: one disabled, or without an endpoint,
	 *         never will
	 */
	private boolean connected() {
		boolean any = false;
		for (final String channel : new String[] { opamp, tunnel }) {
			if (CHANNEL_CONNECTED.equals(channel)) {
				any = true;
			} else if (!CHANNEL_DISABLED.equals(channel) && !NO_ENDPOINT.equals(channel)) {
				return false;
			}
		}
		return any;
	}

	/**
	 * Takes the identity of the file a former process left, where this one knows none: an enrolled agent that stops
	 * or fails is still seen enrolled.
	 */
	private void readPrevious() {
		final Path file = store().statusFile();
		try {
			final JsonNode previous = JSON.readTree(Files.readAllBytes(file));
			if (previous != null && previous.isObject()) {
				if (agentUid.isEmpty()) {
					agentUid = previous.path("agent_uid").asText("");
				}
				if (issuerUrl.isEmpty()) {
					issuerUrl = previous.path("issuer_url").asText("");
				}
				if (agentVersion.isEmpty()) {
					agentVersion = previous.path("agent_version").asText("");
				}
			}
		} catch (IOException e) {
			// None, or unreadable: replaced
			log.debug("No former agent status read from {}: {}", file, e.getClass().getSimpleName());
		}
	}

	private AgentCredentialStore store() {
		if (store == null) {
			store = storeFactory.get();
		}
		return store;
	}

	private ScheduledExecutorService writer() {
		synchronized (lock) {
			if (writer == null) {
				writer = Executors.newSingleThreadScheduledExecutor(runnable -> {
					final Thread thread = new Thread(runnable, "metricshub-agent-status");
					thread.setDaemon(true);
					return thread;
				});
			}
			return writer;
		}
	}

	private static long epochSeconds() {
		return System.currentTimeMillis() / 1000;
	}
}
