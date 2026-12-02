package org.metricshub.engine.connector.parser;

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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import lombok.Data;
import lombok.EqualsAndHashCode;
import org.metricshub.engine.awk.AwkNames;

/**
 * Processor for replacing placeholder values in a JsonNode using constant values.
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class ConstantsProcessor extends AbstractNodeProcessor {

	/**
	 * Constants Pattern
	 */
	private static final String CONSTANTS_PATTERN = "${constant::%s}";

	/**
	 * The kept value of a constant that holds a reference: a reference that no processor resolves
	 */
	private static final String REFERENCE_PLACEHOLDER = "${reference::}";

	/**
	 * Constructs a ConstantsProcessor with a next processor.
	 */
	public ConstantsProcessor(AbstractNodeProcessor next) {
		super(next);
	}

	@Override
	public JsonNode processNode(JsonNode node) {
		final JsonNode constantsNode = node.get("constants");

		if (constantsNode != null && constantsNode.isObject()) {
			final List<String> constantKeys = new ArrayList<>(constantsNode.size());
			constantsNode.fieldNames().forEachRemaining(constantKeys::add);

			final Map<String, String> replacements = new HashMap<>();
			for (String key : constantKeys) {
				final JsonNode child = constantsNode.get(key);
				replacements.put(String.format(CONSTANTS_PATTERN, key), child.asText());
			}

			final UnaryOperator<String> updater = value -> performReplacements(replacements, value);

			final Predicate<String> replacementPredicate = Objects::nonNull;

			JsonNodeContextUpdater.jsonNodeContextUpdaterBuilder()
				.withJsonNode(node)
				.withPredicate(replacementPredicate)
				.withUpdater(MappingValueReplacement.updater(updater))
				.build()
				.update();

			// Keep the constants, as texts, for the AWK expressions and scripts that use them by name.
			// Lists, maps and nulls cannot be AWK variables.
			final ObjectNode keptConstants = ((ObjectNode) node).objectNode();
			node.get("constants").properties().forEach(entry -> {
				final JsonNode value = entry.getValue();
				if (value.isValueNode() && !value.isNull()) {
					final String text = value.asText();
					// A constant with a reference stays a text macro: its kept value only keeps it out of the AWK values
					// (AwkNames.values), and must not make EmbeddedFilesResolver load a ${file::} that nothing uses
					keptConstants.put(entry.getKey(), AwkNames.holdsReference(text) ? REFERENCE_PLACEHOLDER : text);
				}
			});
			((ObjectNode) node).set("constants", keptConstants);
		}

		return node;
	}

	/**
	 * Replace placeholders in the given value with corresponding values from the provided
	 * key-value pairs in the replacements {@link Map}.
	 *
	 * @param replacements Key-value pairs representing placeholders and their replacement values.
	 *                     <br>Example: { $constants.query1=MyQuery1, $constants.query2=MyQuery2 }
	 * @param value        The string to be replaced.
	 * @return A new {@link String} with the placeholders replaced.
	 */
	private String performReplacements(final Map<String, String> replacements, String value) {
		if (value == null || value.isEmpty()) {
			return value;
		}

		// Loop over each placeholder and perform replacement
		for (final Entry<String, String> entry : replacements.entrySet()) {
			final String key = entry.getKey();
			if (value.contains(key)) {
				value = value.replace(key, entry.getValue());
			}
		}

		// return the new value
		return value;
	}
}
