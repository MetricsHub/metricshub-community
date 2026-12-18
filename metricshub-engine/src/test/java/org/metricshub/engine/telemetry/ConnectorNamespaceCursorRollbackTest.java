package org.metricshub.engine.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.strategy.source.file.FileCursor;

/**
 * The rollback of a poll of an incremental source whose entries were not mapped (its job was cut short by an
 * interrupt): every cursor the poll moved goes back, and a cursor another run moved since is left alone.
 */
class ConnectorNamespaceCursorRollbackTest {

	private static final String KEY = "${source::events}";

	/**
	 * @return a readFile cursor at the given offset
	 */
	private static FileCursor cursor(final long offset) {
		return new FileCursor(offset, "", "UTF-8", 1, offset, null);
	}

	/**
	 * A cursor that a poll placed at the end of its file.
	 */
	private static FileCursor atEnd(final long offset) {
		return new FileCursor(offset, "", "UTF-8", 1, offset, null, true);
	}

	@Test
	void carriesOverTheCursorsOfEveryIncrementalSource() {
		final ConnectorNamespace previous = new ConnectorNamespace();
		previous.setEventLogCursor(KEY, 10);
		previous.setSourceCursor(KEY, "sel-10");
		previous.updateLogFiles(KEY, files -> files.withCursor("a.log", cursor(100)));
		previous.beginPoll(KEY);
		previous.beginPollAt(KEY, 1000L);

		final ConnectorNamespace next = new ConnectorNamespace();
		next.carryOverSourceCursors(previous);

		assertEquals(10, next.getEventLogCursor(KEY));
		assertEquals("sel-10", next.getSourceCursor(KEY));
		assertEquals(Map.of("a.log", cursor(100)), next.getFileCursors(KEY));
		// The next poll is not a first poll
		assertEquals(new PollTimes(1000L, 1000L, 2000L), next.beginPollAt(KEY, 2000L));
	}

	@Test
	void keepsTheFilesStartedAtTheirEnd() {
		// The first poll failed to read a.log
		final ConnectorNamespace namespace = new ConnectorNamespace();
		namespace.updateLogFiles(KEY, files -> files.withStartAtEnd("a.log", true));
		final long poll = namespace.beginPoll(KEY);
		final Map<String, Object> before = namespace.getRunState(KEY);

		// This poll reads a.log at last, starting at its end, fails to read b.log, and reads c.log from its start
		namespace.updateLogFiles(KEY, files -> files.withStartAtEnd("a.log", false));
		namespace.updateLogFiles(KEY, files -> files.withCursor("a.log", atEnd(100)));
		namespace.updateLogFiles(KEY, files -> files.withStartAtEnd("b.log", true));
		namespace.updateLogFiles(KEY, files -> files.withCursor("c.log", cursor(30)));
		final Map<String, Object> after = namespace.getRunState(KEY);

		namespace.rollBackRunState(KEY, poll, before, after);

		// The poll returned no line of a.log and b.log: they stay where it left them; the lines of c.log come again
		assertEquals(Map.of("a.log", atEnd(100)), namespace.getFileCursors(KEY));
		assertEquals(Set.of("b.log"), namespace.getFilesToStartAtEnd(KEY));
	}

	@Test
	void aPollOfThePreviousNamespaceRolledBackAfterTheCarryOverRollsBackTheNextOne() {
		// The reload comes while a poll of the previous namespace runs, and its job is then cancelled
		final ConnectorNamespace previous = new ConnectorNamespace();
		previous.updateLogFiles(KEY, files -> files.withCursor("a.log", cursor(100)));
		previous.beginPoll(KEY);
		previous.beginPollAt(KEY, 1000L);
		final long poll = previous.beginPoll(KEY);
		final Map<String, Object> before = previous.getRunState(KEY);
		previous.beginPollAt(KEY, 2000L);
		previous.updateLogFiles(KEY, files -> files.withCursor("a.log", cursor(200)));
		previous.updateLogFiles(KEY, files -> files.withCursor("b.log", cursor(50)));
		final Map<String, Object> after = previous.getRunState(KEY);

		final ConnectorNamespace next = new ConnectorNamespace();
		next.carryOverSourceCursors(previous);
		previous.rollBackRunState(KEY, poll, before, after);

		// The next poll reads a.log again from where it was, and b.log anew
		assertEquals(Map.of("a.log", cursor(100)), next.getFileCursors(KEY));
	}

