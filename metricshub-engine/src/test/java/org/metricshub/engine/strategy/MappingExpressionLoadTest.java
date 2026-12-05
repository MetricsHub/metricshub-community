package org.metricshub.engine.strategy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.connector.deserializer.ConnectorDeserializer;
import org.metricshub.engine.connector.deserializer.PostDeserializeHelper;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.IntermediateConnector;
import org.metricshub.engine.connector.model.RawConnector;
import org.metricshub.engine.connector.model.RawConnectorStore;
import org.metricshub.engine.connector.model.monitor.StandardMonitorJob;
import org.metricshub.engine.connector.model.monitor.task.Mapping;
import org.metricshub.engine.connector.parser.ConnectorParser;
import org.metricshub.engine.connector.parser.ConnectorStoreComposer;
import org.metricshub.engine.connector.update.ContentTypeCheck;

/**
 * A connector with mapping expressions (#1684) loads, with the values of its connector variables.
 */
class MappingExpressionLoadTest {

	private static final Path STRATEGY_FILES = Paths.get("src", "test", "resources", "test-files", "strategy");
	private static final String GOOD_CONNECTOR_ID = "TestConnectorWithExpressions";

	/**
	 * The connector of the directory, parsed and updated as the agent does, not checked.
	 */
	private static Connector parse(final Path directory, final String connectorId) throws IOException {
		final RawConnector raw = ConnectorParser.withNodeProcessorAndUpdateChain(directory)
			.parseRaw(directory.resolve(connectorId + ".yaml").toFile());
		final ConnectorDeserializer deserializer = new ConnectorDeserializer(JsonHelper.buildYamlMapper());
		PostDeserializeHelper.addPostDeserializeSupport(deserializer.getMapper());
		final Connector connector = deserializer.deserialize(
			new IntermediateConnector(connectorId, raw).getConnectorNode()
		);
		ConnectorParser.createUpdateChain().update(connector);
		return connector;
	}

	@Test
	void validExpressionsLoad() throws Exception {
		final Path directory = STRATEGY_FILES.resolve("mappingExpressions");
		assertEquals(List.of(), ContentTypeCheck.check(parse(directory, GOOD_CONNECTOR_ID), GOOD_CONNECTOR_ID));

		final ConnectorStoreComposer composer = ConnectorStoreComposer.builder()
			.withRawConnectorStore(new RawConnectorStore(directory))
			.withUpdateChain(ConnectorParser.createUpdateChain())
			.withDeserializer(new ConnectorDeserializer(JsonHelper.buildYamlMapper()))
			.build();
		final Map<String, Connector> variants = composer.resolveConnectorStoreVariables(
			composer.generateStaticConnectorStore()
		).getCustomConnectorsMap();

		final Connector connector = variants.get(GOOD_CONNECTOR_ID);
		assertNotNull(connector);
		assertEquals(Map.of("scale", "2"), connector.getVariableValues());
		assertEquals(Map.of("BLOCK_SIZE", "512"), connector.getConstants());

		// The = values were compiled when the connector loaded, not when a job first runs
		final Field compiled = Mapping.class.getDeclaredField("compiled");
		compiled.setAccessible(true);
		final StandardMonitorJob disk = (StandardMonitorJob) connector.getMonitors().get("disk");
		assertNotNull(compiled.get(disk.getDiscovery().getMapping()));
	}
}
