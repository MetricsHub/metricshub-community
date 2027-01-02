package org.metricshub.engine.connector.update;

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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.SOURCE_REF_PATTERN;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.awk.AwkNames;
import org.metricshub.engine.awk.EntryVariables;
import org.metricshub.engine.awk.MappingExpression;
import org.metricshub.engine.awk.MappingExpression.Kind;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.common.helpers.ObjectPath;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ContentTypeFinding;
import org.metricshub.engine.connector.model.ContentTypeFinding.Rule;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.common.CustomConcatMethod;
import org.metricshub.engine.connector.model.common.EntryConcatMethod;
import org.metricshub.engine.connector.model.common.ForEach;
import org.metricshub.engine.connector.model.common.ResultContent;
import org.metricshub.engine.connector.model.monitor.AbstractMonitorJob;
import org.metricshub.engine.connector.model.monitor.MonitorJob;
import org.metricshub.engine.connector.model.monitor.SimpleMonitorJob;
import org.metricshub.engine.connector.model.monitor.StandardMonitorJob;
import org.metricshub.engine.connector.model.monitor.task.AbstractMonitorTask;
import org.metricshub.engine.connector.model.monitor.task.Mapping;
import org.metricshub.engine.connector.model.monitor.task.source.CopySource;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.connector.model.monitor.task.source.InternalDbQuerySource;
import org.metricshub.engine.connector.model.monitor.task.source.JawkSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.TableJoinSource;
import org.metricshub.engine.connector.model.monitor.task.source.TableUnionSource;
import org.metricshub.engine.connector.model.monitor.task.source.TextUnionSource;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Awk;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Compute;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Json2Csv;
import org.metricshub.engine.connector.model.monitor.task.source.compute.TextOrColumnCompute;
import org.metricshub.engine.connector.model.monitor.task.source.compute.ToMap;
import org.metricshub.engine.connector.model.tool.ConnectorTool;
import org.metricshub.engine.strategy.source.EntryTemplate;
import org.metricshub.engine.strategy.source.SourceUpdaterProcessor;

/**
 * The load-time check of the strict content types (#1560): every rule a connector breaks is a load error
 * ({@link #validate}). The types are static, what each source's chain produces as written: a source produces its
 * {@link Source#getOutputContentType()} (text when run for each entry of another source and concatenated as text), a
 * <code>copy</code> what the chain of its origin ends in, and each compute its output type. The rules:
 * <ul>
 * <li>{@link Rule#TEXT_FEEDS_TABLE}: a text read by a <code>tableJoin</code>, a <code>tableUnion</code> member, a
 * mapping, a tool with columns, a compute that works on columns, an <code>internalDbQuery</code> table, an
 * <code>executeForEachEntryOf</code>, an awk variable or the <code>keyColumns</code> of a source;</li>
 * <li>{@link Rule#TABLE_FEEDS_TEXT}: a table read by a text compute or a <code>textUnion</code> member;</li>
 * <li>{@link Rule#OBJECT_FEEDS_TABLE}, {@link Rule#OBJECT_FEEDS_TEXT}, {@link Rule#OBJECT_INTERPOLATED}: an object
 * where a table or a text is read, and {@link Rule#OBJECT_EXPECTED}: a text or a table read by a
 * <code>forEachEntryOf</code>, or by a <code>toMap</code> with a <code>key</code>;</li>
 * <li>{@link Rule#UNSUPPORTED_OUTPUT}: an <code>output</code> that the source or the compute cannot produce;</li>
 * <li>{@link Rule#INVALID_EXPRESSION}: an expression of a <code>where</code>, a <code>forEach</code> source or a
 * <code>toMap</code> that does not compile, and {@link Rule#INVALID_ENTRIES}: the other errors of the fields that read
 * entries (<code>entries</code>, <code>entryAs</code>, <code>concatMethod</code>);</li>
 * <li>{@link Rule#COLUMN_IN_ENTRY_MAPPING}: a column (<code>$1</code>) in a legacy value of a mapping of entries;</li>
 * <li>{@link Rule#TABLE_UNION_OF_TEXTS} (once per union) and {@link Rule#MIXED_UNION} (once per union, plus each text
 * member);</li>
 * <li>{@link Rule#STRING_LITERAL_ROWS}: a string in <code>tables</code>, <code>leftTable</code> or
 * <code>rightTable</code> that is not exactly one source reference;</li>
 * <li>{@link Rule#NOT_A_REFERENCE}: anything but exactly one source reference in the table of a mapping (its
 * <code>forEachRowOf</code>, or its legacy <code>source</code>), in the input of its
 * <code>prepare</code>, in the <code>source</code> of a tool result, of an <code>executeForEachEntryOf</code> or of
 * an <code>internalDbQuery</code> table, or in the <code>from</code> of a <code>copy</code>;</li>
 * <li>{@link Rule#TABLE_INTERPOLATED}: a table referenced in a field the engine interpolates: the fields a source or
 * a compute updates ({@link Source#update}, {@link Compute#update}, <code>authenticationToken</code> included) unless
 * the source reads its references as sources, and the values of a mapping;</li>
 * <li>{@link Rule#UNRESOLVED_REFERENCE}: a reference, anywhere in a source, a mapping or a tool result, to a source
 * the connector does not have, and a <code>forEachRowOf</code> that the parser did not read;</li>
 * <li>{@link Rule#DEPRECATED_SYNTAX}: the <code>json2Csv</code> type, the ignored <code>json2Table</code>
 * <code>parsingMode</code>, the removed <code>json2Table</code> <code>separator</code>, awk <code>input</code>, awk
 * source <code>inputFormat</code>, and the removed awk <code>keep</code>, <code>exclude</code>,
 * <code>separators</code>, <code>selectColumns</code> and awk source
 * <code>separators</code>;</li>
 * <li>{@link Rule#TABLE_MAPPING_WITHOUT_SOURCE}: a legacy <code>type: table</code> mapping without
 * <code>forEachRowOf</code> nor <code>source</code>;</li>
 * <li>{@link Rule#SOURCE_IN_SIMPLE_MAPPING}: a legacy <code>type: simple</code> mapping with a
 * <code>forEachRowOf</code> or a <code>source</code>;</li>
 * <li>{@link Rule#COLUMN_IN_SIMPLE_MAPPING}: a column (<code>$1</code>) in a legacy value of a simple mapping, whose
 * row has no cell;</li>
 * <li>{@link Rule#KEYS_WITH_SIMPLE_MAPPING}: <code>keys</code> written on a job whose monitors a simple mapping
 * creates: its one instance has no key attribute.</li>
 * </ul>
 * A mapping reads the table of the source that <code>forEachRowOf</code> references, one monitor instance per row;
 * without it, the mapping is simple: it is evaluated once, on a row without any cell. <code>type</code> and
 * <code>source</code> are the legacy spelling. The table of a mapping is
 * a table ({@link Rule#TEXT_FEEDS_TABLE}), the input of its <code>prepare</code> is a text or a table, as the input
 * of an awk source, and its <code>prepare</code> script, like its <code>=</code> values, is AWK that the check does
 * not read.
 * <p>
 * The check also records the static types the engine reads at run time: what each <code>copy</code> produces
 * ({@link CopySource#getOutputContentType()}) and whether a tool returns a text (the <code>textResult</code> of a
 * {@link ConnectorTool}).
 */
