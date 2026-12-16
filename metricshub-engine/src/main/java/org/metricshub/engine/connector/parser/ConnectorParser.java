package org.metricshub.engine.connector.parser;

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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.regex.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.helpers.FileHelper;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.connector.deserializer.ConnectorDeserializer;
import org.metricshub.engine.connector.deserializer.PostDeserializeHelper;
import org.metricshub.engine.connector.model.RawConnector;
import org.metricshub.engine.connector.model.common.EmbeddedFile;
import org.metricshub.engine.connector.update.AvailableSourceUpdate;
import org.metricshub.engine.connector.update.ConnectorUpdateChain;
import org.metricshub.engine.connector.update.MonitorTaskSourceDepUpdate;
import org.metricshub.engine.connector.update.PowerMeasurementStatusUpdate;
import org.metricshub.engine.connector.update.SurroundingSourceDepUpdate;

/**
 * Utility class for parsing connector files and creating Connector objects.
 */
@AllArgsConstructor
@Builder
@Data
@Slf4j
public class ConnectorParser {

	/**
	 * The deprecated <code>%{SUDO:command}</code> form of <code>${sudo::command}</code>, case-insensitive.
	 */
	private static final Pattern DEPRECATED_SUDO_PATTERN = Pattern.compile("%\\{sudo:", Pattern.CASE_INSENSITIVE);

	private ConnectorDeserializer deserializer;

	@Getter
	private AbstractNodeProcessor processor;

	private ConnectorUpdateChain connectorUpdateChain;

	/**
	 * Parsed parent connector files by absolute path, shared by the connectors of one library parse. {@code null}
	 * reads every parent again.
	 */
	private Map<Path, JsonNode> parentCache;

	/**
	 * Parses the given connector file into a {@link RawConnector}
	 * @param file connector file to be parsed
	 * @return a new {@link RawConnector} Object
	 * @throws IOException If an error occurs while reading or parsing the file.
	 */
	public RawConnector parseRaw(final File file) throws IOException {
		return parseRaw(file, false);
	}

	/**
	 * Parses the given connector file into a {@link RawConnector}
	 * @param file    connector file to be parsed
	 * @param patched whether the connector is flagged with {@code patched: true}, as a connector of the patch
	 *                directory is
	 * @return a new {@link RawConnector} Object
	 * @throws IOException If an error occurs while reading or parsing the file.
	 */
	public RawConnector parseRaw(final File file, final boolean patched) throws IOException {
		return parseRaw(deserializer.getMapper().readTree(file), file, patched);
	}

	/**
	 * Parses the given, already read, connector into a {@link RawConnector}
	 * @param connectorNode the connector read from its file, changed by the parse
	 * @param file          the connector file, which locates its parents and embedded files
	 * @param patched       whether the connector is flagged with {@code patched: true}, as a connector of the
	 *                      patch directory is
	 * @return a new {@link RawConnector} Object
	 * @throws IOException If an error occurs while reading a parent or an embedded file.
	 */
	public RawConnector parseRaw(final JsonNode connectorNode, final File file, final boolean patched)
		throws IOException {
		JsonNode node = connectorNode;

		Map<Integer, EmbeddedFile> embeddedFiles = null;

		// PRE-Processing
		if (processor != null) {
			final Map<URI, JsonNode> parents = new HashMap<>();
			final Path connectorDirectory = file.toPath().getParent();
			resolveParents(node, connectorDirectory.toUri(), parents);

			node = processor.process(node);

			final EmbeddedFilesResolver embeddedFilesResolver = new EmbeddedFilesResolver(
				node,
				connectorDirectory,
				parents.keySet()
			);
			embeddedFilesResolver.process();
			embeddedFiles = embeddedFilesResolver.collectEmbeddedFiles();
		}

		if (usesDeprecatedSudo(node, embeddedFiles)) {
			log.warn(
				"Connector {}: %{SUDO:command} is deprecated, replace \"%{SUDO:command} command\" with \"${sudo::command}\".",
				file.getName()
			);
		}

		// Flag the node before it is serialized, so the flag costs no extra YAML round trip
		if (patched && node instanceof ObjectNode objectNode) {
			objectNode.put("patched", true);
		}

		return new RawConnector(node, embeddedFiles);
	}

