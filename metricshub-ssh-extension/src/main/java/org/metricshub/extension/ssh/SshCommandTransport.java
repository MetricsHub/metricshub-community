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

import io.opentelemetry.instrumentation.annotations.SpanAttribute;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.strategy.command.Command;
import org.metricshub.engine.strategy.command.CommandSettings;
import org.metricshub.engine.strategy.command.CommandTransport;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * Runs the commands of one job over SSH. They share one connection, opened by the first command: each command only opens
 * a channel. The parallel commands wait for that connection instead of opening theirs, which also sends the credentials
 * once.
 * <p>
 * A server may not accept this: a command whose channel does not open, or that the end of another command disconnects,
 * runs on a connection of its own, as if nothing were shared. The commands of a destructive tool always do: they must not
 * be sent twice, and they may cut the connection themselves.
 */
@Slf4j
@RequiredArgsConstructor
class SshCommandTransport implements CommandTransport {

	/**
	 * How long to wait for jsch to report a lost connection, once it closed the channels, in milliseconds
	 */
	private static final int DISCONNECTION_DELAY = 200;

	private final SshService sshService;
	private final TelemetryManager telemetryManager;

	/**
	 * The connection that the next command uses, <code>null</code> when it has to open one
	 */
	private Connection shared;

	/**
	 * Whether the commands share a connection: until the job ends, or the server disconnects a command
	 */
	private boolean sharing = true;

	/**
	 * A connection and the commands that use it. The last one closes it, once it is no longer shared: a command that
	 * outlives the job still removes its files from the host. The transport guards the fields.
	 */
	private static class Connection {

		private final CompletableFuture<SshClient> client = new CompletableFuture<>();

		/**
		 * Whether several commands use it, together or one after the other
		 */
		private boolean reused;
		private int commands;

		/**
		 * @return whether the connection failed or was lost
		 */
		private boolean isLost() {
			return client.isCompletedExceptionally() || (client.isDone() && !client.join().isConnected());
		}
	}

	@Override
	public CommandSettings settings() {
		return SshExtension.commandSettings(telemetryManager, false);
	}

	@Override
	public String execute(final Command command) throws Exception {
		final CommandSettings settings = settings();
		// The connection serves every command: a shorter timeout of the first one is not for the others, and each command
		// waits for the connection within its own timeout
		final long connectionTimeout = settings.timeout() == null
			? command.timeout()
			: Math.max(command.timeout(), settings.timeout());
		final AtomicBoolean abandoned = new AtomicBoolean();
		return SshService.recordSshCommand(telemetryManager.getRequestStats(), () -> {
			try {
				return sshService.runSshRequest(
					settings.hostname(),
					() -> run(settings.hostname(), command, command.timeout(), connectionTimeout, abandoned)
				);
			} finally {
				// An interrupted caller leaves before the command ends
				abandoned.set(true);
			}
		});
	}

	/**
	 * Runs a command on the shared connection or, when that one fails it, on a connection of its own.
	 */
	@WithSpan("SSH")
	String run(
		@SpanAttribute("host.hostname") final String hostname,
		@SpanAttribute("ssh.command") final Command command,
		@SpanAttribute("ssh.timeout") final long timeout,
		final long connectionTimeout,
		final AtomicBoolean abandoned
	) throws ClientException {
		final SshConfiguration configuration = SshExtension.sshConfiguration(telemetryManager);
		try {
			if (!telemetryManager.isDestructiveTool()) {
				final Connection connection = acquire(hostname, configuration, connectionTimeout);
				try {
					final SshClient client = awaitClient(connection, timeout);
					final SshClient.CommandResult result = run(client, hostname, configuration, command);
					if (result.exitStatus != null || !isCutByAnother(connection, client)) {
						return result.result;
					}
					// The command may have run or not, and its output may be cut: the host gets it a second time
					stopSharing();
					checkNotAbandoned(abandoned);
					SshService.recordRequest(
						telemetryManager.getRequestStats(),
						SshExtension.SSH_IDENTIFIER,
						RequestOutcome.FAILED
					);
				} catch (SshClient.CommandNotSentException e) {
					if (!isReused(connection)) {
						throw e;
					}
				} catch (ClientException e) {
					// A timeout: the host may be gone, or keep the channel busy. The next commands use another connection
					retire(connection);
					throw e;
				} finally {
					release(connection);
				}
				log.debug("Hostname {} - The shared SSH connection did not run a command: using another one.", hostname);
			}
			checkNotAbandoned(abandoned);
			try (SshClient client = connect(hostname, configuration, timeout)) {
				return run(client, hostname, configuration, command).result;
			}
		} catch (IOException e) {
			throw SshRequestExecutor.failure(e, command.maskedLine(), configuration.getUsername(), hostname);
		}
	}

