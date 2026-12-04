package org.metricshub.engine.awk;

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

import io.jawk.jrt.InputSource;
import java.util.List;

/**
 * Feeds a table to an AWK script as structured records: each row is one record whose cells are
 * <code>$1..$NF</code>. Nothing is serialized, no field separator is involved, so a <code>;</code> inside a cell
 * cannot move a column. Jawk reads a <code>null</code> cell as an empty field.
 * <p>
 * <code>$0</code> is not provided: Jawk synthesizes it only when the script reads it, joining the cells with the
 * <code>FS</code> in force when the record was read, taken literally (with <code>BEGIN { FS = "@" }</code>, the
 * cells <code>b</code> and <code>c d</code> make <code>b@c d</code>), or with <code>OFS</code> once the script
 * assigned a field or <code>NF</code>.
 */
public class TableInputSource implements InputSource {

	private final List<List<String>> rows;
	private int index = -1;
	private List<String> fields;

	/**
	 * A source over the rows of a table.
	 *
	 * @param rows The rows, null meaning no record
	 */
	public TableInputSource(final List<List<String>> rows) {
		this.rows = rows == null ? List.of() : rows;
	}

	/**
	 * Reads the table again from its first row.
	 */
	public void rewind() {
		index = -1;
		fields = null;
	}

	@Override
	public boolean nextRecord() {
		if (index + 1 >= rows.size()) {
			fields = null;
			return false;
		}
		fields = rows.get(++index);
		return true;
	}

	@Override
	public String getRecordText() {
		return null;
	}

	@Override
	public List<String> getFields() {
		return fields;
	}

	@Override
	public boolean isFromFilenameList() {
		return false;
	}
}
