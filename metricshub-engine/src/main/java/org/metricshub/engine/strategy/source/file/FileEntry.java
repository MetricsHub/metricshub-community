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
		 * A regular file found by {@link FileTransport#list}: one row of the <code>listFiles</code> source. A null value means
		 * that the transport cannot tell.
		 *
		 * @param path         The path of the file, in the form of its host (<code>C:\x</code>, <code>\\srv\sh\x</code>,
		 *                     <code>/x</code>)
		 * @param name         The name of the file
		 * @param size         The size of the file, in bytes
		 * @param lastModified The time of the last modification, in seconds since the epoch
		 * @param lastAccessed The time of the last access, in seconds since the epoch (advisory)
		 * @param creationTime The creation time, in seconds since the epoch
		 * @param readOnly     Whether the file is read-only: its DOS attribute on Windows, no write permission bit for
		 *                     anyone (owner, group, others) on Unix
		 */
public record FileEntry(
	String path,
	String name,
	long size,
	Long lastModified,
	Long lastAccessed,
	Long creationTime,
	Boolean readOnly
) {}
