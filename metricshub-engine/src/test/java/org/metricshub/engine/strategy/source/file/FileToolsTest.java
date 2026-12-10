package org.metricshub.engine.strategy.source.file;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolTable;
import org.metricshub.engine.tool.ToolText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileToolsTest {

	@TempDir
	Path directory;

	private final LocalFileTransport transport = new LocalFileTransport();

	private static ObjectNode arguments(final String path) {
		return JsonNodeFactory.instance.objectNode().put("path", path);
	}

	private Object run(final String tool, final ObjectNode arguments) throws IOException {
		return FileTools.execute(tool, transport, arguments, "localhost");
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
	void testFirstPath() {
		assertEquals("/a/*.log", FileTools.firstPath(arguments(" /a/*.log , /b/*.log")));
		assertEquals("", FileTools.firstPath(JsonNodeFactory.instance.objectNode()));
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
		// The whole file, without limit
		assertEquals(
			new ToolText("first line\nsecond\nthird\n"),
			run(FileTools.READ_FILE, arguments(file.toString()).put("maxSize", "-1"))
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
		assertEquals(FileTools.LIST_FILES_COLUMNS, table.columns());
		assertEquals(
			List.of(directory.resolve("a.log").toString(), directory.resolve("b.log").toString()),
			table.rows().stream().map(row -> row.get(0)).toList()
		);
		assertEquals(List.of("b.log", "2"), table.rows().get(1).subList(1, 3));
		assertFalse(table.rows().get(0).get(3).isEmpty());

		final ToolTable recursive = (ToolTable) run(
			FileTools.LIST_FILES,
			arguments(pattern).put("recursive", true).put("maxDepth", 2).put("modifiedSince", "1d")
		);
		assertEquals(3, recursive.rows().size());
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
