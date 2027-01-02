package org.metricshub.engine.connector.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.monitor.StandardMonitorJob;
import org.metricshub.engine.connector.model.monitor.task.source.Source;

class SourceKeyProcessorTest {

	@Test
	void testProcess() throws IOException {
		final Path yamlTestPath = Paths.get("src", "test", "resources", "test-files", "processor");
		final Map<String, Connector> connectors = new ConnectorStore(yamlTestPath).getStore();

		final Connector connector = connectors.get("Connector");
		final StandardMonitorJob monitorJob = (StandardMonitorJob) connector.getMonitors().get("system");
		final Map<String, Source> discoverySources = monitorJob.getDiscovery().getSources();
		assertEquals("${source::monitors.system.discovery.sources.source_1}", discoverySources.get("source_1").getKey());
		assertEquals("${source::monitors.system.discovery.sources.source_2}", discoverySources.get("source_2").getKey());
		final Map<String, Source> collectSources = monitorJob.getCollect().getSources();
		assertEquals("${source::monitors.system.collect.sources.source_1}", collectSources.get("source_1").getKey());
		assertEquals("${source::monitors.system.collect.sources.source_2}", collectSources.get("source_2").getKey());
		final Map<String, Source> toolSources = connector.getTools().get("listSystems").getSources();
		assertEquals("${source::tools.listSystems.sources.systems}", toolSources.get("systems").getKey());
	}

	@Test
	void testRejectsADottedToolName() throws IOException {
		final JsonNode node = new ObjectMapper(new YAMLFactory()).readTree(
			"tools:\n  disk.list:\n    sources:\n      rows:\n        type: http\n"
		);

		final IOException exception = assertThrows(IOException.class, () -> new SourceKeyProcessor().process(node));

		assertTrue(exception.getMessage().contains("disk.list"), exception.getMessage());
	}

	@Test
	void testForEachRowOfBecomesTheSourceOfTheMapping() throws IOException {
		final JsonNode node = new ObjectMapper(new YAMLFactory()).readTree("""
			monitors:
			  disk:
			    discovery:
			      mapping:
			        forEachRowOf: ${source::beforeAll.rows}
			        source: ~
			        prepare:
			          input: ${source::monitors.disk.collect.sources.smart}
			  memory:
			    simple:
			      mapping:
			        forEachRowOf: modules
			  cpu:
			    simple:
			      mapping:
			        attributes:
			          id: cpu
			""");

		new SourceKeyProcessor().process(node);

		// forEachRowOf stays as written, and is the source of the mapping. The input of prepare is as written too
		final JsonNode discovery = node.at("/monitors/disk/discovery/mapping");
		assertEquals("${source::beforeAll.rows}", discovery.get("forEachRowOf").asText());
		assertEquals("${source::beforeAll.rows}", discovery.get("source").asText());
		assertEquals("${source::monitors.disk.collect.sources.smart}", discovery.at("/prepare/input").asText());

		// A name is no reference, and does not become one: the load check refuses it
		assertEquals("modules", node.at("/monitors/memory/simple/mapping/source").asText());

		assertFalse(node.at("/monitors/cpu/simple/mapping").has("source"));
	}

	@Test
	void testRejectsForEachRowOfWithSource() throws IOException {
		final JsonNode node = new ObjectMapper(new YAMLFactory()).readTree("""
			monitors:
			  disk:
			    discovery:
			      sources:
			        rows:
			          type: http
			      mapping:
			        forEachRowOf: ${source::monitors.disk.discovery.sources.rows}
			        source: ${source::monitors.disk.discovery.sources.rows}
			""");

		final IOException exception = assertThrows(IOException.class, () -> new SourceKeyProcessor().process(node));

		assertEquals(
			"monitors.disk.discovery.mapping sets both forEachRowOf and source: write forEachRowOf alone",
			exception.getMessage()
		);
	}

	@Test
	void testForEachEntryOfIsTheSourceOfTheMapping() throws IOException {
		final ObjectMapper yaml = new ObjectMapper(new YAMLFactory());
		final JsonNode node = yaml.readTree("monitors: { disk: { simple: { mapping: { forEachEntryOf: doc } } } }");
		new SourceKeyProcessor().process(node);
		assertEquals("doc", node.at("/monitors/disk/simple/mapping/source").asText());
		assertEquals("doc", node.at("/monitors/disk/simple/mapping/forEachEntryOf").asText());

		final JsonNode both = yaml.readTree(
			"monitors: { disk: { simple: { mapping: { forEachEntryOf: doc, forEachRowOf: rows } } } }"
		);
		assertEquals(
			"monitors.disk.simple.mapping sets both forEachRowOf and forEachEntryOf: write forEachRowOf alone",
			assertThrows(IOException.class, () -> new SourceKeyProcessor().process(both)).getMessage()
		);
	}
}
