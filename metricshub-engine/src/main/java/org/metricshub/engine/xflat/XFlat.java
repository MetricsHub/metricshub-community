package org.metricshub.engine.xflat;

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

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.metricshub.engine.xflat.exceptions.XFlatException;
import org.metricshub.engine.xflat.handlers.ResultHandler;
import org.metricshub.engine.xflat.handlers.SearchPathTreeHandler;
import org.metricshub.engine.xflat.handlers.XmlHandler;
import org.metricshub.engine.xflat.types.SearchPathNode;

public class XFlat {

	private XFlat() {}

	/**
	 * Parse a XML with the argument properties into a list of values list.
	 *
	 * @param xml The XML (Mandatory)
	 * @param properties The paths to the properties to retrieve. White space and blank items are ignored.
	 * If the property comes from an attribute, it will be preceded by a superior character: '&gt;'.  (Mandatory)
	 * @param rootTag A string containing the first element xml tags path to convert. example: /rootTag/tag2 (Mandatory)
	 * @return The list of values list.
	 * @throws XFlatException
	 */
	public static List<List<String>> parseXml(final String xml, final List<String> properties, final String rootTag)
		throws XFlatException {
		Utils.checkNonBlank(xml, "xml");
		Utils.checkNonBlank(properties == null ? null : String.join(Utils.EMPTY, properties), "properties");
		Utils.checkNonBlank(rootTag, "rootTag");

		// Init complete search path for each properties.
		final List<String> propertiesList = properties.stream()
			.map(property -> property.replaceAll("\\s", Utils.EMPTY))
			.filter(property -> !Utils.isBlank(property))
			.collect(Collectors.toList());

		final SearchPathNode rootTreeNode = SearchPathTreeHandler.build(propertiesList, rootTag);

		final Map<String, Map<Integer, String>> dataValueNodesMap = XmlHandler.parse(xml, rootTreeNode);

		return ResultHandler.arrange(dataValueNodesMap, propertiesList.size());
	}
}
