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
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.agent.context.AgentInfo;
import org.metricshub.agent.security.PasswordEncrypt;

/**
 * The agent's status file, {@value AgentCredentialStore#STATUS_FILENAME} in the security directory: the installers
 * poll it to tell whether the agent is enrolled and connected, or why not. One flat JSON object, as compact as Jackson
 * writes it: {@code state}, {@code reason} ({@code ""} when none), {@code opamp}, {@code tunnel}, {@code agent_uid},
 * {@code issuer_url}, {@code agent_version}, {@code pid}, {@code started_at} and {@code updated_at} (Unix epoch
 * seconds), then {@code message}, for humans only. It never holds the enrollment key, the recovery proof, the client
 * secret or a token.
 * <p>
 * It is written only while Central is active ({@link EnrollmentCoordinator#isConfigured}), {@code disabled} once a
 * reload turns Central off, and {@code startup_failed} by the boot: an agent without Central never creates it. When a
 * reload turns Central back on, each channel keeps its former value until its supervisor's next tick. Each
 * write replaces the file atomically on one background thread, only when its content (but {@code updated_at})
 * changed, so no caller ever waits for the disk; a failed write is retried with the latest content every 5 seconds
 * until it succeeds.
 * </p>
 * <p>
 * The states: {@code enrolling}, {@code enrolled}, {@code connected} (enrolled without a reason, and every channel neither
 * {@code disabled} nor {@code no_endpoint} connected), {@code refused}, {@code revoked}, {@code disabled},
 * {@code startup_failed}. The channels: {@code waiting}, {@code connecting}, {@code connected}, {@code disabled},
 * {@code no_endpoint}, {@code stopped}. The reasons, a contract with the installers:
 * </p>
 * <ul>
 * <li>{@code refused}: Central's refusal code ({@code invalid_request}, {@code enrollment_not_authorized},
 * {@code enrollment_expired}, {@code enrollment_limit_reached}, {@code idempotency_conflict},
 * {@code attempt_closed}, {@code recovery_not_authorized}, {@code too_many_requests}, {@code unavailable}, else
 * {@code unknown}), {@value #BOOTSTRAP_ISSUER_MISMATCH}, {@value #INVALID_BOOTSTRAP}, {@value #NO_ENROLLMENT_KEY},
 * {@value #IDENTITY_INCOMPLETE};</li>
 * <li>{@code startup_failed}: {@value #INVALID_CONFIGURATION}, {@value #NO_ENROLLMENT_KEY},
 * {@value #IDENTITY_INCOMPLETE}, else {@value #STARTUP_FAILED};</li>
 * <li>{@code enrolling}, retried: {@value #CENTRAL_UNREACHABLE}, {@value #CENTRAL_UNAVAILABLE},
 * {@value #UNEXPECTED_ANSWER}, {@value #LOCAL_ERROR};</li>
 * <li>{@code revoked}: {@value #INVALID_CLIENT};</li>
 * <li>{@code enrolled}: {@value #WORKSPACE_SUSPENDED}, {@value #SUPERSEDED} (the tunnel closed with {@code 4001}).</li>
 * </ul>
 */
@Slf4j
public final class AgentStatus {

	/** Central's bootstrap names another issuer than the one the agent enrolled with. */
	public static final String BOOTSTRAP_ISSUER_MISMATCH = "bootstrap_issuer_mismatch";
	/** Central answered the enrollment without a valid bootstrap. */
	public static final String INVALID_BOOTSTRAP = "invalid_bootstrap";
	/** The agent is not enrolled and has no enrollment key. */
	public static final String NO_ENROLLMENT_KEY = "no_enrollment_key";
	/** The local identity is incomplete and no enrollment attempt can be resumed. */
	public static final String IDENTITY_INCOMPLETE = "identity_incomplete";
	/** The Central configuration, or a file of the security directory, refuses the startup. */
	public static final String INVALID_CONFIGURATION = "invalid_configuration";
	/** Any other startup failure; also the state written by the boot. */
	public static final String STARTUP_FAILED = "startup_failed";
	/** The enrollment could not reach Central. */
	public static final String CENTRAL_UNREACHABLE = "central_unreachable";
	/** Central answered the enrollment {@code 429} or {@code 5xx}. */
	public static final String CENTRAL_UNAVAILABLE = "central_unavailable";
	/** Central answered the enrollment another status, or a body the agent cannot accept. */
	public static final String UNEXPECTED_ANSWER = "unexpected_answer";
	/** The enrollment failed locally: the store, the certificate file, or settings changed during the attempt. */
	public static final String LOCAL_ERROR = "local_error";
	/** Central refused the agent's credential: the agent was revoked or deleted. */
	public static final String INVALID_CLIENT = "invalid_client";
	/** Central refused a token: the agent's workspace is suspended. */
	public static final String WORKSPACE_SUSPENDED = "workspace_suspended";
	/** Another agent instance registered the same agent uid on the tunnel. */
	public static final String SUPERSEDED = "superseded";

