package org.metricshub.engine.strategy.utils;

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

import io.jawk.backend.AVM;
import io.jawk.backend.SandboxedAVM;
import io.jawk.ext.GawkExtension;
import io.jawk.intermediate.UninitializedObject;
import io.jawk.jrt.GawkBool;
import io.jawk.util.AwkSettings;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.metricshub.engine.awk.AwkExecutor;
import org.metricshub.engine.awk.AwkNames;
import org.metricshub.engine.awk.EntryVariables;
import org.metricshub.engine.awk.MappingExpression;
import org.metricshub.engine.awk.MappingExpression.Kind;
import org.metricshub.engine.awk.MappingExtensionForJawk;
import org.metricshub.engine.awk.TableInputSource;
import org.metricshub.engine.awk.UtilityExtensionForJawk;
import org.metricshub.engine.common.helpers.EscapeType;
import org.metricshub.engine.common.helpers.ObjectPath;
import org.metricshub.engine.common.helpers.ObjectPath.Entry;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * Evaluates AWK expressions on the entries of a <code>forEach</code> or of a <code>toMap</code>, outside a mapping,
 * with the functions, the strict numbers and the names of a mapping expression, see {@link MappingEvaluator}. The row
 * of a table is also the record: <code>$1</code> is its first column. Not thread-safe.
 */
public class EntryEvaluator {

	/**
	 * An expression that only escapes another one.
	 */
	private static final Pattern ESCAPE = Pattern.compile("\\s*esc\\s*\\(\\s*\"(\\w+)\"\\s*,(.*)\\)\\s*", Pattern.DOTALL);

	private static final GawkExtension GAWK = new GawkExtension();

	private final AVM avm;
	private final EntryVariables variables;
	private final MappingExtensionForJawk extension;

	/**
	 * Builds the evaluator of some expressions.
	 *
	 * @param telemetryManager The host
	 * @param connectorId      The connector, whose constants, connector variables and translation tables are read
	 * @param entryAs          The AWK name of the entry
	 * @param expressions      The expressions
	 * @param namedSources     The sources that the expressions read, by name, <code>null</code> for none
	 */
	public EntryEvaluator(
		final TelemetryManager telemetryManager,
		final String connectorId,
		final String entryAs,
		final Collection<MappingExpression> expressions,
		final Map<String, Object> namedSources
	) {
		final ConnectorStore store = telemetryManager.getConnectorStore();
		final Connector connector = store == null || store.getStore() == null ? null : store.getStore().get(connectorId);
		final AwkSettings settings = AwkExecutor.newAwkSettings(null);
		settings.setStrictNumbers(true);
		for (final MappingExpression expression : expressions) {
			if (expression.getKind() != Kind.EVAL) {
				continue;
			}
			for (final String name : expression.getReferencedNames()) {
				final Object value = EntryVariables.isEntryName(entryAs, name)
					? null
					: AwkNames.value(
						name,
						connector == null ? null : connector.getConstants(),
						connector == null ? null : connector.getVariableValues(),
						namedSources
					);
				if (value != null) {
					settings.putVariable(name, value);
				}
			}
		}
		extension = new MappingExtensionForJawk(telemetryManager, telemetryManager.getHostname(), 0L, connector);
		avm = new SandboxedAVM(
			settings,
			Map.of(
				MappingExtensionForJawk.class.getName(),
				extension,
				UtilityExtensionForJawk.class.getName(),
				new UtilityExtensionForJawk(telemetryManager.getHostProperties()),
				GawkExtension.class.getName(),
				GAWK
			)
		);
		variables = new EntryVariables(entryAs, avm);
	}

	/**
	 * The rows of a table as entries: the value is the row, the key its index from 0.
	 *
	 * @param table The table
	 * @return the entries, without the null rows
	 */
	public static List<Entry> entriesOf(final List<List<String>> table) {
		final List<Entry> entries = new ArrayList<>(table.size());
		for (int i = 0; i < table.size(); i++) {
			if (table.get(i) != null) {
				entries.add(new Entry(table.get(i), (long) i, "[" + i + "]", List.of()));
			}
		}
		return entries;
	}

