package org.metricshub.engine.strategy.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.common.exception.NoCredentialProvidedException;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.common.EmbeddedFile;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.utils.SudoInformation;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * What the <code>commandLine</code> sources and criteria do whatever the protocol, with a transport that only answers.
 */
class CommandRunnerTest {

	private static final String CONNECTOR_ID = "connector";
	private static final String SCRIPT = "${sudo::cat} /etc/a\necho b";

	/**
	 * A transport that answers with an output, or an exception, and keeps what it was given
	 */
	private static class FakeTransport implements CommandTransport {

		private final List<Command> commands = new ArrayList<>();
		private final List<String> files = new ArrayList<>();
		private CommandSettings settings = new CommandSettings("host", "user", "secret".toCharArray(), null, 40L, false);
		private String output = "";
		private Exception exception;
		private int closed;

		@Override
		public CommandSettings settings() {
			return settings;
		}

		@Override
		public String execute(final Command command) throws Exception {
			commands.add(command);
			for (final File file : command.files()) {
				files.add(Files.readString(file.toPath()));
			}
			if (exception != null) {
				throw exception;
			}
			return output;
		}

		@Override
		public void close() {
			closed++;
		}
	}

	private final FakeTransport remote = new FakeTransport();
	private final FakeTransport local = new FakeTransport();
	private final ExtensionManager extensionManager = mock(ExtensionManager.class);
	private TelemetryManager telemetryManager;

