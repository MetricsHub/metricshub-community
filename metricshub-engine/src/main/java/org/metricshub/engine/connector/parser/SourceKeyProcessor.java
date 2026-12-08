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
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Map.Entry;
import java.util.Set;

/**
 * Processes source keys in a given JSON node structure. This processor modifies the input JSON node by
 * adding a "key" field to the source nodes. It is designed to work within a chain of node processors,
 * handling specific node transformations related to source keys.
 *
 * <br>The processor handles these parts of the node structure:
 * <ul>
 *   <li>
 *    Pre-nodes: Adds a "key" to each source node under "beforeAll" or "afterAll" based on the source name.
 *    E.g. <strong>${source::beforeAll.source_1}</strong> or <strong>${source::afterAll.source_1}</strong>
 *   </li>
 *   <li>
 *    Monitor nodes: For specified monitor job types ("discovery", "collect", "simple"), adds a "key" to
 *    each source node under "monitors" based on the monitor name, job type, and source name.
 *    E.g. <strong>${source::monitors.system.collect.sources.source_1}</strong>.
 *   </li>
 *   <li>
 *    Mapping nodes: the mapping of such a monitor job names sources: a source of its job by its name, any source
 *    by its reference. The key of the source that <code>forEachRowOf</code> names becomes the <code>source</code> of
 *    the mapping, and the key of the source that <code>prepare.input</code> names replaces it.
 *   </li>
 *   <li>
 *    Tool nodes: Adds a "key" to each source node under "tools" based on the tool name and the source name.
 *    E.g. <strong>${source::tools.myTool.sources.source_1}</strong>. A tool name that contains a dot is rejected.
 *   </li>
 * </ul>
 *
 * <p>This class extends {@link AbstractNodeProcessor}, allowing for chain-of-responsibility pattern implementation.</p>
 */
public class SourceKeyProcessor extends AbstractNodeProcessor {

	/**
	 * The source's key property
	 */
	private static final String SOURCE_KEY_PROPERTY = "key";

	/**
	 * Known monitor job type: discovery, collect and simple
	 */
	private static final Set<String> MONITOR_JOB_TYPES;

	static {
		final Set<String> monitorJobTypes = new LinkedHashSet<>();
		monitorJobTypes.addAll(Set.of("discovery", "collect", "simple"));
		MONITOR_JOB_TYPES = monitorJobTypes;
	}

	/**
	 * Constructs a SourceKeyProcessor with a next processor.
	 */
	public SourceKeyProcessor(AbstractNodeProcessor next) {
		super(next);
	}

	/**
	 * Constructs a SourceKeyProcessor without a next processor.
	 */
	public SourceKeyProcessor() {
		this(null);
	}

	@Override
	protected JsonNode processNode(JsonNode node) throws IOException {
		processSurroundingNode("beforeAll", node);
		processSurroundingNode("afterAll", node);

		// Attempt to get the "monitors" node
		final JsonNode monitorsNode = node.get("monitors");
		// Make sure the node is available
		if (monitorsNode != null && !monitorsNode.isNull()) {
			// Traverse the monitors until the source nodes and set the key of each source node
			for (final Entry<String, JsonNode> monitorEntry : monitorsNode.properties()) {
				final String monitorName = monitorEntry.getKey();
				for (final Entry<String, JsonNode> monitorJobEntry : monitorEntry.getValue().properties()) {
					final String monitorJobType = monitorJobEntry.getKey();
					// Make sure the node is a monitor job node (discovery, collect, simple)
					if (MONITOR_JOB_TYPES.contains(monitorJobType)) {
						final String keyFormat = String.format(
							"${source::monitors.%s.%s.sources.%%s}",
							monitorName,
							monitorJobType
						);
						setSourceKeys(monitorJobEntry.getValue().get("sources"), keyFormat);
						setMappingKeys(
							monitorJobEntry.getValue().get("mapping"),
							keyFormat,
							String.format("monitors.%s.%s.mapping", monitorName, monitorJobType)
						);
					}
				}
			}
		}

		// Tool nodes: ${source::tools.<tool>.sources.<source>}
		final JsonNode toolsNode = node.get("tools");
		if (toolsNode != null && !toolsNode.isNull()) {
			for (final Entry<String, JsonNode> toolEntry : toolsNode.properties()) {
				final String toolName = toolEntry.getKey();
				if (toolName.contains(".")) {
					// The dot separates the segments of a source reference: a dotted tool name cannot be told
					// apart from the "sources" or "result" segment that follows it
					throw new IOException(
						String.format("Tool name '%s' contains a dot, which source references reserve as a separator", toolName)
					);
				}
				setSourceKeys(toolEntry.getValue().get("sources"), String.format("${source::tools.%s.sources.%%s}", toolName));
			}
		}
		return node;
	}

