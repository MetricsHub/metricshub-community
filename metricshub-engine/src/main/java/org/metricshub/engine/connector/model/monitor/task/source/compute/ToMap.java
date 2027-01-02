package org.metricshub.engine.connector.model.monitor.task.source.compute;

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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.metricshub.engine.common.helpers.StringHelper.addNonNull;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import java.util.function.UnaryOperator;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import org.metricshub.engine.connector.model.common.ContentType;

/**
 * Turns the rows of a table, or the entries of an object, into an object: a map of them by key, which AWK reads as
 * <code>status["Uptime"]</code>.
 * <ul>
 * <li>On a table, {@link #keyColumns} are the columns of the key, see
 * {@link org.metricshub.engine.awk.AwkNames#tableValue(List, List)}.</li>
 * <li>On an object, {@link #entries} is the path of the entries, and {@link #key} the AWK expression of the key of
 * each.</li>
 * </ul>
 */
@Data
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class ToMap extends Compute {

	private static final long serialVersionUID = 1L;

	/**
	 * The columns of the key, 1-based, on a table.
	 */
	private List<Integer> keyColumns;

	/**
	 * The path of the entries of an object, <code>null</code> for its root, see
	 * {@link org.metricshub.engine.common.helpers.ObjectPath}.
	 */
	private String entries;

	/**
	 * The key of an entry of an object: an expression (<code>= entry["id"]</code>).
	 */
	private String key;

	/**
	 * Construct a new instance of ToMap.
	 *
	 * @param type       The type of the computation task.
	 * @param keyColumns The columns of the key, on a table.
	 * @param entries    The path of the entries, on an object.
	 * @param key        The key of an entry, on an object.
	 */
	@Builder
	@JsonCreator
	public ToMap(
		@JsonProperty("type") String type,
		@JsonProperty("keyColumns") List<Integer> keyColumns,
		@JsonProperty("entries") String entries,
		@JsonProperty("key") String key
	) {
		super(type);
		if (keyColumns != null && keyColumns.stream().anyMatch(column -> column == null || column < 1)) {
			throw new IllegalArgumentException("toMap: the column numbers of keyColumns start at 1.");
		}
		final boolean columns = keyColumns != null && !keyColumns.isEmpty();
		if (columns == (key != null) || (columns && entries != null)) {
			throw new IllegalArgumentException("toMap: write keyColumns for a table, or key (and entries) for an object.");
		}
		this.keyColumns = columns ? new ArrayList<>(keyColumns) : null;
		this.entries = entries;
		this.key = key;
	}

	@Override
	public ContentType getInputContentType() {
		return key != null ? ContentType.OBJECT : ContentType.TABLE;
	}

	@Override
	public ContentType getOutputContentType() {
		return ContentType.OBJECT;
	}

	@Override
	public String toString() {
		final StringJoiner stringJoiner = new StringJoiner(NEW_LINE);
		stringJoiner.add(super.toString());
		addNonNull(stringJoiner, "- keyColumns=", keyColumns);
		addNonNull(stringJoiner, "- entries=", entries);
		addNonNull(stringJoiner, "- key=", key);
		return stringJoiner.toString();
	}

	@Override
	public ToMap copy() {
		return ToMap.builder().type(type).keyColumns(keyColumns).entries(entries).key(key).build();
	}

	@Override
	public void update(UnaryOperator<String> updater) {
		// The key is AWK: no reference is replaced in it
	}
}
