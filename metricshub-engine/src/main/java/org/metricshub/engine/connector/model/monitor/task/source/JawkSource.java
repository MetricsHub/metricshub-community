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
import static com.fasterxml.jackson.annotation.Nulls.SKIP;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.SOURCE_REF_PATTERN;
import static org.metricshub.engine.common.helpers.StringHelper.addNonNull;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.UnaryOperator;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import org.metricshub.engine.connector.deserializer.custom.AwkVariablesDeserializer;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.common.ExecuteForEachEntryOf;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Compute;

/**
 * Represents a source that executes an jawk script to retrieve data.
 * <p>
 * The <code>inputFormat</code> property, once how the script read its input, is deprecated and ignored: an input
 * that is a single source reference is read as that source is (#1559). A connector declaring it does not load: the
 * content-type check reports it (<code>inputFormatDeclared</code>).
 * <p>
 * The <code>separators</code> property, which nothing read, is removed (#1623). A connector declaring it does not
 * load: the content-type check reports it (<code>separatorsDeclared</code>).
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class JawkSource extends Source {

	private static final long serialVersionUID = 1L;

	/**
	 * The JAWK script to be executed for the computation task.
	 */
	@NonNull
	@JsonSetter(nulls = FAIL)
	private String script;

	/**
	 * The input on which to execute the JAWK task: a text, or a single source reference, which the script reads as
	 * that source is at run time (a table structured, a text the traditional way).
	 */
	@JsonSetter(nulls = SKIP)
	private String input;

	/**
	 * The variables to expose to the JAWK script, indexed by variable name.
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
	 * What each exit code of the script means: a script that exits with a code other than 0 fails the source, and
	 * the error of the source is the message of that code, <code>Unspecified error</code> for a code that is not
	 * listed.
	 */
	@JsonSetter(nulls = SKIP)
	private Map<Integer, String> exitCodes = new LinkedHashMap<>();

	/**
	 * Whether the global variables the script leaves are kept from one successful run to the next, on the same host
	 * (see {@link org.metricshub.engine.awk.AwkMemory}). Default false: every run starts with no variable.
	 */
	private boolean persistent;

	/**
	 * Whether the connector writes the deprecated, ignored <code>inputFormat</code> property, which the content-type
	 * check reports. Never serialized, not part of the equality, not copied.
	 */
	@JsonIgnore
	@EqualsAndHashCode.Exclude
	private boolean inputFormatDeclared;

	/**
	 * Records that the connector writes the deprecated <code>inputFormat</code> property, whose value is ignored.
	 *
	 * @param inputFormat The ignored value
	 */
	@JsonSetter("inputFormat")
	private void declareInputFormat(final Object inputFormat) {
		inputFormatDeclared = true;
	}

	/**
	 * Whether the connector writes the removed <code>separators</code> property, which the content-type check
	 * reports. Never serialized, not part of the equality, not copied.
	 */
	@JsonIgnore
	@EqualsAndHashCode.Exclude
	private boolean separatorsDeclared;

	/**
	 * Records that the connector writes the removed <code>separators</code> property.
	 *
	 * @param separators The ignored value
	 */
	@JsonSetter("separators")
	private void declareSeparators(final Object separators) {
		separatorsDeclared = true;
	}

	/**
	 * Builder for creating instances of {@code JawkSource}.
	 *
	 * @param type                  The type of the source.
	 * @param computes              List of computations to be applied to the source.
	 * @param forceSerialization    Flag indicating whether to force serialization.
	 * @param continueOnFailure    whether a failure of the source lets its job go on
	 * @param keyColumns           the columns that key the table of the source in AWK, 1-based
	 * @param key                   The key associated with the source.
	 * @param executeForEachEntryOf The execution context for each entry of the source.
	 * @param script                The script to execute.
	 * @param input                 The input on which to execute the JAWK task.
	 * @param variables             The variables to expose to the JAWK script.
	 * @param output                What the script produces, null for text.
	 * @param exitCodes             What each exit code of the script means.
	 * @param persistent            Whether the global variables are kept from one run to the next.
	 */
	@Builder
	@JsonCreator
	public JawkSource(
		@JsonProperty(value = "type") String type,
		@JsonProperty(value = "computes") List<Compute> computes,
		@JsonProperty(value = "forceSerialization") boolean forceSerialization,
		@JsonProperty("continueOnFailure") boolean continueOnFailure,
		@JsonProperty("keyColumns") List<Integer> keyColumns,
		@JsonProperty(value = "key") String key,
		@JsonProperty(value = "executeForEachEntryOf") ExecuteForEachEntryOf executeForEachEntryOf,
		@JsonProperty(value = "script") String script,
		@JsonProperty(value = "input") final String input,
		@JsonProperty(value = "variables") @JsonDeserialize(
			using = AwkVariablesDeserializer.class
		) final Map<String, ?> variables,
		@JsonProperty(value = "output") final ContentType output,
		@JsonProperty(value = "exitCodes") final Map<Integer, String> exitCodes,
		@JsonProperty(value = "persistent") final Boolean persistent
	) {
		super(type, computes, forceSerialization, continueOnFailure, keyColumns, key, executeForEachEntryOf);
		this.script = script;
		this.input = input;
		this.variables = variables == null ? new LinkedHashMap<>() : AwkVariablesDeserializer.copy(variables);
		this.output = output == null ? ContentType.TEXT : output;
		this.exitCodes = exitCodes == null ? new LinkedHashMap<>() : new LinkedHashMap<>(exitCodes);
		this.persistent = Boolean.TRUE.equals(persistent);
	}

	@Override
	public Source copy() {
		return JawkSource.builder()
			.type(type)
			.key(key)
			.forceSerialization(forceSerialization)
			.continueOnFailure(continueOnFailure)
			.keyColumns(keyColumns)
			.computes(getComputes() != null ? new ArrayList<>(getComputes()) : null)
			.executeForEachEntryOf(executeForEachEntryOf != null ? executeForEachEntryOf.copy() : null)
			.script(script)
			.input(input)
			.variables(variables)
			.output(output)
			.exitCodes(exitCodes)
			.persistent(persistent)
			.build();
	}

	@Override
	public void update(UnaryOperator<String> updater) {
		// The script is deliberately left out: it is code, not data. It is normally a ${file::...} reference already
		// resolved at parse time, and running the reference substitutions over a script body would rewrite AWK syntax.
		// An input that is a single source reference is resolved when the script runs, to the source as it is: the
		// source updater does not expand it into the source's text (see SourceUpdaterProcessor), the other
		// substitutions apply
		input = updater.apply(input);
		// The variables are deliberately not updated here: every reference they hold, source references included,
		// is resolved in one pass by AwkVariableHelper just before the script runs
	}

	/**
	 * Whether the value is a single source reference, such as <code>${source::monitors.disk.discovery.sources.raw}</code>:
	 * an <code>input</code> the script reads as that source is at run time, a table structured, a text the
	 * traditional way.
	 *
	 * @param value The value, null meaning none
	 * @return whether the value is a single source reference
	 */
	public static boolean isSourceReference(final String value) {
		return value != null && SOURCE_REF_PATTERN.matcher(value.trim()).matches();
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
		addNonNull(stringJoiner, "- input=", input);
		addNonNull(stringJoiner, "- variables=", variables != null && variables.isEmpty() ? null : variables);
		addNonNull(stringJoiner, "- exitCodes=", exitCodes != null && exitCodes.isEmpty() ? null : exitCodes);
		addNonNull(stringJoiner, "- persistent=", persistent ? true : null);

		return stringJoiner.toString();
	}
}