	private static final String ENROLLING = "enrolling";
	private static final String ENROLLED = "enrolled";
	private static final String CONNECTED = "connected";
	private static final String REFUSED = "refused";
	private static final String REVOKED = "revoked";
	private static final String DISABLED = "disabled";

	/**
	 * A channel toward Central.
	 */
	public enum Channel {
		/** The OpAMP client. */
		OPAMP,
		/** The Central tunnel. */
		TUNNEL
	}

	/**
	 * What a channel does, written in lower case.
	 */
	public enum ChannelState {
		/** Waiting for the enrollment. */
		WAITING,
		/** Started, not connected yet, or reconnecting. */
		CONNECTING,
		/** Connected. */
		CONNECTED,
		/** {@code central.enabled} or the channel's {@code enabled} is off. */
		DISABLED,
		/** Enabled without an endpoint. */
		NO_ENDPOINT,
		/** Stopped for good: the agent was revoked, or did not start. */
		STOPPED;

		private String value() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	/**
	 * The content of the file, but the process's {@code pid} and {@code started_at} and the write's
	 * {@code updated_at}: two equal snapshots are one write.
	 */
	private record Snapshot(
		String state,
		String reason,
		String opamp,
		String tunnel,
		String agentUid,
		String issuerUrl,
		String agentVersion,
		String message
	) {}

	private static final ObjectMapper JSON = new ObjectMapper();
	private static final long STARTED_AT = ManagementFactory.getRuntimeMXBean().getStartTime() / 1000;

	private static AgentStatus global;

	private final Supplier<AgentCredentialStore> storeFactory;
	private final Duration retryDelay;
	private final Object lock = new Object();
	/** Held while the file is written: the boot's last write never falls before a background one. */
	private final Object writeLock = new Object();

	// Guarded by lock
	private boolean active;
	private boolean disabled;
	/** The startup failed: {@code startup_failed} is the last write. */
	private boolean failed;
	/** {@code null} before the first transition: nothing is written before it. */
	private String state;
	private String reason = "";
	private String message = "";
	private String agentUid = "";
	private String issuerUrl = "";
	private String agentVersion = "";
	private final Map<Channel, ChannelState> channels = new EnumMap<>(
		Map.of(Channel.OPAMP, ChannelState.WAITING, Channel.TUNNEL, ChannelState.WAITING)
	);
	/** The client each channel's value describes: a replaced client's callbacks change nothing. */
	private final Map<Channel, Object> owners = new EnumMap<>(Channel.class);
	/** The token provider in use: a replaced one's answers change nothing. */
	private Object tokenOwner;
	/** The last snapshot handed to the writer. */
	private Snapshot queued;
	/** The snapshot the writer has yet to write. */
	private Snapshot latest;
	/** Whether a write is running or scheduled. */
	private boolean writing;
	private ScheduledExecutorService writer;

	// Guarded by writeLock
	private AgentCredentialStore store;
	private boolean failing;

	/**
	 * Creates a status (tests).
	 *
	 * @param storeFactory the store of the security directory, created at the first write
	 * @param retryDelay   the delay before a failed write is retried
	 */
	AgentStatus(final Supplier<AgentCredentialStore> storeFactory, final Duration retryDelay) {
		this.storeFactory = storeFactory;
		this.retryDelay = retryDelay;
	}

