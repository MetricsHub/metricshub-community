package org.metricshub.engine.xflat.types;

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

import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

public class SearchPathNode {

	private static final int IS_BEFORE = -1;
	private static final int IS_AFTER = 1;

	private final SearchPathElement element;
	private final Set<SearchPathNode> nexts = new TreeSet<>(SearchPathNode::compare);

	public SearchPathNode(final SearchPathElement element) {
		this.element = element;
	}

	public void addNode(final SearchPathNode element) {
		nexts.add(element);
	}

	public SearchPathElement getElement() {
		return element;
	}

	public Set<SearchPathNode> getNexts() {
		return nexts;
	}

	@Override
	public int hashCode() {
		return Objects.hash(element, nexts);
	}

	@Override
	public boolean equals(final Object obj) {
		if (this == obj) {
			return true;
		}
		if (obj == null) {
			return false;
		}
		if (!(obj instanceof SearchPathNode)) {
			return false;
		}
		final SearchPathNode other = (SearchPathNode) obj;
		return Objects.equals(element, other.element) && Objects.equals(nexts, other.nexts);
	}

	@Override
	public String toString() {
		return "SearchPathNode [element=" + element + ", nexts=" + nexts + "]";
	}

	/**
	 * <p>compare element by type and name.
	 * the order is by type:
	 * <li>property in attribute</li>
	 * <li>property in tag</i>
	 * <li>element</li>
	 * <li>if the type is the same: compare by name</i>
	 * </p>
	 *
	 * @param node1
	 * @param node2
	 * @return
	 */
	private static int compare(final SearchPathNode node1, final SearchPathNode node2) {
		// @formatter:off
		// CHECKSTYLE:OFF
		if (
			(node1.getElement() instanceof SearchPathElementAttribute) &&
			!(node2.getElement() instanceof SearchPathElementAttribute)
		) {
			return IS_BEFORE;
		}

		if (
			!(node1.getElement() instanceof SearchPathElementAttribute) &&
			(node2.getElement() instanceof SearchPathElementAttribute)
		) {
			return IS_AFTER;
		}
		// CHECKSTYLE:ON
		// @formatter:on
		if (
			(node1.getElement() instanceof SearchPathElementProperty) && (node2.getElement() instanceof SearchPathElement)
		) {
			return IS_BEFORE;
		}

		if (
			(node1.getElement() instanceof SearchPathElement) && (node2.getElement() instanceof SearchPathElementProperty)
		) {
			return IS_AFTER;
		}

		return node1.getElement().getName().compareToIgnoreCase(node2.getElement().getName());
	}
}
