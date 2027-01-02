package org.metricshub.engine.strategy.source;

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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.metricshub.engine.awk.EntryVariables;
import org.metricshub.engine.awk.MappingExpression;
import org.metricshub.engine.awk.MappingExpression.Kind;
import org.metricshub.engine.connector.model.common.CustomConcatMethod;
import org.metricshub.engine.connector.model.common.ForEach;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.compute.ToMap;
import org.metricshub.engine.strategy.utils.EntryEvaluator;

/**
 * The expressions in the fields of a <code>forEach</code> source: <code>${= expr}</code> in a text, or
 * <code>= expr</code> as the whole value.
 * <p>
 * The values of the expressions come from the device, and the fields hold references (<code>${source::...}</code>,
 * <code>${protocol::...}</code>) that are replaced after them. So that a value is never read as a reference, nor an
 * expression in the value of a reference, this class first puts a random mark in place of each expression
 * ({@link #of(Source)}), and the value in place of its mark once the references are replaced
 * ({@link #fill(String, List)}).
 */
public final class EntryTemplate {

	/**
	 * What opens an expression in a text.
	 */
	public static final String OPEN = "${=";

	/**
	 * A reference or a macro: <code>${source::x}</code>, <code>${esc(url)::attribute::x}</code>, <code>%{HOSTNAME}</code>.
	 */
	private static final Pattern REFERENCE = Pattern.compile(
		"\\$\\{[\\w.]+(\\(\\w+\\))?::|[$%]\\{(esc\\(\\w+\\))?(::)?[A-Za-z][\\w-]*}"
	);

	/**
	 * The end of a text in which a reference or a macro is open: what follows would be part of its name. Not a block
	 * such as <code>%{ Get-Disk</code> of PowerShell, nor <code>${HOME:-</code> of a shell.
	 */
	private static final Pattern OPEN_REFERENCE = Pattern.compile(
		"[$%]\\{([\\w.()-]|::)*$|\\$\\{[\\w.]+(\\(\\w+\\))?::[^}]*$"
	);

	private static final char MARK = '\uE000';

	private final Pattern marks;
	private final String nonce;
	private final List<MappingExpression> expressions = new ArrayList<>();

	private EntryTemplate() {
		nonce = UUID.randomUUID().toString();
		marks = Pattern.compile(MARK + nonce + ":(\\d+)" + MARK);
	}

