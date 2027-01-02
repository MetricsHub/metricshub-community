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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.COLUMN_REFERENCE_PATTERN;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.EMPTY;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.MAX_THREADS_COUNT;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.SOURCE_REF_PATTERN;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.awk.AwkNames;
import org.metricshub.engine.awk.EntryVariables;
import org.metricshub.engine.awk.MappingExpression;
import org.metricshub.engine.common.helpers.EscapeType;
import org.metricshub.engine.common.helpers.ObjectPath.Entry;
import org.metricshub.engine.common.helpers.ProtocolPropertyReferenceHelper;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.common.CustomConcatMethod;
import org.metricshub.engine.connector.model.common.EntryConcatMethod;
import org.metricshub.engine.connector.model.common.ForEach;
import org.metricshub.engine.connector.model.common.IEntryConcatMethod;
import org.metricshub.engine.connector.model.monitor.task.source.CopySource;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.connector.model.monitor.task.source.JawkSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.TableJoinSource;
import org.metricshub.engine.connector.model.monitor.task.source.TableUnionSource;
import org.metricshub.engine.connector.model.monitor.task.source.TextUnionSource;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Compute;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.strategy.source.compute.ComputeProcessor;
import org.metricshub.engine.strategy.source.compute.ComputeUpdaterProcessor;
import org.metricshub.engine.strategy.utils.EntryEvaluator;
import org.metricshub.engine.strategy.utils.PslUtils;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * Prepares a copy of a source and runs it with the {@link SourceProcessor}: it replaces the attribute, protocol and
 * source references, extracts the HTTP authentication token, and runs the source for each entry of another.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
@Slf4j
public class SourceUpdaterProcessor {

	/**
	 * The optional {@code esc(TYPE)::} prefix of a reference, as on the credential macros: the value is escaped
	 * with the {@link EscapeType} of that name before it is inserted.
	 */
	private static final String ESCAPE_PREFIX = "(?:esc\\((?<esc>[a-z0-9]+)\\)::)?";

	/**
	 * {@code ${attribute::name}}: a monitor attribute on a mono-instance collect. {@code ${param::name}}: an
	 * argument of a tool invocation. Both are served by the attribute map the strategy passes down.
	 */
	private static final Pattern MONO_INSTANCE_REPLACEMENT_PATTERN = Pattern.compile(
		"\\$\\{" + ESCAPE_PREFIX + "(?:attribute|param)::(?<key>[^}]+)\\}",
		Pattern.CASE_INSENSITIVE
	);

	private static final Pattern RESOURCE_ATTRIBUTE_REFERENCE_PATTERN = Pattern.compile(
		"\\$\\{" + ESCAPE_PREFIX + "resource\\.attribute::(?<key>[^}]+)\\}",
		Pattern.CASE_INSENSITIVE
	);

	/**
	 * The AWK name of the entry in the computes of each entry of an <em>executeForEachEntryOf</em> source.
	 */
	static final String ENTRY_NAME = ForEach.DEFAULT_ENTRY_NAME;

	/**
	 * The name of the answer of an entry, next to the entry, in the object that a <code>forEach</code> gives.
	 */
	private static final String VALUE = "value";

	private static final Pattern PROTOCOL_PATTERN = Pattern.compile("\\$\\{protocol::(.*?)\\}", Pattern.CASE_INSENSITIVE);

	private SourceProcessor sourceProcessor;
	private TelemetryManager telemetryManager;
	private String connectorId;
	private Map<String, String> attributes;
	private ExtensionManager extensionManager;

	/**
	 * Resolves the references of a copy of the source, then runs it with the {@link SourceProcessor}.
	 *
	 * @param source The source of the connector, left as it is
	 * @return the result of the source
	 */
	public SourceResult process(final Source source) {
		// Very important! otherwise we will overlap in multi-host mode
		final Source copy = source.copy();

		// The expressions of a forEach source are read now, as the connector wrote them: no value that a field gets from
		// now on is evaluated, a token for instance
		final EntryTemplate template;
		try {
			template = copy.getForEach() == null ? null : EntryTemplate.of(copy);
		} catch (EntryTemplate.InvalidTemplateException e) {
			return SourceResult.failed("forEach: " + e.getMessage());
		}

		// Replace HTTP Authentication token
		if (copy instanceof HttpSource httpCopy) {
			httpCopy.setAuthenticationToken(
				extractHttpTokenFromSource(httpCopy.getKey(), httpCopy.getAuthenticationToken(), "authenticationToken")
			);
		}

		return processSource(copy, template);
	}

	/**
	 * Process the given source copy
	 *
	 * @param copy     copy of the original source
	 * @param template The expressions of a <code>forEach</code> source, null for another source
	 * @return {@link SourceResult}
	 */
	private SourceResult processSource(final Source copy, final EntryTemplate template) {
		if (copy.isExecuteForEachEntryOf()) {
			return runExecuteForEachEntryOf(copy, template);
		}

		copy.update(
			value -> replaceResourceAttributeReferences(value, telemetryManager.getHostConfiguration().getAttributes())
		);
		copy.update(value -> replaceAttributeReferences(value, attributes));

		copy.update(this::replaceProtocolPropertyReferences);

		copy.update(value -> replaceSourceReference(value, copy));

		copy.update(value -> value == null ? value : value.replace("$$", "$"));

		return sourceProcessor.process(copy);
	}