	@Test
	void aFirstPollRolledBackKeepsTheFilesItStartedAtTheirEnd() {
		// A carried-over cursor, then two instances of the same first poll, each with its own file
		final ConnectorNamespace namespace = new ConnectorNamespace();
		namespace.updateLogFiles(KEY, files -> files.withCursor("carried.log", cursor(10)));
		namespace.beginPoll(KEY);
		namespace.beginPollAt(KEY, 1000L);
		namespace.updateLogFiles(KEY, files -> files.withCursor("a.log", atEnd(100)));
		final long poll = namespace.beginPoll(KEY);
		final Map<String, Object> before = namespace.getRunState(KEY);
		namespace.beginPollAt(KEY, 1000L);
		namespace.updateLogFiles(KEY, files -> files.withCursor("carried.log", cursor(20)));
		namespace.updateLogFiles(KEY, files -> files.withCursor("b.log", atEnd(200)));
		namespace.updateLogFiles(KEY, files -> files.withStartAtEnd("c.log", true));

		// The job of the second instance fails
		namespace.rollBackRunState(KEY, poll, before, namespace.getRunState(KEY));

		// The lines it read come again, and the files it started at their end stay there
		assertEquals(
			Map.of("carried.log", cursor(10), "a.log", atEnd(100), "b.log", atEnd(200)),
			namespace.getFileCursors(KEY)
		);
		assertEquals(Set.of("c.log"), namespace.getFilesToStartAtEnd(KEY));
		assertEquals(new PollTimes(1000L, null, 1000L), namespace.getPollTimes(KEY));
	}

	@Test
	void rollsBackTheCursorsThePollMoved() {
		final ConnectorNamespace namespace = new ConnectorNamespace();
		namespace.setEventLogCursor(KEY, 10);
		namespace.setSourceCursor(KEY, "sel-10");
		namespace.updateLogFiles(KEY, files -> files.withCursor("a.log", cursor(100)));
		final long poll = namespace.beginPoll(KEY);
		final Map<String, Object> before = namespace.getRunState(KEY);

		// The poll moves every cursor, and polls a new file
		namespace.setEventLogCursor(KEY, 20);
		namespace.setSourceCursor(KEY, "sel-20");
		namespace.updateLogFiles(KEY, files -> files.withCursor("a.log", cursor(200)));
		namespace.updateLogFiles(KEY, files -> files.withCursor("b.log", cursor(50)));
		final Map<String, Object> after = namespace.getRunState(KEY);

		namespace.rollBackRunState(KEY, poll, before, after);

		assertEquals(10, namespace.getEventLogCursor(KEY));
		assertEquals("sel-10", namespace.getSourceCursor(KEY));
		assertEquals(Map.of("a.log", cursor(100)), namespace.getFileCursors(KEY));
	}

	@Test
	void keepsTheSourceCursorTheFirstPollCreated() {
		final ConnectorNamespace namespace = new ConnectorNamespace();
		final long poll = namespace.beginPoll(KEY);
		final Map<String, Object> before = namespace.getRunState(KEY);
		namespace.beginPollAt(KEY, 1000L);
		namespace.setSourceCursor(KEY, "sel-20");

		// A first poll returns nothing: the cursor it created stays with its poll times, so that the next poll is not a
		// first poll again
		namespace.rollBackRunState(KEY, poll, before, namespace.getRunState(KEY));

		assertEquals("sel-20", namespace.getSourceCursor(KEY));
		assertEquals(1000L, namespace.getPollTimes(KEY).current());
	}

	@Test
	void removesTheSourceCursorALaterPollCreated() {
		// The first poll created no cursor (an executeForEachEntryOf without entry), a later one did and returned data
		final ConnectorNamespace namespace = new ConnectorNamespace();
		namespace.beginPoll(KEY);
		namespace.beginPollAt(KEY, 1000L);
		final long poll = namespace.beginPoll(KEY);
		final Map<String, Object> before = namespace.getRunState(KEY);
		namespace.beginPollAt(KEY, 2000L);
		namespace.setSourceCursor(KEY, "marks");

		namespace.rollBackRunState(KEY, poll, before, namespace.getRunState(KEY));

		assertEquals(null, namespace.getSourceCursor(KEY));
	}

