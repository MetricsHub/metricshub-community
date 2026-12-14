package org.metricshub.extension.winrm;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub WinRm Extension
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
import java.nio.file.NoSuchFileException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.metricshub.engine.common.helpers.FileHelper;
import org.metricshub.engine.common.helpers.FileHelper.PathPattern;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.strategy.source.file.FileEntry;
import org.metricshub.engine.strategy.source.file.FileQuery;
import org.metricshub.engine.strategy.source.file.FileTransport;
import org.metricshub.engine.strategy.source.file.ReadResult;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.RequestStats;
import org.metricshub.winrm.RemoteDirectoryListing;
import org.metricshub.winrm.RemoteFile;
import org.metricshub.winrm.RemoteFileInfo;
import org.metricshub.winrm.WinRMClient;
import org.metricshub.winrm.exceptions.WinRMClientException;

/**
 * The files of a Windows host through winrm-java's {@link WinRMClient#file(String)}, over one authenticated
 * connection that {@link #close()} releases.
 * <ul>
 * <li>A listing is one host-side walk of the pattern's root, filtered by name, depth and modification time on the
 * host. The directory segments are then checked here, since winrm-java's glob applies to entry names only.</li>
 * <li>Junctions, symbolic links and other reparse points are never descended into. A reparse point that is a file is
 * reported.</li>
 * <li>A read is one PowerShell launch that returns the bytes and the size of the file.</li>
 * <li>Each listing and read is one request, counted in the request statistics given at construction.</li>
 * <li>Once the credentials are refused, the later listings and reads fail at once, without sending them again.</li>
 * <li>The entries of a source share the transport: its requests run one at a time, over the one shell of the
 * client.</li>
 * </ul>
 */
public class WinRmFileTransport implements FileTransport {

	private final WinRMClient client;
	private final String hostname;

	/**
	 * The request statistics of the monitored resource, or {@code null} to count nothing.
	 */
	private final RequestStats requestStats;

	/**
	 * The refusal of the credentials by an earlier request of this transport: every later request fails with it at
	 * once, so a source poll sends refused credentials once, not once per listing or read.
	 */
	private RuntimeException refusal;

	/**
	 * Wraps a client, owned by this instance and closed with it.
	 *
	 * @param client       The client to access the files through
	 * @param hostname     The hostname, for the messages
	 * @param requestStats The request statistics of the monitored resource, or {@code null} to count nothing
	 */
	WinRmFileTransport(final WinRMClient client, final String hostname, final RequestStats requestStats) {
		this.client = client;
		this.hostname = hostname;
		this.requestStats = requestStats;
	}

	@Override
	public DeviceKind hostType() {
		return DeviceKind.WINDOWS;
	}

	// ponytail: synchronized, one request at a time per shell; a client per entry if maxParallel throughput matters
	@Override
	public synchronized List<FileEntry> list(final FileQuery query) throws IOException {
		final PathPattern pattern = query.pattern();
		final List<Pattern> globs = pattern.segments().stream().map(WinRmFileTransport::globToRegex).toList();
		final RemoteDirectoryListing listing = client.file(pattern.root())
			.list()
			.filesOnly()
			.glob(pattern.filename())
			.maxDepth(
				(int) Math.min(Integer.MAX_VALUE, globs.size() + (query.recursive() ? Math.max(1L, query.maxDepth()) - 1 : 0))
			);
		if (query.modifiedSince() != null) {
			// winrm-java's bound is exclusive, at the 100 ns tick of a FileTime: one tick earlier keeps the files modified
			// at that second, as the other transports do
			listing.modifiedAfter(Instant.ofEpochSecond(query.modifiedSince()).minusNanos(100));
		}
		final String rootPrefix = rootPrefix(pattern);
		try {
			return execute(() -> {
				try {
					return listing.execute().entries();
				} catch (WinRMClientException e) {
					// A missing directory, or one that cannot be read, has no file: the listing is recorded as completed
					// ponytail: the message of winrm-java tells access denied; a typed exception there if it ever changes
					if (
						mayBeMissing(e) &&
							(String.valueOf(e.getMessage()).startsWith("Access denied") || !isDirectory(pattern.root()))
					) {
						return List.<RemoteFileInfo>of();
					}
					throw e;
				}
			}).stream()
				.filter(entry -> matches(rootPrefix, globs, query.recursive(), entry.path()))
				.map(WinRmFileTransport::toFileEntry)
				.toList();
		} catch (WinRMClientException e) {
			throw new IOException("Failed to list %s on %s".formatted(pattern.fullPattern(), hostname), e);
		}
	}

