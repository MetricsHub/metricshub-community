package org.metricshub.engine.strategy.detection;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2025 MetricsHub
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

import java.util.Objects;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;

/**
 * Represents the result of a criterion test, including information about success, failure, or errors.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class CriterionTestResult {

	/**
	 * The separator between the cells of a row in the result of a criterion that runs a query: the rows are
	 * serialized as lines of cells, and the expected result is matched against that text.
	 */
	public static final String RESULT_SEPARATOR = ";";

	/**
	 * Displayed instead of the answer of a passed criterion that verifies the credentials.
	 */
	static final String HIDDEN_ANSWER = "Answer hidden: it may contain a session token";

	private String result;

	private boolean success;

	private String message;

	private Throwable exception;

	private Criterion criterion;

	/**
	 * The authentication verdict of a criterion that verifies the credentials: {@code true} when they are accepted,
	 * {@code false} when they are refused, {@code null} without a verdict (no such criterion, or no answer).
	 */
	private Boolean authentication;

	/**
	 * The protocol whose credentials the verdict or the refusal is about, as <code>metricshub.host.up</code> names it.
	 * The extension that processed the criterion sets it with them: the engine names no protocol.
	 */
	private String authenticationProtocol;

	/**
	 * Whether the device refused the credentials of a criterion that verifies them, as opposed to any other failure
	 * (for HTTP, a 401 or a 403), as the extension that processed it tells: only such a refusal gives the host-level
	 * authentication 0 of automatic detection.
	 */
	private boolean credentialsRefused;

	/**
	 * Creates an empty criterion test result.
	 *
	 * @return A new {@link CriterionTestResult} instance.
	 */
	public static CriterionTestResult empty() {
		return CriterionTestResult.builder().build();
	}

	/**
	 * Create a detection failure report.
	 * <br>
	 *
	 * @param criterion The failed criterion
	 * @param result    Its result (that doesn't match with the criterion)
	 * @return a new {@link CriterionTestResult} instance
	 */
	public static CriterionTestResult failure(final Criterion criterion, final String result) {
		final String message = String.format(
			"%s test ran but failed:\n%s\n\nActual result:\n%s",
			criterion.getClass().getSimpleName(),
			criterion.toString(),
			result
		);
		return CriterionTestResult.builder().success(false).message(message).result(result).criterion(criterion).build();
	}

	/**
	 * Create a detection error report.
	 * <br>
	 *
	 * @param criterion The failed criterion
	 * @param reason    The reason why it failed
	 * @param t         the Exception that made the test fail
	 * @return a new {@link CriterionTestResult} instance
	 */
	public static CriterionTestResult error(Criterion criterion, String reason, Throwable t) {
		String message;
		if (criterion == null) {
			message = "Error with a <null> Criterion: " + reason;
		} else {
			message = String.format(
				"Error in %s test:\n%s\n\n%s",
				criterion.getClass().getSimpleName(),
				criterion.toString(),
				reason
			);
		}
		return CriterionTestResult.builder().success(false).message(message).exception(t).criterion(criterion).build();
	}

	/**
	 * Create a detection error report.
	 * <br>
	 *
	 * @param criterion The failed criterion
	 * @param reason    The reason why it failed
	 * @return a new {@link CriterionTestResult} instance
	 */
	public static CriterionTestResult error(final Criterion criterion, final String reason) {
		return error(criterion, reason, null);
	}

	/**
	 * Create a detection error report.
	 * <br>
	 *
	 * @param criterion The failed criterion
	 * @param t         the Exception that made the test fail
	 * @return a new {@link CriterionTestResult} instance
	 */
	public static CriterionTestResult error(final Criterion criterion, final Throwable t) {
		final StringBuilder messageBuilder = new StringBuilder();
		messageBuilder.append(t.getClass().getSimpleName()).append(": ").append(t.getMessage());
		Throwable cause = t.getCause();
		if (cause != null) {
			messageBuilder.append("\nCaused by ")
				.append(cause.getClass().getSimpleName())
				.append(": ")
				.append(cause.getMessage());
		} else {
			cause = t;
		}
		return error(criterion, messageBuilder.toString(), cause);
	}

	/**
	 * Create a successful detection report.
	 * <br>
	 *
	 * @param criterion The criterion that was fulfilled
	 * @param result    Its result
	 * @return a new {@link CriterionTestResult} instance
	 */
	public static CriterionTestResult success(final Criterion criterion, final String result) {
		final String message = String.format(
			"%s test succeeded:\n%s\n\nResult: %s",
			criterion.getClass().getSimpleName(),
			criterion.toString(),
			result
		);

		return CriterionTestResult.builder().success(true).message(message).result(result).criterion(criterion).build();
	}

	/**
	 * Formats and displays the criterion message in a structured, readable format.
	 * The output includes information about the executed criterion, its details,
	 * the result, and an additional message, each presented in distinct sections. The answer of a passed criterion that
	 * verifies the credentials is hidden, in the message too: the answer of a login is a session token.
	 * @return a formatted string that displays the criterion name, details, result, and message.
	 */
	public String displayCriterionMessage() {
		final boolean hidden = success && criterion.isAuthenticationCheck();
		return String.format(
			"Executed %s Criterion:\n" +
				"%s\n" +
				"\n" +
				"Result:\n" +
				"%s\n" +
				"\n" +
				"Message:\n" +
				"====================================\n" +
				"%s\n" +
				"====================================\n" +
				"\n",
			criterion.getClass().getSimpleName(),
			criterion.toString(),
			hidden ? HIDDEN_ANSWER : Objects.requireNonNullElse(result, "N/A"),
			hidden ? "The authentication check succeeded." : Objects.requireNonNullElse(message, "N/A")
		);
	}
}
