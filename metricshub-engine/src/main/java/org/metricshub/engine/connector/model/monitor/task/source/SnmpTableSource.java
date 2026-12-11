package org.metricshub.engine.connector.model.monitor.task.source;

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
import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.metricshub.engine.common.helpers.StringHelper.addNonNull;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import java.util.function.UnaryOperator;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import org.metricshub.engine.connector.model.common.ExecuteForEachEntryOf;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Compute;

/**
 * Represents a source task for SNMP-based tables.
 */
@Data
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class SnmpTableSource extends SnmpSource {

	private static final long serialVersionUID = 1L;

	/**
	 * The columns to select from the SNMP table, a non-empty YAML list such as <code>[ ID, 1, 3 ]</code>.
	 */
	@NonNull
	@JsonSetter(nulls = FAIL, contentNulls = FAIL)
	private List<String> selectColumns;

	/**
	 * Constructs a new {@code SnmpTableSource} instance with the provided attributes.
	 *
	 * @param type                  the type of the source
	 * @param computes              the list of compute operations to be applied
	 * @param forceSerialization    flag indicating whether serialization should be forced
	 * @param continueOnFailure    whether a failure of the source lets its job go on
	 * @param keyColumns           the columns that key the table of the source in AWK, 1-based
	 * @param oid                   the SNMP OID to retrieve data
	 * @param selectColumns         the columns to select from the SNMP table
	 * @param key                   the key associated with the source
	 * @param executeForEachEntryOf the execute-for-each-entry-of information
	 */
	@Builder
	@JsonCreator
	public SnmpTableSource(
		@JsonProperty("type") String type,
		@JsonProperty("computes") List<Compute> computes,
		@JsonProperty("forceSerialization") boolean forceSerialization,
		@JsonProperty("continueOnFailure") boolean continueOnFailure,
		@JsonProperty("keyColumns") List<Integer> keyColumns,
		@JsonProperty(value = "oid", required = true) String oid,
		@JsonProperty(value = "selectColumns", required = true) @NonNull List<String> selectColumns,
		@JsonProperty("key") String key,
		@JsonProperty("executeForEachEntryOf") ExecuteForEachEntryOf executeForEachEntryOf
	) {
		super(type, computes, forceSerialization, continueOnFailure, keyColumns, oid, key, executeForEachEntryOf);
		if (selectColumns.isEmpty()) {
			throw new IllegalArgumentException("The selectColumns of an snmpTable source cannot be empty.");
		}
		this.selectColumns = new ArrayList<>(selectColumns);
	}

	/**
	 * Copy the current instance
	 *
	 * @return new {@link SnmpTableSource} instance
	 */
	public SnmpTableSource copy() {
		return SnmpTableSource.builder()
			.type(type)
			.key(key)
			.forceSerialization(forceSerialization)
			.continueOnFailure(continueOnFailure)
			.keyColumns(keyColumns)
			.computes(getComputes() != null ? new ArrayList<>(getComputes()) : null)
			.executeForEachEntryOf(executeForEachEntryOf != null ? executeForEachEntryOf.copy() : null)
			.oid(oid)
			.selectColumns(selectColumns)
			.build();
	}

	@Override
	public String toString() {
		final StringJoiner stringJoiner = new StringJoiner(NEW_LINE);

		stringJoiner.add(super.toString());

		addNonNull(stringJoiner, "- selectColumns=", selectColumns);

		return stringJoiner.toString();
	}

	@Override
	public void update(UnaryOperator<String> updater) {
		super.update(updater);
		if (selectColumns != null) {
			selectColumns.replaceAll(updater);
		}
	}
}
