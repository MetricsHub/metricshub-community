package org.metricshub.engine.strategy.source.file;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2026 MetricsHub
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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;
import org.metricshub.engine.common.helpers.FileHelper;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolParameter;
import org.metricshub.engine.tool.ToolResult;
import org.metricshub.engine.tool.ToolTable;
import org.metricshub.engine.tool.ToolText;

/**
 * The <code>readFile</code> and <code>listFiles</code> tools of the extensions that give access to the files of a host
 * ({@link org.metricshub.engine.extension.IFileTransportExtension}). They run the <code>readFile</code> source (without
 * <code>log</code>) and the <code>listFiles</code> source, with the same parameters, on a {@link FileTransport}.
 */
public final class FileTools {

	/**
	 * The name of the tool that reads a file.
	 */
	public static final String READ_FILE = "readFile";

	/**
	 * The name of the tool that lists files.
	 */
	public static final String LIST_FILES = "listFiles";

	/**
	 * The columns of the table of the <code>listFiles</code> source.
	 */
	public static final List<String> LIST_FILES_COLUMNS = List.of(
		"path",
		"name",
		"size",
		"lastModified",
		"lastAccessed",
		"creationTime",
		"readOnly"
	);

	private static final String PATH = "path";
	private static final ObjectMapper MAPPER = JsonHelper.buildObjectMapper();

	private FileTools() {}

	/**
	 * The definitions of the tools.
	 *
	 * @param through        How the host is reached, completing "on a host", e.g. "through SSH (SFTP)"
	 * @param fileExample    An example of path of a file on such a host
	 * @param patternExample An example of path pattern on such a host
	 * @return the <code>readFile</code> and <code>listFiles</code> tools
	 */
	public static List<ToolDefinition> definitions(
		final String through,
		final String fileExample,
		final String patternExample
	) {
		return List.of(
			ToolDefinition.builder(
				READ_FILE,
				"Reads a text file on a host " +
					through +
					": the whole file, or only its end, from its first whole line, when it is larger than maxSize." +
					" The encoding of a file with a byte order mark (UTF-16 logs) is detected."
			)
				.requiredParameter(PATH, "The absolute path of the file, e.g. " + fileExample)
				.parameter(
					"encoding",
					ToolParameter.STRING,
					"The charset of the file, e.g. UTF-8, ISO-8859-1 or UTF-16." +
						" auto: the charset of the byte order mark of the file, UTF-8 without",
					false,
					ReadFileSource.AUTO_ENCODING
				)
				.parameter(
					"maxSize",
					ToolParameter.STRING,
					"The maximum number of bytes read, from the end of the file, e.g. 500KB, 5MB or 1GB" +
						" (a plain number is in megabytes). -1 reads the whole file",
					false,
					"5MB"
				)
				.build(),
			ToolDefinition.builder(
				LIST_FILES,
				"Lists the files that match path patterns on a host " +
					through +
					", sorted by path, with their " +
					String.join(", ", LIST_FILES_COLUMNS) +
					" (size in bytes, times in seconds since the epoch)."
			)
				.requiredParameter(
					PATH,
					"Absolute path patterns, comma-separated, e.g. " +
						patternExample +
						". * and ? match within one segment, in any segment. A trailing separator means all the files of a" +
						" directory"
				)
				.parameter(
					"recursive",
					"boolean",
					"true to also look for the last segment of each pattern in the directories below",
					false,
					"false"
				)
				.parameter(
					"maxDepth",
					"integer",
					"With recursive, the depth of the deepest file: 1 for the files of the directory itself",
					false,
					String.valueOf(ListFilesSource.DEFAULT_MAX_DEPTH)
				)
				.parameter(
					"modifiedSince",
					ToolParameter.STRING,
					"Only the files modified within this duration, e.g. 30m, 12h or 2d. Empty: all the files",
					false,
					null
				)
				.build()
		);
	}

	/**
	 * The path of the file or the first path pattern of the arguments of a tool, which tells the type of the host
	 * where it does not know it.
	 *
	 * @param arguments The arguments of the tool
	 * @return the path, empty when there is none
	 */
	public static String firstPath(final JsonNode arguments) {
		final JsonNode path = arguments.get(PATH);
		return path == null || path.isNull() ? "" : path.asText().split(",")[0].trim();
	}

	/**
	 * Runs a tool.
	 *
	 * @param toolName  {@link #READ_FILE} or {@link #LIST_FILES}
	 * @param transport The file access to the host
	 * @param arguments The arguments of the tool, its parameters by name
	 * @param hostname  The hostname, for the logs
	 * @return the text of the file, or the table of the files
	 * @throws IOException              When an argument cannot be read, the host cannot be reached, or the file does
	 *                                  not exist or cannot be read
	 * @throws IllegalArgumentException When a path pattern is not absolute, or the tool is not a file tool
	 */
	public static ToolResult execute(
		final String toolName,
		final FileTransport transport,
		final JsonNode arguments,
		final String hostname
	) throws IOException {
		return switch (toolName) {
			case READ_FILE ->
				readFile(source(arguments, READ_FILE, ReadFileSource.class, PATH, "encoding", "maxSize"), transport, hostname);
			case LIST_FILES ->
				listFiles(
					source(arguments, LIST_FILES, ListFilesSource.class, PATH, "recursive", "maxDepth", "modifiedSince"),
					transport,
					hostname
				);
			default -> throw new IllegalArgumentException("Unknown file tool: " + toolName);
		};
	}

	/**
	 * The source of a tool, read from its arguments as from a connector, so that its parameters take the same values
	 * (<code>2d</code>, <code>5MB</code>, comma-separated patterns). A blank argument is left out: the default applies.
	 */
	private static <T extends Source> T source(
		final JsonNode arguments,
		final String type,
		final Class<T> sourceClass,
		final String... parameters
	) throws IOException {
		final ObjectNode node = MAPPER.createObjectNode().put("type", type);
		for (final String parameter : parameters) {
			final JsonNode value = arguments.get(parameter);
			if (value != null && !value.isNull() && !value.asText().isBlank()) {
				node.set(parameter, value);
			}
		}
		return MAPPER.treeToValue(node, sourceClass);
	}

	/**
	 * Reads a file. An empty text is an empty file: a file that does not exist is an error.
	 */
	private static ToolResult readFile(final ReadFileSource source, final FileTransport transport, final String hostname)
		throws IOException {
		final String text = check(FileSourceRunner.readFile(source, transport, transport.hostType(), null, 0, hostname))
			.getText();
		if (text.isEmpty() && transport.read(source.getPath(), 0, 1).isEmpty()) {
			throw new FileNotFoundException("No such file: " + source.getPath());
		}
		return new ToolText(text);
	}

	/**
	 * Lists files. A pattern that the source would skip is an error.
	 */
	private static ToolResult listFiles(
		final ListFilesSource source,
		final FileTransport transport,
		final String hostname
	) throws IOException {
		for (final String path : source.getPath()) {
			if (FileHelper.parsePathPattern(path, transport.hostType()) == null) {
				throw new IllegalArgumentException("Not an absolute path pattern: " + path);
			}
		}
		final SourceResult result = check(
			FileSourceRunner.listFiles(source, transport, transport.hostType(), System.currentTimeMillis(), hostname)
		);
		return new ToolTable(LIST_FILES_COLUMNS, result.getTable());
	}

	/**
	 * @return the result, when it did not fail
	 * @throws IOException with the error of the result, when it failed
	 */
	private static SourceResult check(final SourceResult result) throws IOException {
		if (result.isFailed()) {
			throw new IOException(result.getError());
		}
		return result;
	}
}
