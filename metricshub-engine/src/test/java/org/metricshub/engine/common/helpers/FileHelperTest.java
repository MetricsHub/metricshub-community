package org.metricshub.engine.common.helpers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.FileHelper.parsePathPattern;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.helpers.FileHelper.PathPattern;
import org.metricshub.engine.connector.model.common.DeviceKind;

class FileHelperTest {

	private final String LINUX_ABSOLUTE_PATH = "/opt/metricshub/logs/*.log";

	private final String WINDOWS_ABSOLUTE_PATH = "C:\\Program Files\\MetricsHub\\logs\\*.log";

	@Test
	void testGetExtension() {
		// Verify extensions
		assertEquals(".pdf", FileHelper.getExtension("example.pdf"));
		assertEquals(".gz", FileHelper.getExtension("archive.tar.gz"));
		assertEquals(MetricsHubConstants.EMPTY, FileHelper.getExtension(".env"));
		assertEquals(MetricsHubConstants.EMPTY, FileHelper.getExtension("no_extension"));
	}

	@Test
	void testGetBaseName() {
		// Verify base names
		assertEquals("example", FileHelper.getBaseName("example.pdf"));
		assertEquals("archive.tar", FileHelper.getBaseName("archive.tar.gz"));
		assertEquals(".env", FileHelper.getBaseName(".env"));
		assertEquals("no_extension", FileHelper.getBaseName("no_extension"));
	}

	@Test
	void parsePathPattern_linuxFilenameWildcard() {
		final PathPattern pattern = parsePathPattern(LINUX_ABSOLUTE_PATH, DeviceKind.AIX);
		assertNotNull(pattern);
		assertEquals("/opt/metricshub/logs", pattern.root());
		assertEquals(List.of("*.log"), pattern.segments());
		assertEquals("*.log", pattern.filename());
		assertFalse(pattern.hasDirectoryWildcard());
		assertEquals(LINUX_ABSOLUTE_PATH, pattern.fullPattern());
	}

	@Test
	void parsePathPattern_linuxDirectoryWildcard() {
		final PathPattern pattern = parsePathPattern("/opt/autosys/autouser*/out/event_demon*PE2", DeviceKind.LINUX);
		assertNotNull(pattern);
		assertEquals("/opt/autosys", pattern.root());
		assertEquals(List.of("autouser*", "out", "event_demon*PE2"), pattern.segments());
		assertTrue(pattern.hasDirectoryWildcard());
		assertEquals("/opt/autosys/autouser*/out/event_demon*PE2", pattern.fullPattern());
		assertEquals("/opt/autosys/autouser*/out", pattern.directoryPattern());
	}

	@Test
	void parsePathPattern_directoryPattern() {
		assertEquals("/opt/metricshub/logs", parsePathPattern(LINUX_ABSOLUTE_PATH, DeviceKind.LINUX).directoryPattern());
		assertEquals("/opt*", parsePathPattern("/opt*/x.log", DeviceKind.LINUX).directoryPattern());
		assertEquals("/", parsePathPattern("/*.log", DeviceKind.LINUX).directoryPattern());
		assertEquals(
			"D:\\Autosys_waae\\autouser*\\out",
			parsePathPattern("D:\\Autosys_waae\\autouser*\\out\\e*", DeviceKind.WINDOWS).directoryPattern()
		);
		assertEquals("D:\\auto*", parsePathPattern("D:\\auto*\\x.log", DeviceKind.WINDOWS).directoryPattern());
		assertEquals("D:\\", parsePathPattern("D:\\", DeviceKind.WINDOWS).directoryPattern());
	}

	@Test
	void parsePathPattern_linuxFirstSegmentWildcard_rootIsSlash() {
		final PathPattern pattern = parsePathPattern("/opt*/x.log", DeviceKind.LINUX);
		assertNotNull(pattern);
		assertEquals("/", pattern.root());
		assertEquals(List.of("opt*", "x.log"), pattern.segments());
		assertEquals("/opt*/x.log", pattern.fullPattern());
	}

	@Test
	void parsePathPattern_trailingDelimiter_matchesAllFiles() {
		final PathPattern linux = parsePathPattern("/var/log/", DeviceKind.LINUX);
		assertNotNull(linux);
		assertEquals("/var/log", linux.root());
		assertEquals(List.of("*"), linux.segments());
		assertEquals("/var/log/*", linux.fullPattern());

		final PathPattern windows = parsePathPattern("C:\\logs\\", DeviceKind.WINDOWS);
		assertNotNull(windows);
		assertEquals("C:\\logs", windows.root());
		assertEquals(List.of("*"), windows.segments());
		assertEquals("C:\\logs\\*", windows.fullPattern());
	}

	@Test
	void parsePathPattern_windowsFilenameWildcard() {
		final PathPattern pattern = parsePathPattern(WINDOWS_ABSOLUTE_PATH, DeviceKind.WINDOWS);
		assertNotNull(pattern);
		assertEquals("C:\\Program Files\\MetricsHub\\logs", pattern.root());
		assertEquals(List.of("*.log"), pattern.segments());
		assertFalse(pattern.hasDirectoryWildcard());
		assertEquals(WINDOWS_ABSOLUTE_PATH, pattern.fullPattern());
	}