@Slf4j
public class ContentTypeCheck {

	/**
	 * Mapper giving the fields of the sources, the computes and the mappings.
	 */
	/**
	 * The fields of a request, where a text never starts with an equals sign.
	 */
	private static final Set<String> REQUEST_FIELDS = Set.of(
		"url",
		"path",
		"header",
		"body",
		"authenticationToken",
		"commandLine",
		"query",
		"oid"
	);

	private static final ObjectMapper MAPPER = JsonHelper.buildObjectMapper();

	/**
	 * The message of a finding. It names where and which rule, never a value of the connector.
	 */
	private static final String MESSAGE = "Connector {} - Content type check: {} in {} at {}: expected {}, actual {} ({})";

	private static final String TABLE = ContentType.TABLE.name();
	private static final String TEXT = ContentType.TEXT.name();
	private static final String OBJECT = ContentType.OBJECT.name();
	private static final String WHERE = ".where";
	private static final String EXPRESSION = "an AWK expression";
	private static final String EXISTING_SOURCE = "an existing source";
	private static final String NONE = "none";
	private static final String SCRIPT_SELECTS = "lines and columns selected by the script";
	private static final String PREPARE_INPUT = "prepare.input";

	/**
	 * A column anywhere in a value, <code>$0</code> included (a function argument, an awk expression), not escaped as
	 * <code>$$</code>.
	 */
	private static final Pattern ANY_COLUMN_PATTERN = Pattern.compile("(?<!\\$)\\$\\d+");

	private final String connectorId;
	private final Map<String, Source> sources = new LinkedHashMap<>();
	private final Map<Source, ContentType> types = new IdentityHashMap<>();
	private final Set<Source> copying = Collections.newSetFromMap(new IdentityHashMap<>());
	private final List<ContentTypeFinding> findings = new ArrayList<>();

	private ContentTypeCheck(final String connectorId) {
		this.connectorId = connectorId;
	}

	/**
	 * Checks the connector and rejects it when it breaks a rule: each finding is logged at ERROR, and the exception
	 * lists them all.
	 *
	 * @param connector   The connector, after the update chain
	 * @param connectorId The identifier of the connector in the findings
	 * @throws IOException when the connector breaks a rule, or when the check itself fails
	 */
	public static void validate(final Connector connector, final String connectorId) throws IOException {
		final List<ContentTypeFinding> found;
		try {
			found = check(connector, connectorId);
		} catch (RuntimeException e) {
			throw new IOException("Connector " + connectorId + " - Content type check failed", e);
		}
		if (!found.isEmpty()) {
			log(found);
			throw new IOException(
				"Connector " +
					connectorId +
					" breaks the strict content types: " +
					found.stream().map(ContentTypeFinding::toString).collect(Collectors.joining("; "))
			);
		}
	}

	/**
	 * Checks the connector and records its static types.
	 *
	 * @param connector   The connector, after the update chain
	 * @param connectorId The identifier of the connector in the findings
	 * @return the findings, in source order
	 */
	public static List<ContentTypeFinding> check(final Connector connector, final String connectorId) {
		final ContentTypeCheck check = new ContentTypeCheck(connectorId);
		check.run(connector);
		return check.findings;
	}

	/**
	 * Logs each finding at ERROR.
	 *
	 * @param findings The findings of a connector
	 */
	public static void log(final List<ContentTypeFinding> findings) {
		for (final ContentTypeFinding finding : findings) {
			log.error(
				MESSAGE,
				finding.connectorId(),
				finding.rule(),
				finding.sourceKey(),
				finding.location(),
				finding.expected(),
				finding.actual(),
				finding.hint()
			);
		}
	}

	/**
	 * The static type of what the source produces before its computes run.
	 *
	 * @param source  The source
	 * @param sources Every source of its connector, by key
	 * @return the content type
	 */
	public static ContentType startType(final Source source, final Map<String, Source> sources) {
		final ContentTypeCheck check = new ContentTypeCheck(null);
		check.sources.putAll(sources);
		return check.startType(source);
	}