	/**
	 * Extracts the HTTP authentication token from the specified foreign source identified by <em>foreignSourceKey</em>:
	 * the whole first line of a text, without its line ending, or the first cell of a table.
	 * A <em>foreignSourceKey</em> that is not a source reference is returned as it is.
	 *
	 * @param originalSourceKey The original source key for debugging purposes.
	 * @param foreignSourceKey  The foreign source key used to extract the token.
	 * @param fieldLabel        The field label for debugging purposes.
	 * @return The extracted HTTP authentication token.
	 */
	public String extractHttpTokenFromSource(final String originalSourceKey, String foreignSourceKey, String fieldLabel) {
		// No token to replace
		if (foreignSourceKey == null) {
			return null;
		}

		// A token that is not a source reference is the token itself
		if (!SOURCE_REF_PATTERN.matcher(foreignSourceKey).find()) {
			return foreignSourceKey;
		}

		// Get the source table defining where we are going to fetch the value
		final Optional<SourceResult> maybeSourceResult = SourceResult.lookupSourceResult(
			foreignSourceKey,
			connectorId,
			telemetryManager
		);

		final String hostname = telemetryManager.getHostname();
		if (maybeSourceResult.isEmpty()) {
			log.error(
				"Hostname {} - Could not extract the foreign source table identified by {} and defined in original source {} to set the {} field.",
				hostname,
				foreignSourceKey,
				originalSourceKey,
				fieldLabel
			);
			return null;
		}

		final SourceResult sourceResult = maybeSourceResult.get();

		String value = null;
		if (sourceResult.getContentType() == ContentType.TEXT) {
			// A text: its whole first line, without its line ending (a text has LF line endings only)
			log.debug("Hostname {} - Get {} defined in source {} from raw data.", hostname, fieldLabel, foreignSourceKey);
			value = sourceResult.getText().split("\n", 2)[0];
		} else if (!sourceResult.getTable().isEmpty()) {
			// A table: the first cell
			log.debug("Hostname {} - Get {} defined in source {} from list table.", hostname, fieldLabel, foreignSourceKey);
			final List<String> firstRow = sourceResult.getTable().get(0);
			if (firstRow != null && !firstRow.isEmpty()) {
				value = firstRow.get(0);
			}
		}

		if (value == null) {
			log.error("Hostname {} - Couldn't extract the {} defined in source {}.", hostname, fieldLabel, originalSourceKey);
		}

		return value;
	}

	/**
	 * Run an execution for each entry in the {@link SourceResult} referenced by the given source copy.
	 *
	 * @param copy     Must be a copy of the source.
	 * @param template The expressions of a <code>forEach</code> source, null for an <code>executeForEachEntryOf</code>
	 * @return {@link SourceResult}
	 */
	private SourceResult runExecuteForEachEntryOf(final Source copy, final EntryTemplate template) {
		final SourceResult result = processExecuteForEachEntryOf(copy, copy.getExecuteForEachEntryOf(), template);

		if (result != null && !result.isFailed() && isEntryConcatMethodJsonArrayOrExtended(copy)) {
			result.setText(String.format("[%s]", result.getText()));
		}

		return result;
	}

	/**
	 * Whether this source copy indicates and entry concatenation method for JSON array or JSON array extended
	 *
	 * @param copy {@link Source} instance copy
	 * @return boolean value
	 */
	private boolean isEntryConcatMethodJsonArrayOrExtended(final Source copy) {
		return (EntryConcatMethod.JSON_ARRAY_EXTENDED.equals(copy.getEntryConcatMethod()) ||
			EntryConcatMethod.JSON_ARRAY.equals(copy.getEntryConcatMethod()));
	}

	/**
	 * Replace the attribute identifiers referenced in the key with the attribute
	 * values that need to be retrieved from the given attributes lookup.
	 *
	 * @param key        the input string where replacements occur
	 * @param attributes attribute map
	 * @param pattern    regex with the groups {@code key} and {@code esc}, the escape type
	 * @return String value
	 */
	private static String replaceReferencesWithPattern(
		final String key,
		final Map<String, String> attributes,
		final Pattern pattern
	) {
		if (key == null || attributes == null) {
			return key;
		}

		final Matcher matcher = pattern.matcher(key);

		final StringBuffer sb = new StringBuffer();
		while (matcher.find()) {
			final String attrKey = matcher.group("key").trim();
			String attributesValue = attributes.get(attrKey);
			final String escapeName = matcher.group("esc");
			if (attributesValue != null && escapeName != null) {
				final EscapeType escapeType = EscapeType.fromString(escapeName);
				if (escapeType == null) {
					// Left as is rather than inserted unescaped
					log.warn(
						"Unknown escape type in {}: expected one of {}.",
						matcher.group(),
						Arrays.toString(EscapeType.values())
					);
					attributesValue = null;
				} else {
					attributesValue = escapeType.escape(attributesValue);
				}
			}
			// The text before the reference, so that the inserted value can be checked against its neighbors
			matcher.appendReplacement(sb, "");
			if (attributesValue != null && formsMacro(sb, attributesValue, key, matcher.end())) {
				// The macros are expanded after the references: a value must not reveal a credential or a source
				log.warn("The value of {} would form a macro (%{...} or ${...}): not inserted.", matcher.group());
				attributesValue = null;
			}
			sb.append(attributesValue != null ? attributesValue : matcher.group());
		}
		matcher.appendTail(sb);
		return sb.toString();
	}