	@Test
	void parsePathPattern_windowsDirectoryWildcard() {
		final PathPattern pattern = parsePathPattern(
			"D:\\Autosys_waae\\autouser*\\out\\event_demon*PE2",
			DeviceKind.WINDOWS
		);
		assertNotNull(pattern);
		assertEquals("D:\\Autosys_waae", pattern.root());
		assertEquals(List.of("autouser*", "out", "event_demon*PE2"), pattern.segments());
		assertTrue(pattern.hasDirectoryWildcard());
		assertEquals("D:\\Autosys_waae\\autouser*\\out\\event_demon*PE2", pattern.fullPattern());
	}

	@Test
	void parsePathPattern_windowsDriveRoot() {
		final PathPattern pattern = parsePathPattern("D:\\auto*\\x.log", DeviceKind.WINDOWS);
		assertNotNull(pattern);
		assertEquals("D:\\", pattern.root());
		assertEquals(List.of("auto*", "x.log"), pattern.segments());
		assertEquals("D:\\auto*\\x.log", pattern.fullPattern());

		final PathPattern drive = parsePathPattern("D:\\", DeviceKind.WINDOWS);
		assertNotNull(drive);
		assertEquals("D:\\", drive.root());
		assertEquals(List.of("*"), drive.segments());
		assertEquals("D:\\*", drive.fullPattern());
	}

	@Test
	void parsePathPattern_windowsUnc() {
		final PathPattern pattern = parsePathPattern("\\\\server\\share\\a*\\b.log", DeviceKind.WINDOWS);
		assertNotNull(pattern);
		assertEquals("\\\\server\\share", pattern.root());
		assertEquals(List.of("a*", "b.log"), pattern.segments());
		assertEquals("\\\\server\\share\\a*\\b.log", pattern.fullPattern());

		final PathPattern literalDirectories = parsePathPattern("\\\\server\\share\\logs\\*.log", DeviceKind.WINDOWS);
		assertNotNull(literalDirectories);
		assertEquals("\\\\server\\share\\logs", literalDirectories.root());
		assertEquals(List.of("*.log"), literalDirectories.segments());

		// Server and share names are always literal
		assertNull(parsePathPattern("\\\\server\\sha*\\b.log", DeviceKind.WINDOWS));
		assertNull(parsePathPattern("\\\\server", DeviceKind.WINDOWS));
	}

	@Test
	void parsePathPattern_keepsSignificantSpaces() {
		final PathPattern pattern = parsePathPattern("/var/log/report ", DeviceKind.LINUX);
		assertNotNull(pattern);
		assertEquals("/var/log", pattern.root());
		assertEquals(List.of("report "), pattern.segments());

		final PathPattern windows = parsePathPattern("C:\\my logs\\ app*.log", DeviceKind.WINDOWS);
		assertNotNull(windows);
		assertEquals("C:\\my logs", windows.root());
		assertEquals(List.of(" app*.log"), windows.segments());
	}

	@Test
	void parsePathPattern_invalid_returnsNull() {
		assertNull(parsePathPattern(null, DeviceKind.LINUX));
		assertNull(parsePathPattern("  ", DeviceKind.LINUX));
		assertNull(parsePathPattern("relative/path.log", DeviceKind.LINUX));
		assertNull(parsePathPattern("file.log", DeviceKind.LINUX));
		assertNull(parsePathPattern("logs\\file.log", DeviceKind.WINDOWS));
		assertNull(parsePathPattern("/opt/x.log", DeviceKind.WINDOWS));
	}

	@Test
	void parsePathPattern_questionMarkIsWildcard() {
		final PathPattern pattern = parsePathPattern("/opt/node?/app.log", DeviceKind.LINUX);
		assertNotNull(pattern);
		assertEquals("/opt", pattern.root());
		assertEquals(List.of("node?", "app.log"), pattern.segments());
		assertTrue(pattern.hasDirectoryWildcard());
		assertTrue(FileHelper.containsWildcard("node?"));
		assertTrue(FileHelper.containsWildcard("*"));
		assertFalse(FileHelper.containsWildcard("node"));
		assertFalse(FileHelper.containsWildcard(null));
	}

	@Test
	void escapeGlobSpecials_keepsOnlyStarAndQuestionMarkAsWildcards() {
		assertEquals("app\\[1\\]*.log?", FileHelper.escapeGlobSpecials("app[1]*.log?"));
		assertEquals("a\\{b\\}", FileHelper.escapeGlobSpecials("a{b}"));
		assertEquals("plain", FileHelper.escapeGlobSpecials("plain"));
	}

	@Test
	void testEscapeNewLines_handlesAllNewlineVariants() {
		assertEquals(
			"Line1@{newLine}@Line2",
			FileHelper.escapeNewLines("Line1\r\nLine2"),
			"escapeNewLines() must replace Windows line endings (\\r\\n) with @{newLine}@."
		);

		assertEquals(
			"Line1@{newLine}@Line2",
			FileHelper.escapeNewLines("Line1\rLine2"),
			"escapeNewLines() must replace Mac line endings (\\r) with @{newLine}@."
		);

		assertEquals(
			"Line1@{newLine}@@{newLine}@Line2",
			FileHelper.escapeNewLines("Line1\r\n\r\nLine2"),
			"escapeNewLines() must replace multiple Windows line endings."
		);

		assertEquals(
			"Line1@{newLine}@Line2@{newLine}@Line3",
			FileHelper.escapeNewLines("Line1\nLine2\r\nLine3"),
			"escapeNewLines() must handle mixed line endings."
		);

		assertEquals(null, FileHelper.escapeNewLines(null), "escapeNewLines(null) must return null.");
		assertEquals(
			"No newlines",
			FileHelper.escapeNewLines("No newlines"),
			"escapeNewLines() must preserve strings without newlines."
		);
	}
}
