package org.metricshub.engine.awk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AwkNamesTest {

	@Test
	void identifiers() {
		assertTrue(AwkNames.isIdentifier("BLOCK_SIZE"));
		assertTrue(AwkNames.isIdentifier("_x1"));
		assertFalse(AwkNames.isIdentifier("1x"));
		assertFalse(AwkNames.isIdentifier("source(1)"));
		assertFalse(AwkNames.isIdentifier("disk-model"));
		assertFalse(AwkNames.isIdentifier(""));
		assertFalse(AwkNames.isIdentifier(null));
	}

	@Test
	void sourceName() {
		assertEquals("model", AwkNames.sourceName("${source::monitors.disk.discovery.sources.model}"));
		assertEquals("info", AwkNames.sourceName("${source::tools.t.sources.info}"));
		assertEquals("model", AwkNames.sourceName("${source::monitors.sources.discovery.sources.model}"));
		assertEquals("info", AwkNames.sourceName("${source::tools.sources.sources.info}"));
		assertEquals("token", AwkNames.sourceName("${source::beforeAll.token}"));
		assertEquals("done", AwkNames.sourceName("${source::afterAll.done}"));
		assertNull(AwkNames.sourceName("${source::monitors.disk.discovery.sources.source(1)}"));
		// The developer avoids AWK names: none is refused
		assertEquals("log", AwkNames.sourceName("${source::beforeAll.log}"));
		assertNull(AwkNames.sourceName("${constant::X}"));
		assertNull(AwkNames.sourceName(null));
	}

	@Test
	void textValue() {
		assertEquals("a\nb", AwkNames.textValue("a\nb\n\n"));
		assertEquals("a", AwkNames.textValue("a"));
		assertEquals("", AwkNames.textValue(null));
		assertEquals("", AwkNames.textValue("\n\n"));
		assertEquals("\na", AwkNames.textValue("\na\n"));
		// No copy when there is nothing to drop
		final String text = "a\nb";
		assertSame(text, AwkNames.textValue(text));
	}

	@Test
	void tableValueWithoutKeyColumns() {
		final List<List<String>> table = List.of(List.of("a", "1"));
		assertSame(table, AwkNames.tableValue(table, null));
		assertSame(table, AwkNames.tableValue(table, List.of()));
	}

	@Test
	void tableValueIsAMapOfCells() {
		final List<List<String>> status = List.of(
			List.of("master", "CACHE_SIZE", "1024"),
			List.of("master", "CACHE_HITS", "90"),
			List.of("slave", "CACHE_SIZE", "512"),
			// The last row of a key wins
			List.of("master", "CACHE_SIZE", "2048"),
			// A row without one of the key columns is left out
			List.of("master"),
			// A row without the value column gives the empty text
			List.of("slave", "STATE")
		);
		final Object map = AwkNames.tableValue(status, List.of(1, 2));
		assertEquals(
			Map.of(
				"master\034CACHE_SIZE",
				"2048",
				"master\034CACHE_HITS",
				"90",
				"slave\034CACHE_SIZE",
				"512",
				"slave\034STATE",
				""
			),
			map
		);
		// In the order of the rows
		assertEquals(
			List.of("master\034CACHE_SIZE", "master\034CACHE_HITS", "slave\034CACHE_SIZE", "slave\034STATE"),
			List.copyOf(((Map<?, ?>) map).keySet())
		);

		// A null cell (a SQL NULL) is the empty text, in a key and in a value: never the text "null"
		final List<String> nulls = new ArrayList<>();
		nulls.add(null);
		nulls.add(null);
		assertEquals(
			Map.of("", "", "null", "text"),
			AwkNames.tableValue(List.of(nulls, List.of("null", "text")), List.of(1))
		);

		// The key columns in the order written, the value column anywhere
		assertEquals(Map.of("b\034a", "1"), AwkNames.tableValue(List.of(List.of("a", "1", "b")), List.of(3, 1)));
	}

	@Test
	void tableValueIsAMapOfRows() {
		// More than one column besides the key columns: the row, key columns included
		final List<String> disk1 = List.of("disk1", "SSD", "500");
		final List<String> disk2 = List.of("disk2", "HDD", "2000");
		assertEquals(Map.of("disk1", disk1, "disk2", disk2), AwkNames.tableValue(List.of(disk1, disk2), List.of(1)));

		// No column besides the key columns: the row too, so that the key can be tested with in
		final List<String> only = List.of("x");
		assertEquals(Map.of("x", only), AwkNames.tableValue(List.of(only), List.of(1)));

		// An empty table
		assertEquals(Map.of(), AwkNames.tableValue(List.of(), List.of(1)));
	}

	@Test
	void valuePrecedence() {
		final Map<String, String> constants = Map.of("ALL", "constant", "TWO", "constant", "REF", "${source::x}");
		final Map<String, String> variables = Map.of("ALL", "variable", "TWO", "variable");
		final Map<String, Object> namedSources = Map.of("ALL", "text");
		assertEquals("text", AwkNames.value("ALL", constants, variables, namedSources));
		assertEquals("variable", AwkNames.value("TWO", constants, variables, namedSources));
		// A reference is the developer's business: the text as written
		assertEquals("${source::x}", AwkNames.value("REF", constants, variables, namedSources));
		assertNull(AwkNames.value("other", constants, variables, namedSources));
		assertNull(AwkNames.value("ALL", null, null, null));
	}
}