	private void run(final Connector connector) {
		forEachSource(connector, source -> sources.put(source.getKey(), source));
		sources.values().forEach(this::checkSource);
		if (connector.getMonitors() != null) {
			connector.getMonitors().forEach((name, job) -> {
				if (job instanceof StandardMonitorJob standard) {
					checkMapping("monitors." + name + ".discovery", standard.getDiscovery());
					checkMapping("monitors." + name + ".collect", standard.getCollect());
					checkKeys("monitors." + name, standard);
				} else if (job instanceof SimpleMonitorJob simple) {
					checkMapping("monitors." + name + ".simple", simple.getSimple());
					checkKeys("monitors." + name, simple);
				}
			});
		}
		if (connector.getTools() != null) {
			connector.getTools().forEach(this::checkTool);
		}
		// What the engine reads at run time, e.g. to type the empty result of a copy: what one entry of the copy
		// produces, the result type (Source#getResultContentType) adds the concatenation and the computes of an entry
		sources.values().forEach(source -> {
			if (source instanceof CopySource copy) {
				copy.setOutputContentType(entryType(copy));
			}
		});
	}

	private void checkSource(final Source source) {
		final String key = source.getKey();

		// Every reference, wherever it is, designates a source of the connector
		final JsonNode tree = toTree(source, "key", "references");
		walk(
			tree,
			"",
			(field, value) -> references(value).stream()
				.filter(reference -> resolve(reference) == null)
				.forEach(
					reference -> add(
						key,
						fieldOf(source, field) + " -> " + reference,
						Rule.UNRESOLVED_REFERENCE,
						EXISTING_SOURCE,
						NONE
					)
				)
		);

		if (source instanceof TableUnionSource union) {
			checkTableUnion(key, union.getTables());
		} else if (source instanceof TextUnionSource textUnion && textUnion.getTexts() != null) {
			for (int index = 0; index < textUnion.getTexts().size(); index++) {
				for (final String reference : references(textUnion.getTexts().get(index))) {
					checkFeeds(key, "texts[" + index + "] -> " + reference, ContentType.TEXT, typeOf(reference));
				}
			}
		} else if (source instanceof TableJoinSource join) {
			checkJoinInput(key, "leftTable", join.getLeftTable());
			checkJoinInput(key, "rightTable", join.getRightTable());
		} else if (source instanceof InternalDbQuerySource query && query.getTables() != null) {
			for (int index = 0; index < query.getTables().size(); index++) {
				checkReference(key, "tables[" + index + "]", query.getTables().get(index).getSource());
				checkTableRead(key, "tables[" + index + "]", query.getTables().get(index).getSource());
			}
		} else if (source instanceof CopySource copy) {
			checkReference(key, "from", copy.getFrom());
		} else if (source instanceof JawkSource jawk) {
			checkVariables(key, "", jawk.getVariables());
			if (jawk.isInputFormatDeclared()) {
				add(key, "inputFormat", Rule.DEPRECATED_SYNTAX, "no inputFormat", "inputFormat");
			}
			for (final String reference : references(jawk.getInput())) {
				if (typeOf(reference) == ContentType.OBJECT) {
					add(key, "input -> " + reference, Rule.OBJECT_INTERPOLATED, "TEXT or TABLE", OBJECT);
				}
			}
			if (jawk.isSeparatorsDeclared()) {
				add(key, "separators", Rule.DEPRECATED_SYNTAX, "no separators", "separators");
			}
		}

		checkOutput(key, source);

		if (source.getForEach() != null) {
			checkForEach(key, source);
		} else if (source.isExecuteForEachEntryOf()) {
			checkReference(key, "executeForEachEntryOf", source.getExecuteForEachEntryOf());
			checkTableRead(key, "executeForEachEntryOf", source.getExecuteForEachEntryOf());
		}

		checkExpressionFields(key, source, tree);

		// A source reading its references as sources (copy, unions, join, awk on a source) interpolates none
		if (!SourceUpdaterProcessor.isSourceWithProtectedReferences(source)) {
			final Source copy = source.copy();
			checkInterpolated(key, "", copy, copy::update);
		}

		// The computes of each entry read what the source produces for one entry
		checkComputes(
			key,
			source.getForEach() == null ? "executeForEachEntryOf " : "forEach ",
			source.getEntryComputes(),
			entryType(source)
		);
		checkComputes(key, "", source.getComputes() == null ? List.of() : source.getComputes(), startType(source));

		// The key columns key the table that the computes end in
		if (source.getKeyColumns() != null && !source.getKeyColumns().isEmpty()) {
			checkFeeds(key, "keyColumns", ContentType.TABLE, typeOf(source));
		}
	}

	/**
	 * The <code>output</code> of a source: an object only for an <code>http</code> source, of its body, and a table for
	 * the others that have the field.
	 */
	private void checkOutput(final String key, final Source source) {
		if (source instanceof HttpSource http) {
			if (http.getOutput() == ContentType.TABLE) {
				add(key, "output", Rule.UNSUPPORTED_OUTPUT, "TEXT or OBJECT", TABLE);
			} else if (http.getOutput() == ContentType.OBJECT && http.getResultContent() != ResultContent.BODY) {
				add(
					key,
					"output",
					Rule.UNSUPPORTED_OUTPUT,
					"resultContent: body",
					"resultContent: " + http.getResultContent().getName()
				);
			}
		} else if (!(source instanceof CopySource) && source.getOutputContentType() == ContentType.OBJECT) {
			add(key, "output", Rule.UNSUPPORTED_OUTPUT, "TEXT or TABLE", OBJECT);
		}
	}

