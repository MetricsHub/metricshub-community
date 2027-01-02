package org.metricshub.engine.common.helpers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.metricshub.engine.common.helpers.ObjectHelper.Format;
import org.metricshub.engine.common.helpers.ObjectHelper.ObjectFormatException;

class ObjectHelperTest {

	@Test
	void testParseJson() throws Exception {
		final Map<?, ?> object = (Map<?, ?>) ObjectHelper.parse(
			"{\"z\": 1, \"a\": [true, null, \"x\", 1.50], \"o\": {}}",
			null
		);
		assertEquals(List.of("z", "a", "o"), new ArrayList<>(object.keySet()), "The document order is kept");
		assertEquals(1, object.get("z"));
		final List<?> list = (List<?>) object.get("a");
		assertEquals(true, list.get(0));
		assertEquals(null, list.get(1));
		assertEquals(new BigDecimal("1.50"), list.get(3), "The digits of the document are kept");
		assertEquals("{\"z\":1,\"a\":[true,null,\"x\",1.50],\"o\":{}}", ObjectHelper.toJson(object));
		assertInstanceOf(List.class, ObjectHelper.parse("\uFEFF [1]", null), "A byte order mark is skipped");
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = { "", " \n\t" })
	void testParseBlank(final String text) throws Exception {
		assertEquals(Map.of(), ObjectHelper.parse(text, null));
		assertEquals(Map.of(), ObjectHelper.parse(text, Format.JSON));
		assertEquals(Map.of(), ObjectHelper.parse(text, Format.XML));
	}

	@ParameterizedTest
	@ValueSource(
		strings = { "{\"secret\":", "[1] secret", "\"secret\"", "12", "null", "secret", "{\"a\": 1e99999999999}" }
	)
	void testParseInvalidJson(final String text) {
		final ObjectFormatException e = assertThrows(
			ObjectFormatException.class,
			() -> ObjectHelper.parse(text, Format.JSON)
		);
		assertFalse(e.getMessage().contains("secret"), e.getMessage());
	}

	@Test
	void testParseXml() throws Exception {
		final Object object = ObjectHelper.parse("""
			<?xml version="1.0"?>
			<!-- a comment -->
			<ns:root xmlns:ns="urn:x" xmlns="urn:y" ns:kind="k" name="n &amp; m">
				<disk id="1">  first  </disk>
				<disk id="2"/>
				<disk><![CDATA[<third>]]></disk>
				<fan>10</fan>
				<empty></empty>
				<box><fan>1</fan><fan/><fan a="b"/></box>
			</ns:root>
			""", null);
		assertEquals(
			"{\"ns:root\":{\"@ns:kind\":\"k\",\"@name\":\"n & m\"," +
				"\"disk\":[{\"@id\":\"1\",\"#text\":\"first\"},{\"@id\":\"2\"},\"<third>\"]," +
				"\"fan\":\"10\",\"empty\":null,\"box\":{\"fan\":[\"1\",null,{\"@a\":\"b\"}]}}}",
			ObjectHelper.toJson(object)
		);
	}

	@ParameterizedTest
	@ValueSource(
		strings = {
			"<secret>",
			"<a></b>",
			"<a/><b/>",
			"{\"a\": 1}",
			"<html><body><br>secret</body></html>",
			// An entity that the document declares, external or not, is never read
			"<!DOCTYPE a [<!ENTITY e SYSTEM \"file:///etc/hostname\">]><a>&e;</a>",
			"<!DOCTYPE a [<!ENTITY e \"secret\">]><a>&e;</a>",
			"<!DOCTYPE a [<!ENTITY e \"secret\">]><a b=\"&e;\"/>" }
	)
	void testParseInvalidXml(final String text) {
		final ObjectFormatException e = assertThrows(
			ObjectFormatException.class,
			() -> ObjectHelper.parse(text, Format.XML)
		);
		assertFalse(e.getMessage().contains("secret"), e.getMessage());
	}

	@Test
	void testDepth() {
		final int depth = ObjectHelper.MAX_DEPTH + 1;
		assertThrows(
			ObjectFormatException.class,
			() -> ObjectHelper.parse("<a>".repeat(depth) + "</a>".repeat(depth), null)
		);
		assertThrows(ObjectFormatException.class, () -> ObjectHelper.parse("[".repeat(depth) + "]".repeat(depth), null));
	}

	@Test
	void testParseHtml() throws Exception {
		final String page = "<!DOCTYPE html>\n<HTML><body>Busy, secret</body></HTML>";
		final Exception e = assertThrows(ObjectHelper.ObjectFormatException.class, () -> ObjectHelper.parse(page, null));
		assertEquals("an HTML page, neither JSON nor XML", e.getMessage());
		// What the connector asks for
		assertEquals(Map.of("HTML", Map.of("body", "Busy, secret")), ObjectHelper.parse(page, ObjectHelper.Format.XML));
		assertEquals(Map.of("a", Map.of("html", "x")), ObjectHelper.parse("<a><html>x</html></a>", null));
	}

	@Test
	void testIsEmpty() {
		assertTrue(ObjectHelper.isEmpty(null));
		assertTrue(ObjectHelper.isEmpty(Map.of()));
		assertTrue(ObjectHelper.isEmpty(List.of()));
		assertFalse(ObjectHelper.isEmpty(List.of(1)));
		assertFalse(ObjectHelper.isEmpty(Map.of("a", 1)));
	}

	/**
	 * The limits of the JDK parser do not refuse a document that is only large.
	 */
	@Test
	void testLargeXml() throws Exception {
		final String text = "&lt;a&gt;".repeat(60_000);
		final StringBuilder attributes = new StringBuilder();
		for (int i = 0; i < 300; i++) {
			attributes.append(" a").append(i).append("='1'");
		}
		final Map<?, ?> object = (Map<?, ?>) ObjectHelper.parse("<r><t>" + text + "</t><e" + attributes + "/></r>", null);
		assertEquals(180_000, ((String) ((Map<?, ?>) object.get("r")).get("t")).length());
		assertEquals(300, ((Map<?, ?>) ((Map<?, ?>) object.get("r")).get("e")).size());
		assertInstanceOf(Map.class, ObjectHelper.parse("<a>".repeat(900) + "</a>".repeat(900), null));
	}

	@Test
	void testCorruptDtd() {
		final ObjectFormatException e = assertThrows(
			ObjectFormatException.class,
			() -> ObjectHelper.parse("<!DOCTYPE r [\u0001", null)
		);
		assertTrue(e.getMessage().startsWith("not valid XML"), e.getMessage());
	}

	/**
	 * A forEach puts a document as deep as the reader accepts in a list of maps: it is still written.
	 */
	@Test
	void testWriteDeeperThanRead() throws Exception {
		Object object = ObjectHelper.parse("[".repeat(1000) + "]".repeat(1000), null);
		final String nested = "[".repeat(1000) + "]".repeat(1000);
		assertEquals("[{\"entry\":" + nested + "}]", ObjectHelper.toJson(List.of(Map.of("entry", object))));
		for (int i = 0; i < 200; i++) {
			object = Map.of("secret", object);
		}
		final Object deep = object;
		final IllegalStateException e = assertThrows(IllegalStateException.class, () -> ObjectHelper.toJson(deep));
		assertFalse(e.getMessage().contains("secret"), e.getMessage());
	}
}
