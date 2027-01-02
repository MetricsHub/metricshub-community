package org.metricshub.engine.connector.model.monitor.task.source.compute;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.common.helpers.ObjectHelper.Format;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.common.EntryConcatMethod;
import org.metricshub.engine.connector.model.common.ForEach;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;

/**
 * The YAML of the computes and fields that make and read an object.
 */
class ObjectComputesTest {

	private static final ObjectMapper YAML = JsonHelper.buildYamlMapper();

	private static Compute compute(final String yaml) throws IOException {
		return YAML.readValue(yaml, Compute.class);
	}

	@Test
	void toObject() throws IOException {
		assertNull(((ToObject) compute("type: toObject")).getFrom());
		final ToObject xml = (ToObject) compute("{ type: toObject, from: xml }");
		assertEquals(Format.XML, xml.getFrom());
		assertEquals(Format.JSON, ((ToObject) compute("{ type: toObject, from: json }")).getFrom());
		assertEquals(xml, xml.copy());
		assertTrue(xml.accepts(ContentType.TEXT));
		assertFalse(xml.accepts(ContentType.OBJECT));
		assertEquals(ContentType.OBJECT, xml.getOutputContentType(ContentType.TEXT));
		assertThrows(IOException.class, () -> compute("{ type: toObject, from: csv }"));
	}

	@Test
	void toMap() throws IOException {
		final ToMap ofTable = (ToMap) compute("{ type: toMap, keyColumns: [ 2, 1 ] }");
		assertEquals(List.of(2, 1), ofTable.getKeyColumns());
		assertEquals(ofTable, ofTable.copy());
		assertNotSame(ofTable.getKeyColumns(), ofTable.copy().getKeyColumns());
		assertTrue(ofTable.accepts(ContentType.TABLE));
		assertFalse(ofTable.accepts(ContentType.OBJECT));

		final ToMap ofObject = (ToMap) compute("{ type: toMap, entries: /a, key: '= entry[1]' }");
		assertEquals(ofObject, ofObject.copy());
		assertTrue(ofObject.accepts(ContentType.OBJECT));
		assertFalse(ofObject.accepts(ContentType.TABLE));
		assertEquals(ContentType.OBJECT, ofObject.getOutputContentType(ContentType.OBJECT));
		// AWK: never changed by a reference
		ofObject.update(_ -> "changed");
		assertEquals("= entry[1]", ofObject.getKey());

		for (final String invalid : List.of(
			"{ type: toMap }",
			"{ type: toMap, keyColumns: [] }",
			"{ type: toMap, keyColumns: [ 0 ] }",
			"{ type: toMap, keyColumns: [ 1 ], key: '= 1' }",
			"{ type: toMap, keyColumns: [ 1 ], entries: /a }",
			"{ type: toMap, entries: /a }"
		)) {
			assertThrows(IOException.class, () -> compute(invalid), invalid);
		}
	}

	@Test
	void forEachOfASource() throws IOException {
		final Source source = YAML.readValue("""
			type: http
			url: /${= disk["id"]}
			output: object
			forEach:
			  in: ${source::x}
			  entries: /disks
			  entryAs: disk
			  where: = disk["ok"]
			  concatMethod: list
			  sleep: 5
			  maxParallel: 2
			  computes:
			  - type: toText
			""", Source.class);
		final ForEach forEach = source.getForEach();
		assertEquals("${source::x}", source.getExecuteForEachEntryOf());
		assertEquals("/disks", forEach.getEntries());
		assertEquals("disk", forEach.getEntryAs());
		assertEquals("= disk[\"ok\"]", forEach.getWhere());
		assertEquals(EntryConcatMethod.LIST, forEach.getConcatMethod());
		assertEquals(5, forEach.getSleep());
		assertEquals(2, forEach.getMaxParallel());
		// The type of the entries, after their computes
		assertEquals(ContentType.TEXT, source.getResultContentType());
		assertEquals(source, source.copy());
		assertEquals(forEach, source.copy().getForEach());
		assertNotSame(forEach, source.copy().getForEach());

		final HttpSource plain = (HttpSource) YAML.readValue("{ type: http, url: /, forEach: { in: x } }", Source.class);
		assertEquals("entry", plain.getForEach().getEntryAs());
		assertEquals(EntryConcatMethod.LIST, plain.getForEach().getConcatMethod());
		assertThrows(IOException.class, () -> YAML.readValue("{ type: http, url: /, forEach: {} }", Source.class));
	}
}
