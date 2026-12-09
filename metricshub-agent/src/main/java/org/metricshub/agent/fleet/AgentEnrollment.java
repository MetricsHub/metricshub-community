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

import static org.metricshub.agent.helper.AgentConstants.AGENT_RESOURCE_HOST_NAME_ATTRIBUTE_KEY;
import static org.metricshub.agent.helper.AgentConstants.AGENT_RESOURCE_OS_TYPE_ATTRIBUTE_KEY;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.agent.context.AgentInfo;
import org.metricshub.agent.fleet.AgentCredentialStore.LocalIdentity;
import org.metricshub.agent.fleet.AgentCredentialStore.LockedAction;
import org.metricshub.agent.fleet.AgentCredentialStore.Status;
import org.metricshub.opamp.client.http.OpampHttpTransport;
import org.metricshub.opamp.client.retry.RetrySchedule;
import org.metricshub.web.service.ApplicationStatusService;

/**
 * Enrolls the agent into Central, synchronously: one pass of the enrollment ({@link #enroll(HttpClient)}), and the
 * {@code enroll} command around it ({@link #run}), which retries within a budget, verifies the stored secret with one
 * token and says the outcome with its exit code.
 * <p>
 * With no local identity, a pass records a new attempt (an {@code attempt_id} and a {@code recovery_secret}) in the
 * {@link AgentCredentialStore} first, then calls {@code POST /v1/agents/enroll} with the enrollment key. With an
 * attempt already recorded (an answer lost, a crash between two writes), it recovers the same attempt with its
 * recovery proof, and enrolls again under the same {@code attempt_id} when Central has nothing to recover: never a
 * second identity. Central's {@code bootstrap}, whose issuer must be the one the agent enrolled with, is written to
 * {@code security/bootstrap.json} before the identity.
 * </p>
 * <p>
 * Neither the key, the recovery proof, the client secret nor a request or answer body is ever logged or printed.
 * </p>
 */
@Slf4j
public class AgentEnrollment {

	/** Exit code: enrolled, or already enrolled at the same issuer, the secret verified with a token. */
	public static final int ENROLLED = 0;
	/** Exit code: a local error. */
	public static final int LOCAL_ERROR = 1;
	/** Exit code: Central refused the enrollment. */
	public static final int REFUSED = 2;
	/** Exit code: Central stayed unreachable within the budget. */
	public static final int UNREACHABLE = 3;
	/** Exit code: Central refused the stored identity (invalid_client). */
	public static final int REVOKED = 4;

	static final Duration MAX_BACKOFF = Duration.ofMinutes(5);
	private static final Duration COMMAND_MAX_BACKOFF = Duration.ofSeconds(30);
	private static final Duration TOKEN_POLL = Duration.ofSeconds(1);
	private static final Duration GRACE = Duration.ofSeconds(5);
	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
	private static final ObjectMapper JSON = new ObjectMapper();
	private static final SecureRandom SECURE_RANDOM = new SecureRandom();
	private static final Pattern RANDOM_SECRET = Pattern.compile("^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$");
	private static final Set<String> ERROR_CODES = Set.of(
		"invalid_request",
		"enrollment_not_authorized",
		"enrollment_expired",
		"enrollment_limit_reached",
		"idempotency_conflict",
		"attempt_closed",
		"recovery_not_authorized",
		"too_many_requests",
		"unavailable"
	);
	static final String NEW_COMMAND = "Generate a new Install New Agent command in MetricsHub Central and run it, or set its key in central.auth.enrollmentKey.";
	private static final String REATTACH = "To attach this agent to another MetricsHub Central, follow the re-attach steps of the documentation.";

	/**
	 * What the {@code enroll} command says: its exit code and its one line, which never quotes a secret.
	 *
	 * @param exitCode the exit code
	 * @param line     the line to print
	 */
	public record Outcome(int exitCode, String line) {}

	/**
	 * The identity an enrollment or a recovery answered.
	 *
	 * @param agentUid  the agent uid
	 * @param secret    the client secret
	 * @param bootstrap the answer's {@code bootstrap} object, checked before anything is stored
	 */
	private record EnrolledAgent(String agentUid, char[] secret, JsonNode bootstrap) {}

