package org.metricshub.engine.client;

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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.helpers.LoggingHelper;
import org.metricshub.engine.common.helpers.TextTableHelper;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.xflat.XFlat;
import org.metricshub.engine.xflat.exceptions.XFlatException;
import org.metricshub.jflat.JFlat;

/**
 * The ClientsExecutor class provides utility methods for executing
 * various operations through Clients. It includes functionalities for executing
 * computations and running scripts. The execution is done on utilities like
 * AWK, JFlat and XFlat are supported.
 */
@Slf4j
@Data
@AllArgsConstructor
@NoArgsConstructor
public class ClientsExecutor {

	private static final long JSON_2_TABLE_TIMEOUT = 60; //seconds

	/**
	 * The length from which jflat reads a JSON document as a stream of events rather than as a tree: the same rows,
	 * without the whole document in memory, and faster on a large list. Below it, the tree is faster (#1593).
	 */
	// ponytail: a fixed size, measured with jflat 1.2 and 1.3. A property above the array element (../kind from /items)
	// makes jflat fall back to the tree, slower than the tree alone at every size; upgrade: skip events for such a property
	public static final int JSON_EVENTS_MIN_LENGTH = 64 * 1024;

	private TelemetryManager telemetryManager;

	/**
	 * Execute JSON to table operation: one row per entry, the entry identifier then one cell per property, each
	 * value kept whole (line feeds and separators included, empty cells kept).
	 *
	 * @param jsonSource    The JSON source string.
	 * @param jsonEntryKey  The JSON entry key.
	 * @param propertyList  The list of properties.
	 * @return The rows, empty when the JSON does not parse.
	 * @throws TimeoutException       If the execution times out.
	 * @throws ExecutionException     If an execution exception occurs.
	 * @throws InterruptedException   If the execution is interrupted.
	 */
	public List<List<String>> executeJson2Table(String jsonSource, String jsonEntryKey, List<String> propertyList)
		throws InterruptedException, ExecutionException, TimeoutException {
		return executeJson2Table(jsonSource, jsonEntryKey, propertyList, telemetryManager.getHostname());
	}

	/**
	 * Execute JSON to table operation: one row per entry, the entry identifier then one cell per property, each
	 * value kept whole (line feeds and separators included, empty cells kept). A document of
	 * {@link #JSON_EVENTS_MIN_LENGTH} characters or more is read as a stream of events, a smaller one as a tree: the
	 * rows are the same.
	 *
	 * @param jsonSource    The JSON source string.
	 * @param jsonEntryKey  The JSON entry key.
	 * @param propertyList  The list of properties.
	 * @param hostname      The hostname, for logging purpose.
	 * @return The rows, empty when the JSON does not parse.
	 * @throws TimeoutException       If the execution times out.
	 * @throws ExecutionException     If an execution exception occurs.
	 * @throws InterruptedException   If the execution is interrupted.
	 */
	public static List<List<String>> executeJson2Table(
		String jsonSource,
		String jsonEntryKey,
		List<String> propertyList,
		String hostname
	) throws InterruptedException, ExecutionException, TimeoutException {
		LoggingHelper.trace(
			() -> log.trace(
				"Executing JSON to table conversion:\n- Json-source:\n{}\n- Json-entry-key: {}\n- Property-list: {}\n", // NOSONAR
				jsonSource,
				jsonEntryKey,
				propertyList
			)
		);

		final Callable<List<List<String>>> jflatToTable = () -> {
			try {
				final JFlat jsonFlat = new JFlat(
					jsonSource,
					jsonSource != null && jsonSource.length() >= JSON_EVENTS_MIN_LENGTH
				);
				jsonFlat.parse();
				return jsonFlat.toTable(jsonEntryKey, propertyList.toArray(new String[0]));
			} catch (IllegalArgumentException e) {
				log.error(
					"Hostname {} - Error detected in the arguments when translating the JSON structure into a table.",
					hostname
				);
			} catch (Exception e) {
				log.warn("Hostname {} - Error detected when running jsonFlat parsing:\n{}", hostname, jsonSource);
				log.debug("Hostname {} - Exception detected when running jsonFlat parsing: ", hostname, e);
			}
			return new ArrayList<>();
		};

		final List<List<String>> result = ThreadHelper.executeLocally(jflatToTable, JSON_2_TABLE_TIMEOUT);

		LoggingHelper.trace(
			() -> log.trace(
				"Executed JSON to table conversion:\n- Json-source:\n{}\n- Json-entry-key: {}\n" + // NOSONAR
					"- Property-list: {}\n- Result:\n{}\n",
				jsonSource,
				jsonEntryKey,
				propertyList,
				result
			)
		);

		return result;
	}

	/**
	 * Parse a XML with the argument properties into a list of values list.
	 *
	 * @param xml        The XML.
	 * @param properties The paths to the properties to retrieve.<br>
	 *                   If the property comes from an attribute, it will be preceded by a superior character: '>'.
	 * @param recordTag  A string containing the first element xml tags path to convert. example: /rootTag/tag2
	 * @return The list of values list.
	 * @throws XFlatException if an error occurred in the XML parsing.
	 */
	public List<List<String>> executeXmlParsing(final String xml, final List<String> properties, final String recordTag)
		throws XFlatException {
		LoggingHelper.trace(
			() -> log.trace(
				"Executing XML parsing:\n- Xml-source:\n{}\n- Properties: {}\n- Record-tag: {}\n",
				xml,
				properties,
				recordTag
			)
		);

		// XFlat reads the properties as one string, with a semicolon between them
		List<List<String>> result = XFlat.parseXml(
			xml,
			properties == null ? null : String.join(";", properties),
			recordTag
		);

		LoggingHelper.trace(
			() -> log.trace(
				"Executed XML parsing:\n- Xml-source:\n{}\n- Properties: {}\n- Record-tag: {}\n- Result:\n{}\n",
				xml,
				properties,
				recordTag,
				TextTableHelper.generateTextTable(properties, result)
			)
		);

		return result;
	}
}