	/**
	 * Nothing more is sent for a caller that gave up, see
	 * {@link org.metricshub.engine.common.helpers.ThreadHelper#executeInterruptibly}.
	 */
	private static void checkNotAbandoned(final AtomicBoolean abandoned) throws InterruptedIOException {
		if (abandoned.get()) {
			throw new InterruptedIOException("The caller gave up on the command");
		}
	}

	/**
	 * Takes the shared connection for a command, or starts a new one when there is none or when it was lost.
	 *
	 * @return The connection, to release
	 */
	private synchronized Connection acquire(
		final String hostname,
		final SshConfiguration configuration,
		final long timeout
	) {
		if (shared != null && !shared.isLost()) {
			shared.reused = true;
			shared.commands++;
			return shared;
		}
		final Connection connection = new Connection();
		connection.commands++;
		shared = sharing ? connection : null;
		Thread.startVirtualThread(() -> {
			try {
				connection.client.complete(connect(hostname, configuration, timeout));
			} catch (Throwable e) { // NOSONAR the commands wait for the outcome, whatever it is
				connection.client.completeExceptionally(e);
			}
		});
		return connection;
	}

	/**
	 * Waits for the connection.
	 */
	private static SshClient awaitClient(final Connection connection, final long timeout) throws IOException,
		ClientException {
		try {
			return connection.client.get(timeout, TimeUnit.SECONDS);
		} catch (TimeoutException e) {
			throw new SocketTimeoutException("The SSH connection was not established within " + timeout + " s");
		} catch (InterruptedException e) {
			throw new InterruptedIOException("Interrupted while waiting for the SSH connection");
		} catch (ExecutionException e) {
			switch (e.getCause()) {
				case IOException ioException -> throw ioException;
				case ClientException clientException -> throw clientException;
				default -> throw new IOException(e.getCause());
			}
		}
	}

	private void release(final Connection connection) {
		synchronized (this) {
			connection.commands--;
		}
		closeIfUnused(connection);
	}

	/**
	 * No command starts on this connection anymore.
	 */
	private synchronized void retire(final Connection connection) {
		if (shared == connection) {
			shared = null;
		}
	}

	private synchronized boolean isReused(final Connection connection) {
		return connection.reused;
	}

	private synchronized void stopSharing() {
		sharing = false;
		shared = null;
	}

	/**
	 * Ends the job. A command that still runs, which nobody waits for, ends on its own, then closes the connection.
	 */
	@Override
	public void close() {
		final Connection connection;
		synchronized (this) {
			connection = shared;
			stopSharing();
		}
		if (connection != null) {
			closeIfUnused(connection);
		}
	}

	private void closeIfUnused(final Connection connection) {
		synchronized (this) {
			if (connection == shared || connection.commands > 0) {
				return;
			}
		}
		// Now, or as soon as it is established
		connection.client.thenAccept(SshClient::close);
	}

	/**
	 * Whether the connection was lost although other commands use or used it: some servers disconnect at the end of a
	 * command, whatever the other ones do.
	 */
	private boolean isCutByAnother(final Connection connection, final SshClient client) {
		if (!isReused(connection)) {
			return false;
		}
		// The channels are closed right before the connection is known to be lost
		final long deadline = System.currentTimeMillis() + DISCONNECTION_DELAY;
		while (client.isConnected() && System.currentTimeMillis() < deadline) {
			LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
		}
		return !client.isConnected();
	}

	private SshClient.CommandResult run(
		final SshClient client,
		final String hostname,
		final SshConfiguration configuration,
		final Command command
	) throws IOException, ClientException {
		return SshRequestExecutor.runCommand(
			client,
			hostname,
			configuration.getUsername(),
			command.line(),
			command.timeout(),
			command.files(),
			command.maskedLine(),
			telemetryManager.getHostConfiguration().getEffectiveHostType()
		);
	}

	SshClient connect(final String hostname, final SshConfiguration configuration, final long timeout) throws IOException,
		ClientException {
		return SshRequestExecutor.connect(
			hostname,
			configuration.getUsername(),
			configuration.getPassword(),
			configuration.getPrivateKey() == null ? null : new File(configuration.getPrivateKey()),
			timeout,
			configuration.getPort()
		);
	}
}