	/**
	 * Central refused the key or the attempt, or the agent has nothing to enroll with (logged). Its message is what was
	 * logged, which never quotes a secret or an answer.
	 */
	static final class RefusedException extends IOException {

		private static final long serialVersionUID = 1L;

		/** The status file's reason, or Central's error code. */
		final String reason;

		RefusedException(final String reason, final String message) {
			super(message);
			this.reason = reason;
		}
	}

	/**
	 * A failure retried after the backoff, never shorter than {@code floor}. Its message never quotes an answer.
	 */
	static final class RetryableException extends IOException {

		private static final long serialVersionUID = 1L;

		final transient Duration floor;
		/** The status file's reason. */
		final String reason;

		RetryableException(final String reason, final String message, final Duration floor) {
			super(message);
			this.reason = reason;
			this.floor = floor;
		}
	}

	private final AgentCredentialStore store;
	private final String issuerUrl;
	private final String enrollmentKey;
	private final Map<String, String> description;

	/**
	 * @param store         the credential store
	 * @param issuerUrl     Central's issuer URL
	 * @param enrollmentKey the enrollment key, or {@code null}
	 * @param description   what the agent declares about its host
	 */
	AgentEnrollment(
		final AgentCredentialStore store,
		final String issuerUrl,
		final String enrollmentKey,
		final Map<String, String> description
	) {
		this.store = store;
		this.issuerUrl = issuerUrl;
		this.enrollmentKey = enrollmentKey;
		this.description = description;
	}

	/**
	 * Runs the {@code enroll} command: enrolls the agent, or finds it enrolled at the same issuer, then verifies its
	 * secret with one token. Network failures are retried within the budget.
	 *
	 * @param issuerUrl     Central's issuer URL, or {@code null}
	 * @param enrollmentKey the enrollment key, or {@code null}
	 * @param securityDir   the MetricsHub {@code security} directory
	 * @param description   what the agent declares about its host
	 * @param budget        how long Central may stay unreachable
	 * @return the outcome
	 */
	public static Outcome run(
		final String issuerUrl,
		final String enrollmentKey,
		final Path securityDir,
		final Map<String, String> description,
		final Duration budget
	) {
		return run(issuerUrl, enrollmentKey, securityDir, System.getProperty("user.name"), description, budget);
	}

