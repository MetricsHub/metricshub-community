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

import static com.fasterxml.jackson.annotation.Nulls.FAIL;
import static com.fasterxml.jackson.annotation.Nulls.SKIP;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.EMPTY;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.metricshub.engine.common.helpers.StringHelper.addNonNull;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import java.util.stream.Collectors;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import org.metricshub.engine.connector.deserializer.custom.NonBlankDeserializer;
import org.metricshub.engine.connector.deserializer.custom.PositiveIntegerDeserializer;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Compute;

/**
 * Represents a configuration for executing an operation for each entry of a specified source.
 */
@Data
@NoArgsConstructor
public class ExecuteForEachEntryOf implements Serializable {

	private static final long serialVersionUID = 1L;

	/**
	 * The source for executing the operation for each entry.
	 */
	@NonNull
	@JsonSetter(nulls = FAIL)
	@JsonDeserialize(using = NonBlankDeserializer.class)
	private String source;

	/**
	 * The method used to concatenate entries.
	 */
	@JsonSetter(nulls = SKIP)
	private IEntryConcatMethod concatMethod = EntryConcatMethod.LIST;

	/**
	 * The sleep integer in ms.
	 */
	@JsonDeserialize(using = PositiveIntegerDeserializer.class)
	@JsonSetter(nulls = SKIP)
	private Integer sleep;

	/**
	 * The maximum number of entries processed concurrently. Absent or 1 means sequential.
	 */
	@JsonDeserialize(using = PositiveIntegerDeserializer.class)
	@JsonSetter(nulls = SKIP)
	private Integer maxParallel;

	/**
	 * The computes run on the result of each entry, before the results are concatenated. An awk compute reads the entry
	 * as the array <code>entry</code>, indexed from 0: <code>entry[0]</code> is its first column.
	 */
	@JsonSetter(nulls = SKIP)
	private List<Compute> computes = new ArrayList<>();

	/**
	 * Constructs an instance of {@link ExecuteForEachEntryOf}.
	 *
	 * @param source       The source for executing the operation for each entry.
	 * @param concatMethod The method used to concatenate entries.
	 * @param sleep        The sleep integer in ms.
	 * @param maxParallel  The maximum number of entries processed concurrently.
	 * @param computes     The computes run on the result of each entry, before the concatenation.
	 */
	@Builder
	@JsonCreator
	public ExecuteForEachEntryOf(
		@JsonProperty(value = "source", required = true) @NonNull String source,
		@JsonProperty("concatMethod") IEntryConcatMethod concatMethod,
		@JsonProperty(value = "sleep", required = false) Integer sleep,
		@JsonProperty(value = "maxParallel", required = false) Integer maxParallel,
		@JsonProperty(value = "computes", required = false) List<Compute> computes
	) {
		this.source = source;
		this.concatMethod = concatMethod == null ? EntryConcatMethod.LIST : concatMethod;
		this.sleep = sleep;
		this.maxParallel = maxParallel;
		this.computes = computes == null ? new ArrayList<>() : computes;
	}

	/**
	 * Constructs a sequential instance of {@link ExecuteForEachEntryOf} (kept for API compatibility).
	 *
	 * @param source       The source for executing the operation for each entry.
	 * @param concatMethod The method used to concatenate entries.
	 * @param sleep        The sleep integer in ms.
	 */
	public ExecuteForEachEntryOf(@NonNull String source, IEntryConcatMethod concatMethod, Integer sleep) {
		this(source, concatMethod, sleep, null, null);
	}

	/**
	 * Creates a copy of the current {@link ExecuteForEachEntryOf} instance.
	 *
	 * @return A new instance of {@link ExecuteForEachEntryOf} with the same source and concatenation method.
	 */
	public ExecuteForEachEntryOf copy() {
		return ExecuteForEachEntryOf.builder()
			.source(source)
			.concatMethod(concatMethod.copy())
			.sleep(sleep)
			.maxParallel(maxParallel)
			.computes(computes.stream().map(Compute::copy).collect(Collectors.toCollection(ArrayList::new)))
			.build();
	}

	@Override
	public String toString() {
		final StringJoiner stringJoiner = new StringJoiner(NEW_LINE);

		addNonNull(stringJoiner, "- executeForEachEntryOf=", source);
		addNonNull(stringJoiner, "- concatMethod=", concatMethod != null ? concatMethod.getDescription() : EMPTY);
		addNonNull(stringJoiner, "- sleep=", sleep);
		addNonNull(stringJoiner, "- maxParallel=", maxParallel);
		if (!computes.isEmpty()) {
			addNonNull(stringJoiner, "- computes=", computes.size());
		}

		return stringJoiner.toString();
	}
}
