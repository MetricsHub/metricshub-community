package org.metricshub.engine.connector.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.awk.MappingExpression;

class MappingValueReplacementTest {

	private static final UnaryOperator<String> REPLACE_X = value -> value.replace("${constant::X}", "=x");

	@Test
	void isMappingValue() {
		assertTrue(MappingValueReplacement.isMappingValue("monitors.cpu.discovery.mapping.attributes.id"));
		assertTrue(
			MappingValueReplacement.isMappingValue(
				"monitors.cpu.discovery.mapping.metrics.hw.network.io{direction=\"receive\"}"
			)
		);
		assertTrue(MappingValueReplacement.isMappingValue("monitors.cpu.collect.mapping.conditionalCollection.a"));
		assertTrue(MappingValueReplacement.isMappingValue("monitors.cpu.simple.mapping.legacyTextParameters.a"));
		assertTrue(MappingValueReplacement.isMappingValue("resources.r1.monitors.cpu.simple.mapping.attributes.id"));
		assertTrue(
			MappingValueReplacement.isMappingValue("resourceGroups.g.resources.r1.monitors.cpu.simple.mapping.metrics.m")
		);

		// A resource or a monitor named like a reserved key
		assertTrue(MappingValueReplacement.isMappingValue("monitors.sources.discovery.mapping.metrics.label"));
		assertTrue(MappingValueReplacement.isMappingValue("monitors.computes.collect.mapping.attributes.id"));
		assertTrue(MappingValueReplacement.isMappingValue("resources.variables.monitors.cpu.simple.mapping.metrics.m"));
		assertTrue(
			MappingValueReplacement.isMappingValue(
				"resourceGroups.sources.resources.r1.monitors.variables.simple.mapping.metrics.m"
			)
		);

		assertFalse(MappingValueReplacement.isMappingValue("monitors.cpu.discovery.sources.s.computes[0].exclude"));
		assertFalse(
			MappingValueReplacement.isMappingValue(
				"monitors.sources.simple.sources.raw.variables.monitors.a.collect.mapping.metrics.x"
			)
		);
		assertFalse(MappingValueReplacement.isMappingValue("monitors.cpu.discovery.mapping.source"));
		assertFalse(MappingValueReplacement.isMappingValue("constants.X"));
		// Nested keys of a script's variables that look like a mapping path
		assertFalse(
			MappingValueReplacement.isMappingValue(
				"monitors.cpu.discovery.sources.raw.variables.options.collect.mapping.metrics.label"
			)
		);
		assertFalse(
			MappingValueReplacement.isMappingValue(
				"resources.r1.monitors.cpu.discovery.sources.raw.variables.monitors.a.collect.mapping.metrics.x"
			)
		);
		assertFalse(MappingValueReplacement.isMappingValue("beforeAll.s.variables.monitors.a.collect.mapping.metrics.x"));
		assertFalse(MappingValueReplacement.isMappingValue(null));
	}

	@Test
	void replace() {
		// An expression is never replaced
		assertEquals("= $1 * ${constant::X}", MappingValueReplacement.replace("= $1 * ${constant::X}", REPLACE_X));
		// A text is replaced
		assertEquals("a=x", MappingValueReplacement.replace("a${constant::X}", REPLACE_X));
		// A text that becomes "=..." stays a text
		assertEquals("= \"=x\"", MappingValueReplacement.replace("${constant::X}", REPLACE_X));
	}

	@Test
	void laterReplacementsReachTheLiteral() {
		final UnaryOperator<String> constants = value -> value.replace("${constant::prefix}", "=");
		final UnaryOperator<String> variables = value -> value.replace("${var::suffix}", "a\"b\n");

		final String afterConstants = MappingValueReplacement.replace("${constant::prefix}${var::suffix}", constants);
		assertEquals("= \"=${var::suffix}\"", afterConstants);
		assertEquals("= \"=a\\\"b\\n\"", MappingValueReplacement.replace(afterConstants, variables));
		// Unchanged when the pass has nothing to replace
		assertEquals(afterConstants, MappingValueReplacement.replace(afterConstants, constants));

		// The same form written by hand is a text too: replaced
		assertEquals("= \"=a\\\"b\\n\"", MappingValueReplacement.replace("= \"=${var::suffix}\"", variables));
		// Any other expression is never replaced: a literal of a text without "=", two literals, another escape
		for (final String expression : new String[] {
			"= \"${var::suffix}\"",
			"= \"=a\" \"${var::suffix}\"",
			"= \"=\\/${var::suffix}\"",
			"= \"=${var::suffix}\" $1",
			"= \"=${var::suffix}\\0\"" }) {
			assertEquals(expression, MappingValueReplacement.replace(expression, variables));
		}
	}

	@Test
	void literalTextRoundTrip() {
		for (final String text : new String[] { "=x", "=a\"b\\c", "=line1\nline2\r\t", "=a\0" + "1b", "=" }) {
			assertEquals(text, MappingValueReplacement.literalText("= " + MappingValueReplacement.awkStringLiteral(text)));
		}
	}

	@Test
	void awkStringLiteralRoundTrip() {
		assertEquals("\"a\\\\b\\\"c\\n\\r\\t\"", MappingValueReplacement.awkStringLiteral("a\\b\"c\n\r\t"));
		assertEquals("\"a\\0001\"", MappingValueReplacement.awkStringLiteral("a\0" + "1"));
		for (final String text : new String[] { "=x", "=a\"b\\c", "=line1\nline2", "=a\0" + "1b" }) {
			final MappingExpression expression = MappingExpression.of(
				false,
				"= " + MappingValueReplacement.awkStringLiteral(text)
			);
			assertEquals(MappingExpression.Kind.CONSTANT, expression.getKind(), text);
			assertEquals(text, expression.getConstantText());
		}
	}
}