	/**
	 * {@link #run(String, String, Path, Map, Duration)} for the given current user (tests). A request that stalls
	 * never holds the outcome past the budget, plus a grace that lets the command's own verdict come first.
	 */
	static Outcome run(
		final String issuerUrl,
		final String enrollmentKey,
		final Path securityDir,
		final String user,
		final Map<String, String> description,
		final Duration budget
	) {
		final long deadline = System.nanoTime() + budget.toNanos();
		final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
			final Thread thread = new Thread(runnable, "metricshub-enroll");
			thread.setDaemon(true);
			return thread;
		});
		final Future<Outcome> outcome = executor.submit(
			() -> attempt(issuerUrl, enrollmentKey, securityDir, user, description, deadline)
		);
		try {
			return outcome.get(budget.plus(GRACE).toNanos(), TimeUnit.NANOSECONDS);
		} catch (TimeoutException e) {
			// The stores are crash-safe: an attempt cut here is resumed by the next run
			outcome.cancel(true);
			return unreachable(
				AgentStatus.CENTRAL_UNREACHABLE,
				"MetricsHub Central did not answer within " + budget.plus(GRACE).toSeconds() + " s"
			);
		} catch (ExecutionException e) {
			return error(e.getCause().getClass().getSimpleName());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return error("interrupted.");
		} finally {
			executor.shutdown();
		}
	}

	private static Outcome attempt(
		final String issuerUrl,
		final String enrollmentKey,
		final Path securityDir,
		final String user,
		final Map<String, String> description,
		final long deadline
	) {
		if (issuerUrl == null || issuerUrl.isBlank()) {
			return error("--issuer-url or METRICSHUB_ISSUER_URL is required.");
		}
		final String issuer;
		try {
			CentralBootstrap.checkIssuer(issuerUrl, "--issuer-url");
			issuer = CentralBootstrap.normalizeIssuer(issuerUrl);
			final String owner = foreignOwner(securityDir, user);
			if (owner != null) {
				return error(
					securityDir +
						" belongs to " +
						owner +
						", not to " +
						user +
						": run enroll as " +
						owner +
						" (sudo, or docker exec -u)."
				);
			}
			final AgentCredentialStore store = new AgentCredentialStore(securityDir);
			final LocalIdentity identity = store.read();
			wipe(identity.secret());
			wipe(identity.recoverySecret());
			if (identity.status() == Status.READY) {
				return alreadyEnrolled(store, identity.agentUid(), issuer, deadline);
			}
			final boolean hasKey = enrollmentKey != null && !enrollmentKey.isBlank();
			// An interrupted attempt is resumed with its recovery proof: the key is needed for a new one only
			if (!hasKey && identity.status() == Status.ABSENT) {
				return error("METRICSHUB_ENROLLMENT_KEY is required: this agent is not enrolled yet. " + NEW_COMMAND);
			}
			if (hasKey && !enrollmentKey.trim().matches("[!-~]+")) {
				// Never quoted: it is a secret
				return error(
					"METRICSHUB_ENROLLMENT_KEY is not a valid key: it may only hold printable characters, without spaces."
				);
			}
			final String agentUid = enroll(store, issuer, enrollmentKey, description, deadline);
			return verify(store, agentUid, issuer, deadline, "enrolled agent_uid=" + agentUid + " issuer=" + issuer);
		} catch (CentralConfigurationException e) {
			return error(e.getMessage());
		} catch (RefusedException e) {
			// The agent has nothing to resume, or nothing to enroll with: a local matter
			if (AgentStatus.IDENTITY_INCOMPLETE.equals(e.reason) || AgentStatus.NO_ENROLLMENT_KEY.equals(e.reason)) {
				return error(e.getMessage());
			}
			return new Outcome(REFUSED, "refused reason=" + e.reason + ": " + e.getMessage());
		} catch (RetryableException e) {
			return unreachable(e.reason, e.getMessage());
		} catch (IOException | UncheckedIOException e) {
			// The store's failures, which name a file, never a secret
			return error(
				"cannot use " +
					securityDir +
					" (" +
					e.getMessage() +
					"): run enroll as the user the agent runs as (root on Linux, an administrator on Windows)."
			);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return error("interrupted.");
		}
	}

	/**
	 * @param securityDir the {@code security} directory
	 * @param user        the current user
	 * @return the owner of the directory when it exists on a POSIX system and belongs to another user, else {@code null}
	 * @throws IOException when its owner cannot be read
	 */
	private static String foreignOwner(final Path securityDir, final String user) throws IOException {
		if (
			!Files.isDirectory(securityDir) || Files.getFileAttributeView(securityDir, PosixFileAttributeView.class) == null
		) {
			return null;
		}
		final String owner = Files.getOwner(securityDir).getName();
		return owner.equals(user) ? null : owner;
	}

	/**
	 * Enrolls, retrying a network failure within the budget; a stale journal is abandoned once.
	 *
	 * @return the agent uid
	 */
	private static String enroll(
		final AgentCredentialStore store,
		final String issuer,
		final String enrollmentKey,
		final Map<String, String> description,
		final long deadline
	) throws IOException, InterruptedException {
		final RetrySchedule retrySchedule = new RetrySchedule(Duration.ofSeconds(1), COMMAND_MAX_BACKOFF, new Random());
		boolean abandoned = false;
		try (HttpClient httpClient = CentralTokenProvider.httpClient(null)) {
			while (true) {
				try {
					return new AgentEnrollment(store, issuer, enrollmentKey, description).enroll(httpClient);
				} catch (RefusedException e) {
					// The journal of an interrupted run that Central closed meanwhile, or that this version cannot resume
					if (abandoned || !Set.of("attempt_closed", "idempotency_conflict").contains(e.reason)) {
						throw e;
					}
					store.abandon();
					abandoned = true;
				} catch (RetryableException e) {
					final Duration delay = retrySchedule.nextDelayAfterFailure(e.floor);
					if (System.nanoTime() + delay.toNanos() > deadline) {
						throw e;
					}
					Thread.sleep(delay.toMillis());
				}
			}
		}
	}

	/**
	 * An identity is stored already: verified when it is of this issuer, never replaced.
	 */
	private static Outcome alreadyEnrolled(
		final AgentCredentialStore store,
		final String agentUid,
		final String issuer,
		final long deadline
	) throws IOException, InterruptedException {
		if (!Files.exists(store.bootstrapFile())) {
			return error(
				"the agent is enrolled as " + agentUid + " but " + store.bootstrapFile() + " is missing. " + REATTACH
			);
		}
		final String enrolledIssuer = CentralBootstrap.read(store.bootstrapFile()).issuerUrl();
		if (!enrolledIssuer.equals(issuer)) {
			return error("the agent is already enrolled into " + enrolledIssuer + " as " + agentUid + ". " + REATTACH);
		}
		return verify(
			store,
			agentUid,
			issuer,
			deadline,
			"already enrolled agent_uid=" + agentUid + " issuer=" + issuer + " (the enrollment key is not used). " + REATTACH
		);
	}

	/**
	 * Proves the stored secret with one {@code client_credentials} token.
	 */
	private static Outcome verify(
		final AgentCredentialStore store,
		final String agentUid,
		final String issuer,
		final long deadline,
		final String success
	) throws IOException, InterruptedException {
		final CentralTokenProvider provider = new CentralTokenProvider(
			issuer,
			credentials(store),
			null,
			AgentStatus.global()
		);
		try {
			while (true) {
				try {
					provider.currentToken();
					return new Outcome(ENROLLED, success);
				} catch (CentralTokenProvider.InvalidClientException e) {
					return new Outcome(
						REVOKED,
						"revoked agent_uid=" +
							agentUid +
							": MetricsHub Central refused this agent's credential (invalid_client): it was revoked or deleted. " +
							REATTACH
					);
				} catch (IOException e) {
					// The provider waits its own backoff and names its failures without quoting an answer
					if (System.nanoTime() + TOKEN_POLL.toNanos() > deadline) {
						return unreachable(AgentStatus.CENTRAL_UNREACHABLE, e.getMessage());
					}
					Thread.sleep(TOKEN_POLL.toMillis());
				}
			}
		} finally {
			provider.shutdown();
		}
	}

	/**
	 * @param store the credential store
	 * @return the stored credential, read at each token request
	 */
	static Supplier<CentralTokenProvider.Credential> credentials(final AgentCredentialStore store) {
		return () -> {
			try {
				final LocalIdentity identity = store.read();
				if (identity.status() != Status.READY) {
					throw new IOException("The agent identity is not complete.");
				}
				return new CentralTokenProvider.Credential(identity.agentUid(), identity.secret());
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		};
	}

	private static Outcome error(final String message) {
		return new Outcome(LOCAL_ERROR, "error: " + message);
	}

	private static Outcome unreachable(final String reason, final String message) {
		return new Outcome(
			UNREACHABLE,
			"unreachable reason=" + reason + ": " + message.replaceFirst("\\.$", "") + ". Run the same command again."
		);
	}

	/**
	 * @param agentInfo the agent's information
	 * @return what the agent declares about its host at the enrollment
	 */
	public static Map<String, String> description(final AgentInfo agentInfo) {
		final Map<String, String> attributes = agentInfo.getAttributes();
		final Map<String, String> description = new LinkedHashMap<>();
		description.put("hostname", clean(attributes.get(AGENT_RESOURCE_HOST_NAME_ATTRIBUTE_KEY), false, 253, "unknown"));
		description.put("os", clean(attributes.get(AGENT_RESOURCE_OS_TYPE_ATTRIBUTE_KEY), true, 32, "unknown"));
		description.put("architecture", clean(System.getProperty("os.arch"), true, 32, "unknown"));
		description.put(
			"agent_version",
			clean(agentInfo.getApplicationProperties().project().version(), false, 64, "unknown")
		);
		description.put("edition", clean(ApplicationStatusService.determineLicenseType(agentInfo), true, 32, "unknown"));
		return description;
	}

	/**
	 * Called before a recovery that found nothing enrolls again with the key.
	 *
	 * @throws IOException when the enrollment must not go on
	 */
	void beforeEnrollAgain() throws IOException {}

	/**
	 * Runs the writes that store an answer.
	 *
	 * @param agentUid the uid being stored
	 * @param writes   the writes
	 * @throws IOException          when they fail
	 * @throws InterruptedException when the enrollment must stop
	 */
	void commit(final String agentUid, final LockedAction<Void> writes) throws IOException, InterruptedException {
		writes.run();
	}

	/**
	 * One pass of the enrollment.
	 *
	 * @param httpClient the HTTP client
	 * @return the agent uid once enrolled
	 * @throws RefusedException     when refused, or when the agent has nothing to enroll with (logged)
	 * @throws IOException          when the pass failed and is retried
	 * @throws InterruptedException when interrupted
	 */
	String enroll(final HttpClient httpClient) throws IOException, InterruptedException {
		final LocalIdentity identity = store.read();
		wipe(identity.secret());
		switch (identity.status()) {
			case READY:
				return identity.agentUid();
			case ABSENT:
				if (enrollmentKey == null || enrollmentKey.isBlank()) {
					throw refused(
						AgentStatus.NO_ENROLLMENT_KEY,
						"The agent is not enrolled into MetricsHub Central and has no enrollment key. " + NEW_COMMAND
					);
				}
				final String attemptId = UUID.randomUUID().toString();
				final byte[] random = new byte[32];
				SECURE_RANDOM.nextBytes(random);
				final byte[] recoverySecret = Base64.getUrlEncoder()
					.withoutPadding()
					.encodeToString(random)
					.getBytes(StandardCharsets.US_ASCII);
				wipe(random);
				try {
					store.beginAttempt(attemptId, recoverySecret);
					log.info("Enrolling the agent into MetricsHub Central (attempt {}).", attemptId);
					return complete(post(httpClient, attemptId, recoverySecret, false));
				} finally {
					wipe(recoverySecret);
				}
			default:
				final byte[] proof = identity.recoverySecret();
				if (identity.attemptId() == null) {
					throw refused(
						AgentStatus.IDENTITY_INCOMPLETE,
						"The agent identity in the security directory is incomplete and no enrollment attempt can be resumed. " +
							"Delete the agent identity from the security directory, then: " +
							NEW_COMMAND
					);
				}
				try {
					log.info("Resuming the enrollment into MetricsHub Central (attempt {}).", identity.attemptId());
					EnrolledAgent answer = post(httpClient, identity.attemptId(), proof, true);
					if (answer == null) {
						if (enrollmentKey == null || enrollmentKey.isBlank()) {
							throw refused(
								AgentStatus.NO_ENROLLMENT_KEY,
								"Central has no answer to recover for enrollment attempt " +
									identity.attemptId() +
									", and the agent has no enrollment key. " +
									NEW_COMMAND
							);
						}
						beforeEnrollAgain();
						// Never committed, or its answer is no longer kept: the same attempt, never a new one
						answer = post(httpClient, identity.attemptId(), proof, false);
					}
					return complete(answer);
				} finally {
					wipe(proof);
				}
		}
	}

	private String complete(final EnrolledAgent answer) throws IOException, InterruptedException {
		try {
			final CentralBootstrap.Bootstrap bootstrap;
			try {
				bootstrap = CentralBootstrap.parse(answer.bootstrap());
			} catch (IllegalStateException e) {
				// Names the field, never quotes the answer
				throw refused(
					AgentStatus.INVALID_BOOTSTRAP,
					"MetricsHub Central answered the enrollment without a valid bootstrap (" +
						e.getMessage() +
						"): no identity is stored."
				);
			}
			if (!bootstrap.issuerUrl().equals(CentralBootstrap.normalizeIssuer(issuerUrl))) {
				throw refused(
					AgentStatus.BOOTSTRAP_ISSUER_MISMATCH,
					"MetricsHub Central answers with the issuer " +
						bootstrap.issuerUrl() +
						", and the agent enrolled with the issuer " +
						issuerUrl +
						": no identity is stored. Use the issuer Central answers."
				);
			}
			commit(answer.agentUid(), () -> {
				// First: a crash never leaves an identity without its bootstrap, and a recovery writes it again
				store.writeBootstrap(bootstrap.toJson());
				log.info("Wrote {} (OpAMP {}, tunnel {}).", store.bootstrapFile(), bootstrap.opampUrl(), bootstrap.tunnelUrl());
				store.complete(answer.agentUid(), answer.secret());
				return null;
			});
		} finally {
			Arrays.fill(answer.secret(), '\0');
		}
		return answer.agentUid();
	}

	/**
	 * Enrolls with the key, or recovers with the recovery proof.
	 *
	 * @param httpClient     the HTTP client
	 * @param attemptId      the attempt id
	 * @param recoverySecret the recovery proof, ASCII
	 * @param recover        whether to recover rather than enroll
	 * @return the identity; {@code null} when a recovery found nothing to recover
	 * @throws RefusedException     when Central refused the key or the attempt (logged)
	 * @throws IOException          when the request failed and is retried
	 * @throws InterruptedException when interrupted
	 */
	private EnrolledAgent post(
		final HttpClient httpClient,
		final String attemptId,
		final byte[] recoverySecret,
		final boolean recover
	) throws IOException, InterruptedException {
		final String base = issuerUrl.trim().replaceAll("/+$", "");
		final HttpRequest.Builder request = HttpRequest.newBuilder()
			.timeout(REQUEST_TIMEOUT)
			.header("Accept", "application/json");
		if (recover) {
			request.uri(URI.create(base + "/v1/enrollment-attempts/" + attemptId + "/recover"))
				.header("Authorization", "Bearer " + new String(recoverySecret, StandardCharsets.US_ASCII))
				.POST(HttpRequest.BodyPublishers.noBody());
		} else {
			final Map<String, Object> body = new LinkedHashMap<>();
			body.put("attempt_id", attemptId);
			body.put("recovery_secret", new String(recoverySecret, StandardCharsets.US_ASCII));
			body.put("description", description);
			request.uri(URI.create(base + "/v1/agents/enroll"))
				.header("Authorization", "Bearer " + enrollmentKey.trim())
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)));
		}
		final HttpResponse<String> response;
		try {
			response = httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
		} catch (IOException e) {
			throw new RetryableException(
				AgentStatus.CENTRAL_UNREACHABLE,
				"Central is unreachable (" + e.getClass().getSimpleName() + ")",
				null
			);
		}
		final int status = response.statusCode();
		if (status == 200 || status == 201) {
			return accept(response.body());
		}
		if (status == 429 || status >= 500) {
			throw new RetryableException(
				AgentStatus.CENTRAL_UNAVAILABLE,
				"Central answered " + status,
				response.headers().firstValue("Retry-After").flatMap(OpampHttpTransport::parseRetryAfter).orElse(null)
			);
		}
		final String code = errorCode(response.body());
		// Only the recovery's own refusal means "nothing to recover"; another 401 (an intermediary) is a refusal
		if (recover && status == 401 && "recovery_not_authorized".equals(code)) {
			log.info("Central has no answer to recover for enrollment attempt {}: enrolling again with it.", attemptId);
			return null;
		}
		if (status == 400 || status == 401 || status == 409 || status == 410) {
			throw refused(
				code,
				"Central refused the enrollment of this agent (" +
					status +
					" " +
					code +
					"): " +
					explain(code) +
					" No new identity is created."
			);
		}
		throw new RetryableException(AgentStatus.UNEXPECTED_ANSWER, "Central answered " + status + " " + code, MAX_BACKOFF);
	}

	/**
	 * Logs a refusal.
	 *
	 * @param reason  the status file's reason
	 * @param message what is logged, which never quotes a secret or an answer
	 * @return the refusal to throw
	 */
	private static RefusedException refused(final String reason, final String message) {
		log.error("{}", message);
		return new RefusedException(reason, message);
	}

	private static String explain(final String code) {
		return switch (Objects.requireNonNullElse(code, "")) {
			case "enrollment_not_authorized" ->
				"The enrollment key is not recognised, or its session is closed. " + NEW_COMMAND;
			case "enrollment_expired" -> "The enrollment key expired or was replaced. " + NEW_COMMAND;
			case "enrollment_limit_reached" -> "The installation session has no place left. " + NEW_COMMAND;
			case "idempotency_conflict", "attempt_closed" ->
				"The enrollment attempt cannot be resumed. " +
					"Delete the agent identity from the security directory, then: " +
					NEW_COMMAND;
			default -> NEW_COMMAND;
		};
	}

	private static EnrolledAgent accept(final String body) throws IOException {
		final JsonNode answer;
		try {
			answer = JSON.readTree(body);
		} catch (IOException e) {
			// Never its message, which may quote the answer
			throw new RetryableException(AgentStatus.UNEXPECTED_ANSWER, "Central answered a body that is not JSON", null);
		}
		if (answer == null) {
			throw new RetryableException(AgentStatus.UNEXPECTED_ANSWER, "Central answered an empty body", null);
		}
		final String agentUid = answer.path("agent_uid").asText("");
		final JsonNode secretNode = answer.path("client_secret");
		final String secret = secretNode.isTextual() ? secretNode.asText() : "";
		// The contract's RandomSecret: stored, a malformed one would leave the agent ready with a secret nothing accepts
		if (!RANDOM_SECRET.matcher(secret).matches()) {
			throw new RetryableException(AgentStatus.UNEXPECTED_ANSWER, "Central answered no valid client secret", null);
		}
		try {
			if (!UUID.fromString(agentUid).toString().equals(agentUid)) {
				throw new IllegalArgumentException();
			}
		} catch (IllegalArgumentException e) {
			throw new RetryableException(
				AgentStatus.UNEXPECTED_ANSWER,
				"Central answered an agent uid that is not a canonical UUID",
				null
			);
		}
		return new EnrolledAgent(agentUid, secret.toCharArray(), answer.get("bootstrap"));
	}

	/**
	 * @param body an error answer
	 * @return its {@code code} when it is one of the contract's, else {@code "unknown"}: an answer may echo anything,
	 *         a secret included, and only these are ever logged
	 */
	private static String errorCode(final String body) {
		try {
			final JsonNode answer = JSON.readTree(body);
			// An empty body reads as no node at all
			final String code = answer == null ? "" : answer.path("code").asText("");
			return ERROR_CODES.contains(code) ? code : "unknown";
		} catch (IOException e) {
			return "unknown";
		}
	}

	/**
	 * Keeps a declared value within what Central accepts: printable ASCII without a space, or, for an identifier,
	 * lower-case letters, digits, {@code _} and {@code -}.
	 *
	 * @param value      the value
	 * @param identifier whether it is an identifier
	 * @param maxLength  its maximum length
	 * @param fallback   the value when nothing is left
	 * @return the cleaned value
	 */
	static String clean(final String value, final boolean identifier, final int maxLength, final String fallback) {
		if (value == null) {
			return fallback;
		}
		final String source = identifier ? value.toLowerCase(Locale.ROOT) : value;
		final String cleaned = source.replaceAll(identifier ? "[^a-z0-9_-]" : "[^!-~]", identifier ? "_" : "-");
		final String bounded = cleaned.length() > maxLength ? cleaned.substring(0, maxLength) : cleaned;
		return bounded.isEmpty() ? fallback : bounded;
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
