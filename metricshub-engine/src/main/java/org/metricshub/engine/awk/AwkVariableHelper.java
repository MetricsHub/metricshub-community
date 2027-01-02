package org.metricshub.engine.awk;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
 * ჻჻჻჻჻჻
 * Copyright (C) 2023 - 2025 MetricsHub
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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.EMPTY;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.SOURCE_REF_PATTERN;

import io.jawk.jrt.AssocArray;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.common.EmbeddedFile;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.source.SourceUpdaterProcessor;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * Resolves the <code>variables</code> declared on an Awk source or compute into values the Jawk engine can expose to
 * the script.
 * <p>
 * This is the single place where an Awk variable is resolved. The model deliberately leaves the variables out of
 * <code>update(...)</code>, because a variable holding a source reference must become an array rather than the CSV text
 * a {@link java.util.function.UnaryOperator} of {@link String} could return. Resolving every reference kind here
 * instead keeps the two concerns together: the textual references are substituted exactly as they would be in any
 * other field, and the source reference is turned into a table, in one pass, immediately before the script runs.
 * <p>
 * A value that is a source reference, such as <code>${source::monitors.disk.discovery.sources.raw}</code>, is resolved
 * to the referenced source's table and handed over as a {@link List} of rows. Jawk turns it into an AWK array of
 * arrays, so the script addresses cells as <code>myVariable[row][column]</code> with zero-based indexes, and
 * <code>length(myVariable)</code> gives the row count. An object is handed over as it is:
 * <code>myVariable["data"]["items"][0]["name"]</code>. Any other value is exposed as a scalar, which also covers the
 * AWK special variables such as <code>FS</code>.
 * <p>
 * A value that is one reference to an embedded file, such as <code>${file::header.txt}</code>, is the text of that
 * file. This is how a script gets a file: its code holds no such reference.
 * <p>
 * A list is exposed as an AWK array indexed from 0, like a table: <code>myList[0]</code>,
 * <code>length(myList)</code>. A map is exposed as an AWK array indexed by its keys: <code>myMap["key"]</code>,
 * <code>for (key in myMap)</code>. Lists and maps nest, and each scalar they hold, at any depth, is resolved as a
 * variable is: its textual references are substituted, and a source reference becomes that source's table.
 * <p>
 * Jawk makes every scalar, at any depth of a list, a map or a table, a numeric string: like an input field, it compares
 * as a number when it looks like one (<code>myList[0] &gt; 9</code> is true for <code>"10"</code>), and as text
 * otherwise.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class AwkVariableHelper {

	/**
	 * A value that is one reference to an embedded file, as the parser numbered it.
	 */
	private static final Pattern FILE_REFERENCE = Pattern.compile(
		"\\s*\\$\\{file::(\\d{1,9})\\}\\s*",
		Pattern.CASE_INSENSITIVE
	);

	/**
	 * Resolve the given Awk variables.
	 *
	 * @param variables        The variables declared in the connector, indexed by variable name, each value a scalar,
	 *                         a {@link List} or a {@link Map}. Can be <code>null</code> or empty.
	 * @param telemetryManager The current {@link TelemetryManager} instance wrapping the connector namespace where the
	 *                         source tables are located.
	 * @param connectorId      The connector's identifier.
	 * @param operationKey     The unique key of the operation, used for logging.
	 * @return An unmodifiable map of variable name to value, never <code>null</code>.
	 */
	public static Map<String, Object> resolveVariables(
		final Map<String, ?> variables,
		final TelemetryManager telemetryManager,
		final String connectorId,
		final Map<String, String> attributes,
		final Object operationKey
	) {
		if (variables == null || variables.isEmpty()) {
			return Collections.emptyMap();
		}

		final Map<String, Object> resolved = new LinkedHashMap<>();

		variables.forEach(
			(name, value) -> resolved.put(
				name,
				resolveValue(name, value, telemetryManager, connectorId, attributes, operationKey)
			)
		);

		return Collections.unmodifiableMap(resolved);
	}

	/**
	 * Resolve the given Awk variables, then add the connector values the script uses: each constant, connector variable
	 * and source of the job whose name is in usedNames, unless the variables declare that name.
	 *
	 * @param variables        The variables declared in the connector, see
	 *                         {@link #resolveVariables(Map, TelemetryManager, String, Map, Object)}
	 * @param telemetryManager The current {@link TelemetryManager} instance, whose connector store holds the connector;
	 *                         <code>null</code> counts as an empty store
	 * @param connectorId      The connector's identifier.
	 * @param attributes       The attributes of the monitor, in the mono instance processing
	 * @param operationKey     The unique key of the operation, used for logging.
	 * @param usedNames        The global names the script uses
	 * @param namedSources      The sources that ran before the script in this run of the job, by name, or
	 *                         <code>null</code>
	 * @return An unmodifiable map of variable name to value, never <code>null</code>.
	 */
	public static Map<String, Object> resolveVariables(
		final Map<String, ?> variables,
		final TelemetryManager telemetryManager,
		final String connectorId,
		final Map<String, String> attributes,
		final Object operationKey,
		final Set<String> usedNames,
		final Map<String, Object> namedSources
	) {
		final Map<String, Object> resolved = new LinkedHashMap<>(
			resolveVariables(variables, telemetryManager, connectorId, attributes, operationKey)
		);

		final ConnectorStore connectorStore = telemetryManager == null ? null : telemetryManager.getConnectorStore();
		final Map<String, Connector> store = connectorStore == null ? null : connectorStore.getStore();
		final Connector connector = store == null ? null : store.get(connectorId);
		final Map<String, String> constants = connector == null ? null : connector.getConstants();
		final Map<String, String> variableValues = connector == null ? null : connector.getVariableValues();
		usedNames.forEach(name -> {
			final Object value = AwkNames.value(name, constants, variableValues, namedSources);
			if (value != null) {
				resolved.putIfAbsent(name, value);
			}
		});

		return Collections.unmodifiableMap(resolved);
	}

	/**
	 * Resolve one variable value.
	 *
	 * @param name             The variable name, used for logging.
	 * @param rawValue         The variable value as declared in the connector: a scalar, a {@link List} or a
	 *                         {@link Map}.
	 * @param telemetryManager The current {@link TelemetryManager} instance.
	 * @param connectorId      The connector's identifier.
	 * @param operationKey     The unique key of the operation, used for logging.
	 * @return The table or the object of the referenced source, a {@link List} or an {@link AssocArray} of the resolved values, or the
	 *         value itself.
	 */
	private static Object resolveValue(
		final String name,
		final Object rawValue,
		final TelemetryManager telemetryManager,
		final String connectorId,
		final Map<String, String> attributes,
		final Object operationKey
	) {
		// A variable declared without a value, such as "myVariable:" in YAML, is exposed as the AWK uninitialized value
		if (rawValue == null) {
			return EMPTY;
		}

		// Jawk turns a List into an AWK array indexed from 0
		if (rawValue instanceof List<?> list) {
			final List<Object> resolved = new ArrayList<>(list.size());
			list.forEach(
				item -> resolved.add(resolveValue(name, item, telemetryManager, connectorId, attributes, operationKey))
			);
			return resolved;
		}

		// An AssocArray rather than a plain Map, whose keys Jawk would compare as they are: myMap[1] finds the key "1"
		if (rawValue instanceof Map<?, ?> map) {
			final AssocArray resolved = AssocArray.createHash();
			map.forEach(
				(key, item) -> resolved.put(
					String.valueOf(key),
					resolveValue(name, item, telemetryManager, connectorId, attributes, operationKey)
				)
			);
			return resolved;
		}

		// A reference to an embedded file is the text of the file, as it is: no reference is replaced in it
		final Matcher file = FILE_REFERENCE.matcher(rawValue.toString());
		if (file.matches()) {
			final EmbeddedFile embeddedFile = telemetryManager.getEmbeddedFiles(connectorId)
				.get(Integer.valueOf(file.group(1)));
			if (embeddedFile != null) {
				return embeddedFile.getContentAsString();
			}
		}

		// Every textual reference is replaced first, exactly as it would be in any other field
		String value = SourceUpdaterProcessor.replaceResourceAttributeReferences(
			rawValue.toString(),
			telemetryManager.getHostConfiguration().getAttributes()
		);
		value = SourceUpdaterProcessor.replaceAttributeReferences(value, attributes);
		value = SourceUpdaterProcessor.replaceProtocolPropertyReferences(value, telemetryManager);

		// Not a source reference? Expose the value as a scalar
		if (!SOURCE_REF_PATTERN.matcher(value).find()) {
			return value;
		}

		final String hostname = telemetryManager.getHostname();

		final SourceResult sourceResult = SourceResult.lookupSourceResult(value, connectorId, telemetryManager)
			.orElse(null);

		if (sourceResult == null) {
			log.error(
				"Hostname {} - The source table is not available. Couldn't extract {} referenced by the Awk variable" +
					" {} in {}. The variable will be exposed as an empty array.",
				hostname,
				value,
				name,
				operationKey
			);
			return Collections.emptyList();
		}

		// An object is an array of arrays as it is
		if (sourceResult.getContentType() == ContentType.OBJECT) {
			return sourceResult.getObject();
		}

		// A text (e.g. an HTTP source returning a body) is exposed as the table it converts to
		final List<List<String>> table = sourceResult.getContentType() == ContentType.TEXT
			? sourceResult.asTable()
			: sourceResult.getTable();

		if (!table.isEmpty()) {
			return table;
		}

		log.debug(
			"Hostname {} - The source {} referenced by the Awk variable {} in {} is empty." +
				" The variable will be exposed as an empty array.",
			hostname,
			value,
			name,
			operationKey
		);

		return Collections.emptyList();
	}
}
