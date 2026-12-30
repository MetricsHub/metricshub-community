package org.metricshub.opamp.client;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub OpAMP Client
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

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.function.Supplier;
import lombok.Builder;
import lombok.NonNull;
import lombok.Value;

/**
 * Immutable settings of the OpAMP client.
 */
@Value
@Builder(setterPrefix = "with")
public class OpampClientSettings {

	/**
	 * Default interval between two OpAMP polls.
	 */
	public static final Duration DEFAULT_POLL_INTERVAL = Duration.ofSeconds(30);

	/**
	 * Default timeout of one OpAMP HTTP exchange.
	 */
	public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(10);

	/**
	 * Default maximum backoff delay between reconnection attempts: once the server is back, every client polls
	 * again within this delay (the retry schedule jitters it into [delay/2, delay]).
	 */
	public static final Duration DEFAULT_MAX_BACKOFF = Duration.ofMinutes(2);

	/**
	 * The OpAMP server endpoint (e.g. {@code https://opamp.example.com/v1/opamp}).
	 */
	@NonNull
	URI endpoint;

	/**
	 * Headers sent with every OpAMP request (e.g. {@code Authorization}).
	 */
	@Builder.Default
	Map<String, String> headers = Map.of();

	/**
	 * Computes the headers of each OpAMP request, when the credential changes while the client runs (a renewed
	 * token); {@code null} to send {@link #headers}. Evaluated for every POST: an exception it throws is a transport
	 * failure, retried with the backoff.
	 */
	Supplier<Map<String, String>> headersSupplier;

	/**
	 * Runs when the server answers {@code 401}, so the owner of the credential can drop it (no-op by default). The
	 * next attempt follows the server's {@code Retry-After} without growing the backoff; a second {@code 401} in a
	 * row follows the normal backoff.
	 */
	@Builder.Default
	Runnable onUnauthorized = () -> {};

	/**
	 * Path to a PEM file containing the trusted certificate used to verify the server's TLS
	 * credentials; {@code null} to use the system trust store.
	 */
	String certificateFile;

	/**
	 * Interval between two OpAMP polls.
	 */
	@Builder.Default
	Duration pollInterval = DEFAULT_POLL_INTERVAL;

	/**
	 * Timeout of one OpAMP HTTP exchange.
	 */
	@Builder.Default
	Duration requestTimeout = DEFAULT_REQUEST_TIMEOUT;

	/**
	 * Maximum backoff delay between reconnection attempts.
	 */
	@Builder.Default
	Duration maxBackoff = DEFAULT_MAX_BACKOFF;

	/**
	 * File in which the agent {@code instance_uid} is persisted.
	 */
	@NonNull
	Path instanceUidFile;

	/**
	 * Whether the client reports the agent health ({@code ReportsHealth} capability).
	 */
	@Builder.Default
	boolean reportHealth = true;

	/**
	 * Whether a {@code new_instance_uid} sent by the server is adopted. Off when the uid is assigned elsewhere (an
	 * agent enrolled into Central): the server's one is then refused and logged.
	 */
	@Builder.Default
	boolean acceptsNewInstanceUid = true;

