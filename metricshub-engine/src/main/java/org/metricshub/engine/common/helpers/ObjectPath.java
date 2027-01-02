package org.metricshub.engine.common.helpers;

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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The path of the entries of an object, such as <code>/nodes/disks</code>: the value of <code>entries</code>. Compiled
 * once, immutable.
 * <p>
 * The path walks the object from its root, one segment after the other:
 * <ul>
 * <li>a name goes to the member of that name of a map;</li>
 * <li><code>*</code> goes to every member of a map;</li>
 * <li>a list never appears in the path: a name and a <code>*</code> apply to each of its elements;</li>
 * <li>in a name, <code>~1</code> is a <code>/</code> and <code>~0</code> is a <code>~</code>, as in a JSON pointer.</li>
 * </ul>
 * Where the path ends, a map or a scalar is one entry and a list gives one entry per element. A missing member and a
 * <code>null</code> give no entry, nor does an empty list or an empty document. <code>/</code>, or no path, ends at the
 * root.
 */
public final class ObjectPath {

	private static final String WILDCARD = "*";

	/**
	 * An entry of an object.
	 *
	 * @param value The entry: a map, a list or a scalar, never <code>null</code>
	 * @param key   The name of the entry in the map that holds it, or its index in its list, from 0; the empty text for
	 *              the root
	 * @param path  Where the entry is: <code>/nodes[0]/disks[1]</code>, the syntax of the first column of
	 *              <code>json2Table</code>
	 * @param parents The maps the path went through, from the closest to the root, without the members that the path
	 *                goes to: a map that <code>*</code> went through keeps its texts, numbers and booleans. The same
	 *                instance for every entry that has the same parents
	 */
	public record Entry(Object value, Object key, String path, List<Map<String, Object>> parents) {}

	private final List<String> segments;

	private ObjectPath(final List<String> segments) {
		this.segments = segments;
	}

	/**
	 * Compiles a path.
	 *
	 * @param path The path, <code>null</code> or blank for the root
	 * @return the compiled path
	 * @throws IllegalArgumentException when the path does not start with <code>/</code>, or has an empty name
	 */
	public static ObjectPath of(final String path) {
		final String trimmed = path == null ? "" : path.trim();
		if (trimmed.isEmpty() || "/".equals(trimmed)) {
			return new ObjectPath(List.of());
		}
		if (trimmed.charAt(0) != '/') {
			throw new IllegalArgumentException("a path of entries starts with /");
		}
		final List<String> segments = new ArrayList<>();
		for (final String segment : trimmed.substring(1).split("/", -1)) {
			if (segment.isEmpty()) {
				throw new IllegalArgumentException("a path of entries has no empty name");
			}
			// ~1 first: ~01 is the name ~1
			segments.add(segment.replace("~1", "/").replace("~0", "~"));
		}
		return new ObjectPath(List.copyOf(segments));
	}

	/**
	 * The entries of an object.
	 *
	 * @param root The object
	 * @return the entries, in document order
	 */
	public List<Entry> entriesOf(final Object root) {
		final List<Entry> entries = new ArrayList<>();
		if (root instanceof Map<?, ?> map && map.isEmpty()) {
			// An empty document
			return entries;
		}
		walk(root, 0, "", "", List.of(), entries);
		return entries;
	}

	/**
	 * Walks a value from a segment to the end of the path.
	 *
	 * @param value   The value, which may be <code>null</code>
	 * @param index   The index of the next segment
	 * @param key     The name or the index of the value in what holds it
	 * @param path    Where the value is
	 * @param parents The maps that hold the value, from the closest
	 * @param entries Where the entries are added
	 */
	private void walk(
		final Object value,
		final int index,
		final Object key,
		final String path,
		final List<Map<String, Object>> parents,
		final List<Entry> entries
	) {
		final boolean last = index == segments.size();
		final boolean wildcard = !last && WILDCARD.equals(segments.get(index));
		if (value instanceof Map<?, ?> map) {
			if (last) {
				entries.add(new Entry(value, key, path.isEmpty() ? "/" : path, parents));
			} else if (wildcard) {
				final List<Map<String, Object>> chain = chain(parents, scalars(map));
				map.forEach((name, member) -> walk(member, index + 1, name, path + "/" + name, chain, entries));
			} else {
				final String name = segments.get(index);
				final Object member = map.get(name);
				if (member != null) {
					walk(member, index + 1, name, path + "/" + name, chain(parents, without(map, name)), entries);
				}
			}
		} else if (value instanceof List<?> list) {
			for (int i = 0; i < list.size(); i++) {
				final Object item = list.get(i);
				final String itemPath = path + "[" + i + "]";
				if (item == null) {
					continue;
				}
				if (last) {
					// An entry, whatever it is: a list of lists gives lists
					entries.add(new Entry(item, (long) i, itemPath, parents));
				} else {
					walk(item, index, (long) i, itemPath, parents, entries);
				}
			}
		} else if (last && value != null) {
			entries.add(new Entry(value, key, path, parents));
		}
	}

	private static List<Map<String, Object>> chain(
		final List<Map<String, Object>> parents,
		final Map<String, Object> closest
	) {
		final List<Map<String, Object>> chain = new ArrayList<>(parents.size() + 1);
		chain.add(closest);
		chain.addAll(parents);
		return Collections.unmodifiableList(chain);
	}

	/**
	 * The members of the map that are neither a map nor a list.
	 */
	private static Map<String, Object> scalars(final Map<?, ?> map) {
		final Map<String, Object> scalars = new LinkedHashMap<>();
		map.forEach((key, member) -> {
			if (!ObjectHelper.isContainer(member)) {
				scalars.put(String.valueOf(key), member);
			}
		});
		return scalars;
	}

	/**
	 * The map without the member that the path goes to. An AWK array is a copy of the whole value: a parent that holds
	 * its entries would copy them all for each of them.
	 */
	private static Map<String, Object> without(final Map<?, ?> map, final String name) {
		final Map<String, Object> others = new LinkedHashMap<>();
		map.forEach((key, member) -> {
			if (!name.equals(key)) {
				others.put(String.valueOf(key), member);
			}
		});
		return others;
	}
}
