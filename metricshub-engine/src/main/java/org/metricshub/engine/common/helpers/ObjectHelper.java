package org.metricshub.engine.common.helpers;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2025 MetricsHub
 * ჻჻჻჻჻჻
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 * ╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱
 */

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamWriteConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Reads a JSON or XML document into an object (maps, lists and scalars), and writes an object as JSON.
 * <p>
 * JSON: an object is a {@link Map} in document order, an array is a {@link List}, an integer is an {@link Integer}, a
 * {@link Long} or a {@link java.math.BigInteger}, any other number is a {@link java.math.BigDecimal} that keeps the
 * digits of the document.
 * <p>
 * XML, which has no arrays and no scalars, follows these rules:
 * <ul>
 * <li>the document is a map of one key, the name of its root element;</li>
 * <li>an element is a map: its attributes, each under its name after {@link #XML_ATTRIBUTE_PREFIX}, then its child
 * elements, each under its name;</li>
 * <li>children of one element with the same name are one list, under that name;</li>
 * <li>an element with neither attribute nor child is its text, trimmed; the text of any other element is under
 * {@link #XML_TEXT_KEY}, unless it is blank;</li>
 * <li>a name keeps its prefix, as written; the namespace declarations are left out.</li>
 * </ul>
 * A single child is therefore not in a list: {@link ObjectPath} reads it as it reads a list of one.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ObjectHelper {

	/**
	 * The format of a document.
	 */
	public enum Format {
		/** JSON */
		JSON,
		/** XML */
		XML
	}

	/**
	 * What precedes the name of an XML attribute in the key of its value.
	 */
	public static final String XML_ATTRIBUTE_PREFIX = "@";

	/**
	 * The key of the text of an XML element that has attributes or children.
	 */
	public static final String XML_TEXT_KEY = "#text";

	/**
	 * How deep a document can nest: the JSON limit of Jackson, applied to XML too.
	 */
	public static final int MAX_DEPTH = StreamReadConstraints.DEFAULT_MAX_DEPTH;

	/**
	 * The limits of the JDK parser that a valid document may reach, 0 for none.
	 */
	private static final List<String> XML_LIMITS = List.of(
		"jdk.xml.maxGeneralEntitySizeLimit",
		"jdk.xml.totalEntitySizeLimit",
		"jdk.xml.elementAttributeLimit"
	);

	private static final char BYTE_ORDER_MARK = '\uFEFF';

	/**
	 * Anything after the document is an error, and a number that is not an integer keeps the digits of the document.
	 */
	private static final ObjectReader JSON_READER = JsonHelper.buildObjectMapper()
		.readerFor(Object.class)
		.with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
		.with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

	// A mapper of its own: that of JsonHelper leaves the null members out
	// It writes deeper than the reader reads: a forEach puts the document in a list of maps
	private static final ObjectWriter JSON_WRITER = new ObjectMapper(
		JsonFactory.builder()
			.streamWriteConstraints(StreamWriteConstraints.builder().maxNestingDepth(MAX_DEPTH + 100).build())
			.build()
	).writer().without(SerializationFeature.INDENT_OUTPUT);

	/**
	 * A document that cannot be read as an object. Its message names the format, the kind of the error and its
	 * position, never the content of the document.
	 */
	public static class ObjectFormatException extends IOException {

		private static final long serialVersionUID = 1L;

		/**
		 * @param message What is wrong, without any content of the document
		 */
		public ObjectFormatException(final String message) {
			super(message);
		}
	}

	/**
	 * Reads a document. A blank text is an empty object.
	 *
	 * @param text   The document
	 * @param format Its format, <code>null</code> to tell it from the first character: XML starts with <code>&lt;</code>
	 * @return a {@link Map} or a {@link List}
	 * @throws ObjectFormatException when the text is not a document of that format, or is a lone scalar. Without a
	 *                               format, also when it is an HTML page, such as the error page of a busy device: it
	 *                               may be valid XML, and is not what the connector asked for
	 */
	public static Object parse(final String text, final Format format) throws ObjectFormatException {
		if (text == null || text.isBlank()) {
			return new LinkedHashMap<String, Object>();
		}
		final String document = text.charAt(0) == BYTE_ORDER_MARK ? text.substring(1) : text;
		final Format actual = format != null ? format : document.stripLeading().startsWith("<") ? Format.XML : Format.JSON;
		final Object object = actual == Format.XML ? parseXml(document) : parseJson(document);
		if (format == null && actual == Format.XML && isHtml(object)) {
			throw new ObjectFormatException("an HTML page, neither JSON nor XML");
		}
		return object;
	}

	private static boolean isHtml(final Object xml) {
		return xml instanceof Map<?, ?> map &&
			map.keySet().stream().anyMatch(root -> "html".equalsIgnoreCase((String) root));
	}

	/**
	 * Reads a JSON document.
	 *
	 * @param json The document
	 * @return a {@link Map} or a {@link List}
	 * @throws ObjectFormatException when the text is not JSON, or is a lone scalar
	 */
	private static Object parseJson(final String json) throws ObjectFormatException {
		final Object document;
		try {
			document = JSON_READER.readValue(json);
		} catch (JsonProcessingException e) {
			throw new ObjectFormatException(
				"not valid JSON (%s %s)".formatted(
					e.getClass().getSimpleName(),
					e.getLocation() == null ? "no location" : e.getLocation().offsetDescription()
				)
			);
		} catch (NumberFormatException e) {
			// The exponent of a number overflows a BigDecimal
			throw new ObjectFormatException("not valid JSON (a number is out of range)");
		}
		if (!isContainer(document)) {
			throw new ObjectFormatException("the JSON document is neither an object nor an array");
		}
		return document;
	}

	/**
	 * Writes an object as JSON, on one line.
	 *
	 * @param object The object
	 * @return its JSON text
	 */
	public static String toJson(final Object object) {
		try {
			return JSON_WRITER.writeValueAsString(object);
		} catch (JsonProcessingException e) {
			// Maps, lists, strings, numbers and booleans: Jackson writes them all, but for the depth. Its message quotes the
			// names of the document
			throw new IllegalStateException("the object cannot be written as JSON (" + e.getClass().getSimpleName() + ")");
		}
	}

	/**
	 * Whether the value holds other values.
	 *
	 * @param value A value of an object
	 * @return <code>true</code> for a map or a list, <code>false</code> for a scalar or <code>null</code>
	 */
	public static boolean isContainer(final Object value) {
		return value instanceof Map || value instanceof Collection;
	}

	/**
	 * Whether the object has no member and no element.
	 *
	 * @param object The object
	 * @return <code>true</code> for <code>null</code>, an empty map and an empty list
	 */
	public static boolean isEmpty(final Object object) {
		return (object == null ||
			object instanceof Map<?, ?> map && map.isEmpty() ||
			object instanceof Collection<?> list && list.isEmpty());
	}

	/**
	 * An XML factory: no DTD and no external entity, since the document comes from a device. One per document: the
	 * factories are not specified as thread-safe.
	 */
	private static XMLInputFactory xmlFactory() {
		final XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
		factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
		factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
		factory.setProperty(XMLInputFactory.IS_COALESCING, true);
		// A prefix that the document does not declare is not an error, as for the xml2Csv compute
		factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, false);
		// The limits of the JDK guard against the expansion of entities, which cannot be declared here. They also count
		// the &lt; and &amp; of the texts, and refuse 200 attributes
		for (final String limit : XML_LIMITS) {
			factory.setProperty(limit, "0");
		}
		factory.setProperty("jdk.xml.maxElementDepth", String.valueOf(MAX_DEPTH + 1));
		factory.setXMLResolver((publicId, systemId, baseUri, namespace) -> {
			throw new XMLStreamException("external entity");
		});
		return factory;
	}

	/**
	 * Reads an XML document.
	 *
	 * @param xml The document
	 * @return a map of one key, the name of the root element
	 * @throws ObjectFormatException when the text is not XML
	 */
	private static Object parseXml(final String xml) throws ObjectFormatException {
		XMLStreamReader reader = null;
		try {
			reader = xmlFactory().createXMLStreamReader(new StringReader(xml.stripLeading()));
			final Map<String, Object> document = new LinkedHashMap<>();
			while (reader.hasNext()) {
				final int event = reader.next();
				if (event == XMLStreamConstants.START_ELEMENT) {
					document.put(reader.getLocalName(), readElement(reader, 1));
				} else if (event == XMLStreamConstants.ENTITY_REFERENCE) {
					throw new ObjectFormatException("the XML document refers to an entity that it cannot declare");
				}
			}
			return document;
		} catch (XMLStreamException e) {
			throw new ObjectFormatException(
				"not valid XML (%s)".formatted(
					e.getLocation() == null
						? "no location"
						: "line " + e.getLocation().getLineNumber() + ", column " + e.getLocation().getColumnNumber()
				)
			);
		} catch (RuntimeException e) {
			// The parser of the JDK throws some for a corrupt DTD
			throw new ObjectFormatException("not valid XML (" + e.getClass().getSimpleName() + ")");
		} finally {
			close(reader);
		}
	}

	/**
	 * Reads the element the reader is at, to its end.
	 *
	 * @param reader The reader, on the start of the element
	 * @param depth  How deep the element is, 1 for the root
	 * @return a map, the text of an element with neither attribute nor child, or <code>null</code> when it is empty: it
	 *         reads as an empty text or as an element without children, whichever the other documents have there
	 */
	private static Object readElement(final XMLStreamReader reader, final int depth) throws XMLStreamException,
		ObjectFormatException {
		if (depth > MAX_DEPTH) {
			throw new ObjectFormatException("the XML document nests more than " + MAX_DEPTH + " elements");
		}
		final Map<String, Object> element = new LinkedHashMap<>();
		for (int index = 0; index < reader.getAttributeCount(); index++) {
			// The local name of an attribute has no prefix, while that of an element is the name as written: the reader
			// does not handle the namespaces
			final String prefix = reader.getAttributePrefix(index);
			final String name = prefix == null || prefix.isEmpty()
				? reader.getAttributeLocalName(index)
				: prefix + ":" + reader.getAttributeLocalName(index);
			if (!"xmlns".equals(name) && !name.startsWith("xmlns:")) {
				element.put(XML_ATTRIBUTE_PREFIX + name, reader.getAttributeValue(index));
			}
		}
		final StringBuilder text = new StringBuilder();
		while (true) {
			switch (reader.next()) {
				case XMLStreamConstants.START_ELEMENT:
					addChild(element, reader.getLocalName(), readElement(reader, depth + 1));
					break;
				case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE:
					text.append(reader.getText());
					break;
				case XMLStreamConstants.ENTITY_REFERENCE:
					throw new ObjectFormatException("the XML document refers to an entity that it cannot declare");
				case XMLStreamConstants.END_ELEMENT:
					final String content = text.toString().strip();
					if (element.isEmpty()) {
						return content.isEmpty() ? null : content;
					}
					if (!content.isEmpty()) {
						element.put(XML_TEXT_KEY, content);
					}
					return element;
				default:
					// A comment or a processing instruction
					break;
			}
		}
	}

	/**
	 * Adds a child to its element: under its name, in a list from the second child of that name.
	 */
	@SuppressWarnings("unchecked")
	private static void addChild(final Map<String, Object> element, final String name, final Object child) {
		// An element is a map or a text, never a list: a list here holds the previous children of that name
		if (!element.containsKey(name)) {
			element.put(name, child);
			return;
		}
		final Object previous = element.get(name);
		if (previous instanceof List<?> children) {
			((List<Object>) children).add(child);
		} else {
			final List<Object> children = new ArrayList<>();
			children.add(previous);
			children.add(child);
			element.put(name, children);
		}
	}

	private static void close(final XMLStreamReader reader) {
		if (reader != null) {
			try {
				reader.close();
			} catch (XMLStreamException e) {
				// The reader of a string holds no resource
			}
		}
	}
}
