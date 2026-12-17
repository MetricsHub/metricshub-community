package org.metricshub.agent.deserialization;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Agent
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

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonStreamContext;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.io.IOException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.agent.config.ResourceConfig;
import org.metricshub.agent.helper.ConfigHelper;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.connector.deserializer.PostDeserializeHelper;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ContentTypeFinding;
import org.metricshub.engine.connector.model.monitor.MonitorJob;
import org.metricshub.engine.connector.parser.ConnectorParser;
import org.metricshub.engine.connector.parser.ConnectorStoreComposer;
import org.metricshub.engine.connector.parser.ReferenceResolverProcessor;
import org.metricshub.engine.connector.parser.SourceKeyProcessor;
import org.metricshub.engine.connector.update.ConnectorUpdateChain;
import org.metricshub.engine.connector.update.ContentTypeCheck;

/**
 * Custom JSON deserializer for mapping monitor jobs from JSON to a {@code Map<String, MonitorJob>} using Jackson.
 */
@Slf4j
public class MonitorJobsDeserializer extends JsonDeserializer<Map<String, MonitorJob>> {

	/**
	 * ObjectMapper for JSON deserialization.
	 */
	public static final ObjectMapper OBJECT_MAPPER = newObjectMapper();

	/**
	 * Deserialization attribute that makes the monitors that break the strict content types fail the deserialization,
	 * instead of being skipped: set by the validation of a configuration, never at startup.
	 */
	public static final String STRICT_CONTENT_TYPES = "metricshub.strictContentTypes";

	private static final String MONITORS_PREFIX = "monitors.";

	/**
	 * What follows the name of a monitor in the location of a finding: its jobs, and its keys.
	 */
	private static final Set<String> JOBS = Set.of("simple", "discovery", "collect", "keys");

	@Override
	public Map<String, MonitorJob> deserialize(JsonParser parser, DeserializationContext context) throws IOException {
		if (parser == null) {
			return new HashMap<>();
		}

		final JsonNode jsonNode = parser.readValueAs(JsonNode.class);

		if (jsonNode == null) {
			return new HashMap<>();
		}

		// Resolve relative source references through the ReferenceResolverProcessor
		final JsonNode monitorsNode = new ReferenceResolverProcessor(new SourceKeyProcessor()).process(
			JsonNodeFactory.instance.objectNode().set("monitors", jsonNode)
		);

		// Parse the connector like it is done by the engine for regular connectors
		final Connector connector = JsonHelper.deserialize(OBJECT_MAPPER, monitorsNode, Connector.class);

		// Create the update chain like it is actually done by the engine
		final ConnectorUpdateChain connectorUpdateChain = ConnectorParser.createUpdateChain();

		// Run the update chain
		if (connectorUpdateChain != null) {
			connectorUpdateChain.update(connector);
		}

		// Here we are going to get the parsing context to get the parent object (ResourceConfig)
		// Once the parent is retrieved, the connector is set in this parent instance.
		// This connector will be used later by the engine to run the monitor jobs
		final JsonStreamContext parsingContext = parser.getParsingContext();
		final Object parent = parsingContext.getCurrentValue();
		final String connectorId = "(monitors of resource " + resourceName(parsingContext) + ")";

		// The validation of a configuration rejects it, the agent starts without these monitors
		if (context != null && Boolean.TRUE.equals(context.getAttribute(STRICT_CONTENT_TYPES))) {
			ContentTypeCheck.validate(connector, connectorId);
		} else {
			skipWhatBreaksTheContentTypes(connector, connectorId);
		}
		ConnectorStoreComposer.emptyDefaultRightLines(connector, connectorId).forEach(log::warn);

		((ResourceConfig) parent).setConnector(connector);

		return connector.getMonitors();
	}

	/**
	 * Removes the monitors that break the strict content types (#1560), as a connector that breaks them does not load:
	 * each finding is logged at ERROR, and the other monitors of the resource load. The check runs again after each
	 * removal, so that a monitor that reads a source of a removed one is removed too. A finding of no monitor removes
	 * every monitor of the resource.
	 *
	 * @param connector   The monitors of the resource, as a connector, after the update chain
	 * @param connectorId The identifier of the monitors in the findings and the logs
	 */
	private static void skipWhatBreaksTheContentTypes(final Connector connector, final String connectorId) {
		final Map<String, MonitorJob> monitors = connector.getMonitors();
		final Set<String> skipped = new TreeSet<>();
		List<ContentTypeFinding> findings = ContentTypeCheck.check(connector, connectorId);
		while (!findings.isEmpty()) {
			ContentTypeCheck.log(findings);
			final Set<String> named = findings.stream()
				.map(finding -> monitorOf(finding, monitors.keySet()))
				.filter(Objects::nonNull)
				.collect(Collectors.toSet());
			if (named.isEmpty()) {
				skipped.addAll(monitors.keySet());
				monitors.clear();
				break;
			}
			skipped.addAll(named);
			monitors.keySet().removeAll(named);
			findings = ContentTypeCheck.check(connector, connectorId);
		}

		if (!skipped.isEmpty()) {
			log.error(
				"Connector {} - Skipped the monitors {}: they break the strict content types, or read a source of a monitor that does.",
				connectorId,
				skipped
			);
		}
	}

	/**
	 * The monitor the finding is in. A finding of a mapping or of the keys of a job is located in its monitor, and its
	 * source is the one the mapping reads, which may be of another monitor. A finding of a source is located in a field
	 * of that source, whose key names its monitor. A monitor name may hold dots (<code>foo</code> and
	 * <code>foo.bar</code>): the name is followed by a job, and the longest name wins.
	 *
	 * @param finding The finding
	 * @param names   The names of the monitors
	 * @return the name of the monitor, or <code>null</code> when the finding is in none
	 */
	private static String monitorOf(final ContentTypeFinding finding, final Set<String> names) {
		final String path = finding.location().startsWith(MONITORS_PREFIX)
			? finding.location()
			: finding.sourceKey().replaceFirst("^\\$\\{source::", "");
		return names.stream().filter(name -> path.startsWith(MONITORS_PREFIX + name + ".")).filter(name -> {
			final String job = path.substring(MONITORS_PREFIX.length() + name.length() + 1).split("\\.", 2)[0];
			return JOBS.contains(job.toLowerCase(Locale.ROOT));
		}).max(Comparator.comparingInt(String::length)).orElse(null);
	}

	/**
	 * The name of the resource whose monitors are read: its key in the <code>resources</code> it is in.
	 *
	 * @param parsingContext The parsing context of the resource
	 * @return the name of the resource, or <code>null</code> when it is not known
	 */
	private static String resourceName(final JsonStreamContext parsingContext) {
		final JsonStreamContext resources = parsingContext.getParent();
		return resources != null ? resources.getCurrentName() : null;
	}

	/**
	 * Create a new ObjectMapper for {@link Connector} deserialization
	 *
	 * @return {@link ObjectMapper}
	 */
	private static ObjectMapper newObjectMapper() {
		final ObjectMapper objectMapper = ConfigHelper.newObjectMapper();

		// Post deserialize support creates a task after the initial connector deserialization
		// to update the connector information such as the references that are used later by the update chain
		// in order to create the source dependency tree that the engine uses to process the sources
		// a certain order.
		PostDeserializeHelper.addPostDeserializeSupport(objectMapper);

		return objectMapper;
	}
}