	/**
	 * Creates the settings, storing an immutable copy of the headers so a caller-supplied mutable
	 * map can neither be mutated after construction (silently dropping authentication from later
	 * requests) nor be mutated concurrently while a request iterates it.
	 *
	 * @param endpoint        the OpAMP server endpoint
	 * @param headers         the headers sent with every request; {@code null} means none
	 * @param headersSupplier computes the headers of each request instead, or {@code null}
	 * @param onUnauthorized  runs when the server answers {@code 401}; {@code null} means nothing
	 * @param certificateFile the trusted certificate (PEM) path, or {@code null}
	 * @param pollInterval    the interval between two polls
	 * @param requestTimeout  the timeout of one HTTP exchange
	 * @param maxBackoff      the maximum backoff delay
	 * @param instanceUidFile the file persisting the agent instance UID
	 * @param reportHealth    whether the agent health is reported
	 * @param acceptsNewInstanceUid whether a {@code new_instance_uid} sent by the server is adopted
	 */
	public OpampClientSettings(
		@NonNull final URI endpoint,
		final Map<String, String> headers,
		final Supplier<Map<String, String>> headersSupplier,
		final Runnable onUnauthorized,
		final String certificateFile,
		final Duration pollInterval,
		final Duration requestTimeout,
		final Duration maxBackoff,
		@NonNull final Path instanceUidFile,
		final boolean reportHealth,
		final boolean acceptsNewInstanceUid
	) {
		this.endpoint = endpoint;
		this.headers = headers == null ? Map.of() : Map.copyOf(headers);
		this.headersSupplier = headersSupplier;
		this.onUnauthorized = onUnauthorized == null ? () -> {} : onUnauthorized;
		this.certificateFile = certificateFile;
		this.pollInterval = pollInterval;
		this.requestTimeout = requestTimeout;
		this.maxBackoff = maxBackoff;
		this.instanceUidFile = instanceUidFile;
		this.reportHealth = reportHealth;
		this.acceptsNewInstanceUid = acceptsNewInstanceUid;
	}

	/**
	 * Creates the settings adopting a {@code new_instance_uid} sent by the server, as before that choice existed.
	 *
	 * @param endpoint        the OpAMP server endpoint
	 * @param headers         the headers sent with every request; {@code null} means none
	 * @param headersSupplier computes the headers of each request instead, or {@code null}
	 * @param onUnauthorized  runs when the server answers {@code 401}; {@code null} means nothing
	 * @param certificateFile the trusted certificate (PEM) path, or {@code null}
	 * @param pollInterval    the interval between two polls
	 * @param requestTimeout  the timeout of one HTTP exchange
	 * @param maxBackoff      the maximum backoff delay
	 * @param instanceUidFile the file persisting the agent instance UID
	 * @param reportHealth    whether the agent health is reported
	 */
	public OpampClientSettings(
		@NonNull final URI endpoint,
		final Map<String, String> headers,
		final Supplier<Map<String, String>> headersSupplier,
		final Runnable onUnauthorized,
		final String certificateFile,
		final Duration pollInterval,
		final Duration requestTimeout,
		final Duration maxBackoff,
		@NonNull final Path instanceUidFile,
		final boolean reportHealth
	) {
		this(
			endpoint,
			headers,
			headersSupplier,
			onUnauthorized,
			certificateFile,
			pollInterval,
			requestTimeout,
			maxBackoff,
			instanceUidFile,
			reportHealth,
			true
		);
	}

	/**
	 * Creates the settings without a headers supplier nor a {@code 401} hook, as before they existed.
	 *
	 * @param endpoint        the OpAMP server endpoint
	 * @param headers         the headers sent with every request; {@code null} means none
	 * @param certificateFile the trusted certificate (PEM) path, or {@code null}
	 * @param pollInterval    the interval between two polls
	 * @param requestTimeout  the timeout of one HTTP exchange
	 * @param maxBackoff      the maximum backoff delay
	 * @param instanceUidFile the file persisting the agent instance UID
	 * @param reportHealth    whether the agent health is reported
	 */
	public OpampClientSettings(
		@NonNull final URI endpoint,
		final Map<String, String> headers,
		final String certificateFile,
		final Duration pollInterval,
		final Duration requestTimeout,
		final Duration maxBackoff,
		@NonNull final Path instanceUidFile,
		final boolean reportHealth
	) {
		this(
			endpoint,
			headers,
			null,
			null,
			certificateFile,
			pollInterval,
			requestTimeout,
			maxBackoff,
			instanceUidFile,
			reportHealth
		);
	}

	/**
	 * @return the headers of the request about to be sent, an immutable snapshot: the supplier's current value when
	 *         one is set ({@code null} meaning none), the static headers otherwise
	 */
	public Map<String, String> currentHeaders() {
		if (headersSupplier == null) {
			return headers;
		}
		final Map<String, String> current = headersSupplier.get();
		return current == null ? Map.of() : Map.copyOf(current);
	}
}
