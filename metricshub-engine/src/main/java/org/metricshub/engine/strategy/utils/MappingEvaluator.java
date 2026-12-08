package org.metricshub.engine.strategy.utils;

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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.FILE_PATTERN;

import io.jawk.AwkProgram;
import io.jawk.ExitException;
import io.jawk.backend.AVM;
import io.jawk.backend.SandboxedAVM;
import io.jawk.ext.GawkExtension;
import io.jawk.ext.JawkExtension;
import io.jawk.intermediate.UninitializedObject;
import io.jawk.jrt.AwkNumberFormatException;
import io.jawk.jrt.StreamInputSource;
import io.jawk.util.AwkSettings;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.awk.AwkException;
import org.metricshub.engine.awk.AwkExecutor;
import org.metricshub.engine.awk.AwkNames;
import org.metricshub.engine.awk.MappingExpression;
import org.metricshub.engine.awk.MappingExpression.Kind;
import org.metricshub.engine.awk.MappingExtensionForJawk;
import org.metricshub.engine.awk.MappingExtensionForJawk.NoValue;
import org.metricshub.engine.awk.TableInputSource;
import org.metricshub.engine.awk.UtilityExtensionForJawk;
import org.metricshub.engine.common.JobInfo;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.monitor.task.Mapping;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * Evaluates the values of a mapping that start with <code>=</code> (AWK expressions) for one table on one thread. The
 * other values are left to the legacy {@link MappingProcessor}, through {@link #getLegacyMapping()}. Not thread-safe.
 * <p>
 * Every value of the table runs on one AVM, which keeps the AWK global variables: what a value assigns, a later value
 * of the same row or of a later row reads. A connector value starts as the initial value of its variable.
 * <p>
 * The row is one record for all its values, as one line is for the statements of an AWK script: a field that a value
 * changes (with <code>sub()</code>, for instance), the later values of the row read, <code>= $n</code> included.
 * <p>
 * A value that has no value (a function that cannot answer, a failed evaluation, an invalid or empty expression) is
 * left out of the result, except under <code>conditionalCollection</code> where it is the empty text. The logs never
 * hold a cell or a source, nor a connector value read by its name: only the compile message of an expression or of
 * the <code>prepare</code> script, which quotes connector code. A <code>${var::}</code> value written in that code is
 * part of it: it is replaced in the text before the code is compiled.
 * <p>
 * The <code>prepare</code> script of the mapping runs once, when the evaluator is built, on the text of its input: an
 * AWK program as lenient as an awk compute, with the same functions. The global variables and the arrays it leaves
 * are the ones the values start with. A scalar it names but never sets has no value, and neither has a value that
 * names it, even to assign it: the rule goes by the name, and the script sets a default in its <code>BEGIN</code>.
 * When the script fails, nothing is to be mapped: see {@link #hasFailedPrepare()}.
 */
@Slf4j
public class MappingEvaluator {

	/**
	 * The four sections of a mapping.
	 */
	public enum Section {
		/**
		 * attributes
		 */
		ATTRIBUTES("attributes"),
		/**
		 * metrics
		 */
		METRICS("metrics"),
		/**
		 * conditionalCollection
		 */
		CONDITIONAL_COLLECTION("conditionalCollection"),
		/**
		 * legacyTextParameters
		 */
		LEGACY_TEXT_PARAMETERS("legacyTextParameters");

		private final String yamlName;

		Section(final String yamlName) {
			this.yamlName = yamlName;
		}
	}

	/**
	 * What the evaluator needs of a mapping, built once when the connector loads (see {@link Mapping#getCompiled()}).
	 *
	 * @param expressions     The <code>=</code> values of each section, compiled
	 * @param referencedNames The names that the {@link Kind#EVAL} values read: constants, connector variables and
	 *                        sources
	 * @param legacyMapping   The mapping as the legacy {@link MappingProcessor} must see it: the mapping itself when it
	 *                        has no <code>=</code> value, else a copy without them
	 * @param awk             Whether a value is {@link Kind#EVAL}: only then does the evaluator build an AVM and make
	 *                        each row its record
	 */
	public record Compiled(
		Map<Section, List<Map.Entry<String, MappingExpression>>> expressions,
		Set<String> referencedNames,
		Mapping legacyMapping,
		boolean awk
	) {
		/**
		 * Compiles the <code>=</code> values of the mapping.
		 *
		 * @param mapping The mapping
		 * @return its compiled form
		 */
		public static Compiled of(final Mapping mapping) {
			final Map<Section, List<Map.Entry<String, MappingExpression>>> expressions = new EnumMap<>(Section.class);
			final Set<String> referencedNames = new HashSet<>();
			final boolean[] awk = { false };
			for (final Section section : Section.values()) {
				final List<Map.Entry<String, MappingExpression>> sectionExpressions = new ArrayList<>();
				final Map<String, String> values = valuesOf(mapping, section);
				if (values != null) {
					values.forEach((key, value) -> {
						if (MappingExpression.isExpression(value)) {
							final MappingExpression expression = MappingExpression.of(value);
							sectionExpressions.add(Map.entry(key, expression));
							if (expression.getKind() == Kind.EVAL) {
								awk[0] = true;
								referencedNames.addAll(expression.getReferencedNames());
							}
						}
					});
				}
				expressions.put(section, List.copyOf(sectionExpressions));
			}
			final Mapping legacyMapping = expressions.values().stream().allMatch(List::isEmpty)
				? mapping
				: Mapping.builder()
					.type(mapping.getType())
					.source(mapping.getSource())
					.forEachRowOf(mapping.getForEachRowOf())
					.prepare(mapping.getPrepare())
					.attributes(withoutExpressions(mapping.getAttributes()))
					.metrics(withoutExpressions(mapping.getMetrics()))
					.conditionalCollection(withoutExpressions(mapping.getConditionalCollection()))
					.legacyTextParameters(withoutExpressions(mapping.getLegacyTextParameters()))
					.build();
			return new Compiled(Collections.unmodifiableMap(expressions), Set.copyOf(referencedNames), legacyMapping, awk[0]);
		}
	}

	private static final GawkExtension GAWK = new GawkExtension();

	/**
	 * The extensions of the utility engine, which compiles the prepare scripts
	 */
	private static final Map<String, JawkExtension> PREPARE_EXTENSIONS = Map.of(
		UtilityExtensionForJawk.class.getName(),
		UtilityExtensionForJawk.INSTANCE,
		GawkExtension.class.getName(),
		GAWK
	);

	private final JobInfo jobInfo;
	private final Mapping legacyMapping;
	private final Map<Section, List<Map.Entry<String, MappingExpression>>> expressions;
	private final boolean awk;
	private final Map<String, Object> injected = new HashMap<>();
	private final MappingExtensionForJawk extension;
	private final Set<String> warned = new HashSet<>();
	private AVM avm;

	/**
	 * The global variables that the prepare script left, by name: none without a script, or when it failed
	 */
	private Map<String, Object> prepared = Map.of();

	/**
	 * The scalars that the prepare script names and left without a value
	 */
	private final Set<String> unset = new HashSet<>();

	private boolean failedPrepare;

	/**
	 * The row being mapped, see {@link #nextRow(List)}
	 */
	private List<String> row = List.of();

	/**
	 * Builds the evaluator of one table, and runs the <code>prepare</code> script of the mapping.
	 *
	 * @param telemetryManager The host
	 * @param connector        The connector (the variant of this resource): its constants and connector variables
	 * @param mapping          The mapping of the job
	 * @param jobInfo          Hostname, connector id, monitor type and job name, for the logs
	 * @param collectTime      The strategy time
	 * @param namedSources      The sources of this run of the job, by name, <code>null</code> for none
	 */
	public MappingEvaluator(
		final TelemetryManager telemetryManager,
		final Connector connector,
		final Mapping mapping,
		final JobInfo jobInfo,
		final long collectTime,
		final Map<String, Object> namedSources
	) {
		this.jobInfo = jobInfo;
		this.extension = new MappingExtensionForJawk(telemetryManager, jobInfo.getHostname(), collectTime);

		final Compiled compiled = mapping.getCompiled();
		expressions = compiled.expressions();
		legacyMapping = compiled.legacyMapping();
		awk = compiled.awk();
		compiled.referencedNames().forEach(name -> {
			final Object value = AwkNames.value(name, connector.getConstants(), connector.getVariableValues(), namedSources);
			if (value != null) {
				injected.put(name, value);
			}
		});

		// No script, or a blank one: no prepare
		final String written = mapping.getPrepare() == null ? null : mapping.getPrepare().script();
		if (written == null || written.isBlank()) {
			return;
		}
		// The script is an embedded file of the connector or the text as written, and it is compiled as the script of
		// an awk compute is: the utility and gawk functions, no mapping function. The compiler keeps its programs: only
		// the first evaluator of a script compiles it
		final AwkProgram program;
		try {
			final String script = FILE_PATTERN.matcher(written).find()
				? EmbeddedFileHelper.findEmbeddedFile(
					written,
					connector.getEmbeddedFiles(),
					jobInfo.getHostname(),
					jobInfo.getConnectorId()
				).orElseThrow().getContentAsString()
				: written;
			program = AwkExecutor.compile(script, AwkExecutor.getUtilityEngine());
		} catch (AwkException e) {
			// The message of the compiler, not the one of the wrapper, which holds the whole script
			failPrepare("does not compile (" + e.getCause().getMessage() + ")");
			return;
		} catch (RuntimeException e) {
			failPrepare("does not reference one embedded file of the connector");
			return;
		}
		prepare(program, mapping.getPrepare().input(), telemetryManager, connector, namedSources);
	}

	/**
	 * Runs the prepare script on the text of its input and keeps the global variables it leaves, which the AVM of
	 * the values starts with. The script runs on an AVM of its own, lenient as the one of an awk compute: the values
	 * are evaluated with strict numbers.
	 *
	 * @param program          The script, compiled
	 * @param inputKey         The key of the text source the script reads, <code>null</code> for none
	 * @param telemetryManager The host, where the text of the input is stored
	 * @param connector        The connector: its constants and connector variables
	 * @param namedSources     The sources of this run of the job, by name, <code>null</code> for none
	 */
	private void prepare(
		final AwkProgram program,
		final String inputKey,
		final TelemetryManager telemetryManager,
		final Connector connector,
		final Map<String, Object> namedSources
	) {
		// A connector value that the script names is the initial value of its variable
		final AwkSettings settings = AwkExecutor.newAwkSettings(null);
		for (final String name : program.getGlobalVariableOffsetMap().keySet()) {
			final Object value = AwkNames.value(name, connector.getConstants(), connector.getVariableValues(), namedSources);
			if (value != null) {
				settings.putVariable(name, value);
			}
		}
		final Optional<SourceResult> stored = inputKey == null
			? Optional.empty()
			: SourceResult.lookupSourceResult(inputKey, jobInfo.getConnectorId(), telemetryManager);
		// A failed source fails what reads it. A source of the job that failed has stopped the job: this one is the
		// source of another job, or of beforeAll
		if (stored.filter(SourceResult::isFailed).isPresent()) {
			failPrepare("reads a source that failed");
			return;
		}
		// The text as it is stored. No input, a source that stored nothing or a table: the empty text
		final String input = stored.map(SourceResult::getText).orElse("");
		// The AVM has no sink: what the script prints goes nowhere
		try (AVM prepareAvm = new SandboxedAVM(settings, PREPARE_EXTENSIONS)) {
			try {
				prepareAvm.execute(
					program,
					new StreamInputSource(
						new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
						prepareAvm,
						prepareAvm.getJrt()
					)
				);
			} catch (ExitException e) {
				// Jawk throws for exit and exit 0 too, which end a script normally
				if (e.getCode() != 0) {
					throw e;
				}
			}
			prepared = prepareAvm.snapshotPersistentMemory();
		} catch (ExitException e) {
			failPrepare("exited with code " + e.getCode());
			return;
		} catch (Exception e) {
			failPrepare("failed with " + describe(e));
			return;
		}
		// Never set is not the empty text: a scalar that the script names and left uninitialized (never assigned, or
		// assigned a field that the line does not have) has no value. An array has no such state: a key it does not
		// hold reads as the empty text
		final Map<String, Boolean> arrays = program.getGlobalVariableAarrayMap();
		prepared.forEach((name, value) -> {
			if ((value == null || value instanceof UninitializedObject) && !Boolean.TRUE.equals(arrays.get(name))) {
				unset.add(name);
			}
		});
		// The program does not mark as an array a name that the script only gives to one of its functions: a value of
		// the mapping that uses the name as an array tells that it is one
		expressions.values()
			.stream()
			.flatMap(List::stream)
			.map(entry -> entry.getValue().getExpression())
			.filter(Objects::nonNull)
			.forEach(expression -> expression.getGlobalVariableAarrayMap().forEach((name, array) -> {
				if (Boolean.TRUE.equals(array)) {
					unset.remove(name);
				}
			}));
	}

	/**
	 * Records that the prepare script failed, and logs it: one WARN for the evaluator.
	 *
	 * @param what What happened to the script: never a text of the source, only the compile message, the exit code or
	 *             class names
	 */
	private void failPrepare(final String what) {
		failedPrepare = true;
		log.warn(
			"Hostname {} - Connector {} - {} {} mapping: the prepare script {}: nothing is mapped.",
			jobInfo.getHostname(),
			jobInfo.getConnectorId(),
			jobInfo.getMonitorType(),
			jobInfo.getJobName(),
			what
		);
	}

	/**
	 * Whether the <code>prepare</code> script of the mapping failed: it is an embedded file that the connector does not
	 * have, it does not compile, it threw, or it exited with a code other than 0. As with a failed source, the job
	 * then maps nothing: its values would read variables that the script did not set.
	 *
	 * @return <code>true</code> when the script failed, <code>false</code> when it ran or when the mapping has none
	 */
	public boolean hasFailedPrepare() {
		return failedPrepare;
	}

	/**
	 * The mapping as the legacy {@link MappingProcessor} must see it: without its <code>=</code> values.
	 *
	 * @return the mapping itself when it has no <code>=</code> value, else a copy without them
	 */
	public Mapping getLegacyMapping() {
		return legacyMapping;
	}

	/**
	 * Starts the mapping of the next row: the record of the AVM, when the mapping has an AWK value to evaluate.
	 *
	 * @param row The row of the table
	 */
	public void nextRow(final List<String> row) {
		this.row = row;
		if (awk) {
			try {
				avm().prepareForEval(new TableInputSource(List.of(row)));
			} catch (IOException e) {
				// A table is not read from a stream
				throw new UncheckedIOException(e);
			}
		}
	}

	/**
	 * Evaluates the <code>=</code> values of the section on the row of {@link #nextRow(List)}.
	 *
	 * @param section The section
	 * @param monitor The monitor, <code>null</code> while attributes are evaluated
	 * @return a new map holding the values that have one, the empty text for a <code>conditionalCollection</code>
	 *         value that has none
	 */
	public Map<String, String> evaluate(final Section section, final Monitor monitor) {
		final Map<String, String> result = new HashMap<>();
		for (final Map.Entry<String, MappingExpression> entry : expressions.get(section)) {
			final String key = entry.getKey();
			final String text = evaluate(section, key, entry.getValue(), monitor);
			if (text != null) {
				result.put(key, text);
			} else if (section == Section.CONDITIONAL_COLLECTION) {
				result.put(key, "");
			}
		}
		return result;
	}

	/**
	 * Evaluates one value.
	 *
	 * @return its text, <code>null</code> when it has no value
	 */
	private String evaluate(
		final Section section,
		final String key,
		final MappingExpression expression,
		final Monitor monitor
	) {
		final String text;
		switch (expression.getKind()) {
			case CONSTANT:
				text = expression.getConstantText();
				break;
			case FIELD:
				final int index = expression.getFieldIndex();
				final boolean missing = index > row.size() || row.get(index - 1) == null;
				if (missing) {
					warnOnce(section, key, "reads column " + index + " of a row of " + row.size() + " cells: the value is empty");
				}
				if (!awk) {
					return missing ? "" : row.get(index - 1);
				}
				// falls through: the field of the record, which an earlier value of the row may have changed
			case EVAL:
				// Data, not a connector error: the line that sets the variable is not in the text this time. By the name:
				// whether the value reads or assigns the variable is not looked at
				if (!unset.isEmpty() && !Collections.disjoint(expression.getReferencedNames(), unset)) {
					log.debug(
						"Hostname {} - Connector {} - {} {} mapping: the {} value {} has no value: it names a variable that the prepare script did not set.",
						jobInfo.getHostname(),
						jobInfo.getConnectorId(),
						jobInfo.getMonitorType(),
						jobInfo.getJobName(),
						section.yamlName,
						key
					);
					return null;
				}
				extension.prepare(section == Section.METRICS ? monitor : null, key);
				try {
					text = MappingExpression.toText(avm.eval(expression.getExpression()));
				} catch (Exception e) {
					logFailure(section, key, e);
					return null;
				}
				break;
			default:
				warnOnce(section, key, "does not compile (" + expression.getError() + "): it has no value");
				return null;
		}
		if (text == null) {
			warnOnce(section, key, "is empty or not a finite number: it has no value");
		}
		return text;
	}

	/**
	 * The AVM of the evaluator, built at the first row of a mapping that has an AWK value.
	 */
	private AVM avm() {
		if (avm == null) {
			// Settings of its own: assignVariable() would keep an AWK copy of each table source for the life of the AVM,
			// where putVariable() keeps the table as given
			final AwkSettings settings = AwkExecutor.newAwkSettings(null);
			settings.setStrictNumbers(true);
			// What the prepare script left wins over the connector value of the same name, which was its initial value
			// there: Jawk does not restore a global variable over a settings variable
			injected.forEach((name, value) -> {
				if (!prepared.containsKey(name)) {
					settings.putVariable(name, value);
				}
			});
			avm = new SandboxedAVM(
				settings,
				Map.of(
					MappingExtensionForJawk.class.getName(),
					extension,
					UtilityExtensionForJawk.class.getName(),
					UtilityExtensionForJawk.INSTANCE,
					GawkExtension.class.getName(),
					GAWK
				)
			);
			if (!prepared.isEmpty()) {
				avm.restorePersistentMemory(prepared);
			}
		}
		return avm;
	}

	/**
	 * Logs a failed evaluation: WARN once for {@link NoValue#SECOND_STATE_CALL} and {@link NoValue#NO_MONITOR}, DEBUG for another {@link NoValue} or a strict number error, WARN once for any
	 * other exception.
	 */
	private void logFailure(final Section section, final String key, final Exception failure) {
		final NoValue noValue = find(failure, NoValue.class);
		// Connector errors, not data: rate() outside metrics, the same id twice
		if (noValue == NoValue.SECOND_STATE_CALL || noValue == NoValue.NO_MONITOR) {
			warnOnce(section, key, "has no value: " + describe(failure));
		} else if (noValue != null || find(failure, AwkNumberFormatException.class) != null) {
			log.debug(
				"Hostname {} - Connector {} - {} {} mapping: the {} value {} has no value: {}.",
				jobInfo.getHostname(),
				jobInfo.getConnectorId(),
				jobInfo.getMonitorType(),
				jobInfo.getJobName(),
				section.yamlName,
				key,
				describe(failure)
			);
		} else {
			warnOnce(section, key, "failed with " + describe(failure) + ": it has no value");
		}
	}

	/**
	 * Logs a WARN about a value, once per evaluator, section and key.
	 *
	 * @param what What happened to the value: never a cell, a source, a connector value or a message
	 */
	private void warnOnce(final Section section, final String key, final String what) {
		if (warned.add(section.yamlName + ":" + key)) {
			log.warn(
				"Hostname {} - Connector {} - {} {} mapping: the {} value {} {}.",
				jobInfo.getHostname(),
				jobInfo.getConnectorId(),
				jobInfo.getMonitorType(),
				jobInfo.getJobName(),
				section.yamlName,
				key,
				what
			);
		}
	}

	/**
	 * Whether the evaluator built its AVM.
	 *
	 * @return <code>true</code> once an {@link Kind#EVAL} value was evaluated
	 */
	boolean hasAvm() {
		return avm != null;
	}

	/**
	 * The names set as AWK variables.
	 *
	 * @return the injected names
	 */
	Set<String> getInjectedNames() {
		return Collections.unmodifiableSet(injected.keySet());
	}

	/**
	 * The only text about a failure the evaluator logs: the {@link NoValue} reason (a constant), or the simple class
	 * name of the exception and of its cause. Never a message.
	 *
	 * @param failure The failure
	 * @return its description
	 */
	static String describe(final Throwable failure) {
		final NoValue noValue = find(failure, NoValue.class);
		if (noValue != null) {
			return noValue.getMessage();
		}
		final Throwable cause = failure.getCause();
		return cause == null
			? failure.getClass().getSimpleName()
			: failure.getClass().getSimpleName() + " (" + cause.getClass().getSimpleName() + ")";
	}

	private static <T extends Throwable> T find(final Throwable failure, final Class<T> type) {
		for (Throwable t = failure; t != null; t = t.getCause()) {
			if (type.isInstance(t)) {
				return type.cast(t);
			}
		}
		return null;
	}

	private static Map<String, String> valuesOf(final Mapping mapping, final Section section) {
		return switch (section) {
			case ATTRIBUTES -> mapping.getAttributes();
			case METRICS -> mapping.getMetrics();
			case CONDITIONAL_COLLECTION -> mapping.getConditionalCollection();
			case LEGACY_TEXT_PARAMETERS -> mapping.getLegacyTextParameters();
		};
	}

	private static Map<String, String> withoutExpressions(final Map<String, String> values) {
		if (values == null) {
			return null;
		}
		final Map<String, String> texts = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		values.forEach((key, value) -> {
			if (!MappingExpression.isExpression(value)) {
				texts.put(key, value);
			}
		});
		return texts;
	}
}
