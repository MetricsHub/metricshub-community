package org.metricshub.engine.awk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.jawk.Awk;
import io.jawk.jrt.InputSource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.telemetry.ConnectorNamespace;

class AwkMemoryTest {

	private static final Awk ENGINE = AwkExecutor.getUtilityEngine();

	private final Map<String, Object> runState = new ConcurrentHashMap<>();

	private final Map<AwkMemory, String> keys = new HashMap<>();

	private AwkMemory newMemory() {
		final String key = "memory" + keys.size();
		final AwkMemory memory = new AwkMemory(runState, key);
		keys.put(memory, key);
		return memory;
	}

	private Object globals(final AwkMemory memory) {
		return runState.get(keys.get(memory));
	}

	private static String run(final String script, final String input, final AwkMemory memory) throws AwkException {
		return run(script, input, null, memory);
	}

	private static String run(
		final String script,
		final String input,
		final Map<String, Object> variables,
		final AwkMemory memory
	) throws AwkException {
		return AwkExecutor.executeAwk(script, input, ENGINE, variables, memory);
	}

	@Test
	void globalsCarryFromOneRunToTheNext() throws AwkException {
		final AwkMemory memory = newMemory();
		final String script = "{ n++; seen[$1]++ } END { print n, length(seen) }";
		assertEquals("2 2\n", run(script, "a\nb\n", memory));
		assertEquals("4 3\n", run(script, "a\nc\n", memory));

		// On table records too, and into a table
		assertEquals(
			List.of(List.of("5", "4")),
			AwkExecutor.executeAwkToTable(script, new TableInputSource(List.of(List.of("d"))), ENGINE, null, memory)
		);

		// Without a memory, every run starts with no variable
		assertEquals("2 2\n", run(script, "a\nb\n", null));
		assertEquals("2 2\n", run(script, "a\nb\n", null));

		// Another memory, another state
		assertEquals("1 1\n", run(script, "a\n", newMemory()));
	}

	@Test
	void beginRunsOnEveryRun() throws AwkException {
		final AwkMemory memory = newMemory();
		// BEGIN resets what it assigns
		assertEquals("1\n", run("BEGIN { n = 0 } { n++ } END { print n }", "a\n", memory));
		assertEquals("1\n", run("BEGIN { n = 0 } { n++ } END { print n }", "a\n", memory));
		// A guard initializes once
		final AwkMemory guarded = newMemory();
		final String script = "BEGIN { if (!init) { n = 10; init = 1 } } { n++ } END { print n }";
		assertEquals("11\n", run(script, "a\n", guarded));
		assertEquals("12\n", run(script, "a\n", guarded));
		// NR is not kept
		assertEquals("1\n", run("END { print NR }", "a\n", guarded));
	}

	@Test
	void aFailedRunKeepsNothing() throws AwkException {
		final AwkMemory memory = newMemory();
		final String script = "{ n++ } END { print n; if (fail) exit 2 }";
		assertEquals("1\n", run(script, "a\n", memory));
		final Object globals = globals(memory);

		// An exit code other than 0
		assertEquals(
			2,
			assertThrows(AwkExitException.class, () -> run(script, "a\n", Map.of("fail", "1"), memory)).getCode()
		);
		assertSame(globals, globals(memory));

		// A runtime error
		assertThrows(RuntimeException.class, () -> run("{ n++ } END { split(\"a\", n) }", "a\n", memory));
		assertSame(globals, globals(memory));

		// exit and exit 0 end a run normally
		assertEquals("2\n", run("{ n++ } END { print n; exit }", "a\n", memory));
		assertEquals("3\n", run("{ n++ } END { print n; exit 0 }", "a\n", memory));
		assertEquals("4\n", run(script, "a\n", memory));
	}

	@Test
	void injectedVariablesAreNeitherKeptNorRestored() throws AwkException {
		final AwkMemory memory = newMemory();
		final String script = "END { print v \"/\" mine; mine = v }";
		assertEquals("a/\n", run(script, "", Map.of("v", "a"), memory));
		// v is given on every run, never kept: mine is
		assertEquals("/a\n", run(script, "", null, memory));
		// An injected value wins over a kept one, even when it is an array
		assertEquals("z/z\n", run(script, "", Map.of("v", "z", "mine", "z"), memory));
		assertEquals("1\n", run("END { print length(mine) }", "", Map.of("mine", List.of(List.of("x"))), memory));
	}

	@Test
	void aTableKeepsItsNumberFormat() throws AwkException {
		final AwkMemory memory = newMemory();
		final String script = "{ s += $1 } END { print s / 3 }";
		assertEquals(
			List.of(List.of("0.333333333333333")),
			AwkExecutor.executeAwkToTable(script, "1\n", ENGINE, null, memory)
		);
		assertEquals(
			List.of(List.of("0.666666666666667")),
			AwkExecutor.executeAwkToTable(script, "1\n", ENGINE, null, memory)
		);
	}

	@Test
	void anInterruptedThreadKeepsNothing() throws AwkException {
		final AwkMemory memory = newMemory();
		assertEquals("1\n", run("{ n++ } END { print n }", "a\n", memory));
		final Object globals = globals(memory);

		// Interrupted before the run: nothing runs, and the interrupt stays for the strategy to see
		Thread.currentThread().interrupt();
		try {
			assertThrows(RuntimeException.class, () -> run("{ n++ } END { print n }", "a\n", memory));
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
		}
		assertSame(globals, globals(memory));

		// Interrupted during the run, which ends: what it printed is there, its globals are not kept
		final InputSource interrupting = new TableInputSource(List.of(List.of("a"))) {
			@Override
			public boolean nextRecord() {
				Thread.currentThread().interrupt();
				return super.nextRecord();
			}
		};
		try {
			assertEquals("2\n", AwkExecutor.executeAwk("{ n++ } END { print n }", interrupting, ENGINE, null, memory));
		} finally {
			Thread.interrupted();
		}
		assertSame(globals, globals(memory));
	}

