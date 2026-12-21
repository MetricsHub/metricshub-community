package org.metricshub.extension.oscommand;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.extension.oscommand.CommandLineSourceProcessorTest.CONNECTOR_ID;
import static org.metricshub.extension.oscommand.CommandLineSourceProcessorTest.newTelemetryManager;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.utils.OsCommandResult;

class CommandLineCriterionProcessorTest {

	/**
	 * The job deadline expires while the command runs: throwing the {@link InterruptedException} cleared the interrupt,
	 * which the processor restores so that the engine stops the detection instead of running its next criteria.
	 */
	@Test
	void interruptedCommandKeepsTheInterrupt() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		doThrow(new InterruptedException()).when(osCommandService)
			.runOsCommand(any(), any(), any(), anyBoolean(), anyBoolean(), any());

		try {
			final CriterionTestResult result = new CommandLineCriterionProcessor(CONNECTOR_ID, osCommandService).process(
				CommandLineCriterion.builder().commandLine("cmd").expectedResult("ok").build(),
				newTelemetryManager()
			);

			assertFalse(result.isSuccess());
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
		}
	}

	/**
	 * @param output         The output of the command
	 * @param flagged        Whether the criterion verifies the credentials
	 * @param executeLocally Whether the command runs on the collector
	 * @return the authentication verdict of the criterion that expects {@code Model}
	 */
	private static Boolean authentication(final String output, final boolean flagged, final boolean executeLocally)
		throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		doReturn(new OsCommandResult(output, "uemcli -p ********")).when(osCommandService)
			.runOsCommand(any(), any(), any(), anyBoolean(), anyBoolean(), any());
		return new CommandLineCriterionProcessor(CONNECTOR_ID, osCommandService).process(
			CommandLineCriterion.builder()
				.commandLine("uemcli -p secret")
				.expectedResult("Model")
				.executeLocally(executeLocally)
				.authenticationCheck(flagged)
				.build(),
			newTelemetryManager()
		).getAuthentication();
	}

	@Test
	void flaggedLocalCommandNamesItsProtocol() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		doReturn(new OsCommandResult("Model: Unity 300", "uemcli -p ********")).when(osCommandService)
			.runOsCommand(any(), any(), any(), anyBoolean(), anyBoolean(), any());

		final CriterionTestResult result = new CommandLineCriterionProcessor(CONNECTOR_ID, osCommandService).process(
			CommandLineCriterion.builder()
				.commandLine("uemcli -p secret")
				.expectedResult("Model")
				.executeLocally(true)
				.authenticationCheck(true)
				.build(),
			newTelemetryManager()
		);

		assertEquals("oscommand", result.getAuthenticationProtocol());
		// A command has no refusal of its own: no host-level 0 after automatic detection
		assertFalse(result.isCredentialsRefused());
	}

	@Test
	void flaggedLocalCommandGivesTheAuthenticationVerdict() throws Exception {
		assertEquals(Boolean.TRUE, authentication("Model: Unity 300", true, true));
		// The command answered and the criterion fails: every failure is a refusal, as for HTTP
		assertEquals(Boolean.FALSE, authentication("Operation failed. Error code: 0x1000006", true, true));
		// A command that prints nothing did not answer
		assertNull(authentication("", true, true));
	}

	@Test
	void commandWithoutTheFlagOrRemoteGivesNoVerdict() throws Exception {
		assertNull(authentication("Model: Unity 300", false, true));
		assertNull(authentication("Operation failed", false, true));
		// A remote command runs over SSH, whose protocol check gives the verdict
		assertNull(authentication("Model: Unity 300", true, false));
	}

	@Test
	void flaggedCommandThatTimesOutGivesNoVerdict() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		doThrow(new TimeoutException()).when(osCommandService)
			.runOsCommand(any(), any(), any(), anyBoolean(), anyBoolean(), any());

		final CriterionTestResult result = new CommandLineCriterionProcessor(CONNECTOR_ID, osCommandService).process(
			CommandLineCriterion.builder()
				.commandLine("uemcli")
				.expectedResult("Model")
				.executeLocally(true)
				.authenticationCheck(true)
				.build(),
			newTelemetryManager()
		);

		assertFalse(result.isSuccess());
		assertNull(result.getAuthentication());
	}
}
