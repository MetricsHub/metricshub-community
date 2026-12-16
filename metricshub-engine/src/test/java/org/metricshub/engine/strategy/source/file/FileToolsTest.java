package org.metricshub.engine.strategy.source.file;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolTable;
import org.metricshub.engine.tool.ToolText;

class FileToolsTest {

	@TempDir
	Path directory;

	private final LocalFileTransport transport = new LocalFileTransport();

	private static ObjectNode arguments(final String path) {
		return JsonNodeFactory.instance.objectNode().put("path", path);
	}

	private Object run(final String tool, final ObjectNode arguments) throws IOException {
		return FileTools.execute(tool, transport, arguments, () -> System.currentTimeMillis() / 1000, "localhost");
	}

	@Test
	void testDefinitions() {
		final List<ToolDefinition> tools = FileTools.definitions("through SSH", "/var/log/messages", "/var/log/*.log");
		assertEquals(List.of("readFile", "listFiles"), tools.stream().map(ToolDefinition::name).toList());
		assertTrue(tools.stream().noneMatch(ToolDefinition::destructive));
		assertTrue(tools.get(0).description().contains("through SSH"));
		assertTrue(tools.get(0).parameters().get("path").required());
		assertEquals("5MB", tools.get(0).parameters().get("maxSize").defaultValue());
		assertEquals("integer", tools.get(1).parameters().get("maxDepth").type());
	}

	@Test
	void testHostTypeOf() {
		assertEquals(DeviceKind.LINUX, FileTools.hostTypeOf(arguments(" /a/*.log , C:\\b\\*.log")));
		assertEquals(DeviceKind.WINDOWS, FileTools.hostTypeOf(arguments("C:\\logs\\*.log,/a")));
		assertEquals(DeviceKind.WINDOWS, FileTools.hostTypeOf(arguments("C:/logs/app.log")));
		assertEquals(DeviceKind.WINDOWS, FileTools.hostTypeOf(arguments("\\\\server\\share\\app.log")));
		assertEquals(DeviceKind.LINUX, FileTools.hostTypeOf(JsonNodeFactory.instance.objectNode()));
	}

	@Test
	void testWindowsPathsTakeForwardSlashes() throws IOException {
		final FileTransport windows = mock(FileTransport.class);
		when(windows.hostType()).thenReturn(DeviceKind.WINDOWS);
		final byte[] content = "line\n".getBytes(StandardCharsets.UTF_8);
		when(windows.read(eq("C:\\logs\\app.log"), anyLong(), anyInt())).thenReturn(
			Optional.of(new ReadResult(content, content.length))
		);
		assertEquals(
			new ToolText("line\n"),
			FileTools.execute(FileTools.READ_FILE, windows, arguments("C:/logs/app.log"), () -> 0, "host")
		);
	}

	@Test
	void testReadFileAsTextWithLineFeeds() throws IOException {
		final Path file = Files.writeString(directory.resolve("app.log"), "one\r\ntwo\r\n");
		assertEquals(new ToolText("one\ntwo\n"), run(FileTools.READ_FILE, arguments(file.toString())));
	}

	@Test
	void testReadFileDetectsUtf16() throws IOException {
		final Path file = directory.resolve("utf16.log");
		Files.write(file, "﻿éa\n".getBytes(StandardCharsets.UTF_16LE));
		assertEquals(new ToolText("éa\n"), run(FileTools.READ_FILE, arguments(file.toString())));
	}

	@Test
	void testReadFileReadsTheEndOfALargeFile() throws IOException {
		final Path file = Files.writeString(directory.resolve("big.log"), "first line\nsecond\nthird\n");
		assertEquals(
			new ToolText("third\n"),
			run(FileTools.READ_FILE, arguments(file.toString()).put("maxSize", "8B").put("encoding", ""))
		);
		// An assistant reads at most 64 MB
		assertThrows(
			IllegalArgumentException.class,
			() -> run(FileTools.READ_FILE, arguments(file.toString()).put("maxSize", "-1"))
		);
		assertThrows(
			IllegalArgumentException.class,
			() -> run(FileTools.READ_FILE, arguments(file.toString()).put("maxSize", "65MB"))
		);
		assertEquals(
			new ToolText("first line\nsecond\nthird\n"),
			run(FileTools.READ_FILE, arguments(file.toString()).put("maxSize", "64MB"))
		);
	}