	/**
	 * @return the status of this process, in the MetricsHub {@code security} directory
	 */
	public static synchronized AgentStatus global() {
		if (global == null) {
			// Located without creating the directory: only a write due creates it
			global = new AgentStatus(
				() -> new AgentCredentialStore(PasswordEncrypt.getKeyStoreFile(false).toPath().toAbsolutePath().getParent()),
				Duration.ofSeconds(5)
			);
		}
		return global;
	}

	/**
	 * Central is active: the file is written from now on, unless the startup failed.
	 *
	 * @param issuerUrl    the issuer the agent enrolls or authenticates with
	 * @param agentVersion the version declared at the enrollment
	 * @param renewed      whether the enrollment starts again (these settings are not those a refusal was about), or
	 *                     a new issuer or certificate is asked for the tokens: what the former settings' clients and
	 *                     token provider learnt (connected, suspended, revoked, refused) is not written for these
	 */
	void activate(final String issuerUrl, final String agentVersion, final boolean renewed) {
		synchronized (lock) {
			if (failed) {
				return;
			}
			active = true;
			disabled = false;
			this.issuerUrl = text(issuerUrl);
			this.agentVersion = text(agentVersion);
			if (renewed) {
				// Connected with the former issuer's token: connected again once a client built for these settings reports
				// it, each supervisor replacing its client (the issuer, the certificate or the key moved) with set()
				channels.replaceAll((channel, value) -> value == ChannelState.CONNECTED ? ChannelState.CONNECTING : value);
				owners.clear();
				// Under the coordinator's lock, as the next provider's registration: the former one's late answers are
				// ignored from now on
				tokenOwner = null;
				if (WORKSPACE_SUSPENDED.equals(reason)) {
					reason = "";
					message = "";
				}
			}
			if (renewed && REFUSED.equals(state)) {
				transition(ENROLLING, "", "");
			} else if (renewed && REVOKED.equals(state)) {
				transition(ENROLLED, "", "");
			} else {
				publish();
			}
		}
	}

	/**
	 * A reload turned Central off: {@code disabled}, the agent uid kept, when the file was written in this process.
	 */
	void disabled() {
		synchronized (lock) {
			if (active) {
				active = false;
				disabled = true;
				publish();
			}
		}
	}

	/**
	 * @param reason  the reason of the last retried failure, {@code ""} when none
	 * @param message what was logged for it
	 */
	void enrolling(final String reason, final String message) {
		transition(ENROLLING, reason, message);
	}

	/**
	 * @param agentUid the enrolled agent uid
	 */
	void enrolled(final String agentUid) {
		synchronized (lock) {
			this.agentUid = text(agentUid);
			transition(ENROLLED, "", "");
		}
	}

	/**
	 * @param reason  the refusal's code
	 * @param message what was logged for it
	 */
	void refused(final String reason, final String message) {
		transition(REFUSED, reason, message);
	}

	/**
	 * @param message what was logged for it
	 */
	void revoked(final String message) {
		transition(REVOKED, INVALID_CLIENT, message);
	}

	/**
	 * @param owner the token provider the agent asks its tokens from now on: only its answers suspend the workspace
	 */
	void tokenProvider(final Object owner) {
		synchronized (lock) {
			tokenOwner = owner;
		}
	}

	/**
	 * @param owner     the provider given to {@link #tokenProvider}
	 * @param suspended whether Central refused a token because the workspace is suspended, or answered one
	 */
	void suspended(final Object owner, final boolean suspended) {
		synchronized (lock) {
			if (owner != tokenOwner) {
				return;
			}
			if (suspended && ENROLLED.equals(state)) {
				reason = WORKSPACE_SUSPENDED;
				message = "Central refuses a token: the workspace is suspended. Retrying later.";
				publish();
			} else if (!suspended && WORKSPACE_SUSPENDED.equals(reason)) {
				reason = "";
				message = "";
				publish();
			}
		}
	}

