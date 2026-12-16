package org.metricshub.engine.strategy.utils;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.WINDOWS_NEW_LINE;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.connector.model.common.EmbeddedFile;

class OsCommandHelperTest {

	@TempDir
	Path tempDir;

	@Test
	void testConvertLineEndings() {
		assertArrayEquals(
			"\r\necho %{SUDO:x}\r\nexit\r\n\r".getBytes(),
			OsCommandHelper.convertLineEndings("\necho %{SUDO:x}\r\nexit\n\r".getBytes(), WINDOWS_NEW_LINE)
		);

		final byte[] text = "echo\n".getBytes();
		assertSame(text, OsCommandHelper.convertLineEndings(text, NEW_LINE));

		final byte[] binary = { 0x7f, 'E', 'L', 'F', 0, '\n' };
		assertSame(binary, OsCommandHelper.convertLineEndings(binary, WINDOWS_NEW_LINE));
	}

	@Test
	void testCreateTempFileWithEmbeddedFileContentWindows() throws IOException {
		final EmbeddedFile embeddedFile = EmbeddedFile.builder()
			.content("${sudo::cmd} /c\nexit\n".getBytes())
			.filename("script.bat")
			.id(1)
			.build();

		final File file = OsCommandHelper.createTempFileWithEmbeddedFileContent(
			embeddedFile,
			null,
			(baseName, extension) -> tempDir.resolve(baseName + extension).toFile(),
			WINDOWS_NEW_LINE
		);

		assertArrayEquals("cmd /c\r\nexit\r\n".getBytes(), Files.readAllBytes(file.toPath()));
	}

	@Test
	void testCreateTempFileWithEmbeddedFileContentSudo() throws IOException {
		final EmbeddedFile embeddedFile = EmbeddedFile.builder()
			.content("${sudo::/usr/sbin/ioscan} -m\n${SUDO::fcmsutil} -l\n%{SUDO:ioscan} ioscan\n".getBytes())
			.filename("script.sh")
			.id(1)
			.build();

		final File file = OsCommandHelper.createTempFileWithEmbeddedFileContent(
			embeddedFile,
			new SudoInformation(true, Set.of("ioscan"), "sudo"),
			(baseName, extension) -> tempDir.resolve(baseName + extension).toFile(),
			NEW_LINE
		);

		// Whatever its case: sudo for a listed command, the command alone for another; the former %{SUDO:} stays
		assertArrayEquals(
			"sudo /usr/sbin/ioscan -m\nfcmsutil -l\n%{SUDO:ioscan} ioscan\n".getBytes(),
			Files.readAllBytes(file.toPath())
		);
	}
}