	@Test
	void parallelRunsTakeTurns() throws Exception {
		final AwkMemory memory = newMemory();
		final String script = "{ n++ } END { sleep(0.1); print n }";
		final Thread other = new Thread(() -> {
			try {
				run(script, "a\n", memory);
			} catch (AwkException e) {
				throw new IllegalStateException(e);
			}
		});
		other.start();
		run(script, "a\n", memory);
		other.join();
		assertEquals("3\n", run(script, "a\n", memory));
	}

	@Test
	void aRollbackPutsBackTheGlobalsBeforeThePoll() throws AwkException {
		final ConnectorNamespace namespace = ConnectorNamespace.builder().build();
		final String source = "${source::monitors.disk.collect.sources.a}";
		final String script = "{ seen[$1]++ } END { s = 0; for (k in seen) s += seen[k]; print s }";
		final AwkMemory memory = namespace.getAwkMemory(source, script, null);
		assertEquals("1\n", run(script, "a\n", memory));
		final Map<String, Object> before = namespace.getRunState(source);
		assertEquals("2\n", run(script, "a\n", memory));
		final Map<String, Object> after = namespace.getRunState(source);
		assertNotEquals(before, after);

		// The run changed an array: the globals before it are a copy it did not change
		namespace.rollBackRunState(source, 0L, before, after);
		assertEquals(before, namespace.getRunState(source));
		assertEquals("2\n", run(script, "a\n", memory));

		// A late rollback leaves alone the globals of a later run
		final Map<String, Object> later = namespace.getRunState(source);
		namespace.rollBackRunState(source, 0L, before, after);
		assertEquals(later, namespace.getRunState(source));
	}

	@Test
	void theNamespaceKeysTheMemories() throws AwkException {
		final ConnectorNamespace namespace = ConnectorNamespace.builder().build();
		final String source = "${source::monitors.disk.collect.sources.a}";
		final String compute = source + " -> computes[0]";
		final String other = "${source::monitors.disk.collect.sources.ab}";
		final String script = "{ n++ }";

		final AwkMemory memory = namespace.getAwkMemory(compute, script, null);
		assertSame(memory, namespace.getAwkMemory(compute, script, null));
		// Another script at that location (a reload changed the connector) starts empty
		assertNotSame(memory, namespace.getAwkMemory(compute, "{ n += 2 }", null));
		final AwkMemory monitor1 = namespace.getAwkMemory(compute, script, "m1");
		assertNotSame(memory, monitor1);
		final AwkMemory monitor2 = namespace.getAwkMemory(compute, script, "m2");
		assertNotSame(monitor1, monitor2);
		run(script, "a\n", namespace.getAwkMemory(other, script, null));
		final String location = compute + "@" + Integer.toHexString(script.hashCode());
		final Map<String, Object> state = namespace.getRunState();

		// The run state of a source: its computes, for every monitor, not those of another source
		run(script, "a\n", memory);
		final Map<String, Object> before = namespace.getRunState(source);
		assertEquals(Set.of(location), before.keySet());
		assertFalse(before.keySet().stream().anyMatch(key -> key.startsWith(other)));

		// A rollback puts back a changed key, resets a created one, and leaves alone a key that a later run changed
		run(script, "a\n", memory);
		run(script, "a\n", monitor1);
		run(script, "a\n", monitor2);
		final Map<String, Object> after = namespace.getRunState(source);
		run(script, "a\n", monitor2);
		final Object later = state.get(location + "#m2");
		namespace.rollBackRunState(source, 0L, before, after);
		assertSame(before.get(location), state.get(location));
		assertNull(state.get(location + "#m1"));
		assertSame(later, state.get(location + "#m2"));

		// An incremental source: only while no later poll began, as for its cursors
		final long poll = namespace.beginPoll(source);
		final Map<String, Object> polled = namespace.getRunState(source);
		run(script, "a\n", memory);
		final Object kept = state.get(location);
		namespace.beginPoll(source);
		namespace.rollBackRunState(source, poll, polled, namespace.getRunState(source));
		assertSame(kept, state.get(location));

		// The monitors that are gone are forgotten
		run(script, "a\n", monitor1);
		namespace.forgetRunStateExcept("${source::monitors.disk.collect.", Set.of("m2"));
		assertNull(state.get(location + "#m1"));
		assertNotNull(state.get(location + "#m2"));
		assertNotNull(state.get(location));
		assertSame(monitor2, namespace.getAwkMemory(compute, script, "m2"));
		assertNotSame(monitor1, namespace.getAwkMemory(compute, script, "m1"));
		assertSame(memory, namespace.getAwkMemory(compute, script, null));

		// A configuration reload keeps them, with the cursors
		final ConnectorNamespace reloaded = ConnectorNamespace.builder().build();
		reloaded.carryOverSourceCursors(namespace);
		assertSame(memory, reloaded.getAwkMemory(compute, script, null));
		assertSame(state, reloaded.getRunState());
	}
}
