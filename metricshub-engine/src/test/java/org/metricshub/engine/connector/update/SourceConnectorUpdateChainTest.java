package org.metricshub.engine.connector.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.connector.deserializer.ConnectorDeserializer;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.IntermediateConnector;
import org.metricshub.engine.connector.model.monitor.SimpleMonitorJob;
import org.metricshub.engine.connector.parser.ConnectorParser;
import org.metricshub.engine.connector.parser.ConnectorStoreComposer;
import org.metricshub.engine.connector.parser.SourceKeyProcessor;

/**
 * A source dependency cycle rejects its connector instead of looping forever (#1695).
 */
@Timeout(30)
class SourceConnectorUpdateChainTest {

	/**
	 * Parses a connector whose <code>self</code> simple job has the given sources, as the connector store does.
	 *
	 * @param sources The YAML of the sources, indented under <code>sources:</code>
	 * @return The connector
	 * @throws IOException when the connector does not load
	 */
	private static Connector parse(final String sources) throws IOException {
		final ObjectMapper mapper = JsonHelper.buildYamlMapper();
		final String yaml = """
			connector:
			  detection:
			    appliesTo: [ Linux ]
			monitors:
			  self:
			    simple:
			      sources:
			""" + sources;
		return ConnectorStoreComposer.builder()
			.withUpdateChain(ConnectorParser.createUpdateChain())
			.withDeserializer(new ConnectorDeserializer(mapper))
			.build()
			.parseConnector(
				new IntermediateConnector("Cycle", new SourceKeyProcessor().process(mapper.readTree(yaml)), new HashMap<>())
			);
	}

	@Test
	void testNoCycle() throws IOException {
		final Connector connector = parse("""
			        a:
			          type: static
			          value: [ a ]
			        b:
			          type: copy
			          from: ${source::monitors.self.simple.sources.a}
			""");
		assertEquals(
			List.of(Set.of("a"), Set.of("b")),
			((SimpleMonitorJob) connector.getMonitors().get("self")).getSimple().getSourceDep()
		);
	}

	@Test
	void testSourceReferencesItselfInACompute() {
		final IOException error = assertThrows(IOException.class, () -> parse("""
			        w:
			          type: static
			          value: [ [ w ] ]
			          computes:
			          - type: awk
			            script: "{ print me[0][0] }"
			            variables:
			              me: ${source::monitors.self.simple.sources.w}
			"""));
		assertEquals("Connector Cycle - Source dependency cycle in monitors.self.simple.sources: w", error.getMessage());
	}

	@Test
	void testSourceCopiesItself() {
		final IOException error = assertThrows(IOException.class, () -> parse("""
			        w:
			          type: copy
			          from: ${source::monitors.self.simple.sources.w}
			"""));
		assertEquals("Connector Cycle - Source dependency cycle in monitors.self.simple.sources: w", error.getMessage());
	}

	@Test
	void testSourcesCopyEachOther() {
		// c depends on the cycle and is named with it; first, outside the cycle, is not
		final IOException error = assertThrows(IOException.class, () -> parse("""
			        first:
			          type: static
			          value: [ first ]
			        a:
			          type: copy
			          from: ${source::monitors.self.simple.sources.b}
			        b:
			          type: copy
			          from: ${source::monitors.self.simple.sources.a}
			        c:
			          type: copy
			          from: ${source::monitors.self.simple.sources.b}
			"""));
		assertEquals(
			"Connector Cycle - Source dependency cycle in monitors.self.simple.sources: a, b, c",
			error.getMessage()
		);
	}
}