	/**
	 * Whether a value inserted between the text already built and the rest of the template forms a <code>%{</code> or
	 * <code>${</code>, by itself or with a neighbor: {@code %} then {@code {PASSWORD}} is {@code %{PASSWORD}}.
	 *
	 * @param before   the text built so far
	 * @param value    the value to insert
	 * @param template the template
	 * @param end      the position in the template right after the reference
	 * @return {@code true} if the value must not be inserted
	 */
	static boolean formsMacro(final StringBuffer before, final String value, final String template, final int end) {
		final String joined = (before.isEmpty() ? "" : before.substring(before.length() - 1)) +
			value +
			(end < template.length() ? template.substring(end, end + 1) : "");
		return joined.contains("%{") || joined.contains("${");
	}

	/**
	 * Replaces `${attribute::KEY}` in {@code key} using monitor attributes.
	 *
	 * @param key         input string
	 * @param attributes  monitor attributes
	 * @return resolved string, or original {@code key}
	 */
	public static String replaceAttributeReferences(final String key, final Map<String, String> attributes) {
		return replaceReferencesWithPattern(key, attributes, MONO_INSTANCE_REPLACEMENT_PATTERN);
	}

	/**
	 * Replaces `${resource.attributes::KEY}` in {@code key} using resource-level attributes.
	 *
	 * @param key                 input string
	 * @param resourceAttributes  resource attributes
	 * @return resolved string, or original {@code key}
	 */
	public static String replaceResourceAttributeReferences(
		final String key,
		final Map<String, String> resourceAttributes
	) {
		return replaceReferencesWithPattern(key, resourceAttributes, RESOURCE_ATTRIBUTE_REFERENCE_PATTERN);
	}

	/**
	 * Replace referenced source in the given source attributes
	 *
	 * @param value The value containing a source reference such as %Enclosure.Discovery.Source(1)%.
	 * @param source {@link Source} instance we wish to update with the content of the referenced source
	 * @return String value
	 */
	String replaceSourceReference(final String value, final Source source) {
		// Source shouldn't be replaced when it is an instance of TableJoinSource, TableUnionSource and ReferenceSource
		// All these sources need the reference to perform the job correctly. See SourceProcessor.
		if (value == null || isSourceWithProtectedReferences(source)) {
			return value;
		}

		return replaceSourceReferenceContent(
			value,
			telemetryManager,
			connectorId,
			source.getClass().getSimpleName(),
			source.getKey()
		);
	}

	/**
	 * Whether this source must have protected references that shouldn't be replaced by the current updater: its
	 * source references are read as sources, never interpolated in its fields.
	 *
	 * @param source {@link Source} instance
	 * @return boolean value
	 */
	public static boolean isSourceWithProtectedReferences(final Source source) {
		return (source instanceof CopySource ||
			source instanceof TableUnionSource ||
			source instanceof TextUnionSource ||
			source instanceof TableJoinSource ||
			// An awk source resolves an input that is a single source reference when the script runs, to the source as it is
			(source instanceof JawkSource jawk && JawkSource.isSourceReference(jawk.getInput())));
	}

	/**
	 * Replace source reference content in the given value
	 *
	 * @param value            The value containing source key such as ${source::monitors.cpu.discovery.sources.source1}
	 * @param telemetryManager The current {@link TelemetryManager} instance wrapping the host configuration and the host monitoring instance
	 * @param connectorId      The connector's identifier
	 * @param operationType    The type of the operation required for debug purpose. E.g. Substring, SnmpGetTableSource, ...
	 * @param operationKey     The unique key of the operation used required for debug purpose
	 * @return {@link String} value
	 */
	public static String replaceSourceReferenceContent(
		final String value,
		final TelemetryManager telemetryManager,
		final String connectorId,
		final String operationType,
		final Object operationKey
	) {
		final Matcher matcher = SOURCE_REF_PATTERN.matcher(value);

		final StringBuffer sb = new StringBuffer();

		while (matcher.find()) {
			final String sourceKey = matcher.group();
			final String sourceReferenceContent = extractSourceReferenceContent(
				telemetryManager,
				connectorId,
				operationType,
				operationKey,
				sourceKey
			);
			matcher.appendReplacement(sb, Matcher.quoteReplacement(sourceReferenceContent));
		}

		matcher.appendTail(sb);

		return sb.toString();
	}