	/**
	 * The <code>forEach</code> of a source: what it reads, the entry, the expressions of the fields, and how the results
	 * of the entries are concatenated.
	 */
	private void checkForEach(final String key, final Source source) {
		final ForEach forEach = source.getForEach();
		checkReference(key, "forEach.in", forEach.getSource());
		final ContentType driver = typeOf(forEach.getSource());
		if (driver == ContentType.TEXT) {
			add(key, "forEach.in -> " + forEach.getSource().trim(), Rule.TEXT_FEEDS_TABLE, "TABLE or OBJECT", TEXT);
		}
		if (driver == ContentType.TABLE && forEach.getEntries() != null) {
			add(key, "forEach.entries", Rule.INVALID_ENTRIES, OBJECT, TABLE);
		}
		checkEntries(key, "forEach", forEach.getEntries(), forEach.getEntryAs(), forEach.getWhere());

		if (source instanceof HttpSource http) {
			checkColumn(key, "url", http.getUrl());
			checkColumn(key, "path", http.getPath());
		}

		final Source copy = source.copy();
		final UnaryOperator<String> check = value -> {
			checkTemplate(key, "forEach", value);
			return value;
		};
		copy.update(check);
		if (forEach.getConcatMethod() instanceof CustomConcatMethod custom) {
			check.apply(custom.getConcatStart());
			check.apply(custom.getConcatEnd());
		}

		if (forEach.getConcatMethod() != EntryConcatMethod.LIST) {
			ContentType type = entryType(source);
			for (final Compute compute : source.getEntryComputes()) {
				type = compute.getOutputContentType(type);
			}
			if (type == ContentType.OBJECT) {
				add(key, "forEach.concatMethod", Rule.INVALID_ENTRIES, "list", forEach.getConcatMethod().getDescription());
			} else if (driver == ContentType.OBJECT && forEach.getConcatMethod() == EntryConcatMethod.JSON_ARRAY_EXTENDED) {
				add(key, "forEach.concatMethod", Rule.INVALID_ENTRIES, "the rows of a table", OBJECT);
			}
		}
	}

	/**
	 * The expressions that no one evaluates: in a source that runs for no entry, or in a field that is not one of those
	 * that a <code>forEach</code> fills. They would be sent as they are.
	 *
	 * @param key    The key of the source
	 * @param source The source
	 * @param tree   Its fields
	 */
	private void checkExpressionFields(final String key, final Source source, final JsonNode tree) {
		final Set<String> fields = new HashSet<>();
		source.copy().update(value -> {
			fields.add(value);
			return value;
		});
		// Without a forEach, a field that is one expression is a text, as one that holds an expression
		final Set<String> filled = source.getForEach() == null ? Set.of() : fields;
		walk(tree, "", (field, value) -> {
			// In AWK code, it is a text of the script
			if (filled.contains(value) || field.endsWith("script") || field.endsWith(WHERE)) {
				return;
			}
			// The texts of a custom concatenation are filled too. The description of the method, a field for the JSON
			// mapper, holds them both
			if (source.getForEach() != null && field.toLowerCase(Locale.ROOT).contains("concatmethod")) {
				return;
			}
			if (value.contains(EntryTemplate.OPEN) || isMisplaced(source, field, value)) {
				add(
					key,
					fieldOf(source, field),
					Rule.INVALID_ENTRIES,
					source.getForEach() == null ? "a forEach" : "a field that takes an expression",
					EntryTemplate.OPEN + " }"
				);
			}
		});
	}

	/**
	 * Whether a whole value is an expression in a field that takes none: in the request of a source without
	 * <code>forEach</code>, or in the value of a compute or a variable. In the other fields, a text may start with an
	 * equals sign: a separator, or a regular expression such as <code>= 0$</code>.
	 */
	private static boolean isMisplaced(final Source source, final String field, final String value) {
		if (
			!MappingExpression.isExpression(value) ||
				value.substring(1).isBlank() ||
				MappingExpression.of(value).getKind() == Kind.INVALID
		) {
			return false;
		}
		if (source.getForEach() == null) {
			return REQUEST_FIELDS.contains(field);
		}
		return field.contains("omputes[")
			? field.endsWith("].value") || field.contains("].variables.")
			: source instanceof JawkSource && field.startsWith("variables.");
	}

	/**
	 * The URL and the path of a <code>forEach</code> source: a column outside an expression, which an
	 * <code>executeForEachEntryOf</code> replaces, would be sent as it is.
	 */
	private void checkColumn(final String key, final String field, final String value) {
		try {
			final Matcher column = ANY_COLUMN_PATTERN.matcher(EntryTemplate.textOf(value));
			if (column.find()) {
				add(key, field, Rule.INVALID_ENTRIES, EntryTemplate.OPEN + " " + column.group() + "}", column.group());
			}
		} catch (EntryTemplate.InvalidTemplateException e) {
			// The check of the expressions has its own finding
		}
	}

	/**
	 * The expressions <code>${= ...}</code> and <code>= ...</code> of a field of a <code>forEach</code> source.
	 */
	private void checkTemplate(final String key, final String location, final String value) {
		try {
			EntryTemplate.check(value);
		} catch (EntryTemplate.InvalidTemplateException e) {
			add(key, location, Rule.INVALID_EXPRESSION, EXPRESSION, "an error: " + e.getMessage());
		}
	}

	/**
	 * The fields that read entries, in a mapping and in a <code>forEach</code>.
	 *
	 * @param key      The key of the source
	 * @param location Where the fields are
	 * @param entries  The path of the entries, null for none
	 * @param entryAs  The name of the entry, null for none
	 * @param where    The condition, null for none
	 */
	private void checkEntries(
		final String key,
		final String location,
		final String entries,
		final String entryAs,
		final String where
	) {
		try {
			ObjectPath.of(entries);
		} catch (IllegalArgumentException e) {
			add(key, location + ".entries", Rule.INVALID_ENTRIES, "a path such as /data/items", e.getMessage());
		}
		// A name that AWK reserves (a keyword, a function, NR) is not an identifier of the script
		if (
			entryAs != null &&
				(!AwkNames.isIdentifier(entryAs) ||
					EntryVariables.isReserved(entryAs) ||
					MappingExpression.of("= " + entryAs + "[1]").getKind() != MappingExpression.Kind.EVAL ||
					!MappingExpression.of("= " + entryAs + "[1]").getReferencedNames().contains(entryAs))
		) {
			add(key, location + ".entryAs", Rule.INVALID_ENTRIES, "an AWK name that is not a keyword or a function", entryAs);
		}
		if (where != null) {
			checkExpression(key, location + WHERE, where);
			checkNoReference(key, location + WHERE, where);
		}
	}