	/**
	 * Sets the "key" property of each source node under the given sources node.
	 *
	 * @param sourcesNode The node holding the sources by name, possibly {@code null}
	 * @param keyFormat   The format of the key, with one {@code %s} for the source name
	 */
	private static void setSourceKeys(final JsonNode sourcesNode, final String keyFormat) {
		if (sourcesNode == null || sourcesNode.isNull()) {
			return;
		}
		sourcesNode.properties()
			.forEach(
				(Entry<String, JsonNode> sourceEntry) -> ((ObjectNode) sourceEntry.getValue()).set(
					SOURCE_KEY_PROPERTY,
					new TextNode(String.format(keyFormat, sourceEntry.getKey()))
				)
			);
	}

	/**
	 * Replaces the sources that the mapping of a job reads with their keys: <code>forEachRowOf</code> gives the
	 * <code>source</code> of the mapping (and stays as written), <code>prepare.input</code> becomes the key. Each is the
	 * name of a source of the job, or the reference (<code>${source::...}</code>) of any source of the connector. A
	 * name that is no source of the job gives a key that matches no source.
	 *
	 * @param mappingNode The mapping of the job, possibly {@code null}
	 * @param keyFormat   The format of the key of a source of the job, with one {@code %s} for the source name
	 * @param location    Where the mapping is, e.g. <code>monitors.cpu.discovery.mapping</code>
	 * @throws IOException when the mapping sets both <code>forEachRowOf</code> and <code>source</code>
	 */
	private static void setMappingKeys(final JsonNode mappingNode, final String keyFormat, final String location)
		throws IOException {
		if (!(mappingNode instanceof ObjectNode mapping)) {
			return;
		}
		if (mapping.hasNonNull("forEachRowOf")) {
			if (mapping.hasNonNull("source")) {
				throw new IOException(
					String.format("%s sets both forEachRowOf and source: write forEachRowOf alone", location)
				);
			}
			mapping.put("source", sourceKey(mapping.get("forEachRowOf"), keyFormat));
		}
		if (mapping.get("prepare") instanceof ObjectNode prepare && prepare.hasNonNull("input")) {
			prepare.put("input", sourceKey(prepare.get("input"), keyFormat));
		}
	}

	/**
	 * @param node      The node that names a source: the name of a source of the job, or a reference
	 *                  (<code>${source::...}</code>), which the {@link ReferenceResolverProcessor} has completed
	 * @param keyFormat The format of the key of a source of the job, with one {@code %s} for the source name
	 * @return the key of the source, trimmed: of the named source of the job, or the reference as it is, for the load
	 *         check to tell whether it is exactly one. A source may be named 1, which YAML reads as a number: its text
	 *         is the name
	 */
	private static String sourceKey(final JsonNode node, final String keyFormat) {
		final String written = node.asText().trim();
		return written.contains("${source::") ? written : String.format(keyFormat, written);
	}

	/**
	 * Processes the surrounding node of the given JSON node e.g. beforeAll and afterAll node, by adding a "key" property.
	 *
	 * @param nodeKey The key of the surrounding node
	 * @param node    The JSON node
	 */
	private void processSurroundingNode(final String nodeKey, final JsonNode node) {
		// Get the surrounding  JSON node e.g. beforeAll or afterAll
		final JsonNode surroundingNode = node.get(nodeKey);
		if (surroundingNode != null && !surroundingNode.isNull()) {
			// Loop over the source nodes and set the key property on each source node
			surroundingNode.properties().forEach((Entry<String, JsonNode> sourceNodeEntry) -> {
				final String sourceName = sourceNodeEntry.getKey();
				final JsonNode sourceNode = sourceNodeEntry.getValue();
				final ObjectNode sourceObjectNode = (ObjectNode) sourceNode;
				sourceObjectNode.set(SOURCE_KEY_PROPERTY, new TextNode(String.format("${source::%s.%s}", nodeKey, sourceName)));
			});
		}
	}
}
