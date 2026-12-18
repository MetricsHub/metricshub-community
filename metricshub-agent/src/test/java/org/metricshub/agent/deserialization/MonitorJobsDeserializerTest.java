package org.metricshub.agent.deserialization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.agent.helper.TestConstants.COPY_SOURCE_KEY;
import static org.metricshub.agent.helper.TestConstants.COPY_SOURCE_REF;
import static org.metricshub.agent.helper.TestConstants.COPY_SOURCE_TYPE;
import static org.metricshub.agent.helper.TestConstants.GRAFANA_DB_STATE_METRIC;
import static org.metricshub.agent.helper.TestConstants.GRAFANA_HEALTH_SOURCE_KEY;
import static org.metricshub.agent.helper.TestConstants.GRAFANA_HEALTH_SOURCE_REF;
import static org.metricshub.agent.helper.TestConstants.GRAFANA_MONITOR_JOB_KEY;
import static org.metricshub.agent.helper.TestConstants.HTTP_ACCEPT_HEADER;
import static org.metricshub.agent.helper.TestConstants.HTTP_KEY_TYPE;
import static org.metricshub.agent.helper.TestConstants.HTTP_SERVICE_URL;
import static org.metricshub.agent.helper.TestConstants.ID_ATTRIBUTE_KEY;
import static org.metricshub.agent.helper.TestConstants.SERVICE_VERSION;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.DEFAULT_KEYS;
import static org.mockito.Mockito.doReturn;