	/**
	 * A reference or a macro in the expression of a source, where it is not replaced.
	 */
	private void checkNoReference(final String key, final String location, final String value) {
		if (MappingExpression.isExpression(value)) {
			try {
				EntryTemplate.checkReferences(MappingExpression.of(value));
			} catch (EntryTemplate.InvalidTemplateException e) {
				add(key, location, Rule.INVALID_EXPRESSION, EXPRESSION, "an error: " + e.getMessage());
			}
		}
	}

	/**
	 * A field that is one AWK expression.
	 */
	private void checkExpression(final String key, final String location, final String value) {
		if (!MappingExpression.isExpression(value)) {
			add(key, location, Rule.INVALID_EXPRESSION, EXPRESSION, "a text");
			return;
		}
		// As a condition too: a comment at the end of one would hide what follows it
		final MappingExpression expression = location.endsWith(WHERE)
			? MappingExpression.condition(value)
			: MappingExpression.of(value);
		if (expression.getKind() == MappingExpression.Kind.INVALID) {
			add(key, location, Rule.INVALID_EXPRESSION, EXPRESSION, "an error: " + expression.getError());
		}
	}

	/**
	 * The field as the connector writes it: a <code>forEach</code> is an <code>executeForEachEntryOf</code> in the
	 * model.
	 */
	private static String fieldOf(final Source source, final String field) {
		return source.getForEach() == null
			? field
			: field.replaceFirst("^executeForEachEntryOf\\.source", "forEach.in")
				.replaceFirst("^executeForEachEntryOf", "forEach");
	}

	/**
	 * What a consumer reads against what feeds it. Nothing to say about an unresolved source, which has its own finding.
	 */
	private void checkFeeds(
		final String key,
		final String location,
		final ContentType expected,
		final ContentType actual
	) {
		if (actual == null || actual == expected) {
			return;
		}
		final Rule rule;
		if (expected == ContentType.OBJECT) {
			rule = Rule.OBJECT_EXPECTED;
		} else if (actual == ContentType.OBJECT) {
			rule = expected == ContentType.TABLE ? Rule.OBJECT_FEEDS_TABLE : Rule.OBJECT_FEEDS_TEXT;
		} else {
			rule = expected == ContentType.TABLE ? Rule.TEXT_FEEDS_TABLE : Rule.TABLE_FEEDS_TEXT;
		}
		add(key, location, rule, expected.name(), actual.name());
	}

	/**
	 * The chain as written: each compute's input against what flows into it.
	 *
	 * @param key      The key of the source
	 * @param prefix   Where the chain is in the source, for the findings: empty for the computes of the source
	 * @param computes The computes of the chain
	 * @param start    What flows into the first compute
	 */
	private void checkComputes(
		final String key,
		final String prefix,
		final List<Compute> computes,
		final ContentType start
	) {
		ContentType current = start;
		for (int index = 0; index < computes.size(); index++) {
			final Compute compute = computes.get(index);
			final String where = prefix + compute.getType() + " #" + index;
			// An awk reads whatever it gets: no input type
			final ContentType input = compute.getInputContentType();
			if (compute instanceof TextOrColumnCompute textOrColumn) {
				// The content decides whether such a compute takes a column: a text has none, a table needs one
				if (current == ContentType.TEXT && textOrColumn.getColumn() != null) {
					add(key, where, Rule.COLUMN_ON_TEXT, "no column", "column: " + textOrColumn.getColumn());
				} else if (current == ContentType.TABLE && textOrColumn.getColumn() == null) {
					add(key, where, Rule.NO_COLUMN_ON_TABLE, "column", "no column");
				} else if (current == ContentType.OBJECT) {
					checkFeeds(key, where, textOrColumn.getColumn() == null ? ContentType.TEXT : ContentType.TABLE, current);
				}
			} else if (input != null && !compute.accepts(current)) {
				checkFeeds(key, where, input, current);
			}
			if (compute instanceof ToMap toMap && toMap.getKey() != null) {
				checkEntries(key, where, toMap.getEntries(), null, null);
				checkExpression(key, where + ".key", toMap.getKey());
				checkNoReference(key, where + ".key", toMap.getKey());
			}
			if (compute instanceof Awk && compute.getOutputContentType() == ContentType.OBJECT) {
				add(key, where + " output", Rule.UNSUPPORTED_OUTPUT, "TEXT or TABLE", OBJECT);
			}
			if ("json2Csv".equalsIgnoreCase(compute.getType())) {
				add(key, where, Rule.DEPRECATED_SYNTAX, "json2Table", "json2Csv");
			}
			if (compute instanceof Json2Csv json2Table) {
				if (json2Table.isParsingModeDeclared()) {
					add(key, where + " parsingMode", Rule.DEPRECATED_SYNTAX, "no parsingMode", "parsingMode");
				}
				if (json2Table.isSeparatorDeclared()) {
					add(key, where + " separator", Rule.DEPRECATED_SYNTAX, "no separator", "separator");
				}
			}
			if (compute instanceof Awk awk) {
				checkVariables(key, where + " ", awk.getVariables());
				if (awk.isInputDeclared()) {
					add(key, where + " input", Rule.DEPRECATED_SYNTAX, "no input", "input");
				}
				for (final String option : awk.getRemovedOptions()) {
					add(key, where + " " + option, Rule.DEPRECATED_SYNTAX, SCRIPT_SELECTS, option);
				}
			}
			final Compute copy = compute.copy();
			checkInterpolated(key, where + " ", copy, copy::update);
			current = compute.getOutputContentType(current);
		}
	}

