package org.metricshub.engine.strategy.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.common.helpers.JsonHelper;

class OsCommandRecorderTest {

	private static final String COMMAND = "${sudo::/usr/lpp/diagnostics/bin/usysfault} -p %{PASSWORD}";

	@Test
	void testRecordKeepsEveryResultOfTheSameCommand(@TempDir final Path tempDir) throws IOException {
		final OsCommandRecorder recorder = new OsCommandRecorder(tempDir.toString());
		recorder.record(COMMAND, "normal");
		recorder.record(COMMAND, "fault");
		recorder.flush();

		final Path commandDir = tempDir.resolve(OsCommandRecorder.COMMAND_SUBDIR);
		final JsonNode image = JsonHelper.buildYamlMapper()
			.readTree(commandDir.resolve(OsCommandRecorder.IMAGE_YAML).toFile())
			.get("image");
		assertEquals(2, image.size());
		assertEquals(COMMAND, image.get(0).get("command").asText());
		assertEquals("usysfault-1.txt", image.get(0).get("result").asText());
		assertEquals("usysfault-2.txt", image.get(1).get("result").asText());
		assertEquals("normal", Files.readString(commandDir.resolve("usysfault-1.txt")));
		assertEquals("fault", Files.readString(commandDir.resolve("usysfault-2.txt")));
	}
}