	/**
	 * Sets a channel's value, from its supervisor.
	 *
	 * @param channel the channel
	 * @param owner   the client it describes, whose callbacks report next; {@code null} for none
	 * @param value   its value
	 */
	public void set(final Channel channel, final Object owner, final ChannelState value) {
		synchronized (lock) {
			owners.put(channel, owner);
			channels.put(channel, value);
			if (channel == Channel.TUNNEL && SUPERSEDED.equals(reason)) {
				// The superseded client is replaced, or the tunnel turned off
				reason = "";
				message = "";
			}
			publish();
		}
	}

	/**
	 * Reports a channel's value from a client's callback: ignored once the client was replaced.
	 *
	 * @param channel the channel
	 * @param owner   the client given to {@link #set}
	 * @param value   its value
	 */
	public void report(final Channel channel, final Object owner, final ChannelState value) {
		synchronized (lock) {
			if (owners.get(channel) != owner) {
				return;
			}
			channels.put(channel, value);
			if (channel == Channel.TUNNEL && value == ChannelState.CONNECTED && SUPERSEDED.equals(reason)) {
				reason = "";
				message = "";
			}
			publish();
		}
	}

	/**
	 * The tunnel was closed because another agent instance registered the same agent uid; it reconnects.
	 *
	 * @param owner the client given to {@link #set}
	 */
	public void superseded(final Object owner) {
		synchronized (lock) {
			if (owners.get(Channel.TUNNEL) != owner) {
				return;
			}
			channels.put(Channel.TUNNEL, ChannelState.CONNECTING);
			// A suspended workspace stays the reason: only a token Central answers clears it
			if (ENROLLED.equals(state) && reason.isEmpty()) {
				reason = SUPERSEDED;
				message = "Another agent instance registered with the same agent uid: the tunnel reconnects.";
			}
			publish();
		}
	}

	/**
	 * Writes {@code startup_failed} at once, the process being about to stop or its channels never to start, and nothing after it: when the failure
	 * is a refusal of the Central configuration, or over a status file or an enrollment file already there, or once Central was active in this process. Without
	 * Central, nothing is created. The agent uid and the issuer of the file it replaces are kept.
	 *
	 * @param error why the startup failed
	 */
	public void startupFailed(final Throwable error) {
		CentralConfigurationException refusal = null;
		for (Throwable cause = error; cause != null && refusal == null; cause = cause.getCause()) {
			if (cause instanceof CentralConfigurationException found) {
				refusal = found;
			}
		}
		// The last content Central had this process write, maybe not on the disk yet
		final Snapshot published;
		synchronized (lock) {
			// The background writer stops, and no later activation (a thread the boot started) restarts it: this write
			// is the last one
			failed = true;
			active = false;
			disabled = false;
			latest = null;
			published = queued;
		}
		synchronized (writeLock) {
			try {
				final Path file = store().statusFile();
				if (refusal == null && published == null && !Files.exists(file) && !Files.exists(store.enrollmentFile())) {
					return;
				}
				final JsonNode former = former(file);
				write(
					new Snapshot(
						STARTUP_FAILED,
						refusal == null ? STARTUP_FAILED : refusal.getReason(),
						ChannelState.STOPPED.value(),
						ChannelState.STOPPED.value(),
						published == null ? former.path("agent_uid").asText("") : published.agentUid(),
						published == null ? former.path("issuer_url").asText("") : published.issuerUrl(),
						agentVersionOf(),
						// Any other message may quote the configuration
						refusal == null ? "" : refusal.getMessage()
					)
				);
			} catch (IOException | RuntimeException e) {
				log.warn("Cannot write the agent status file: {}", e.getMessage());
			}
		}
	}

	private void transition(final String state, final String reason, final String message) {
		synchronized (lock) {
			this.state = state;
			this.reason = reason;
			this.message = message;
			publish();
		}
	}

	/**
	 * Hands the current snapshot to the writer when it changed and Central is active. Under {@link #lock}.
	 */
	private void publish() {
		if (state == null || !(active || disabled)) {
			return;
		}
		final Snapshot next = snapshot();
		if (next.equals(queued)) {
			return;
		}
		queued = next;
		latest = next;
		if (!writing) {
			writing = true;
			writer().execute(this::flush);
		}
	}

