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
	void testMappingNamesAndReferencesBecomeTheKeysOfTheSources() throws IOException {
		final JsonNode node = new ObjectMapper(new YAMLFactory()).readTree("""
			monitors:
			  disk:
			    discovery:
			      sources:
			        source(1):
			          type: http
			      mapping:
			        forEachRowOf: " source(1) "
			        source: ~
			    collect:
			      sources:
			        smart:
			          type: http
			      mapping:
			        prepare:
			          input: " smart "
			          script: "{ errors[$1] = $2 }"
			  memory:
			    simple:
			      mapping:
			        forEachRowOf: modules
			        prepare:
			          script: "{ n++ }"
			  fan:
			    simple:
			      mapping:
			        forEachRowOf: 1
			  psu:
			    simple:
			      mapping:
			        forEachRowOf: " ${source::beforeAll.rows} "
			        prepare:
			          input: ${source::monitors.disk.collect.sources.smart}
			          script: "{ n++ }"
			  cpu:
			    simple:
			      mapping:
			        attributes:
			          id: cpu
			""");

		new SourceKeyProcessor().process(node);

		// forEachRowOf stays as written, the source of the mapping is the key of that source of the job
		final JsonNode discovery = node.at("/monitors/disk/discovery/mapping");
		assertEquals(" source(1) ", discovery.get("forEachRowOf").asText());
		assertEquals("${source::monitors.disk.discovery.sources.source(1)}", discovery.get("source").asText());

		final JsonNode prepare = node.at("/monitors/disk/collect/mapping/prepare");
		assertEquals("${source::monitors.disk.collect.sources.smart}", prepare.get("input").asText());
		assertEquals("{ errors[$1] = $2 }", prepare.get("script").asText());
		assertFalse(node.at("/monitors/disk/collect/mapping").has("source"));

		// A name that is no source of the job gives a key all the same: the load check finds no such source
		final JsonNode simple = node.at("/monitors/memory/simple/mapping");
		assertEquals("${source::monitors.memory.simple.sources.modules}", simple.get("source").asText());
		assertFalse(simple.get("prepare").has("input"));

		// A source named 1, which YAML reads as a number
		assertEquals("${source::monitors.fan.simple.sources.1}", node.at("/monitors/fan/simple/mapping/source").asText());

		// A reference names any source of the connector: it is the key
		final JsonNode referenced = node.at("/monitors/psu/simple/mapping");
		assertEquals("${source::beforeAll.rows}", referenced.get("source").asText());
		assertEquals("${source::monitors.disk.collect.sources.smart}", referenced.at("/prepare/input").asText());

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
			        forEachRowOf: rows
			        source: ${source::monitors.disk.discovery.sources.rows}
			""");

		final IOException exception = assertThrows(IOException.class, () -> new SourceKeyProcessor().process(node));

		assertEquals(
			"monitors.disk.discovery.mapping sets both forEachRowOf and source: write forEachRowOf alone",
			exception.getMessage()
		);
	}
}
