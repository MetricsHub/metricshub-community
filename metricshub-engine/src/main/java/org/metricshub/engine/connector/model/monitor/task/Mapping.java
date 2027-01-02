package org.metricshub.engine.connector.model.monitor.task;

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

import static com.fasterxml.jackson.annotation.Nulls.SKIP;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.io.Serializable;
import java.util.Map;
import java.util.TreeMap;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Builder.Default;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.metricshub.engine.connector.deserializer.custom.CaseInsensitiveTreeMapDeserializer;
import org.metricshub.engine.connector.model.common.ForEach;
import org.metricshub.engine.strategy.utils.MappingEvaluator;

/**
 * A class representing the mapping configuration for a monitor task. It includes mappings for source attributes,
 * metrics, conditional collections, and legacy text parameters. The mappings are case-insensitive.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class Mapping implements Serializable {

	private static final long serialVersionUID = 1L;

	/**
	 * The type of a mapping, read from <code>type</code> in YAML. Legacy, kept for one release: a mapping that reads a
	 * table is written with <code>forEachRowOf</code>, any other mapping is simple.
	 */
	public enum Type {
		/** One monitor instance per row of the table that the mapping reads. */
		TABLE,
		/**
		 * No table: the mapping is evaluated once. In the mapping that creates the monitors, it gives exactly one monitor
		 * instance of the monitor type for the connector (a singleton), which has no key attribute: the engine identifies
		 * it by the connector and the monitor type, and its attributes (<code>id</code> included) are plain attributes.
		 */
		SIMPLE
	}

	/**
	 * What a mapping runs before its values.
	 *
	 * @param input  The reference of a source (<code>${source::...}</code>): a text, read line by line, or a table,
	 *               read row by row
	 * @param script An AWK program, written in the mapping or in an embedded file (<code>${file::...}</code>), run on
	 *               that input before the values of the mapping are evaluated, with the lenient numbers of an awk
	 *               source: the values read the variables and the arrays it leaves
	 * @param persistent Whether the global variables the script leaves are kept from one successful run to the next,
	 *               on the same host (see {@link org.metricshub.engine.awk.AwkMemory}): what the values assign is not
	 */
	public record Prepare(String input, String script, boolean persistent) implements Serializable {}

	/**
	 * The type of the mapping as written, <code>null</code> when it is not. Legacy, kept for one release: it only
	 * confirms what {@link #isSimple()} says.
	 */
	private Type type;

	/**
	 * The reference of the table source that the mapping reads, one monitor instance per row: written as such (legacy),
	 * or set from {@link #forEachRowOf} when the connector is parsed. With {@link #forEachEntryOf}, the reference of the
	 * object.
	 */
	private String source;

	/**
	 * The reference of a table source (<code>${source::...}</code>). The mapping is evaluated on each of its rows, one
	 * monitor instance (or one update) per row.
	 */
	private String forEachRowOf;

	/**
	 * The reference of an object source (<code>${source::...}</code>). The mapping is evaluated on each of its
	 * {@link #entries}, one monitor instance (or one update) per entry.
	 */
	private String forEachEntryOf;

	/**
	 * The path of the entries in the object of {@link #forEachEntryOf}, <code>null</code> for its root, see
	 * {@link org.metricshub.engine.common.helpers.ObjectPath}.
	 */
	private String entries;

	/**
	 * The AWK name of the entry in the values of a mapping written with {@link #forEachEntryOf}, <code>null</code> for
	 * <code>entry</code>.
	 */
	private String entryAs;

	/**
	 * An expression (<code>= ...</code>): the mapping leaves out the rows or the entries for which it is false.
	 */
	private String where;

	/**
	 * What the mapping runs before its values, <code>null</code> for none.
	 */
	private Prepare prepare;

	/**
	 * A case-insensitive map of attributes associated with the source.
	 */
	@Default
	@JsonDeserialize(using = CaseInsensitiveTreeMapDeserializer.class)
	@JsonSetter(nulls = SKIP)
	private Map<String, String> attributes = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

	/**
	 * A case-insensitive map of metrics associated with the source.
	 */
	@Default
	@JsonDeserialize(using = CaseInsensitiveTreeMapDeserializer.class)
	@JsonSetter(nulls = SKIP)
	private Map<String, String> metrics = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

	/**
	 * A case-insensitive map of conditional collections associated with the source.
	 */
	@Default
	@JsonDeserialize(using = CaseInsensitiveTreeMapDeserializer.class)
	@JsonSetter(nulls = SKIP)
	private Map<String, String> conditionalCollection = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

	/**
	 * A case-insensitive map of legacy text parameters associated with the source.
	 */
	@Default
	@JsonDeserialize(using = CaseInsensitiveTreeMapDeserializer.class)
	@JsonSetter(nulls = SKIP)
	private Map<String, String> legacyTextParameters = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

	/**
	 * The <code>=</code> values of the mapping, compiled when the connector loads. Never a YAML field.
	 */
	@ToString.Exclude
	@Setter(AccessLevel.NONE)
	private transient volatile MappingEvaluator.Compiled compiled;

	/**
	 * The <code>=</code> values of the mapping, compiled when the connector loads
	 * ({@link org.metricshub.engine.connector.update.ContentTypeCheck}), or at the first call for a mapping built
	 * otherwise.
	 *
	 * @return the compiled mapping
	 */
	@JsonIgnore
	public MappingEvaluator.Compiled getCompiled() {
		if (compiled == null) {
			compiled = MappingEvaluator.Compiled.of(this);
		}
		return compiled;
	}

	/**
	 * Whether the mapping reads neither a table nor an object. A simple mapping is evaluated once, on a row without any cell.
	 *
	 * @return <code>true</code> without <code>source</code>, <code>forEachRowOf</code> and <code>forEachEntryOf</code>
	 */
	@JsonIgnore
	public boolean isSimple() {
		return source == null && forEachRowOf == null && forEachEntryOf == null;
	}

	/**
	 * The AWK name of the entry: {@link #entryAs}, <code>entry</code> by default.
	 *
	 * @return the name
	 */
	@JsonIgnore
	public String getEntryName() {
		return entryAs == null ? ForEach.DEFAULT_ENTRY_NAME : entryAs;
	}
}
