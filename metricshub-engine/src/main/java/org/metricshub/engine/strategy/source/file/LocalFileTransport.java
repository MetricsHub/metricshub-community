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

import static java.nio.file.FileVisitOption.FOLLOW_LINKS;
import static org.metricshub.engine.common.helpers.FileHelper.containsWildcard;
import static org.metricshub.engine.common.helpers.FileHelper.escapeGlobSpecials;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributes;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.helpers.LocalOsHandler;
import org.metricshub.engine.connector.model.common.DeviceKind;

/**
 * The files of the collector itself, through Java NIO.
 * <ul>
 * <li>Links to files are followed. Links to directories, junctions and reparse points are never descended into, except
 * a literal directory of the pattern.</li>
 * <li>A directory that cannot be read is skipped.</li>
 * <li>The creation time is known on Windows only (Linux file systems often do not keep it).</li>
 * <li>A wildcard directory segment does not match dot-prefixed directories on Unix, like a shell glob.</li>
 * <li>Read-only: the DOS attribute on Windows, no write permission bit for anyone elsewhere.</li>
 * </ul>
 */
@Slf4j
public class LocalFileTransport implements FileTransport {

	private static final boolean WINDOWS = LocalOsHandler.isWindows();

	private static final Set<PosixFilePermission> WRITE_PERMISSIONS = Set.of(
		PosixFilePermission.OWNER_WRITE,
		PosixFilePermission.GROUP_WRITE,
		PosixFilePermission.OTHERS_WRITE
	);

	@Override
	public DeviceKind hostType() {
		return WINDOWS ? DeviceKind.WINDOWS : DeviceKind.LINUX;
	}

	@Override
	public List<FileEntry> list(final FileQuery query) throws IOException {
		final List<FileEntry> files = new ArrayList<>();
		collect(Path.of(query.pattern().root()), query.pattern().segments(), 0, query, files);
		return files;
	}

	/**
	 * Walks one segment of the pattern under a directory.
	 *
	 * @param directory The directory
	 * @param segments  The segments of the pattern
	 * @param index     The index of the segment to match in the directory
	 * @param query     The query
	 * @param files     The files found so far
	 */
	private static void collect(
		final Path directory,
		final List<String> segments,
		final int index,
		final FileQuery query,
		final List<FileEntry> files
	) throws IOException {
		final String segment = segments.get(index);
		if (index == segments.size() - 1) {
			if (query.recursive()) {
				walk(directory, segment, query, files);
			} else if (!containsWildcard(segment)) {
				add(directory.resolve(segment), query, files);
			} else {
				forEachMatch(directory, segment, path -> add(path, query, files));
			}
		} else if (!containsWildcard(segment)) {
			final Path candidate = directory.resolve(segment);
			if (Files.isDirectory(candidate)) {
				collect(candidate, segments, index + 1, query, files);
			}
		} else {
			forEachMatch(directory, segment, path -> {
				// On Unix, like a shell glob, a wildcard does not match a dot-prefixed directory
				if (
					isPlainDirectory(path) &&
						(WINDOWS || segment.startsWith(".") || !path.getFileName().toString().startsWith("."))
				) {
					collect(path, segments, index + 1, query, files);
				}
			});
		}
	}

	/**
	 * An action on a path that may throw an {@link IOException}.
	 */
	@FunctionalInterface
	private interface PathAction {
		void accept(Path path) throws IOException;
	}

