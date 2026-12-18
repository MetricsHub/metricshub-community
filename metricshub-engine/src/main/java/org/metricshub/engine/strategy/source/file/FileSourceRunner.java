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
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.helpers.FileHelper;
import org.metricshub.engine.common.helpers.FileHelper.PathPattern;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.ConnectorNamespace;
import org.metricshub.engine.telemetry.PollTimes;

/**
 * Runs the <code>listFiles</code> and <code>readFile</code> sources over a {@link FileTransport}: patterns, cursors,
 * rotations, decoding and size limits are the same for every transport.
 * <p>
 * <code>readFile</code> with <code>log: true</code> returns the complete lines appended since the previous poll:
 * <ul>
 * <li>On the first poll of the source, a file starts at its end, after its last line feed. A file first found by a
 * later poll is read from its start when it was created after the previous poll (on the clock of the host, less one
 * poll interval for a clock offset not measured yet), from its last <code>maxSize</code> bytes otherwise.</li>
 * <li>A file is replaced when it is smaller than its cursor, or when the {@link #TAIL_LENGTH} bytes before its cursor
 * changed. A replaced or new file first takes over the cursor of a file replaced or not found lately whose bytes
 * before its offset match it (a renamed file, after a rotation), then reads from its start.</li>
 * <li>The cursor advances by the bytes of the complete lines returned, line feeds being found on the code units of
 * the charset. A window of <code>maxSize</code> bytes without line feed is returned whole. A run of NUL characters
 * ends the data (preallocated logs), whatever its length.</li>
 * <li>A file that does not exist gives an empty text. A cursor that no poll found for 24 hours is dropped once its
 * file no longer exists.</li>
 * </ul>
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class FileSourceRunner {

	/**
	 * Number of bytes before a cursor kept in the cursor and compared with the file to tell whether it was replaced.
	 */
	public static final int TAIL_LENGTH = 64;

	/**
	 * How long a cursor that no poll found is kept, in milliseconds.
	 */
	static final long CURSOR_RETENTION = TimeUnit.HOURS.toMillis(24);

	/**
	 * Number of bytes read at the end of a file on the first poll, to start after its last line feed.
	 */
	private static final int END_PROBE = 64 * 1024;

	/**
	 * The largest window of bytes read at once.
	 */
	private static final int MAX_WINDOW = Integer.MAX_VALUE - 1024;

	private static final byte[] UTF_8_BOM = { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF };
	private static final byte[] UTF_16LE_BOM = { (byte) 0xFF, (byte) 0xFE };
	private static final byte[] UTF_16BE_BOM = { (byte) 0xFE, (byte) 0xFF };

	/**
	 * Lists the files of a <code>listFiles</code> source: one row per regular file, deduplicated (case-insensitive on a
	 * Windows host) and sorted by path, with the columns path, name, size, lastModified, lastAccessed, creationTime and
	 * readOnly. A pattern that is not absolute or not a valid path of the host is skipped.
	 *
	 * @param source       The source
	 * @param transport    The file access to the host
	 * @param hostType     The type of the host, which gives the path syntax
	 * @param strategyTime The strategy time, in milliseconds, the reference of <code>modifiedSince</code>
	 * @param hostname     The hostname, for the logs
	 * @return the table, or a failure when the transport fails
	 */
	public static SourceResult listFiles(
		final ListFilesSource source,
		final FileTransport transport,
		final DeviceKind hostType,
		final long strategyTime,
		final String hostname
	) {
		final Long since = source.getModifiedSince() == null
			? null
			: TimeUnit.MILLISECONDS.toSeconds(strategyTime) - source.getModifiedSince();
		final Map<String, FileEntry> files;
		try {
			files = list(source, transport, hostType, since, hostname);
		} catch (Exception e) {
			return SourceResult.failed("listFiles " + source.getPath(), e);
		}
		final List<List<String>> table = new ArrayList<>();
		files.values().forEach(file -> table.add(row(file)));
		return SourceResult.ofTable(table);
	}

	/**
	 * The mark of a <code>listFiles</code> source with <code>modifiedSince: lastPoll</code>, on the clock of the host.
	 *
	 * @param since The time from which the next poll lists the files, in seconds since the epoch: the highest
	 *              modification time listed so far, less the duration of the listing that found it; null for all the
	 *              files (no file was found yet)
	 * @param seen  The files listed with a modification time at or after <code>since</code>, which are not listed
	 *              again while their modification time and size stay the same: by path (lower case on a Windows host),
	 *              <code>lastModified/size</code>
	 */
	record ModifiedMark(Long since, Map<String, String> seen) {}

	/**
	 * Lists the files of a <code>listFiles</code> source with <code>modifiedSince: lastPoll</code>: like
	 * {@link #listFiles}, but only the files modified since the previous poll. The mark is the highest modification
	 * time listed, on the clock of the host, so that a clock skew between the collector and the host hides no file:
	 * <ul>
	 * <li>The first poll of the source lists nothing: it only sets the mark. A set of path patterns first polled later
	 * (a new entry of an <code>executeForEachEntryOf</code>) lists the files modified since the previous poll of the
	 * source, less one poll interval, on the clock of the host, as a new file of <code>readFile</code> with
	 * <code>log: true</code> is read from its start.</li>
	 * <li>The next poll lists the files modified at or after the mark, less the duration of the listing (a file written
	 * during a listing, in a directory already walked, may be older than the highest modification time it found), except
	 * the files a poll listed with the same modification time and size: modification times have a resolution of one
	 * second.</li>
	 * <li>The mark never passes the time of the host when the job started: a file modified in the future does not hide
	 * the files modified after it, until that future comes. A mark below the modification times only lists their files
	 * once more, which the remembered files prevent.</li>
	 * </ul>
	 * Each set of path patterns (one per entry of an <code>executeForEachEntryOf</code>) has its own mark, kept in the
	 * namespace as the cursor of the source: a rollback of the poll and a configuration reload handle it as the cursor of
	 * any incremental source.
	 *
	 * @param source       The source
	 * @param transport    The file access to the host
	 * @param hostType     The type of the host, which gives the path syntax and the case-sensitivity of paths
	 * @param namespace    The namespace of the connector, which keeps the marks
	 * @param strategyTime The strategy time, in milliseconds, which identifies the poll
	 * @param hostTime     The strategy time on the clock of the host, in milliseconds (the strategy time when the clock
	 *                     offset of the host is unknown)
	 * @param hostname     The hostname, for the logs
	 * @return the table, or a failure when the transport fails
	 */
	public static SourceResult listFilesSinceLastPoll(
		final ListFilesSource source,
		final FileTransport transport,
		final DeviceKind hostType,
		final ConnectorNamespace namespace,
		final long strategyTime,
		final long hostTime,
		final String hostname
	) {
		final String patterns = String.join("\n", source.getPath());
		final PollTimes polls = namespace.beginPollAt(source.getKey(), strategyTime);
		final ModifiedMark mark = marks(namespace.getSourceCursor(source.getKey())).get(patterns);
		final Long since;
		if (mark != null) {
			since = mark.since();
		} else if (polls.isFirst()) {
			since = null;
		} else {
			// One more poll interval tolerates an unknown or stale clock offset, as readFile
			since = TimeUnit.MILLISECONDS.toSeconds(hostTime - 2 * (polls.current() - polls.previous()));
		}
		final long start = System.nanoTime();
		final Map<String, FileEntry> files;
		try {
			files = list(source, transport, hostType, since, hostname);
		} catch (Exception e) {
			return SourceResult.failed("listFiles " + source.getPath(), e);
		}
		final long duration = (System.nanoTime() - start + TimeUnit.SECONDS.toNanos(1) - 1) / TimeUnit.SECONDS.toNanos(1);

		Long next = since;
		for (final FileEntry file : files.values()) {
			if (file.lastModified() != null && (next == null || file.lastModified() - duration > next)) {
				next = file.lastModified() - duration;
			}
		}
		final long hostSeconds = TimeUnit.MILLISECONDS.toSeconds(hostTime);
		if (next != null && next > hostSeconds) {
			next = hostSeconds;
		}
		final Map<String, String> seen = mark == null ? Map.of() : mark.seen();
		final Map<String, String> nextSeen = new HashMap<>();
		final List<List<String>> table = new ArrayList<>();
		for (final FileEntry file : files.values()) {
			// A file whose modification time is unknown cannot be placed against the mark: never listed
			if (file.lastModified() == null) {
				continue;
			}
			final String path = DeviceKind.WINDOWS == hostType ? file.path().toLowerCase(Locale.ROOT) : file.path();
			final String version = file.lastModified() + "/" + file.size();
			if (file.lastModified() >= next) {
				nextSeen.put(path, version);
			}
			if (!version.equals(seen.get(path))) {
				table.add(row(file));
			}
		}

		final ModifiedMark updated = new ModifiedMark(next, Map.copyOf(nextSeen));
		// ponytail: the mark of a set of patterns no longer polled (an entry gone) stays until the agent restarts
		namespace.updateSourceCursor(source.getKey(), marks -> {
			final Map<String, ModifiedMark> copy = new HashMap<>(marks(marks));
			copy.put(patterns, updated);
			return Map.copyOf(copy);
		});
		if (mark == null && polls.isFirst()) {
			log.debug(
				"Hostname {} - Source {}: first poll of {}, mark at {}.",
				hostname,
				source.getKey(),
				source.getPath(),
				next
			);
			return SourceResult.ofTable(new ArrayList<>());
		}
		return SourceResult.ofTable(table);
	}

	/**
	 * The marks of a <code>listFiles</code> source with <code>modifiedSince: lastPoll</code>, by set of path patterns.
	 *
	 * @param cursor The cursor of the source in the namespace, null before its first poll
	 * @return the marks, never null
	 */
	@SuppressWarnings("unchecked")
	private static Map<String, ModifiedMark> marks(final Object cursor) {
		return cursor instanceof Map<?, ?> marks ? (Map<String, ModifiedMark>) marks : Map.of();
	}

	/**
	 * The regular files matching the path patterns of a <code>listFiles</code> source, deduplicated (case-insensitive on
	 * a Windows host) and sorted by path. A pattern that is not absolute or not a valid path of the host is skipped.
	 *
	 * @param source    The source
	 * @param transport The file access to the host
	 * @param hostType  The type of the host, which gives the path syntax
	 * @param since     Only the files modified at or after this time, in seconds since the epoch; null for all files
	 * @param hostname  The hostname, for the logs
	 * @return the files, by path
	 * @throws IOException When the transport fails
	 */
	private static Map<String, FileEntry> list(
		final ListFilesSource source,
		final FileTransport transport,
		final DeviceKind hostType,
		final Long since,
		final String hostname
	) throws IOException {
		final Map<String, FileEntry> files = new TreeMap<>(
			DeviceKind.WINDOWS == hostType ? String.CASE_INSENSITIVE_ORDER : Comparator.<String>naturalOrder()
		);
		for (final String path : source.getPath()) {
			final PathPattern pattern = FileHelper.parsePathPattern(path, hostType);
			if (pattern == null) {
				log.warn("Hostname {} - Source {} skips {}: not an absolute path pattern.", hostname, source.getKey(), path);
				continue;
			}
			try {
				for (final FileEntry entry : transport.list(
					new FileQuery(pattern, source.isRecursive(), source.getMaxDepth(), since)
				)) {
					files.putIfAbsent(entry.path(), entry);
				}
			} catch (InvalidPathException e) {
				log.warn("Hostname {} - Source {} skips {}: {}", hostname, source.getKey(), path, e.getMessage());
			}
		}
		return files;
	}

	/**
	 * The row of a file.
	 */
	private static List<String> row(final FileEntry file) {
		return new ArrayList<>(
			Arrays.asList(
				file.path(),
				file.name(),
				String.valueOf(file.size()),
				cell(file.lastModified()),
				cell(file.lastAccessed()),
				cell(file.creationTime()),
				cell(file.readOnly())
			)
		);
	}

	/**
	 * A cell: the value, empty when unknown.
	 */
	private static String cell(final Object value) {
		return value == null ? "" : value.toString();
	}

	/**
	 * Reads the file of a <code>readFile</code> source: the whole file (at most its last <code>maxSize</code> bytes,
	 * from its first line feed when cut), or with <code>log: true</code> the complete lines appended since the
	 * previous poll. A file that does not exist gives an empty text.
	 *
	 * @param source       The source
	 * @param transport    The file access to the host
	 * @param hostType     The type of the host, which gives the path syntax and the case-sensitivity of paths
	 * @param namespace    The namespace of the connector, which keeps the cursors
	 * @param strategyTime The strategy time, in milliseconds, which identifies the poll
	 * @param clockOffset  The clock offset of the host, in seconds, which puts the creation times of its files on the
	 *                     clock of the polls
	 * @param hostname     The hostname, for the logs
	 * @return the text, or a failure when the transport fails
	 */
	public static SourceResult readFile(
		final ReadFileSource source,
		final FileTransport transport,
		final DeviceKind hostType,
		final ConnectorNamespace namespace,
		final long strategyTime,
		final long clockOffset,
		final String hostname
	) {
		final String path = source.getPath();
		if (FileHelper.parsePathPattern(path, hostType) == null) {
			return SourceResult.failed("readFile: %s is not an absolute path.".formatted(path));
		}
		try {
			final Charset requested = ReadFileSource.AUTO_ENCODING.equalsIgnoreCase(source.getEncoding())
				? null
				: Charset.forName(source.getEncoding());
			final int window = (int) (source.getMaxSize() < 0 ? MAX_WINDOW : Math.min(source.getMaxSize(), MAX_WINDOW));
			final String text = source.isLog()
				? new LogPoll(source, transport, hostType, namespace, strategyTime, clockOffset, hostname, requested, window)
					.read()
				: readWhole(transport, path, requested, window);
			return SourceResult.ofText(text);
		} catch (Exception e) {
			return SourceResult.failed("readFile " + path, e);
		}
	}

	/**
	 * Records that a <code>readFile</code> source with <code>log: true</code> failed to read its file (the file could
	 * not be read, or the host could not be reached). During the first poll of the source, the first read of the file
	 * that succeeds then starts at its end, as the first poll would have, instead of returning the lines written before
	 * as new ones.
	 *
	 * @param source       The source
	 * @param namespace    The namespace of the connector, which keeps the cursors
	 * @param strategyTime The strategy time, in milliseconds, which identifies the poll
	 */
	public static void readFailed(
		final ReadFileSource source,
		final ConnectorNamespace namespace,
		final long strategyTime
	) {
		if (source.isLog() && namespace.beginPollAt(source.getKey(), strategyTime).isFirst()) {
			namespace.updateLogFiles(source.getKey(), files -> files.withStartAtEnd(source.getPath(), true));
		}
	}

	/**
	 * Reads a whole file, at most the last <code>window</code> bytes of its data, from its first whole line when cut (a
	 * window without line feed is returned whole).
	 */
	private static String readWhole(
		final FileTransport transport,
		final String path,
		final Charset requested,
		final int window
	) throws IOException {
		final Optional<ReadResult> head = transport.read(path, 0, UTF_8_BOM.length);
		if (head.isEmpty()) {
			return "";
		}
		final Charset charset = resolveCharset(requested, head.get().bytes());
		final byte[] lineFeed = lineFeed(charset);
		final long size = head.get().size();
		// A file that does not tell its size (procfs) has more bytes than its size: its first window is read
		final long end = head.get().bytes().length > size
			? window
			: size <= window ? size : dataEnd(transport, path, size, lineFeed.length);
		final long start = align(Math.max(0, end - window), lineFeed.length);
		// Cut, the read starts one code unit early: a line feed there means the window starts with a whole line
		final long from = start == 0 ? 0 : start - lineFeed.length;
		final Optional<ReadResult> read = transport.read(path, from, (int) (end - from));
		if (read.isEmpty()) {
			return "";
		}
		final byte[] bytes = read.get().bytes();
		if (start == 0) {
			return text(bytes, bomLength(bytes, charset), bytes.length, charset);
		}
		final int afterLineFeed = firstLineFeed(bytes, 0, alignedEnd(bytes, 0, bytes.length, lineFeed.length), lineFeed);
		return text(
			bytes,
			afterLineFeed < 0 ? Math.min(lineFeed.length, bytes.length) : afterLineFeed,
			bytes.length,
			charset
		);
	}

	/**
	 * The end of the data of a file: its size, or the start of the run of NUL characters that ends it (a preallocated
	 * log), found by bisection with reads of {@link #TAIL_LENGTH} bytes.
	 *
	 * @param transport The file access to the host
	 * @param path      The path of the file
	 * @param size      The size of the file
	 * @param unit      The code unit of the charset of the file
	 * @return the offset after the last code unit that is not NUL, 0 when the file no longer exists
	 */
	static long dataEnd(final FileTransport transport, final String path, final long size, final int unit)
		throws IOException {
		// The data ends in [low, high]; the first probe is the end of the file, which ends most files.
		// ponytail: a run of 64 NULs inside the data stops the bisection early; scan linearly if such logs show up
		long low = 0;
		long high = size;
		long probe = align(Math.max(0, size - TAIL_LENGTH), unit);
		while (low < high) {
			final int length = (int) Math.min(TAIL_LENGTH, high - probe);
			final Optional<ReadResult> read = transport.read(path, probe, length);
			if (read.isEmpty()) {
				return 0;
			}
			final byte[] bytes = read.get().bytes();
			final int data = trimNul(bytes, 0, alignedEnd(bytes, 0, bytes.length, unit), unit);
			if (data == 0) {
				high = probe;
			} else if (data < length) {
				return probe + data;
			} else {
				low = probe + length;
			}
			probe = align(low + (high - low) / 2, unit);
		}
		return high;
	}

	/**
	 * Decodes bytes up to their trailing NUL characters, malformed input replaced.
	 */
	private static String text(final byte[] bytes, final int from, final int to, final Charset charset) {
		final int unit = lineFeed(charset).length;
		return decode(bytes, from, trimNul(bytes, from, alignedEnd(bytes, from, to, unit), unit), charset, true).text();
	}

	/**
	 * The charset of a file: the requested one, or the one of its byte order mark when none is requested (UTF-8
	 * without), UTF-16 being UTF-16LE or UTF-16BE after its byte order mark (big-endian without).
	 *
	 * @param requested The requested charset, null for auto
	 * @param head      The first bytes of the file
	 * @return the charset
	 */
	static Charset resolveCharset(final Charset requested, final byte[] head) {
		final Charset bom = startsWith(head, 0, UTF_8_BOM)
			? StandardCharsets.UTF_8
			: startsWith(head, 0, UTF_16LE_BOM)
				? StandardCharsets.UTF_16LE
				: startsWith(head, 0, UTF_16BE_BOM) ? StandardCharsets.UTF_16BE : null;
		if (requested == null) {
			return bom != null ? bom : StandardCharsets.UTF_8;
		}
		if (StandardCharsets.UTF_16.equals(requested)) {
			return StandardCharsets.UTF_16LE.equals(bom) ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_16BE;
		}
		return requested;
	}

	/**
	 * The length of the byte order mark of the given charset at the start of the given bytes, 0 if none.
	 */
	private static int bomLength(final byte[] bytes, final Charset charset) {
		final byte[] bom = StandardCharsets.UTF_8.equals(charset)
			? UTF_8_BOM
			: StandardCharsets.UTF_16LE.equals(charset)
				? UTF_16LE_BOM
				: StandardCharsets.UTF_16BE.equals(charset) ? UTF_16BE_BOM : new byte[0];
		return startsWith(bytes, 0, bom) ? bom.length : 0;
	}

	/**
	 * Whether the given bytes hold the given prefix at the given index.
	 */
	private static boolean startsWith(final byte[] bytes, final int index, final byte[] prefix) {
		if (prefix.length == 0 || index + prefix.length > bytes.length) {
			return false;
		}
		return Arrays.equals(bytes, index, index + prefix.length, prefix, 0, prefix.length);
	}

	/**
	 * The line feed in the given charset: its length is the code unit.
	 */
	private static byte[] lineFeed(final Charset charset) {
		return "\n".getBytes(charset);
	}

	/**
	 * The given offset, rounded down to a code unit.
	 */
	private static long align(final long offset, final int unit) {
		return offset - offset % unit;
	}

	/**
	 * The end of the whole code units of bytes[from, to).
	 */
	private static int alignedEnd(final byte[] bytes, final int from, final int to, final int unit) {
		return from + (Math.min(to, bytes.length) - from) / unit * unit;
	}

	/**
	 * The end of bytes[from, end) without its trailing NUL characters.
	 */
	private static int trimNul(final byte[] bytes, final int from, final int end, final int unit) {
		int trimmed = end;
		while (trimmed - unit >= from && isNul(bytes, trimmed - unit, unit)) {
			trimmed -= unit;
		}
		return trimmed;
	}

	/**
	 * Whether the code unit at the given index is a NUL character.
	 */
	private static boolean isNul(final byte[] bytes, final int index, final int unit) {
		for (int i = index; i < index + unit; i++) {
			if (bytes[i] != 0) {
				return false;
			}
		}
		return true;
	}

	/**
	 * The index after the last line feed of bytes[from, end), on the code units counted from <code>from</code>.
	 *
	 * @return the index, -1 if there is no line feed
	 */
	private static int lastLineFeed(final byte[] bytes, final int from, final int end, final byte[] lineFeed) {
		for (int i = end - lineFeed.length; i >= from; i -= lineFeed.length) {
			if (startsWith(bytes, i, lineFeed)) {
				return i + lineFeed.length;
			}
		}
		return -1;
	}

	/**
	 * The index after the first line feed of bytes[from, end), on the code units counted from <code>from</code>.
	 *
	 * @return the index, -1 if there is no line feed
	 */
	private static int firstLineFeed(final byte[] bytes, final int from, final int end, final byte[] lineFeed) {
		for (int i = from; i + lineFeed.length <= end; i += lineFeed.length) {
			if (startsWith(bytes, i, lineFeed)) {
				return i + lineFeed.length;
			}
		}
		return -1;
	}

	/**
	 * Decoded text and the index of the first byte not decoded.
	 *
	 * @param text The text
	 * @param stop The index of the first byte not decoded
	 */
	private record Chunk(String text, int stop) {}

	/**
	 * Decodes bytes[from, to), malformed input replaced. Unless at the end of the input, an incomplete character at
	 * the end is left for the next read.
	 */
	private static Chunk decode(
		final byte[] bytes,
		final int from,
		final int to,
		final Charset charset,
		final boolean endOfInput
	) {
		final CharsetDecoder decoder = charset.newDecoder()
			.onMalformedInput(CodingErrorAction.REPLACE)
			.onUnmappableCharacter(CodingErrorAction.REPLACE);
		final ByteBuffer in = ByteBuffer.wrap(bytes, from, to - from);
		final CharBuffer out = CharBuffer.allocate((int) Math.ceil((to - from) * (double) decoder.maxCharsPerByte()) + 1);
		decoder.decode(in, out, endOfInput);
		if (endOfInput) {
			decoder.flush(out);
		}
		return new Chunk(out.flip().toString(), in.position());
	}

	/**
	 * The bytes of a file from a start offset, with the bytes before it that a cursor at this offset keeps.
	 *
	 * @param from  The offset of the first byte, at most {@link #TAIL_LENGTH} before the start
	 * @param bytes The bytes
	 * @param size  The size of the file, at least the end of the bytes: a file that grows during the read gives bytes
	 *              past the size it had when it was opened
	 */
	private record Window(long from, byte[] bytes, long size) {
		Window {
			size = Math.max(size, from + bytes.length);
		}

		/**
		 * @return the index of the given offset in the bytes
		 */
		int index(final long offset) {
			return (int) (offset - from);
		}

		/**
		 * @return the tail kept by a cursor at the given offset, null when the bytes do not hold it
		 */
		String tail(final long offset) {
			final int end = index(offset);
			if (offset > size || end > bytes.length) {
				return null;
			}
			return Base64.getEncoder().encodeToString(Arrays.copyOfRange(bytes, Math.max(0, end - TAIL_LENGTH), end));
		}

		/**
		 * @return whether the bytes before the offset of the given cursor are the ones it keeps
		 */
		boolean matches(final FileCursor cursor) {
			final String tail = tail(cursor.offset());
			return tail != null && tail.equals(cursor.tail());
		}
	}

	/**
	 * One poll of one file of a <code>readFile</code> source with <code>log: true</code>.
	 */
	private static final class LogPoll {

		private final FileTransport transport;
		private final String path;
		private final String sourceKey;
		private final DeviceKind hostType;
		private final String hostname;
		private final Charset requested;
		private final int window;
		private final long now;
		private final long clockOffset;
		private final PollTimes polls;
		private final ConnectorNamespace namespace;
		private final String cursorKey;

		private LogPoll(
			final ReadFileSource source,
			final FileTransport transport,
			final DeviceKind hostType,
			final ConnectorNamespace namespace,
			final long now,
			final long clockOffset,
			final String hostname,
			final Charset requested,
			final int window
		) {
			this.transport = transport;
			this.path = source.getPath();
			this.sourceKey = source.getKey();
			this.hostType = hostType;
			this.hostname = hostname;
			this.requested = requested;
			this.window = window;
			this.now = now;
			this.clockOffset = clockOffset;
			this.polls = namespace.beginPollAt(sourceKey, now);
			this.namespace = namespace;
			this.cursorKey = DeviceKind.WINDOWS == hostType ? path.toLowerCase(Locale.ROOT) : path;
		}

		/**
		 * Reads the complete lines appended since the previous poll and moves the cursor.
		 *
		 * @return the lines, with their line feeds
		 */
		private String read() throws IOException {
			prune();
			final FileCursor cursor = namespace.getFileCursors(sourceKey).get(cursorKey);
			if (cursor == null) {
				return readNew();
			}
			// A file that has a cursor goes on from it, also when a poll failed to read it
			namespace.updateLogFiles(sourceKey, files -> files.withStartAtEnd(path, false));
			return readKnown(cursor);
		}

		/**
		 * Drops the cursors of the other files that no poll found for {@link #CURSOR_RETENTION} and that no longer
		 * exist. The cursor of a file that still exists is kept (its file may be filtered out by a
		 * <code>modifiedSince</code> while nobody writes it): its file continues where it stopped once written again.
		 */
		private void prune() {
			for (final Map.Entry<String, FileCursor> entry : namespace.getFileCursors(sourceKey).entrySet()) {
				final String key = entry.getKey();
				final FileCursor cursor = entry.getValue();
				if (key.equals(cursorKey) || now - cursor.lastSeen() <= CURSOR_RETENTION) {
					continue;
				}
				boolean exists;
				try {
					exists = transport.read(key, 0, 0).isPresent();
				} catch (IOException e) {
					exists = true;
				}
				final FileCursor kept = exists
					? new FileCursor(cursor.offset(), cursor.tail(), cursor.charset(), now, cursor.size(), cursor.orphan())
					: null;
				namespace.updateLogFiles(
					sourceKey,
					files -> cursor.equals(files.cursors().get(key)) ? files.withCursor(key, kept) : files
				);
			}
		}

		/**
		 * The charset to read on from a cursor: the one found with <code>encoding: auto</code>, the requested one
		 * otherwise, which a configuration reload may have changed since the cursor was created (UTF-16 keeps the byte
		 * order of the cursor).
		 */
		private Charset charsetOf(final FileCursor cursor) {
			final Charset charset = Charset.forName(cursor.charset());
			if (requested == null) {
				return charset;
			}
			if (StandardCharsets.UTF_16.equals(requested)) {
				return StandardCharsets.UTF_16LE.equals(charset) ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_16BE;
			}
			return requested;
		}

		/**
		 * Reads a file with a cursor.
		 */
		private String readKnown(final FileCursor cursor) throws IOException {
			final Optional<Window> read = readFrom(cursor.offset());
			if (read.isEmpty()) {
				// Not found: the cursor stays, for the file renamed by a rotation
				return "";
			}
			final Window bytes = read.get();
			if (bytes.matches(cursor)) {
				// At offset 0 nothing was consumed: the charset comes from the bytes written since (a byte order mark)
				final Charset charset = cursor.offset() == 0 ? resolveCharset(requested, bytes.bytes()) : charsetOf(cursor);
				return consume(bytes, cursor.offset(), charset, false, fresh(cursor.orphan()));
			}

			// Replaced: the previous cursor becomes an orphan, which the renamed file may take over
			final FileCursor orphan = new FileCursor(
				cursor.offset(),
				cursor.tail(),
				cursor.charset(),
				cursor.lastSeen(),
				cursor.size(),
				null
			);
			final String adopted = adopt(bytes.size(), orphan);
			if (adopted != null) {
				return adopted;
			}
			if (cursor.size() > cursor.offset()) {
				// Not a warning: after a logrotate, the renamed file read later in this poll takes the orphan over
				log.info(
					"Hostname {} - Source {}: {} was replaced. Reading it from its start. The last {} bytes of its previous " +
						"content are read only through the file it was renamed to, if any.",
					hostname,
					sourceKey,
					path,
					cursor.size() - cursor.offset()
				);
			} else {
				log.info("Hostname {} - Source {}: {} was replaced. Reading it from its start.", hostname, sourceKey, path);
			}
			return readFromStart(orphan);
		}

		/**
		 * Reads a file without cursor.
		 */
		private String readNew() throws IOException {
			final Optional<ReadResult> head = transport.read(path, 0, UTF_8_BOM.length);
			if (head.isEmpty()) {
				// Created later, the file is a new one
				namespace.updateLogFiles(sourceKey, files -> files.withStartAtEnd(path, false));
				return "";
			}
			final long size = head.get().size();
			final Charset charset = resolveCharset(requested, head.get().bytes());
			if (polls.isFirst() || namespace.getFilesToStartAtEnd(sourceKey).contains(path)) {
				startAtEnd(size, charset);
				namespace.updateLogFiles(sourceKey, files -> files.withStartAtEnd(path, false));
				return "";
			}
			final String adopted = adopt(size, null);
			if (adopted != null) {
				return adopted;
			}
			if (isCreatedSincePreviousPoll()) {
				return readFromStart(null);
			}
			final int unit = lineFeed(charset).length;
			final long start = align(Math.max(0, dataEnd(transport, path, size, unit) - window), unit);
			final Optional<Window> bytes = readFrom(start);
			return bytes.isEmpty() ? "" : consume(bytes.get(), start, charset, start > 0, null);
		}

		/**
		 * Places the cursor of a file at the end of its data, after its last line feed.
		 */
		private void startAtEnd(final long size, final Charset charset) throws IOException {
			final byte[] lineFeed = lineFeed(charset);
			final int unit = lineFeed.length;
			// Aligned up: the probe still reaches the end of the data with a window that is not whole code units
			final long start = align(
				Math.max(0, dataEnd(transport, path, size, unit) - Math.min(window, END_PROBE)) + unit - 1,
				unit
			);
			final Optional<Window> read = readFrom(start);
			if (read.isEmpty()) {
				return;
			}
			final Window bytes = read.get();
			final int from = bytes.index(start) + (start == 0 ? bomLength(bytes.bytes(), charset) : 0);
			final int end = trimNul(bytes.bytes(), from, alignedEnd(bytes.bytes(), from, bytes.bytes().length, unit), unit);
			final int afterLineFeed = lastLineFeed(bytes.bytes(), from, end, lineFeed);
			final int index;
			if (afterLineFeed >= 0) {
				index = afterLineFeed;
			} else {
				// No line feed: the line is returned once complete when the file starts there, skipped otherwise
				index = start == 0 ? from : end;
			}
			final long offset = bytes.from() + index;
			final FileCursor cursor = new FileCursor(
				offset,
				bytes.tail(offset),
				charset.name(),
				now,
				bytes.size(),
				null,
				true
			);
			namespace.updateLogFiles(sourceKey, files -> files.withCursor(cursorKey, cursor));
		}

		/**
		 * Reads a file from its start.
		 *
		 * @param orphan The cursor of the file it replaced, null if none
		 */
		private String readFromStart(final FileCursor orphan) throws IOException {
			final Optional<Window> read = readFrom(0);
			if (read.isEmpty()) {
				return "";
			}
			return consume(read.get(), 0, resolveCharset(requested, read.get().bytes()), false, orphan);
		}

		/**
		 * Takes over the cursor of a file replaced or not found lately whose bytes before its offset match this file,
		 * and reads from there.
		 *
		 * @param size   The size of the file
		 * @param orphan The cursor of the file this one replaced, null if none
		 * @return the lines read, null when no cursor matches
		 */
		private String adopt(final long size, final FileCursor orphan) throws IOException {
			// The path of the file of each candidate, null for an orphan (its file was replaced)
			record Candidate(String key, FileCursor cursor) {}
			final List<Candidate> candidates = new ArrayList<>();
			for (final Map.Entry<String, FileCursor> entry : namespace.getFileCursors(sourceKey).entrySet()) {
				final FileCursor cursor = entry.getValue();
				if (entry.getKey().equals(cursorKey)) {
					continue;
				}
				if (cursor.lastSeen() < now) {
					candidates.add(new Candidate(entry.getKey(), cursor));
				}
				if (cursor.orphan() != null) {
					candidates.add(new Candidate(null, cursor.orphan()));
				}
			}
			candidates.removeIf(
				candidate -> candidate.cursor().offset() <= 0 ||
					candidate.cursor().offset() > size ||
					now - candidate.cursor().lastSeen() > CURSOR_RETENTION
			);
			candidates.sort(Comparator.comparingLong((Candidate candidate) -> candidate.cursor().lastSeen()).reversed());
			for (final Candidate entry : candidates) {
				final FileCursor candidate = entry.cursor();
				final Optional<Window> read = readFrom(candidate.offset());
				if (read.isEmpty()) {
					return "";
				}
				// A file still holding the bytes before its cursor was not renamed: not read yet in this poll, or filtered out
				if (read.get().matches(candidate) && (entry.key() == null || !isStillThere(entry.key(), candidate))) {
					log.debug(
						"Hostname {} - Source {}: {} continues at offset {}.",
						hostname,
						sourceKey,
						path,
						candidate.offset()
					);
					return consume(read.get(), candidate.offset(), charsetOf(candidate), false, orphan);
				}
			}
			return null;
		}

		/**
		 * Whether the file of the given cursor still exists with the bytes before its offset. A file that cannot be read
		 * counts as still there, as in {@link #prune}: its cursor is not taken over.
		 */
		private boolean isStillThere(final String key, final FileCursor cursor) {
			final long from = Math.max(0, cursor.offset() - TAIL_LENGTH);
			try {
				final Optional<ReadResult> read = transport.read(key, from, (int) (cursor.offset() - from));
				return read.isPresent() && new Window(from, read.get().bytes(), read.get().size()).matches(cursor);
			} catch (IOException | RuntimeException e) {
				log.debug("Hostname {} - Source {}: unable to read {}: {}", hostname, sourceKey, key, e.getMessage());
				return true;
			}
		}

		/**
		 * Whether the file was created after the previous poll, false when the transport cannot tell. The creation time
		 * is on the clock of the host, put on the one of the polls with the clock offset of the host. A file created
		 * less than one interval before the previous poll counts as created after it: the offset is not measured before
		 * the first collect, nor on every protocol, and the clock of the host drifts between two measurements.
		 */
		private boolean isCreatedSincePreviousPoll() throws IOException {
			final long since = polls.previous() - (polls.current() - polls.previous());
			final PathPattern pattern = FileHelper.parsePathPattern(path, hostType);
			for (final FileEntry entry : transport.list(new FileQuery(pattern, false, 1, null))) {
				if (cursorKey.equals(DeviceKind.WINDOWS == hostType ? entry.path().toLowerCase(Locale.ROOT) : entry.path())) {
					return (entry.creationTime() != null &&
						entry.creationTime() - clockOffset >= TimeUnit.MILLISECONDS.toSeconds(since));
				}
			}
			return false;
		}

		/**
		 * Reads up to a window of bytes from the given offset, with the bytes before it that a cursor keeps.
		 *
		 * @return the bytes, empty when the file does not exist
		 */
		private Optional<Window> readFrom(final long start) throws IOException {
			final long from = Math.max(0, start - TAIL_LENGTH);
			return transport.read(path, from, (int) Math.min(start - from + window, MAX_WINDOW))
				.map(result -> new Window(from, result.bytes(), result.size()));
		}

		/**
		 * Decodes the complete lines of the bytes from the start offset, and moves the cursor after them.
		 *
		 * @param bytes            The bytes
		 * @param start            The offset to read from
		 * @param charset          The charset of the file
		 * @param skipPartialLine  Whether the start may be in a line, whose bytes up to its line feed are then skipped
		 * @param orphan           The orphan the new cursor keeps, null if none
		 * @return the lines
		 */
		private String consume(
			final Window bytes,
			final long start,
			final Charset charset,
			final boolean skipPartialLine,
			final FileCursor orphan
		) {
			final byte[] data = bytes.bytes();
			final byte[] lineFeed = lineFeed(charset);
			final int unit = lineFeed.length;
			final int first = bytes.index(start);
			final int end = trimNul(data, first, alignedEnd(data, first, data.length, unit), unit);
			int from = first + (start == 0 ? bomLength(data, charset) : 0);
			if (skipPartialLine) {
				// From the code unit before the start, which the window holds: a line feed there skips nothing
				final int afterLineFeed = firstLineFeed(data, Math.max(0, from - unit), end, lineFeed);
				from = afterLineFeed < 0 ? end : afterLineFeed;
			}

			// Complete lines only; a window full of bytes without line feed is returned whole
			final Chunk chunk;
			final int afterLineFeed = lastLineFeed(data, from, end, lineFeed);
			if (afterLineFeed >= 0) {
				chunk = decode(data, from, afterLineFeed, charset, true);
			} else if (end - (skipPartialLine ? from : first) >= window - window % unit && end > from) {
				// Full of data (whole code units), not of the NUL padding of a preallocated file nor of a skipped partial
				// line: a shorter line waits for its line feed
				// A carriage return at the end waits for its line feed, so that the CRLF of a line is never split
				final int cut = end - unit > from && startsWith(data, end - unit, "\r".getBytes(charset)) ? end - unit : end;
				final Chunk partial = decode(data, from, cut, charset, false);
				chunk = partial.stop() > from ? partial : decode(data, from, cut, charset, true);
			} else {
				chunk = new Chunk("", from);
			}

			final long offset = bytes.from() + chunk.stop();
			final FileCursor cursor = new FileCursor(offset, bytes.tail(offset), charset.name(), now, bytes.size(), orphan);
			namespace.updateLogFiles(sourceKey, files -> files.withCursor(cursorKey, cursor));
			return chunk.text();
		}

		/**
		 * The given orphan while it is recent, null otherwise.
		 */
		private FileCursor fresh(final FileCursor orphan) {
			return orphan != null && now - orphan.lastSeen() <= CURSOR_RETENTION ? orphan : null;
		}
	}
}