	/**
	 * Extract the source reference content
	 *
	 * @param telemetryManager The current {@link TelemetryManager} instance wrapping the host configuration and the host monitoring instance
	 * @param connectorId      The connector defining all the operations we currently try to interpret and execute
	 * @param operationType    The type of the operation required for debug purpose. E.g. Substring, SnmpGetTableSource, ...
	 * @param operationKey     The unique key of the operation required for debug purpose
	 * @param sourceRefKey     The unique id of the source to extract
	 * @return String value
	 */
	static String extractSourceReferenceContent(
		final TelemetryManager telemetryManager,
		final String connectorId,
		final String operationType,
		final Object operationKey,
		final String sourceRefKey
	) {
		// Get the source table from the connector namespace
		final SourceResult sourceResult = telemetryManager.getHostProperties()
			.getConnectorNamespace(connectorId)
			.getSourceResults()
			.get(sourceRefKey);

		// Hostname used for the debug messages
		final String hostname = telemetryManager.getHostname();

		if (sourceResult == null) {
			log.error(
				"Hostname {} - The source table is not available. Couldn't extract {} referenced in {} ({}). The source reference will be replaced with an empty value.",
				hostname,
				sourceRefKey,
				operationType,
				operationKey
			);
			return EMPTY;
		}

		// The load-time check rejects a table or an object in an interpolation: a table here is the empty result of a source
		// that failed, or the table that a failed compute left in place
		if (sourceResult.getContentType() != ContentType.TEXT) {
			if (!sourceResult.isEmpty()) {
				log.warn(
					"Hostname {} - {} referenced in {} ({}) is not a text. The source reference will be replaced with an empty value.",
					hostname,
					sourceRefKey,
					operationType,
					operationKey
				);
			}
			return EMPTY;
		}

		log.debug("Hostname {} - Get {} referenced in {} ({}).", hostname, sourceRefKey, operationType, operationKey);

		// The text as it is, without its final line feeds, which would end up in a URL, a body or an attribute
		return AwkNames.textValue(sourceResult.getText());
	}

