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

import io.jawk.Awk;
import io.jawk.AwkExpression;
import io.jawk.jrt.JRT;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.Getter;

/**
 * The compiled and classified form of a mapping value that starts with <code>=</code>: one AWK expression. Immutable
 * and shared by every host through a static cache keyed by the section kind and the text.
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
		 * Refused: see {@link Problem}
		 */
		INVALID
	}

	/**
	 * Why a value is {@link Kind#INVALID}.
	 */
	public enum Problem {
		/**
		 * The value holds a reference (<code>${source::</code>, <code>${constant::</code>...)
		 */
		REFERENCE,
		/**
		 * A syntax error
		 */
		SYNTAX,
		/**
		 * An unknown function or another semantic error
		 */
		UNKNOWN_FUNCTION,
		/**
		 * A wrong number of arguments
		 */
		ARGUMENTS,
		/**
		 * A command or a file
		 */
		SANDBOX,
		/**
		 * A function of the metrics section in another section
		 */
		METRICS_FUNCTION_OUTSIDE_METRICS,
		/**
		 * computePowerShareRatio that is not the whole value
		 */
		NOT_WHOLE_VALUE,
		/**
		 * Another compile error
		 */
		OTHER
	}

	/**
	 * The start of a whole-value call, up to its opening parenthesis
	 */
	private static final Pattern WHOLE_VALUE_CALL = Pattern.compile("^(computePowerShareRatio)\\s*\\(");

	/**
	 * AWK comments at most
	 */
	private static final Pattern COMMENTS_ONLY = Pattern.compile("(?:\\s*#[^\\n]*)*");

	private static final Pattern STRING_LITERAL = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"", Pattern.DOTALL);

	private static final double TWO_POWER_63 = 0x1p63;

	/**
	 * Compiles the expressions of the metrics section: every function
	 */
	private static final Awk METRICS_ENGINE = AwkExecutor.newAwk(";", new MappingExtensionForJawk());

	/**
	 * Compiles the expressions of the other sections: no function of the metrics section
	 */
	private static final Awk BASE_ENGINE = AwkExecutor.newAwk(
		";",
		MappingExtensionForJawk.without(MappingExtensionForJawk.METRICS_FUNCTIONS)
	);

	/**
	 * Finds a whole-value function by compilation
	 */
	private static final Awk NO_WHOLE_VALUE_ENGINE = AwkExecutor.newAwk(
		";",
		MappingExtensionForJawk.without(MappingExtensionForJawk.WHOLE_VALUE_FUNCTIONS)
	);

	/**
	 * Compiles the argument of a whole-value function: no function that keeps a state
	 */
	private static final Awk NO_STATE_ENGINE = AwkExecutor.newAwk(
		";",
		MappingExtensionForJawk.without(MappingExtensionForJawk.STATE_FUNCTIONS)
	);

	// ponytail: unbounded, bounded by the values of the connectors and by human edits in the web editor; LRU if it
	// ever matters
	private static final ConcurrentHashMap<String, MappingExpression> CACHE = new ConcurrentHashMap<>();

	private final Kind kind;
	private final Problem problem;
	private final String body;
	private final int fieldIndex;
	private final String constantText;
	private final AwkExpression expression;
	private final Set<String> referencedNames;
	private final Set<String> arrayNames;
	private final String function;

	/**
	 * The Jawk compiler message for a compile failure, <code>null</code>
	 * otherwise: connector code, never run-time data
	 */
	private final String error;

	private MappingExpression(
		final Kind kind,
		final Problem problem,
		final String body,
		final AwkExpression expression,
		final String function,
		final String error
	) {
		this.kind = kind;
		this.problem = problem;
		this.body = body;
		this.expression = expression;
		this.function = function;
		this.error = error;
		this.fieldIndex = kind == Kind.FIELD ? expression.getFieldIndex() : -1;
		this.constantText = kind == Kind.CONSTANT ? toText(expression.getConstantValue()) : null;
		if (expression == null) {
			referencedNames = Set.of();
			arrayNames = Set.of();
		} else {
			final Map<String, Boolean> arrays = expression.getGlobalVariableAarrayMap();
			referencedNames = expression.getGlobalVariableOffsetMap()
				.keySet()
				.stream()
				.filter(name -> !AwkNames.SPECIAL_VARIABLES.contains(name))
				.collect(Collectors.toUnmodifiableSet());
			arrayNames = referencedNames.stream()
				.filter(name -> Boolean.TRUE.equals(arrays.get(name)))
				.collect(Collectors.toUnmodifiableSet());
		}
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
	 * The compiled form of the value, from the cache, compiled on a miss.
	 *
	 * @param metrics Whether the value is under <code>metrics</code>
	 * @param value   The mapping value, an expression; its trailing whitespace (the line feed of a YAML block scalar)
	 *                is ignored
	 * @return its compiled form, {@link Kind#INVALID} when it is refused
	 */
	public static MappingExpression of(final boolean metrics, final String value) {
		return CACHE.computeIfAbsent(
			(metrics ? "M" : "B") + value,
			k -> compile(metrics, value.substring(1).stripTrailing())
		);
	}

	/**
	 * The text of an evaluation result: a number is printed as an integer when it is one.
	 *
	 * @param result The result
	 * @return its text, <code>null</code> for <code>null</code> (an empty expression) and for a number that is not
	 *         finite (NaN, an overflow): no value
	 */
	public static String toText(final Object result) {
		if (result == null) {
			return null;
		}
		if (result instanceof String text) {
			return text;
		}
		if (result instanceof Double || result instanceof Float) {
			final double number = ((Number) result).doubleValue();
			if (!Double.isFinite(number)) {
				return null;
			}
			if (JRT.isActuallyLong(number)) {
				final double rounded = Math.rint(number);
				if (rounded >= -TWO_POWER_63 && rounded < TWO_POWER_63) {
					return Long.toString((long) rounded);
				}
			}
			return Double.toString(number);
		}
		if (result instanceof Number number) {
			return String.valueOf(number.longValue());
		}
		return String.valueOf(result);
	}

	/**
	 * The expression without its string literals (<code>"..."</code> with their escapes), for the text checks.
	 *
	 * @param body The expression
	 * @return the expression without its string literals
	 */
	public static String withoutStringLiterals(final String body) {
		return STRING_LITERAL.matcher(body).replaceAll("");
	}

	/**
	 * The code of the expression, for the text checks: the characters of its string literals and its regex literals,
	 * delimiters excluded, are replaced by <code>_</code> and its comments by spaces, in one pass, so a <code>"</code>
	 * in a comment, a <code>#</code> in a literal or a <code>,</code> in a regex is read as AWK reads it. A
	 * <code>/</code> starts a regex where an operand is expected, and divides after an operand (a name, a number,
	 * <code>)</code>, <code>]</code>, a literal, <code>x++</code>). The positions are kept.
	 *
	 * @param body The expression
	 * @return the expression with its literals and its comments masked
	 */
	public static String code(final String body) {
		final StringBuilder code = new StringBuilder(body);
		// What the character is in: 'c' code, '"' a string literal, '/' a regex literal, '#' a comment
		char in = 'c';
		// In a bracket expression of a regex, where "/" does not end it
		boolean bracket = false;
		// Whether the code before ends with an operand
		boolean operand = false;
		for (int i = 0; i < code.length(); i++) {
			final char c = code.charAt(i);
			if (in == '#') {
				if (c == '\n') {
					in = 'c';
				} else {
					code.setCharAt(i, ' ');
				}
			} else if (in != 'c') {
				if (c == in && !bracket) {
					in = 'c';
					operand = true;
				} else {
					code.setCharAt(i, '_');
					if (c == '\\' && i + 1 < code.length()) {
						code.setCharAt(++i, '_');
					} else if (in == '/' && !bracket && c == '[') {
						// As Jawk reads it: a "]" right after "[" or "[^" is a character of the bracket expression
						bracket = true;
						if (i + 1 < code.length() && code.charAt(i + 1) == '^') {
							code.setCharAt(++i, '_');
						}
						if (i + 1 < code.length() && code.charAt(i + 1) == ']') {
							code.setCharAt(++i, '_');
						}
					} else if (bracket && c == '[' && i + 1 < code.length() && ":.=".indexOf(code.charAt(i + 1)) >= 0) {
						// [:alpha:], [.x.] and [=e=] end at their own "]", inside the bracket expression
						final int end = code.indexOf(code.charAt(i + 1) + "]", i + 2);
						if (end >= 0) {
							for (int j = i + 1; j <= end + 1; j++) {
								code.setCharAt(j, '_');
							}
							i = end + 1;
						}
					} else if (c == ']') {
						bracket = false;
					}
				}
			} else if (c == '"' || (c == '/' && !operand)) {
				in = c;
				bracket = false;
			} else if (c == '#') {
				in = '#';
				code.setCharAt(i, ' ');
			} else if ((c == '+' || c == '-') && operand && i + 1 < code.length() && code.charAt(i + 1) == c) {
				// x++ and x-- end an operand
				i++;
			} else if (c == '\\' && code.indexOf("\n", i + 1) == i + 1) {
				// A line continuation is white space
				i++;
			} else if (c == '\\' && code.indexOf("\r\n", i + 1) == i + 1) {
				i += 2;
			} else if (!Character.isWhitespace(c)) {
				operand = Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == ')' || c == ']';
			}
		}
		return code.toString();
	}

	private static MappingExpression compile(final boolean metrics, final String body) {
		if (AwkNames.holdsReference(body)) {
			return invalid(Problem.REFERENCE, body, null, null);
		}

		final AwkExpression expression;
		try {
			expression = (metrics ? METRICS_ENGINE : BASE_ENGINE).compileExpression(body);
		} catch (Exception e) {
			if (!metrics && compiles(METRICS_ENGINE, body)) {
				return invalid(Problem.METRICS_FUNCTION_OUTSIDE_METRICS, body, null, null);
			}
			return invalid(problemOf(e), body, null, e.getMessage());
		}

		String function = null;
		if (metrics && !compiles(NO_WHOLE_VALUE_ENGINE, body)) {
			// It calls computePowerShareRatio: the call must be the whole value
			function = wholeValueFunction(body.trim());
			if (function == null) {
				return invalid(Problem.NOT_WHOLE_VALUE, body, firstWholeValueFunction(body), null);
			}
		}

		final Kind kind;
		if (expression.getFieldIndex() >= 1) {
			kind = Kind.FIELD;
		} else if (expression.isConstant()) {
			kind = Kind.CONSTANT;
		} else {
			kind = Kind.EVAL;
		}
		return new MappingExpression(kind, null, body, expression, function, null);
	}

	private static MappingExpression invalid(
		final Problem problem,
		final String body,
		final String function,
		final String error
	) {
		return new MappingExpression(Kind.INVALID, problem, body, null, function, error);
	}

	private static boolean compiles(final Awk engine, final String text) {
		try {
			engine.compileExpression(text);
			return true;
		} catch (Exception e) {
			return false;
		}
	}

	private static Problem problemOf(final Exception e) {
		return switch (e.getClass().getSimpleName()) {
			case "ParserException", "LexerException" -> Problem.SYNTAX;
			case "SemanticException" -> Problem.UNKNOWN_FUNCTION;
			case "IllegalAwkArgumentException" -> Problem.ARGUMENTS;
			case "AwkSandboxException" -> Problem.SANDBOX;
			default -> Problem.OTHER;
		};
	}

	/**
	 * The function whose call is the whole value, followed by AWK comments at most. Any <code>)</code> can close the
	 * call, a comment may hold one too: the first one followed by comments only whose argument compiles closes it. Once
	 * the argument compiles, its literals are closed, so a <code>#</code> after it starts a comment.
	 *
	 * @param text The trimmed expression
	 * @return the function name, <code>null</code> when no whole-value call is the whole value
	 */
	private static String wholeValueFunction(final String text) {
		final Matcher call = WHOLE_VALUE_CALL.matcher(text);
		if (!call.lookingAt()) {
			return null;
		}
		for (int close = text.indexOf(')', call.end()); close >= 0; close = text.indexOf(')', close + 1)) {
			if (
				COMMENTS_ONLY.matcher(text).region(close + 1, text.length()).matches() &&
					compiles(NO_STATE_ENGINE, text.substring(call.end(), close))
			) {
				return call.group(1);
			}
		}
		return null;
	}

	private static String firstWholeValueFunction(final String body) {
		String first = null;
		int firstIndex = Integer.MAX_VALUE;
		for (final String name : MappingExtensionForJawk.WHOLE_VALUE_FUNCTIONS) {
			final int index = body.indexOf(name);
			if (index >= 0 && index < firstIndex) {
				first = name;
				firstIndex = index;
			}
		}
		return first;
	}
}