	/**
	 * A <code>tableUnion</code>: one finding for a union of texts, a mixed union and its text members, the string
	 * literals. An unresolved member counts as neither.
	 */
	private void checkTableUnion(final String key, final List<Object> tables) {
		if (tables == null) {
			return;
		}
		final Map<Integer, String> texts = new LinkedHashMap<>();
		boolean hasTable = false;
		for (int index = 0; index < tables.size(); index++) {
			final Object member = tables.get(index);
			if (member instanceof String reference && isReference(reference)) {
				final ContentType type = typeOf(reference);
				if (type == ContentType.OBJECT) {
					checkFeeds(key, "tables[" + index + "] -> " + reference.trim(), ContentType.TABLE, type);
				} else if (type == ContentType.TEXT) {
					texts.put(index, reference.trim());
				} else if (type == ContentType.TABLE) {
					hasTable = true;
				}
			} else {
				if (member instanceof String) {
					add(key, "tables[" + index + "]", Rule.STRING_LITERAL_ROWS, "list of rows", "string");
				}
				hasTable = true;
			}
		}
		if (texts.isEmpty()) {
			return;
		}
		if (!hasTable) {
			add(key, "tables", Rule.TABLE_UNION_OF_TEXTS, TABLE, TEXT);
			return;
		}
		add(key, "tables", Rule.MIXED_UNION, TABLE, "TEXT and TABLE");
		texts.forEach(
			(index, reference) -> add(key, "tables[" + index + "] -> " + reference, Rule.TEXT_FEEDS_TABLE, TABLE, TEXT)
		);
	}

	private void checkJoinInput(final String key, final String field, final String table) {
		// Null: written as a list of rows
		if (table == null) {
			return;
		}
		if (isReference(table)) {
			checkTableRead(key, field, table);
		} else {
			add(key, field, Rule.STRING_LITERAL_ROWS, "list of rows", "string");
		}
	}

	/**
	 * Awk variables: a source reference is exposed as that source's table.
	 */
	private void checkVariables(final String key, final String prefix, final Map<String, ?> variables) {
		if (variables != null) {
			variables.forEach((name, value) -> checkVariable(key, prefix + "variables." + name, value));
		}
	}

	/**
	 * Checks the source references of one variable value, and of every value nested in it when it is a list or a map.
	 *
	 * @param key   The key of the source
	 * @param where Where the value is, for the finding
	 * @param value The value: a scalar, a {@link Collection}, a {@link Map}, or <code>null</code>
	 */
	private void checkVariable(final String key, final String where, final Object value) {
		if (value instanceof Collection<?> list) {
			list.forEach(item -> checkVariable(key, where, item));
		} else if (value instanceof Map<?, ?> map) {
			map.values().forEach(item -> checkVariable(key, where, item));
		} else if (value != null) {
			references(value.toString()).forEach(reference -> {
				// An object is an array of arrays
				if (typeOf(reference) != ContentType.OBJECT) {
					checkTableRead(key, where, reference);
				}
			});
		}
	}

	/**
	 * A field the engine reads as a source: a hard-coded table is not written there, a <code>static</code> source
	 * holds it.
	 */
	private void checkReference(final String key, final String location, final String value) {
		if (value != null && !isReference(value)) {
			add(key, location, Rule.NOT_A_REFERENCE, "a source reference", "a literal");
		}
	}

	/**
	 * A field read as a table.
	 */
	private void checkTableRead(final String key, final String location, final String value) {
		for (final String reference : references(value)) {
			checkFeeds(key, location + " -> " + reference, ContentType.TABLE, typeOf(reference));
		}
	}

	/**
	 * The fields the engine interpolates are exactly those the holder's update visits: a table referenced there
	 * gives an empty text (or, for <code>authenticationToken</code>, is read as its first cell).
	 *
	 * @param holder A copy of the source or the compute, to name the fields
	 * @param update The holder's update
	 */
	private void checkInterpolated(
		final String key,
		final String prefix,
		final Object holder,
		final Consumer<UnaryOperator<String>> update
	) {
		// The holder's own fields: a source's computes are checked on their own. Fields holding the same value are
		// named in turn, so that each visit of that value reports a field of its own
		final Map<String, Deque<String>> fields = new HashMap<>();
		walk(
			toTree(holder, "key", "references", "computes"),
			"",
			(field, value) -> fields.computeIfAbsent(value, _ -> new ArrayDeque<>()).add(field)
		);
		update.accept(value -> {
			final Deque<String> names = fields.get(value);
			final String field = names == null || names.isEmpty() ? "?" : names.poll();
			for (final String reference : references(value)) {
				final ContentType type = typeOf(reference);
				if (type == ContentType.TABLE || type == ContentType.OBJECT) {
					add(key, prefix + field + " -> " + reference, interpolated(type), TEXT, type.name());
				}
			}
			return value;
		});
	}

	/**
	 * The rule that a table or an object breaks in a field that the engine interpolates.
	 */
	private static Rule interpolated(final ContentType type) {
		return type == ContentType.OBJECT ? Rule.OBJECT_INTERPOLATED : Rule.TABLE_INTERPOLATED;
	}

	/**
	 * A simple mapping that creates the monitors makes the monitor type a singleton for the connector: the job writes
	 * no keys, since the one instance has no key attribute.
	 *
	 * @param location Where the job is, e.g. <code>monitors.cpu</code>
	 * @param job      The job
	 */
	private void checkKeys(final String location, final AbstractMonitorJob job) {
		if (job.isSingleton() && job.getWrittenKeys() != null) {
			add(NONE, location + ".keys", Rule.KEYS_WITH_SIMPLE_MAPPING, NONE, job.getWrittenKeys().toString());
		}
	}