	/**
	 * Process the given {@link Source} for the source table entries in the source result of <em>sourceResultKey</em>
	 *
	 * @param source         The {@link Source} we wish to process
	 * @param sourceResultKey The key of the source table defining the entries
	 * @param template        The expressions of a <code>forEach</code> source, null for an
	 *                        <code>executeForEachEntryOf</code>
	 * @return {@link SourceResult} containing all the result concatenated using the
	 *         EntryConcatMethod defined in the original {@link Source}
	 */
	private SourceResult processExecuteForEachEntryOf(
		final Source source,
		final String sourceResultKey,
		final EntryTemplate template
	) {
		final Optional<SourceResult> maybeSourceResult = SourceResult.lookupSourceResult(
			sourceResultKey,
			connectorId,
			telemetryManager
		);
		final String hostname = telemetryManager.getHostname();
		if (maybeSourceResult.isEmpty()) {
			log.error(
				"Hostname {} - The SourceResult referenced in the ExecuteForEachEntryOf field cannot be found : {}.",
				hostname,
				sourceResultKey
			);
			return SourceResult.empty();
		}

		// A text for a text source or a text concatenation (JSON, custom), a list for an object source, a table otherwise
		final SourceResult result = source.getResultContentType() == ContentType.OBJECT
			? SourceResult.ofObject(new ArrayList<>())
			: SourceResult.empty(source.getResultContentType());

		final Integer sleep = source.getSleepExecuteForEachEntryOf();
		final ForEach forEach = source.getForEach();
		final List<Entry> entries;
		final EntryEvaluator evaluator;
		final MappingExpression where;
		try {
			entries = entriesOf(maybeSourceResult.get(), forEach);
			where = forEach == null || forEach.getWhere() == null ? null : MappingExpression.condition(forEach.getWhere());
			evaluator = forEach == null ? null : newEntryEvaluator(forEach, template, where);
		} catch (IllegalArgumentException e) {
			return SourceResult.failed("forEach: " + e.getMessage());
		}

		final int poolSize = computeExecuteForEachEntryOfPoolSize(source, sleep, entries.size());
		final ExecutorService pool = poolSize > 1 ? Executors.newFixedThreadPool(poolSize) : null;
		final List<EntryRun> pendingRuns = new ArrayList<>();
		final List<Future<SourceResult>> pendingResults = new ArrayList<>();
		// The pool threads do not inherit the interrupt of this thread: a queued entry checks its cancellation before its
		// request, and wakes this thread up when it ends
		final Thread coordinator = Thread.currentThread();
		final BooleanSupplier cancelled = ThreadHelper.cancellation();
		// The failure of the source, in row order: the running entries are awaited
		SourceResult failure = null;
		// Set by the entry that fails, at once, and by this thread when it leaves: the queued entries send no request. They
		// cannot rely on the interrupt of this thread alone, which awaitTermination clears while it waits for them
		final AtomicBoolean stopEntries = new AtomicBoolean();

		try {
			for (final Entry entry : entries) {
				// The job deadline expired or the job was cancelled: send no more request
				if (cancelled.getAsBoolean()) {
					log.warn(
						"Hostname {} - Thread interrupted: skipping the remaining 'execute for each entry' requests.",
						hostname
					);
					return SourceResult.empty();
				}

				final Source copy = source.copy();

				final EntryRun run;
				SourceResult entryFailure = null;
				if (forEach == null) {
					run = EntryRun.ofRow(entry);
					try {
						copy.update(run::resolve);
					} catch (NumberFormatException e) {
						log.warn("Hostname {} - The dynamic key from Source is incorrectly formatted : {}.", hostname, copy);
						continue;
					}
				} else {
					List<String> values = null;
					try {
						evaluator.next(entry);
						if (where != null && !evaluator.test(where)) {
							continue;
						}
						values = template.evaluate(evaluator);
					} catch (IllegalStateException e) {
						entryFailure = SourceResult.failed("forEach: " + e.getMessage());
					} catch (RuntimeException e) {
						// An entry that AWK cannot read: the class only, a message may quote the entry
						entryFailure = SourceResult.failed("forEach: " + e.getClass().getSimpleName());
					}
					run = new EntryRun(forEach.getEntryAs(), entry, entry.path(), template, values);
				}

				copy.update(
					value -> replaceResourceAttributeReferences(value, telemetryManager.getHostConfiguration().getAttributes())
				);
				copy.update(dataValue -> replaceAttributeReferences(dataValue, attributes));

				copy.update(value -> replaceProtocolPropertyReferences(value));

				copy.update(value -> replaceSourceReference(value, copy));

				// The values of the expressions come last: nothing in them is a reference
				if (forEach != null && entryFailure == null) {
					try {
						copy.update(run::resolve);
					} catch (IllegalStateException e) {
						entryFailure = SourceResult.failed("forEach: " + e.getMessage());
					}
				}
				if (entryFailure != null && !source.isContinueOnFailure()) {
					stopEntries.set(true);
				}
				final SourceResult notRun = entryFailure;

				if (pool != null) {
					pendingRuns.add(run);
					final FutureTask<SourceResult> pendingResult = new FutureTask<>(() -> {
						if (notRun != null) {
							return notRun;
						}
						if (cancelled.getAsBoolean() || stopEntries.get()) {
							return SourceResult.empty();
						}
						final SourceResult entryResult = runEntry(source, copy, run);
						if (entryResult.isFailed() && !source.isContinueOnFailure()) {
							stopEntries.set(true);
						}
						return entryResult;
					}) {
						@Override
						protected void done() {
							// Once the task is done, never before: the coordinator then sees it done when it wakes up
							LockSupport.unpark(coordinator);
						}
					};
					pendingResults.add(pendingResult);
					pool.execute(pendingResult);
					continue;
				}

				failure = concatEntryResult(source, result, run, notRun != null ? notRun : runEntry(source, copy, run));
				if (failure != null) {
					return failure;
				}
				if (sleep != null && sleep != 0) {
					try {
						Thread.sleep(sleep);
					} catch (InterruptedException e) {
						log.error(
							"Hostname {} - Thread interrupted during sleep between two 'execute for each entry' requests.",
							hostname
						);
						Thread.currentThread().interrupt();
					}
				}
			}

			// Concatenate the parallel results in the original row order, as the sequential run does
			for (int i = 0; i < pendingResults.size(); i++) {
				final Future<SourceResult> pendingResult = pendingResults.get(i);
				// park, unlike Future.get, never clears the interrupt that the queued entries check
				while (!cancelled.getAsBoolean() && !pendingResult.isDone()) {
					LockSupport.park(this);
				}
				if (cancelled.getAsBoolean()) {
					log.warn(
						"Hostname {} - Thread interrupted while waiting for the parallel 'execute for each entry' requests.",
						hostname
					);
					return SourceResult.empty();
				}
				// After a failed entry, the entries still running end before the source fails: the afterAll may close the
				// session they use
				if (failure == null) {
					failure = concatEntryResult(source, result, pendingRuns.get(i), pendingResult.get());
				}
			}
			if (failure != null) {
				return failure;
			}
			result.setUnanswered(
				result.isPartial() &&
					result.getObject() instanceof List<?> answers &&
					answers.stream().noneMatch(answer -> ((Map<?, ?>) answer).containsKey(VALUE))
			);
		} catch (InterruptedException e) {
			// Future.get of a completed task does not wait
			Thread.currentThread().interrupt();
			log.error(
				"Hostname {} - Thread interrupted while waiting for the parallel 'execute for each entry' requests.",
				hostname
			);
			return SourceResult.empty();
		} catch (ExecutionException e) {
			// SourceProcessor.process throws no checked exception: rethrow what the sequential run would have thrown
			if (e.getCause() instanceof Error error) {
				throw error;
			}
			throw (RuntimeException) e.getCause();
		} finally {
			if (pool != null) {
				stopEntries.set(true);
				pool.shutdownNow();
				// The interrupted entries end before the source returns, so that what they store (the cursor of a log) is
				// in the snapshot that a cancelled job rolls back
				// ponytail: 5 s bound, an entry stuck in a call that ignores interrupts may still store after it
				ThreadHelper.awaitTermination(pool, TimeUnit.SECONDS.toNanos(5));
			}
		}

		return result;
	}

	/**
	 * One entry of a source run for each entry of another.
	 *
	 * @param entryAs  The AWK name of the entry
	 * @param entry    The entry
	 * @param label    The entry in the logs and in the errors: the row of an <code>executeForEachEntryOf</code>, the
	 *                 path of the entry of a <code>forEach</code>
	 * @param template The expressions of a <code>forEach</code> source, null for an <code>executeForEachEntryOf</code>
	 * @param values   The values of these expressions for the entry
	 */
	private record EntryRun(String entryAs, Entry entry, Object label, EntryTemplate template, List<String> values) {
		private static EntryRun ofRow(final Entry entry) {
			return new EntryRun(ENTRY_NAME, entry, entry.value(), null, null);
		}

