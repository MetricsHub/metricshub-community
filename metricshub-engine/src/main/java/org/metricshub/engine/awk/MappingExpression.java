package org.metricshub.engine.awk;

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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.COLUMN_PATTERN;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.COLUMN_REFERENCE_PATTERN;

import io.jawk.Awk;
import io.jawk.AwkExpression;
import io.jawk.jrt.AwkPrintf;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.Getter;
import org.metricshub.engine.common.helpers.FunctionArgumentsExtractor;

/**
 * The compiled and classified form of a mapping value that starts with <code>=</code>: one AWK expression. Immutable,
 * compiled once and shared by every host through a static cache keyed by the value.
 */
@Getter
public final class MappingExpression {

	/**
	 * How the value is evaluated.
	 */
	public enum Kind {
		/**
		 * <code>$n</code> with n &ge; 1: the cell as written, without an AVM
		 */
		FIELD,
		/**
		 * A constant expression: its text, computed once
		 */
		CONSTANT,
		/**
		 * Evaluated on the AVM of the evaluator
		 */
		EVAL,
		/**
		 * Does not compile: see the error of the expression
		 */
		INVALID
	}

	/**
	 * The digits of a number that is not an integer, as the ones of a table ({@link AwkExecutor#TABLE_OFMT}).
	 */
	private static final MathContext FRACTION = new MathContext(15);

	private static final int DOCUMENT_DIGITS = 20;

	/**
	 * Compiles the expressions: every mapping function
	 */
	private static final Awk ENGINE = AwkExecutor.newAwk(null, new MappingExtensionForJawk());

	// ponytail: unbounded, bounded by the values of the connectors and by human edits in the web editor; LRU if it
	// ever matters
	private static final ConcurrentHashMap<String, MappingExpression> CACHE = new ConcurrentHashMap<>();

	private final Kind kind;
	private final String body;
	private final int fieldIndex;
	private final String constantText;
	private final AwkExpression expression;
	private final Set<String> referencedNames;

	/**
	 * The Jawk compiler message for a compile failure, <code>null</code>
	 * otherwise: connector code, never run-time data
	 */
	private final String error;

	private MappingExpression(final String body, final AwkExpression expression, final String error) {
		this.body = body;
		this.expression = expression;
		this.error = error;
		if (expression == null) {
			kind = Kind.INVALID;
		} else if (expression.getFieldIndex() >= 1) {
			kind = Kind.FIELD;
		} else if (expression.isConstant()) {
			kind = Kind.CONSTANT;
		} else {
			kind = Kind.EVAL;
		}
		fieldIndex = kind == Kind.FIELD ? expression.getFieldIndex() : -1;
		constantText = kind == Kind.CONSTANT ? toText(expression.getConstantValue()) : null;
		referencedNames = expression == null ? Set.of() : Set.copyOf(expression.getGlobalVariableOffsetMap().keySet());
	}

	/**
	 * Whether the value is an expression: its first character, as written, is <code>=</code>.
	 *
	 * @param value The mapping value
	 * @return whether it is an expression
	 */
	public static boolean isExpression(final String value) {
		return value != null && !value.isEmpty() && value.charAt(0) == '=';
	}

	/**
	 * The compiled form of the value, from the cache, compiled on a miss: when the connector is loaded.
	 *
	 * @param value The mapping value, an expression; its trailing whitespace (the line feed of a YAML block scalar)
	 *              is ignored
	 * @return its compiled form, {@link Kind#INVALID} when it does not compile
	 */
	public static MappingExpression of(final String value) {
		return CACHE.computeIfAbsent(value, v -> compile(v.substring(1).stripTrailing()));
	}

	/**
	 * The compiled form of an expression used as a condition (<code>where</code>): its value is <code>1</code> when the
	 * expression is true, as in an AWK <code>if</code>, and <code>0</code> otherwise.
	 *
	 * @param value The expression, with its <code>=</code>
	 * @return its compiled form, {@link Kind#INVALID} when the expression does not compile
	 */
	public static MappingExpression condition(final String value) {
		final MappingExpression expression = of(value);
		// The error of the expression as written
		if (expression.getKind() == Kind.INVALID) {
			return expression;
		}
		final MappingExpression condition = of("= (" + expression.getBody().strip() + ") ? 1 : 0");
		return condition.getKind() == Kind.INVALID
			? new MappingExpression(expression.getBody(), null, "a condition is one expression, without a comment at its end")
			: condition;
	}

	/**
	 * The text of an evaluation result, as <code>print</code> writes it in the output of an AWK script: an integral
	 * number without decimals, any other number with <code>%.15g</code>, but for a decimal number that the expression
	 * took from an object as it is: it keeps the digits of the document (<code>7.10</code>).
	 *
	 * @param result The result
	 * @return its text, <code>null</code> for <code>null</code> (an empty expression) and for a number that is not
	 *         finite (NaN, an overflow): no value
	 */
	public static String toText(final Object result) {
		if (result == null || result instanceof Number number && !Double.isFinite(number.doubleValue())) {
			return null;
		}
		if (result instanceof BigDecimal number) {
			return numberText(number);
		}
		return AwkPrintf.toAwkString(result, AwkExecutor.TABLE_OFMT, Locale.US);
	}