	/**
	 * @param job  Where the task is, e.g. <code>monitors.cpu.discovery</code>
	 * @param task The task
	 */
	private void checkMapping(final String job, final AbstractMonitorTask task) {
		if (task == null || task.getMapping() == null) {
			return;
		}
		final Mapping mapping = task.getMapping();
		final String location = job + ".mapping";
		// The table the mapping reads: the parser set the source from forEachRowOf, or the source is written (legacy).
		// A finding about that table is where the connector wrote it.
		final boolean entries = mapping.getForEachEntryOf() != null;
		final String written = entries ? mapping.getForEachEntryOf() : mapping.getForEachRowOf();
		final String tableLocation = location +
			(entries ? ".forEachEntryOf" : written != null ? ".forEachRowOf" : ".source");
		// The finding does not name a literal source: it is a value of the connector
		checkReference(NONE, tableLocation, mapping.getSource());
		// The parser sets the source from forEachRowOf. Another source: the parser did not read forEachRowOf (it,
		// mapping or the job is written in another letter case) and the mapping would read no table, or that of a
		// legacy source written next to it
		if (written != null && !written.equals(mapping.getSource())) {
			add(NONE, tableLocation, Rule.UNRESOLVED_REFERENCE, EXISTING_SOURCE, NONE);
		}
		final String mappingSource = isReference(mapping.getSource()) ? mapping.getSource().trim() : NONE;
		// A mapping that reads a table gives one instance per row; a simple mapping reads none and is evaluated once.
		// The legacy type, when written, only confirms it.
		final boolean simple = mapping.isSimple();
		if (mapping.getType() == Mapping.Type.SIMPLE && !simple) {
			add(NONE, tableLocation, Rule.SOURCE_IN_SIMPLE_MAPPING, NONE, "a source");
		} else if (mapping.getType() == Mapping.Type.TABLE && simple) {
			add(NONE, location, Rule.TABLE_MAPPING_WITHOUT_SOURCE, "a source", NONE);
		}
		checkEntries(NONE, location, mapping.getEntries(), mapping.getEntryAs(), mapping.getWhere());
		if (!entries && (mapping.getEntries() != null || mapping.getEntryAs() != null)) {
			add(NONE, location, Rule.INVALID_ENTRIES, "forEachEntryOf with entries or entryAs", NONE);
		}
		if (simple && mapping.getWhere() != null) {
			add(NONE, location + WHERE, Rule.INVALID_ENTRIES, "forEachEntryOf or forEachRowOf", NONE);
		}
		if (mapping.getPrepare() != null) {
			checkReference(NONE, location + "." + PREPARE_INPUT, mapping.getPrepare().input());
		}
		// The expressions (= ...) are compiled now, at load, not when a job first evaluates them
		if (isPath(mapping.getEntries())) {
			mapping.getCompiled();
		}
		// forEachRowOf and forEachEntryOf are not walked: the source holds them. The condition is AWK
		walk(toTree(mapping, "forEachRowOf", "forEachEntryOf", "where"), "", (field, value) -> {
			// The prepare script is AWK, as the expressions are
			if ("prepare.script".equals(field)) {
				return;
			}
			if (isSectionField(field)) {
				// An expression is AWK: no reference, and a "$1" may be in a string literal
				if (MappingExpression.isExpression(value)) {
					return;
				}
				// What the mapping reads as a column: $0 too, anywhere
				if (simple && readsColumn(value)) {
					add(NONE, location + "." + field, Rule.COLUMN_IN_SIMPLE_MAPPING, "a constant or a text source", "a column");
				} else if (entries && readsColumn(value)) {
					add(NONE, location + "." + field, Rule.COLUMN_IN_ENTRY_MAPPING, EXPRESSION, "a column");
				}
			}
			final String where = "source".equals(field) ? tableLocation : location + "." + field;
			for (final String reference : references(value)) {
				final ContentType type = typeOf(reference);
				if (type == null) {
					add(mappingSource, where + " -> " + reference, Rule.UNRESOLVED_REFERENCE, EXISTING_SOURCE, NONE);
				} else if ("source".equals(field)) {
					checkFeeds(mappingSource, location, entries ? ContentType.OBJECT : ContentType.TABLE, type);
				} else if (type == ContentType.OBJECT || (type == ContentType.TABLE && !PREPARE_INPUT.equals(field))) {
					// The mapping interpolates a text in its values. Its prepare script reads a text or a table
					add(mappingSource, where + " -> " + reference, interpolated(type), TEXT, type.name());
				}
			}
		});
	}

	/**
	 * @return whether the path of the entries compiles: otherwise, the mapping does not
	 */
	private static boolean isPath(final String entries) {
		try {
			ObjectPath.of(entries);
			return true;
		} catch (IllegalArgumentException e) {
			return false;
		}
	}

	/**
	 * @return whether the field of the mapping is a value of a section: attributes, metrics, conditionalCollection,
	 *         legacyTextParameters
	 */
	private static boolean isSectionField(final String field) {
		return (field.startsWith("attributes.") ||
			field.startsWith("metrics.") ||
			field.startsWith("conditionalCollection.") ||
			field.startsWith("legacyTextParameters."));
	}

	/**
	 * @return whether the mapping reads the value as a column: <code>$1</code> or <code>$0</code> anywhere
	 */
	private static boolean readsColumn(final String value) {
		return ANY_COLUMN_PATTERN.matcher(value).find();
	}

	/**
	 * A tool returns the table of its result source when it declares columns, its text when it declares none and that
	 * source ends in text, or in an object, which is then written as JSON.
	 */
	private void checkTool(final String name, final ConnectorTool tool) {
		if (tool.getResult() == null) {
			return;
		}
		final String location = "tools." + name + ".result";
		if (!isReference(tool.getResult().source())) {
			checkReference(NONE, location + ".source", tool.getResult().source());
			return;
		}
		final Source result = toolResultSource(tool);
		if (result == null) {
			add(tool.getResult().source().trim(), location, Rule.UNRESOLVED_REFERENCE, EXISTING_SOURCE, NONE);
			return;
		}
		final boolean hasColumns = tool.getResult().columns() != null && !tool.getResult().columns().isEmpty();
		final ContentType type = typeOf(result);
		if (hasColumns) {
			checkFeeds(result.getKey(), location, ContentType.TABLE, type);
		}
		// An object is returned as its JSON text
		tool.setTextResult(!hasColumns && type != ContentType.TABLE);
	}