		/**
		 * The row of the table, when the entries are rows.
		 */
		@SuppressWarnings("unchecked")
		private List<String> row() {
			return (List<String>) entry.value();
		}

		/**
		 * A field of the source for this entry: its columns (<code>$1</code>) or its expressions replaced.
		 */
		private String resolve(final String field) {
			return template == null ? replaceDynamicEntry(field, row()) : template.fill(field, values);
		}

		/**
		 * A text around the result of this entry, see {@link #resolve(String)}. No extension reads it.
		 */
		private String resolveText(final String text) {
			return template == null ? replaceDynamicEntry(text, row()) : template.fillText(text, values);
		}
	}

	/**
	 * The entries that a source runs for: the rows of a table, or the entries of an object.
	 */
	private static List<Entry> entriesOf(final SourceResult driver, final ForEach forEach) {
		return forEach != null && driver.getContentType() == ContentType.OBJECT
			? EntryEvaluator.entriesOf(driver.getObject(), forEach.getEntries())
			: EntryEvaluator.entriesOf(driver.getTable());
	}

	/**
	 * The evaluator of the expressions of a <code>forEach</code> source.
	 */
	private EntryEvaluator newEntryEvaluator(
		final ForEach forEach,
		final EntryTemplate template,
		final MappingExpression where
	) {
		final List<MappingExpression> expressions = new ArrayList<>(template.getExpressions());
		if (where != null) {
			expressions.add(where);
		}
		return new EntryEvaluator(
			telemetryManager,
			connectorId,
			forEach.getEntryAs(),
			expressions,
			sourceProcessor.getNamedSources()
		);
	}

	/**
	 * Runs one entry of a source run for each entry of another, then the computes of the entry on its result, before
	 * the results are concatenated. An awk compute reads the entry as the array {@link #ENTRY_NAME}, indexed from 0 like
	 * a row of a table read by name: <code>entry[0]</code> is its first column.
	 *
	 * @param source The source, holding the computes of the entries
	 * @param copy   The copy of the source for this entry, its fields substituted with the values of the entry
	 * @param run    The entry
	 * @return the result of the entry, failed when the entry or one of its computes fails
	 */
	private SourceResult runEntry(final Source source, final Source copy, final EntryRun run) {
		final SourceResult entryResult = processEntry(copy, run);
		final List<Compute> computes = source.getEntryComputes();
		if (computes.isEmpty() || entryResult.isFailed()) {
			return entryResult;
		}

		final String hostname = telemetryManager.getHostname();
		// The key of the source in the keys of these computes: "<source> -> executeForEachEntryOf -> computes[0]"
		final String entryKey = source.getKey() +
			(source.getForEach() == null ? " -> executeForEachEntryOf" : " -> forEach");
		final ComputeProcessor computeProcessor = ComputeProcessor.builder()
			.sourceKey(entryKey)
			.sourceResult(entryResult)
			.connectorId(connectorId)
			.hostname(hostname)
			.clientsExecutor(sourceProcessor.getClientsExecutor())
			.telemetryManager(telemetryManager)
			.attributes(attributes)
			.monitorId(sourceProcessor.getMonitorId())
			.namedSources(withEntry(sourceProcessor.getNamedSources(), run.entryAs(), run.entry()))
			.build();
		final ComputeUpdaterProcessor computeUpdaterProcessor = ComputeUpdaterProcessor.builder()
			.computeProcessor(computeProcessor)
			.attributes(attributes)
			.connectorId(connectorId)
			.telemetryManager(telemetryManager)
			.build();

		for (int index = 0; index < computes.size(); index++) {
			computeProcessor.setIndex(index);
			computeUpdaterProcessor.process(computes.get(index));
			final SourceResult computed = computeProcessor.getSourceResult();
			log.debug(
				"Hostname {} - End of compute [{} -> computes[{}]] for entry {} - Connector {}: {}.",
				hostname,
				entryKey,
				index,
				run.label(),
				connectorId,
				computed.isFailed() ? "failed: " + computed.getError() : computed.getContentType()
			);
			if (computed.isFailed()) {
				return computed;
			}
		}
		return computeProcessor.getSourceResult();
	}

	/**
	 * Runs the source of one entry. The script of an awk source reads the entry by its name, as an awk compute does.
	 */
	private SourceResult processEntry(final Source copy, final EntryRun run) {
		if (run.template() == null || !(copy instanceof JawkSource)) {
			return sourceProcessor.process(copy);
		}
		try (
			SourceProcessor entryProcessor = sourceProcessor.withNamedSources(
				withEntry(sourceProcessor.getNamedSources(), run.entryAs(), run.entry())
			)
		) {
			return entryProcessor.process(copy);
		}
	}

