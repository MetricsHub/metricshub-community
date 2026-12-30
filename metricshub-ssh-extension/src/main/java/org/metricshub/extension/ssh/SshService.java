package org.metricshub.extension.ssh;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub SSH Extension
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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.DEFAULT_LOCK_TIMEOUT;
import static org.springframework.util.Assert.isTrue;

import java.io.File;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.common.exception.ClientRuntimeException;
import org.metricshub.engine.common.exception.ControlledSshException;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.common.helpers.ThreadHelper.StartGate;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.RequestStats;
import org.metricshub.engine.telemetry.SshSemaphoreFactory;

/**
 * Service that sends SSH requests, each one under a permit of the host.
 *
 * <p>Intended to be used as an instance so that it can be injected and mocked in tests.
 */
@NoArgsConstructor
public class SshService {

	private static final String NEGATIVE_TIMEOUT = "timeout mustn't be negative nor zero.";

	/**
	 * A call of an SSH request: {@link #runSshCommand(String, String, SshConfiguration, long, List, String, DeviceKind)}
	 * or {@link #checkSshConnection(String, SshConfiguration, long)}.
	 */
	@FunctionalInterface
	public interface SshCommandCall {
		/**
		 * Runs the SSH request.
		 *
		 * @return The output of the command, {@code null} for a connection check.
		 * @throws ClientException        When the SSH request fails.
		 * @throws InterruptedException   When the wait for an SSH permit is interrupted.
		 * @throws ControlledSshException When no SSH permit could be obtained.
		 */
		String run() throws ClientException, InterruptedException, ControlledSshException;
	}

	/**
	 * Runs an SSH command and records its outcome as an {@value SshExtension#SSH_IDENTIFIER} request: completed
	 * when it returns, whatever the exit status (command data); timeout or failed for a {@link ClientException},
	 * according to its causes. The wait for an SSH permit ({@link ControlledSshException},
	 * {@link InterruptedException}) sends nothing and records nothing.
	 *
	 * @param requestStats The request statistics of the monitored resource, {@code null} to record nothing.
	 * @param call         The call of the SSH command.
	 * @return The result of the call.
	 * @throws ClientException        When the SSH request fails.
	 * @throws InterruptedException   When the wait for an SSH permit is interrupted.
	 * @throws ControlledSshException When no SSH permit could be obtained.
	 */
	public static String recordSshCommand(final RequestStats requestStats, final SshCommandCall call)
		throws ClientException, InterruptedException, ControlledSshException {
		final String result;
		try {
			result = call.run();
		} catch (final ClientException e) {
			recordRequest(requestStats, SshExtension.SSH_IDENTIFIER, RequestOutcome.of(e));
			throw e;
		}
		recordRequest(requestStats, SshExtension.SSH_IDENTIFIER, RequestOutcome.COMPLETED);
		return result;
	}

	/**
	 * Records the outcome of one request attempt, unless there is no monitored resource.
	 *
	 * @param requestStats  The request statistics of the monitored resource, {@code null} to record nothing.
	 * @param operationType The protocol label: {@value SshExtension#SSH_IDENTIFIER} or
	 *                      {@value SshExtension#OS_COMMAND_IDENTIFIER}.
	 * @param outcome       The terminal state of the attempt.
	 */
	public static void recordRequest(
		final RequestStats requestStats,
		final String operationType,
		final RequestOutcome outcome
	) {
		if (requestStats != null) {
			requestStats.record(operationType, outcome);
		}
	}

	/**
	 * Run an SSH command, checking if it can be executed on localhost or remotely.
	 *
	 * @param command           The SSH command to be executed.
	 * @param hostname          The hostname of the remote machine.
	 * @param sshConfiguration  The SSH configuration including username, password, and private key.
	 * @param timeout           The timeout for the command execution in seconds.
	 * @param localFiles        List of local files required for the remote execution.
	 * @param noPasswordCommand The command with password masked (if present).
	 * @return The result of the SSH command execution.
	 * @throws ClientException          When an error occurs during Client execution, an interrupt of the running
	 *                                  command included.
	 * @throws InterruptedException    When the thread is interrupted before the command started.
	 * @throws ControlledSshException   When there's an issue with controlled SSH execution.
	 */
	public String runSshCommand(
		@NonNull final String command,
		@NonNull final String hostname,
		@NonNull final SshConfiguration sshConfiguration,
		final long timeout,
		final List<File> localFiles,
		final String noPasswordCommand,
		final DeviceKind hostType
	) throws ClientException, InterruptedException, ControlledSshException {
		isTrue(timeout > 0, NEGATIVE_TIMEOUT);
		return runSshRequest(
			hostname,
			() -> SshRequestExecutor.runRemoteSshCommand(
				hostname,
				sshConfiguration.getUsername(),
				sshConfiguration.getPassword(),
				sshConfiguration.getPrivateKey() == null ? null : new File(sshConfiguration.getPrivateKey()),
				command,
				timeout,
				sshConfiguration.getPort(),
				localFiles,
				noPasswordCommand,
				hostType
			)
		);
	}

