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

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.metricshub.engine.connector.model.common.DeviceKind;

/**
 * The file access of one host, for the <code>listFiles</code> and <code>readFile</code> sources: the local file system
 * of the collector, SFTP or WinRM. {@link FileSourceRunner} does the rest. One transport serves one source poll.
 */
public interface FileTransport extends AutoCloseable {
	/**
	 * @return The type of the host, which gives the syntax of its paths
	 */
	DeviceKind hostType();

	/**
	 * Lists the regular files that match a query. A directory that does not exist or cannot be read gives no file.
	 *
	 * @param query What to look for
	 * @return The files found, in any order
	 * @throws IOException When the host cannot be reached or answers with an error
	 */
	List<FileEntry> list(FileQuery query) throws IOException;

	/**
	 * Reads bytes of a file.
	 *
	 * @param path   The literal path of the file
	 * @param offset Where to start, in bytes
	 * @param length How many bytes to read at most
	 * @return The bytes and the size of the file, empty when the file does not exist
	 * @throws IOException When the host cannot be reached or the file cannot be read
	 */
	Optional<ReadResult> read(String path, long offset, int length) throws IOException;

	@Override
	default void close() throws IOException {
		// Nothing to release by default
	}
}