import com.fasterxml.jackson.core.json.JsonReadContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.config.ResourceConfig;
import org.metricshub.agent.helper.ConfigHelper;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.common.helpers.ResourceHelper;
import org.metricshub.engine.connector.model.common.HttpMethod;
import org.metricshub.engine.connector.model.common.ResultContent;
import org.metricshub.engine.connector.model.monitor.MonitorJob;
import org.metricshub.engine.connector.model.monitor.SimpleMonitorJob;
import org.metricshub.engine.connector.model.monitor.StandardMonitorJob;
import org.metricshub.engine.connector.model.monitor.task.Mapping;
import org.metricshub.engine.connector.model.monitor.task.Simple;
import org.metricshub.engine.connector.model.monitor.task.source.CopySource;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.compute.ToTable;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class MonitorJobsDeserializerTest {

	@Mock
	private YAMLParser yamlParserMock;

	@Mock
	private JsonReadContext jsonReadContext;

	@Test
	void testDeserializeNullParser() throws IOException {
		assertEquals(Collections.emptyMap(), new MonitorJobsDeserializer().deserialize(null, null));
	}

	@Test
	void testDeserialize() throws IOException {
		doReturn(
			ConfigHelper.newObjectMapper()
				.readTree(ResourceHelper.getResourceAsString("/data/monitors.yaml", MonitorJobsDeserializerTest.class))
		).when(yamlParserMock).readValueAs(JsonNode.class);

		doReturn(jsonReadContext).when(yamlParserMock).getParsingContext();

		final ResourceConfig resourceConfig = ResourceConfig.builder().build();

		doReturn(resourceConfig).when(jsonReadContext).getCurrentValue();

		final Map<String, String> attributes = new LinkedHashMap<>();
		attributes.put(ID_ATTRIBUTE_KEY, "$1");
		attributes.put(SERVICE_VERSION, "$3");

		final Map<String, Source> sources = new LinkedHashMap<>();

		sources.put(
			GRAFANA_HEALTH_SOURCE_KEY,
			HttpSource.builder()
				.header(HTTP_ACCEPT_HEADER)
				.method(HttpMethod.GET)
				.resultContent(ResultContent.BODY)
				.url(HTTP_SERVICE_URL)
				.key(GRAFANA_HEALTH_SOURCE_REF)
				.type(HTTP_KEY_TYPE)
				.computes(List.of(ToTable.builder().type("toTable").build()))
				.build()
		);

		final CopySource copySource = CopySource.builder()
			.type(COPY_SOURCE_TYPE)
			.from(GRAFANA_HEALTH_SOURCE_REF)
			.key(COPY_SOURCE_REF)
			.build();
		copySource.setReferences(Set.of(GRAFANA_HEALTH_SOURCE_REF));
		sources.put(COPY_SOURCE_KEY, copySource);

		final Simple simple = Simple.builder()
			.sources(sources)
			.mapping(
				Mapping.builder()
					.source(GRAFANA_HEALTH_SOURCE_REF)
					.attributes(attributes)
					.metrics(Map.of(GRAFANA_DB_STATE_METRIC, "$2"))
					.build()
			)
			.build();

		simple.setSourceDep(List.of(Set.of(GRAFANA_HEALTH_SOURCE_KEY), Set.of(COPY_SOURCE_KEY)));

		final SimpleMonitorJob simpleMonitorJobExpected = SimpleMonitorJob.simpleBuilder()
			.keys(DEFAULT_KEYS)
			.simple(simple)
			.metrics(new HashMap<>())
			.build();
		// removalDelay: 1h
		simpleMonitorJobExpected.setRemovalDelay(3600L);
		final Map<String, SimpleMonitorJob> expected = Map.of(GRAFANA_MONITOR_JOB_KEY, simpleMonitorJobExpected);

		final Map<String, MonitorJob> result = new MonitorJobsDeserializer().deserialize(yamlParserMock, null);

		assertEquals(expected, result);
		assertNotNull(resourceConfig.getConnector());
	}

	@Test
	void testDeserializeSkipsTheMonitorsThatBreakTheContentTypes() throws IOException {
		// The mapping of power_cooling reads the snmpGet text as a table (#1852): only this monitor is skipped, the
		// other monitor of the resource and the other resource load, and so does the configuration
		final AgentConfig agentConfig = JsonHelper.deserialize(ConfigHelper.newObjectMapper(), new ByteArrayInputStream("""
			resources:
			  power-cooling:
			    attributes:
			      host.name: e01
			      host.type: other
			    monitors:
			      power_cooling:
			        simple:
			          sources:
			            PowerCooling:
			              type: snmpGet
			              oid: 1.3.6.1.4.1.534.6.6.7.6.5.1.4.0.9
			          mapping:
			            source: ${source::PowerCooling}
			            attributes:
			              id: power-cooling-prod
			            metrics:
			              cooling.power: $1
			      power_cooling_table:
			        simple:
			          sources:
			            PowerCooling:
			              type: snmpGet
			              oid: 1.3.6.1.4.1.534.6.6.7.6.5.1.4.0.9
			              output: table
			          mapping:
			            source: ${source::PowerCooling}
			            attributes:
			              id: power-cooling-prod
			            metrics:
			              cooling.power: $1
			  other-host:
			    attributes:
			      host.name: e02
			      host.type: other
			""".getBytes(StandardCharsets.UTF_8)), AgentConfig.class);

		final ResourceConfig resource = agentConfig.getResources().get("power-cooling");
		assertEquals(Set.of("power_cooling_table"), resource.getMonitors().keySet());
		assertEquals(Set.of("power_cooling_table"), resource.getConnector().getMonitors().keySet());
		assertNotNull(agentConfig.getResources().get("other-host"));
	}

	@Test
	void testDeserializeSkipsTheMonitorWhoseMappingReadsTheTextOfAnotherMonitor() throws IOException {
		// The mapping of consumer reads the http text of producer as a table: only consumer is skipped
		doReturn(ConfigHelper.newObjectMapper().readTree("""
			producer:
			  simple:
			    sources:
			      health:
			        type: http
			        url: https://localhost/api/health
			    mapping:
			      attributes:
			        id: grafana
			consumer:
			  simple:
			    sources:
			      health:
			        type: http
			        url: https://localhost/api/health
			        computes:
			        - type: toTable
			    mapping:
			      source: ${source::monitors.producer.simple.sources.health}
			      attributes:
			        id: $1
			""")).when(yamlParserMock).readValueAs(JsonNode.class);
		doReturn(jsonReadContext).when(yamlParserMock).getParsingContext();
		doReturn(ResourceConfig.builder().build()).when(jsonReadContext).getCurrentValue();

		assertEquals(Set.of("producer"), new MonitorJobsDeserializer().deserialize(yamlParserMock, null).keySet());
	}

	@Test
	void testDeserializeSkipsOnlyTheMonitorWithTheDottedName() throws IOException {
		// foo.bar reads a column in a simple mapping: foo, whose name begins its name, loads
		doReturn(ConfigHelper.newObjectMapper().readTree("""
			foo:
			  simple:
			    sources:
			      health:
			        type: http
			        url: https://localhost/api/health
			    mapping:
			      attributes:
			        id: grafana
			foo.bar:
			  simple:
			    sources:
			      health:
			        type: http
			        url: https://localhost/api/health
			    mapping:
			      attributes:
			        id: $1
			""")).when(yamlParserMock).readValueAs(JsonNode.class);
		doReturn(jsonReadContext).when(yamlParserMock).getParsingContext();
		doReturn(ResourceConfig.builder().build()).when(jsonReadContext).getCurrentValue();

		assertEquals(Set.of("foo"), new MonitorJobsDeserializer().deserialize(yamlParserMock, null).keySet());
	}

	@Test
	void testDeserializeSkipsTheMonitorsThatReadASkippedMonitor() throws IOException {
		// readsBroken reads a source of broken: once broken is skipped, its reference resolves to nothing and it is
		// skipped too, while independent, which reads neither, loads
		doReturn(ConfigHelper.newObjectMapper().readTree("""
			broken:
			  simple:
			    sources:
			      health:
			        type: http
			        url: https://localhost/api/health
			    mapping:
			      source: ${source::monitors.broken.simple.sources.health}
			      attributes:
			        id: $1
			readsBroken:
			  simple:
			    sources:
			      health:
			        type: http
			        url: https://localhost/api/health?from=${source::monitors.broken.simple.sources.health}
			    mapping:
			      attributes:
			        id: grafana
			independent:
			  simple:
			    sources:
			      health:
			        type: http
			        url: https://localhost/api/health
			    mapping:
			      attributes:
			        id: grafana
			""")).when(yamlParserMock).readValueAs(JsonNode.class);
		doReturn(jsonReadContext).when(yamlParserMock).getParsingContext();
		final ResourceConfig resourceConfig = ResourceConfig.builder().build();
		doReturn(resourceConfig).when(jsonReadContext).getCurrentValue();

		assertEquals(Set.of("independent"), new MonitorJobsDeserializer().deserialize(yamlParserMock, null).keySet());
		assertEquals(Set.of("independent"), resourceConfig.getConnector().getMonitors().keySet());
	}

	@Test
	void testDeserializeForEachRowOfAndPrepare() throws IOException {
		doReturn(ConfigHelper.newObjectMapper().readTree("""
			grafana:
			  discovery:
			    sources:
			      instances:
			        type: http
			        url: https://localhost/api/instances
			        computes:
			        - type: toTable
			    mapping:
			      forEachRowOf: ${source::instances}
			      attributes:
			        id: = $1
			  collect:
			    type: monoInstance
			    sources:
			      health:
			        type: http
			        url: https://localhost/api/health
			    mapping:
			      prepare:
			        input: ${source::health}
			        script: '{ state = $1 }'
			        persistent: true
			      metrics:
			        grafana.db.state: = state
			""")).when(yamlParserMock).readValueAs(JsonNode.class);
		doReturn(jsonReadContext).when(yamlParserMock).getParsingContext();
		doReturn(ResourceConfig.builder().build()).when(jsonReadContext).getCurrentValue();

		final StandardMonitorJob job = (StandardMonitorJob) new MonitorJobsDeserializer().deserialize(yamlParserMock, null)
			.get(GRAFANA_MONITOR_JOB_KEY);

		// The mapping of the discovery reads the rows of a source of its job
		final Mapping discovery = job.getDiscovery().getMapping();
		assertEquals("${source::monitors.grafana.discovery.sources.instances}", discovery.getForEachRowOf());
		assertEquals("${source::monitors.grafana.discovery.sources.instances}", discovery.getSource());
		assertFalse(discovery.isSimple());
		assertFalse(job.isSingleton());

		// The mapping of the collect is simple, and prepares on a text source of its job
		final Mapping collect = job.getCollect().getMapping();
		assertTrue(collect.isSimple());
		assertEquals(
			new Mapping.Prepare("${source::monitors.grafana.collect.sources.health}", "{ state = $1 }", true),
			collect.getPrepare()
		);
	}
}