	/**
	 * Whether the connector, or one of its embedded files, writes the deprecated <code>%{SUDO:command}</code>.
	 *
	 * @param node          The connector node
	 * @param embeddedFiles The embedded files of the connector, or <code>null</code>
	 * @return <code>true</code> if a text holds it
	 */
	static boolean usesDeprecatedSudo(final JsonNode node, final Map<Integer, EmbeddedFile> embeddedFiles) {
		return (hasDeprecatedSudo(node) ||
			(embeddedFiles != null &&
				embeddedFiles.values()
					.stream()
					.anyMatch(embeddedFile -> DEPRECATED_SUDO_PATTERN.matcher(embeddedFile.getContentAsString()).find())));
	}

	/**
	 * Whether a text of the given node, or of its descendants, holds the deprecated <code>%{SUDO:command}</code>.
	 *
	 * @param node The connector node
	 * @return <code>true</code> if a text holds it
	 */
	private static boolean hasDeprecatedSudo(final JsonNode node) {
		if (node.isTextual()) {
			return DEPRECATED_SUDO_PATTERN.matcher(node.asText()).find();
		}
		for (final JsonNode child : node) {
			if (hasDeprecatedSudo(child)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Creates a new {@link ConnectorParser} with extends and constants
	 * {@link AbstractNodeProcessor}
	 *
	 * @param connectorDirectory The connector files directory.
	 * @return New instance of {@link ConnectorParser}.
	 */
	public static ConnectorParser withNodeProcessor(final Path connectorDirectory) {
		final ObjectMapper mapper = JsonHelper.buildYamlMapper();

		PostDeserializeHelper.addPostDeserializeSupport(mapper);

		return ConnectorParser.builder()
			.deserializer(new ConnectorDeserializer(mapper))
			.processor(NodeProcessorHelper.withExtendsAndConstantsProcessor(connectorDirectory, mapper))
			.build();
	}

	/**
	 * Creates a new {@link ConnectorParser} with extends and constants
	 * {@link AbstractNodeProcessor}
	 *
	 * @param connectorDirectory    The connector files directory.
	 * @param connectorVariables    Map of connector variables.
	 * @return New instance of {@link ConnectorParser}.
	 */
	public static ConnectorParser withNodeProcessor(
		final Path connectorDirectory,
		final Map<String, String> connectorVariables
	) {
		final ObjectMapper mapper = JsonHelper.buildYamlMapper();

		PostDeserializeHelper.addPostDeserializeSupport(mapper);

		return ConnectorParser.builder()
			.deserializer(new ConnectorDeserializer(mapper))
			.processor(
				NodeProcessorHelper.withExtendsAndConnectorVariableProcessor(connectorDirectory, mapper, connectorVariables)
			)
			.build();
	}

	/**
	 * Creates a new {@link ConnectorParser} with extends and constants
	 * {@link AbstractNodeProcessor} and with a {@link ConnectorUpdateChain}
	 *
	 * @param connectorDirectory The connector files directory.
	 * @return New instance of {@link ConnectorParser}.
	 */
	public static ConnectorParser withNodeProcessorAndUpdateChain(final Path connectorDirectory) {
		return withNodeProcessorAndUpdateChain(connectorDirectory, null);
	}

	/**
	 * Creates a new {@link ConnectorParser} with extends and constants
	 * {@link AbstractNodeProcessor} and with a {@link ConnectorUpdateChain}
	 *
	 * @param connectorDirectory The connector files directory.
	 * @param parentCache        The parsed parent connector files by absolute path, shared by the connectors of a
	 *                           library parse so that a parent is parsed once; {@code null} reads every parent again.
	 * @return New instance of {@link ConnectorParser}.
	 */
	public static ConnectorParser withNodeProcessorAndUpdateChain(
		final Path connectorDirectory,
		final Map<Path, JsonNode> parentCache
	) {
		final ObjectMapper mapper = JsonHelper.buildYamlMapper();

		PostDeserializeHelper.addPostDeserializeSupport(mapper);

		return ConnectorParser.builder()
			.deserializer(new ConnectorDeserializer(mapper))
			.processor(NodeProcessorHelper.withExtendsAndConstantsProcessor(connectorDirectory, mapper, parentCache))
			.connectorUpdateChain(createUpdateChain())
			.parentCache(parentCache)
			.build();
	}

	/**
	 * Create the update chain for this connector
	 *
	 * @return {@link ConnectorUpdateChain} instance
	 */
	public static ConnectorUpdateChain createUpdateChain() {
		final ConnectorUpdateChain availableSource = new AvailableSourceUpdate();
		final ConnectorUpdateChain surroundingSourceDepUpdate = new SurroundingSourceDepUpdate();
		final ConnectorUpdateChain monitorTaskSourceDepUpdate = new MonitorTaskSourceDepUpdate();
		final ConnectorUpdateChain powerMeasurementStatusUpdate = new PowerMeasurementStatusUpdate();

		// Create the chain
		availableSource.setNextUpdateChain(surroundingSourceDepUpdate);
		surroundingSourceDepUpdate.setNextUpdateChain(monitorTaskSourceDepUpdate);
		monitorTaskSourceDepUpdate.setNextUpdateChain(powerMeasurementStatusUpdate);

		return availableSource;
	}

	/**
	 * Resolve connector parent paths
	 *
	 * @param connector    The connector object as {@link JsonNode}
	 * @param connectorUri The connector directory
	 * @param parents      The parents map to resolve
	 * @throws IOException
	 */
	private void resolveParents(final JsonNode connector, final URI connectorUri, final Map<URI, JsonNode> parents)
		throws IOException {
		final ArrayNode extended = (ArrayNode) connector.get("extends");
		if (extended == null || extended.isNull() || extended.isEmpty()) {
			return;
		}

		final List<Entry<URI, JsonNode>> nextEntries = new ArrayList<>();
		Entry<URI, JsonNode> parentEntry;
		for (final JsonNode extendedNode : extended) {
			parentEntry = getConnectorParentEntry(connectorUri, extendedNode.asText());
			nextEntries.add(parentEntry);
			parents.put(parentEntry.getKey(), parentEntry.getValue());
		}

		for (Entry<URI, JsonNode> entry : nextEntries) {
			resolveParents(entry.getValue(), entry.getKey(), parents);
		}
	}

	/**
	 * Get a connector entry where the entry key is the connector path and the value
	 * is the connector as {@link JsonNode}
	 *
	 * @param connectorCurrentDir   The current directory of the connector which extends the parent
	 * @param connectorRelativePath The relative path of the connector parent
	 * @return a Map entry defining the path as key and the {@link JsonNode} parent connector as value
	 * @throws IOException
	 */
	private Entry<URI, JsonNode> getConnectorParentEntry(
		final URI connectorCurrentDir,
		final String connectorRelativePath
	) throws IOException {
		// Resolve the Path of the parent yaml file and normalize it
		final Path connectorCurrentDirPath = Paths.get(connectorCurrentDir);
		Path connectorPath = connectorCurrentDirPath.resolve(connectorRelativePath + ".yaml").normalize();

		if (Files.exists(connectorPath)) {
			return new AbstractMap.SimpleEntry<>(
				connectorPath.getParent().toUri(),
				ExtendsProcessor.readConnectorFile(deserializer.getMapper(), connectorPath, parentCache)
			);
		}

		// If the path is absolute, it should refer to a path within the "connectors" directory
		if (!connectorRelativePath.startsWith(".")) {
			final Path connectorsDirectoryPath = FileHelper.findConnectorsDirectory(connectorCurrentDir);
			if (connectorsDirectoryPath != null) {
				connectorPath = connectorsDirectoryPath.resolve(connectorRelativePath + ".yaml").normalize();
				if (Files.exists(connectorPath)) {
					return new AbstractMap.SimpleEntry<>(
						connectorPath.getParent().toUri(),
						ExtendsProcessor.readConnectorFile(deserializer.getMapper(), connectorPath, parentCache)
					);
				}
			}
		}

		throw new IllegalStateException("Cannot get parent entry for connector path: " + connectorRelativePath);
	}
}