	/**
	 * The entries of an object.
	 *
	 * @param object The object
	 * @param path   The path of the entries, see {@link ObjectPath}
	 * @return the entries
	 */
	public static List<Entry> entriesOf(final Object object, final String path) {
		return ObjectPath.of(path).entriesOf(object);
	}

	/**
	 * Goes to an entry: the next evaluations read it.
	 *
	 * @param entry The entry
	 */
	@SuppressWarnings("unchecked")
	public void next(final Entry entry) {
		final boolean row = entry.value() instanceof List<?> cells && cells.stream().allMatch(EntryEvaluator::isCell);
		try {
			avm.prepareForEval(new TableInputSource(List.of(row ? (List<String>) entry.value() : List.of())));
		} catch (IOException e) {
			// A table is not read from a stream
			throw new UncheckedIOException(e);
		}
		variables.next(entry);
	}

	private static boolean isCell(final Object value) {
		return value == null || value instanceof String;
	}

	/**
	 * Evaluates an expression on the current entry.
	 *
	 * @param expression The expression
	 * @return its text
	 * @throws IllegalStateException when it has no value: it does not compile, it is not a finite number, or a function
	 *                               cannot answer. The message names the cause, never a value of the entry
	 */
	public String evaluate(final MappingExpression expression) {
		if (expression.getKind() == Kind.CONSTANT) {
			return expression.getConstantText();
		}
		final String text = MappingExpression.toText(eval(expression));
		if (text == null) {
			throw new IllegalStateException("it is empty or not a finite number");
		}
		return text;
	}

	/**
	 * Evaluates an expression whose value goes to a request, or is the key of an entry: a member that the entry does not
	 * have, or whose value is <code>null</code>, is not the empty text here. An expression that accepts it says so, with
	 * <code>entry["id"] ""</code>. What <code>esc</code> escapes must be there too.
	 *
	 * @param expression The expression
	 * @param key        Whether the value is a key: a boolean is then <code>1</code> or <code>0</code>, as in the
	 *                   subscript that reads the entry, and otherwise <code>true</code> or <code>false</code>, as in the
	 *                   document
	 * @return its text
	 * @throws IllegalStateException when it has no value, see {@link #evaluate(MappingExpression)}
	 */
	public String evaluateValue(final MappingExpression expression, final boolean key) {
		if (expression.getKind() == Kind.CONSTANT) {
			return evaluate(expression);
		}
		final Matcher escape = ESCAPE.matcher(expression.getBody());
		if (escape.matches()) {
			// An AWK function reads a missing value as an empty text
			final EscapeType type = EscapeType.fromString(escape.group(1));
			final MappingExpression escaped = MappingExpression.of("= " + escape.group(2));
			if (type != null && escaped.getKind() != Kind.INVALID) {
				return type.escape(evaluateValue(escaped, key));
			}
		}
		final Object value = eval(expression);
		if (value instanceof UninitializedObject) {
			throw new IllegalStateException("what it reads is missing or null");
		}
		if (key && value instanceof BigDecimal) {
			// As the subscript that reads the entry
			return value.toString();
		}
		if (!key && value instanceof GawkBool bool) {
			return String.valueOf(bool.booleanValue());
		}
		final String text = MappingExpression.toText(value);
		if (text == null) {
			throw new IllegalStateException("it is empty or not a finite number");
		}
		return text;
	}

	private Object eval(final MappingExpression expression) {
		if (expression.getKind() == Kind.INVALID) {
			throw new IllegalStateException("it does not compile (" + expression.getError() + ")");
		}
		extension.prepare(null, null);
		try {
			variables.prepare(expression);
			return avm.eval(expression.getExpression());
		} catch (IllegalStateException e) {
			throw e;
		} catch (Exception e) {
			throw new IllegalStateException(MappingEvaluator.describe(e), e);
		}
	}

	/**
	 * Evaluates a condition on the current entry.
	 *
	 * @param condition The condition, see {@link MappingExpression#condition(String)}
	 * @return whether it is true
	 * @throws IllegalStateException when it has no value, see {@link #evaluate(MappingExpression)}
	 */
	public boolean test(final MappingExpression condition) {
		return "1".equals(evaluate(condition));
	}
}