	/**
	 * The source a tool returns: its result reference, short (<code>${source::name}</code>, a source of the tool) or
	 * full.
	 *
	 * @param tool The tool
	 * @return the source, null when the reference designates none of the tool's sources
	 */
	private static Source toolResultSource(final ConnectorTool tool) {
		if (tool.getSources() == null) {
			return null;
		}
		final String reference = tool.getResult().source().trim();
		for (final Map.Entry<String, Source> entry : tool.getSources().entrySet()) {
			if (reference.equals("${source::" + entry.getKey() + "}") || reference.equals(entry.getValue().getKey())) {
				return entry.getValue();
			}
		}
		return null;
	}

	/**
	 * What the source produces before its computes run: text when it runs for each entry of another source and
	 * concatenates the results as text, what it produces for one entry otherwise (see {@link #entryType}), through the
	 * computes of an entry.
	 */
	private ContentType startType(final Source source) {
		if (source.isExecuteForEachEntryOf() && source.getEntryConcatMethod() != EntryConcatMethod.LIST) {
			return ContentType.TEXT;
		}
		ContentType type = entryType(source);
		for (final Compute compute : source.getEntryComputes()) {
			type = compute.getOutputContentType(type);
		}
		return type;
	}

	/**
	 * What the source produces for one entry, before any compute: what the chain of its origin ends in for a copy (a
	 * table when the origin cannot be resolved or the copies make a cycle), its output type otherwise.
	 */
	private ContentType entryType(final Source source) {
		if (source instanceof CopySource copy) {
			final Source origin = copy.getFrom() == null ? null : resolve(copy.getFrom());
			if (origin == null || !copying.add(copy)) {
				return ContentType.TABLE;
			}
			try {
				return typeOf(origin);
			} finally {
				copying.remove(copy);
			}
		}
		return source.getOutputContentType();
	}

	/**
	 * The static type of the referenced source, null when the connector has no such source.
	 */
	private ContentType typeOf(final String reference) {
		final Source source = resolve(reference);
		return source == null ? null : typeOf(source);
	}

	/**
	 * What the source's chain ends in: what the source produces, through its computes (a compute such as an
	 * <code>append</code> leaves the type as it is).
	 */
	private ContentType typeOf(final Source source) {
		final ContentType known = types.get(source);
		if (known != null) {
			return known;
		}
		ContentType type = startType(source);
		if (source.getComputes() != null) {
			for (final Compute compute : source.getComputes()) {
				type = compute.getOutputContentType(type);
			}
		}
		types.put(source, type);
		return type;
	}

	/**
	 * The referenced source, as the engine looks it up: the parser made every reference it could resolve absolute, and
	 * the engine looks up that exact key, with no fallback on a short reference that stayed short.
	 */
	private Source resolve(final String reference) {
		return sources.get(reference.trim());
	}

	private void add(
		final String sourceKey,
		final String location,
		final Rule rule,
		final String expected,
		final String actual
	) {
		findings.add(new ContentTypeFinding(connectorId, sourceKey, location, rule, expected, actual));
	}

	/**
	 * Whether the whole value, trimmed, is exactly one <code>${source::...}</code> reference: a value that only holds
	 * one among other text is a literal.
	 */
	private static boolean isReference(final String value) {
		return value != null && SOURCE_REF_PATTERN.matcher(value.trim()).matches();
	}

	/**
	 * The <code>${source::...}</code> references of the value, trimmed, in order.
	 */
	private static List<String> references(final String value) {
		final List<String> references = new ArrayList<>();
		if (value != null) {
			final Matcher matcher = SOURCE_REF_PATTERN.matcher(value);
			while (matcher.find()) {
				references.add(matcher.group().trim());
			}
		}
		return references;
	}

	/**
	 * The JSON form of the value, without the excluded top-level fields; nothing when it cannot be serialized.
	 */
	private static JsonNode toTree(final Object value, final String... excluded) {
		try {
			final JsonNode tree = MAPPER.valueToTree(value);
			if (tree instanceof ObjectNode object) {
				object.remove(List.of(excluded));
			}
			return tree;
		} catch (IllegalArgumentException e) {
			return MissingNode.getInstance();
		}
	}

	/**
	 * Visits every text of the tree with its path, e.g. <code>computes[0].value</code>.
	 */
	private static void walk(final JsonNode node, final String path, final BiConsumer<String, String> visitor) {
		if (node.isTextual()) {
			visitor.accept(path, node.asText());
		} else if (node.isObject()) {
			node.fieldNames()
				.forEachRemaining(field -> walk(node.get(field), path.isEmpty() ? field : path + "." + field, visitor));
		} else if (node.isArray()) {
			for (int index = 0; index < node.size(); index++) {
				walk(node.get(index), path + "[" + index + "]", visitor);
			}
		}
	}

	/**
	 * Applies the action to every source of the connector: beforeAll, the discovery, collect and simple jobs of every
	 * monitor, afterAll, the tools.
	 */
	public static void forEachSource(final Connector connector, final Consumer<Source> action) {
		forEach(connector.getBeforeAll(), action);
		if (connector.getMonitors() != null) {
			for (final MonitorJob job : connector.getMonitors().values()) {
				if (job instanceof StandardMonitorJob standard) {
					if (standard.getDiscovery() != null) {
						forEach(standard.getDiscovery().getSources(), action);
					}
					if (standard.getCollect() != null) {
						forEach(standard.getCollect().getSources(), action);
					}
				} else if (job instanceof SimpleMonitorJob simple && simple.getSimple() != null) {
					forEach(simple.getSimple().getSources(), action);
				}
			}
		}
		forEach(connector.getAfterAll(), action);
		if (connector.getTools() != null) {
			connector.getTools().values().forEach(tool -> forEach(tool.getSources(), action));
		}
	}

	private static void forEach(final Map<String, Source> sources, final Consumer<Source> action) {
		if (sources != null) {
			sources.values().forEach(action);
		}
	}
}
