package org.metricshub.engine.connector.model.common;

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

/**
 * The content type of a source result: free text (lines), a table (rows of cells) or an object (a parsed document).
 * <p>
 * The content type is a static property of each source and compute class, except the <code>output</code> field of some
 * of them: a source declares the type it produces, a compute declares the type it consumes and the type it produces.
 * A connector writes the conversions (<code>toText</code>, <code>toTable</code>, <code>toObject</code>) between a
 * producer and a consumer of different types.
 */
public enum ContentType {
	/** Free text: lines separated by line feeds. */
	TEXT,
	/** A table: rows of cells. */
	TABLE,
	/**
	 * An object: a JSON or XML document, parsed (see {@link org.metricshub.engine.common.helpers.ObjectHelper}): maps,
	 * lists and scalars, at any depth. AWK reads it as an array of arrays.
	 */
	OBJECT
}