	/**
	 * Whether a failed listing may come from a missing directory: not a timeout, an authentication failure or a
	 * connection failure, after which asking the host again would only fail the same way.
	 *
	 * @param e The failure of the listing
	 * @return whether to ask the host if the directory exists
	 */
	private static boolean mayBeMissing(final WinRMClientException e) {
		if (WinRmRequestExecutor.isCredentialRefusal(e) || WinRmRequestExecutor.outcomeOf(e) == RequestOutcome.TIMEOUT) {
			return false;
		}
		for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
			if (cause instanceof IOException) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Whether a path is a directory of the host, asked after a failed listing to tell a missing directory (no file)
	 * from a failure.
	 *
	 * @param path The path
	 * @return whether the path exists and is a directory
	 * @throws WinRMClientException When the host cannot tell
	 */
	private boolean isDirectory(final String path) {
		return execute(client.file(path)::info).map(RemoteFileInfo::isDirectory).orElse(false);
	}

	/**
	 * The row of a file found by a listing.
	 *
	 * @param info The properties of the file
	 * @return the entry
	 */
	private static FileEntry toFileEntry(final RemoteFileInfo info) {
		return new FileEntry(
			info.path(),
			info.name(),
			info.size(),
			epochSeconds(info.lastModified()),
			epochSeconds(info.lastAccessed()),
			epochSeconds(info.created()),
			info.isReadOnly()
		);
	}

	/**
	 * @param instant An instant, or {@code null}
	 * @return the seconds since the epoch of the instant, {@code null} when unknown
	 */
	private static Long epochSeconds(final Instant instant) {
		return instant == null ? null : instant.getEpochSecond();
	}

	@Override
	public synchronized Optional<ReadResult> read(final String path, final long offset, final int length)
		throws IOException {
		final RemoteFile file = client.file(path).offset(offset).length(length);
		try {
			return execute(() -> {
				try {
					final RemoteFile.Range range = file.readRange();
					return Optional.of(new ReadResult(range.bytes(), range.size()));
				} catch (NoSuchFileException e) {
					return Optional.<ReadResult>empty();
				}
			});
		} catch (WinRMClientException e) {
			throw new IOException("Failed to read %s from offset %d on %s".formatted(path, offset, hostname), e);
		}
	}

	/**
	 * Runs one request of this transport, counted in its request statistics, unless an earlier request had the
	 * credentials refused: then it fails with that refusal, without sending anything.
	 *
	 * @param <T>     The type of the request's result
	 * @param request The request, a blocking winrm-java call
	 * @return The result of the request
	 */
	private <T> T execute(final Supplier<T> request) {
		if (refusal != null) {
			throw new WinRMClientException("Not sent: the credentials were refused by an earlier request", refusal);
		}
		try {
			return WinRmRequestExecutor.executeRecorded(request, requestStats);
		} catch (RuntimeException e) {
			if (WinRmRequestExecutor.isCredentialRefusal(e)) {
				refusal = e;
			}
			throw e;
		}
	}

	@Override
	public void close() {
		// Deleting the shell is a request that ignores interrupts
		ThreadHelper.closeInterruptibly(client::close);
	}

	/**
	 * The pattern's root with a trailing backslash, the prefix every matching path starts with. The host reports full
	 * paths: the root is resolved as the host does, with backslashes only, and without <code>.</code> and
	 * <code>..</code> segments.
	 *
	 * @param pattern The parsed path pattern
	 * @return the root, ending with a backslash
	 */
	static String rootPrefix(final PathPattern pattern) {
		final String path = pattern.root().replace('/', '\\');
		final boolean unc = path.startsWith("\\\\");
		final Deque<String> segments = new ArrayDeque<>();
		// The drive, or the server and the share of a UNC path (the . of a \\.\ device path), are kept as they are
		final int fixed = unc ? 2 : 1;
		for (final String segment : path.split(Pattern.quote(FileHelper.BACKSLASH))) {
			if (segment.isEmpty()) {
				continue;
			}
			if (segments.size() < fixed) {
				segments.addLast(segment);
			} else if (".".equals(segment)) {
				continue;
			} else if ("..".equals(segment)) {
				if (segments.size() > fixed) {
					segments.removeLast();
				}
			} else {
				segments.addLast(segment);
			}
		}
		return (unc ? "\\\\" : "") + String.join(FileHelper.BACKSLASH, segments) + FileHelper.BACKSLASH;
	}

	/**
	 * Whether an absolute path matches a pattern: it starts with the root prefix, then has one segment per directory
	 * glob, each matching its glob, and a name matching the last glob. Without recursion the name comes right after the
	 * directory segments, with it any number of directories may come in between. Comparisons ignore case, as Windows
	 * file names do.
	 *
	 * @param rootPrefix The pattern's root, ending with a backslash (see {@link #rootPrefix(PathPattern)})
	 * @param globs      One compiled glob per pattern segment (see {@link #globToRegex(String)})
	 * @param recursive  Whether the name may be deeper than the pattern
	 * @param path       The absolute path reported by the host
	 * @return whether the path matches
	 */
	static boolean matches(
		final String rootPrefix,
		final List<Pattern> globs,
		final boolean recursive,
		final String path
	) {
		if (path.length() <= rootPrefix.length() || !path.regionMatches(true, 0, rootPrefix, 0, rootPrefix.length())) {
			return false;
		}
		final String[] segments = path.substring(rootPrefix.length()).split(Pattern.quote(FileHelper.BACKSLASH), -1);
		final int directories = globs.size() - 1;
		if (recursive ? segments.length <= directories : segments.length != globs.size()) {
			return false;
		}
		for (int i = 0; i < directories; i++) {
			if (!globs.get(i).matcher(segments[i]).matches()) {
				return false;
			}
		}
		return globs.get(directories).matcher(segments[segments.length - 1]).matches();
	}

	/**
	 * Compiles a file source glob, where only {@code *} (any sequence) and {@code ?} (one character) are special, into
	 * a case-insensitive whole-segment regular expression.
	 *
	 * @param glob The glob
	 * @return the compiled pattern
	 */
	static Pattern globToRegex(final String glob) {
		final StringBuilder regex = new StringBuilder();
		// By code point: a character outside the BMP is quoted whole
		glob.codePoints().forEach(c -> {
			switch (c) {
				case '*' -> regex.append(".*");
				case '?' -> regex.append('.');
				default -> regex.append(Pattern.quote(Character.toString(c)));
			}
		});
		return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	}
}