	/**
	 * A field whose expression cannot be read: a <code>${=</code> without its <code>}</code>, or an expression that does
	 * not compile.
	 */
	public static class InvalidTemplateException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		InvalidTemplateException(final String message) {
			super(message);
		}
	}

	/**
	 * Replaces the expressions in the fields of a source with their marks.
	 *
	 * @param source The source, whose fields are changed
	 * @return the expressions
	 * @throws InvalidTemplateException when an expression cannot be read, which the load-time check refuses
	 */
	public static EntryTemplate of(final Source source) {
		final EntryTemplate template = new EntryTemplate();
		source.update(template::mark);
		if (source.getEntryConcatMethod() instanceof CustomConcatMethod custom) {
			custom.setConcatStart(template.mark(custom.getConcatStart()));
			custom.setConcatEnd(template.mark(custom.getConcatEnd()));
		}
		return template;
	}

	/**
	 * Checks the expressions of one field.
	 *
	 * @param field The value of the field
	 * @throws InvalidTemplateException when an expression cannot be read
	 */
	public static void check(final String field) {
		new EntryTemplate().mark(field);
	}

	/**
	 * What a field holds besides its expressions.
	 *
	 * @param field The value of the field
	 * @return its text, empty for <code>null</code>
	 * @throws InvalidTemplateException when an expression cannot be read
	 */
	public static String textOf(final String field) {
		final EntryTemplate template = new EntryTemplate();
		return field == null ? "" : template.marks.matcher(template.mark(field)).replaceAll("");
	}

	/**
	 * The names that the expressions of a source read, besides the variables of the entry: those of its
	 * <code>forEach</code>, of its fields, and of the keys of its <code>toMap</code> computes.
	 *
	 * @param source The source
	 * @return the names, which may be those of sources
	 */
	public static Set<String> namesOf(final Source source) {
		final Set<String> names = new HashSet<>();
		final ForEach forEach = source.getForEach();
		if (forEach != null) {
			try {
				final List<MappingExpression> all = new ArrayList<>(of(source.copy()).getExpressions());
				if (MappingExpression.isExpression(forEach.getWhere())) {
					all.add(MappingExpression.of(forEach.getWhere()));
				}
				all.forEach(expression -> addNames(expression, forEach.getEntryAs(), names));
			} catch (InvalidTemplateException e) {
				// The check of the content types refuses the source
			}
		}
		Stream.concat(
			source.getEntryComputes().stream(),
			source.getComputes() == null ? Stream.empty() : source.getComputes().stream()
		)
			.filter(ToMap.class::isInstance)
			.map(compute -> ((ToMap) compute).getKey())
			.filter(MappingExpression::isExpression)
			.forEach(key -> addNames(MappingExpression.of(key), ForEach.DEFAULT_ENTRY_NAME, names));
		return names;
	}

	private static void addNames(final MappingExpression expression, final String entryAs, final Set<String> names) {
		expression.getReferencedNames()
			.stream()
			.filter(name -> !EntryVariables.isEntryName(entryAs, name))
			.forEach(names::add);
	}

	/**
	 * Replaces the expressions of a field with their marks.
	 */
	private String mark(final String field) {
		if (field == null) {
			return null;
		}
		// An = alone is a text: the separator of a list of key=value lines
		if (MappingExpression.isExpression(field) && !field.substring(1).isBlank()) {
			return add(field);
		}
		int open = field.indexOf(OPEN);
		if (open < 0) {
			return field;
		}
		final StringBuilder marked = new StringBuilder();
		int start = 0;
		while (open >= 0) {
			final int close = closingBrace(field, open + OPEN.length());
			// The value of the expression is never part of the name of a reference
			if (OPEN_REFERENCE.matcher(field.substring(start, open)).find()) {
				throw new InvalidTemplateException("an expression cannot be inside a reference: read the source by its name");
			}
			marked.append(field, start, open).append(add(field.substring(open + OPEN.length() - 1, close)));
			start = close + 1;
			open = field.indexOf(OPEN, start);
		}
		return marked.append(field, start, field.length()).toString();
	}

	/**
	 * Keeps an expression.
	 *
	 * @param expression The expression, with its <code>=</code>
	 * @return its mark
	 */
	private String add(final String expression) {
		final MappingExpression compiled = MappingExpression.of(expression);
		if (compiled.getKind() == Kind.INVALID) {
			throw new InvalidTemplateException(compiled.getError());
		}
		if (compiled.getBody().isBlank()) {
			throw new InvalidTemplateException("the expression is empty");
		}
		checkReferences(compiled);
		expressions.add(compiled);
		return MARK + nonce + ":" + (expressions.size() - 1) + MARK;
	}

	/**
	 * Checks that an expression holds no reference nor macro: it is evaluated before they are replaced.
	 *
	 * @param expression The expression
	 * @throws InvalidTemplateException when it holds one
	 */
	public static void checkReferences(final MappingExpression expression) {
		if (REFERENCE.matcher(expression.getBody()).find()) {
			throw new InvalidTemplateException(
				"an expression holds no reference nor macro: read a source by its name, and write a macro outside ${= }"
			);
		}
	}

	/**
	 * The brace that closes an expression: the one that leaves an expression that compiles. Where the braces and the
	 * quotes are not enough to tell, in a regular expression such as <code>/"/</code>, each brace is tried.
	 */
	private static int closingBrace(final String field, final int from) {
		final int expected = balancedBrace(field, from);
		if (expected >= 0 && compiles(field, from, expected)) {
			return expected;
		}
		for (int close = field.indexOf('}', from); close >= 0; close = field.indexOf('}', close + 1)) {
			if (compiles(field, from, close)) {
				return close;
			}
		}
		if (expected < 0) {
			throw new InvalidTemplateException("a ${= has no closing }, or its expression does not compile");
		}
		return expected;
	}

	private static boolean compiles(final String field, final int from, final int close) {
		final MappingExpression expression = MappingExpression.of(field.substring(from - 1, close));
		return expression.getKind() != Kind.INVALID && !expression.getBody().isBlank();
	}

	/**
	 * The brace that closes an expression: not one of a text (<code>"}"</code>), nor one that closes a brace of the
	 * expression (the regular expression <code>/a{2}/</code>).
	 *
	 * @return its position, -1 for none
	 */
	private static int balancedBrace(final String field, final int from) {
		boolean text = false;
		int depth = 0;
		for (int i = from; i < field.length(); i++) {
			switch (field.charAt(i)) {
				case '\\':
					i++;
					break;
				case '"':
					text = !text;
					break;
				case '{':
					depth += text ? 0 : 1;
					break;
				case '}':
					if (!text && depth-- == 0) {
						return i;
					}
					break;
				default:
					break;
			}
		}
		return -1;
	}

	/**
	 * The expressions of the source.
	 *
	 * @return the expressions, in the order of their marks
	 */
	public List<MappingExpression> getExpressions() {
		return expressions;
	}

	/**
	 * Evaluates the expressions on the current entry of the evaluator.
	 *
	 * @param evaluator The evaluator
	 * @return the values, in the order of the expressions
	 * @throws IllegalStateException when an expression has no value
	 */
	List<String> evaluate(final EntryEvaluator evaluator) {
		final List<String> values = new ArrayList<>(expressions.size());
		for (final MappingExpression expression : expressions) {
			try {
				values.add(evaluator.evaluateValue(expression, false));
			} catch (IllegalStateException e) {
				// The expression is connector code
				throw new IllegalStateException(
					"the expression [" + expression.getBody().strip() + "] has no value: " + e.getMessage(),
					e
				);
			}
		}
		return values;
	}

	/**
	 * Puts the values in place of their marks, as they are: nothing in them is replaced.
	 *
	 * @param field  The field, its references replaced
	 * @param values The values, see {@link #evaluate(EntryEvaluator)}
	 * @return the field
	 * @throws IllegalStateException when a value would form a macro (<code>%{PASSWORD}</code>, <code>${file::}</code>),
	 *                               which the extension that sends the request would replace
	 */
	String fill(final String field, final List<String> values) {
		return fill(field, values, true);
	}

	/**
	 * Puts the values in place of their marks in a text that no extension reads, see {@link #fill(String, List)}: it may
	 * hold a macro.
	 *
	 * @param text   The text
	 * @param values The values
	 * @return the text
	 */
	String fillText(final String text, final List<String> values) {
		return fill(text, values, false);
	}

	private String fill(final String field, final List<String> values, final boolean request) {
		if (field == null || field.indexOf(MARK) < 0) {
			return field;
		}
		final Matcher matcher = marks.matcher(field);
		final StringBuffer filled = new StringBuffer();
		while (matcher.find()) {
			final int index = Integer.parseInt(matcher.group(1));
			final String value = values.get(index);
			matcher.appendReplacement(filled, "");
			if (request && SourceUpdaterProcessor.formsMacro(filled, value, field, matcher.end())) {
				throw new IllegalStateException(
					"the value of the expression [" +
						expressions.get(index).getBody().strip() +
						"] would form a macro (%{...} or ${...})"
				);
			}
			filled.append(value);
		}
		return matcher.appendTail(filled).toString();
	}
}
