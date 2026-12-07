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

/**
 * Where a <code>readFile</code> source with <code>log: true</code> stopped reading a file. Immutable, so that a
 * snapshot of the cursors can be rolled back.
 *
 * @param offset   The offset of the next byte to read
 * @param tail     The bytes before the offset (at most {@link FileSourceRunner#TAIL_LENGTH}), Base64-encoded: the
 *                 file was replaced when they changed
 * @param charset  The name of the charset of the file
 * @param lastSeen The strategy time of the last poll that found the file, in milliseconds
 * @param size     The size of the file at that poll, so that the bytes left unread are known when it is replaced
 * @param orphan   The cursor of the file this one replaced, kept for a while so that the replaced file, renamed by
 *                 a rotation, continues from it; null if none
 * @param startedAtEnd Whether the poll that created the cursor placed it at the end of the file, returning no line
 *                 of it: a rollback of that poll keeps it
 */
public record FileCursor(
	long offset,
	String tail,
	String charset,
	long lastSeen,
	long size,
	FileCursor orphan,
	boolean startedAtEnd
) {
	/**
	 * A cursor after the lines a poll returned.
	 *
	 * @param offset   The offset of the next byte to read
	 * @param tail     The bytes before the offset, Base64-encoded
	 * @param charset  The name of the charset of the file
	 * @param lastSeen The strategy time of the last poll that found the file, in milliseconds
	 * @param size     The size of the file at that poll
	 * @param orphan   The cursor of the file this one replaced, null if none
	 */
	public FileCursor(long offset, String tail, String charset, long lastSeen, long size, FileCursor orphan) {
		this(offset, tail, charset, lastSeen, size, orphan, false);
	}
}
