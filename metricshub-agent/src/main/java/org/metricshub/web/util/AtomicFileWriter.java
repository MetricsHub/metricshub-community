package org.metricshub.web.util;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Agent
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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.metricshub.engine.security.SecurityManager;

/**
 * Atomic writes of the text files edited in the Web UI.
 */
public final class AtomicFileWriter {

	private AtomicFileWriter() {}

	/**
	 * Writes a UTF-8 file through a temporary file in the same directory, moved over the target, so no reader ever
	 * sees a partial file. The temporary file never remains, even when the write fails.
	 * <p>
	 * Every configuration write wakes the configuration directory watcher, which reads all the configuration files
	 * again. On Windows, a file being read cannot be replaced:
	 * {@link SecurityManager#moveDurably(Path, Path)} tries again until the reader is done.
	 *
	 * @param target  the file to create or replace; its missing parent directories are created
	 * @param content the new content of the file
	 * @throws IOException when the file cannot be written or replaced
	 */
	public static void write(final Path target, final String content) throws IOException {
		final Path directory = target.getParent();
		Files.createDirectories(directory);
		final Path temporaryFile = Files.createTempFile(directory, target.getFileName() + ".", ".tmp");
		try {
			Files.writeString(temporaryFile, content, StandardCharsets.UTF_8);
			SecurityManager.moveDurably(temporaryFile, target);
		} finally {
			Files.deleteIfExists(temporaryFile);
		}
	}
}
