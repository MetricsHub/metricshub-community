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

import static com.fasterxml.jackson.annotation.Nulls.FAIL;
import static com.fasterxml.jackson.annotation.Nulls.SKIP;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.metricshub.engine.common.helpers.StringHelper.addNonNull;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import org.metricshub.engine.connector.deserializer.custom.AwkVariablesDeserializer;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.strategy.source.compute.IComputeProcessor;

/**
 * Represents an Awk computation task for monitoring.
 * <p>
 * The <code>input</code> property, once how the script read the source result, is deprecated and ignored: the
 * script reads the source result as it is (#1559). A connector declaring it does not load: the content-type check
 * reports it (<code>inputDeclared</code>).
 * <p>
 * The <code>keep</code>, <code>exclude</code>, <code>separators</code> and <code>selectColumns</code> options, which
 * once filtered and split the lines the script printed, are removed: the script selects its lines and its columns
 * itself (#1623). A connector declaring one does not load: the content-type check reports each of them
 * (<code>removedOptions</code>).
 */
@Data
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class Awk extends Compute {

	private static final long serialVersionUID = 1L;

	/**
	 * The AWK script to be executed for the computation task.
	 */
	@NonNull
	@JsonSetter(nulls = FAIL)
	private String script;

	/**
	 * The variables to expose to the AWK script, indexed by variable name.
	 * <p>
	 * A value is a scalar ({@link String}), a list ({@link List}) or a map ({@link Map}), and lists and maps nest (see
	 * {@link AwkVariablesDeserializer}). A list is exposed to the script as an AWK array indexed from 0, a map as an AWK
	 * array indexed by its keys. A scalar referencing a source, such as
	 * <code>${source::monitors.disk.discovery.sources.raw}</code>, is exposed as an AWK array holding that source's
	 * table, any other scalar as a scalar (see {@link org.metricshub.engine.awk.AwkVariableHelper}).
	 */
	@JsonSetter(nulls = SKIP)
	private Map<String, Object> variables = new LinkedHashMap<>();

	/**
	 * What the script produces: {@link ContentType#TEXT} (the text the script printed, as it is) or
	 * {@link ContentType#TABLE} (each <code>print</code> is one row, the text of <code>printf</code> is split into rows
	* on <code>ORS</code> and into cells on <code>OFS</code>).
	 * Default text.
	 */
	@JsonSetter(nulls = SKIP)
	private ContentType output = ContentType.TEXT;

	/**
	 * What each exit code of the script means: a script that exits with a code other than 0 fails the source of the
	 * compute, and the error of the source is the message of that code, <code>Unspecified error</code> for a code
	 * that is not listed.
	 */
	@JsonSetter(nulls = SKIP)
	private Map<Integer, String> exitCodes = new LinkedHashMap<>();

	/**
	 * Whether the global variables the script leaves are kept from one successful run to the next, on the same host
	 * (see {@link org.metricshub.engine.awk.AwkMemory}). Default false: every run starts with no variable.
	 */
	private boolean persistent;

	/**
	 * Whether the connector writes the deprecated, ignored <code>input</code> property, which the content-type check
	 * reports. Never serialized, not part of the equality, not copied.
	 */
	@JsonIgnore
	@EqualsAndHashCode.Exclude
	private boolean inputDeclared;

	/**
	 * Records that the connector writes the deprecated <code>input</code> property, whose value is ignored.
	 *
	 * @param input The ignored value
	 */
	@JsonSetter("input")
	private void declareInput(final Object input) {
		inputDeclared = true;
	}

	/**
	 * The removed options the connector writes, among <code>keep</code>, <code>exclude</code>,
	 * <code>separators</code> and <code>selectColumns</code>, sorted by name, which the content-type check reports.
	 * Never serialized, not part of the equality, not copied.
	 */
	@JsonIgnore
	@EqualsAndHashCode.Exclude
	private Set<String> removedOptions = new TreeSet<>();

	@JsonSetter("keep")
	private void declareKeep(final Object keep) {
		removedOptions.add("keep");
	}

	@JsonSetter("exclude")
	private void declareExclude(final Object exclude) {
		removedOptions.add("exclude");
	}

	@JsonSetter("separators")
	private void declareSeparators(final Object separators) {
		removedOptions.add("separators");
	}

	@JsonSetter("selectColumns")
	private void declareSelectColumns(final Object selectColumns) {
		removedOptions.add("selectColumns");
	}

	/**
	 * Construct a new instance of Awk.
	 *
	 * @param type      The type of the computation task.
	 * @param script    The AWK script to be executed.
	 * @param variables The variables to expose to the AWK script.
	 * @param output    What the script produces, null for text.
	 * @param exitCodes What each exit code of the script means.
	 * @param persistent Whether the global variables are kept from one run to the next.
	 */
	@Builder
	@JsonCreator
	public Awk(
		@JsonProperty("type") String type,
		@JsonProperty(value = "script", required = true) @NonNull String script,
		@JsonProperty("variables") @JsonDeserialize(using = AwkVariablesDeserializer.class) Map<String, ?> variables,
		@JsonProperty("output") ContentType output,
		@JsonProperty("exitCodes") Map<Integer, String> exitCodes,
		@JsonProperty("persistent") Boolean persistent
	) {
		super(type);
		this.script = script;
		this.variables = variables == null ? new LinkedHashMap<>() : AwkVariablesDeserializer.copy(variables);
		this.output = output == null ? ContentType.TEXT : output;
		this.exitCodes = exitCodes == null ? new LinkedHashMap<>() : new LinkedHashMap<>(exitCodes);
		this.persistent = Boolean.TRUE.equals(persistent);
	}

	/**
	 * None: the script reads the source result as it is at run time, a text the traditional way (the lines are the
	 * records, split on <code>FS</code>), a table structured (each row is a record whose cells are
	 * <code>$1..$NF</code>, nothing is serialized). To read a table as text, write a <code>toText</code> before.
	 *
	 * @return null
	 */
	@Override
	public ContentType getInputContentType() {
		return null;
	}

	@Override
	public ContentType getOutputContentType() {
		return output == null ? ContentType.TEXT : output;
	}

	@Override
	public String toString() {
		final StringJoiner stringJoiner = new StringJoiner(NEW_LINE);

		stringJoiner.add(super.toString());

		addNonNull(stringJoiner, "- script=", script);
		addNonNull(stringJoiner, "- variables=", variables != null && variables.isEmpty() ? null : variables);
		addNonNull(stringJoiner, "- output=", output == ContentType.TABLE ? output : null);
		addNonNull(stringJoiner, "- exitCodes=", exitCodes != null && exitCodes.isEmpty() ? null : exitCodes);
		addNonNull(stringJoiner, "- persistent=", persistent ? true : null);

		return stringJoiner.toString();
	}

	@Override
	public Awk copy() {
		return Awk.builder()
			.type(type)
			.script(script)
			.variables(variables)
			.output(output)
			.exitCodes(exitCodes)
			.persistent(persistent)
			.build();
	}

	@Override
	public void update(UnaryOperator<String> updater) {
		// Nothing to update. The script is deliberately left out, as in the awk source: it is code, and no reference
		// is replaced in it. A script receives a value (${param::days}, ${attribute::id}, a source) through its
		// variables, which are deliberately not updated here: every reference they hold, source references included,
		// is resolved in one pass by AwkVariableHelper just before the script runs
	}

	@Override
	public void accept(IComputeProcessor computeProcessor) {
		computeProcessor.process(this);
	}
}