	/**
	 * The names an awk compute of an entry reads: the sources that ran before, and the variables of the entry (see
	 * {@link EntryVariables}), which hide the sources of the same names.
	 *
	 * @param namedSources The sources that ran before the source in this run of the job, by name, or <code>null</code>
	 * @param entryAs      The name of the entry
	 * @param entry        The entry
	 * @return the names, the entry included
	 */
	static Map<String, Object> withEntry(
		final Map<String, Object> namedSources,
		final String entryAs,
		final Entry entry
	) {
		final Map<String, Object> names = namedSources == null ? new HashMap<>() : new HashMap<>(namedSources);
		names.putAll(EntryVariables.of(entryAs, entry));
		return names;
	}

	/**
	 * Compute the number of threads processing the entries of an <em>executeForEachEntryOf</em> source.
	 * The entries are processed sequentially (1) unless <em>maxParallel</em> is set, and also when
	 * <em>sleep</em> is set (throttling), the source forces serialization or the host is configured as sequential.
	 *
	 * @param source     The {@link Source} defining the executeForEachEntryOf
	 * @param sleep      The sleep in milliseconds between two entries
	 * @param entryCount The number of entries to process
	 * @return The pool size, 1 or less meaning sequential processing
	 */
	private int computeExecuteForEachEntryOfPoolSize(final Source source, final Integer sleep, final int entryCount) {
		final Integer maxParallel = source.getMaxParallelExecuteForEachEntryOf();
		if (
			maxParallel == null ||
				(sleep != null && sleep != 0) ||
				source.isForceSerialization() ||
				telemetryManager.getHostConfiguration().isSequential()
		) {
			return 1;
		}
		return Math.min(Math.min(maxParallel, MAX_THREADS_COUNT), entryCount);
	}

	/**
	 * Replace the dynamic parts of the key by the right column from the row.
	 *
	 * @param dataValue Source's member value
	 * @param row       The row used to extract the value to replace
	 * @return String value
	 */
	static String replaceDynamicEntry(final String dataValue, @NonNull final List<String> row)
		throws NumberFormatException {
		if (dataValue == null) {
			return null;
		}

		final Matcher matcher = COLUMN_REFERENCE_PATTERN.matcher(dataValue);

		final StringBuffer sb = new StringBuffer();
		while (matcher.find()) {
			String value = row.get(Integer.parseInt(matcher.group(1)) - 1);
			matcher.appendReplacement(sb, Matcher.quoteReplacement(value));
		}

		matcher.appendTail(sb);

		return sb.toString().replace("$$", "$");
	}

	/**
	 * Based on the EntryConcatMethod, concatenate the <em>sourceResultToConcat</em> in the <em>result</em> source table.
	 * A failed entry makes the source fail, unless the source continues on failure: then the entry is skipped.
	 *
	 * @param source               The source used to get the entry concat start/end
	 * @param currentResult        The current result we wish to update
	 * @param run                  The entry, whose row is concatenated by the JSON_ARRAY_EXTENDED concatenation method
	 * @param sourceResultToConcat  The current source table result
	 * @return the failure of the source when the entry failed, null otherwise
	 */
	private SourceResult concatEntryResult(
		final Source source,
		final SourceResult currentResult,
		final EntryRun run,
		final SourceResult sourceResultToConcat
	) {
		if (sourceResultToConcat.isFailed()) {
			final String error = "Entry %s: %s".formatted(run.label(), sourceResultToConcat.getError());
			if (!source.isContinueOnFailure()) {
				return SourceResult.failed(error);
			}
			log.error(
				"Hostname {} - Source {} skips a failed entry. {}",
				telemetryManager.getHostname(),
				source.getKey(),
				error
			);
			currentResult.setPartial(true);
			if (currentResult.getContentType() == ContentType.OBJECT) {
				// The entry stays, without a value: what it is about still exists
				appendObject(currentResult, run.entry(), null);
			}
			return null;
		}

		final IEntryConcatMethod iEntryConcatMethod = source.getEntryConcatMethod();

		if (iEntryConcatMethod == null || iEntryConcatMethod == EntryConcatMethod.LIST) {
			// LIST keeps the result type the source declares: an entry of the other type is converted, never dropped
			if (currentResult.getContentType() == ContentType.OBJECT) {
				appendObject(currentResult, run.entry(), sourceResultToConcat.getObject());
			} else if (currentResult.getContentType() == ContentType.TEXT) {
				final String text = sourceResultToConcat.asText();
				if (!text.isBlank()) {
					// One line feed between two entries: none after an entry that ends with one already (a file)
					joinStringValue(currentResult, text, currentResult.getText().endsWith("\n") ? EMPTY : "\n");
				}
			} else {
				final List<List<String>> rows = currentResult.getTable();
				sourceResultToConcat.asTable().stream().filter(line -> line != null && !line.isEmpty()).forEach(rows::add);
			}
			return null;
		}

		// The text concatenations read each entry as a text (a table is serialized): an empty answer is wrapped by the
		// custom method
		if (iEntryConcatMethod instanceof CustomConcatMethod customConcatMethod) {
			appendCustomEntryResult(customConcatMethod, currentResult, run, sourceResultToConcat.asText());
		} else if (iEntryConcatMethod == EntryConcatMethod.JSON_ARRAY) {
			appendJsonToArray(currentResult, sourceResultToConcat.asText());
		} else {
			appendExtendedJsonToArray(currentResult, run.row(), sourceResultToConcat);
		}
		return null;
	}