	/**
	 * Runs an action on each entry of a directory whose name matches a segment. A directory that cannot be listed has
	 * no entry.
	 */
	private static void forEachMatch(final Path directory, final String segment, final PathAction action)
		throws IOException {
		try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, escapeGlobSpecials(segment))) {
			for (final Path path : stream) {
				action.accept(path);
			}
		} catch (IOException e) {
			log.debug("Unable to list directory {}: {}", directory, e.getMessage());
		}
	}

	/**
	 * Whether the given path is a directory itself, not a link, a junction or a reparse point.
	 */
	private static boolean isPlainDirectory(final Path path) {
		try {
			final BasicFileAttributes attributes = Files.readAttributes(
				path,
				BasicFileAttributes.class,
				LinkOption.NOFOLLOW_LINKS
			);
			return attributes.isDirectory() && !attributes.isOther();
		} catch (IOException e) {
			return false;
		}
	}

	/**
	 * Adds the files whose name matches the given segment in a directory and in the directories below, up to the
	 * maximum depth of the query.
	 */
	private static void walk(
		final Path directory,
		final String segment,
		final FileQuery query,
		final List<FileEntry> files
	) throws IOException {
		final PathMatcher matcher = directory.getFileSystem().getPathMatcher("glob:" + escapeGlobSpecials(segment));
		// Links followed for the literal directory of the pattern, which may be one; never below it
		Files.walkFileTree(directory, Set.of(FOLLOW_LINKS), Math.max(1, query.maxDepth()), new SimpleFileVisitor<>() {
			@Override
			public FileVisitResult preVisitDirectory(final Path dir, final BasicFileAttributes attributes) {
				return dir.equals(directory) || isPlainDirectory(dir) ? FileVisitResult.CONTINUE : FileVisitResult.SKIP_SUBTREE;
			}

			@Override
			public FileVisitResult visitFile(final Path file, final BasicFileAttributes attributes) {
				if (matcher.matches(file.getFileName())) {
					add(file, query, files);
				}
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFileFailed(final Path file, final IOException e) {
				log.debug("Unable to read {}: {}", file, e.getMessage());
				return FileVisitResult.CONTINUE;
			}
		});
	}

	/**
	 * Adds the given path when it is a regular file (or a link to one) modified since the time of the query.
	 */
	private static void add(final Path path, final FileQuery query, final List<FileEntry> files) {
		final BasicFileAttributes attributes;
		try {
			attributes = WINDOWS
				? Files.readAttributes(path, DosFileAttributes.class)
				: Files.readAttributes(path, PosixFileAttributes.class);
		} catch (IOException e) {
			return;
		}
		final long lastModified = attributes.lastModifiedTime().to(TimeUnit.SECONDS);
		if (!attributes.isRegularFile() || (query.modifiedSince() != null && lastModified < query.modifiedSince())) {
			return;
		}
		final boolean readOnly = attributes instanceof DosFileAttributes dos
			? dos.isReadOnly()
			: Collections.disjoint(((PosixFileAttributes) attributes).permissions(), WRITE_PERMISSIONS);
		files.add(
			new FileEntry(
				path.toString(),
				path.getFileName().toString(),
				attributes.size(),
				lastModified,
				attributes.lastAccessTime().to(TimeUnit.SECONDS),
				WINDOWS ? attributes.creationTime().to(TimeUnit.SECONDS) : null,
				readOnly
			)
		);
	}

	@Override
	public Optional<ReadResult> read(final String path, final long offset, final int length) throws IOException {
		try (FileChannel channel = FileChannel.open(Path.of(path), StandardOpenOption.READ)) {
			final long size = channel.size();
			if (size == 0 && Files.isRegularFile(Path.of(path))) {
				// procfs reports 0 for files that have data: read what is there, up to the requested length (never devices)
				return Optional.of(new ReadResult(Channels.newInputStream(channel.position(offset)).readNBytes(length), 0));
			}
			final ByteBuffer buffer = ByteBuffer.allocate((int) Math.max(0, Math.min(length, size - offset)));
			int read = 0;
			while (buffer.hasRemaining() && read >= 0) {
				read = channel.read(buffer, offset + buffer.position());
			}
			final byte[] bytes = buffer.array();
			return Optional.of(new ReadResult(buffer.hasRemaining() ? Arrays.copyOf(bytes, buffer.position()) : bytes, size));
		} catch (NoSuchFileException e) {
			return Optional.empty();
		}
	}
}
