package org.metricshub.engine.connector.parser;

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

import java.util.function.BinaryOperator;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.metricshub.engine.awk.MappingExpression;

/**
 * The first-character rule of mapping values for the load-time replacements (<code>${constant::}</code>,
 * <code>${var::}</code>, <code>${env::}</code>): a mapping value that starts with <code>=</code> is an expression
 * and is never replaced, and a mapping text that a replacement turns into <code>=...</code> stays a text, written
 * as the AWK string literal of its text. The later replacements still replace the text of that literal: also in an
 * expression written by hand in that exact form (<code>= "=..."</code>), which is a text as well.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class MappingValueReplacement {

	/**
	 * The path of a mapping value, in a connector or in the <code>monitors</code> of <code>metricshub.yaml</code>
	 * (under a resource, itself maybe under a resource group); never inside the sources of a job (their computes, the
	 * <code>variables</code> of a script), whatever their nested keys. A resource or a monitor may be named
	 * <code>sources</code>, <code>computes</code> or <code>variables</code>.
	 */
	private static final Pattern MAPPING_VALUE_PATH = Pattern.compile(
		"^(?!.*\\.(?:discovery|collect|simple)\\.sources\\.)" +
			"(?:resourceGroups\\..+?\\.)?(?:resources\\..+?\\.)?monitors\\..+?\\.(?:discovery|collect|simple)\\.mapping\\." +
			"(?:attributes|metrics|conditionalCollection|legacyTextParameters)\\..+$"
	);

	/**
	 * Whether the path of a {@link JsonNodeContextUpdater} is that of a mapping value.
	 *
	 * @param path The path of the value
	 * @return true for a value of the attributes, metrics, conditionalCollection or legacyTextParameters of a mapping
	 */
	static boolean isMappingValue(final String path) {
		return path != null && MAPPING_VALUE_PATH.matcher(path).matches();
	}

	/**
	 * The updater of a load-time replacement for {@link JsonNodeContextUpdater}: mapping values follow the
	 * first-character rule, other values are replaced as is.
	 *
	 * @param replacement The replacement of the references
	 * @return The (value, path) updater
	 */
	static BinaryOperator<String> updater(final UnaryOperator<String> replacement) {
		return (value, path) -> isMappingValue(path) ? replace(value, replacement) : replacement.apply(value);
	}

	/**
	 * Replaces the references of a mapping value: an expression is returned unchanged, a text that the replacement
	 * turns into <code>=...</code> is returned as <code>= "&lt;literal&gt;"</code>, so it stays a text. The text of
	 * such a literal, written by an earlier replacement, is still replaced by the later ones.
	 *
	 * @param value       The mapping value
	 * @param replacement The replacement of the references
	 * @return The replaced value
	 */
	static String replace(final String value, final UnaryOperator<String> replacement) {
		if (MappingExpression.isExpression(value)) {
			final String text = literalText(value);
			if (text == null) {
				return value;
			}
			final String replaced = replacement.apply(text);
			return replaced.equals(text) ? value : asText(replaced);
		}
		return asText(replacement.apply(value));
	}

	/**
	 * The mapping value of a text: the text itself, or <code>= "&lt;literal&gt;"</code> when it starts with
	 * <code>=</code>.
	 */
	private static String asText(final String text) {
		return MappingExpression.isExpression(text) ? "= " + awkStringLiteral(text) : text;
	}

	/**
	 * The text of a value written as {@link #replace} writes a text that starts with <code>=</code>:
	 * <code>= "</code>, the escapes of {@link #awkStringLiteral}, <code>"</code>.
	 *
	 * @param value The mapping value, an expression
	 * @return the text, <code>null</code> when the value is another expression
	 */
	static String literalText(final String value) {
		final int end = value.length() - 1;
		if (end < 3 || !value.startsWith("= \"") || value.charAt(end) != '"') {
			return null;
		}
		final StringBuilder text = new StringBuilder(end);
		for (int i = 3; i < end; i++) {
			final char c = value.charAt(i);
			if (c == '"') {
				return null;
			}
			if (c != '\\') {
				text.append(c);
				continue;
			}
			if (++i >= end) {
				return null;
			}
			switch (value.charAt(i)) {
				case '\\' -> text.append('\\');
				case '"' -> text.append('"');
				case 'n' -> text.append('\n');
				case 'r' -> text.append('\r');
				case 't' -> text.append('\t');
				case '0' -> {
					if (i + 2 >= end || !value.startsWith("000", i)) {
						return null;
					}
					text.append('\0');
					i += 2;
				}
				default -> {
					return null;
				}
			}
		}
		return MappingExpression.isExpression(text.toString()) ? text.toString() : null;
	}

	/**
	 * The AWK string literal of a text.
	 *
	 * @param text The text
	 * @return The text between double quotes, with its backslashes, double quotes, line feeds, carriage returns, tabs
	 *         and NUL characters escaped
	 */
	static String awkStringLiteral(final String text) {
		final StringBuilder literal = new StringBuilder(text.length() + 2).append('"');
		for (int i = 0; i < text.length(); i++) {
			final char c = text.charAt(i);
			switch (c) {
				case '\\' -> literal.append("\\\\");
				case '"' -> literal.append("\\\"");
				case '\n' -> literal.append("\\n");
				case '\r' -> literal.append("\\r");
				case '\t' -> literal.append("\\t");
				// Three digits, so that a digit after it is not part of the escape
				case '\0' -> literal.append("\\000");
				default -> literal.append(c);
			}
		}
		return literal.append('"').toString();
	}
}
