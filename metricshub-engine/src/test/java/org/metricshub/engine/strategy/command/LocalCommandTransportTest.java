package org.metricshub.engine.strategy.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.helpers.LocalOsHandler;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.RequestStats;

class LocalCommandTransportTest {

	private static final String LONG_COMMAND = LocalOsHandler.isWindows() ? "ping -n 30 127.0.0.1" : "sleep 30";

	private final RequestStats requestStats = new RequestStats();
	private final LocalCommandTransport transport = spy(new LocalCommandTransport(() -> null, requestStats));

	@AfterEach
	void clearInterrupt() {
		// A test that interrupts itself must not leak the flag to the next one
		Thread.interrupted();
	}

	private String run(final LocalCommandTransport transport, final String line, final long timeout) throws Exception {
		return transport.execute(new Command(line, "masked", List.of(), timeout));
	}

	private void assertCounts(final long completed, final long timeout, final long failed) {
		assertEquals(
			Map.of(
				"localcommand",
				Map.of(RequestOutcome.COMPLETED, completed, RequestOutcome.TIMEOUT, timeout, RequestOutcome.FAILED, failed)
			),
			requestStats.snapshot()
		);
	}

	private static Set<Long> descendants() {
		return ProcessHandle.current().descendants().map(ProcessHandle::pid).collect(Collectors.toSet());
	}

	private static void assertNoProcessLeftSince(final Set<Long> before) throws Exception {
		for (final ProcessHandle process : ProcessHandle.current()
			.descendants()
			.filter(p -> !before.contains(p.pid()))
			.toList()) {
			// A destroyed process exits at once; a leaked one runs for 30 seconds
			process.onExit().get(10, TimeUnit.SECONDS);
		}
	}

	@Test
	void theOutputIsAnAnswerWhateverTheExitCode() throws Exception {
		// A generous timeout: starting a shell can be slow on a loaded build machine
		assertEquals("test", run(transport, "echo test", 30).strip());
		assertEquals("", run(transport, "exit 0", 30));
		assertEquals("", run(transport, "exit 3", 30));
		assertCounts(3, 0, 0);
	}

	@Test
	void aTimeoutDestroysTheProcess() throws Exception {
		final Set<Long> before = descendants();
		final TimeoutException timeout = assertThrows(TimeoutException.class, () -> run(transport, LONG_COMMAND, 1));
		assertEquals("Command \"masked\" execution has timed out after 1 s", timeout.getMessage());
		assertCounts(0, 1, 0);
		assertNoProcessLeftSince(before);
	}

	@Test
	void anInterruptIsATimeoutAndDestroysTheProcess() throws Exception {
		final Set<Long> before = descendants();
		// The engine interrupts the job when its deadline expires, while the command runs
		final Thread caller = Thread.currentThread();
		final long giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		final Thread deadline = new Thread(() -> {
			while (before.containsAll(descendants()) && System.nanoTime() < giveUp) {
				Thread.onSpinWait();
			}
			caller.interrupt();
		});
		deadline.start();
		try {
			assertThrows(InterruptedException.class, () -> run(transport, LONG_COMMAND, 20));
		} finally {
			// Clear the interrupt flag first: join would throw on it
			Thread.interrupted();
			deadline.join(TimeUnit.SECONDS.toMillis(10));
		}
		assertCounts(0, 1, 0);
		assertNoProcessLeftSince(before);
	}

	@Test
	void anInterruptedThreadStartsNothing() {
		Thread.currentThread().interrupt();
		assertThrows(InterruptedException.class, () -> run(transport, LONG_COMMAND, 20));
		assertTrue(Thread.interrupted());
		verify(transport, never()).createProcessBuilder(any());
		assertTrue(requestStats.snapshot().isEmpty());
	}

	@Test
	void aCommandThatCannotStartOrBeReadFails() throws Exception {
		doReturn(new ProcessBuilder("metricshub-no-such-executable")).when(transport).createProcessBuilder(any());
		assertThrows(IOException.class, () -> run(transport, "echo test", 5));
		doReturn(null).when(transport).runProcess(any(), anyLong(), any());
		assertEquals("", run(transport, "echo test", 5));
		assertCounts(0, 0, 2);
	}

	@Test
	void anInvalidTimeoutCountsNothing() {
		assertThrows(IllegalArgumentException.class, () -> run(transport, "echo test", 0));
		assertTrue(requestStats.snapshot().isEmpty());
	}

	@Test
	void aToolCountsNothing() throws Exception {
		assertEquals("test", run(new LocalCommandTransport(() -> null, null), "echo test", 30).strip());
	}

	@Test
	void theShellRunsTheCommand() {
		assertEquals(
			List.of(LocalOsHandler.isWindows() ? "/C" : "-c", "cmd"),
			transport.createProcessBuilder("cmd").command().subList(1, 3)
		);
	}
}
