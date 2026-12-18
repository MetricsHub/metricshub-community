package org.metricshub.engine.strategy.source.file;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2026 MetricsHub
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
import java.util.Set;
import org.metricshub.engine.telemetry.RunStateValue;

/**
 * The files of a <code>readFile</code> source with <code>log: true</code>, kept in the run state of the namespace.
 * Immutable.
 *
 * @param cursors      The cursors, by file path (lower case on a Windows host)
 * @param toStartAtEnd The files that the source failed to read during its first poll: the first read that succeeds
 *                     starts at the end of the file, as the first poll would have
 */
public record LogFiles(Map<String, FileCursor> cursors, Set<String> toStartAtEnd) implements RunStateValue {
	/**
	 * No file.
	 */
	public static final LogFiles EMPTY = new LogFiles(Map.of(), Set.of());

	/**
	 * @param key    The file path
	 * @param cursor The cursor of the file, null to remove it
	 * @return these files with the given cursor
	 */
	public LogFiles withCursor(final String key, final FileCursor cursor) {
		final Map<String, FileCursor> copy = new HashMap<>(cursors);
		if (cursor == null) {
			copy.remove(key);
		} else {
			copy.put(key, cursor);
		}
		return new LogFiles(Map.copyOf(copy), toStartAtEnd);
	}

	/**
	 * @param path       The file path
	 * @param startAtEnd Whether the first read of the file that succeeds starts at its end
	 * @return these files with the given file to start at its end, or without it
	 */
	public LogFiles withStartAtEnd(final String path, final boolean startAtEnd) {
		if (toStartAtEnd.contains(path) == startAtEnd) {
			return this;
		}
		final Set<String> copy = new HashSet<>(toStartAtEnd);
		if (startAtEnd) {
			copy.add(path);
		} else {
			copy.remove(path);
		}
		return new LogFiles(cursors, Set.copyOf(copy));
	}

	/**
	 * Rolls back the poll that left these files: each cursor still where the poll left it goes back to where it was (a
	 * cursor the poll created is removed, a cursor it pruned comes back). The poll returned no line of a file it started
	 * at its end, or left to start there: such a cursor stays, as do the files to start at their end, also when another
	 * instance of the same first poll keeps the source past its first poll.
	 */
	@Override
	public Object rollBack(final Object before, final Object current) {
		final LogFiles was = before instanceof LogFiles files ? files : EMPTY;
		final LogFiles now = current instanceof LogFiles files ? files : EMPTY;
		final Map<String, FileCursor> rolledBack = new HashMap<>(now.cursors);
		final Set<String> keys = new HashSet<>(was.cursors.keySet());
		keys.addAll(cursors.keySet());
		for (final String key : keys) {
			final FileCursor previous = was.cursors.get(key);
			final FileCursor left = cursors.get(key);
			if ((previous == null && left.startedAtEnd()) || !Objects.equals(now.cursors.get(key), left)) {
				continue;
			}
			if (previous == null) {
				rolledBack.remove(key);
			} else {
				rolledBack.put(key, previous);
			}
		}
		return new LogFiles(Map.copyOf(rolledBack), now.toStartAtEnd);
	}
}
