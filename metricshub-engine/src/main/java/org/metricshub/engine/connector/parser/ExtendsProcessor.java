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
import java.nio.file.Path;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NonNull;
import org.metricshub.engine.common.helpers.FileHelper;

/**
 * Represents a processor that merges extended connectors specified under the 'extends' section of the given JSON node.
 * This processor recursively merges extended connectors, applying the merging logic for arrays and objects.
 * The merged result is then passed to the next processor in the chain.
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class ExtendsProcessor extends AbstractNodeProcessor {

	/**
	 * The fields that say what a mapping reads, of which it has one at most.
	 */
	private static final List<String> MAPPING_SOURCES = List.of("forEachRowOf", "forEachEntryOf", "source");

	private static final String FOR_EACH_ENTRY_OF = "forEachEntryOf";
	private static final String FOR_EACH = "forEach";
	private static final String EXECUTE_FOR_EACH_ENTRY_OF = "executeForEachEntryOf";

	@NonNull
	private Path connectorDirectory;

	@NonNull
	private ObjectMapper mapper;

	/**
	 * Parsed connector files by absolute path, shared by the connectors of one library parse. {@code null} reads
	 * every file again.
	 */
	private Map<Path, JsonNode> fileCache;

	@Builder
	public ExtendsProcessor(
		@NonNull Path connectorDirectory,
		@NonNull ObjectMapper mapper,
		AbstractNodeProcessor next,
		Map<Path, JsonNode> fileCache
	) {
		super(next);
		this.connectorDirectory = connectorDirectory;
		this.mapper = mapper;
		this.fileCache = fileCache;
	}

	/**
	 * Reads a connector file, parsing it only once per cache.
	 *
	 * @param mapper    The mapper parsing the file
	 * @param file      The connector file
	 * @param fileCache The parsed files by absolute path, {@code null} to always parse the file
	 * @return a node the caller may modify: a copy of the cached node, which the merge of the extended connectors
	 *         would otherwise change for every later connector
	 * @throws IOException If the file cannot be read or parsed
	 */
	static JsonNode readConnectorFile(final ObjectMapper mapper, final Path file, final Map<Path, JsonNode> fileCache)
		throws IOException {
		if (fileCache == null) {
			return mapper.readTree(file.toFile());
		}
		final Path key = file.toAbsolutePath().normalize();
		JsonNode node = fileCache.get(key);
		if (node == null) {
			node = mapper.readTree(file.toFile());
			fileCache.put(key, node);
		}
		return node.deepCopy();
	}

	@Override
	public JsonNode processNode(JsonNode node) throws IOException {
		return doMerge(node);
	}

	/**
	 * Merge logic:<br>
	 * <ol>
	 *   <li>Merged extended connectors located under the extends section of the given node.</li>
	 *   <li>Once all the extended connectors are merged, merge the given JsonNode (node) with the extended connectors that have been merged.</li>
	 * </ol>
	 * <br>
	 * A recursive merge is applied for each extended connector because it can extend another connector too. That's why doMerge
	 * is called for each extended connector.
	 * @param node The JSON node to merge.
	 * @return The merged JSON node.
	 * @throws IOException If an I/O error occurs during merging.
	 */
	private JsonNode doMerge(JsonNode node) throws IOException {
		JsonNode extNode = node.get("extends");

		JsonNode result = node;
		if (extNode != null && extNode.isArray()) {
			final ArrayNode extNodeArray = (ArrayNode) extNode;
			final Iterator<JsonNode> iter = extNodeArray.iterator();

			JsonNode extended = null;
			if (iter.hasNext()) {
				extended = doMerge(getJsonNode(iter));
				while (iter.hasNext()) {
					final JsonNode extendedNext = doMerge(getJsonNode(iter));
					merge(extended, extendedNext);
				}
			}

			extNodeArray.removeAll();

			if (extended != null) {
				result = merge(extended, node);
			}
		}
		return result;
	}

	/**
	 * Gets the next JSON node from the iterator based on the connector directory.
	 *
	 * @param iter The iterator over a collection of JSON nodes.
	 * @return The next JSON node.
	 * @throws IOException If an I/O error occurs during node retrieval.
	 */
	private JsonNode getJsonNode(Iterator<JsonNode> iter) throws IOException {
		final String connectorRelativePath = iter.next().asText() + ".yaml";

		// If the path is absolute, it should refer to a path within the "connectors" directory
		if (!connectorRelativePath.startsWith(".")) {
			final Path connectorsDirectoryPath = FileHelper.findConnectorsDirectory(connectorDirectory.toUri());
			if (connectorsDirectoryPath != null) {
				final File connectorPathFile = connectorsDirectoryPath.resolve(connectorRelativePath).normalize().toFile();
				if (connectorPathFile != null && connectorPathFile.exists()) {
					return readConnectorFile(mapper, connectorPathFile.toPath(), fileCache);
				}
			}
		}

		Path connectorPath = connectorDirectory.resolve(connectorRelativePath).normalize();

		return readConnectorFile(mapper, connectorPath, fileCache);
	}

	/**
	 * Merge the given mainNode and updateNode.
	 * Merge strategy:<br>
	 * <ol>
	 *   <li>Arrays of objects are appended from <code>updateNode</code> to <code>mainNode</code>.</li>
	 *   <li>Arrays of simple values from <code>updateNode</code> erase the ones in <code>mainNode</code>.</li>
	 *   <li><code>updateNode</code> object values overwrite <code>mainNode</code> object values.<li>
	 *   <li>
	 *     <code>forEachRowOf</code>, <code>forEachEntryOf</code> and the legacy <code>source</code> are three spellings of
	 *     what a mapping reads: the one that a <code>mapping</code> of <code>updateNode</code> writes removes the others
	 *     from the same <code>mapping</code> of <code>mainNode</code>. So do the <code>forEach</code> and the
	 *     <code>executeForEachEntryOf</code> of a source.
	 *   </li>
	 * </ol>
	 *
	 * @param mainNode   The main JSON node to merge into.
	 * @param updateNode The update JSON node to merge.
	 * @return The merged JSON node.
	 */
	public static JsonNode merge(JsonNode mainNode, JsonNode updateNode) {
		final Iterator<String> fieldNames = updateNode.fieldNames();
		while (fieldNames.hasNext()) {
			String fieldName = fieldNames.next();
			JsonNode jsonNode = mainNode.get(fieldName);
			if (jsonNode != null && jsonNode.isArray() && updateNode.get(fieldName).isArray()) {
				// both JSON nodes are arrays
				mergeJsonArray(updateNode, fieldName, jsonNode);
			} else if (jsonNode != null && jsonNode.isObject()) {
				// both JSON nodes are objects, merge them
				final JsonNode update = updateNode.get(fieldName);
				// A connector that extends another one names the table of an inherited mapping with either spelling: the
				// merged mapping must not hold both. Only in a mapping: elsewhere they are names (a source, an attribute)
				if ("mapping".equals(fieldName)) {
					keepMappingSource((ObjectNode) jsonNode, update);
				}
				keepForEach((ObjectNode) jsonNode, update);
				merge(jsonNode, update);
			} else {
				if (mainNode instanceof ObjectNode objectNode) {
					// overwrite field
					JsonNode value = updateNode.get(fieldName);
					objectNode.set(fieldName, value);
				}
			}
		}
		return mainNode;
	}

	/**
	 * Removes from an inherited mapping what the mapping that extends it replaces: another spelling of its source, and,
	 * when that source is no longer an object, the fields that read the entries of an object.
	 *
	 * @param mapping The inherited mapping
	 * @param update  The mapping that extends it
	 */
	private static void keepMappingSource(final ObjectNode mapping, final JsonNode update) {
		final boolean entries = mapping.hasNonNull(FOR_EACH_ENTRY_OF);
		for (final String field : MAPPING_SOURCES) {
			if (update.hasNonNull(field)) {
				MAPPING_SOURCES.stream().filter(other -> !other.equals(field)).forEach(mapping::remove);
				if (!FOR_EACH_ENTRY_OF.equals(field)) {
					mapping.remove(List.of("entries", "entryAs"));
				}
				if (entries != FOR_EACH_ENTRY_OF.equals(field)) {
					// A condition on an entry is never true for a row, nor the reverse
					mapping.remove("where");
				}
			}
		}
	}

	/**
	 * Removes from an inherited source the other spelling of what it runs for: <code>forEach</code> and
	 * <code>executeForEachEntryOf</code> replace each other. A <code>forEach</code> on another source is another one: its
	 * path and its condition are not inherited.
	 *
	 * @param source The inherited source, or any other object
	 * @param update The source that extends it
	 */
	private static void keepForEach(final ObjectNode source, final JsonNode update) {
		// Both are in an object that has a type: the ones of a map of sources are names
		if (!source.path("type").isTextual()) {
			return;
		}
		if (update.hasNonNull(FOR_EACH)) {
			source.remove(EXECUTE_FOR_EACH_ENTRY_OF);
			final JsonNode in = update.get(FOR_EACH).get("in");
			if (in != null && source.get(FOR_EACH) instanceof ObjectNode forEach && !in.equals(forEach.get("in"))) {
				forEach.remove(List.of("entries", "entryAs", "where"));
			}
		} else if (update.hasNonNull(EXECUTE_FOR_EACH_ENTRY_OF)) {
			source.remove(FOR_EACH);
		}
	}

	/**
	 * Merges JSON arrays based on specific conditions.
	 *
	 * @param updateNode The update JSON node containing the array to merge.
	 * @param fieldName  The name of the field representing the array.
	 * @param jsonNode   The main JSON node containing the array to merge into.
	 */
	private static void mergeJsonArray(JsonNode updateNode, String fieldName, JsonNode jsonNode) {
		ArrayNode mainArray = (ArrayNode) jsonNode;
		ArrayNode extendedArray = (ArrayNode) updateNode.get(fieldName);

		if (mainArray.size() != 0 && mainArray.get(0).isObject()) {
			// Array of objects gets merged (appended)
			for (int i = 0; i < extendedArray.size(); i++) {
				mainArray.add(extendedArray.get(i));
			}
		} else {
			// Simple array gets overwritten
			mainArray.removeAll();
			mainArray.addAll(extendedArray);
		}
	}
}
