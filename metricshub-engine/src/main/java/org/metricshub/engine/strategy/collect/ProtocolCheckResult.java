package org.metricshub.engine.strategy.collect;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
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

import java.util.Optional;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * The outcome of the health checks of one protocol extension on one host: whether the service answers
 * (connectivity) and whether it accepts the credentials (authentication).
 *
 * @param connectivity             Whether the service answers, {@code null} when there is no verdict
 * @param authentication           Whether the credentials are accepted, {@code null} when there is no verdict
 * @param connectivityTimeMillis   The duration of the call that produced the connectivity, in milliseconds
 * @param authenticationTimeMillis The duration of the call that produced the authentication, in milliseconds,
 *                                 {@code null} when there is no authentication verdict
 */
public record ProtocolCheckResult(
	Boolean connectivity,
	Boolean authentication,
	long connectivityTimeMillis,
	Long authenticationTimeMillis
) {
	/**
	 * No verdict at all: nothing is reported for this protocol.
	 */
	private static final ProtocolCheckResult NONE = new ProtocolCheckResult(null, null, 0, null);

	/**
	 * Runs the checks of the given extension:
	 * <ul>
	 * <li>{@link IProtocolExtension#checkConnectivity(TelemetryManager)} first;</li>
	 * <li>when it has no verdict, {@link IProtocolExtension#checkProtocol(TelemetryManager)} reports the
	 * connectivity (legacy meaning) and there is no authentication verdict;</li>
	 * <li>when the service does not answer, the credentials are not sent;</li>
	 * <li>when it answers, {@link IProtocolExtension#checkProtocol(TelemetryManager)} reports the authentication.</li>
	 * </ul>
	 * A check cut short by a cancellation reports nothing.
	 *
	 * @param extension        The protocol extension to check
	 * @param telemetryManager The telemetry manager of the host
	 * @return The verdicts, never {@code null}
	 */
	public static ProtocolCheckResult check(final IProtocolExtension extension, final TelemetryManager telemetryManager) {
		long startTime = System.currentTimeMillis();
		final Optional<Boolean> answers = extension.checkConnectivity(telemetryManager);
		if (ThreadHelper.isCancelled()) {
			return NONE;
		}

		if (answers.isEmpty()) {
			startTime = System.currentTimeMillis();
			final Boolean connectivity = extension.checkProtocol(telemetryManager).orElse(null);
			final long responseTime = System.currentTimeMillis() - startTime;
			return ThreadHelper.isCancelled() ? NONE : new ProtocolCheckResult(connectivity, null, responseTime, null);
		}

		final long responseTime = System.currentTimeMillis() - startTime;
		if (Boolean.FALSE.equals(answers.get())) {
			return new ProtocolCheckResult(false, null, responseTime, null);
		}

		startTime = System.currentTimeMillis();
		final Boolean authentication = extension.checkProtocol(telemetryManager).orElse(null);
		final Long authenticationTime = authentication == null ? null : System.currentTimeMillis() - startTime;
		return ThreadHelper.isCancelled()
			? NONE
			: new ProtocolCheckResult(true, authentication, responseTime, authenticationTime);
	}
}
