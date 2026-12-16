package org.metricshub.agent.deserialization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.agent.config.ResourceConfig;
import org.metricshub.agent.helper.ConfigHelper;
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
	void testDeserializeRejectsWhatBreaksTheContentTypes() throws IOException {
		// The mapping reads the http text as a table: the monitors do not load, as a connector would not
		doReturn(ConfigHelper.newObjectMapper().readTree("""
			grafana:
			  simple:
			    sources:
			      grafanaHealth:
			        type: http
			        url: https://localhost/api/health
			    mapping:
			      source: ${source::monitors.grafana.simple.sources.grafanaHealth}
			      attributes:
			        id: $1
			""")).when(yamlParserMock).readValueAs(JsonNode.class);

		final IOException error = assertThrows(
			IOException.class,
			() -> new MonitorJobsDeserializer().deserialize(yamlParserMock, null)
		);
		assertTrue(error.getMessage().contains("TEXT_FEEDS_TABLE " + GRAFANA_HEALTH_SOURCE_REF), error.getMessage());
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
