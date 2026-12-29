package org.metricshub.engine.strategy.source.file;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.ConnectorNamespace;
import org.metricshub.engine.telemetry.PollTimes;

/**
 * The listFiles and readFile sources over an in-memory transport: columns, cursors, rotations, decoding and limits.
 */
class FileSourceRunnerTest {

	private static final String KEY = "${source::monitors.logs.simple.sources.lines}";
	private static final String APP = "/logs/app.log";
	private static final String ROTATED = "/logs/app.log.1";
	private static final long HOUR = 3_600_000L;

	/**
	 * Files in memory, with their creation time in seconds (null when unknown).
	 */
	private static class MemoryTransport implements FileTransport {

		private final Map<String, byte[]> files = new HashMap<>();
		private final Map<String, Long> creationTimes = new HashMap<>();
		// Files reported with size 0, like those of procfs
		private final Set<String> sizeless = new HashSet<>();
		// Files whose reads fail (access denied)
		private final Set<String> denied = new HashSet<>();
		// Bytes appended by a writer during the next read up to the end of a file, past the size it reports
		private final Map<String, byte[]> growing = new HashMap<>();
		private int reads;

		@Override
		public DeviceKind hostType() {
			return DeviceKind.LINUX;
		}

		void write(final String path, final byte[] bytes) {
			files.put(path, bytes);
		}

		void write(final String path, final String text) {
			write(path, text.getBytes(StandardCharsets.UTF_8));
		}

		void append(final String path, final byte[] bytes) {
			final ByteArrayOutputStream out = new ByteArrayOutputStream();
			out.writeBytes(files.getOrDefault(path, new byte[0]));
			out.writeBytes(bytes);
			files.put(path, out.toByteArray());
		}

		void append(final String path, final String text) {
			append(path, text.getBytes(StandardCharsets.UTF_8));
		}

		void rename(final String from, final String to) {
			files.put(to, files.remove(from));
			creationTimes.put(to, creationTimes.remove(from));
		}

		@Override
		public List<FileEntry> list(final FileQuery query) {
			final List<FileEntry> entries = new ArrayList<>();
			files.forEach((path, bytes) -> {
				if (path.equals(query.pattern().fullPattern())) {
					entries.add(new FileEntry(path, path, bytes.length, 0L, 0L, creationTimes.get(path), false));
				}
			});
			return entries;
		}

		@Override
		public Optional<ReadResult> read(final String path, final long offset, final int length) throws IOException {
			reads++;
			if (denied.contains(path)) {
				throw new IOException("Access denied: " + path);
			}
			if (!files.containsKey(path)) {
				return Optional.empty();
			}
			final int size = files.get(path).length;
			if (offset + length > size && growing.containsKey(path)) {
				// During a read that reaches the end of the file
				append(path, growing.remove(path));
			}
			final byte[] bytes = files.get(path);
			final int from = (int) Math.min(offset, bytes.length);
			final int to = (int) Math.min(bytes.length, offset + length);
			return Optional.of(new ReadResult(Arrays.copyOfRange(bytes, from, to), sizeless.contains(path) ? 0 : size));
		}
	}

	private final MemoryTransport transport = new MemoryTransport();
	private final ConnectorNamespace namespace = new ConnectorNamespace();

	private static ReadFileSource log(final String path, final String encoding, final long maxSize) {
		return ReadFileSource.builder()
			.type("readFile")
			.key(KEY)
			.path(path)
			.log(true)
			.encoding(encoding)
			.maxSize(maxSize)
			.build();
	}

	private String poll(final String path, final long time) {
		return poll(log(path, null, 0), time);
	}

	private String poll(final ReadFileSource source, final long time) {
		final SourceResult result = FileSourceRunner.readFile(
			source,
			transport,
			DeviceKind.LINUX,
			namespace,
			time,
			0,
			"host"
		);
		assertFalse(result.isFailed(), result::getError);
		return result.getText();
	}

	private FileCursor cursor(final String path) {
		return namespace.getFileCursors(KEY).get(path);
	}

	@Test
	void firstPollStartsAfterTheLastLineFeedThenReturnsCompleteLines() {
		transport.write(APP, "old 1\nold 2\npartial");
		assertEquals("", poll(APP, 1000));
		assertEquals(12, cursor(APP).offset());

		transport.append(APP, " line\nnew 1\nnew");
		assertEquals("partial line\nnew 1\n", poll(APP, 2000));

		// A trailing line without line feed waits
		assertEquals("", poll(APP, 3000));
		transport.append(APP, " 2\n");
		assertEquals("new 2\n", poll(APP, 4000));
	}

	@Test
	void unchangedFileIsReadOnceForItsTail() {
		transport.write(APP, "a\n");
		poll(APP, 1000);
		transport.reads = 0;
		assertEquals("", poll(APP, 2000));
		assertEquals(1, transport.reads);
		assertEquals(2000, cursor(APP).lastSeen());
	}

	@Test
	void multibyteCharacterSplitAcrossPolls() {
		transport.write(APP, "start\n");
		poll(APP, 1000);

		final byte[] eAcute = "é".getBytes(StandardCharsets.UTF_8);
		transport.append(APP, "x\n".getBytes(StandardCharsets.UTF_8));
		transport.append(APP, new byte[] { eAcute[0] });
		assertEquals("x\n", poll(APP, 2000));

		transport.append(APP, new byte[] { eAcute[1] });
		transport.append(APP, "\n");
		assertEquals("é\n", poll(APP, 3000));
	}

	@Test
	void carriageReturnLineFeedSplitAcrossPolls() {
		transport.write(APP, "start\r\n");
		poll(APP, 1000);
		transport.append(APP, "line\r");
		assertEquals("", poll(APP, 2000));
		transport.append(APP, "\nnext\r\n");
		assertEquals("line\nnext\n", poll(APP, 3000));
	}

