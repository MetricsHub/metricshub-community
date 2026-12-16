package org.metricshub.engine.strategy.utils;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2025 MetricsHub
 * ჻჻჻჻჻჻
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 * ╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱
 */

import static org.metricshub.engine.common.helpers.MetricsHubConstants.EMPTY;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.FILE_PATTERN;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.springframework.util.Assert.state;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import org.metricshub.engine.connector.model.common.EmbeddedFile;

/**
 * Utility class for handling OS commands, including local and remote execution.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class OsCommandHelper {

	/**
	 * <code>${sudo::command}</code> (group 1 is the command), or the deprecated <code>%{SUDO:command}</code> (group 2),
	 * case-insensitive.
	 */
	private static final Pattern SUDO_COMMAND_PATTERN = Pattern.compile(
		"\\$\\{sudo::([^}]*)\\}|%\\{sudo:([^}]*)\\}",
		Pattern.CASE_INSENSITIVE
	);
	/**
	 * The file name of a command, what follows its last slash: <code>ethtool</code> for <code>/usr/sbin/ethtool</code>.
	 * A field rather than a method, which a static mock of this class would replace.
	 */
	private static final UnaryOperator<String> FILE_NAME = command -> command.substring(command.lastIndexOf('/') + 1)
		.strip();

	public static final BiFunction<String, String, File> TEMP_FILE_CREATOR = OsCommandHelper::createEmbeddedTempFile;

	/**
	 * Create the temporary embedded files in the given command line.
	 *
	 * @param commandLine              The command line to process.
	 * @param sudoInformation          The Sudo Information of the Os Command configuration.
	 * @param commandLineEmbeddedFiles A map of embedded files referenced in the command line.
	 * @param tempFileCreator          The function that creates a temporary file.
	 * @param lineSeparator            The line separator of the system that executes the command line.
	 * @return A map with EmbeddedFile tags as keys and corresponding temporary File objects.
	 * @throws IOException If an error occurs during temp file creation.
	 */
	public static Map<String, File> createOsCommandEmbeddedFiles(
		@NonNull final String commandLine,
		final SudoInformation sudoInformation,
		@NonNull final Map<Integer, EmbeddedFile> commandLineEmbeddedFiles,
		@NonNull final BiFunction<String, String, File> tempFileCreator,
		@NonNull final String lineSeparator
	) throws IOException {
		final Map<String, File> embeddedTempFiles = new HashMap<>();
		try {
			final Matcher matcher = FILE_PATTERN.matcher(commandLine);
			while (matcher.find()) {
				// ${file::embedded-file-number} // NOSONAR on comment
				final Integer fileNumber = Integer.parseInt(matcher.group(1));

				// Example: ${file::embedded-file-number} // NOSONAR on comment
				final String fileNameRef = matcher.group();

				embeddedTempFiles.computeIfAbsent(fileNameRef, _ -> {
					// The embedded file is available in the connector
					final EmbeddedFile embeddedFile = commandLineEmbeddedFiles.get(fileNumber);

					// This means there is a design problem
					state(embeddedFile != null, () -> "Cannot get the EmbeddedFile from the Connector. File name: " + fileNumber);
					final byte[] content = embeddedFile.getContent();

					// This means there is a design problem, the content can never be null
					state(content != null, () -> "EmbeddedFile content is null. File name: " + fileNumber);

					try {
						return createTempFileWithEmbeddedFileContent(embeddedFile, sudoInformation, tempFileCreator, lineSeparator);
					} catch (final IOException e) {
						throw new TempFileCreationException(e);
					}
				});
			}
			return Collections.unmodifiableMap(embeddedTempFiles);
		} catch (final Exception e) {
			//noinspection ResultOfMethodCallIgnored
			embeddedTempFiles.values().forEach(File::delete);
			if (e instanceof TempFileCreationException) {
				throw (IOException) e.getCause();
			}
			throw e;
		}
	}

	/**
	 * Create a temporary file with the content of the embeddedFile.
	 *
	 * @param embeddedFile    {@link EmbeddedFile} instance used to write the file content (mandatory)
	 * @param sudoInformation The Sudo Information of the Os Command configuration.
	 * @param tempFileCreator The function that creates a temporary file.
	 * @param lineSeparator   The line separator of the system that executes the file (e.g. CRLF on Windows).
	 * @return The File.
	 * @throws IOException
	 */
	public static File createTempFileWithEmbeddedFileContent(
		final EmbeddedFile embeddedFile,
		final SudoInformation sudoInformation,
		final BiFunction<String, String, File> tempFileCreator,
		final String lineSeparator
	) throws IOException {
		final String extension = embeddedFile.getFileExtension();
		final String baseName = embeddedFile.getBaseName();

		final File tempFile = tempFileCreator.apply(baseName, extension);
		final Path tempFilePath = Paths.get(tempFile.getAbsolutePath());
		final String contentAsString = embeddedFile.getContentAsString();

		// Should we replace SUDO commands?
		final byte[] content = SUDO_COMMAND_PATTERN.matcher(contentAsString).find()
			? replaceSudo(contentAsString, sudoInformation).getBytes(StandardCharsets.UTF_8)
			: embeddedFile.getContent();

		Files.write(tempFilePath, convertLineEndings(content, lineSeparator));

		return tempFile;
	}

	/**
	 * Converts the LF line endings of a text file to the given line separator, so that the file is written
	 * in the native format of the system that executes it (e.g. a batch file needs CRLF on Windows).
	 * A binary file (see {@link EmbeddedFile#isText(byte[])}) is left untouched.
	 *
	 * @param content       The file content, with LF line endings if it is text.
	 * @param lineSeparator The line separator to write.
	 * @return The converted content, or the same array if there is nothing to convert.
	 */
	static byte[] convertLineEndings(final byte[] content, final String lineSeparator) {
		if (NEW_LINE.equals(lineSeparator) || !EmbeddedFile.isText(content)) {
			return content;
		}
		final byte[] separator = lineSeparator.getBytes(StandardCharsets.UTF_8);
		final ByteArrayOutputStream out = new ByteArrayOutputStream(content.length + content.length / 16);
		for (int i = 0; i < content.length; i++) {
			// A line that already ends with CR (e.g. inline content) is not converted twice
			if (content[i] == '\n' && (i == 0 || content[i - 1] != '\r')) {
				out.writeBytes(separator);
			} else {
				out.write(content[i]);
			}
		}
		return out.toByteArray();
	}

	/**
	 * Create a temporary file with the given extension.<br>
	 * The temporary file name is prefixed with "metricshub_embedded_" to easily identify
	 * and clean up files in case of issues, preventing potential filesystem overloads.
	 *
	 * @param baseName  Base name of the file. (File name without extension).
	 * @param extension File's name suffix (e.g. .bat)
	 * @return {@link File} instance
	 */
	public static File createEmbeddedTempFile(final String baseName, final String extension) {
		try {
			return File.createTempFile("metricshub_embedded_" + baseName, extension);
		} catch (IOException e) {
			throw new TempFileCreationException(e);
		}
	}

	/**
	 * Replace every <code>${sudo::command}</code> in the given text with the command, preceded by the sudo command and
	 * a space when the configuration enables sudo for it: <code>useSudo</code> is set, and <code>useSudoCommands</code>
	 * lists the command, or a command with the same file name (<code>ethtool</code> elevates
	 * <code>/usr/sbin/ethtool</code>).<br>
	 * The deprecated <code>%{SUDO:command}</code> is replaced with the sudo command alone when <code>useSudoCommands</code>
	 * lists exactly this command, and with nothing otherwise: the command follows it in the text.
	 *
	 * @param text            The text containing the sudo macros to be replaced.
	 * @param sudoInformation The Sudo Information of the Os Command configuration, <code>null</code> when the system
	 *                        has no sudo (Windows).
	 * @return The text with the sudo macros replaced.
	 */
	public static String replaceSudo(final String text, final SudoInformation sudoInformation) {
		if (text == null || text.isBlank()) {
			return text;
		}

		final boolean useSudo = sudoInformation != null && sudoInformation.isUseSudo();
		return SUDO_COMMAND_PATTERN.matcher(text).replaceAll(match -> {
			final String command = match.group(1);
			if (command == null) {
				return useSudo && sudoInformation.useSudoCommands().contains(match.group(2))
					? Matcher.quoteReplacement(sudoInformation.sudoCommand())
					: EMPTY;
			}
			final String fileName = FILE_NAME.apply(command);
			return Matcher.quoteReplacement(
				useSudo &&
					sudoInformation.useSudoCommands().stream().anyMatch(c -> c != null && FILE_NAME.apply(c).equals(fileName))
						? sudoInformation.sudoCommand() + " " + command
						: command
			);
		});
	}

	/**
	 * This class is used to manage exceptions that can be thrown by the functional interface
	 * implementations used to create embedded temporary files.
	 */
	static class TempFileCreationException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		TempFileCreationException(final IOException cause) {
			super(cause);
		}
	}
}