	@BeforeEach
	void setUp() throws Exception {
		when(extensionManager.openCommandTransport(any(), anyBoolean())).thenAnswer(
			invocation -> Optional.of(invocation.getArgument(1, Boolean.class) ? local : remote)
		);
		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.addOne(
			CONNECTOR_ID,
			Connector.builder()
				.embeddedFiles(Map.of(1, new EmbeddedFile(SCRIPT.getBytes(StandardCharsets.UTF_8), "a.sh", 1)))
				.build()
		);
		telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname("host")
					.hostId("host")
					.hostType(DeviceKind.LINUX)
					.strategyTimeout(50)
					.build()
			)
			.hostProperties(HostProperties.builder().build())
			.connectorStore(connectorStore)
			.build();
	}

	private SourceResult run(final CommandLineSource source) {
		return CommandRunner.with(telemetryManager, extensionManager, CONNECTOR_ID, runner -> runner.run(source));
	}

	private CriterionTestResult test(final CommandLineCriterion criterion) {
		return CommandRunner.with(telemetryManager, extensionManager, CONNECTOR_ID, runner -> runner.test(criterion));
	}

	private static CommandLineSource source(final String commandLine) {
		return CommandLineSource.builder().commandLine(commandLine).build();
	}

	private static CommandLineCriterion criterion(final String expectedResult) {
		return CommandLineCriterion.builder().commandLine("cli -p %{PASSWORD}").expectedResult(expectedResult).build();
	}

	@Test
	void theMacrosAreReplacedAndThePasswordMasked() {
		remote.settings = new CommandSettings(
			"host",
			"user",
			"secret".toCharArray(),
			new SudoInformation(true, Set.of("cli"), "sudo"),
			null,
			false
		);
		run(source("${sudo::cli} -u %{USERNAME} -p %{PASSWORD} %{HOSTNAME}"));

		final Command command = remote.commands.getFirst();
		assertEquals("sudo cli -u user -p secret host", command.line());
		assertEquals("sudo cli -u user -p ******** host", command.maskedLine());
		assertEquals(command.maskedLine(), command.toString());
	}

	@Test
	void theEmbeddedFilesAreWrittenForTheSystemThatExecutesThemThenDeleted() {
		remote.settings = new CommandSettings("host", "user", null, new SudoInformation(true, null, "sudo"), null, false);
		run(source("/bin/sh ${file::1}"));
		final Command onUnix = remote.commands.getFirst();
		assertEquals("/bin/sh " + onUnix.files().getFirst().getAbsolutePath(), onUnix.line());
		assertEquals("sudo cat /etc/a\necho b", remote.files.getFirst());
		assertFalse(onUnix.files().getFirst().exists());

		// Windows, and a command that fails
		remote.settings = new CommandSettings("host", "user", null, null, null, true);
		remote.exception = new TimeoutException("too long");
		assertTrue(run(source("${file::1}")).isFailed());
		assertEquals("cat /etc/a\r\necho b", remote.files.get(1));
		assertFalse(remote.commands.get(1).files().getFirst().exists());
	}

	@Test
	void theTimeoutIsTheOneOfTheCommandThenOfTheConfigurationThenOfTheStrategy() {
		run(CommandLineSource.builder().commandLine("cmd").timeout(3L).build());
		run(source("cmd"));
		test(CommandLineCriterion.builder().commandLine("cmd").expectedResult("a").timeout(4L).build());
		remote.settings = new CommandSettings("host", "user", null, null, null, false);
		run(source("cmd"));
		// An emulation
		remote.settings = null;
		run(source("cmd"));

		assertEquals(List.of(3L, 40L, 4L, 50L, 50L), remote.commands.stream().map(Command::timeout).toList());
	}

	@Test
	void everyCommandIsRecordedAsWrittenInTheConnector(@TempDir final Path directory) throws Exception {
		telemetryManager.setRecordOutputDirectory(directory.toString());
		remote.output = "answer";
		run(source("cli -p %{PASSWORD}"));
		test(criterion("answer"));
		remote.exception = new TimeoutException("too long");
		run(source("failing"));
		// The session ends with the extensions
		CommandRecorder.flushAndRemoveInstance(directory.toString());

		final String image = Files.readString(directory.resolve("command").resolve("image.yaml"));
		assertEquals(2, image.split("%\\{PASSWORD}", -1).length - 1, image);
		assertFalse(image.contains("secret"), image);
		assertFalse(image.contains("failing"), image);
	}

	@Test
	void anEmulationTakesTheCommandLineAsWritten(@TempDir final Path directory) {
		telemetryManager.setRecordOutputDirectory(directory.toString());
		remote.settings = null;
		remote.output = "a\r\nb";
		assertEquals("a\nb", run(source("sh ${file::1} %{PASSWORD}")).getText());

		assertEquals("sh ${file::1} %{PASSWORD}", remote.commands.getFirst().line());
		assertTrue(remote.commands.getFirst().files().isEmpty());
		// What is replayed is not recorded again
		assertEquals(0, directory.toFile().list().length);
	}

	@Test
	void theOutputIsATextWithTheSelectedLinesAndColumns() {
		remote.output = "a;b;;\n\nc;d\n;e\n";
		final SourceResult result = run(source("cmd"));
		assertEquals(SourceResult.ofText("a;b;;\n\nc;d\n;e"), result);
		assertEquals(List.of(List.of("a", "b", ""), List.of("c", "d"), List.of("", "e")), result.asTable());

		// CRLF is LF before the columns are selected
		remote.output = "a;b\r\nc;d\r\n";
		assertEquals("a;b\nc;d", run(source("cmd")).getText());
		assertEquals(
			"b;a\nd;c",
			run(CommandLineSource.builder().commandLine("cmd").separators(";").selectColumns(List.of("2", "1")).build())
				.getText()
		);

		remote.output = "xxxxxx\n0:1:ext_bus:3:4:5:6:7:8\nxxxxxx\n";
		assertEquals(
			"1;ext_bus;3;4;5",
			run(
				CommandLineSource.builder()
					.commandLine("cmd")
					.keep(":ext_bus:")
					.separators(":")
					.selectColumns(List.of("2-4", "5", "6"))
					.build()
			).getText()
		);
	}

	@Test
	void anEmptyOutputIsAnAnswerAndNoOutputAFailure() {
		assertEquals(SourceResult.ofText(""), run(source("cmd")));
		remote.output = null;
		assertEquals(SourceResult.failed("OS command: cmd: the command did not run."), run(source("cmd")));
		assertFalse(test(criterion("a")).isSuccess());
	}

	@Test
	void aSourceWithoutCommandLineOrExtensionFails() throws Exception {
		assertTrue(run(new CommandLineSource()).isFailed());
		assertTrue(run(source("")).isFailed());
		assertTrue(remote.commands.isEmpty());

		when(extensionManager.openCommandTransport(any(), anyBoolean())).thenReturn(Optional.empty());
		assertEquals(SourceResult.noExtension(source("cmd")), run(source("cmd")));
		assertEquals(CriterionTestResult.empty(), test(criterion("a")));
	}

	@Test
	void aCriterionSearchesTheExpectedResultAndMasksThePassword() {
		remote.output = "first\r\nAgent Rev: 2";
		final CriterionTestResult success = test(criterion("^agent rev:"));
		assertTrue(success.isSuccess());
		assertEquals("first\nAgent Rev: 2", success.getResult());
		assertTrue(success.getMessage().contains("cli -p ********"), success.getMessage());

		final CriterionTestResult failure = test(criterion("nothing"));
		assertFalse(failure.isSuccess());
		assertTrue(failure.getMessage().startsWith("CommandLineCriterion test ran but failed:"), failure.getMessage());
		assertFalse(failure.getMessage().contains("secret"), failure.getMessage());
	}

	@Test
	void aCriterionWithNothingToTestSucceeds() {
		for (final CommandLineCriterion criterion : List.of(
			CommandLineCriterion.builder().commandLine("").expectedResult("a").build(),
			CommandLineCriterion.builder().commandLine("cmd").expectedResult("").build(),
			CommandLineCriterion.builder().commandLine("cmd").build()
		)) {
			final CriterionTestResult result = test(criterion);
			assertTrue(result.isSuccess());
			assertEquals("CommandLine or ExpectedResult are empty. Skipping this test.", result.getResult());
		}
		assertTrue(remote.commands.isEmpty());
	}

	@Test
	void noCredentialsIsAnErrorOfTheCriterionAndOfTheSource() throws Exception {
		when(extensionManager.openCommandTransport(any(), anyBoolean())).thenThrow(new NoCredentialProvidedException());
		final CommandLineCriterion criterion = criterion("a");
		assertEquals(
			"Error in CommandLineCriterion test:\n" + criterion + "\n\nNo credentials provided.",
			test(criterion).getMessage()
		);
		assertTrue(run(source("cmd")).getError().contains("No credentials provided."));
	}

	/**
	 * The job deadline expires while the command runs: throwing the {@link InterruptedException} cleared the interrupt,
	 * which is restored so that the engine stops the job instead of running its next commands.
	 */
	@Test
	void anInterruptedCommandKeepsTheInterrupt() {
		remote.exception = new IllegalStateException(new InterruptedException());
		try {
			assertTrue(run(source("cmd")).isFailed());
			assertTrue(Thread.interrupted());
			assertFalse(test(criterion("a")).isSuccess());
			assertTrue(Thread.interrupted());
		} finally {
			Thread.interrupted();
		}
	}

	/**
	 * @return the authentication verdict of a criterion that expects <code>Model</code>
	 */
	private CriterionTestResult authentication(final String output, final boolean flagged, final boolean executeLocally) {
		remote.output = output;
		local.output = output;
		return test(
			CommandLineCriterion.builder()
				.commandLine("uemcli -p secret")
				.expectedResult("Model")
				.executeLocally(executeLocally)
				.authenticationCheck(flagged)
				.build()
		);
	}

	@Test
	void aFlaggedLocalCommandGivesTheAuthenticationVerdict() {
		final CriterionTestResult accepted = authentication("Model: Unity 300", true, true);
		assertEquals(Boolean.TRUE, accepted.getAuthentication());
		assertEquals("localcommand", accepted.getAuthenticationProtocol());
		// A command has no refusal of its own: no host-level 0 after automatic detection
		assertFalse(accepted.isCredentialsRefused());
		// The command answered and the criterion fails: every failure is a refusal, as for HTTP
		assertEquals(Boolean.FALSE, authentication("Operation failed.", true, true).getAuthentication());
		// A command that prints nothing did not answer
		assertNull(authentication("", true, true).getAuthentication());
		// Without the flag, or remotely, where the check of the protocol gives the verdict
		assertNull(authentication("Model: Unity 300", false, true).getAuthentication());
		assertNull(authentication("Operation failed", false, true).getAuthentication());
		assertNull(authentication("Model: Unity 300", true, false).getAuthentication());

		local.exception = new TimeoutException();
		final CriterionTestResult timeout = authentication("Model", true, true);
		assertFalse(timeout.isSuccess());
		assertInstanceOf(TimeoutException.class, timeout.getException());
		assertNull(timeout.getAuthentication());
	}

	@Test
	void theCommandsOfAJobShareATransportUntilItEnds() throws Exception {
		final CommandRunner job = CommandRunner.openForJob(telemetryManager, extensionManager, CONNECTOR_ID);
		run(source("first"));
		test(criterion("a"));
		run(CommandLineSource.builder().commandLine("on the collector").executeLocally(true).build());
		run(source("last"));
		assertEquals(3, remote.commands.size());
		assertEquals(1, local.commands.size());
		assertEquals(0, remote.closed + local.closed);

		job.close();
		assertEquals(1, remote.closed);
		assertEquals(1, local.closed);

		// Outside a job, each command has its transport
		run(source("alone"));
		run(source("alone"));
		assertEquals(3, remote.closed);
	}

	@Test
	void anAbandonedJobClosesItsOwnTransportOnly() {
		final CommandRunner abandoned = CommandRunner.openForJob(telemetryManager, extensionManager, CONNECTOR_ID);
		run(source("cmd"));
		final CommandRunner next = CommandRunner.openForJob(telemetryManager, extensionManager, CONNECTOR_ID);
		abandoned.close();
		assertEquals(1, remote.closed);

		// The next job still has its runner, and the abandoned one runs nothing more
		run(source("cmd"));
		assertEquals(1, remote.closed);
		assertTrue(abandoned.run(source("cmd")).isFailed());
		next.close();
		assertEquals(2, remote.closed);
	}

	@Test
	void anInterruptedRunLeavesTheRunnerOfTheOtherOne() {
		try (CommandRunner job = CommandRunner.openForJob(telemetryManager, extensionManager, CONNECTOR_ID)) {
			Thread.currentThread().interrupt();
			try {
				CommandRunner.openForJob(telemetryManager, extensionManager, CONNECTOR_ID).close();
			} finally {
				Thread.interrupted();
			}
			assertSame(
				job,
				telemetryManager.getHostProperties().getConnectorNamespace(CONNECTOR_ID).getCommandRunner().get()
			);
		}
	}

	@Test
	void anotherConnectorHasItsOwnTransport() {
		telemetryManager.getConnectorStore().addOne("other", Connector.builder().embeddedFiles(Map.of()).build());
		try (CommandRunner _ = CommandRunner.openForJob(telemetryManager, extensionManager, CONNECTOR_ID)) {
			CommandRunner.with(telemetryManager, extensionManager, "other", runner -> runner.run(source("cmd")));
			assertEquals(1, remote.closed);
		}
	}
}
