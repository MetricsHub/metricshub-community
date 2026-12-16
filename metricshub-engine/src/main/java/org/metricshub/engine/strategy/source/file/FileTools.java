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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.stream.Stream;
import org.metricshub.engine.common.helpers.FileHelper;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.connector.model.common.DeviceKind;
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

	/**
	 * The columns of the table of the <code>listFiles</code> tool: those of the source, and the age of each file.
	 */
	public static final List<String> LIST_FILES_TOOL_COLUMNS = Stream.concat(
		LIST_FILES_COLUMNS.stream(),
		Stream.of("age")
	).toList();

	/**
	 * The largest <code>maxSize</code> of a tool, which an assistant chooses: the agent holds the bytes, the characters
	 * and the text of the file at once.
	 */
	public static final long MAX_SIZE = 64L * 1024 * 1024;

	/**
	 * The columns of {@link #LIST_FILES_COLUMNS} that hold times: lastModified, lastAccessed and creationTime.
	 */
	private static final int[] TIME_COLUMNS = { 3, 4, 5 };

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
					"The maximum number of bytes read, from the end of the file, e.g. 500KB or 5MB, at most 64MB" +
						" (a plain number is in megabytes)",
					false,
					"5MB"
				)
				.build(),
			ToolDefinition.builder(
				LIST_FILES,
				"Lists the files that match path patterns on a host " +
					through +
					", sorted by path, with their " +
					String.join(", ", LIST_FILES_TOOL_COLUMNS) +
					" (size in bytes, times in ISO 8601 UTC on the clock of the host, age in seconds since the last" +
					" modification, on the current time of the host)."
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
	 * The type of the host of a file tool, where it is not known: a Windows host when the path of the file, or the
	 * first path pattern, starts with a drive (<code>C:\</code>, <code>C:/</code>) or <code>\\server\share</code>, a
	 * Linux or UNIX host otherwise.
	 *
	 * @param arguments The arguments of the tool
	 * @return {@link DeviceKind#WINDOWS} or {@link DeviceKind#LINUX}
	 */
	public static DeviceKind hostTypeOf(final JsonNode arguments) {
		final JsonNode path = arguments.get(PATH);
		final String first = path == null || path.isNull() ? "" : path.asText().split(",")[0].trim();
		return FileHelper.parsePathPattern(windowsPath(first), DeviceKind.WINDOWS) == null
			? DeviceKind.LINUX
			: DeviceKind.WINDOWS;
	}

	/**
	 * A path of a Windows host with backslashes, as the sources take it: Windows takes forward slashes too.
	 */
	private static String windowsPath(final String path) {
		return path.replace('/', '\\');
	}

	/**
	 * Runs a tool.
	 *
	 * @param toolName  {@link #READ_FILE} or {@link #LIST_FILES}
	 * @param transport The file access to the host
	 * @param arguments The arguments of the tool, its parameters by name
	 * @param hostTime  Reads the current time of the host, in seconds since the epoch: the reference of the ages and of
	 *                  <code>modifiedSince</code>, read by {@link #LIST_FILES} only
	 * @param hostname  The hostname, for the logs
	 * @return the text of the file, or the table of the files
	 * @throws IOException              When an argument cannot be read, the host cannot be reached, or the file does
	 *                                  not exist or cannot be read
	 * @throws IllegalArgumentException When there is no path pattern or one is not absolute, maxSize is larger than
	 *                                  {@link #MAX_SIZE}, modifiedSince is lastPoll, or the tool is not a file tool
	 */
	public static ToolResult execute(
		final String toolName,
		final FileTransport transport,
		final JsonNode arguments,
		final LongSupplier hostTime,
		final String hostname
	) throws IOException {
		return switch (toolName) {
			case READ_FILE ->
				readFile(
					source(arguments, transport.hostType(), READ_FILE, ReadFileSource.class, PATH, "encoding", "maxSize"),
					transport,
					hostname
				);
			case LIST_FILES ->
				listFiles(
					source(
						arguments,
						transport.hostType(),
						LIST_FILES,
						ListFilesSource.class,
						PATH,
						"recursive",
						"maxDepth",
						"modifiedSince"
					),
					transport,
					hostTime,
					hostname
				);
			default -> throw new IllegalArgumentException("Unknown file tool: " + toolName);
		};
	}

	/**
	 * The source of a tool, read from its arguments as from a connector, so that its parameters take the same values
	 * (<code>2d</code>, <code>5MB</code>, comma-separated patterns). A blank argument is left out: the default applies.
	 * The paths of a Windows host take backslashes.
	 */
	private static <T extends Source> T source(
		final JsonNode arguments,
		final DeviceKind hostType,
		final String type,
		final Class<T> sourceClass,
		final String... parameters
	) throws IOException {
		final ObjectNode node = MAPPER.createObjectNode().put("type", type);
		for (final String parameter : parameters) {
			final JsonNode value = arguments.get(parameter);
			if (value == null || value.isNull() || value.asText().isBlank()) {
				continue;
			}
			if (PATH.equals(parameter) && DeviceKind.WINDOWS.equals(hostType)) {
				node.put(parameter, windowsPath(value.asText()));
			} else {
				node.set(parameter, value);
			}
		}
		return MAPPER.treeToValue(node, sourceClass);
	}

	/**
	 * Reads a file, at most {@link #MAX_SIZE} bytes. An empty text is an empty file: a file that does not exist is an
	 * error.
	 */
	private static ToolResult readFile(final ReadFileSource source, final FileTransport transport, final String hostname)
		throws IOException {
		if (source.getMaxSize() < 0 || source.getMaxSize() > MAX_SIZE) {
			throw new IllegalArgumentException("maxSize must be at most 64MB.");
		}
		final String text = check(FileSourceRunner.readFile(source, transport, transport.hostType(), null, 0, 0, hostname))
			.getText();
		if (text.isEmpty() && transport.read(source.getPath(), 0, 1).isEmpty()) {
			throw new FileNotFoundException("No such file: " + source.getPath());
		}
		return new ToolText(text);
	}

	/**
	 * Lists files, with their age on the current time of the host. No pattern, or a pattern that the source would skip,
	 * is an error.
	 */
	private static ToolResult listFiles(
		final ListFilesSource source,
		final FileTransport transport,
		final LongSupplier hostTime,
		final String hostname
	) throws IOException {
		if (source.getPath().isEmpty()) {
			throw new IllegalArgumentException("No path pattern.");
		}
		if (source.isModifiedSinceLastPoll()) {
			throw new IllegalArgumentException("modifiedSince: lastPoll needs the polls of a source. Give a duration.");
		}
		for (final String path : source.getPath()) {
			if (FileHelper.parsePathPattern(path, transport.hostType()) == null) {
				throw new IllegalArgumentException("Not an absolute path pattern: " + path);
			}
		}
		final long now = hostTime.getAsLong();
		final SourceResult result = check(
			FileSourceRunner.listFiles(source, transport, transport.hostType(), TimeUnit.SECONDS.toMillis(now), hostname)
		);
		final List<List<String>> rows = new ArrayList<>();
		for (final List<String> row : result.getTable()) {
			final List<String> isoRow = new ArrayList<>(row);
			for (final int column : TIME_COLUMNS) {
				isoRow.set(column, isoTime(row.get(column)));
			}
			final String lastModified = row.get(TIME_COLUMNS[0]);
			isoRow.add(lastModified.isEmpty() ? "" : String.valueOf(now - Long.parseLong(lastModified)));
			rows.add(isoRow);
		}
		return new ToolTable(LIST_FILES_TOOL_COLUMNS, rows);
	}

	/**
	 * A time of the <code>listFiles</code> source, in seconds since the epoch, in ISO 8601 UTC, which an assistant
	 * reads without converting it: <code>2026-12-11T00:12:30Z</code>. Empty when unknown.
	 */
	private static String isoTime(final String epochSeconds) {
		return epochSeconds.isEmpty() ? "" : Instant.ofEpochSecond(Long.parseLong(epochSeconds)).toString();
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
