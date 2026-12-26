package org.metricshub.engine.xflat.handlers;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2026 MetricsHub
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

import java.io.StringReader;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.metricshub.engine.xflat.Utils;
import org.metricshub.engine.xflat.exceptions.XFlatException;
import org.metricshub.engine.xflat.types.SearchPathElement;
import org.metricshub.engine.xflat.types.SearchPathElementAttribute;
import org.metricshub.engine.xflat.types.SearchPathElementProperty;
import org.metricshub.engine.xflat.types.SearchPathNode;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

public class XmlHandler {

	private XmlHandler() {}

	private static final DocumentBuilderFactory DOCUMENT_FACTORY;

	static {
		DOCUMENT_FACTORY = DocumentBuilderFactory.newInstance(
			"com.sun.org.apache.xerces.internal.jaxp.DocumentBuilderFactoryImpl",
			ClassLoader.getSystemClassLoader()
		);
		DOCUMENT_FACTORY.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, Utils.EMPTY);
		DOCUMENT_FACTORY.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, Utils.EMPTY);
	}

	private final Set<String> linkKeys = new HashSet<>();
	private final Map<String, Map<Integer, String>> resultMap = new LinkedHashMap<>();

	/**
	 * Parse the XML recursively following the search path tree.
	 *
	 * @param xml The XML. (Mandatory)
	 * @param searchPathNode The first node of the search path tree. (Mandatory)
	 * @return The result map issued from the XML parsing
	 * @throws XFlatException for error in parsing
	 */
	public static Map<String, Map<Integer, String>> parse(final String xml, final SearchPathNode searchPathNode)
		throws XFlatException {
		// For security because build is a public function but in practical, it's impossible.
		Utils.checkNonNull(xml, "xml");
		Utils.checkNonNull(searchPathNode, "searchPathNode");

		try (StringReader stringReader = new StringReader(xml)) {
			final Document document = DOCUMENT_FACTORY.newDocumentBuilder().parse(new InputSource(stringReader));

			final XmlHandler xmlHandler = createXmlHandlerInstance();

			// recursively navigate the search path tree nodes.
			xmlHandler.initNavigation(searchPathNode, document);

			return xmlHandler.getResultMap();
		} catch (final Exception e) {
			throw new XFlatException("Error in parsing xml.", e);
		}
	}

	void initNavigation(final SearchPathNode searchPathNode, final Node node) {
		final Map<Integer, String> dataValues = new HashMap<>();
		final String linkKey = generateUniqueLinkKey();

		final SearchPathElement pathElement = searchPathNode.getElement();

		// "jump" to the requested node
		final NodeList nodeList = (node instanceof Document)
			? ((Document) node).getElementsByTagName(pathElement.getName())
			: ((Element) node).getElementsByTagName(pathElement.getName());
		final int totalNodes = nodeList.getLength();

		if (totalNodes == 0) {
			endNavigate(pathElement, linkKey, dataValues);
			// recursively navigate the search path tree nodes.
		} else {
			if (totalNodes == 1) {
				navigateNext(searchPathNode, nodeList.item(0), linkKey, dataValues);
			} else {
				for (int nodeIndex = 0; nodeIndex < totalNodes; nodeIndex++) {
					final String nextLinkKey = generateNextLinkKey(linkKey);
					navigateNext(searchPathNode, nodeList.item(nodeIndex), nextLinkKey, new HashMap<>(dataValues));
				}
			}
		}
	}

	String generateNextLinkKey(final String linkKey) {
		return new StringBuilder().append(linkKey)
			.append(ResultHandler.LINK_SEPARATOR)
			.append(generateUniqueLinkKey())
			.toString();
	}

	void navigateNext(
		final SearchPathNode searchPathNode,
		final Node node,
		final String linkKey,
		final Map<Integer, String> dataValues
	) {
		if (searchPathNode.getNexts().isEmpty()) {
			endNavigate(linkKey, dataValues);
			return;
		}

		for (final SearchPathNode next : searchPathNode.getNexts()) {
			final SearchPathElement pathElement = next.getElement();

			if (pathElement instanceof SearchPathElementAttribute) {
				final Element element = (Element) node;
				final Attr attr = (Attr) element.getAttributes().getNamedItem(pathElement.getName());

				// An absent attribute is left out of the values, like an absent element: ResultHandler sets an empty string
				if (attr != null) {
					dataValues.put(((SearchPathElementAttribute) pathElement).getId(), attr.getValue());
				}

				navigateNext(next, element, linkKey, dataValues);
			} else {
				// Getting all the node children having the next seached element name
				final NodeList children = node.getChildNodes();
				final List<Element> elements = IntStream.range(0, children.getLength())
					.mapToObj(children::item)
					.filter(child -> pathElement.getName().equals(child.getNodeName()))
					.map(Element.class::cast)
					.collect(Collectors.toList());

				if (elements.isEmpty()) {
					endNavigate(pathElement, linkKey, dataValues);
				} else if (elements.size() == 1) {
					navigateElement(next, elements.get(0), linkKey, dataValues);
				} else {
					for (final Element element : elements) {
						final String nextLinkKey = generateNextLinkKey(linkKey);
						navigateElement(next, element, nextLinkKey, new HashMap<>(dataValues));
					}
				}
			}
		}
	}

	void navigateElement(
		final SearchPathNode searchPathNode,
		final Element element,
		final String linkKey,
		final Map<Integer, String> dataValues
	) {
		if (searchPathNode.getElement() instanceof SearchPathElementProperty) {
			final SearchPathElementProperty searchPathElementProperty = (SearchPathElementProperty) searchPathNode
				.getElement();
			dataValues.put(searchPathElementProperty.getId(), element.getTextContent());
		}

		navigateNext(searchPathNode, element, linkKey, dataValues);
	}

	void endNavigate(
		final SearchPathElement searchPathElement,
		final String linkKey,
		final Map<Integer, String> dataValues
	) {
		if (searchPathElement.isFromRootTag()) {
			dataValues.put(ResultHandler.ROOT_TAG_NOT_FOUND, Utils.EMPTY);
		}
		endNavigate(linkKey, dataValues);
	}

	void endNavigate(final String linkKey, final Map<Integer, String> dataValues) {
		getResultMap().compute(
			linkKey,
			(key, value) -> value == null
				? dataValues
				: Stream // merge result value map with dataValues map
					.concat(value.entrySet().stream(), dataValues.entrySet().stream())
					.collect(Collectors.toMap(Entry::getKey, Entry::getValue, (oldValue, newValue) -> oldValue))
		);
	}

	String generateUniqueLinkKey() {
		// generate a random Id
		final String linkKey = Integer.toHexString(Objects.hash(Math.random()));

		// if the Id already exist, generate a new one
		if (linkKeys.contains(linkKey)) {
			return generateUniqueLinkKey();
		}

		// Otherwise put it in the set and return the Id
		linkKeys.add(linkKey);
		return linkKey;
	}

	static XmlHandler createXmlHandlerInstance() {
		return new XmlHandler();
	}

	public Map<String, Map<Integer, String>> getResultMap() {
		return resultMap;
	}
}
