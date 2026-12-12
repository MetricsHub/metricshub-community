package org.metricshub.engine.strategy.source.file;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.common.helpers.FileHelper;
import org.metricshub.engine.common.helpers.LocalOsHandler;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.ConnectorNamespace;

/**
 * The local files of the collector, listed and read through Java NIO, in a temporary directory.
 */
class LocalFileTransportTest {

	private static final DeviceKind HOST_TYPE = LocalOsHandler.isWindows() ? DeviceKind.WINDOWS : DeviceKind.LINUX;

	@TempDir
	Path directory;

	private final LocalFileTransport transport = new LocalFileTransport();

	private Set<String> names(final String pattern, final boolean recursive, final int maxDepth, final Long since)
		throws IOException {
		return transport.list(new FileQuery(FileHelper.parsePathPattern(pattern, HOST_TYPE), recursive, maxDepth, since))
			.stream()
			.map(entry -> directory.relativize(Path.of(entry.path())).toString().replace('\\', '/'))
			.collect(Collectors.toSet());
	}

	private String pattern(final String relative) {
		return directory + File.separator + relative.replace("/", File.separator);
	}

	private Path write(final String relative, final String content) throws IOException {
		final Path file = directory.resolve(relative);
		Files.createDirectories(file.getParent());
		return Files.writeString(file, content);
	}

	@Test
	void listsRegularFilesSegmentBySegment() throws IOException {
		write("a/x.log", "1");
		write("b/y.log", "1");
		write("b/y.txt", "1");
		write("b/sub/z.log", "1");
		Files.createDirectories(directory.resolve("c.log"));

		assertEquals(Set.of("a/x.log", "b/y.log"), names(pattern("*/*.log"), false, 5, null));
		assertEquals(Set.of("b/y.txt"), names(pattern("b/y.txt"), false, 5, null));
		assertEquals(Set.of(), names(pattern("*.log"), false, 5, null));
		assertEquals(Set.of(), names(pattern("missing/*.log"), false, 5, null));
	}

	@Test
	void recursiveUpToMaxDepth() throws IOException {
		write("top.log", "1");
		write("d1/one.log", "1");
		write("d1/d2/two.log", "1");
		write("d1/d2/two.txt", "1");

		assertEquals(Set.of("top.log", "d1/one.log", "d1/d2/two.log"), names(pattern("*.log"), true, 5, null));
		assertEquals(Set.of("top.log", "d1/one.log"), names(pattern("*.log"), true, 2, null));
		assertEquals(Set.of("top.log"), names(pattern("*.log"), true, 1, null));
	}

	@Test
	void linksToDirectoriesAreNotDescendedIntoLinksToFilesAreFollowed() throws IOException {
		final Path target = write("target/inside.log", "1");
		try {
			Files.createSymbolicLink(directory.resolve("linkdir"), target.getParent());
			Files.createSymbolicLink(directory.resolve("link.log"), target);
		} catch (IOException | UnsupportedOperationException e) {
			assumeTrue(false, "symbolic links not available: " + e);
		}

		assertEquals(Set.of("target/inside.log", "link.log"), names(pattern("*.log"), true, 5, null));
		assertEquals(Set.of("target/inside.log"), names(pattern("*/*.log"), false, 5, null));
		// A literal directory of the pattern is entered even when it is a link
		assertEquals(Set.of("linkdir/inside.log"), names(pattern("linkdir/*.log"), true, 5, null));
	}

	@Test
	void modifiedSince() throws IOException {
		Files.setLastModifiedTime(write("old.log", "1"), FileTime.fromMillis(1_000_000_000L));
		write("new.log", "1");
		assertEquals(Set.of("new.log"), names(pattern("*.log"), false, 5, 2_000_000L));
	}

	@Test
	void attributes() throws IOException {
		final Path file = write("a.log", "hello");
		final FileEntry entry = transport.list(
			new FileQuery(FileHelper.parsePathPattern(file.toString(), HOST_TYPE), false, 5, null)
		).get(0);
		assertEquals(file.toString(), entry.path());
		assertEquals("a.log", entry.name());
		assertEquals(5, entry.size());
		assertEquals(Files.getLastModifiedTime(file).toMillis() / 1000, entry.lastModified());
		assertEquals(Boolean.FALSE, entry.readOnly());
		if (LocalOsHandler.isWindows()) {
			assertTrue(entry.creationTime() > 0);
		} else {
			assertNull(entry.creationTime());
		}
	}

	@Test
	void hiddenDirectoriesAndReadOnlyFiles() throws IOException {
		write(".cache/x.log", "1");
		write("home/x.log", "1");
		// On Unix, like a shell glob, a wildcard does not match a dot-prefixed directory
		assertEquals(
			LocalOsHandler.isWindows() ? Set.of(".cache/x.log", "home/x.log") : Set.of("home/x.log"),
			names(pattern("*/x.log"), false, 5, null)
		);
		assertEquals(Set.of(".cache/x.log"), names(pattern(".*/x.log"), false, 5, null));

		// Read-only: the DOS attribute on Windows, no write permission bit for anyone on Unix
		final Path file = write("ro.log", "1");
		final FileQuery query = new FileQuery(FileHelper.parsePathPattern(file.toString(), HOST_TYPE), false, 5, null);
		if (LocalOsHandler.isWindows()) {
			Files.setAttribute(file, "dos:readonly", true);
			assertEquals(Boolean.TRUE, transport.list(query).get(0).readOnly());
			Files.setAttribute(file, "dos:readonly", false);
		} else {
			Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r--r-----"));
			assertEquals(Boolean.TRUE, transport.list(query).get(0).readOnly());
			Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r--rw----"));
			assertEquals(Boolean.FALSE, transport.list(query).get(0).readOnly());
		}
	}

	@Test
	void read() throws IOException {
		final Path file = write("a.log", "0123456789");
		final ReadResult result = transport.read(file.toString(), 4, 3).orElseThrow();
		assertArrayEquals("456".getBytes(StandardCharsets.UTF_8), result.bytes());
		assertEquals(10, result.size());
		assertEquals(2, transport.read(file.toString(), 8, 10).orElseThrow().bytes().length);
		assertEquals(0, transport.read(file.toString(), 20, 10).orElseThrow().bytes().length);
		assertTrue(transport.read(directory.resolve("missing.log").toString(), 0, 10).isEmpty());
	}

	@Test
	@EnabledOnOs(OS.LINUX)
	void readFileOfProcfsWhoseSizeIsZero() throws IOException {
		final String status = "/proc/self/status";
		assertEquals("Nam", new String(transport.read(status, 0, 3).orElseThrow().bytes(), StandardCharsets.UTF_8));
		final SourceResult result = FileSourceRunner.readFile(
			ReadFileSource.builder().path(status).build(),
			transport,
			DeviceKind.LINUX,
			new ConnectorNamespace(),
			0,
			0,
			"localhost"
		);
		assertTrue(result.getText().startsWith("Name:"), result::getText);
	}

	@Test
	void listFilesDeduplicatesOverlappingPatterns() throws IOException {
		write("app.log", "1");
		write("other.log", "22");
		final ListFilesSource source = ListFilesSource.builder()
			.path(new LinkedHashSet<>(List.of(pattern("*.log"), pattern("app*.log"))))
			.build();
		final SourceResult result = FileSourceRunner.listFiles(source, transport, HOST_TYPE, 0, "localhost");
		assertEquals(2, result.getTable().size());
		assertEquals(directory.resolve("app.log").toString(), result.getTable().get(0).get(0));
		assertEquals("2", result.getTable().get(1).get(2));
	}
}
