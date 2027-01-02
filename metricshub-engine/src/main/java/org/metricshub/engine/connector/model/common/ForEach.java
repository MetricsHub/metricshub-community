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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.metricshub.engine.common.helpers.StringHelper.addNonNull;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import java.util.stream.Collectors;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NonNull;
import org.metricshub.engine.connector.deserializer.custom.NonBlankDeserializer;
import org.metricshub.engine.connector.deserializer.custom.PositiveIntegerDeserializer;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Compute;

/**
 * Runs a source for each row of a table or each entry of an object: the <code>forEach</code> of a source, which
 * replaces <code>executeForEachEntryOf</code>.
 * <p>
 * The fields of the source read the entry through AWK expressions, <code>${= entry["id"]}</code> in a text or
 * <code>= entry["id"]</code> as the whole value, and not as <code>$1</code>.
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class ForEach extends ExecuteForEachEntryOf {

	private static final long serialVersionUID = 1L;

	/**
	 * The AWK name of the entry when <code>entryAs</code> gives none.
	 */
	public static final String DEFAULT_ENTRY_NAME = "entry";

	/**
	 * The path of the entries of an object, <code>null</code> for its root, see
	 * {@link org.metricshub.engine.common.helpers.ObjectPath}.
	 */
	private final String entries;

	/**
	 * The AWK name of the entry.
	 */
	private final String entryAs;

	/**
	 * An expression: only the entries for which it is true run, <code>null</code> for all.
	 */
	private final String where;

	/**
	 * Constructs an instance of {@link ForEach}.
	 *
	 * @param in           The reference of the source that gives the entries.
	 * @param entries      The path of the entries, on an object.
	 * @param entryAs      The AWK name of the entry, null for <code>entry</code>.
	 * @param where        The expression that selects the entries, null for all.
	 * @param concatMethod The method used to concatenate the results.
	 * @param sleep        The pause between two entries, in ms.
	 * @param maxParallel  The maximum number of entries processed concurrently.
	 * @param computes     The computes run on the result of each entry, before the concatenation.
	 */
	@JsonCreator
	public ForEach(
		@JsonProperty(value = "in", required = true) @JsonDeserialize(
			using = NonBlankDeserializer.class
		) @NonNull String in,
		@JsonProperty("entries") String entries,
		@JsonProperty("entryAs") String entryAs,
		@JsonProperty("where") String where,
		@JsonProperty("concatMethod") IEntryConcatMethod concatMethod,
		@JsonProperty("sleep") @JsonDeserialize(using = PositiveIntegerDeserializer.class) Integer sleep,
		@JsonProperty("maxParallel") @JsonDeserialize(using = PositiveIntegerDeserializer.class) Integer maxParallel,
		@JsonProperty("computes") List<Compute> computes
	) {
		super(in, concatMethod, sleep, maxParallel, computes);
		this.entries = entries;
		this.entryAs = entryAs == null ? DEFAULT_ENTRY_NAME : entryAs;
		this.where = where;
	}

	@Override
	public ForEach copy() {
		return new ForEach(
			getSource(),
			entries,
			entryAs,
			where,
			getConcatMethod().copy(),
			getSleep(),
			getMaxParallel(),
			getComputes().stream().map(Compute::copy).collect(Collectors.toCollection(ArrayList::new))
		);
	}

	@Override
	public String toString() {
		final StringJoiner stringJoiner = new StringJoiner(NEW_LINE);

		addNonNull(stringJoiner, "- forEach.in=", getSource());
		addNonNull(stringJoiner, "- entries=", entries);
		addNonNull(stringJoiner, "- entryAs=", entryAs);
		addNonNull(stringJoiner, "- where=", where);
		addNonNull(stringJoiner, "- concatMethod=", getConcatMethod().getDescription());
		addNonNull(stringJoiner, "- sleep=", getSleep());
		addNonNull(stringJoiner, "- maxParallel=", getMaxParallel());
		if (!getComputes().isEmpty()) {
			addNonNull(stringJoiner, "- computes=", getComputes().size());
		}

		return stringJoiner.toString();
	}
}
