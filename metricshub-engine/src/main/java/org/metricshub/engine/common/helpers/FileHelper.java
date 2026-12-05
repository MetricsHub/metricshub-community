package org.metricshub.engine.common.helpers;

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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.CONNECTORS;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import org.metricshub.engine.connector.model.common.DeviceKind;

/**
 * Utility class for common file-related operations used by connectors and extensions (path parsing and small string
 * escapes for table transport).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class FileHelper {

	// Path delimiter used in Linux/Unix file systems.
	public static final String SLASH = "/";

	// Path delimiter used in Windows file systems.
	public static final String BACKSLASH = "\\";

	/**
	 * Prefix of UNC paths ({@code \\server\share\...}).
	 */
	private static final String UNC_PREFIX = "\\\\";

	/**
	 * Windows drive designator ({@code C:}) as the first segment of an absolute path.
	 */
	private static final Pattern WINDOWS_DRIVE = Pattern.compile("^[A-Za-z]:$");

	/**
	 * Glob characters, other than the supported {@code *} and {@code ?} wildcards, that must be escaped to match literally.
	 */
	private static final String GLOB_SPECIALS = "[]{}\\";

	/**
	 * Escape string for new lines.
	 */
	private static final String NEW_LINE_ESCAPE_STRING = "@{newLine}@";

	/**
	 * Returns the time of last modification of the specified Path in milliseconds since EPOCH.
	 *
	 * @param path The path to the file.
	 * @return Milliseconds since EPOCH, or 0 (zero) if the file does not exist.
	 * @throws IllegalArgumentException If the specified path is null.
	 */
	public static long getLastModifiedTime(@NonNull Path path) {
		try {
			return Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis();
		} catch (IOException e) {
			return 0;
		}
	}

	/**
	 * Return the path to the connectors directory if the {@link Path} in parameter is a path containing a "connectors" folder.
	 *
	 * @param zipUri The path where to look for the connectors directory
	 * @return The {@link Path} of the connector directory, or {@code null} if no {@code /connectors/} segment is found in the URI string
	 */
	public static Path findConnectorsDirectory(final URI zipUri) {
		final String strPath = zipUri.toString();
		final int connectorsIndex = strPath.lastIndexOf(SLASH + CONNECTORS + SLASH);
		if (connectorsIndex == -1) {
			return null;
		}

		// Determine the starting index based on the operating system (Windows or other)
		final int beginIndex = LocalOsHandler.isWindows() ? "jar:file:///".length() : "jar:file://".length();

		return Paths.get(strPath.substring(beginIndex, connectorsIndex + 1 + CONNECTORS.length()));
	}

	/**
	 * Executes a file system task using the provided URI, environment map, and a runnable task within a try-with-resources block.
	 *
	 * This method creates a new file system based on the specified URI and the provided environment map. It then executes the
	 * provided runnable task within the context of this file system. The file system is automatically closed when the task
	 * completes or if an exception is thrown.
	 *
	 * @param uri The non-null URI specifying the file system to be created.
	 * @param env The non-null map of file system provider-specific properties and options.
	 * @param runnable The non-null task to be executed within the created file system.
	 * @throws IOException If an I/O error occurs while creating or operating on the file system.
	 */
	public static void fileSystemTask(
		@NonNull final URI uri,
		@NonNull final Map<String, ?> env,
		@NonNull final Runnable runnable
	) throws IOException {
		try (FileSystem _ = FileSystems.newFileSystem(uri, env)) {
			runnable.run();
		}
	}

	/**
	 * Executes a file system task using the provided URI, environment map, and a callable task within a try-with-resources block.
	 *
	 * This method creates a new file system based on the specified URI and the provided environment map. It then executes the
	 * provided callable task within the context of this file system. The file system is automatically closed when the task
	 * completes or if an exception is thrown.
	 *
	 * @param <T>      the type of value returned by the callable
	 * @param uri      The non-null URI specifying the file system to be created.
	 * @param env      The non-null map of file system provider-specific properties and options.
	 * @param callable The non-null task to be executed within the created file system.
	 * @return the value returned by {@code callable.call()}
	 * @throws Exception if {@code callable.call()} throws, or if the file system cannot be created
	 */
	public static <T> T fileSystemTask(
		@NonNull final URI uri,
		@NonNull final Map<String, ?> env,
		@NonNull final Callable<T> callable
	) throws Exception {
		try (FileSystem _ = FileSystems.newFileSystem(uri, env)) {
			return callable.call();
		}
	}

	/**
	 * Extracts the extension of a provided filename.
	 *
	 * @param filename The filename from which to extract the extension.
	 * @return The extension of the file (E.g <b>.awk</b>)or an empty string if no extension exists.
	 */
	public static String getExtension(String filename) {
		// Find the last index of '.' in the filename
		final int lastIndex = filename.lastIndexOf('.');

		// Check if the '.' is in a valid position
		if (lastIndex > 0 && lastIndex < filename.length() - 1) {
			return filename.substring(lastIndex);
		}

		// Return an empty string if no extension found
		return MetricsHubConstants.EMPTY;
	}

	/**
	 * Extracts the filename without its extension.
	 *
	 * @param filename The filename from which to remove the extension.
	 * @return The filename without its extension.
	 */
	public static String getBaseName(String filename) {
		// Find the last index of '.' in the filename
		final int lastIndex = filename.lastIndexOf('.');

		// Check if the '.' is in a valid position
		if (lastIndex > 0) {
			return filename.substring(0, lastIndex);
		}

		// Return the whole filename if no valid '.' found
		return filename;
	}

	/**
	 * A file path pattern split into a literal root directory and the remaining path segments.
	 * <p>
	 * The root never contains a wildcard and never ends with the delimiter, except for bare roots
	 * ({@code /}, {@code D:\}, {@code \\server\share}). The segments hold everything after the root; any
	 * segment, directory or filename, may contain the {@code *} and {@code ?} wildcards.
	 * </p>
	 *
	 * @param root      literal root directory
	 * @param segments  path segments after the root (at least one)
	 * @param delimiter path delimiter of the target host
	 */
	public record PathPattern(String root, List<String> segments, String delimiter) {
		/**
		 * @return true when a directory segment (any segment but the last) contains a wildcard
		 */
		public boolean hasDirectoryWildcard() {
			return segments.subList(0, segments.size() - 1).stream().anyMatch(FileHelper::containsWildcard);
		}

		/**
		 * @return the last segment, i.e. the filename pattern
		 */
		public String filename() {
			return segments.get(segments.size() - 1);
		}

		/**
		 * @return the full pattern: the root followed by every segment, joined with the delimiter
		 */
		public String fullPattern() {
			return joinPath(root, String.join(delimiter, segments), delimiter);
		}

		/**
		 * @return the directory pattern: the root followed by every segment but the last, or the root alone when the
		 * pattern has a single segment
		 */
		public String directoryPattern() {
			return segments.size() == 1
				? root
				: joinPath(root, String.join(delimiter, segments.subList(0, segments.size() - 1)), delimiter);
		}
	}

	/**
	 * Checks whether a path segment contains a wildcard ({@code *} or {@code ?}).
	 *
	 * @param segment the path segment to check
	 * @return true when the segment contains at least one wildcard
	 */
	public static boolean containsWildcard(final String segment) {
		return segment != null && (segment.indexOf('*') >= 0 || segment.indexOf('?') >= 0);
	}

	/**
	 * Parses an absolute file path pattern into a literal root and path segments.
	 * <ul>
	 * <li>A trailing delimiter designates a directory and is normalized to {@code *} (all files of the directory).</li>
	 * <li>Windows paths must start with a drive ({@code C:\}) or a UNC prefix ({@code \\server\share}); the server
	 * and share names are always literal.</li>
	 * <li>Other paths must start with {@code /}.</li>
	 * <li>The root is extended with every leading literal directory segment, but never with the last segment.</li>
	 * </ul>
	 *
	 * @param path     the path pattern, possibly containing {@code *} and {@code ?} in any segment
	 * @param hostType the device kind, which determines the path delimiter
	 * @return the parsed pattern, or null when the path is blank, relative or has a wildcard in a UNC server or share
	 */
	public static PathPattern parsePathPattern(final String path, final DeviceKind hostType) {
		if (path == null || path.isBlank()) {
			return null;
		}

		final String delimiter = DeviceKind.WINDOWS.equals(hostType) ? BACKSLASH : SLASH;
		// Not trimmed: leading and trailing spaces are significant in file names
		String normalized = path;

		// A trailing delimiter designates a directory: match all its files
		if (normalized.endsWith(delimiter)) {
			normalized += "*";
		}

		final List<String> parts = Arrays.stream(normalized.split(Pattern.quote(delimiter)))
			.filter(part -> !part.isEmpty())
			.toList();

		// Determine the fixed root, which can never hold a wildcard
		final String fixedRoot;
		final int fixedCount;
		if (DeviceKind.WINDOWS.equals(hostType)) {
			if (normalized.startsWith(UNC_PREFIX)) {
				if (parts.size() < 2 || containsWildcard(parts.get(0)) || containsWildcard(parts.get(1))) {
					return null;
				}
				fixedRoot = UNC_PREFIX + parts.get(0) + BACKSLASH + parts.get(1);
				fixedCount = 2;
			} else if (!parts.isEmpty() && WINDOWS_DRIVE.matcher(parts.get(0)).matches()) {
				fixedRoot = parts.get(0) + BACKSLASH;
				fixedCount = 1;
			} else {
				return null;
			}
		} else if (normalized.startsWith(SLASH)) {
			fixedRoot = SLASH;
			fixedCount = 0;
		} else {
			return null;
		}

		final List<String> remaining = parts.subList(fixedCount, parts.size());
		if (remaining.isEmpty()) {
			return null;
		}

		// Extend the root with the leading literal directory segments, never consuming the last segment
		int literalCount = 0;
		while (literalCount < remaining.size() - 1 && !containsWildcard(remaining.get(literalCount))) {
			literalCount++;
		}

		final String root = literalCount == 0
			? fixedRoot
			: joinPath(fixedRoot, String.join(delimiter, remaining.subList(0, literalCount)), delimiter);

		return new PathPattern(root, List.copyOf(remaining.subList(literalCount, remaining.size())), delimiter);
	}

	/**
	 * Appends a relative path to a root, inserting the delimiter unless the root already ends with it.
	 */
	private static String joinPath(final String root, final String relative, final String delimiter) {
		return root.endsWith(delimiter) ? root + relative : root + delimiter + relative;
	}

	/**
	 * Escapes the glob characters other than {@code *} and {@code ?} so that they match literally.
	 *
	 * @param segment the path segment to escape
	 * @return a glob expression where only {@code *} and {@code ?} act as wildcards
	 */
	public static String escapeGlobSpecials(final String segment) {
		final StringBuilder escaped = new StringBuilder(segment.length());
		for (final char c : segment.toCharArray()) {
			if (GLOB_SPECIALS.indexOf(c) >= 0) {
				escaped.append('\\');
			}
			escaped.append(c);
		}
		return escaped.toString();
	}

	/**
	 * Escapes newline characters in a string by replacing them with a placeholder.
	 * Handles Windows line endings (\r\n) and Unix line endings (\n).
	 *
	 * @param value the string to escape
	 * @return the string with newlines replaced by the configured placeholder, or null if input is null
	 */
	public static String escapeNewLines(final String value) {
		if (value == null) {
			return null;
		}

		// Replace \r\n first (Windows line endings), then handle any remaining \r or \n
		// Use replace() for literal replacements to avoid regex interpretation of $ in replacement string
		return value.replace("\r\n", NEW_LINE_ESCAPE_STRING)
			.replace("\n", NEW_LINE_ESCAPE_STRING)
			.replace("\r", NEW_LINE_ESCAPE_STRING);
	}
}
