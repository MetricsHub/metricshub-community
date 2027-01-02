package org.metricshub.engine.strategy.source;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.awk.MappingExpression;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.common.CustomConcatMethod;
import org.metricshub.engine.connector.model.common.ForEach;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.strategy.source.EntryTemplate.InvalidTemplateException;
import org.metricshub.engine.strategy.utils.EntryEvaluator;
import org.metricshub.engine.telemetry.TelemetryManager;

class EntryTemplateTest {

	private static final Object ENTRY = Map.of("id", "x", "pwd", "%{PASSWORD}", "open", "%", "tail", "{USERNAME}");

	/**
	 * The field of a source for the entry, its references replaced as <code>${ref}</code> gives <code>${= 1}</code>.
	 */
	private static String fill(final String field) {
		final HttpSource source = HttpSource.builder().url(field).build();
		final EntryTemplate template = EntryTemplate.of(source);
		final EntryEvaluator evaluator = new EntryEvaluator(
			TelemetryManager.builder()
				.hostConfiguration(HostConfiguration.builder().hostname("h").hostId("h").build())
				.build(),
			"c",
			"entry",
			template.getExpressions(),
			null
		);
		evaluator.next(EntryEvaluator.entriesOf(ENTRY, null).get(0));
		final List<String> values = template.evaluate(evaluator);
		return template.fill(source.getUrl().replace("${ref}", "${= 1}"), values);
	}

	@Test
	void expressionsInAText() {
		assertEquals("/a/x/b", fill("/a/${= entry[\"id\"]}/b"));
		assertEquals("x", fill("= entry[\"id\"]"));
		assertEquals("xx", fill("${= entry[\"id\"]}${=entry[\"id\"]}"));
		assertEquals("no expression $1 $$", fill("no expression $1 $$"));
		// A brace in a text, an escaped quote, the braces of a regular expression
		assertEquals("}\"{", fill("${= \"}\\\"{\" }"));
		assertEquals("1", fill("${= \"aa\" ~ /^a{2}$/ }"));
		// The value of a reference is not an expression
		assertEquals("${= 1}x", fill("${ref}${= entry[\"id\"]}"));
		// An = alone is a text
		assertEquals("=", fill("="));
		// A quote or a brace alone in a regular expression
		assertEquals("/x/x", fill("/${= gensub(/\"/, \"\", \"g\", entry[\"id\"])}/${= entry[\"id\"]}"));
		assertEquals("x-", fill("${= gensub(/[{]/, \"\", \"g\", entry[\"id\"])}-"));
		assertEquals("x-", fill("${= gensub(/[}]/, \"\", \"g\", entry[\"id\"])}-"));
		// The blocks of PowerShell, the parameters and the arrays of a shell are not references
		assertEquals(
			"Get-VM | %{ Get-Disk -Id x } %{Get-Disk -Id x} ${HOME:-x} ${A[x]}",
			fill(
				"Get-VM | %{ Get-Disk -Id ${= entry[\"id\"]} } %{Get-Disk -Id ${= entry[\"id\"]}} ${HOME:-${= entry[\"id\"]}} ${A[${= entry[\"id\"]}]}"
			)
		);
		// An escaped value that is missing is still missing
		final IllegalStateException missing = assertThrows(
			IllegalStateException.class,
			() -> fill("/${= esc(\"url\", entry[\"nope\"])}/")
		);
		assertTrue(missing.getMessage().contains("missing"), missing.getMessage());
		assertEquals("//", fill("/${= esc(\"url\", entry[\"nope\"] \"\")}/"));
		assertEquals("x%2F", fill("${= esc(\"url\", entry[\"id\"] \"/\")}"));
		// Two of them, each inside a text: as in any AWK text, what is missing is empty
		assertEquals("x-", fill("${= esc(\"url\", entry[\"id\"]) \"-\" esc(\"url\", entry[\"nope\"])}"));
		// A missing member has no value, unless the expression makes it a text
		assertThrows(IllegalStateException.class, () -> fill("/${= entry[\"nope\"]}/"));
		assertEquals("//", fill("/${= entry[\"nope\"] \"\"}/"));
	}

	@Test
	void valuesThatFormAMacro() {
		for (final String field : List.of(
			"${= entry[\"pwd\"]}",
			"${= entry[\"open\"]}{PASSWORD}",
			"%${= entry[\"tail\"]}",
			"${= entry[\"open\"]}${= entry[\"tail\"]}"
		)) {
			final IllegalStateException error = assertThrows(IllegalStateException.class, () -> fill(field), field);
			assertTrue(error.getMessage().contains("macro"), error.getMessage());
			assertFalse(error.getMessage().contains("PASSWORD"), error.getMessage());
		}
		// The macro of the connector stays
		assertEquals("%{PASSWORD}x", fill("%{PASSWORD}${= entry[\"id\"]}"));
	}

	@Test
	void noValue() {
		final IllegalStateException error = assertThrows(IllegalStateException.class, () -> fill("${= entry[\"id\"] * 2}"));
		assertTrue(error.getMessage().startsWith("the expression [entry[\"id\"] * 2] has no value"), error.getMessage());
	}

	@Test
	void invalidExpressions() {
		for (final String field : List.of(
			"${= 1",
			"${= \"}",
			"${= ( }",
			"= (",
			"${= }",
			"${source::${= 1}}",
			"%{esc(url)::${= 1}}",
			"%{${= 1}}",
			"%{::${= 1}}",
			"${P${= 1}}",
			"%{PASS${= 1}}",
			"${resource.attribute::si${= 1}}",
			"= \"${resource.attribute::site}\"",
			"${= \"${source::x}\"}",
			"= \"%{HOSTNAME}\""
		)) {
			assertThrows(InvalidTemplateException.class, () -> EntryTemplate.check(field), field);
		}
		assertDoesNotThrow(() -> EntryTemplate.check(null));
		assertDoesNotThrow(() -> EntryTemplate.check("${source::x} %{PASSWORD}"));
	}

	@Test
	void customConcatenation() {
		final HttpSource source = HttpSource.builder()
			.url("/")
			.executeForEachEntryOf(
				new ForEach("s", null, null, null, new CustomConcatMethod("<${= 1}", "${= 2}>"), null, null, null)
			)
			.build();
		final EntryTemplate template = EntryTemplate.of(source);
		assertEquals(
			List.of("1", "2"),
			template.getExpressions().stream().map(MappingExpression::getBody).map(String::strip).toList()
		);
		final CustomConcatMethod custom = (CustomConcatMethod) source.getEntryConcatMethod();
		assertEquals("<a", template.fill(custom.getConcatStart(), List.of("a", "b")));
		assertEquals("b>", template.fill(custom.getConcatEnd(), List.of("a", "b")));
	}
}