	/**
	 * The text of a number of an object: with the digits of the document (<code>7.10</code>), except the fraction of a
	 * computation, which has up to 34 digits. No document has more than {@link #DOCUMENT_DIGITS}: a date in nanoseconds
	 * has 19.
	 *
	 * @param number The number
	 * @return its text
	 */
	static String numberText(final BigDecimal number) {
		return (number.scale() > 0 && number.precision() > DOCUMENT_DIGITS ? number.round(FRACTION) : number).toString();
	}

	/**
	 * The legacy mapping functions, in the order the legacy <code>MappingProcessor</code> tries them
	 */
	private static final List<String> LEGACY_FUNCTIONS = List.of(
		"megaBit2Bit",
		"megaBit2Byte",
		"percent2Ratio",
		"megaHertz2Hertz",
		"mebiByte2Byte",
		"milliVolt2Volt",
		"boolean",
		"legacyLedStatus",
		"legacyIntrusionStatus",
		"legacyPredictedFailure",
		"legacyNeedsCleaning",
		"legacyLinkStatus",
		"legacyFullDuplex",
		"lookup",
		"fakeCounter",
		"accumulate",
		"rate"
	);

	private static final Pattern LEGACY_AWK_PATTERN = Pattern.compile("\\$\\{awk::.+\\}");

	/**
	 * The expression that gives what a legacy mapping value gives today: <code>$1</code> is <code>= $1</code>,
	 * <code>${awk::X}</code> is <code>= X</code>, <code>rate($3)</code> is <code>= rate($3)</code> and
	 * <code>cpu $1</code> is <code>= "cpu " $1</code>.
	 *
	 * @param value A mapping value, as written in the connector
	 * @return the value itself when it is a text or an expression (nothing legacy in it), its expression when it is a
	 *         legacy value, <code>null</code> when it is a legacy value without an exact expression
	 *         (<code>$index</code>, text around a function call or an AWK value, a reference inside one)
	 */
	public static String fromLegacy(final String value) {
		if (value == null || isExpression(value)) {
			return value;
		}
		final String column = column(value);
		if (column != null) {
			return "= " + column;
		}
		final String trimmed = value.trim();
		if (LEGACY_AWK_PATTERN.matcher(value).find()) {
			final String body = trimmed.startsWith("${awk::") && trimmed.endsWith("}")
				? trimmed.substring(7, trimmed.length() - 1)
				: null;
			return body == null || body.contains("}") || body.contains("${") ? null : "= " + body.strip();
		}
		for (final String function : LEGACY_FUNCTIONS) {
			if (Pattern.compile(function + "\\(.+\\)", Pattern.CASE_INSENSITIVE).matcher(value).find()) {
				return fromLegacyCall(function, trimmed);
			}
		}
		if (!COLUMN_REFERENCE_PATTERN.matcher(value).find()) {
			return value.contains("$index") ? null : value;
		}
		if (value.contains("$index") || value.contains("${")) {
			return null;
		}
		final List<String> parts = new ArrayList<>();
		final Matcher reference = COLUMN_REFERENCE_PATTERN.matcher(value);
		int start = 0;
		while (reference.find()) {
			if (reference.start() > start) {
				parts.add(awkString(value.substring(start, reference.start())));
			}
			parts.add(reference.group());
			start = reference.end();
		}
		if (start < value.length()) {
			parts.add(awkString(value.substring(start)));
		}
		return "= " + String.join(" ", parts);
	}

	private static String fromLegacyCall(final String function, final String value) {
		if (
			!value.regionMatches(true, 0, function + "(", 0, function.length() + 1) ||
				!value.endsWith(")") ||
				value.contains("${")
		) {
			return null;
		}
		final List<String> arguments;
		try {
			arguments = FunctionArgumentsExtractor.extractArguments(value);
		} catch (NoSuchElementException e) {
			// A ")" closes the call before the end of the value: rate($3) + rate($4)
			return null;
		}
		if (arguments.size() != ("lookup".equals(function) ? 4 : 1)) {
			return null;
		}
		final List<String> converted = new ArrayList<>();
		for (final String argument : arguments) {
			final String column = column(argument);
			converted.add(column != null ? column : awkString(argument));
		}
		return "= " + function + "(" + String.join(", ", converted) + ")";
	}

	/**
	 * A legacy column, <code>$n</code> alone with blanks around: its field, the empty text for <code>$0</code>.
	 */
	private static String column(final String value) {
		final Matcher matcher = COLUMN_PATTERN.matcher(value);
		if (!matcher.find()) {
			return null;
		}
		// Not parsed: any count of digits, without the leading zeros
		final String index = matcher.group(1).replaceFirst("^0+", "");
		return index.isEmpty() ? "\"\"" : "$" + index;
	}

	private static String awkString(final String text) {
		return ('"' +
			text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") +
			'"');
	}

	private static MappingExpression compile(final String body) {
		try {
			return new MappingExpression(body, ENGINE.compileExpression(body), null);
		} catch (Exception e) {
			return new MappingExpression(body, null, e.getMessage());
		}
	}
}