	@Test
	void fullWindowEndingWithACarriageReturnKeepsItForItsLineFeed() {
		transport.write(APP, "");
		final ReadFileSource source = log(APP, null, 5);
		poll(source, 1000);

		// The window of 5 bytes ends between the CR and the LF: the CR waits, the line ends with LF only
		transport.append(APP, "abcd\r\n");
		assertEquals("abcd", poll(source, 2000));
		assertEquals("\n", poll(source, 3000));
		assertEquals(6, cursor(APP).offset());
	}

	@Test
	void lineLongerThanMaxSizeIsReturnedInWholeWindowsWithoutSplittingCharacters() {
		transport.write(APP, "");
		final ReadFileSource source = log(APP, null, 7);
		poll(source, 1000);

		// 10 characters of 2 bytes each, no line feed: windows of 7 bytes never cut a character
		final String line = "éééééééééé";
		transport.append(APP, line);
		final StringBuilder read = new StringBuilder();
		for (int i = 0; i < 3; i++) {
			read.append(poll(source, 2000 + i));
		}
		assertEquals(line.substring(1), read.toString());
		assertEquals(18, cursor(APP).offset());

		// The rest of the line is not a full window: it waits for its line feed
		assertEquals("", poll(source, 3000));
		transport.append(APP, "!\n");
		assertEquals("é!\n", poll(source, 4000));
	}

	@Test
	void utf16LittleEndianWithByteOrderMarkReadIncrementally() {
		final Charset utf16 = StandardCharsets.UTF_16LE;
		transport.write(APP, new byte[] { (byte) 0xFF, (byte) 0xFE });
		transport.append(APP, "first\n".getBytes(utf16));
		assertEquals("", poll(APP, 1000));
		assertEquals("UTF-16LE", cursor(APP).charset());

		transport.append(APP, "bé\nc".getBytes(utf16));
		assertEquals("bé\n", poll(APP, 2000));

		// Half a code unit, then the rest of the line
		final byte[] lineFeed = "\n".getBytes(utf16);
		transport.append(APP, new byte[] { lineFeed[0] });
		assertEquals("", poll(APP, 3000));
		transport.append(APP, new byte[] { lineFeed[1] });
		assertEquals("c\n", poll(APP, 4000));
	}

	@Test
	void encodingChangedByAReloadAppliesToTheExistingCursor() {
		transport.write(APP, "a\n");
		assertEquals("", poll(log(APP, "UTF-8", 0), 1000));

		// The reload corrects the encoding: the cursor reads on with the new one
		transport.append(APP, "é\n".getBytes(StandardCharsets.ISO_8859_1));
		assertEquals("é\n", poll(log(APP, "ISO-8859-1", 0), 2000));
	}

	@Test
	void utf16LineLongerThanAnOddMaxSizeIsReturnedInWholeCodeUnits() {
		final Charset utf16 = StandardCharsets.UTF_16LE;
		final ReadFileSource source = log(APP, null, 5);
		transport.write(APP, new byte[] { (byte) 0xFF, (byte) 0xFE });
		transport.append(APP, "x\n".getBytes(utf16));
		assertEquals("", poll(source, 1000));

		// Windows of 5 bytes hold 2 characters: the line comes in pieces, never stuck
		transport.append(APP, "abcdef\n".getBytes(utf16));
		final StringBuilder read = new StringBuilder();
		for (int i = 0; i < 4; i++) {
			read.append(poll(source, 2000 + i));
		}
		assertEquals("abcdef\n", read.toString());
		assertEquals(20, cursor(APP).offset());
	}

