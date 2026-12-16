package org.metricshub.engine.connector.deserializer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpTableSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.compute.ExcludeMatchingLines;
import org.metricshub.engine.connector.model.monitor.task.source.compute.KeepColumns;
import org.metricshub.engine.connector.model.monitor.task.source.compute.KeepOnlyMatchingLines;
import org.metricshub.engine.connector.model.monitor.task.source.compute.PerBitTranslation;
import org.metricshub.engine.connector.model.monitor.task.source.compute.ToTable;

/**
 * <code>columnNumbers</code>, <code>selectColumns</code>, <code>valueList</code> and <code>bitList</code> are YAML
 * lists: a connector that writes one of them as a string, even a single value, or with a null item, does not load.
 */
class ListPropertiesDeserializerTest {

	private static final String COMPUTE_SOURCE = """
		type: http
		url: /testUrl/
		computes:
		- %s
		""";

	@Test
	void testKeepColumns() throws IOException {
		final String compute = "{ type: keepColumns, columnNumbers: %s }";
		assertEquals(List.of(1, 3), ((KeepColumns) compute(compute, "[ 1, 3 ]")).getColumnNumbers());
		assertRefused(COMPUTE_SOURCE.formatted(compute), "1,3", "1", "[ 1, ~ ]", "[ a ]");
	}

	@Test
	void testPerBitTranslation() throws IOException {
		final String compute = "{ type: perBitTranslation, column: 1, bitList: %s, translationTable: { \"0,1\": ok } }";
		assertEquals(List.of(0, 2), ((PerBitTranslation) compute(compute, "[ 0, 2 ]")).getBitList());
		assertRefused(COMPUTE_SOURCE.formatted(compute), "0,2", "0", "[ 0, ~ ]", "[ a ]");
	}

	@Test
	void testValueList() throws IOException {
		for (final String type : List.of("keepOnlyMatchingLines", "excludeMatchingLines")) {
			final String compute = "{ type: " + type + ", column: 1, valueList: %s }";
			// A value can hold a comma
			final List<String> values = List.of("a,b", "6", "c");
			final Object loaded = compute(compute, "[ \"a,b\", 6, c ]");
			assertEquals(
				values,
				loaded instanceof KeepOnlyMatchingLines keep
					? keep.getValueList()
					: ((ExcludeMatchingLines) loaded).getValueList()
			);
			assertRefused(COMPUTE_SOURCE.formatted(compute), "a,b", "a", "[ a, ~ ]");
		}
	}

	@Test
	void testToTable() throws IOException {
		final String compute = "{ type: toTable, selectColumns: %s }";
		assertEquals(List.of("1", "3-5", "8-"), ((ToTable) compute(compute, "[ 1, 3-5, 8- ]")).getSelectColumns());
		assertRefused(COMPUTE_SOURCE.formatted(compute), "1,3", "1", "[ 1, ~ ]");
	}

	@Test
	void testCommandLine() throws IOException {
		final String source = "{ type: commandLine, commandLine: echo, selectColumns: %s }";
		assertEquals(List.of("1", "3-"), ((CommandLineSource) source(source.formatted("[ 1, 3- ]"))).getSelectColumns());
		assertRefused(source, "1,3", "1", "[ 1, ~ ]");
	}

	@Test
	void testSnmpTable() throws IOException {
		final String source = "{ type: snmpTable, oid: 1.3.6, selectColumns: %s }";
		assertEquals(List.of("ID", "1"), ((SnmpTableSource) source(source.formatted("[ ID, 1 ]"))).getSelectColumns());
		assertRefused(source, "ID,1", "ID", "[ ID, ~ ]", "[]");
	}

	private static Object compute(final String compute, final String value) throws IOException {
		return source(COMPUTE_SOURCE.formatted(compute.formatted(value))).getComputes().get(0);
	}

	private static void assertRefused(final String source, final String... values) {
		for (final String value : values) {
			assertThrows(JsonMappingException.class, () -> source(source.formatted(value)), value);
		}
	}

	/**
	 * Deserializes a connector whose only source is the given one.
	 *
	 * @param source The source, as written in YAML
	 * @return The source of the connector
	 * @throws IOException When the connector does not load
	 */
	private static Source source(final String source) throws IOException {
		final ObjectMapper mapper = JsonHelper.buildYamlMapper();
		return new ConnectorDeserializer(mapper).deserialize(mapper.readTree("""
			connector:
			  detection:
			    appliesTo: [ Linux ]
			beforeAll:
			  testSource:
			%s""".formatted(source.indent(4)))).getBeforeAll().get("testSource");
	}
}
