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

/**
 * A Central setting the agent cannot start with: {@code central.auth}, or a file of the security directory. Its
 * message names the key or the file to fix and never quotes a value, so the agent status file may show it
 * ({@link AgentStatus#startupFailed(Throwable)}).
 */
public class CentralConfigurationException extends IllegalStateException {

	private static final long serialVersionUID = 1L;

	/**
	 * The reason code of the agent status file, one of {@link AgentStatus}'s.
	 */
	private final String reason;

	/**
	 * @param reason  the reason code of the agent status file
	 * @param message what to fix, never quoting a value
	 */
	public CentralConfigurationException(final String reason, final String message) {
		super(message);
		this.reason = reason;
	}

	/**
	 * @param reason  the reason code of the agent status file
	 * @param message what to fix, never quoting a value
	 * @param cause   the cause
	 */
	public CentralConfigurationException(final String reason, final String message, final Throwable cause) {
		super(message, cause);
		this.reason = reason;
	}

	/**
	 * @return the reason code of the agent status file
	 */
	public String getReason() {
		return reason;
	}
}