	@Test
	void newFileCreatedAfterThePreviousPollIsReadFromItsStartWithoutByteOrderMark() {
		transport.write(APP, "a\n");
		poll(APP, 1000);

		transport.write(ROTATED, new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF });
		transport.append(ROTATED, "créé\nsecond\n");
		transport.creationTimes.put(ROTATED, 1L);
		assertEquals("créé\nsecond\n", poll(ROTATED, 2000));
	}

	@Test
	void newFileOnAHostWhoseClockIsBehindIsReadFromItsStart() {
		transport.write(APP, "a\n");
		poll(APP, 1_000_000);
		poll(APP, 1_060_000);

		// Created after the poll at 1060 s on a host 70 s behind: its creation time is 1010 s, within one interval
		transport.write(ROTATED, "first\nsecond\n");
		transport.creationTimes.put(ROTATED, 1010L);
		assertEquals("first\n", poll(log(ROTATED, null, 8), 1_120_000));

		// Created more than one interval before the previous poll: an old file, read from its tail
		final String old = "/logs/old.log";
		transport.write(old, "first\nsecond\n");
		transport.creationTimes.put(old, 1059L);
		assertEquals("second\n", poll(log(old, null, 8), 1_180_000));
	}

	@Test
	void newFileOnAHostWhoseClockIsAnHourBehindIsReadFromItsStartWithItsClockOffset() {
		transport.write(APP, "a\n");
		poll(APP, 10_000_000);
		poll(APP, 10_060_000);

		// Created at 10070 s on the clock of the collector, 6470 s on the one of the host
		transport.write(ROTATED, "first\nsecond\n");
		transport.creationTimes.put(ROTATED, 6470L);
		final ReadFileSource source = log(ROTATED, null, 8);
		final SourceResult result = FileSourceRunner.readFile(
			source,
			transport,
			DeviceKind.LINUX,
			namespace,
			10_120_000,
			-3600,
			"host"
		);
		assertEquals("first\n", result.getText());
	}

	@Test
	void newFileOfUnknownOrOldCreationIsReadFromItsLastMaxSizeBytesAfterALineFeed() {
		transport.write(APP, "a\n");
		final ReadFileSource first = log(APP, null, 10);
		poll(first, 1000);

		transport.write(ROTATED, "0123456789\nabc\nde\n");
		assertEquals("abc\nde\n", poll(log(ROTATED, null, 10), 5000));

		final String old = "/logs/old.log";
		transport.write(old, "9876543210\nxyz\nuv\n");
		transport.creationTimes.put(old, 0L);
		assertEquals("xyz\nuv\n", poll(log(old, null, 10), 6000));

		// The last 7 bytes start right after a line feed: their first line is whole
		final String boundary = "/logs/boundary.log";
		transport.write(boundary, "0123456789\nfgh\nij\n");
		assertEquals("fgh\nij\n", poll(log(boundary, null, 7), 7000));
	}

	@Test
	void partialLastLineAfterASkippedLineWaitsForItsLineFeed() {
		transport.write(APP, "a\n");
		poll(log(APP, null, 10), 1000);

		// The last 10 bytes hold one line feed: what follows it is a line still being written
		transport.write(ROTATED, "0123456789\nabcdefg");
		assertEquals("", poll(log(ROTATED, null, 10), 2000));
		transport.append(ROTATED, "h\n");
		assertEquals("abcdefgh\n", poll(log(ROTATED, null, 10), 3000));
	}

	@Test
	void fileGrowingDuringTheReadKeepsItsCursor() {
		transport.write(APP, "old 1\nold 2\n");
		assertEquals("", poll(APP, 1000));

		transport.append(APP, "new 1\n");
		transport.growing.put(APP, "new 2\n".getBytes(StandardCharsets.UTF_8));
		assertEquals("new 1\nnew 2\n", poll(APP, 2000));
		transport.append(APP, "new 3\n");
		assertEquals("new 3\n", poll(APP, 3000));

		// The first poll of a file that grows during its probe starts at the end of what it read
		transport.write(ROTATED, "old\n");
		transport.growing.put(ROTATED, "older\n".getBytes(StandardCharsets.UTF_8));
		final ConnectorNamespace other = new ConnectorNamespace();
		FileSourceRunner.readFile(log(ROTATED, null, 0), transport, DeviceKind.LINUX, other, 1000, 0, "host");
		transport.append(ROTATED, "new\n");
		assertEquals(
			"new\n",
			FileSourceRunner.readFile(log(ROTATED, null, 0), transport, DeviceKind.LINUX, other, 2000, 0, "host").getText()
		);
	}

	@Test
	void filesFirstSeenDuringTheFirstPollAllStartAtTheirEnd() {
		transport.write(APP, "a\n");
		transport.write(ROTATED, "b\n");
		transport.creationTimes.put(ROTATED, 5L);
		assertEquals("", poll(APP, 1000));
		assertEquals("", poll(ROTATED, 1000));
		assertEquals(new PollTimes(1000, null, 1000), namespace.getPollTimes(KEY));
	}

	@Test
	void fileNotReadDuringTheFirstPollStartsAtItsEndOnceRead() {
		final ReadFileSource source = log(APP, null, 0);
		transport.write(APP, "error 1\n");
		final FileTransport denied = new MemoryTransport() {
			@Override
			public Optional<ReadResult> read(final String path, final long offset, final int length) {
				throw new IllegalStateException("Access denied");
			}
		};
		assertTrue(FileSourceRunner.readFile(source, denied, DeviceKind.LINUX, namespace, 1000, 0, "host").isFailed());
		FileSourceRunner.readFailed(source, namespace, 1000);
		// The host could not be reached: the file may not exist
		FileSourceRunner.readFailed(log(ROTATED, null, 0), namespace, 1000);

		// Readable later, the file starts at its end: the lines written before are not new
		transport.append(APP, "error 2\n");
		assertEquals("", poll(source, 2000));
		transport.append(APP, "error 3\n");
		assertEquals("error 3\n", poll(source, 3000));

		// Missing later, the file is a new one when created
		assertEquals("", poll(ROTATED, 3000));
		assertTrue(namespace.getFilesToStartAtEnd(KEY).isEmpty());

		// After the first poll, a failure changes nothing
		FileSourceRunner.readFailed(log(ROTATED, null, 0), namespace, 4000);
		assertTrue(namespace.getFilesToStartAtEnd(KEY).isEmpty());
	}

	@Test
	void truncatedFileIsReadFromItsStart() {
		transport.write(APP, "aaaa\nbbbb\n");
		poll(APP, 1000);
		transport.write(APP, "c\n");
		assertEquals("c\n", poll(APP, 2000));
		assertEquals(2, cursor(APP).offset());
	}

	@Test
	void copyTruncatedFileThatGrewPastTheCursorIsReadFromItsStart() {
		transport.write(APP, "aaaa\nbbbb\n");
		poll(APP, 1000);
		transport.write(APP, "cccc\ndddd\neeee\n");
		assertEquals("cccc\ndddd\neeee\n", poll(APP, 2000));
	}

	@Test
	void fileRenamedBeforeAReloadContinuesFromTheCursorOfTheFileItWas() {
		for (final boolean rotatedFirst : new boolean[] { false, true }) {
			final MemoryTransport files = new MemoryTransport();
			final ConnectorNamespace before = new ConnectorNamespace();
			files.write(APP, "1\n2\n");
			FileSourceRunner.readFile(log(APP, null, 0), files, DeviceKind.LINUX, before, 1000, 0, "host");
			files.append(APP, "3\n");
			files.rename(APP, ROTATED);
			files.write(APP, "4\n");

			// The first poll after the reload, in either order of the files
			final ConnectorNamespace reloaded = new ConnectorNamespace();
			reloaded.carryOverSourceCursors(before);
			final Map<String, String> lines = new HashMap<>();
			for (final String path : rotatedFirst ? List.of(ROTATED, APP) : List.of(APP, ROTATED)) {
				lines.put(
					path,
					FileSourceRunner.readFile(log(path, null, 0), files, DeviceKind.LINUX, reloaded, 2000, 0, "host").getText()
				);
			}
			assertEquals("3\n", lines.get(ROTATED), "rotated first: " + rotatedFirst);
			assertEquals("4\n", lines.get(APP), "rotated first: " + rotatedFirst);
		}
	}

	@Test
	void renamedFileContinuesFromTheCursorOfTheFileItWas() {
		transport.write(APP, "1\n2\n");
		poll(APP, 1000);
		transport.append(APP, "3\n");

		// logrotate: app.log becomes app.log.1, a new app.log starts
		transport.rename(APP, ROTATED);
		transport.write(APP, "4\n");

		assertEquals("4\n", poll(APP, 2000));
		assertEquals("3\n", poll(ROTATED, 2000));
		assertNotNull(cursor(APP).orphan());
		assertEquals(6, cursor(ROTATED).offset());
	}

	/**
	 * SFTP opens a file, then gives the size of its path: another file may take its place in between. The rotation comes
	 * at each read of a poll, with and without a previous rotated file, whose place the log takes.
	 */
	@ParameterizedTest
	@CsvSource({ "true, false", "true, true", "false, false", "false, true" })
	void fileReplacedBetweenItsOpeningAndItsSizeLosesNoLine(final boolean rotatedFirst, final boolean rotatedExists) {
		final List<String> paths = rotatedFirst ? List.of(ROTATED, APP) : List.of(APP, ROTATED);
		for (final String fresh : List.of("", "new\n", "new, and longer than the previous file\n")) {
			for (int rotation = 1; rotation <= 8; rotation++) {
				final AtomicInteger untilRotation = new AtomicInteger();
				final MemoryTransport rotating = new MemoryTransport() {
					@Override
					public Optional<ReadResult> read(final String path, final long offset, final int length) throws IOException {
						final Optional<ReadResult> open = super.read(path, offset, length);
						if (untilRotation.decrementAndGet() != 0) {
							return open;
						}
						rename(APP, ROTATED);
						write(APP, fresh);
						if (open.isEmpty()) {
							return open;
						}
						// The bytes of the open file, up to the size of the one that took its place
						final long size = super.read(path, 0, 0).orElseThrow().size();
						final byte[] bytes = open.get().bytes();
						final int count = (int) Math.min(bytes.length, Math.max(0, size - offset));
						return Optional.of(new ReadResult(Arrays.copyOf(bytes, count), size));
					}
				};
				final ConnectorNamespace cursors = new ConnectorNamespace();
				final StringBuilder lines = new StringBuilder();
				rotating.write(APP, "1\n2\n3\n4\n5\n");
				if (rotatedExists) {
					rotating.write(ROTATED, "0\n");
				}
				for (int time = 1000; time <= 6000; time += 1000) {
					if (time == 2000) {
						rotating.append(APP, "6\n");
						untilRotation.set(rotation);
					}
					for (final String path : paths) {
						lines.append(
							FileSourceRunner.readFile(log(path, null, 0), rotating, DeviceKind.LINUX, cursors, time, 0, "host")
								.getText()
						);
					}
				}
				final String context = "Rotation at read " + rotation + ", new file: " + fresh + ", lines: " + lines;
				assertTrue(untilRotation.get() < 0, context);
				final List<String> read = lines.toString().lines().toList();
				assertTrue(read.contains("6"), context);
				assertTrue(read.containsAll(fresh.lines().toList()), context);
				// Between the polls of the log and of the rotated file, a rotation gives lines again: not specific to SFTP
				if (rotatedFirst) {
					assertEquals(1 + fresh.lines().count(), read.size(), context);
				}
			}
		}
	}

	@Test
	void renamedFileReadBeforeTheNewFileContinuesFromTheCursorOfTheFileItWas() {
		transport.write(APP, "1\n2\n");
		poll(APP, 1000);
		transport.append(APP, "3\n");
		transport.rename(APP, ROTATED);
		transport.write(APP, "4\n");

		assertEquals("3\n", poll(ROTATED, 2000));
		assertEquals("4\n", poll(APP, 2000));
	}

	@Test
	void newFileDoesNotTakeOverTheCursorOfAFileStillThere() {
		transport.write(ROTATED, "header\n");
		poll(ROTATED, 1000);

		// app.log sorts before app.log.1, which is read after it in this poll and still holds its bytes
		transport.write(APP, "header\nnew\n");
		transport.creationTimes.put(APP, 1L);
		assertEquals("header\nnew\n", poll(APP, 2000));
		assertEquals("", poll(ROTATED, 2000));
		assertEquals(7, cursor(ROTATED).offset());

		// Same when the files still there are not read at all in this poll (modifiedSince)
		final String other = "/logs/other.log";
		transport.write(other, "header\nnew\nmore\n");
		transport.creationTimes.put(other, 2L);
		assertEquals("header\nnew\nmore\n", poll(other, 3000));

		// A file still there that cannot be read keeps its cursor and does not fail the new file
		transport.denied.add(ROTATED);
		final String last = "/logs/last.log";
		transport.write(last, "header\nlast\n");
		transport.creationTimes.put(last, 3L);
		assertEquals("header\nlast\n", poll(last, 4000));
	}

	@Test
	void renamedFileContinuesWhenTheNewFileAlreadyGrewPastItsCursor() {
		transport.write(APP, "1\n2\n");
		poll(APP, 1000);
		transport.append(APP, "3\n");
		transport.rename(APP, ROTATED);
		// The new app.log is already longer than the old cursor, with other bytes before it
		transport.write(APP, "fresh line\n");

		assertEquals("3\n", poll(ROTATED, 2000));
		assertEquals("fresh line\n", poll(APP, 2000));
	}

	@Test
	void emptyFileFirstSeenTakesTheByteOrderMarkWrittenLater() {
		transport.write(APP, new byte[0]);
		assertEquals("", poll(APP, 1000));
		transport.write(APP, new byte[] { (byte) 0xFF, (byte) 0xFE });
		transport.append(APP, "hello\n".getBytes(StandardCharsets.UTF_16LE));
		assertEquals("hello\n", poll(APP, 2000));
		assertEquals("UTF-16LE", cursor(APP).charset());
	}

	@Test
	void emptyFileFirstSeenTakesTheByteOrderMarkWrittenLaterWithUtf16Requested() {
		final ReadFileSource source = log(APP, "UTF-16", 0);
		transport.write(APP, new byte[0]);
		assertEquals("", poll(source, 1000));
		transport.write(APP, new byte[] { (byte) 0xFF, (byte) 0xFE });
		transport.append(APP, "hello\n".getBytes(StandardCharsets.UTF_16LE));
		assertEquals("hello\n", poll(source, 2000));
		assertEquals("UTF-16LE", cursor(APP).charset());
	}

	@Test
	void missingFileIsEmptyWithoutCursor() {
		assertEquals("", poll(APP, 1000));
		assertNull(cursor(APP));

		// Its cursor stays while it is gone
		transport.write(APP, "a\n");
		poll(APP, 2000);
		transport.files.remove(APP);
		assertEquals("", poll(APP, 3000));
		assertEquals(2000, cursor(APP).lastSeen());
	}

	@Test
	void cursorsNotSeenForADayArePrunedOnceTheirFileIsGone() {
		transport.write(APP, "a\n");
		transport.write(ROTATED, "b\n");
		poll(APP, 1000);
		poll(ROTATED, 1000);
		poll(APP, 1000 + 23 * HOUR);
		assertEquals(1000, cursor(ROTATED).lastSeen());

		// Its file still exists: kept
		poll(APP, 1000 + 25 * HOUR);
		assertEquals(1000 + 25 * HOUR, cursor(ROTATED).lastSeen());

		transport.files.remove(ROTATED);
		poll(APP, 1000 + 50 * HOUR);
		assertNull(cursor(ROTATED));
	}

	@Test
	void fileNotPolledForDaysContinuesWhereItStopped() {
		// The rotated file is filtered out (modifiedSince) for days while the other one is polled
		transport.write(APP, "a\n");
		transport.write(ROTATED, "old 1\nold 2\n");
		poll(APP, 1000);
		poll(ROTATED, 1000);
		for (int day = 1; day <= 3; day++) {
			poll(APP, 1000 + day * 25 * HOUR);
		}

		// Written again: only its new lines, never its old ones
		transport.append(ROTATED, "new\n");
		assertEquals("new\n", poll(ROTATED, 1000 + 100 * HOUR));

		// Not polled at all for days, the file itself keeps its cursor
		transport.append(APP, "b\n");
		assertEquals("b\n", poll(APP, 1000 + 200 * HOUR));
	}

	@Test
	void dataEndIsFoundBeforeAnyRunOfNulCharacters() throws IOException {
		for (final int data : new int[] { 0, 1, 63, 64, 65, 1000, 100_000 }) {
			for (final int nuls : new int[] { 0, 1, 64, 65, 200_000 }) {
				final byte[] bytes = new byte[data + nuls];
				Arrays.fill(bytes, 0, data, (byte) 'x');
				transport.write(APP, bytes);
				assertEquals(data, FileSourceRunner.dataEnd(transport, APP, bytes.length, 1), data + "+" + nuls);
			}
		}
		// On code units: a UTF-16 character whose second byte is 0 is data
		transport.write(APP, "ab".getBytes(StandardCharsets.UTF_16LE));
		transport.append(APP, new byte[1000]);
		assertEquals(4, FileSourceRunner.dataEnd(transport, APP, 1004, 2));
		assertEquals(0, FileSourceRunner.dataEnd(transport, ROTATED, 1004, 2));
	}

	@Test
	void preallocatedFileWithNulRunLongerThanTheProbeStartsAtTheEndOfItsData() {
		final byte[] preallocated = new byte[200_000];
		final byte[] data = "a\nb\npartial".getBytes(StandardCharsets.UTF_8);
		System.arraycopy(data, 0, preallocated, 0, data.length);
		transport.write(APP, preallocated);
		assertEquals("", poll(APP, 1000));
		assertEquals(4, cursor(APP).offset());

		// Written in place: only the new lines
		final byte[] more = "a\nb\npartial line\nc\n".getBytes(StandardCharsets.UTF_8);
		System.arraycopy(more, 0, preallocated, 0, more.length);
		transport.write(APP, preallocated.clone());
		assertEquals("partial line\nc\n", poll(APP, 2000));

		// Read whole: the end of its data
		final ReadFileSource whole = ReadFileSource.builder().key(KEY).path(APP).maxSize(10L).build();
		assertEquals("c\n", read(whole));
	}

	@Test
	void nulCharactersAtTheEndAreTheEndOfTheData() {
		transport.write(APP, "x\n\0\0\0\0\0\0");
		assertEquals("", poll(APP, 1000));
		assertEquals(2, cursor(APP).offset());

		// The preallocated file is written in place: same size
		transport.write(APP, "x\ny\n\0\0\0\0");
		assertEquals("y\n", poll(APP, 2000));
	}

	@Test
	void nulPaddingDoesNotMakeAFullWindow() {
		final ReadFileSource source = log(APP, null, 10);
		transport.write(APP, "\0".repeat(100));
		assertEquals("", poll(source, 1000));
		assertEquals(0, cursor(APP).offset());

		// A line being written in the padding waits for its line feed, even though the window is full of bytes
		transport.write(APP, "abc" + "\0".repeat(97));
		assertEquals("", poll(source, 2000));
		transport.write(APP, "abcdef\n" + "\0".repeat(93));
		assertEquals("abcdef\n", poll(source, 3000));
	}

	@Test
	void rollbackRestoresTheCursorsAndTheFirstPollMarker() {
		transport.write(APP, "a\n");

		// The first poll is rolled back: the next poll is the first one again, and goes on from the end where the first
		// poll started the file, which it returned no line of
		long poll = namespace.beginPoll(KEY);
		Map<String, Object> before = namespace.getRunState(KEY);
		poll(APP, 1000);
		namespace.rollBackRunState(KEY, poll, before, namespace.getRunState(KEY));
		assertNotNull(cursor(APP));
		assertNull(namespace.getPollTimes(KEY));
		transport.append(APP, "b\n");
		assertEquals("b\n", poll(APP, 2000));

		// A later poll that read lines and pruned a cursor is rolled back: the lines come again, the cursor is back
		transport.write(ROTATED, "r\n");
		poll(ROTATED, 2000);
		assertEquals("", poll(APP, 2000 + 13 * HOUR));
		transport.append(APP, "c\n");
		transport.files.remove(ROTATED);
		poll = namespace.beginPoll(KEY);
		before = namespace.getRunState(KEY);
		final long later = 2000 + 25 * HOUR;
		assertEquals("c\n", poll(APP, later));
		assertNull(cursor(ROTATED));
		namespace.rollBackRunState(KEY, poll, before, namespace.getRunState(KEY));
		// The cursors and the poll times
		assertEquals(before, namespace.getRunState(KEY));
		assertEquals("c\n", poll(APP, later + 1));
	}

	@Test
	void windowsPathsAreCaseInsensitive() {
		transport.write("C:\\Logs\\App.log", "a\n");
		final ReadFileSource source = log("C:\\Logs\\App.log", null, 0);
		FileSourceRunner.readFile(source, transport, DeviceKind.WINDOWS, namespace, 1000, 0, "host");
		assertNotNull(namespace.getFileCursors(KEY).get("c:\\logs\\app.log"));
	}

	@Test
	void readWholeFile() {
		final ReadFileSource source = ReadFileSource.builder().key(KEY).path(APP).maxSize(10L).build();
		transport.write(APP, new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF });
		transport.append(APP, "é\r\nb\n");
		assertEquals("é\nb\n", read(source));

		// Cut: the last 10 bytes, from their first line feed
		transport.write(APP, "0123456789\nabc\nde\n");
		assertEquals("abc\nde\n", read(source));

		// Cut right after a line feed: the first line is whole
		assertEquals("abc\nde\n", read(ReadFileSource.builder().key(KEY).path(APP).maxSize(7L).build()));

		// A window without line feed is returned whole; reads: the byte order mark, the end of the data, the window
		transport.write(APP, "0123456789\nabcdefghijkl");
		transport.reads = 0;
		assertEquals("cdefghijkl", read(source));
		assertEquals(3, transport.reads);

		// UTF-16 found by its byte order mark
		transport.write(APP, new byte[] { (byte) 0xFE, (byte) 0xFF });
		transport.append(APP, "hé".getBytes(StandardCharsets.UTF_16BE));
		assertEquals("hé", read(source));
		transport.write(APP, new byte[] { (byte) 0xFE, (byte) 0xFF });
		transport.append(APP, "ab\ncd\n".getBytes(StandardCharsets.UTF_16BE));
		assertEquals("cd\n", read(ReadFileSource.builder().key(KEY).path(APP).maxSize(6L).build()));

		// An explicit charset
		transport.write(APP, "caf\u00e9".getBytes(StandardCharsets.ISO_8859_1));
		assertEquals("café", read(ReadFileSource.builder().key(KEY).path(APP).encoding("ISO-8859-1").maxSize(10L).build()));

		transport.files.remove(APP);
		assertEquals("", read(source));
		assertTrue(namespace.getFileCursors(KEY).isEmpty());
	}

	@Test
	void readWholeFileThatDoesNotTellItsSize() {
		// procfs: size 0, its bytes up to maxSize
		transport.write(APP, "MemTotal: 1 kB\nMemFree: 2 kB\n");
		transport.sizeless.add(APP);
		assertEquals("MemTotal: 1 kB\nMemFree: 2 kB\n", read(ReadFileSource.builder().key(KEY).path(APP).build()));
		assertEquals("MemTotal: ", read(ReadFileSource.builder().key(KEY).path(APP).maxSize(10L).build()));
	}

	private String read(final ReadFileSource source) {
		final SourceResult result = FileSourceRunner.readFile(source, transport, DeviceKind.LINUX, namespace, 0, 0, "host");
		assertFalse(result.isFailed(), result::getError);
		return result.getText();
	}

	@Test
	void failures() {
		assertTrue(read(ReadFileSource.builder().path("relative.log").build(), DeviceKind.LINUX).isFailed());
		assertTrue(
			read(ReadFileSource.builder().path(APP).encoding("no-such-charset").build(), DeviceKind.LINUX).isFailed()
		);
		final FileTransport broken = new MemoryTransport() {
			@Override
			public Optional<ReadResult> read(final String path, final long offset, final int length) {
				throw new IllegalStateException("connection lost");
			}
		};
		final SourceResult result = FileSourceRunner.readFile(
			ReadFileSource.builder().path(APP).build(),
			broken,
			DeviceKind.LINUX,
			namespace,
			0,
			0,
			"host"
		);
		assertTrue(result.getError().contains("connection lost"));
	}

	private SourceResult read(final ReadFileSource source, final DeviceKind hostType) {
		return FileSourceRunner.readFile(source, transport, hostType, namespace, 0, 0, "host");
	}

	@Test
	void listFilesColumnsDeduplicatedAndSorted() throws IOException {
		final FileTransport listing = new MemoryTransport() {
			@Override
			public List<FileEntry> list(final FileQuery query) {
				return List.of(
					new FileEntry("C:\\logs\\b.log", "b.log", 20, 1700000000L, null, null, true),
					new FileEntry("C:\\logs\\A.log", "A.log", 10, 1700000001L, 1700000002L, 1600000000L, false)
				);
			}
		};
		final ListFilesSource source = ListFilesSource.builder()
			.path(new java.util.LinkedHashSet<>(List.of("C:\\logs\\*.log", "C:\\LOGS\\*.log", "relative\\*.log")))
			.build();
		final SourceResult result = FileSourceRunner.listFiles(source, listing, DeviceKind.WINDOWS, 0, "host");
		assertEquals(
			List.of(
				List.of("C:\\logs\\A.log", "A.log", "10", "1700000001", "1700000002", "1600000000", "false"),
				List.of("C:\\logs\\b.log", "b.log", "20", "1700000000", "", "", "true")
			),
			result.getTable()
		);
		listing.close();
	}

	@Test
	void listFilesSkipsAnInvalidPath() {
		final FileTransport listing = new MemoryTransport() {
			@Override
			public List<FileEntry> list(final FileQuery query) {
				if (query.pattern().fullPattern().contains("|")) {
					throw new InvalidPathException(query.pattern().fullPattern(), "Illegal char <|>");
				}
				return List.of(new FileEntry("C:\\logs\\a.log", "a.log", 1, 1L, null, null, false));
			}
		};
		final ListFilesSource source = ListFilesSource.builder()
			.path(new java.util.LinkedHashSet<>(List.of("C:\\lo|gs\\*.log", "C:\\logs\\*.log")))
			.build();
		final SourceResult result = FileSourceRunner.listFiles(source, listing, DeviceKind.WINDOWS, 0, "host");
		assertFalse(result.isFailed(), result::getError);
		assertEquals(1, result.getTable().size());
	}

	/**
	 * Files with their modification time in seconds and their size, listed like a transport: the ones modified at or
	 * after the time of the query.
	 */
	private static class TimedListing implements FileTransport {

		private final Map<String, Long> modified = new HashMap<>();
		private final Map<String, Long> sizes = new HashMap<>();
		private final List<Long> queries = new ArrayList<>();
		private boolean failing;
		// Run during the next listing, after its files were collected (a slow listing)
		private Runnable duringListing;

		@Override
		public DeviceKind hostType() {
			return DeviceKind.WINDOWS;
		}

		@Override
		public List<FileEntry> list(final FileQuery query) throws IOException {
			if (failing) {
				throw new IOException("Connection reset");
			}
			queries.add(query.modifiedSince());
			final String directory = query.pattern().fullPattern().replace("*", "");
			final List<FileEntry> entries = new ArrayList<>();
			modified.forEach((path, time) -> {
				if (path.startsWith(directory) && (query.modifiedSince() == null || time >= query.modifiedSince())) {
					final String name = path.substring(directory.length());
					entries.add(new FileEntry(path, name, sizes.getOrDefault(path, 1L), time, null, null, false));
				}
			});
			if (duringListing != null) {
				duringListing.run();
				duringListing = null;
			}
			return entries;
		}

		@Override
		public Optional<ReadResult> read(final String path, final long offset, final int length) {
			return Optional.empty();
		}
	}

	private final TimedListing listing = new TimedListing();

	// The strategy time of the next poll, a minute apart
	private long pollTime = 1_000_000;

	// The clock offset of the host, in milliseconds: host minus collector
	private long hostOffset;

	private static ListFilesSource sinceLastPoll(final String path) {
		final ListFilesSource source = ListFilesSource.builder()
			.path(new java.util.LinkedHashSet<>(List.of(path)))
			.modifiedSince(ListFilesSource.LAST_POLL)
			.build();
		source.setKey(KEY);
		return source;
	}

	/**
	 * Polls C:\drop\* since the last poll of the namespace, a minute after the previous poll, and returns the paths
	 * listed.
	 */
	private List<String> listSinceLastPoll(final ConnectorNamespace namespace) {
		pollTime += 60_000;
		return listSinceLastPoll(namespace, "C:\\drop\\*", pollTime);
	}

	private List<String> listSinceLastPoll(final ConnectorNamespace namespace, final String path, final long time) {
		final SourceResult result = FileSourceRunner.listFilesSinceLastPoll(
			sinceLastPoll(path),
			listing,
			DeviceKind.WINDOWS,
			namespace,
			time,
			time + hostOffset,
			"host"
		);
		assertFalse(result.isFailed(), result::getError);
		return result.getTable().stream().map(row -> row.get(0)).toList();
	}

	@Test
	void lastPollFirstPollListsNothingThenTheFilesModifiedAtOrAfterTheMark() {
		listing.modified.put("C:\\drop\\a.csv", 100L);
		listing.modified.put("C:\\drop\\b.csv", 105L);
		assertEquals(List.of(), listSinceLastPoll(namespace));

		listing.modified.put("C:\\drop\\a.csv", 107L);
		listing.modified.put("C:\\drop\\c.csv", 103L);
		listing.modified.put("C:\\drop\\d.csv", 110L);
		// c.csv, moved in with its modification time, is older than the mark
		assertEquals(List.of("C:\\drop\\a.csv", "C:\\drop\\d.csv"), listSinceLastPoll(namespace));
		assertEquals(List.of(), listSinceLastPoll(namespace));
		// The first poll lists all the files, on the host's clock; the next ones from the mark, less the duration of the
		// listing (at least one second)
		assertEquals(Arrays.asList(null, 104L, 109L), listing.queries);
	}

	@Test
	void lastPollFilesOfTheMarksSecondAreListedOnceUnlessTheirSizeChanges() {
		listing.modified.put("C:\\drop\\a.csv", 100L);
		listSinceLastPoll(namespace);

		// Same second as the mark: b.csv is new, a.csv (in another case: the same file on Windows) was seen
		listing.modified.remove("C:\\drop\\a.csv");
		listing.modified.put("C:\\drop\\A.csv", 100L);
		listing.modified.put("C:\\drop\\b.csv", 100L);
		assertEquals(List.of("C:\\drop\\b.csv"), listSinceLastPoll(namespace));
		assertEquals(List.of(), listSinceLastPoll(namespace));

		// Written again within the same second (one-second modification times): its size tells
		listing.sizes.put("C:\\drop\\b.csv", 2L);
		assertEquals(List.of("C:\\drop\\b.csv"), listSinceLastPoll(namespace));

		// A later second
		listing.modified.put("C:\\drop\\b.csv", 101L);
		assertEquals(List.of("C:\\drop\\b.csv"), listSinceLastPoll(namespace));
		listing.modified.put("C:\\drop\\A.csv", 101L);
		assertEquals(List.of("C:\\drop\\A.csv"), listSinceLastPoll(namespace));
		assertEquals(List.of(), listSinceLastPoll(namespace));
	}

	@Test
	void lastPollFileWrittenDuringASlowListingInADirectoryAlreadyWalked() {
		listing.modified.put("C:\\drop\\a.csv", 100L);
		listSinceLastPoll(namespace);

		// The listing takes more than a second: x.csv is written after its directory was walked, older than b.csv
		listing.modified.put("C:\\drop\\b.csv", 110L);
		listing.duringListing = () -> {
			try {
				Thread.sleep(1100);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			listing.modified.put("C:\\drop\\x.csv", 108L);
		};
		assertEquals(List.of("C:\\drop\\b.csv"), listSinceLastPoll(namespace));
		assertEquals(List.of("C:\\drop\\x.csv"), listSinceLastPoll(namespace));
		assertEquals(List.of(), listSinceLastPoll(namespace));
	}

	@Test
	void lastPollFirstPollOfAnEmptyDirectoryListsEveryFileLater() {
		assertEquals(List.of(), listSinceLastPoll(namespace));
		listing.modified.put("C:\\drop\\a.csv", 1L);
		assertEquals(List.of("C:\\drop\\a.csv"), listSinceLastPoll(namespace));
	}

	@Test
	void lastPollEachSetOfPatternsHasItsMark() {
		listing.modified.put("C:\\a\\x.csv", 100L);
		listing.modified.put("C:\\b\\x.csv", 50L);
		// Two entries of an executeForEachEntryOf, in the first poll of the source
		assertEquals(List.of(), listSinceLastPoll(namespace, "C:\\a\\*", 60_000));
		assertEquals(List.of(), listSinceLastPoll(namespace, "C:\\b\\*", 60_000));

		// The mark of C:\a does not hide the files of C:\b
		listing.modified.put("C:\\b\\y.csv", 60L);
		assertEquals(List.of("C:\\b\\y.csv"), listSinceLastPoll(namespace, "C:\\b\\*", 120_000));
		assertEquals(List.of(), listSinceLastPoll(namespace, "C:\\a\\*", 120_000));

		// A new entry after the first poll lists the files modified since the previous poll, less one interval
		listing.modified.put("C:\\c\\old.csv", 59L);
		listing.modified.put("C:\\c\\new.csv", 60L);
		assertEquals(List.of("C:\\c\\new.csv"), listSinceLastPoll(namespace, "C:\\c\\*", 180_000));
		assertEquals(List.of(), listSinceLastPoll(namespace, "C:\\c\\*", 240_000));
	}

	@Test
	void lastPollMarkNeverPassesTheTimeOfTheHost() {
		// Modified in the future of the host (1,060 s at the first poll)
		listing.modified.put("C:\\drop\\future.csv", 5000L);
		assertEquals(List.of(), listSinceLastPoll(namespace));

		listing.modified.put("C:\\drop\\b.csv", 1100L);
		assertEquals(List.of("C:\\drop\\b.csv"), listSinceLastPoll(namespace));
		assertEquals(List.of(), listSinceLastPoll(namespace));
		assertEquals(Arrays.asList(null, 1060L, 1120L), listing.queries);
	}

	@Test
	void lastPollNewSetOfPatternsListsTheFilesOfThePreviousIntervalOnTheClockOfTheHost() {
		// The host is an hour ahead of the collector
		hostOffset = 3_600_000;
		listSinceLastPoll(namespace);
		pollTime += 60_000;

		// Since the previous poll less one interval, on the host's clock: 4,720 s - 120 s
		listing.modified.put("C:\\c\\old.csv", 1050L);
		listing.modified.put("C:\\c\\new.csv", 4650L);
		assertEquals(List.of("C:\\c\\new.csv"), listSinceLastPoll(namespace, "C:\\c\\*", pollTime));
		assertEquals(4600L, listing.queries.get(1));
	}

	@Test
	void lastPollFailedListingKeepsTheMark() {
		listing.modified.put("C:\\drop\\a.csv", 100L);
		listSinceLastPoll(namespace);
		final Object mark = namespace.getSourceCursor(KEY);

		listing.failing = true;
		assertTrue(
			FileSourceRunner.listFilesSinceLastPoll(
				sinceLastPoll("C:\\drop\\*"),
				listing,
				DeviceKind.WINDOWS,
				namespace,
				pollTime + 60_000,
				pollTime + 60_000,
				"host"
			).isFailed()
		);
		assertEquals(mark, namespace.getSourceCursor(KEY));
	}

	@Test
	void lastPollRollbackListsTheFilesAgain() {
		listing.modified.put("C:\\drop\\a.csv", 100L);
		listSinceLastPoll(namespace);

		listing.modified.put("C:\\drop\\b.csv", 101L);
		final long poll = namespace.beginPoll(KEY);
		final Map<String, Object> before = namespace.getRunState(KEY);
		assertEquals(List.of("C:\\drop\\b.csv"), listSinceLastPoll(namespace));
		namespace.rollBackRunState(KEY, poll, before, namespace.getRunState(KEY));
		assertEquals(before, namespace.getRunState(KEY));
		assertEquals(List.of("C:\\drop\\b.csv"), listSinceLastPoll(namespace));
	}

	@Test
	void lastPollRolledBackFirstPollKeepsItsMark() {
		listing.modified.put("C:\\drop\\a.csv", 100L);
		final long poll = namespace.beginPoll(KEY);
		final Map<String, Object> before = namespace.getRunState(KEY);
		listSinceLastPoll(namespace);
		namespace.rollBackRunState(KEY, poll, before, namespace.getRunState(KEY));

		// The first poll listed nothing: its mark stays, and the files modified since are not lost
		listing.modified.put("C:\\drop\\b.csv", 101L);
		assertEquals(List.of("C:\\drop\\b.csv"), listSinceLastPoll(namespace));
		// Its poll time stays too: a new entry is not a first poll, it lists the files of the previous interval
		listing.modified.put("C:\\c\\new.csv", 1050L);
		assertEquals(List.of("C:\\c\\new.csv"), listSinceLastPoll(namespace, "C:\\c\\*", pollTime));
	}

	@Test
	void lastPollMarkIsCarriedOverAReload() {
		listing.modified.put("C:\\drop\\a.csv", 100L);
		listSinceLastPoll(namespace);

		final ConnectorNamespace reloaded = new ConnectorNamespace();
		reloaded.carryOverSourceCursors(namespace);
		listing.modified.put("C:\\drop\\b.csv", 101L);
		assertEquals(List.of("C:\\drop\\b.csv"), listSinceLastPoll(reloaded));
	}
}