	/**
	 * Checks that the SSH server of the host answers: connects to it (version and key exchange) without sending any
	 * credentials, then disconnects.
	 *
	 * @param hostname         The hostname of the remote machine.
	 * @param sshConfiguration The SSH configuration, for its port.
	 * @param timeout          The timeout of the connection in seconds.
	 * @throws ClientException        When the SSH server does not answer, an interrupt of the connection included.
	 * @throws InterruptedException   When the thread is interrupted before the connection started.
	 * @throws ControlledSshException When no SSH permit could be obtained.
	 */
	public void checkSshConnection(
		@NonNull final String hostname,
		@NonNull final SshConfiguration sshConfiguration,
		final long timeout
	) throws ClientException, InterruptedException, ControlledSshException {
		isTrue(timeout > 0, NEGATIVE_TIMEOUT);
		runSshRequest(hostname, () -> {
			SshRequestExecutor.checkSshConnection(hostname, sshConfiguration, timeout);
			return null;
		});
	}

	/**
	 * Sends an SSH request under the SSH permits of the host (see
	 * {@link #runControlledSshCommand(Supplier, String, int)}).
	 *
	 * @param hostname The hostname of the remote machine.
	 * @param request  The SSH request, which may throw a {@link ClientException}.
	 * @return The result of the request.
	 * @throws ClientException        When the request fails, an interrupt of the request that was sent included.
	 * @throws InterruptedException   When the thread is interrupted before the request started.
	 * @throws ControlledSshException When no SSH permit could be obtained.
	 */
	String runSshRequest(final String hostname, final SshCommandCall request) throws ClientException,
		InterruptedException, ControlledSshException {
		// Started once the permit is obtained: an interrupt that follows cuts short a request that was sent, one that
		// wins the race sends nothing
		final StartGate sent = new StartGate();
		try {
			return runControlledSshCommand(() -> {
				if (!sent.start()) {
					throw new CancellationException("Interrupted before the SSH request was sent");
				}
				try {
					return request.run();
				} catch (ClientException e) {
					throw new ClientRuntimeException(e);
				} catch (InterruptedException | ControlledSshException e) {
					// Not thrown by an SSH request: only the wait for a permit throws them
					throw new IllegalStateException(e);
				}
			}, hostname, DEFAULT_LOCK_TIMEOUT);
		} catch (final ClientRuntimeException e) {
			throw (ClientException) e.getCause();
		} catch (final InterruptedException e) {
			if (!sent.abandon()) {
				// The request was cut short (a timeout), not the wait for a permit; the interrupt status is kept
				throw new ClientException(String.format("Hostname %s - SSH request interrupted.", hostname), e);
			}
			throw e;
		}
	}

	/**
	 * Run a controlled SSH command, checking if a permit can be obtained from the semaphore before running the command.
	 *
	 * @param <T>         The type of result expected from the executable.
	 * @param executable  The executable to be run.
	 * @param hostname    The hostname of the remote machine.
	 * @param timeout     The timeout for obtaining a semaphore permit in seconds.
	 * @return The result of the executable.
	 * @throws InterruptedException    When the thread is interrupted before or during execution: the caller returns at
	 *                                 once, its interrupt status kept.
	 * @throws ControlledSshException   When there's an issue with controlled SSH execution.
	 */
	<T> T runControlledSshCommand(Supplier<T> executable, String hostname, int timeout) throws InterruptedException,
		ControlledSshException {
		final Semaphore semaphore = SshSemaphoreFactory.getInstance().createOrGetSempahore(hostname);

		// The permit is taken and released by the thread doing the SSH I/O, which goes on after an interrupt: an
		// interrupted caller returns at once, the session ends on its own and holds its permit until then
		try {
			return ThreadHelper.executeInterruptibly(() -> {
				if (!semaphore.tryAcquire(timeout, TimeUnit.SECONDS)) {
					throw new ControlledSshException(
						String.format("Failed to run SSH command on %s. Timed out trying to get ssh semaphore permit.", hostname)
					);
				}
				try {
					return executable.get();
				} finally {
					semaphore.release();
				}
			});
		} catch (InterruptedException e) {
			// The job deadline expired or the job was cancelled: keep the interrupt so that the engine stops the job
			Thread.currentThread().interrupt();
			throw e;
		} catch (ExecutionException e) {
			final Throwable cause = e.getCause();
			if (cause instanceof ControlledSshException controlledSshException) {
				throw controlledSshException;
			}
			if (cause instanceof Error error) {
				throw error;
			}
			// A RuntimeException (ClientRuntimeException), the only other exception of a Supplier
			throw (RuntimeException) cause;
		}
	}
}
