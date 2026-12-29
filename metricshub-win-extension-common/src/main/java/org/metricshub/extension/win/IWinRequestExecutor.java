package org.metricshub.extension.win;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Win Extension Common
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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.WMI_DEFAULT_NAMESPACE;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import lombok.NonNull;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.RequestStats;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.tool.ToolTable;
import org.slf4j.LoggerFactory;

/**
 * Interface defining the contract for executing Windows Management Instrumentation (WMI) requests
 * on a specified host.
 */
public interface IWinRequestExecutor {
	/**
	 * WMI invalid class error message.
	 */
	String WBEM_E_INVALID_CLASS = "WBEM_E_INVALID_CLASS";
	/**
	 * WMI invalid namespace error message.
	 */
	String WBEM_E_INVALID_NAMESPACE = "WBEM_E_INVALID_NAMESPACE";
	/**
	 * WMI error message when the WMI repository is corrupted.
	 */
	String WBEM_E_NOT_FOUND = "WBEM_E_NOT_FOUND";
	/**
	 * The WQL query of the authentication check of WMI and WinRM, in {@code root\cimv2}: every Windows host has this
	 * class.
	 */
	String WQL_TEST_QUERY = "SELECT Name FROM Win32_ComputerSystem";

	/**
	 * The current time of a Windows host, in UTC
	 */
	String UTC_TIME_QUERY = "SELECT Year,Month,Day,Hour,Minute,Second FROM Win32_UTCTime";

	/**
	 * Execute a WMI query
	 *
	 * @param hostname              The hostname of the device where the WMI service is running (<code>null</code> for localhost)
	 * @param winConfiguration      Windows Protocol configuration (credentials, timeout). E.g. WMI or WinRm.
	 * @param query                 The WQL to execute.
	 * @param namespace             The WMI namespace where all the classes reside.
	 * @param recordOutputDirectory The directory for recording the query result, or {@code null} to skip recording.
	 * @param requestStats          The request statistics of the monitored resource, where the outcome of the
	 *                              request is counted, or {@code null} to count nothing.
	 * @return A list of rows, where each row is represented as a list of strings.
	 * @throws ClientException when anything goes wrong (details in cause).
	 */
	List<List<String>> executeWmi(
		String hostname,
		@NonNull IWinConfiguration winConfiguration,
		@NonNull String query,
		String namespace,
		String recordOutputDirectory,
		RequestStats requestStats
	) throws ClientException;

	/**
	 * Assess whether an exception (or any of its causes) is simply an error saying that the
	 * requested namespace of class doesn't exist, which is considered okay.
	 * <br>
	 *
	 * @param t Throwable to verify.
	 * @return whether specified exception is acceptable while performing namespace detection.
	 */
	boolean isAcceptableException(Throwable t);

	/**
	 * Whether an exception (or any of its causes) says that the host refused the configured credentials. Sending them
	 * again would only be refused again, and count toward the lockout of the account.
	 *
	 * @param t Throwable to verify.
	 * @return {@code true} only when the host refused the configured account (wrong password, locked, disabled, or not
	 *         allowed to use the service); {@code false} by default.
	 */
	default boolean isAuthenticationRefused(final Throwable t) {
		return false;
	}

	/**
	 * Checks the configured credentials with the {@link #WQL_TEST_QUERY}, counted in the request statistics of the
	 * host.
	 *
	 * @param hostname         The hostname of the device where the WMI or WinRM service is running.
	 * @param winConfiguration Windows Protocol configuration (credentials, timeout). E.g. WMI or WinRm.
	 * @param telemetryManager The telemetry manager of the host.
	 * @return {@code Optional.of(true)} when the query answers, or fails with an acceptable error (the class or the
	 *         namespace is missing: the session was authenticated), {@code Optional.of(false)} when the credentials are
	 *         refused ({@link #isAuthenticationRefused(Throwable)}), {@code Optional.empty()} on any other error.
	 */
	default Optional<Boolean> checkWqlCredentials(
		final String hostname,
		@NonNull final IWinConfiguration winConfiguration,
		@NonNull final TelemetryManager telemetryManager
	) {
		try {
			executeWmi(
				hostname,
				winConfiguration,
				WQL_TEST_QUERY,
				WMI_DEFAULT_NAMESPACE,
				telemetryManager.getRecordOutputDirectory(),
				telemetryManager.getRequestStats()
			);
			return Optional.of(true);
		} catch (Exception e) {
			if (isAcceptableException(e)) {
				return Optional.of(true);
			}
			LoggerFactory.getLogger(IWinRequestExecutor.class)
				.debug("Hostname {} - The WQL query of the authentication check failed:", hostname, e);
			return isAuthenticationRefused(e) ? Optional.of(false) : Optional.empty();
		}
	}

