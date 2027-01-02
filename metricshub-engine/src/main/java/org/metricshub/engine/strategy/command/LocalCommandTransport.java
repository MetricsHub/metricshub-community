package org.metricshub.engine.strategy.command;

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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.EMPTY;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.springframework.util.Assert.isTrue;

import io.opentelemetry.instrumentation.annotations.SpanAttribute;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.StringJoiner;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.helpers.LocalOsHandler;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.RequestStats;

/**
 * Runs the commands on the collector itself, each one in a process of its shell, when the protocols of the host allow it:
 * see {@link org.metricshub.engine.configuration.HostConfiguration#runsCommandsLocally}.
 */
@Slf4j
@RequiredArgsConstructor
public class LocalCommandTransport implements CommandTransport {

	/**
	 * The {@code operation_type} of the local commands
	 */
	public static final String OPERATION_TYPE = "localcommand";

	private static final String TEST_COMMAND = "echo test";

	private static final String[] SHELL = LocalOsHandler.isWindows()
		? new String[] { shell("ComSpec", "cmd.exe"), "/C" }
		: new String[] { shell("SHELL", firstUnixShell()), "-c" };

	private final Supplier<CommandSettings> settings;

	/**
	 * The request statistics of the monitored resource, <code>null</code> to count nothing
	 */
	private final RequestStats requestStats;

	@Override
	public CommandSettings settings() {
		return settings.get();
	}

	/**
	 * Executes a command and counts it as an {@value #OPERATION_TYPE} request: completed when it returns an output,
	 * whatever the exit code; failed when it cannot start or its output cannot be read; timeout when it times out or is
	 * interrupted while it runs. A thread already interrupted (an expired deadline of its job) starts nothing and
	 * counts nothing: an {@link InterruptedException} is thrown, the interrupt status is kept.
	 *
	 * @return The output, empty when the execution failed
	 */
	@Override
	public String execute(final Command command) throws IOException, InterruptedException, TimeoutException {
		final String output = run(command.line(), command.timeout(), command.maskedLine());
		return output != null ? output : EMPTY;
	}

	/**
	 * See {@link #execute(Command)}.
	 *
	 * @param command       The command to execute
	 * @param timeout       The timeout, in seconds
	 * @param maskedCommand The command with the password masked
	 * @return The output, <code>null</code> when the execution failed
	 * @throws InterruptedException When the thread is interrupted
	 * @throws IOException          When the process cannot be started or its output cannot be read
	 * @throws TimeoutException     When the command times out
	 */
	public String run(final String command, final long timeout, final String maskedCommand) throws InterruptedException,
		IOException, TimeoutException {
		// A caller already interrupted must not start a process it will not wait for
		if (Thread.currentThread().isInterrupted()) {
			throw new InterruptedException("Interrupted before the command started");
		}
		isTrue(timeout > 0, "timeout mustn't be negative nor zero.");
		final String output;
		try {
			output = runProcess(command, timeout, maskedCommand);
		} catch (final InterruptedException | IOException | TimeoutException e) {
			count(RequestOutcome.of(e));
			throw e;
		}
		count(output != null ? RequestOutcome.COMPLETED : RequestOutcome.FAILED);
		return output;
	}

	/**
	 * Checks that the shell of the collector runs a command, for the health check of the local commands.
	 *
	 * @param hostname     The host being checked, for the log
	 * @param timeout      The timeout, in seconds
	 * @param requestStats The request statistics of the host, where the command is counted
	 * @return whether <code>echo test</code> ran
	 */
	public static boolean check(final String hostname, final long timeout, final RequestStats requestStats) {
		try {
			return new LocalCommandTransport(null, requestStats).run(TEST_COMMAND, timeout, TEST_COMMAND) != null;
		} catch (Exception e) {
			// An interrupted check (job timeout, reload): keep the interrupt so that no other protocol is checked
			ThreadHelper.restoreInterrupt(e);
			log.debug("Hostname {} - The local test command failed: ", hostname, e);
			return false;
		}
	}

	private void count(final RequestOutcome outcome) {
		if (requestStats != null) {
			requestStats.record(OPERATION_TYPE, outcome);
		}
	}

	/**
	 * Runs the process of a command: see {@link #run(String, long, String)}.
	 */
	@WithSpan("Local Command")
	String runProcess(
		final String command,
		@SpanAttribute("LocalCommand.timeout") final long timeout,
		@SpanAttribute("LocalCommand.command") final String maskedCommand
	) throws InterruptedException, IOException, TimeoutException {
		final Process process = createProcessBuilder(command).start();

		final ExecutorService executor = Executors.newSingleThreadExecutor();

		final Future<String> future = executor.submit(() -> {
			try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
				final StringJoiner output = new StringJoiner(NEW_LINE);
				String line;
				while ((line = reader.readLine()) != null) {
					output.add(line);
				}

				process.waitFor();

				return output.toString();
			}
		});

		try {
			return future.get(timeout, TimeUnit.SECONDS);
		} catch (final InterruptedException exception) {
			destroy(process);
			throw exception;
		} catch (final TimeoutException exception) {
			future.cancel(true);
			destroy(process);

			throw new TimeoutException(
				String.format(
					"Command \"%s\" execution has timed out after %d s",
					maskedCommand != null ? maskedCommand : command,
					timeout
				)
			);
		} catch (final ExecutionException exception) {
			if (exception.getCause() instanceof IOException ioException) {
				throw ioException;
			}
			return null;
		} finally {
			executor.shutdownNow();
		}
	}

	/**
	 * Forcibly destroys a command process and its descendants (the commands started by the shell), so that neither the
	 * process nor the thread reading its output outlives a timeout or an interruption.
	 *
	 * @param process The process to destroy.
	 */
	private static void destroy(final Process process) {
		process.descendants().forEach(ProcessHandle::destroyForcibly);
		process.destroyForcibly();
	}

	/**
	 * Creates the process builder of a command, not started yet.
	 *
	 * @param command The command to execute
	 * @return The process builder
	 */
	ProcessBuilder createProcessBuilder(final String command) {
		return new ProcessBuilder(SHELL[0], SHELL[1], command);
	}

	/**
	 * @param variable     The environment variable that gives the shell of the system
	 * @param defaultShell The shell when the variable is not set
	 * @return The shell
	 */
	private static String shell(final String variable, final String defaultShell) {
		final String shell = System.getenv(variable);
		return shell == null || shell.isBlank() ? defaultShell : shell;
	}

	/**
	 * @return The first common shell that this UNIX system has
	 */
	private static String firstUnixShell() {
		return Stream.of(
			"/bin/bash",
			"/usr/bin/bash",
			"/bin/sh",
			"/usr/bin/sh",
			"/bin/zsh",
			"/usr/bin/zsh",
			"/bin/ksh",
			"/usr/bin/ksh"
		).filter(shell -> new File(shell).exists()).findFirst().orElse("/bin/sh");
	}
}