	private Snapshot snapshot() {
		if (disabled) {
			return new Snapshot(DISABLED, "", DISABLED, DISABLED, agentUid, issuerUrl, agentVersion, "");
		}
		final boolean revoked = REVOKED.equals(state);
		return new Snapshot(
			// A reason (a suspended workspace) holds the agent back, however connected its channels still are
			ENROLLED.equals(state) && reason.isEmpty() && connected() ? CONNECTED : state,
			reason,
			revoked ? ChannelState.STOPPED.value() : channels.get(Channel.OPAMP).value(),
			revoked ? ChannelState.STOPPED.value() : channels.get(Channel.TUNNEL).value(),
			agentUid,
			issuerUrl,
			agentVersion,
			message
		);
	}

	/**
	 * @return whether every channel that is neither disabled nor without an endpoint is connected, and one is
	 */
	private boolean connected() {
		boolean any = false;
		for (final ChannelState value : channels.values()) {
			if (value == ChannelState.CONNECTED) {
				any = true;
			} else if (value != ChannelState.DISABLED && value != ChannelState.NO_ENDPOINT) {
				return false;
			}
		}
		return any;
	}

	private ScheduledExecutorService writer() {
		if (writer == null) {
			writer = Executors.newSingleThreadScheduledExecutor(runnable -> {
				final Thread thread = new Thread(runnable, "metricshub-agent-status");
				thread.setDaemon(true);
				return thread;
			});
		}
		return writer;
	}

	/**
	 * Writes the latest snapshot until none is left; a failure retries it after {@link #retryDelay}.
	 */
	private void flush() {
		synchronized (writeLock) {
			while (true) {
				final Snapshot next;
				synchronized (lock) {
					next = latest;
					latest = null;
					if (next == null || !(active || disabled)) {
						writing = false;
						return;
					}
				}
				try {
					write(next);
					failing = false;
				} catch (IOException | RuntimeException e) {
					if (!failing) {
						failing = true;
						log.warn(
							"Cannot write the agent status file: {}. Retried every {} until it succeeds.",
							e.getMessage(),
							retryDelay
						);
					}
					synchronized (lock) {
						if (latest == null) {
							latest = next;
						}
					}
					writer.schedule(this::flush, retryDelay.toMillis(), TimeUnit.MILLISECONDS);
					return;
				}
			}
		}
	}

	/**
	 * Under {@link #writeLock}.
	 */
	private void write(final Snapshot snapshot) throws IOException {
		final Map<String, Object> content = new LinkedHashMap<>();
		content.put("state", snapshot.state());
		content.put("reason", snapshot.reason());
		content.put("opamp", snapshot.opamp());
		content.put("tunnel", snapshot.tunnel());
		content.put("agent_uid", snapshot.agentUid());
		content.put("issuer_url", snapshot.issuerUrl());
		content.put("agent_version", snapshot.agentVersion());
		content.put("pid", ProcessHandle.current().pid());
		content.put("started_at", STARTED_AT);
		content.put("updated_at", Instant.now().getEpochSecond());
		content.put("message", snapshot.message());
		store().writeStatus(JSON.writeValueAsBytes(content));
	}

	/**
	 * Under {@link #writeLock}.
	 */
	private AgentCredentialStore store() {
		if (store == null) {
			store = storeFactory.get();
		}
		return store;
	}

	/**
	 * @param file the status file
	 * @return what it holds, an empty object when it is missing or unreadable
	 */
	private static JsonNode former(final Path file) {
		try {
			final JsonNode node = JSON.readTree(file.toFile());
			return node == null ? JSON.createObjectNode() : node;
		} catch (IOException e) {
			return JSON.createObjectNode();
		}
	}

	/**
	 * @return the agent's version, {@code ""} when it cannot be read
	 */
	private static String agentVersionOf() {
		try {
			return text(new AgentInfo().getApplicationProperties().project().version());
		} catch (RuntimeException e) {
			return "";
		}
	}

	private static String text(final String value) {
		return value == null ? "" : value.trim();
	}
}
