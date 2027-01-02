package org.metricshub.agent.deserialization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.doReturn;

import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.InjectableValues;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLParser;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.agent.config.ResourceConfig;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.extension.localcommand.LocalCommandConfiguration;
import org.metricshub.extension.localcommand.LocalCommandExtension;
import org.metricshub.extension.ping.PingConfiguration;
import org.metricshub.extension.ping.PingExtension;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ExtensionProtocolsDeserializerTest {

	@Mock
	private YAMLParser yamlParserMock;

	@Mock
	private DeserializationContext deserializeContext;

	@Test
	void testDeserializeNullParserNullContext() throws IOException {
		assertEquals(Collections.emptyMap(), new ExtensionProtocolsDeserializer().deserialize(null, deserializeContext));
		assertEquals(Collections.emptyMap(), new ExtensionProtocolsDeserializer().deserialize(yamlParserMock, null));
	}

	@Test
	void testDeserialize() throws IOException {
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(Collections.singletonList(new PingExtension()))
			.build();

		final ExtensionProtocolsDeserializer deserializer = new ExtensionProtocolsDeserializer();

		// Assert that the returned value is an empty map when the parser returns null node
		{
			doReturn(null).when(yamlParserMock).readValueAsTree();
			assertEquals(Collections.emptyMap(), deserializer.deserialize(yamlParserMock, deserializeContext));
		}

		// Assert that the returned value is a map containing the default configuration when the user doesn't configure
		// the protocol's properties
		// Example:
		// protocols:
		//   ping:
		{
			final ObjectNode protocolsNode = JsonNodeFactory.instance.objectNode();
			protocolsNode.set("ping", JsonNodeFactory.instance.nullNode());
			doReturn(protocolsNode).when(yamlParserMock).readValueAsTree();

			doReturn(extensionManager).when(deserializeContext)
				.findInjectableValue(ExtensionManager.class.getName(), null, null, null, null);
			Map<String, IConfiguration> protocols = deserializer.deserialize(yamlParserMock, deserializeContext);
			assertEquals(PingConfiguration.builder().build(), protocols.get("ping"));

			protocolsNode.set("ping", null);
			protocols = deserializer.deserialize(yamlParserMock, deserializeContext);
			assertEquals(PingConfiguration.builder().build(), protocols.get("ping"));
		}

		// Assert ordinary deserialization
		{
			final ObjectNode protocolsNode = JsonNodeFactory.instance.objectNode();
			final ObjectNode pingNode = JsonNodeFactory.instance.objectNode();
			pingNode.set("timeout", new TextNode("10s"));
			protocolsNode.set("ping", pingNode);
			doReturn(protocolsNode).when(yamlParserMock).readValueAsTree();

			doReturn(extensionManager).when(deserializeContext)
				.findInjectableValue(ExtensionManager.class.getName(), null, null, null, null);
			final Map<String, IConfiguration> protocols = deserializer.deserialize(yamlParserMock, deserializeContext);
			assertEquals(PingConfiguration.builder().timeout(10L).build(), protocols.get("ping"));
		}
	}

	@Test
	void testFormerNameOfLocalCommand() throws IOException {
		assertEquals(Map.of("localCommand", 42L), localCommandTimeouts("{ osCommand: { timeout: 42 } }"));
		assertEquals(Map.of("localCommand", 42L), localCommandTimeouts("{ OSCOMMAND: { timeout: 42 } }"));
		assertEquals(Map.of("localCommand", 42L), localCommandTimeouts("{ localCommand: { timeout: 42 } }"));
		// The resource has both names: the current one wins, whatever the order
		assertEquals(
			Map.of("localCommand", 42L),
			localCommandTimeouts("{ osCommand: { timeout: 1 }, localCommand: { timeout: 42 } }")
		);
		assertEquals(
			Map.of("localcommand", 42L),
			localCommandTimeouts("{ localcommand: { timeout: 42 }, osCommand: { timeout: 1 } }")
		);
	}

	private static Map<String, Long> localCommandTimeouts(final String protocols) throws IOException {
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(new LocalCommandExtension()))
			.build();
		return new YAMLMapper().setInjectableValues(
			new InjectableValues.Std().addValue(ExtensionManager.class, extensionManager)
		)
			.readValue("{ protocols: " + protocols + " }", ResourceConfig.class)
			.getProtocols()
			.entrySet()
			.stream()
			.collect(
				Collectors.toMap(Map.Entry::getKey, entry -> ((LocalCommandConfiguration) entry.getValue()).getTimeout())
			);
	}
}