	/**
	 * Perform a Windows remote command query, either WinRM or WMI.
	 * <br>
	 *
	 * @param hostname         The hostname of the device where the WMI or WinRm service is running.
	 * @param winConfiguration Windows Protocol configuration (credentials, timeout). E.g. WMI or WinRm.
	 * @param command          Windows remote command to execute.
	 * @param timeout          The timeout of the command in seconds, or {@code null} for the timeout of the configuration.
	 * @param embeddedFiles    The list of embedded files used in the wql remote command query.
	 * @param requestStats     The request statistics of the monitored resource, where the outcome of the
	 *                         command is counted, or {@code null} to count nothing.
	 * @return A {@link String} value resulting from the execution of the query.
	 * @throws ClientException when anything wrong happens.
	 */
	String executeWinRemoteCommand(
		String hostname,
		IWinConfiguration winConfiguration,
		String command,
		Long timeout,
		List<String> embeddedFiles,
		RequestStats requestStats
	) throws ClientException;

	/**
	 * Execute a WQL query and name the columns of its result, for the CLI and the MCP tools:
	 * the columns are the properties the query selects, or no name when it selects {@code *}.
	 * No monitored resource is involved, so the request is not counted.
	 *
	 * @param hostname         The hostname of the device where the WMI service is running.
	 * @param winConfiguration Windows Protocol configuration (credentials, timeout). E.g. WMI or WinRm.
	 * @param query            The WQL to execute.
	 * @param namespace        The WMI namespace where all the classes reside; {@code null} for {@code root\cimv2}.
	 * @return The result as a table.
	 * @throws ClientException when anything goes wrong (details in cause).
	 */
	default ToolTable executeWqlQuery(
		final String hostname,
		@NonNull final IWinConfiguration winConfiguration,
		@NonNull final String query,
		final String namespace
	) throws ClientException {
		return ToolTable.ofQuery(
			query,
			executeWmi(hostname, winConfiguration, query, namespace == null ? WMI_DEFAULT_NAMESPACE : namespace, null, null)
		);
	}

	/**
	 * Reads the current time of a Windows host, from <code>Win32_UTCTime</code>.
	 *
	 * @param hostname         The hostname of the device where the WMI service is running.
	 * @param winConfiguration Windows Protocol configuration (credentials, timeout). E.g. WMI or WinRm.
	 * @param requestStats     The request statistics of the monitored resource, or {@code null} for a tool.
	 * @return the time of the host in seconds since the epoch, empty when the query fails.
	 */
	default Optional<Long> readHostTime(
		final String hostname,
		@NonNull final IWinConfiguration winConfiguration,
		final RequestStats requestStats
	) {
		try {
			final List<String> row = executeWmi(
				hostname,
				winConfiguration,
				UTC_TIME_QUERY,
				WMI_DEFAULT_NAMESPACE,
				null,
				requestStats
			).get(0);
			return Optional.of(
				LocalDateTime.of(
					Integer.parseInt(row.get(0)),
					Integer.parseInt(row.get(1)),
					Integer.parseInt(row.get(2)),
					Integer.parseInt(row.get(3)),
					Integer.parseInt(row.get(4)),
					Integer.parseInt(row.get(5))
				).toEpochSecond(ZoneOffset.UTC)
			);
		} catch (Exception e) {
			return Optional.empty();
		}
	}

	/**
	 * Count the outcome of one request attempt, when there is a monitored resource to count it for.
	 *
	 * @param requestStats The request statistics of the monitored resource, or {@code null} to count nothing.
	 * @param protocol     The protocol label, exported as the {@code operation_type} attribute.
	 * @param outcome      The terminal state of the attempt.
	 */
	static void record(final RequestStats requestStats, final String protocol, final RequestOutcome outcome) {
		if (requestStats != null) {
			requestStats.record(protocol, outcome);
		}
	}

	/**
	 * Whether this error message is an acceptable WMI COM error.
	 *
	 * @param errorMessage string value representing the message of the WMI COM exception
	 * @return boolean value
	 */
	static boolean isAcceptableWmiComError(final String errorMessage) {
		return (errorMessage != null &&
		// @formatter:off
			(
				errorMessage.contains(WBEM_E_NOT_FOUND) ||
				errorMessage.contains(WBEM_E_INVALID_NAMESPACE) ||
				errorMessage.contains(WBEM_E_INVALID_CLASS)
			)
			// @formatter:on
		);
	}
}