	/**
	 * Adds the answer of an entry to the list that an object source gives:
	 * <code>{"entry": ..., "parents": [ ... ], "value": ...}</code>. The entries of a table, and those at the root of the
	 * object, have no <code>parents</code>.
	 *
	 * @param currentResult The result, whose object is the list
	 * @param entry         The entry
	 * @param value         The object that the source gave for it, null when the entry failed: no <code>value</code>
	 */
	@SuppressWarnings("unchecked")
	private static void appendObject(final SourceResult currentResult, final Entry entry, final Object value) {
		final Map<String, Object> element = new LinkedHashMap<>();
		element.put("entry", entry.value());
		if (!entry.parents().isEmpty()) {
			element.put(EntryVariables.PARENTS, entry.parents());
		}
		if (value != null) {
			element.put(VALUE, value);
		}
		((List<Object>) currentResult.getObject()).add(element);
	}

	/**
	 * Append the custom entry result <em>text</em> to the given <em>currentResult</em> {@link SourceResult}.
	 *
	 * @param customConcatMethod The {@link CustomConcatMethod} instance.
	 * @param currentResult      The {@link SourceResult} to update.
	 * @param run                The entry, whose values the start and the end of the concatenation read.
	 * @param text               The text to append.
	 */
	private void appendCustomEntryResult(
		final CustomConcatMethod customConcatMethod,
		final SourceResult currentResult,
		final EntryRun run,
		final String text
	) {
		String entryConcatStart = customConcatMethod.getConcatStart() != null
			? run.resolveText(customConcatMethod.getConcatStart())
			: EMPTY;
		String entryConcatEnd = customConcatMethod.getConcatEnd() != null
			? run.resolveText(customConcatMethod.getConcatEnd())
			: EMPTY;

		currentResult.setText(currentResult.getText().concat(entryConcatStart).concat(text).concat(entryConcatEnd));
	}

	/**
	 * Build the Extended JSON then append it to the <em>currentResult</em> {@link SourceResult}.
	 *
	 * @param currentResult       The {@link SourceResult} to update
	 * @param row                 The row used to build the Extended JSON
	 * @param sourceResultToConcat The {@link SourceResult} defining the <em>text</em> to concatenate.
	 */
	private void appendExtendedJsonToArray(
		final SourceResult currentResult,
		final List<String> row,
		final SourceResult sourceResultToConcat
	) {
		final String formattedExtendedJSON = PslUtils.formatExtendedJSON(row, sourceResultToConcat);
		// This will mess the JSON Extended
		if (formattedExtendedJSON.isBlank()) {
			return;
		}

		joinStringValue(currentResult, formattedExtendedJSON, ",\n");
	}

	/**
	 * Append the given <em>json</em> node to the <em>currentResult</em> {@link SourceResult} with
	 * the intent of building a JSON Array
	 *
	 * @param currentResult The {@link SourceResult} to update
	 * @param json      The JSON node as string to append
	 */
	private void appendJsonToArray(final SourceResult currentResult, final String json) {
		// Don't mess the JSON Array
		if (json == null || json.isBlank()) {
			return;
		}

		joinStringValue(currentResult, json, ",\n");
	}

	/**
	 * Append the string value to the <em>currentResult</em> {@link SourceResult} using the passed <em>separator</em>.
	 * The separator is not appended for the first value
	 *
	 * @param currentResult The {@link SourceResult} to update
	 * @param string        String value to append
	 * @param separator     Separator of the appended values
	 */
	private void joinStringValue(final SourceResult currentResult, final String string, @NonNull String separator) {
		currentResult.setText(
			(currentResult.getText().isBlank() ? EMPTY : currentResult.getText().concat(separator)).concat(string)
		);
	}

	/**
	 * Replace the attribute identifiers referenced in the key
	 * with the protocol properties that need to be retrieved from the {@link TelemetryManager}.
	 *
	 * @param key The key where to replace the properties.
	 * @return String value
	 */
	public String replaceProtocolPropertyReferences(final String key) {
		return replaceProtocolPropertyReferences(key, telemetryManager);
	}

	/**
	 * Replaces <code>${protocol::PROPERTY}</code> references using the given telemetry manager.
	 * A reference that does not resolve (unknown property, protocol not configured for the host, value not set)
	 * is left as is.
	 *
	 * @param key              the value to update
	 * @param telemetryManager the telemetry manager holding the configurations
	 * @return String value
	 */
	public static String replaceProtocolPropertyReferences(final String key, final TelemetryManager telemetryManager) {
		if (key == null) {
			return key;
		}

		final Matcher matcher = PROTOCOL_PATTERN.matcher(key);

		final StringBuilder sb = new StringBuilder();
		while (matcher.find()) {
			final String property = ProtocolPropertyReferenceHelper.getProtocolProperty(matcher.group(1), telemetryManager);
			if (property == null) {
				log.warn("Hostname {} - {} does not resolve: left as is.", telemetryManager.getHostname(), matcher.group());
			}
			matcher.appendReplacement(sb, Matcher.quoteReplacement(property != null ? property : matcher.group()));
		}
		matcher.appendTail(sb);

		return sb.toString();
	}
}
