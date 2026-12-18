package org.metricshub.engine.telemetry;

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

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Builder.Default;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import lombok.ToString;
import org.metricshub.engine.awk.AwkMemory;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.source.file.FileCursor;
import org.metricshub.engine.strategy.source.file.LogFiles;

/**
 * Represents a namespace for a connector, containing information about source tables and related settings.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class ConnectorNamespace {

	/**
	 * The end of the run state key of the poll times and cursor of an incremental source.
	 */
	private static final String POLL = " poll";

	/**
	 * The end of the run state key of the cursor of an event log source.
	 */
	private static final String EVENT_LOG = " eventLog";

	/**
	 * The end of the run state key of the files of a readFile source with <code>log: true</code>.
	 */
	private static final String LOG_FILES = " logFiles";

	@Default
	private Map<String, SourceResult> sourceResults = new ConcurrentHashMap<>();

	/**
	 * Keys of the sources that did not answer the last time they ran: they failed, or they had data before and came back
	 * empty after the retry. A job reading such a source through a reference does not remove monitors.
	 */
	@Default
	private Set<String> unansweredSourceKeys = ConcurrentHashMap.newKeySet();

	/**
	 * By monitor type, the strategy time of the last run whose job could not tell which monitors are gone: a source
	 * failed or did not answer, the job was interrupted, or it reads an incremental source. The monitors of such a run
	 * are neither removed nor reported missing.
	 */
	@Default
	private Map<String, Long> untrustedRuns = new ConcurrentHashMap<>();

	private String automaticWmiNamespace;
	private String automaticWbemNamespace;
	private boolean isStatusOk;

	/**
	 * What the sources, their computes and the mappings keep from one poll to the next, by key. A key that starts with a
	 * source key belongs to that source: it is rolled back with the jobs that run the source (see
	 * {@link #rollBackRunState}). A key ends with <code>#&lt;monitor id&gt;</code> when the job runs once per monitor. A
	 * value is immutable: its owner replaces it, never changes it, and a rollback compares it with the one the poll left,
	 * unless it is a {@link RunStateValue} with its own rule. The cursors and poll times of the incremental sources are
	 * kept there (see {@link #beginPollAt}, {@link #getSourceCursor}, {@link #getEventLogCursor}, {@link #getLogFiles}),
	 * as are the globals of the <code>persistent</code> AWK scripts (see {@link #getAwkMemory}).
	 */
	@Default
	@EqualsAndHashCode.Exclude
	@ToString.Exclude
	private Map<String, Object> runState = new ConcurrentHashMap<>();

	/**
	 * The <code>persistent</code> AWK scripts, by the key of their globals in the run state: the key of the awk source,
	 * the compute key (<code>&lt;source key&gt; -&gt; computes[i]</code>) of the awk compute, the
	 * <code>monitors.&lt;type&gt;.&lt;job&gt;.mapping</code> location of the prepare script, followed by
	 * <code>@&lt;script hash&gt;</code>, and by <code>#&lt;monitor id&gt;</code> when the job runs once per monitor.
	 */
	@Default
	@EqualsAndHashCode.Exclude
	@ToString.Exclude
	private Map<String, AwkMemory> awkMemories = new ConcurrentHashMap<>();

	@Default
	private ReentrantLock forceSerializationLock = new ReentrantLock(true);

	/**
	 * The force serialized requests of a job cut short that may still be talking to the device: each one terminates
	 * when its request ends. The next force serialized request waits for them.
	 */
	@Default
	@EqualsAndHashCode.Exclude
	@ToString.Exclude
	private Queue<ExecutorService> serializedRequestsInFlight = new ConcurrentLinkedQueue<>();

	/**
	 * The number of the last poll of each incremental source, by source key: a rollback applies only to the last poll.
	 */
	@Default
	@EqualsAndHashCode.Exclude
	@ToString.Exclude
	private Map<String, Long> sourcePolls = new ConcurrentHashMap<>();

	/**
	 * Tracks the number of consecutive detection re-validation failures.
	 * When this counter reaches the configured threshold, the connector is considered
	 * to no longer match the host and its collect/discovery job is stopped.
	 * The counter is reset to zero on each successful detection re-validation.
	 */
	@Default
	private int consecutiveDetectionFailures = 0;

	/**
	 * Increments the consecutive detection failure counter and returns the new value.
	 *
	 * @return the incremented failure count
	 */
	public int incrementDetectionFailures() {
		return ++consecutiveDetectionFailures;
	}

	/**
	 * Resets the consecutive detection failure counter to zero.
	 */
	public void resetDetectionFailures() {
		consecutiveDetectionFailures = 0;
	}

	/**
	 * Add a source in the current sourceResults map
	 *
	 * @param key sourceResult key
	 * @param sourceResult sourceResult instance
	 */
	public void addSourceResult(@NonNull String key, @NonNull SourceResult sourceResult) {
		sourceResults.put(key, sourceResult);
	}

	/**
	 * Get the {@link SourceResult} identified with the given key
	 *
	 * @param key sourceResult key
	 * @return return existing {@link SourceResult} object
	 */
	public SourceResult getSourceResult(@NonNull String key) {
		return sourceResults.get(key);
	}

	/**
	 * Gets the event log cursor (RecordNumber) for the specified source.
	 *
	 * @param sourceKey the source key identifying the event log source
	 * @return the cursor value, or null if not set
	 */
	public Integer getEventLogCursor(@NonNull String sourceKey) {
		return (Integer) runState.get(sourceKey + EVENT_LOG);
	}

	/**
	 * Sets the event log cursor (RecordNumber) for the specified source.
	 *
	 * @param sourceKey the source key identifying the event log source
	 * @param cursor the cursor value to set.
	 */
	public void setEventLogCursor(@NonNull String sourceKey, @NonNull Integer cursor) {
		runState.put(sourceKey + EVENT_LOG, cursor);
	}

	/**
	 * Gets the cursors of the specified readFile source with <code>log: true</code>, and the files to start at their
	 * end.
	 *
	 * @param sourceKey the source key
	 * @return the files of the source; never null
	 */
	public LogFiles getLogFiles(@NonNull String sourceKey) {
		return runState.get(sourceKey + LOG_FILES) instanceof LogFiles files ? files : LogFiles.EMPTY;
	}

	/**
	 * Replaces the files of the specified readFile source atomically, for the entries of a source that run in parallel.
	 *
	 * @param sourceKey the source key
	 * @param update    gives the new files from the current ones
	 */
	public void updateLogFiles(@NonNull String sourceKey, @NonNull UnaryOperator<LogFiles> update) {
		runState.compute(
			sourceKey + LOG_FILES,
			(_, files) -> update.apply(files instanceof LogFiles f ? f : LogFiles.EMPTY)
		);
	}

	/**
	 * Gets the cursors of the specified readFile source, by file.
	 *
	 * @param sourceKey the source key
	 * @return an immutable map of file to cursor; never null
	 */
	public Map<String, FileCursor> getFileCursors(@NonNull String sourceKey) {
		return getLogFiles(sourceKey).cursors();
	}

	/**
	 * Gets the paths of the files that the specified readFile source failed to read during its first poll.
	 *
	 * @param sourceKey the source key
	 * @return an immutable set of paths; never null
	 */
	public Set<String> getFilesToStartAtEnd(@NonNull String sourceKey) {
		return getLogFiles(sourceKey).toStartAtEnd();
	}

	/**
	 * Takes over the run state, with the cursors and poll times of the incremental sources, of the namespace of the same
	 * connector before a configuration reload, so that the entries added since the last poll are not lost: a first poll
	 * would start at the end of each log. The keys of the sources that no longer exist are never polled. This namespace,
	 * created by the reload, has not polled yet: it shares the maps of the previous one, poll numbers included, instead
	 * of copying them, so that a poll of the previous namespace still running (cancelled by the reload) moves or rolls
	 * back the run state this namespace reads.
	 *
	 * @param previous the namespace of the connector before the reload
	 */
	public void carryOverSourceCursors(@NonNull ConnectorNamespace previous) {
		sourcePolls = previous.sourcePolls;
		runState = previous.runState;
		awkMemories = previous.awkMemories;
	}

	/**
	 * The <code>persistent</code> AWK script at the given location, whose globals are kept in the run state, under a key
	 * that starts with the location. Another script at that location, after a reload that changed the connector, starts
	 * empty: the globals of one script may not fit another.
	 *
	 * @param key       the location of the script: the key of the awk source, the compute key of the awk compute, the
	 *                  monitors.&lt;type&gt;.&lt;job&gt;.mapping location of the prepare script
	 * @param script    the script
	 * @param monitorId the id of the monitor when the job runs once per monitor, <code>null</code> otherwise
	 * @return the memory of the script
	 */
	public AwkMemory getAwkMemory(@NonNull String key, @NonNull String script, String monitorId) {
		final String location = key + "@" + Integer.toHexString(script.hashCode());
		return awkMemories.computeIfAbsent(
			monitorId == null ? location : location + "#" + monitorId,
			stateKey -> new AwkMemory(runState, stateKey)
		);
	}

	/**
	 * Forgets the run state of the monitors that are gone, in a job that runs once per monitor.
	 *
	 * @param prefix     the start of the run state keys of the job
	 * @param monitorIds the ids of the monitors of the job
	 */
	public void forgetRunStateExcept(@NonNull String prefix, @NonNull Set<String> monitorIds) {
		final Predicate<String> gone = key -> {
			// Only a monitor id may hold a '#'
			final int hash = key.indexOf('#');
			return hash > 0 && key.startsWith(prefix) && !monitorIds.contains(key.substring(hash + 1));
		};
		runState.keySet().removeIf(gone);
		awkMemories.keySet().removeIf(gone);
	}

	/**
	 * Gets the run state of a source: what the source itself, its computes and the computes of its entries keep, for
	 * every monitor.
	 *
	 * @param sourceKey the source key, which ends with <code>}</code>: no other source's key starts with it
	 * @return a copy of the run state of the source, by key
	 */
	public Map<String, Object> getRunState(@NonNull String sourceKey) {
		final Map<String, Object> state = new HashMap<>();
		runState.forEach((key, value) -> {
			if (key.startsWith(sourceKey)) {
				state.put(key, value);
			}
		});
		return state;
	}

	/**
	 * Puts back the run state that a source had before a poll that is rolled back, so that the next poll returns its
	 * entries again, except the values a later run replaced: a value the run state still holds as the poll left it goes
	 * back to where it was, unless it is a {@link RunStateValue}, which decides. For an incremental source, nothing is
	 * rolled back once a newer poll of the source began.
	 *
	 * @param sourceKey the source key
	 * @param poll      the number of the poll (see {@link #beginPoll(String)}), 0 for a source that is not incremental
	 * @param before    the run state of the source before the poll, as {@link #getRunState(String)} gave it
	 * @param after     the run state of the source that the poll left
	 */
	public synchronized void rollBackRunState(
		@NonNull String sourceKey,
		final long poll,
		@NonNull Map<String, Object> before,
		@NonNull Map<String, Object> after
	) {
		if (poll != 0L && !Long.valueOf(poll).equals(sourcePolls.get(sourceKey))) {
			return;
		}
		final Set<String> keys = new HashSet<>(before.keySet());
		keys.addAll(after.keySet());
		for (final String key : keys) {
			final Object was = before.get(key);
			final Object left = after.get(key);
			runState.compute(
				key,
				(_, current) -> left instanceof RunStateValue value
					? value.rollBack(was, current)
					: Objects.equals(current, left) ? was : current
			);
		}
	}

	/**
	 * Begins the poll of the specified incremental source at the given strategy time, unless it already began (another
	 * entry or instance of the same poll).
	 *
	 * @param sourceKey the source key
	 * @param time      the strategy time
	 * @return the poll times of the source
	 */
	public PollTimes beginPollAt(@NonNull String sourceKey, final long time) {
		return ((SourcePoll) runState.compute(sourceKey + POLL, (_, poll) -> {
			final SourcePoll polled = (SourcePoll) poll;
			return new SourcePoll(
				PollTimes.begin(polled == null ? null : polled.times(), time),
				polled == null ? null : polled.cursor()
			);
		})).times();
	}

	/**
	 * Gets the poll times of the specified incremental source.
	 *
	 * @param sourceKey the source key
	 * @return the poll times, or null before the first poll
	 */
	public PollTimes getPollTimes(@NonNull String sourceKey) {
		return runState.get(sourceKey + POLL) instanceof SourcePoll poll ? poll.times() : null;
	}

	/**
	 * Gets the cursor an extension stored for the specified incremental source.
	 *
	 * @param sourceKey the source key
	 * @return the cursor, or null before the first poll
	 */
	public Object getSourceCursor(@NonNull String sourceKey) {
		return runState.get(sourceKey + POLL) instanceof SourcePoll poll ? poll.cursor() : null;
	}

	/**
	 * Stores the cursor of the specified incremental source for its next poll.
	 *
	 * @param sourceKey the source key
	 * @param cursor    the cursor, owned by the extension
	 */
	public void setSourceCursor(@NonNull String sourceKey, @NonNull Object cursor) {
		updateSourceCursor(sourceKey, _ -> cursor);
	}

	/**
	 * Replaces the cursor of the specified incremental source atomically, for the entries of a source that run in
	 * parallel.
	 *
	 * @param sourceKey the source key
	 * @param update    gives the new cursor from the current one (null before the first poll)
	 */
	public void updateSourceCursor(@NonNull String sourceKey, @NonNull UnaryOperator<Object> update) {
		runState.compute(sourceKey + POLL, (_, poll) -> {
			final PollTimes times = poll == null ? null : ((SourcePoll) poll).times();
			final Object cursor = update.apply(poll == null ? null : ((SourcePoll) poll).cursor());
			return times == null && cursor == null ? null : new SourcePoll(times, cursor);
		});
	}

	/**
	 * Begins a poll of the specified incremental source, before its run state is read. Its time is begun once it is,
	 * see {@link #beginPollAt}: a rollback then restores the poll times as well.
	 *
	 * @param sourceKey the source key
	 * @return the number of this poll, to pass to {@link #rollBackRunState}
	 */
	public synchronized long beginPoll(@NonNull String sourceKey) {
		return sourcePolls.merge(sourceKey, 1L, Long::sum);
	}

	/**
	 * The poll times of an incremental source and the cursor its extension (or its listFiles marks) owns, rolled back
	 * together. The cursor that the first poll of the source created (no cursor nor poll time before it) stays with the
	 * poll times of that first poll: a first poll returns nothing, and a set of path patterns first polled after it (a
	 * new entry of an executeForEachEntryOf) is not a first poll. A cursor created by a later poll (the first entry of an
	 * executeForEachEntryOf without entry at the first poll) is removed.
	 *
	 * @param times  the poll times, null if none
	 * @param cursor the cursor, immutable, null if none
	 */
	private record SourcePoll(PollTimes times, Object cursor) implements RunStateValue {
		@Override
		public Object rollBack(final Object before, final Object current) {
			if (!equals(current)) {
				return current;
			}
			return before == null && cursor != null ? this : before;
		}
	}
}