	@Test
	void testReadFileEmptyOrMissing() throws IOException {
		final Path empty = Files.writeString(directory.resolve("empty.log"), "");
		assertEquals(new ToolText(""), run(FileTools.READ_FILE, arguments(empty.toString())));

		final String missing = directory.resolve("missing.log").toString();
		assertThrows(FileNotFoundException.class, () -> run(FileTools.READ_FILE, arguments(missing)));
	}

	@Test
	void testReadFileFailures() {
		assertThrows(IOException.class, () -> run(FileTools.READ_FILE, arguments("relative.log")));
		final String path = directory.resolve("app.log").toString();
		assertThrows(IOException.class, () -> run(FileTools.READ_FILE, arguments(path).put("encoding", "nope")));
		assertThrows(IOException.class, () -> run(FileTools.READ_FILE, arguments(path).put("maxSize", "lots")));
	}

	@Test
	void testListFiles() throws IOException {
		Files.writeString(directory.resolve("b.log"), "12");
		Files.writeString(directory.resolve("a.log"), "1");
		Files.writeString(directory.resolve("c.txt"), "");
		Files.createDirectories(directory.resolve("sub"));
		Files.writeString(directory.resolve("sub").resolve("d.log"), "");
		final String pattern = directory + File.separator + "*.log";

		final ToolTable table = (ToolTable) run(FileTools.LIST_FILES, arguments(pattern));
		assertEquals(FileTools.LIST_FILES_TOOL_COLUMNS, table.columns());
		assertEquals(
			List.of(directory.resolve("a.log").toString(), directory.resolve("b.log").toString()),
			table.rows().stream().map(row -> row.get(0)).toList()
		);
		assertEquals(List.of("b.log", "2"), table.rows().get(1).subList(1, 3));
		// Times in ISO 8601 UTC
		final long lastModified = Files.getLastModifiedTime(directory.resolve("a.log")).toInstant().getEpochSecond();
		assertEquals(Instant.ofEpochSecond(lastModified).toString(), table.rows().get(0).get(3));

		final ToolTable recursive = (ToolTable) run(
			FileTools.LIST_FILES,
			arguments(pattern).put("recursive", true).put("maxDepth", 2).put("modifiedSince", "1d")
		);
		assertEquals(3, recursive.rows().size());
	}

	@Test
	void testListFilesOnTheClockOfTheHost() throws IOException {
		final Path file = directory.resolve("app.log");
		Files.writeString(file, "1");
		final long lastModified = Files.getLastModifiedTime(file).toInstant().getEpochSecond();
		final String pattern = directory + File.separator + "*.log";

		// A host whose clock reads 2 days after the modification: the file is 2 days old, not modified within 1 day
		final long hostTime = lastModified + 2 * 86400;
		final ToolTable table = (ToolTable) FileTools.execute(
			FileTools.LIST_FILES,
			transport,
			arguments(pattern),
			() -> hostTime,
			"host"
		);
		assertEquals(String.valueOf(2 * 86400), table.rows().get(0).get(FileTools.LIST_FILES_TOOL_COLUMNS.indexOf("age")));
		final ToolTable recent = (ToolTable) FileTools.execute(
			FileTools.LIST_FILES,
			transport,
			arguments(pattern).put("modifiedSince", "1d"),
			() -> hostTime,
			"host"
		);
		assertTrue(recent.rows().isEmpty());
	}

	@Test
	void testListFilesRejectsNoPattern() {
		assertThrows(IllegalArgumentException.class, () -> run(FileTools.LIST_FILES, arguments("")));
		assertThrows(IllegalArgumentException.class, () -> run(FileTools.LIST_FILES, arguments(" , ")));
	}

	@Test
	void testListFilesRejectsLastPoll() {
		final String pattern = directory + File.separator + "*.log";
		assertThrows(
			IllegalArgumentException.class,
			() -> run(FileTools.LIST_FILES, arguments(pattern).put("modifiedSince", "lastPoll"))
		);
	}

	@Test
	void testListFilesRejectsRelativePatterns() {
		final String patterns = directory + File.separator + "*.log,logs/*.log";
		assertThrows(IllegalArgumentException.class, () -> run(FileTools.LIST_FILES, arguments(patterns)));
	}

	@Test
	void testUnknownTool() {
		assertThrows(IllegalArgumentException.class, () -> run("nope", arguments("/a")));
	}
}
