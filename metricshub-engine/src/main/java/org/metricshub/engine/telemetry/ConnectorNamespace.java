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

import java.util.HashSet;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.UnaryOperator;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Builder.Default;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import lombok.ToString;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.source.file.FileCursor;

/**
 * Represents a namespace for a connector, containing information about source tables and related settings.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class ConnectorNamespace {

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

	@Default
	private Map<String, Integer> eventLogSourceCursors = new ConcurrentHashMap<>();

	/**
	 * The cursors of the readFile sources with <code>log: true</code>, by source key, then by file path (lower case on
	 * a Windows host).
	 */
	@Default
	private Map<String, Map<String, FileCursor>> fileCursors = new ConcurrentHashMap<>();

	/**
	 * The poll times of the incremental sources, by source key.
	 */
	@Default
	private Map<String, PollTimes> pollTimes = new ConcurrentHashMap<>();

	/**
	 * The files that the readFile sources with <code>log: true</code> failed to read during their first poll, by source
	 * key: the first read that succeeds starts at the end of the file, as the first poll would have.
	 */
	@Default
	private Map<String, Set<String>> filesToStartAtEnd = new ConcurrentHashMap<>();

	/**
	 * The cursor of each incremental source handled by an extension (the ipmiSel source, for one), or the marks of a
	 * listFiles source with <code>modifiedSince: lastPoll</code>, by source key. The code that runs the source owns the
	 * type of the cursor, immutable: a rollback compares it with the one the poll left.
	 */
	@Default
	private Map<String, Object> sourceCursors = new ConcurrentHashMap<>();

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
		return eventLogSourceCursors.get(sourceKey);
	}

	/**
	 * Sets the event log cursor (RecordNumber) for the specified source.
	 *
	 * @param sourceKey the source key identifying the event log source
	 * @param cursor the cursor value to set.
	 */
	public void setEventLogCursor(@NonNull String sourceKey, @NonNull Integer cursor) {
		eventLogSourceCursors.put(sourceKey, cursor);
	}

	/**
	 * Gets the cursors of the specified readFile source, by file. The map is created on first access.
	 *
	 * @param sourceKey the source key
	 * @return a mutable map of file to cursor; never null
	 */
	public Map<String, FileCursor> getFileCursors(@NonNull String sourceKey) {
		return fileCursors.computeIfAbsent(sourceKey, _ -> new ConcurrentHashMap<>());
	}

	/**
	 * Gets the paths of the files that the specified readFile source failed to read during its first poll. The set is
	 * created on first access.
	 *
	 * @param sourceKey the source key
	 * @return a mutable set of paths; never null
	 */
	public Set<String> getFilesToStartAtEnd(@NonNull String sourceKey) {
		return filesToStartAtEnd.computeIfAbsent(sourceKey, _ -> ConcurrentHashMap.newKeySet());
	}

	/**
	 * Takes over the cursors and poll times of the incremental sources of the namespace of the same connector before a
	 * configuration reload, so that the entries added since the last poll are not lost: a first poll would start at the
	 * end of each log. The keys of the sources that no longer exist are never polled. This namespace, created by the
	 * reload, has not polled yet: it shares the maps of the previous one, poll numbers included, instead of copying
	 * them, so that a poll of the previous namespace still running (cancelled by the reload) moves or rolls back the
	 * cursors and poll times this namespace reads, all together.
	 *
	 * @param previous the namespace of the connector before the reload
	 */
	public void carryOverSourceCursors(@NonNull ConnectorNamespace previous) {
		eventLogSourceCursors = previous.eventLogSourceCursors;
		sourceCursors = previous.sourceCursors;
		fileCursors = previous.fileCursors;
		pollTimes = previous.pollTimes;
		filesToStartAtEnd = previous.filesToStartAtEnd;
		sourcePolls = previous.sourcePolls;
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
		return pollTimes.compute(sourceKey, (_, polls) -> PollTimes.begin(polls, time));
	}

	/**
	 * Gets the cursor an extension stored for the specified incremental source.
	 *
	 * @param sourceKey the source key
	 * @return the cursor, or null before the first poll
	 */
	public Object getSourceCursor(@NonNull String sourceKey) {
		return sourceCursors.get(sourceKey);
	}

	/**
	 * Stores the cursor of the specified incremental source for its next poll.
	 *
	 * @param sourceKey the source key
	 * @param cursor    the cursor, owned by the extension
	 */
	public void setSourceCursor(@NonNull String sourceKey, @NonNull Object cursor) {
		sourceCursors.put(sourceKey, cursor);
	}

	/**
	 * Replaces the cursor of the specified incremental source atomically, for the entries of a source that run in
	 * parallel.
	 *
	 * @param sourceKey the source key
	 * @param update    gives the new cursor from the current one (null before the first poll)
	 */
	public void updateSourceCursor(@NonNull String sourceKey, @NonNull UnaryOperator<Object> update) {
		sourceCursors.compute(sourceKey, (_, cursor) -> update.apply(cursor));
	}

	/**
	 * The cursors of an incremental source at one point in time: its event log cursor, the cursor its extension owns
	 * its readFile cursors and its poll times.
	 *
	 * @param eventLog    The event log cursor, null if none
	 * @param source      The cursor the extension owns, null if none
	 * @param fileCursors A copy of the readFile cursors, by file
	 * @param pollTimes   The poll times of the source, null if none
	 */
	public record SourceCursors(
		Integer eventLog,
		Object source,
		Map<String, FileCursor> fileCursors,
		PollTimes pollTimes
	) {}

	/**
	 * Gets a snapshot of the cursors of the specified incremental source.
	 *
	 * @param sourceKey the source key
	 * @return the cursors as they are now
	 */
	public SourceCursors getSourceCursors(@NonNull String sourceKey) {
		return new SourceCursors(
			eventLogSourceCursors.get(sourceKey),
			sourceCursors.get(sourceKey),
			Map.copyOf(getFileCursors(sourceKey)),
			pollTimes.get(sourceKey)
		);
	}

	/**
	 * Begins a poll of the specified incremental source, before its cursors are read. Its time is begun once they are,
	 * see {@link #beginPollAt}: a rollback then restores the poll times as well.
	 *
	 * @param sourceKey the source key
	 * @return the number of this poll, to pass to {@link #rollBackSourceCursors}
	 */
	public synchronized long beginPoll(@NonNull String sourceKey) {
		return sourcePolls.merge(sourceKey, 1L, Long::sum);
	}

	/**
	 * Rolls back a poll of the specified incremental source whose entries were not mapped, so that the next poll
	 * returns them again: each cursor the poll moved goes back to where it was. Nothing is rolled back once a newer
	 * poll of the source began, and a cursor that changed since the poll (moved by another run) is left as it is. The
	 * poll returned no line of a file it started at its end, or left to start there: such a cursor stays, as do the files
	 * to start at their end, also when another instance of the same first poll keeps the source past its first poll.
	 * Likewise, the cursor of an extension or of a listFiles source that the first poll of the source created (no cursor
	 * nor poll time before it) stays with the poll times of that first poll: a first poll returns nothing, and a set of
	 * path patterns first polled after it (a new entry of an executeForEachEntryOf) is not a first poll. A cursor created
	 * by a later poll (the first entry of an executeForEachEntryOf without entry at the first poll) is removed.
	 *
	 * @param sourceKey the source key
	 * @param poll      the number of the poll, returned by {@link #beginPoll}
	 * @param before    the cursors before the poll
	 * @param after     the cursors right after the poll
	 */
	public synchronized void rollBackSourceCursors(
		@NonNull String sourceKey,
		final long poll,
		@NonNull SourceCursors before,
		@NonNull SourceCursors after
	) {
		if (!Long.valueOf(poll).equals(sourcePolls.get(sourceKey))) {
			return;
		}
		rollBack(eventLogSourceCursors, sourceKey, before.eventLog(), after.eventLog());
		if (before.source() != null || before.pollTimes() != null || after.source() == null) {
			rollBack(sourceCursors, sourceKey, before.source(), after.source());
			rollBack(pollTimes, sourceKey, before.pollTimes(), after.pollTimes());
		}
		// A cursor the poll created is removed, a cursor it pruned comes back
		final Map<String, FileCursor> cursors = getFileCursors(sourceKey);
		final Set<String> keys = new HashSet<>(before.fileCursors().keySet());
		keys.addAll(after.fileCursors().keySet());
		for (final String key : keys) {
			final FileCursor created = before.fileCursors().containsKey(key) ? null : after.fileCursors().get(key);
			if (created == null || !created.startedAtEnd()) {
				rollBack(cursors, key, before.fileCursors().get(key), after.fileCursors().get(key));
			}
		}
	}

	/**
	 * Puts the given key of the given concurrent map back to its value before a poll, atomically and only if it still
	 * holds the value the poll left.
	 *
	 * @param map    the concurrent map of cursors
	 * @param key    the key
	 * @param before the value before the poll, null if absent
	 * @param after  the value the poll left, null if absent
	 */
	private static <K, V> void rollBack(final Map<K, V> map, final K key, final V before, final V after) {
		if (after == null) {
			if (before != null) {
				map.putIfAbsent(key, before);
			}
			return;
		}
		if (after.equals(before)) {
			return;
		}
		if (before == null) {
			map.remove(key, after);
		} else {
			map.replace(key, after, before);
		}
	}
}
