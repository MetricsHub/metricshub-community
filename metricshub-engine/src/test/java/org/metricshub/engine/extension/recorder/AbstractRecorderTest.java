package org.metricshub.engine.extension.recorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AbstractRecorderTest {

	private static final String SUBDIR = "test";

	@TempDir
	Path tempDir;

	private static class TestRecorder extends AbstractRecorder<String> {

		TestRecorder(final Path directory) {
			super(directory.toString(), SUBDIR);
		}

		@Override
		protected String writeResponsePayload(final String content, final Path outputDir) throws IOException {
			return writeResponseFile(outputDir, "disk", ".txt", content);
		}

		@Override
		protected Map<String, Object> buildEntry(final String content, final String responseFileName) {
			return Map.of("response", responseFileName);
		}

		@Override
		protected void logRecordFailure(final String content, final IOException exception) {
			fail(exception);
		}

		@Override
		protected void logFlushFailure(final IOException exception) {
			fail(exception);
		}
	}

	private String read(final String fileName) throws IOException {
		return Files.readString(tempDir.resolve(SUBDIR).resolve(fileName));
	}

	@Test
	void testSameRequestKeepsEveryResponse() throws IOException {
		final TestRecorder recorder = new TestRecorder(tempDir);
		recorder.recordInternal("first");
		recorder.recordInternal(null);
		recorder.recordInternal("third");
		recorder.flush();

		assertEquals("first", read("disk-1.txt"));
		assertEquals("", read("disk-2.txt"));
		assertEquals("third", read("disk-3.txt"));
	}

	@Test
	void testAppendsToExistingRecording() throws IOException {
		final TestRecorder previous = new TestRecorder(tempDir);
		previous.recordInternal("first");
		previous.flush();

		final TestRecorder recorder = new TestRecorder(tempDir);
		recorder.recordInternal("second");
		recorder.flush();

		assertEquals("first", read("disk-1.txt"));
		assertEquals("second", read("disk-2.txt"));
		assertEquals(
			List.of(Map.of("response", "disk-1.txt"), Map.of("response", "disk-2.txt")),
			new TestRecorder(tempDir).loadExistingEntries()
		);
	}

	@Test
	void testNameThatDiffersOnlyInCaseIsTaken() throws IOException {
		final Path directory = Files.createDirectories(tempDir.resolve(SUBDIR));
		Files.writeString(directory.resolve("Disk-1.TXT"), "existing");

		new TestRecorder(tempDir).recordInternal("new");

		assertEquals("existing", read("Disk-1.TXT"));
		assertEquals("new", read("disk-2.txt"));
	}

	@Test
	void testFileWrittenByAnotherProcessIsKept() throws IOException {
		final TestRecorder recorder = new TestRecorder(tempDir);
		recorder.recordInternal("first");
		Files.writeString(tempDir.resolve(SUBDIR).resolve("disk-2.txt"), "other process");
		recorder.recordInternal("second");

		assertEquals("other process", read("disk-2.txt"));
		assertEquals("second", read("disk-3.txt"));
	}
}
