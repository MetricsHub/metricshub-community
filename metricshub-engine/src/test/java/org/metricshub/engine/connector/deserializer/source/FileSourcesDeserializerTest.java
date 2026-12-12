package org.metricshub.engine.connector.deserializer.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.connector.deserializer.DeserializerTest;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;

/**
 * The listFiles and readFile sources as a connector declares them: strings for booleans, and an empty string (a
 * connector variable left empty) for a value that is not set.
 */
class FileSourcesDeserializerTest extends DeserializerTest {

	@Override
	public String getResourcePath() {
		return "src/test/resources/test-files/source/fileSources/";
	}

	@Test
	void listFiles() throws IOException {
		final Map<String, Source> expected = new LinkedHashMap<>();
		expected.put(
			"list",
			ListFilesSource.builder()
				.key("${source::beforeAll.list}")
				.type("listFiles")
				.path(new LinkedHashSet<>(List.of("/var/log/app/*.log", "/opt/app/logs/*.log")))
				.recursive(true)
				.maxDepth(3)
				.modifiedSince(2 * 24 * 3600L)
				.build()
		);
		expected.put(
			"defaults",
			ListFilesSource.builder()
				.key("${source::beforeAll.defaults}")
				.type("listFiles")
				.path(new LinkedHashSet<>(List.of("/var/log/*.log")))
				.build()
		);
		expected.put(
			"changes",
			ListFilesSource.builder()
				.key("${source::beforeAll.changes}")
				.type("listFiles")
				.path(new LinkedHashSet<>(List.of("/drop/*")))
				.modifiedSince(ListFilesSource.LAST_POLL)
				.build()
		);
		final Map<String, Source> sources = getConnector("listFiles").getBeforeAll();
		assertEquals(expected, sources);

		final ListFilesSource defaults = (ListFilesSource) sources.get("defaults");
		assertEquals(false, defaults.isRecursive());
		assertEquals(ListFilesSource.DEFAULT_MAX_DEPTH, defaults.getMaxDepth());
		assertEquals(null, defaults.getModifiedSince());
		assertEquals(ContentType.TABLE, defaults.getOutputContentType());
		assertEquals(defaults, defaults.copy());
		assertFalse(defaults.isIncremental());

		final ListFilesSource changes = (ListFilesSource) sources.get("changes");
		assertTrue(changes.isModifiedSinceLastPoll());
		assertTrue(changes.isIncremental());
		assertEquals(changes, changes.copy());
		assertFalse(((ListFilesSource) sources.get("list")).isIncremental());
	}

	@Test
	void readFile() throws IOException {
		final Map<String, Source> expected = new LinkedHashMap<>();
		expected.put(
			"log",
			ReadFileSource.builder()
				.key("${source::beforeAll.log}")
				.type("readFile")
				.path("/var/log/app.log")
				.log(true)
				.encoding("UTF-16LE")
				.maxSize(1024L * 1024)
				.build()
		);
		expected.put(
			"defaults",
			ReadFileSource.builder().key("${source::beforeAll.defaults}").type("readFile").path("/var/log/app.log").build()
		);
		final Map<String, Source> sources = getConnector("readFile").getBeforeAll();
		assertEquals(expected, sources);

		final ReadFileSource defaults = (ReadFileSource) sources.get("defaults");
		assertEquals(false, defaults.isLog());
		assertEquals(ReadFileSource.AUTO_ENCODING, defaults.getEncoding());
		assertEquals(ReadFileSource.DEFAULT_MAX_SIZE, defaults.getMaxSize());
		assertEquals(ContentType.TEXT, defaults.getOutputContentType());
		assertEquals(defaults, defaults.copy());
	}

	@Test
	void updateReachesEveryStringProperty() {
		final ReadFileSource readFile = ReadFileSource.builder().path("$1").encoding("$2").build();
		readFile.update(value -> value.replace("$1", "/var/log/app.log").replace("$2", "UTF-8"));
		assertEquals("/var/log/app.log", readFile.getPath());
		assertEquals("UTF-8", readFile.getEncoding());

		final ListFilesSource listFiles = ListFilesSource.builder()
			.path(new LinkedHashSet<>(List.of("$1/*.log", "/x/*.txt")))
			.build();
		listFiles.update(value -> value.replace("$1", "/var/log"));
		assertEquals(new LinkedHashSet<>(List.of("/var/log/*.log", "/x/*.txt")), listFiles.getPath());
	}

	@Test
	void theOldFileSourceNoLongerLoads() {
		// type: file was replaced by listFiles and readFile
		assertThrows(IOException.class, () -> getConnector("file"));
	}
}
