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
import io.jawk.jrt.AwkPrintf;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.Getter;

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
		 * Does not compile: see {@link MappingExpression#getError()}
		 */
		INVALID
	}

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
	 * The text of an evaluation result, as <code>print</code> writes it in the output of an AWK script: an integral
	 * number without decimals, any other number with <code>%.15g</code>.
	 *
	 * @param result The result
	 * @return its text, <code>null</code> for <code>null</code> (an empty expression) and for a number that is not
	 *         finite (NaN, an overflow): no value
	 */
	public static String toText(final Object result) {
		if (result == null || result instanceof Number number && !Double.isFinite(number.doubleValue())) {
			return null;
		}
		return AwkPrintf.toAwkString(result, AwkExecutor.TABLE_OFMT, Locale.US);
	}

	private static MappingExpression compile(final String body) {
		try {
			return new MappingExpression(body, ENGINE.compileExpression(body), null);
		} catch (Exception e) {
			return new MappingExpression(body, null, e.getMessage());
		}
	}
}
