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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.WINDOWS_NEW_LINE;
import static org.metricshub.engine.common.helpers.StringHelper.protectCaseInsensitiveRegex;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.common.exception.NoCredentialProvidedException;
import org.metricshub.engine.common.helpers.FilterResultHelper;
import org.metricshub.engine.common.helpers.LoggingHelper;
import org.metricshub.engine.common.helpers.MacrosUpdater;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.utils.EmbeddedFileHelper;
import org.metricshub.engine.strategy.utils.OsCommandHelper;
import org.metricshub.engine.strategy.utils.OsCommandResult;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * Runs the <code>commandLine</code> sources and criteria of a connector, with the same semantics on every protocol: it
 * prepares the command, runs it through the {@link CommandTransport} of the host, records it, and processes its output.
 * <p>
 * The commands of a job, from its detection criteria and its <code>beforeAll</code> to its <code>afterAll</code>, share
 * one runner (see {@link #openForJob}) and so one transport, whose connection they reuse.
 */
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public class CommandRunner implements AutoCloseable {

	private static final String NOT_RUN = "the command did not run.";

	private final TelemetryManager telemetryManager;
	private final ExtensionManager extensionManager;
	private final String connectorId;

	/**
	 * The transports opened so far, by <code>executeLocally</code>
	 */
	private final Map<Boolean, CommandTransport> transports = new HashMap<>();
	private boolean closed;

	/**
	 * Opens the runner that all the commands of a job of a connector use, on any thread, until it is closed.
	 *
	 * @param telemetryManager The telemetry manager of the host
	 * @param extensionManager The extensions
	 * @param connectorId      The identifier of the connector
	 * @return The runner, to close once the job is over
	 */
	public static CommandRunner openForJob(
		final TelemetryManager telemetryManager,
		final ExtensionManager extensionManager,
		final String connectorId
	) {
		final CommandRunner runner = new CommandRunner(telemetryManager, extensionManager, connectorId);
		// An abandoned run, still running while the next one of the host does, runs no command: it must not replace the
		// runner of the other one, and closes its own only
		if (!ThreadHelper.isCancelled()) {
			runner.current().set(runner);
		}
		return runner;
	}

	/**
	 * Runs commands with the runner of the current job or, outside a job, with one that is closed right after.
	 *
	 * @param <T>              The type of the result
	 * @param telemetryManager The telemetry manager of the host
	 * @param extensionManager The extensions
	 * @param connectorId      The identifier of the connector
	 * @param commands         Runs the commands
	 * @return The result of the commands
	 */
	public static <T> T with(
		final TelemetryManager telemetryManager,
		final ExtensionManager extensionManager,
		final String connectorId,
		final Function<CommandRunner, T> commands
	) {
		try (CommandRunner runner = new CommandRunner(telemetryManager, extensionManager, connectorId)) {
			final CommandRunner jobRunner = runner.current().get();
			return commands.apply(jobRunner != null ? jobRunner : runner);
		}
	}

	/**
	 * @return Where the runner of the current job of the connector is
	 */
	private AtomicReference<CommandRunner> current() {
		return telemetryManager.getHostProperties().getConnectorNamespace(connectorId).getCommandRunner();
	}

	/**
	 * Runs a source: executes its command and selects lines and columns of the output.
	 *
	 * @param source The source
	 * @return The selected output as a text, whatever the exit code of the command, or a failure when the command cannot
	 *         run
	 */
	public SourceResult run(final CommandLineSource source) {
		final String commandLine = source.getCommandLine();
		if (commandLine == null || commandLine.isEmpty()) {
			return SourceResult.failed("Malformed OS command source: no command line.");
		}

		final String request = String.format("OS command: %s", commandLine);
		try {
			final Optional<OsCommandResult> result = execute(
				commandLine,
				source.getTimeout(),
				Boolean.TRUE.equals(source.getExecuteLocally())
			);
			if (result.isEmpty()) {
				return SourceResult.noExtension(source);
			}
			if (result.get().getResult() == null) {
				return SourceResult.failed(request + ": " + NOT_RUN);
			}

			final List<String> lines = FilterResultHelper.filterLines(
				SourceResult.lineToList(result.get().getResult(), NEW_LINE),
				source.getBeginAtLineNumber(),
				source.getEndAtLineNumber(),
				source.getExclude(),
				source.getKeep()
			);
			return SourceResult.ofText(
				String.join(
					NEW_LINE,
					FilterResultHelper.selectedColumns(lines, source.getSeparators(), source.getSelectColumns())
				)
			);
		} catch (Exception e) {
			ThreadHelper.restoreInterrupt(e);
			LoggingHelper.logSourceError(connectorId, source.getKey(), request, telemetryManager.getHostname(), e);
			return SourceResult.failed(request, e);
		}
	}

	/**
	 * Tests a criterion: executes its command and searches the expected result in the output.
	 *
	 * @param criterion The criterion
	 * @return The result of the test, empty when no extension runs commands on the host
	 */
	public CriterionTestResult test(final CommandLineCriterion criterion) {
		final String expectedResult = criterion.getExpectedResult();
		if (criterion.getCommandLine().isEmpty() || expectedResult == null || expectedResult.isEmpty()) {
			return CriterionTestResult.success(criterion, "CommandLine or ExpectedResult are empty. Skipping this test.");
		}

		final boolean executeLocally = Boolean.TRUE.equals(criterion.getExecuteLocally());
		try {
			final Optional<OsCommandResult> maybeResult = execute(
				criterion.getCommandLine(),
				criterion.getTimeout(),
				executeLocally
			);
			if (maybeResult.isEmpty()) {
				return CriterionTestResult.empty();
			}
			final String output = maybeResult.get().getResult();
			if (output == null) {
				return CriterionTestResult.error(criterion, NOT_RUN);
			}

			final CommandLineCriterion maskedCriterion = CommandLineCriterion.builder()
				.commandLine(maybeResult.get().getNoPasswordCommand())
				.executeLocally(criterion.getExecuteLocally())
				.timeout(criterion.getTimeout())
				.expectedResult(expectedResult)
				.build();
			final CriterionTestResult result = Pattern.compile(expectedResult, Pattern.CASE_INSENSITIVE | Pattern.MULTILINE)
				.matcher(output)
				.find()
					? CriterionTestResult.success(maskedCriterion, output)
					: CriterionTestResult.failure(maskedCriterion, output);

			// A command run on the collector that sends the credentials and answers gives the oscommand authentication
			// verdict: accepted when the criterion passes, refused otherwise. A command that prints nothing did not
			// answer. A remote command gives none: the check of its protocol gives the verdict.
			if (criterion.isAuthenticationCheck() && executeLocally && !output.isBlank()) {
				result.setAuthentication(result.isSuccess());
				result.setAuthenticationProtocol(LocalCommandTransport.OPERATION_TYPE);
			}
			return result;
		} catch (NoCredentialProvidedException e) {
			return CriterionTestResult.error(criterion, e.getMessage());
		} catch (Exception e) {
			ThreadHelper.restoreInterrupt(e);
			return CriterionTestResult.error(criterion, e);
		}
	}

	/**
	 * Prepares a command, executes it through the transport of the host and records it.
	 *
	 * @param commandLine    The command line, as written in the connector
	 * @param timeout        The timeout of the source or criterion in seconds, <code>null</code> for the configured one
	 * @param executeLocally Whether the command runs on the collector, whatever the host
	 * @return The output and the command line with the password masked, empty when no extension runs commands on the host
	 * @throws Exception When the command cannot be prepared or executed
	 */
	private Optional<OsCommandResult> execute(final String commandLine, final Long timeout, final boolean executeLocally)
		throws Exception {
		final Optional<CommandTransport> maybeTransport = transport(executeLocally);
		if (maybeTransport.isEmpty()) {
			return Optional.empty();
		}
		final CommandTransport transport = maybeTransport.get();
		final CommandSettings settings = transport.settings();
		if (settings == null) {
			final long emulatedTimeout = timeout != null
				? timeout
				: telemetryManager.getHostConfiguration().getStrategyTimeout();
			return Optional.of(
				new OsCommandResult(
					transport.execute(new Command(commandLine, commandLine, List.of(), emulatedTimeout)),
					commandLine
				)
			);
		}

		final Map<String, File> embeddedFiles = OsCommandHelper.createOsCommandEmbeddedFiles(
			commandLine,
			settings.sudo(),
			EmbeddedFileHelper.findEmbeddedFiles(commandLine, telemetryManager.getEmbeddedFiles(connectorId)),
			OsCommandHelper.TEMP_FILE_CREATOR,
			settings.windows() ? WINDOWS_NEW_LINE : NEW_LINE
		);
		try {
			final Command command = new Command(
				prepare(commandLine, settings, embeddedFiles, false),
				prepare(commandLine, settings, embeddedFiles, true),
				new ArrayList<>(embeddedFiles.values()),
				Optional.ofNullable(timeout)
					.or(() -> Optional.ofNullable(settings.timeout()))
					.orElseGet(telemetryManager.getHostConfiguration()::getStrategyTimeout)
			);
			final String output = transport.execute(command);
			record(commandLine, output);
			return Optional.of(new OsCommandResult(output, command.maskedLine()));
		} finally {
			//noinspection ResultOfMethodCallIgnored
			embeddedFiles.values().forEach(File::delete);
		}
	}

	/**
	 * Replaces the macros of a command line: the host and its credentials, sudo, then the embedded files.
	 *
	 * @param commandLine   The command line, as written in the connector
	 * @param settings      The settings of the transport
	 * @param embeddedFiles The embedded files on the collector, by macro
	 * @param maskPassword  Whether the password is masked
	 * @return The command line to execute, or to log
	 */
	private static String prepare(
		final String commandLine,
		final CommandSettings settings,
		final Map<String, File> embeddedFiles,
		final boolean maskPassword
	) {
		String prepared = OsCommandHelper.replaceSudo(
			MacrosUpdater.update(
				commandLine,
				settings.username(),
				settings.password(),
				null,
				settings.hostname(),
				maskPassword
			),
			settings.sudo()
		);
		for (final Map.Entry<String, File> embeddedFile : embeddedFiles.entrySet()) {
			prepared = prepared.replaceAll(
				protectCaseInsensitiveRegex(embeddedFile.getKey()),
				Matcher.quoteReplacement(embeddedFile.getValue().getAbsolutePath())
			);
		}
		return prepared;
	}

	/**
	 * Records a command and its output, when the session is recorded.
	 *
	 * @param commandLine The command line, as written in the connector: what a replay looks for
	 * @param output      The output
	 */
	private void record(final String commandLine, final String output) {
		final String recordOutputDirectory = telemetryManager.getRecordOutputDirectory();
		if (recordOutputDirectory != null && !recordOutputDirectory.isBlank()) {
			OsCommandRecorder.getInstance(recordOutputDirectory).record(commandLine, output);
		}
	}

	/**
	 * Gives the transport of the commands, opened by the first call. Opening it sends nothing.
	 *
	 * @param executeLocally Whether the commands run on the collector, whatever the host
	 * @return The transport, empty when no extension runs commands on the host
	 * @throws NoCredentialProvidedException When the commands run remotely and no username is configured
	 * @throws ClientException               When the commands cannot run, or once the job is over
	 */
	private synchronized Optional<CommandTransport> transport(final boolean executeLocally)
		throws NoCredentialProvidedException, ClientException {
		if (closed) {
			throw new ClientException("Not executed: the job is over.");
		}
		CommandTransport transport = transports.get(executeLocally);
		if (transport == null) {
			transport = extensionManager.openCommandTransport(telemetryManager, executeLocally).orElse(null);
			if (transport == null) {
				return Optional.empty();
			}
			transports.put(executeLocally, transport);
		}
		return Optional.of(transport);
	}

	/**
	 * Ends the job: closes the transports. Never throws.
	 */
	@Override
	public void close() {
		current().compareAndSet(this, null);
		final List<CommandTransport> opened;
		synchronized (this) {
			closed = true;
			opened = List.copyOf(transports.values());
			transports.clear();
		}
		opened.forEach(transport -> {
			try {
				transport.close();
			} catch (Exception e) {
				log.debug(
					"Hostname {} - Failed to close the command transport of connector {}: {}",
					telemetryManager.getHostname(),
					connectorId,
					e.getMessage()
				);
			}
		});
	}
}
