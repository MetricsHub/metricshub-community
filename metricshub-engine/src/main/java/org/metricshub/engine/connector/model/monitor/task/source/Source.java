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

import static com.fasterxml.jackson.annotation.Nulls.SKIP;
import static org.metricshub.engine.common.helpers.JsonHelper.SMALL_USER_FRIENDLY_MAPPER;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.EMPTY;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.metricshub.engine.common.helpers.StringHelper.addNonNull;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.annotation.JsonTypeResolver;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.function.UnaryOperator;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.metricshub.engine.connector.deserializer.custom.SourceTypeResolverBuilder;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.common.EntryConcatMethod;
import org.metricshub.engine.connector.model.common.ExecuteForEachEntryOf;
import org.metricshub.engine.connector.model.common.ForEach;
import org.metricshub.engine.connector.model.common.IEntryConcatMethod;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Compute;
import org.metricshub.engine.connector.parser.SourceKeyProcessor;

/**
 * An abstract class representing a data source in the MetricsHub engine.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type", visible = true)
@JsonTypeResolver(SourceTypeResolverBuilder.class)
@JsonSubTypes(
	{
		@JsonSubTypes.Type(value = CopySource.class, name = "copy"),
		@JsonSubTypes.Type(value = HttpSource.class, name = "http"),
		@JsonSubTypes.Type(value = IpmiSource.class, name = "ipmi"),
		@JsonSubTypes.Type(value = IpmiSelSource.class, name = "ipmiSel"),
		@JsonSubTypes.Type(value = IpmiRawSource.class, name = "ipmiRaw"),
		@JsonSubTypes.Type(value = CommandLineSource.class, name = "commandLine"),
		@JsonSubTypes.Type(value = JawkSource.class, name = "awk"),
		@JsonSubTypes.Type(value = SnmpGetSource.class, name = "snmpGet"),
		@JsonSubTypes.Type(value = SnmpTableSource.class, name = "snmpTable"),
		@JsonSubTypes.Type(value = InternalDbQuerySource.class, name = "internalDbQuery"),
		@JsonSubTypes.Type(value = StaticSource.class, name = "static"),
		@JsonSubTypes.Type(value = TableJoinSource.class, name = "tableJoin"),
		@JsonSubTypes.Type(value = TableUnionSource.class, name = "tableUnion"),
		@JsonSubTypes.Type(value = TextUnionSource.class, name = "textUnion"),
		@JsonSubTypes.Type(value = WbemSource.class, name = "wbem"),
		@JsonSubTypes.Type(value = WmiSource.class, name = "wmi"),
		@JsonSubTypes.Type(value = SqlSource.class, name = "sql"),
		@JsonSubTypes.Type(value = JmxSource.class, name = "jmx"),
		@JsonSubTypes.Type(value = EventLogSource.class, name = "eventLog"),
		@JsonSubTypes.Type(value = ListFilesSource.class, name = "listFiles"),
		@JsonSubTypes.Type(value = ReadFileSource.class, name = "readFile") }
)
@Data
@NoArgsConstructor
public abstract class Source implements Serializable {

	private static final long serialVersionUID = 1L;

	private static final String BOTH_FOR_EACH = "A source has both forEach and executeForEachEntryOf: write forEach alone.";

	/**
	 * The type of the data source.
	 */
	protected String type;

	/**
	 * List of compute operations to be performed on the source data.
	 * It is annotated with @JsonSetter to skip null values during deserialization.
	 */
	@JsonSetter(nulls = SKIP)
	private List<Compute> computes = new ArrayList<>();

	/**
	 * Flag indicating whether the source should be force-serialized.
	 */
	protected boolean forceSerialization;

	/**
	 * Whether the job goes on when the source fails, with the empty result of the source's type. By default, a failure
	 * interrupts the job (its computes, its next sources and its mapping) or the tool, which returns the error.
	 */
	protected boolean continueOnFailure;

	/**
	 * The columns that key the table of the source, 1-based: its name in AWK is then a map keyed by them, their cells
	 * joined with <code>SUBSEP</code>. <code>null</code> or empty: the name is the table.
	 */
	protected List<Integer> keyColumns;

	/**
	 * A key associated with the source, this key is automatically set during the pre processing phase of the connector.
	 * See {@link SourceKeyProcessor}
	 */
	protected String key;

	/**
	 * Configuration for executing an operation for each entry of the source: an <code>executeForEachEntryOf</code> or a
	 * <code>forEach</code> ({@link ForEach}).
	 */
	// Serialized whole, its computes included: the references of a source are found in its serialized form
	@JsonProperty("executeForEachEntryOf")
	protected ExecuteForEachEntryOf executeForEachEntryOf;

	/**
	 * Set of references associated with the source.
	 */
	private Set<String> references = new HashSet<>();

	protected Source(
		String type,
		List<Compute> computes,
		boolean forceSerialization,
		boolean continueOnFailure,
		List<Integer> keyColumns,
		String key,
		ExecuteForEachEntryOf executeForEachEntryOf
	) {
		if (keyColumns != null && keyColumns.stream().anyMatch(column -> column == null || column < 1)) {
			throw new IllegalArgumentException("keyColumns: the column numbers start at 1.");
		}
		this.type = type;
		this.computes = computes == null ? new ArrayList<>() : computes;
		this.forceSerialization = forceSerialization;
		this.continueOnFailure = continueOnFailure;
		this.keyColumns = keyColumns;
		this.key = key;
		this.executeForEachEntryOf = executeForEachEntryOf;
		this.references = new HashSet<>();
	}

	/**
	 * Create a Source of specified type from a Map of key-values
	 *
	 * @param <T> Class of the source to create
	 * @param clazz Class of the source
	 * @param map Map to be converted to a source
	 * @return a Source instance built from the specified map
	 */
	public static <T extends Source> T fromMap(Class<T> clazz, Map<Object, Object> map) {
		return SMALL_USER_FRIENDLY_MAPPER.convertValue(map, clazz);
	}

	/**
	 * Sets the <code>executeForEachEntryOf</code> of the source, unless it has a <code>forEach</code>.
	 *
	 * @param executeForEachEntryOf What the source runs for each entry of
	 */
	@JsonProperty("executeForEachEntryOf")
	public void setExecuteForEachEntryOf(final ExecuteForEachEntryOf executeForEachEntryOf) {
		if (executeForEachEntryOf != null && this.executeForEachEntryOf instanceof ForEach) {
			throw new IllegalArgumentException(BOTH_FOR_EACH);
		}
		this.executeForEachEntryOf = executeForEachEntryOf;
	}

	/**
	 * Sets the <code>forEach</code> of the source, which replaces <code>executeForEachEntryOf</code>.
	 *
	 * @param forEach What the source runs for each entry of
	 */
	@JsonProperty("forEach")
	public void setForEach(final ForEach forEach) {
		if (forEach != null && executeForEachEntryOf != null) {
			throw new IllegalArgumentException(BOTH_FOR_EACH);
		}
		if (forEach != null) {
			executeForEachEntryOf = forEach;
		}
	}

	/**
	 * The <code>forEach</code> of the source.
	 *
	 * @return the <code>forEach</code>, <code>null</code> for a source that runs once or has an
	 *         <code>executeForEachEntryOf</code>
	 */
	@JsonIgnore
	public ForEach getForEach() {
		return executeForEachEntryOf instanceof ForEach forEach ? forEach : null;
	}

	/**
	 * The content type this source produces, before its computes run: text for <code>http</code>, <code>file</code>,
	 * <code>readFile</code>, <code>ipmi</code>, <code>commandLine</code>, <code>textUnion</code>, and the
	 * <code>snmpGet</code> and
	 * <code>awk</code> sources without <code>output: table</code>, an object for <code>http</code> with
	 * <code>output: object</code>, a table for every other source
	 * (<code>ipmiRaw</code> included: its result is one row holding the request and the response).
	 * A static property of the class, except the <code>output</code> field of <code>snmpGet</code>,
	 * <code>awk</code> and <code>http</code>.
	 *
	 * @return the output content type
	 */
	@JsonIgnore
	public ContentType getOutputContentType() {
		return ContentType.TABLE;
	}

	/**
	 * Whether this source is incremental: each poll only returns the entries added since the previous one, from a
	 * cursor kept in the connector namespace. Such a source is never retried, and its cursors roll back with a job whose
	 * mapping is skipped.
	 *
	 * @return {@code true} for an incremental source
	 */
	@JsonIgnore
	public boolean isIncremental() {
		return false;
	}

	/**
	 * Whether the result of this source is written in the logs only when the host enables
	 * <code>logFileSourceDetails</code>, such as the content of a file. Otherwise only its header is logged.
	 *
	 * @return {@code true} when the result is logged on demand only
	 */
	@JsonIgnore
	public boolean isResultLoggedOnDemand() {
		return false;
	}

	/**
	 * The content type of the result of this source, before its computes run: text for a source run for each entry
	 * of another and concatenated as JSON or custom text, what the computes of an entry end in for one concatenated
	 * as a list, {@link #getOutputContentType()} otherwise.
	 *
	 * @return the result content type
	 */
	@JsonIgnore
	public ContentType getResultContentType() {
		if (!isExecuteForEachEntryOf()) {
			return getOutputContentType();
		}
		if (getEntryConcatMethod() != EntryConcatMethod.LIST) {
			return ContentType.TEXT;
		}
		ContentType type = getOutputContentType();
		for (final Compute compute : getEntryComputes()) {
			type = compute.getOutputContentType(type);
		}
		return type;
	}

	/**
	 * The computes run on the result of each entry of the source run for each entry of another, before the results
	 * are concatenated.
	 *
	 * @return the computes, empty when there is none or the source does not run for each entry
	 */
	@JsonIgnore
	public List<Compute> getEntryComputes() {
		return executeForEachEntryOf != null && executeForEachEntryOf.getComputes() != null
			? executeForEachEntryOf.getComputes()
			: List.of();
	}

	/**
	 * Creates a copy of the source.
	 *
	 * @return A new Source instance that is a copy of the original.
	 */
	public abstract Source copy();

	/**
	 * Updates the source based on the provided updater function.
	 *
	 * @param updater The updater function to modify the source.
	 */
	public abstract void update(UnaryOperator<String> updater);

	@Override
	public String toString() {
		final StringJoiner stringJoiner = new StringJoiner(NEW_LINE);

		stringJoiner.add(new StringBuilder("- ").append(key).append(".type=").append(this.getClass().getSimpleName()));

		addNonNull(stringJoiner, "- forceSerialization=", isForceSerialization());
		addNonNull(stringJoiner, "- continueOnFailure=", isContinueOnFailure());
		addNonNull(stringJoiner, "- keyColumns=", keyColumns);
		// A small trick here because the executeForEachEntryOf.toString value is already
		// formatted that's why we don't need a prefix for the string value of the nested executeForEachEntryOf
		addNonNull(stringJoiner, EMPTY, executeForEachEntryOf != null ? executeForEachEntryOf.toString() : null);

		return stringJoiner.toString();
	}

	/**
	 * Whether the {@link ExecuteForEachEntryOf} is present in the {@link Source} or
	 * not
	 *
	 * @return <code>true</code> if {@link ExecuteForEachEntryOf} is present otherwise
	 *         <code>false</code>
	 */
	@JsonIgnore
	public boolean isExecuteForEachEntryOf() {
		return (executeForEachEntryOf != null &&
			executeForEachEntryOf.getSource() != null &&
			!executeForEachEntryOf.getSource().isBlank());
	}

	/**
	 * Get the {@link EntryConcatMethod} value
	 *
	 * @return {@link EntryConcatMethod} enum value
	 */
	public IEntryConcatMethod getEntryConcatMethod() {
		return executeForEachEntryOf != null ? executeForEachEntryOf.getConcatMethod() : null;
	}

	/**
	 * Get the executeForEachEntryOf string value
	 *
	 * @return String value
	 */
	@JsonIgnore
	public String getExecuteForEachEntryOf() {
		return executeForEachEntryOf != null ? executeForEachEntryOf.getSource() : null;
	}

	/**
	 * Get the executeForEachEntryOf sleep Integer value
	 *
	 * @return Integer value
	 */
	public Integer getSleepExecuteForEachEntryOf() {
		return executeForEachEntryOf != null ? executeForEachEntryOf.getSleep() : null;
	}

	/**
	 * Get the executeForEachEntryOf maxParallel Integer value
	 *
	 * @return Integer value
	 */
	public Integer getMaxParallelExecuteForEachEntryOf() {
		return executeForEachEntryOf != null ? executeForEachEntryOf.getMaxParallel() : null;
	}
}
