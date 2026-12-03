package org.metricshub.engine.awk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
	void textSourceName() {
		assertEquals("model", AwkNames.textSourceName("${source::monitors.disk.discovery.sources.model}"));
		assertEquals("info", AwkNames.textSourceName("${source::tools.t.sources.info}"));
		assertEquals("model", AwkNames.textSourceName("${source::monitors.sources.discovery.sources.model}"));
		assertEquals("info", AwkNames.textSourceName("${source::tools.sources.sources.info}"));
		assertEquals("token", AwkNames.textSourceName("${source::beforeAll.token}"));
		assertEquals("done", AwkNames.textSourceName("${source::afterAll.done}"));
		assertNull(AwkNames.textSourceName("${source::monitors.disk.discovery.sources.source(1)}"));
		// The developer avoids AWK names: none is refused
		assertEquals("log", AwkNames.textSourceName("${source::beforeAll.log}"));
		assertNull(AwkNames.textSourceName("${constant::X}"));
		assertNull(AwkNames.textSourceName(null));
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
	void valuePrecedence() {
		final Map<String, String> constants = Map.of("ALL", "constant", "TWO", "constant", "REF", "${source::x}");
		final Map<String, String> variables = Map.of("ALL", "variable", "TWO", "variable");
		final Map<String, String> textSources = Map.of("ALL", "text");
		assertEquals("text", AwkNames.value("ALL", constants, variables, textSources));
		assertEquals("variable", AwkNames.value("TWO", constants, variables, textSources));
		// A reference is the developer's business: the text as written
		assertEquals("${source::x}", AwkNames.value("REF", constants, variables, textSources));
		assertNull(AwkNames.value("other", constants, variables, textSources));
		assertNull(AwkNames.value("ALL", null, null, null));
	}
}