	@Test
	void leavesTheCursorsAnotherRunMoved() {
		final ConnectorNamespace namespace = new ConnectorNamespace();
		namespace.setEventLogCursor(KEY, 10);
		namespace.updateLogFiles(KEY, files -> files.withCursor("a.log", cursor(100)));
		final long poll = namespace.beginPoll(KEY);
		final Map<String, Object> before = namespace.getRunState(KEY);
		namespace.setEventLogCursor(KEY, 20);
		namespace.updateLogFiles(KEY, files -> files.withCursor("a.log", cursor(200)));
		final Map<String, Object> after = namespace.getRunState(KEY);

		// Another run moved the cursors before the rollback: its entries were mapped, its cursors stay
		namespace.setEventLogCursor(KEY, 30);
		namespace.updateLogFiles(KEY, files -> files.withCursor("a.log", cursor(300)));

		namespace.rollBackRunState(KEY, poll, before, after);

		assertEquals(30, namespace.getEventLogCursor(KEY));
		assertEquals(Map.of("a.log", cursor(300)), namespace.getFileCursors(KEY));
	}

	@Test
	void refusesTheRollbackOnceANewerPollBeganEvenWithTheSameValues() {
		final ConnectorNamespace namespace = new ConnectorNamespace();
		namespace.setEventLogCursor(KEY, 10);
		final long poll = namespace.beginPoll(KEY);
		final Map<String, Object> before = namespace.getRunState(KEY);
		namespace.setEventLogCursor(KEY, 20);
		final Map<String, Object> after = namespace.getRunState(KEY);

		// A newer poll found nothing new: it leaves the cursor at 20, the very value the older poll left
		namespace.beginPoll(KEY);
		namespace.setEventLogCursor(KEY, 20);

		namespace.rollBackRunState(KEY, poll, before, after);

		assertEquals(20, namespace.getEventLogCursor(KEY));
	}

	@Test
	void aRollbackBeforeTheNewerPollIsReadByIt() {
		final ConnectorNamespace namespace = new ConnectorNamespace();
		namespace.setEventLogCursor(KEY, 10);
		final long poll = namespace.beginPoll(KEY);
		final Map<String, Object> before = namespace.getRunState(KEY);
		namespace.setEventLogCursor(KEY, 20);
		final Map<String, Object> after = namespace.getRunState(KEY);

		namespace.rollBackRunState(KEY, poll, before, after);
		namespace.beginPoll(KEY);

		assertEquals(10, namespace.getEventLogCursor(KEY));
	}

	@Test
	void aLateRollbackNeverClobbersANewerPoll() throws Exception {
		for (int i = 0; i < 500; i++) {
			final ConnectorNamespace namespace = new ConnectorNamespace();
			namespace.setEventLogCursor(KEY, 10);
			final long poll = namespace.beginPoll(KEY);
			final Map<String, Object> before = namespace.getRunState(KEY);
			namespace.setEventLogCursor(KEY, 20);
			final Map<String, Object> after = namespace.getRunState(KEY);

			// The newer poll reads the cursor after it began, and leaves it where it read it (nothing new)
			final AtomicInteger read = new AtomicInteger();
			final CountDownLatch go = new CountDownLatch(1);
			final Thread newerPoll = Thread.ofPlatform().start(() -> {
				awaitQuietly(go);
				namespace.beginPoll(KEY);
				read.set(namespace.getEventLogCursor(KEY));
				namespace.setEventLogCursor(KEY, read.get());
			});
			final Thread lateRollback = Thread.ofPlatform().start(() -> {
				awaitQuietly(go);
				namespace.rollBackRunState(KEY, poll, before, after);
			});
			go.countDown();
			newerPoll.join();
			lateRollback.join();

			assertEquals(read.get(), namespace.getEventLogCursor(KEY), "Iteration " + i);
		}
	}

	/**
	 * Waits for the latch.
	 *
	 * @param latch the latch
	 */
	private static void awaitQuietly(final CountDownLatch latch) {
		try {
			latch.await();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
