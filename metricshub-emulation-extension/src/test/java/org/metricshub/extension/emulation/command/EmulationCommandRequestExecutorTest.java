package org.metricshub.extension.emulation.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.extension.emulation.EmulationConfiguration;
import org.metricshub.extension.emulation.EmulationImageCacheManager;
import org.metricshub.extension.emulation.EmulationRoundRobinManager;
import org.metricshub.extension.localcommand.LocalCommandConfiguration;

/**
 * Tests for {@link EmulationCommandRequestExecutor}.
 */
class EmulationCommandRequestExecutorTest {

	private static final String HOSTNAME = "test-host";

	private final EmulationCommandRequestExecutor executor = new EmulationCommandRequestExecutor(
		new EmulationRoundRobinManager(),
		new EmulationImageCacheManager()
	);

	private static EmulationConfiguration configuration(final Path directory) {
		return EmulationConfiguration.builder()
			.hostname(HOSTNAME)
			.localcommand(new LocalCommandEmulationConfig(new LocalCommandConfiguration(), directory.toString()))
			.build();
	}

	@Test
	void testExecuteMatch(@TempDir Path tempDir) throws Exception {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - command: \"echo test\"
			    result: \"r1.txt\"
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("r1.txt"), "ok", StandardCharsets.UTF_8);

		final String result = executor.execute(HOSTNAME, configuration(tempDir), "echo test");

		assertEquals("ok", result);
	}

	@Test
	void testExecuteNoMatchFails(@TempDir Path tempDir) throws Exception {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - command: \"echo other\"
			    result: \"r1.txt\"
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("r1.txt"), "ok", StandardCharsets.UTF_8);

		assertThrows(ClientException.class, () -> executor.execute(HOSTNAME, configuration(tempDir), "echo test"));

	}

	@Test
	void testExecuteRoundRobin(@TempDir Path tempDir) throws Exception {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - command: \"echo test\"
			    result: \"r1.txt\"
			  - command: \"echo test\"
			    result: \"r2.txt\"
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("r1.txt"), "first", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("r2.txt"), "second", StandardCharsets.UTF_8);

		final EmulationConfiguration configuration = configuration(tempDir);

		final String result1 = executor.execute(HOSTNAME, configuration, "echo test");
		final String result2 = executor.execute(HOSTNAME, configuration, "echo test");
		final String result3 = executor.execute(HOSTNAME, configuration, "echo test");

		assertEquals("first", result1);
		assertEquals("second", result2);
		assertEquals("first", result3);
	}

	@Test
	void testExecuteMissingIndex(@TempDir Path tempDir) throws Exception {
		assertThrows(ClientException.class, () -> executor.execute(HOSTNAME, configuration(tempDir), "echo test"));

	}

	@Test
	void testExecuteMalformedYaml(@TempDir Path tempDir) throws Exception {
		Files.writeString(tempDir.resolve("image.yaml"), "this: is: [bad", StandardCharsets.UTF_8);

		assertThrows(ClientException.class, () -> executor.execute(HOSTNAME, configuration(tempDir), "echo test"));

	}
}
