package org.metricshub.engine.connector.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.connector.deserializer.ConnectorDeserializer;

class ConstantsProcessorKeepTest {

	private static final ObjectMapper MAPPER = JsonHelper.buildYamlMapper();

	@Test
	void constantsAreKeptAsTexts() throws IOException {
		final var node = new ConstantsProcessor(null).process(MAPPER.readTree("""
			connector:
			  displayName: Test
			  detection:
			    appliesTo: [ linux ]
			constants:
			  X: 2
			  L: [ a, b ]
			  F: ${file::missing.awk}
			monitors:
			  m:
			    simple:
			      mapping:
			        attributes:
			          text: a${constant::X}
			"""));

		assertEquals("a2", node.at("/monitors/m/simple/mapping/attributes/text").asText());
		// Scalars kept as texts; a list, and a ${file::} that no embedded file resolution loads, left out
		assertEquals(Map.of("X", "2"), new ConnectorDeserializer(MAPPER).deserialize(node).getConstants());
	}
}
