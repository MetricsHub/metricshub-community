package org.metricshub.engine.awk;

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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The names that connector values (constants, connector variables, sources) take in AWK: in mapping
 * expressions, in awk sources and computes.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AwkNames {

	private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

	private static final String SOURCE_PREFIX = "${source::";

	private static final String BEFORE_ALL = "beforeAll.";

	private static final String AFTER_ALL = "afterAll.";

	private static final String SOURCES = ".sources.";

	/**
	 * The default <code>SUBSEP</code> of AWK, which joins the subscripts of <code>name[k1, k2]</code>.
	 */
	private static final String SUBSEP = "\034";

	/**
	 * Whether the name is an AWK identifier: <code>[A-Za-z_][A-Za-z0-9_]*</code>.
	 *
	 * @param name The name
	 * @return whether it is an identifier
	 */
	public static boolean isIdentifier(final String name) {
		return name != null && IDENTIFIER.matcher(name).matches();
	}

	/**
	 * The name of a source in AWK: the local name of its key (<code>${source::monitors.m.job.sources.NAME}</code>,
	 * <code>${source::tools.t.sources.NAME}</code>, <code>${source::beforeAll.NAME}</code>,
	 * <code>${source::afterAll.NAME}</code>) when it is an identifier.
	 *
	 * @param sourceKey The key of the source
	 * @return the name, or <code>null</code>
	 */
	public static String sourceName(final String sourceKey) {
		if (sourceKey == null || !sourceKey.startsWith(SOURCE_PREFIX) || !sourceKey.endsWith("}")) {
			return null;
		}
		final String path = sourceKey.substring(SOURCE_PREFIX.length(), sourceKey.length() - 1);
		final String name;
		if (path.startsWith(BEFORE_ALL)) {
			name = path.substring(BEFORE_ALL.length());
		} else if (path.startsWith(AFTER_ALL)) {
			name = path.substring(AFTER_ALL.length());
		} else {
			// The last one: a monitor or a tool may be named sources
			final int index = path.lastIndexOf(SOURCES);
			if (index < 0) {
				return null;
			}
			name = path.substring(index + SOURCES.length());
		}
		return isIdentifier(name) ? name : null;
	}

	/**
	 * The value of a text source in AWK: the text without its final line feeds, as a <code>${source::}</code>
	 * interpolation gives it. The text itself, not a copy, when it does not end with a line feed.
	 *
	 * @param text The text of the source, or <code>null</code>
	 * @return the value, empty for <code>null</code>
	 */
	public static String textValue(final String text) {
		if (text == null) {
			return "";
		}
		int end = text.length();
		while (end > 0 && text.charAt(end - 1) == '\n') {
			end--;
		}
		return text.substring(0, end);
	}

	/**
	 * The value of a table source in AWK: the table itself (<code>name[row][column]</code>, zero-based), or, when the
	 * source declares key columns, a map of the rows by their key (<code>name[k1, k2]</code>):
	 * <ul>
	 * <li>the key of a row is its cells in the key columns, in their order, joined with <code>SUBSEP</code>;</li>
	 * <li>the element is the cell of the one column of the table besides the key columns, the empty text for a row
	 * without it; with any other number of columns, it is the row, indexed from zero, key columns included;</li>
	 * <li>a row without one of the key columns is left out, and of two rows with the same key the last one wins.</li>
	 * </ul>
	 *
	 * @param table      The table of the source
	 * @param keyColumns The key columns, 1-based, <code>null</code> or empty for none
	 * @return the table, or the map
	 */
	public static Object tableValue(final List<List<String>> table, final List<Integer> keyColumns) {
		if (keyColumns == null || keyColumns.isEmpty()) {
			return table;
		}

		// The table has one value column when exactly one of its columns is not a key column
		final int width = table.stream().mapToInt(List::size).max().orElse(0);
		final int[] valueColumns = IntStream.range(0, width).filter(index -> !keyColumns.contains(index + 1)).toArray();
		final int valueColumn = valueColumns.length == 1 ? valueColumns[0] : -1;

		final Map<String, Object> map = new LinkedHashMap<>();
		for (final List<String> row : table) {
			final String key = key(row, keyColumns);
			if (key == null) {
				continue;
			}
			if (valueColumn < 0) {
				map.put(key, row);
			} else {
				map.put(key, valueColumn < row.size() ? Objects.toString(row.get(valueColumn), "") : "");
			}
		}
		return map;
	}

	/**
	 * The key of a row: its cells in the key columns joined with <code>SUBSEP</code>, as AWK joins the subscripts of
	 * <code>name[k1, k2]</code>.
	 *
	 * @param row        The row
	 * @param keyColumns The key columns, 1-based
	 * @return the key, <code>null</code> when the row lacks one of the key columns
	 */
	private static String key(final List<String> row, final List<Integer> keyColumns) {
		final StringJoiner key = new StringJoiner(SUBSEP);
		for (final int column : keyColumns) {
			if (column > row.size()) {
				return null;
			}
			// A null cell (a SQL NULL) is the empty text, as in AWK, not the text "null"
			key.add(Objects.toString(row.get(column - 1), ""));
		}
		return key.toString();
	}

	/**
	 * The connector value of a name that an AWK program uses: a source wins over a connector variable, which wins
	 * over a constant.
	 *
	 * @param name           A global name of the program
	 * @param constants      The constants of the connector, or <code>null</code>
	 * @param variableValues The values of the connector variables, or <code>null</code>
	 * @param namedSources   The sources, by name, or <code>null</code>
	 * @return the value: a text, or the table of a source (a map for a source with key columns, see
	 *         {@link #tableValue}); <code>null</code> when no connector value has this name
	 */
	public static Object value(
		final String name,
		final Map<String, String> constants,
		final Map<String, String> variableValues,
		final Map<String, Object> namedSources
	) {
		Object value = namedSources == null ? null : namedSources.get(name);
		if (value == null && variableValues != null) {
			value = variableValues.get(name);
		}
		if (value == null && constants != null) {
			value = constants.get(name);
		}
		return value;
	}
}
