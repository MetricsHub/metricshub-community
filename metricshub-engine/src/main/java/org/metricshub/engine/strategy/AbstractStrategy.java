package org.metricshub.engine.strategy;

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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.CONNECTOR_STATUS_METRIC_KEY;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.LOG_COMPUTE_KEY_SUFFIX_TEMPLATE;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.MAX_CONSECUTIVE_DETECTION_FAILURES;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.SERVER_PORT_ATTRIBUTE;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.SOURCE_REF_PATTERN;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.STATE_SET_METRIC_FAILED;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.STATE_SET_METRIC_OK;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.THREAD_TIMEOUT;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import lombok.ToString;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.awk.AwkNames;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.JobInfo;
import org.metricshub.engine.common.exception.SourceFailedException;
import org.metricshub.engine.common.helpers.KnownMonitorType;
import org.metricshub.engine.common.helpers.TextTableHelper;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.identity.ConnectorIdentity;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.monitor.SimpleMonitorJob;
import org.metricshub.engine.connector.model.monitor.StandardMonitorJob;
import org.metricshub.engine.connector.model.monitor.task.AbstractMonitorTask;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Compute;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.collect.ProtocolHealthCheckStrategy;
import org.metricshub.engine.strategy.detection.ConnectorSelection;
import org.metricshub.engine.strategy.detection.ConnectorTestResult;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.source.SourceProcessor;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.source.SourceUpdaterProcessor;
import org.metricshub.engine.strategy.source.compute.ComputeProcessor;
import org.metricshub.engine.strategy.source.compute.ComputeUpdaterProcessor;
import org.metricshub.engine.strategy.surrounding.AfterAllStrategy;
import org.metricshub.engine.strategy.utils.ForceSerializationHelper;
import org.metricshub.engine.telemetry.ConnectorNamespace;
import org.metricshub.engine.telemetry.MetricFactory;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.AbstractMetric;
import org.metricshub.engine.telemetry.metric.NumberMetric;
import org.metricshub.engine.telemetry.metric.StateSetMetric;
import org.slf4j.event.Level;

/**
 * Abstract class representing a strategy for handling connectors and their sources and computes.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Slf4j
public abstract class AbstractStrategy implements IStrategy {

	public static final String HOST_CONFIGURED_METRIC_NAME = "metricshub.host.configured";
	public static final String HOST_OBSERVED_METRIC_NAME = "metricshub.host.observed";

	@NonNull
	protected TelemetryManager telemetryManager;

	@NonNull
	protected Long strategyTime;

	@NonNull
	protected ClientsExecutor clientsExecutor;

	@NonNull
	protected ExtensionManager extensionManager;

	private static final String REQUESTS_METRIC_FORMAT = "metricshub.host.requests{state=\"%s\", operation_type=\"%s\"}";
	private static final String COMPUTE = "compute";
	private static final String SOURCE = "source";

	/**
	 * Format for string value like: <em>connector_connector-id</em>
	 */
	public static final String CONNECTOR_ID_FORMAT = "%s_%s";

	/**
	 * How long after the strategy timeout an interrupted run may still start the afterAll of a connector whose
	 * beforeAll it entered, in milliseconds: the 5 s grace of a beforeAll cut short plus 1 s for its cancel, plus 0.5 s
	 * for the sources and computes that follow a login answered at the end of its grace, so that such a login is followed
	 * by its logout. The budget, from the interrupt I and {@link ContextExecutor}'s 10 s SHUTDOWN_GRACE_PERIOD_SECONDS,
	 * after which it abandons the strategy thread:
	 * <ul>
	 * <li>a beforeAll cut short ends by I+6 s, and the monitor jobs cut short get {@link #POOL_STOP_SECONDS} to stop,
	 * by I+1 s: an afterAll starts by I+6.5 s;</li>
	 * <li>that afterAll gets its 2 s grace plus 1 s for its cancel: the run ends by I+9.5 s, whether I is the strategy
	 * timeout or an earlier cancel (reload).</li>
	 * </ul>
	 * Only one afterAll of an interrupted run gets this grace, although the afterAll of several connectors may be
	 * deferred until their monitor jobs end. So the logout always reads this run's token, before the next run of the
	 * host can open another session. A login answered after its grace, or a session whose logout is skipped, leaks a
	 * session, which expires on the device.
	 */
	protected static final long CLEANUP_WINDOW_MILLIS = 6500;

	/**
	 * How long the monitor jobs of thread pools cut short may take to stop before the afterAll of their connector, in
	 * seconds, counted once per run from the first cut: the afterAll may close the session they use.
	 */
	static final long POOL_STOP_SECONDS = 1;

	/**
	 * How often a deferred thread pool checks the strategy thread and the strategy deadline, in milliseconds.
	 */
	private static final long POOL_WATCH_MILLIS = 100;

	/**
	 * Whether an afterAll of this interrupted run already used the cleanup grace, see {@link #CLEANUP_WINDOW_MILLIS}.
	 */
	@Getter(AccessLevel.NONE)
	@EqualsAndHashCode.Exclude
	@ToString.Exclude
	private final AtomicBoolean cleanupGraceUsed = new AtomicBoolean();

	/**
	 * The {@link System#nanoTime()} until which the thread pools of this run cut short may stop, 0 until the first cut,
	 * see {@link #POOL_STOP_SECONDS}.
	 */
	@Getter(AccessLevel.NONE)
	@EqualsAndHashCode.Exclude
	@ToString.Exclude
	private final AtomicLong poolStopDeadline = new AtomicLong();

	/**
	 * Execute each source in the given list of sources then for each source table apply all the attached computes.
	 * When the {@link SourceResult} is ready it is added to {@link TelemetryManager}
	 *
	 * @param sources The {@link List} of {@link Source} instances we wish to execute
	 * @param jobInfo Information about the job such as hostname, monitorType, job name and connectorName.
	 * @throws SourceFailedException when a failed source stopped the job
	 */
	protected void processSourcesAndComputes(final List<Source> sources, final JobInfo jobInfo)
		throws SourceFailedException {
		processSourcesAndComputes(sources, null, jobInfo);
	}

	/**
	 * Execute each source in the given list of sources then for each source table apply all the attached computes.
	 * When the {@link SourceResult} is ready it is added to {@link TelemetryManager}
	 *
	 * @param sources    The {@link List} of {@link Source} instances we wish to execute
	 * @param attributes Key-value pairs of the monitor's attributes used in the mono instance processing
	 * @param jobInfo    Information about the job such as hostname, monitorType, job name and connectorName.
	 * @throws SourceFailedException when a failed source stopped the job
	 */
	protected void processSourcesAndComputes(
		final List<Source> sources,
		final Map<String, String> attributes,
		final JobInfo jobInfo
	) throws SourceFailedException {
		processSourcesAndComputes(sources, attributes, jobInfo, new ArrayList<>());
	}

	/**
	 * Execute each source in the given list of sources then for each source table apply all the attached computes.
	 * When the {@link SourceResult} is ready it is added to {@link TelemetryManager}
	 *
	 * @param sources         The {@link List} of {@link Source} instances we wish to execute
	 * @param attributes      Key-value pairs of the monitor's attributes used in the mono instance processing
	 * @param jobInfo         Information about the job such as hostname, monitorType, job name and connectorName.
	 * @param cursorRollbacks The caller's list, to which the rollback of the cursors of each incremental source polled
	 *                        is added: the caller runs them when it skips the mapping, see
	 *                        {@link #skipMappingIfInterrupted(List, String, String)}
	 * @return the sources of this call that did not fail, by AWK name (see {@link AwkNames#sourceName(String)}), in
	 *         run order, a text without its final line feeds, a table as it is: an unmodifiable map
	 * @throws SourceFailedException when a failed source stopped the job (see {@link Source#isContinueOnFailure()}).
	 *                               Otherwise the job goes on to its mapping, unless it is interrupted (see
	 *                               {@link #skipMappingIfInterrupted(List, String, String)})
	 */
	protected Map<String, Object> processSourcesAndComputes(
		final List<Source> sources,
		final Map<String, String> attributes,
		final JobInfo jobInfo,
		final List<Runnable> cursorRollbacks
	) throws SourceFailedException {
		final String connectorId = jobInfo.getConnectorId();
		final String monitorType = jobInfo.getMonitorType();
		final String hostname = jobInfo.getHostname();

		// Each source and compute sees the sources recorded before it: a source is recorded after its last compute
		final Map<String, Object> recordedSources = new LinkedHashMap<>();
		final Map<String, Object> namedSources = Collections.unmodifiableMap(recordedSources);

		if (sources == null || sources.isEmpty()) {
			log.debug(
				"Hostname {} - No sources found from connector {} with monitor {}.",
				hostname,
				connectorId,
				monitorType
			);
			return namedSources;
		}

		// Loop over all the sources and accept the SourceProcessor which is going to
		// process the source
		for (int sourceIndex = 0; sourceIndex < sources.size(); sourceIndex++) {
			// The first source always starts, unless the thread is interrupted: a sheltered beforeAll that started may open
			// a session. Then a beforeAll whose caller is interrupted starts no other source
			final boolean stop = sourceIndex > 0 ? ThreadHelper.isStopping() : isInterrupted();
			if (stop && skipSources(sources.subList(sourceIndex, sources.size()), cursorRollbacks, connectorId, hostname)) {
				return namedSources;
			}

			final Source source = sources.get(sourceIndex);
			final String sourceKey = source.getKey();

			logBeginOperation(SOURCE, source, sourceKey, connectorId, hostname);

			final ConnectorNamespace connectorNamespace = telemetryManager.getHostProperties()
				.getConnectorNamespace(connectorId);
			final SourceResult previousSourceResult = connectorNamespace.getSourceResult(sourceKey);
			// The poll begins before its run state is read: a late rollback of an older poll then leaves it alone
			final boolean incremental = source.isIncremental();
			final long poll = incremental ? connectorNamespace.beginPoll(sourceKey) : 0L;
			// What the source and its computes keep from one poll to the next, its cursors included
			final Map<String, Object> runStateBefore = connectorNamespace.getRunState(sourceKey);

			// A source that reads a failed source fails as well. Otherwise, execute the source and retry it once when it
			// fails or gives nothing while it gave data before: the last attempt is the result. Never an incremental
			// source: nothing new is not an error, and a retry would lose what the first attempt read
			SourceResult sourceResult = failureOfReferences(source, connectorNamespace);
			if (sourceResult == null) {
				sourceResult = runSource(connectorId, attributes, jobInfo.getMonitorId(), source, namedSources);
				if (
					sourceResult.isEmpty() &&
						!incremental &&
						!isNullOrEmptySourceResult(previousSourceResult) &&
						waitBeforeRetry(sourceKey)
				) {
					// The retry starts again from the run state before the poll
					connectorNamespace.rollBackRunState(sourceKey, 0L, runStateBefore, connectorNamespace.getRunState(sourceKey));
					sourceResult = runSource(connectorId, attributes, jobInfo.getMonitorId(), source, namedSources);
				}
			}

			addRunStateRollback(connectorNamespace, sourceKey, poll, runStateBefore, cursorRollbacks);

			// Interrupted while it ran, the source may have been cut short (an executeForEachEntryOf stops between two
			// entries): it did not answer, whatever it returned
			if (
				skipSourcesIfInterrupted(sources.subList(sourceIndex, sources.size()), cursorRollbacks, connectorId, hostname)
			) {
				return namedSources;
			}

			// Remembered for the jobs that read this source through a reference, which then remove no monitor: the source
			// failed, skipped a failed entry, or still gives nothing after its retry while it gave data before
			final boolean failed = sourceResult.isFailed();
			if (
				failed ||
					sourceResult.isPartial() ||
					(sourceResult.isEmpty() && !isNullOrEmptySourceResult(previousSourceResult))
			) {
				connectorNamespace.getUnansweredSourceKeys().add(sourceKey);
			} else {
				connectorNamespace.getUnansweredSourceKeys().remove(sourceKey);
			}

			if (failed && !source.isContinueOnFailure()) {
				throw stopJob(sources.subList(sourceIndex, sources.size()), sourceResult, jobInfo, cursorRollbacks);
			}

			// A failure is empty: with continueOnFailure, the source goes on with the empty result of its type. Nothing new
			// from an incremental source is a quiet poll, not worth a warning
			if (sourceResult.isEmpty()) {
				log.atLevel(failed || !incremental ? Level.WARN : Level.DEBUG)
					.log(
						"Hostname {} - Source {} {} - Connector {} - Monitor {}. Continuing with an empty result.",
						hostname,
						sourceKey,
						failed ? "failed: " + sourceResult.getError() : "is empty",
						connectorId,
						monitorType
					);
				sourceResult = emptyResult(source);
			}

			// log the source table
			logSourceResult(
				SOURCE,
				source.getClass().getSimpleName(),
				sourceKey,
				connectorId,
				sourceResult,
				hostname,
				!source.isResultLoggedOnDemand() || isLogFileSourceDetails()
			);

			final List<Compute> computes = source.getComputes();

			// Add the source table and stop if no compute is found
			if (computes == null || computes.isEmpty()) {
				telemetryManager.getHostProperties()
					.getConnectorNamespace(connectorId)
					.addSourceResult(sourceKey, sourceResult);
				recordNamedSource(recordedSources, source, sourceResult, failed);
				continue;
			}

			final ComputeProcessor computeProcessor = ComputeProcessor.builder()
				.sourceKey(sourceKey)
				.sourceResult(sourceResult)
				.connectorId(connectorId)
				.hostname(hostname)
				.clientsExecutor(clientsExecutor)
				.telemetryManager(telemetryManager)
				.attributes(attributes)
				.monitorId(jobInfo.getMonitorId())
				.namedSources(namedSources)
				.build();

			final ComputeUpdaterProcessor computeUpdaterProcessor = ComputeUpdaterProcessor.builder()
				.computeProcessor(computeProcessor)
				.attributes(attributes)
				.connectorId(connectorId)
				.telemetryManager(telemetryManager)
				.build();

			// Loop over the computes to process each compute
			boolean computeFailed = false;
			for (int index = 0; index < computes.size(); index++) {
				final Compute compute = computes.get(index);
				computeProcessor.setIndex(index);

				final String computeKey = String.format(LOG_COMPUTE_KEY_SUFFIX_TEMPLATE, sourceKey, index);

				logBeginOperation(COMPUTE, compute, computeKey, connectorId, hostname);

				// process the compute. A compute that throws fails like one that leaves a failed result: the exception never
				// leaves the job, where a thread pool would drop it without a log
				try {
					computeUpdaterProcessor.process(compute);
				} catch (RuntimeException e) {
					log.error(
						"Hostname {} - Compute {} threw an exception - Connector {} - Monitor {}.",
						hostname,
						computeKey,
						connectorId,
						monitorType,
						e
					);
					computeProcessor.setSourceResult(SourceResult.failed(computeKey, e));
				}
				addRunStateRollback(connectorNamespace, sourceKey, poll, runStateBefore, cursorRollbacks);

				// Interrupted during a compute, the last one included: the table is half computed and is not stored
				if (
					skipSourcesIfInterrupted(sources.subList(sourceIndex, sources.size()), cursorRollbacks, connectorId, hostname)
				) {
					return namedSources;
				}

				// A compute that leaves a failed result fails its source, as a source that fails does: the job stops, or
				// goes on with the empty result of that compute when the source continues on failure
				final SourceResult computed = computeProcessor.getSourceResult();
				if (computed.isFailed()) {
					computeFailed = true;
					connectorNamespace.getUnansweredSourceKeys().add(sourceKey);
					if (!source.isContinueOnFailure()) {
						throw stopJob(sources.subList(sourceIndex, sources.size()), computed, jobInfo, cursorRollbacks);
					}
					log.warn(
						"Hostname {} - Compute {} failed: {} - Connector {} - Monitor {}. Continuing with an empty result.",
						hostname,
						computeKey,
						computed.getError(),
						connectorId,
						monitorType
					);
					computeProcessor.setSourceResult(
						compute.getOutputContentType() == ContentType.TEXT ? SourceResult.ofText(null) : SourceResult.empty()
					);
				}

				// log the updated source table
				logSourceResult(
					COMPUTE,
					compute.getClass().getSimpleName(),
					computeKey,
					connectorId,
					computeProcessor.getSourceResult(),
					hostname,
					true
				);
			}

			telemetryManager.getHostProperties()
				.getConnectorNamespace(connectorId)
				.addSourceResult(sourceKey, computeProcessor.getSourceResult());
			recordNamedSource(recordedSources, source, computeProcessor.getSourceResult(), failed || computeFailed);
		}
		return namedSources;
	}

	/**
	 * Adds the rollback of the run state that a source changed since the poll began, as it is now: a rollback then
	 * leaves alone the values that a later poll changed.
	 *
	 * @param connectorNamespace The namespace of the connector
	 * @param sourceKey          The source key
	 * @param poll               The number of the poll of an incremental source, 0 for another source
	 * @param before             The run state of the source before the poll
	 * @param cursorRollbacks    The rollbacks of the job
	 */
	private static void addRunStateRollback(
		final ConnectorNamespace connectorNamespace,
		final String sourceKey,
		final long poll,
		final Map<String, Object> before,
		final List<Runnable> cursorRollbacks
	) {
		final Map<String, Object> after = connectorNamespace.getRunState(sourceKey);
		if (!after.equals(before)) {
			cursorRollbacks.add(() -> connectorNamespace.rollBackRunState(sourceKey, poll, before, after));
		}
	}

	/**
	 * Records the stored result of a source among the sources of the run, unless it failed or the source has no AWK
	 * name: a text without its final line feeds, a table as it is, or as a map when the source declares key columns.
	 *
	 * @param namedSources The sources of the run, by name
	 * @param source       The source
	 * @param stored       The result stored for the source
	 * @param failed       Whether the source or one of its computes failed
	 */
	private static void recordNamedSource(
		final Map<String, Object> namedSources,
		final Source source,
		final SourceResult stored,
		final boolean failed
	) {
		final String name = AwkNames.sourceName(source.getKey());
		if (!failed && name != null) {
			namedSources.put(
				name,
				stored.getContentType() == ContentType.TABLE
					? AwkNames.tableValue(stored.getTable(), source.getKeyColumns())
					: AwkNames.textValue(stored.getText())
			);
		}
	}

	/**
	 * Stops a job at its failed source: its computes, the next sources and the mapping are skipped. The failed source
	 * and the sources it skips are stored failed for this run, so that a source of another job reading one of them fails
	 * as well, rather than reading a table of a former run. The cursors of the incremental sources polled roll back.
	 *
	 * @param remainingSources   The failed source, then the sources it skips
	 * @param failure            The failed table of the source
	 * @param jobInfo            The job
	 * @param cursorRollbacks    The rollbacks of the cursors of the incremental sources the job polled
	 * @return the exception that stops the job, with the error of the failed source
	 */
	private SourceFailedException stopJob(
		final List<Source> remainingSources,
		final SourceResult failure,
		final JobInfo jobInfo,
		final List<Runnable> cursorRollbacks
	) {
		final String failedKey = remainingSources.get(0).getKey();
		log.error(
			"Hostname {} - Source {} failed - Connector {} - Monitor {}. Skipped its computes, the sources after it and the mapping: {}",
			jobInfo.getHostname(),
			failedKey,
			jobInfo.getConnectorId(),
			jobInfo.getMonitorType(),
			failure.getError()
		);
		final ConnectorNamespace connectorNamespace = telemetryManager.getHostProperties()
			.getConnectorNamespace(jobInfo.getConnectorId());
		connectorNamespace.addSourceResult(failedKey, failure);
		for (Source skipped : remainingSources.subList(1, remainingSources.size())) {
			final SourceResult notRun = SourceResult.failed(
				"Not executed: source %s failed: %s".formatted(failedKey, failure.getError())
			);
			connectorNamespace.addSourceResult(skipped.getKey(), notRun);
			connectorNamespace.getUnansweredSourceKeys().add(skipped.getKey());
		}
		rollBackCursors(cursorRollbacks);
		return new SourceFailedException(failure.getError());
	}

	/**
	 * The failure of a source that reads a failed source: a <code>copy</code>, a <code>tableJoin</code>, a
	 * <code>tableUnion</code> or any <code>${source::...}</code> reference. A failed table fails its readers until its
	 * source answers again, in this run or a later one (a collect reading a discovery source), except the table of an
	 * afterAll, which puts back its earlier tables when it fails (see SurroundingStrategy).
	 *
	 * @param source             The source
	 * @param connectorNamespace The namespace holding the tables of the sources
	 * @return a failed source table, null when no source it reads failed
	 */
	private SourceResult failureOfReferences(final Source source, final ConnectorNamespace connectorNamespace) {
		for (final String reference : source.getReferences()) {
			final Matcher matcher = SOURCE_REF_PATTERN.matcher(reference);
			while (matcher.find()) {
				final SourceResult table = connectorNamespace.getSourceResult(matcher.group());
				if (table != null && table.isFailed()) {
					return SourceResult.failed("%s failed: %s".formatted(matcher.group(), table.getError()));
				}
			}
		}
		return null;
	}

	/**
	 * Whether the thread running this strategy is interrupted: its deadline expired or it was cancelled. Such a thread
	 * may be an abandoned one, still running while the next run of the same host fills the same telemetry, so it
	 * sends no more request and writes nothing more. A sheltered beforeAll or afterAll given up on stays cancelled, even
	 * if a library swallowed its interrupt, see {@link ThreadHelper#isCancelled()}.
	 *
	 * @return {@code true} if the current thread is interrupted or its sheltered task was given up on
	 */
	protected static boolean isInterrupted() {
		return ThreadHelper.isCancelled();
	}

	/**
	 * Whether this run is still within its timeout plus {@link #CLEANUP_WINDOW_MILLIS}, whatever the interrupt status.
	 *
	 * @param runStartTime The {@link System#nanoTime()} at which this strategy run started
	 * @return {@code true} if an interrupted run may still start an afterAll
	 */
	protected boolean isWithinCleanupWindow(final long runStartTime) {
		return (System.nanoTime() - runStartTime < TimeUnit.SECONDS.toNanos(getStrategyTimeout()) +
			TimeUnit.MILLISECONDS.toNanos(CLEANUP_WINDOW_MILLIS));
	}

	/**
	 * Runs the afterAll sources of the given connector, unless the run is interrupted and either the beforeAll of this
	 * connector opened nothing, the cleanup window is over or another afterAll of this run already used it: a session
	 * this run opened is closed, never one of the next run.
	 *
	 * @param connector    The connector
	 * @param opened       Whether the beforeAll of the connector may have opened a session
	 * @param runStartTime The {@link System#nanoTime()} at which this strategy run started
	 */
	protected void runAfterAll(final Connector connector, final boolean opened, final long runStartTime) {
		// A connector without afterAll sources closes nothing: it must not use the cleanup grace of a connector that does
		final Map<String, Source> afterAll = connector.getAfterAll();
		if (afterAll == null || afterAll.isEmpty()) {
			return;
		}
		if (isInterrupted() && !(opened && isWithinCleanupWindow(runStartTime) && !cleanupGraceUsed.getAndSet(true))) {
			log.debug(
				"Hostname {} - Thread interrupted: skipping the afterAll sources of connector {}.",
				telemetryManager.getHostname(),
				connector.getCompiledFilename()
			);
			return;
		}
		AfterAllStrategy.builder()
			.clientsExecutor(clientsExecutor)
			.strategyTime(strategyTime)
			.telemetryManager(telemetryManager)
			.connector(connector)
			.extensionManager(extensionManager)
			.build()
			.run();
	}

	/**
	 * How long a connector waits for its parallel monitor jobs before the strategy goes on with the next connector, in
	 * seconds.
	 *
	 * @return {@code THREAD_TIMEOUT}
	 */
	protected long getThreadTimeout() {
		return THREAD_TIMEOUT;
	}

	/**
	 * Interrupts the monitor jobs of a connector that outlived {@link #getThreadTimeout()} once the strategy thread (the
	 * current one) is interrupted or the strategy deadline passes, even while that thread is busy with the next
	 * connectors or abandoned. A sheltered beforeAll or afterAll clears the interrupt of the strategy thread while it
	 * runs: the strategy cuts its deferred pools itself when that shelter sees the interrupt, see
	 * {@link ThreadHelper#onInterrupt(Runnable, Runnable)}.
	 *
	 * @param pool     The thread pool of the monitor jobs, already shut down
	 * @param deadline The {@link System#nanoTime()} of the strategy deadline
	 */
	protected void watchPool(final ExecutorService pool, final long deadline) {
		final Thread strategyThread = Thread.currentThread();
		Thread.ofVirtual().start(() -> {
			try {
				while (!pool.awaitTermination(POOL_WATCH_MILLIS, TimeUnit.MILLISECONDS)) {
					if (strategyThread.isInterrupted() || System.nanoTime() - deadline >= 0) {
						cutPool(pool);
						return;
					}
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		});
	}

	/**
	 * Interrupts the monitor jobs of a thread pool (shutdownNow), and starts the {@link #POOL_STOP_SECONDS} of this run
	 * if it is the first cut.
	 *
	 * @param pool The thread pool of the monitor jobs
	 */
	protected void cutPool(final ExecutorService pool) {
		poolStopDeadline.compareAndSet(0, System.nanoTime() + TimeUnit.SECONDS.toNanos(POOL_STOP_SECONDS));
		pool.shutdownNow();
	}

	/**
	 * Waits for the monitor jobs of the connectors that outlived {@link #getThreadTimeout()}, until the deadline of the
	 * strategy, and ends each connector as soon as its own jobs are done: a connector whose jobs complete in time never
	 * waits for another one, nor loses its afterAll to it. The jobs still running at the deadline, or once the strategy
	 * thread is interrupted, are cut, and their connectors are ended once the jobs stopped (see
	 * {@link #awaitPoolStop(ExecutorService, String)}). A connector whose end throws does not prevent the end of the next
	 * ones: the first exception is thrown afterwards.
	 *
	 * @param <P>      The type of the record of a connector whose jobs outlived the thread timeout
	 * @param pending  The records, in the order the connectors were processed
	 * @param poolOf   The thread pool of the monitor jobs of a record
	 * @param end      Ends the connector of a record, told whether all its jobs completed
	 * @param deadline The {@link System#nanoTime()} of the strategy deadline
	 * @param hostname The host name
	 */
	protected <P> void joinPools(
		final List<P> pending,
		final Function<P, ExecutorService> poolOf,
		final BiConsumer<P, Boolean> end,
		final long deadline,
		final String hostname
	) {
		final List<P> running = new ArrayList<>(pending);
		final List<RuntimeException> failures = new ArrayList<>();
		while (!running.isEmpty()) {
			final Iterator<P> iterator = running.iterator();
			while (iterator.hasNext()) {
				final P next = iterator.next();
				if (poolOf.apply(next).isTerminated()) {
					iterator.remove();
					endPending(end, next, true, failures);
				}
			}
			if (running.isEmpty() || isInterrupted() || System.nanoTime() - deadline >= 0) {
				break;
			}
			try {
				poolOf.apply(running.get(0))
					.awaitTermination(
						Math.min(TimeUnit.MILLISECONDS.toNanos(POOL_WATCH_MILLIS), deadline - System.nanoTime()),
						TimeUnit.NANOSECONDS
					);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}

		if (!running.isEmpty()) {
			log.warn("Hostname {} - Thread pool did not terminate within the strategy timeout. Forcing shutdown.", hostname);
			// Cut them all at once, so that they stop together
			running.forEach(next -> cutPool(poolOf.apply(next)));
			running.forEach(next -> {
				awaitPoolStop(poolOf.apply(next), hostname);
				endPending(end, next, false, failures);
			});
		}

		if (!failures.isEmpty()) {
			final RuntimeException first = failures.get(0);
			failures.subList(1, failures.size()).forEach(first::addSuppressed);
			throw first;
		}
	}

	/**
	 * Ends the connector of the given record, and keeps the exception it throws for later.
	 *
	 * @param <P>       The type of the record
	 * @param end       Ends the connector of a record, told whether all its jobs completed
	 * @param pending   The record
	 * @param completed Whether all the jobs of the connector completed
	 * @param failures  Where to keep the exception
	 */
	private static <P> void endPending(
		final BiConsumer<P, Boolean> end,
		final P pending,
		final boolean completed,
		final List<RuntimeException> failures
	) {
		try {
			end.accept(pending, completed);
		} catch (RuntimeException e) {
			failures.add(e);
		}
	}

	/**
	 * Waits for the monitor jobs of a thread pool cut short (see {@link #cutPool(ExecutorService)}) to stop, within
	 * {@link #POOL_STOP_SECONDS} for the whole run, so that the afterAll of their connector does not close the session they still use. A job that
	 * ignores its interrupt longer is left to end on its own, and the afterAll runs anyway: a session left open would
	 * leak. A request it sent on a thread of its own (see ThreadHelper#executeInterruptibly) ends with its protocol
	 * timeout.
	 *
	 * @param pool     The thread pool of the monitor jobs, cut short
	 * @param hostname The host name
	 */
	protected void awaitPoolStop(final ExecutorService pool, final String hostname) {
		poolStopDeadline.compareAndSet(0, System.nanoTime() + TimeUnit.SECONDS.toNanos(POOL_STOP_SECONDS));
		if (!ThreadHelper.awaitTermination(pool, poolStopDeadline.get() - System.nanoTime())) {
			log.warn(
				"Hostname {} - Monitor jobs cut short still running after {} second: the afterAll of their connector runs anyway.",
				hostname,
				POOL_STOP_SECONDS
			);
		}
	}

	/**
	 * Whether the thread of the job is interrupted (its deadline expired or it was cancelled), in which case the given
	 * sources are skipped. An interrupted thread may be an abandoned one, still running while the next run of the same
	 * host fills the same {@link ConnectorNamespace}: it writes nothing there, and its caller skips the mapping too, so
	 * that it never reads the tables it did not refresh. The cursors its incremental sources moved are rolled back, as
	 * their entries are not mapped.
	 *
	 * @param remainingSources The sources of the job not executed yet
	 * @param cursorRollbacks  The rollbacks of the cursors of the incremental sources the job polled
	 * @param connectorId      The connector identifier
	 * @param hostname         The host name
	 * @return {@code true} if the thread is interrupted and the remaining sources were skipped
	 */
	private static boolean skipSourcesIfInterrupted(
		final List<Source> remainingSources,
		final List<Runnable> cursorRollbacks,
		final String connectorId,
		final String hostname
	) {
		return isInterrupted() && skipSources(remainingSources, cursorRollbacks, connectorId, hostname);
	}

	/**
	 * Skips the given sources of a job cut short, and rolls back the cursors its incremental sources moved, see
	 * {@link #skipSourcesIfInterrupted(List, List, String, String)}.
	 *
	 * @param remainingSources The sources of the job not executed yet
	 * @param cursorRollbacks  The rollbacks of the cursors of the incremental sources the job polled
	 * @param connectorId      The connector identifier
	 * @param hostname         The host name
	 * @return {@code true}
	 */
	private static boolean skipSources(
		final List<Source> remainingSources,
		final List<Runnable> cursorRollbacks,
		final String connectorId,
		final String hostname
	) {
		rollBackCursors(cursorRollbacks);

		log.warn(
			"Hostname {} - The job was interrupted. Connector {} - Skipped sources: {}.",
			hostname,
			connectorId,
			remainingSources.stream().map(Source::getKey).toList()
		);
		return true;
	}

	/**
	 * The only check of the interrupt between the sources of a job and its mapping, made by the caller right before the
	 * mapping: an interrupted job is not mapped and the cursors its incremental sources moved are rolled back, in the
	 * same decision. A mapping that passed this check runs to its end, on the thread of the job, and the cursors stay.
	 *
	 * @param cursorRollbacks The rollbacks of the cursors of the incremental sources the job polled, filled by
	 *                        {@link #processSourcesAndComputes(List, Map, JobInfo, List)}
	 * @param connectorId     The connector identifier
	 * @param hostname        The host name
	 * @return {@code true} if the thread is interrupted and the mapping must be skipped
	 */
	protected static boolean skipMappingIfInterrupted(
		final List<Runnable> cursorRollbacks,
		final String connectorId,
		final String hostname
	) {
		if (!isInterrupted()) {
			return false;
		}

		rollBackCursors(cursorRollbacks);

		log.warn("Hostname {} - The job was interrupted. Connector {} - Skipped mapping.", hostname, connectorId);
		return true;
	}

	/**
	 * Run then clear the given cursor rollbacks of a job that is not mapped: the next poll of its incremental sources
	 * must return their entries again. Only a cursor still where this poll left it is moved back, and a second call
	 * does nothing.
	 *
	 * @param cursorRollbacks The rollbacks of the cursors of the incremental sources the job polled
	 */
	protected static void rollBackCursors(final List<Runnable> cursorRollbacks) {
		cursorRollbacks.forEach(Runnable::run);
		cursorRollbacks.clear();
	}

	/**
	 * The fresh empty result of a source, typed by its static type: what a source that failed with
	 * <code>continueOnFailure</code> gives, an empty text for a text source, so that an awk still runs its BEGIN and END
	 * blocks, else an empty table. A <code>copy</code> has the type of the chain it copies, set when the connector loads.
	 *
	 * @param source The source
	 * @return a new empty text or empty table
	 */
	static SourceResult emptyResult(final Source source) {
		return source.getResultContentType() == ContentType.TEXT ? SourceResult.ofText(null) : SourceResult.empty();
	}

	/**
	 * Whether the given source table is empty or not
	 *
	 * @param sourceResult The result produced after executing a source
	 * @return boolean value
	 */
	private boolean isNullOrEmptySourceResult(final SourceResult sourceResult) {
		return sourceResult == null || sourceResult.isEmpty();
	}

	/**
	 * Execute the given source. If the source is marked as serializable
	 * (ForceSerialization) The execution will be performed through
	 * <code>forceSerialization(...)</code> method.
	 *
	 * @param connectorId         The connector compiled filename (identifier) we currently process
	 * @param attributes          Key-value pairs of the monitor's attributes used
	 *                            in the mono instance processing
	 * @param monitorId           The id of the monitor when the job runs once per monitor, null otherwise
	 * @param source              The source we want to run
	 * @param namedSources         The sources that ran before this source in this run of the job, by name
	 * @return new {@link SourceResult} instance, a failed one when the source processor gave nothing
	 */
	private SourceResult runSource(
		final String connectorId,
		final Map<String, String> attributes,
		final String monitorId,
		final Source source,
		final Map<String, Object> namedSources
	) {
		// The processor is closed once the source and all its entries ran
		try (
			SourceProcessor sourceProcessor = SourceProcessor.builder()
				.connectorId(connectorId)
				.clientsExecutor(clientsExecutor)
				.telemetryManager(telemetryManager)
				.extensionManager(extensionManager)
				.attributes(attributes)
				.monitorId(monitorId)
				.strategyTime(strategyTime)
				.namedSources(namedSources)
				.build()
		) {
			final Supplier<SourceResult> executable = () -> {
				beginPollTime(connectorId, source);
				return SourceUpdaterProcessor.builder()
					.connectorId(connectorId)
					.sourceProcessor(sourceProcessor)
					.telemetryManager(telemetryManager)
					.attributes(attributes)
					.extensionManager(extensionManager)
					.build()
					.process(source);
			};

			// Process the source to get a source table
			final SourceResult result = source.isForceSerialization()
				? ForceSerializationHelper.forceSerialization(
					executable,
					telemetryManager,
					connectorId,
					source,
					SOURCE,
					SourceResult.failed(
						"Not executed: the force serialization lock is not available or an earlier request still runs on the device."
					)
				)
				: executable.get();
			return result != null ? result : SourceResult.failed("The source processor gave no result.");
		}
	}

	/**
	 * Begins the poll time of an incremental source as it runs. Its run state was read before, so that a rollback
	 * restores it too, and only a source that runs polls: one skipped (a failed reference, the force serialization lock
	 * not available) did not, and its first poll still starts at the end of the files. It counts even when the source
	 * reads nothing (an executeForEachEntryOf without entry): a file found later was created after it, and is read from
	 * its start. The source processor reads the same time: the one of this strategy when it runs outside
	 * TelemetryManager.run (a connector tool).
	 *
	 * @param connectorId The identifier of the connector
	 * @param source      The source that runs
	 */
	private void beginPollTime(final String connectorId, final Source source) {
		final Long pollTime = telemetryManager.getStrategyTime() != null
			? telemetryManager.getStrategyTime()
			: strategyTime;
		if (source.isIncremental() && pollTime != null) {
			telemetryManager.getHostProperties().getConnectorNamespace(connectorId).beginPollAt(source.getKey(), pollTime);
		}
	}

	/**
	 * Waits the retry delay of the host before a source is run again: it gave data before, and now fails or gives
	 * nothing.
	 *
	 * @param sourceKey The key of the source
	 * @return {@code false} if the job was interrupted or cancelled: the source is not run again
	 */
	private boolean waitBeforeRetry(final String sourceKey) {
		final long retryDelay = telemetryManager.getHostConfiguration().getRetryDelay();
		log.info(
			"Hostname {} - Source {} gave nothing while it gave data before: retried in {} second(s).",
			telemetryManager.getHostname(),
			sourceKey,
			retryDelay
		);
		if (retryDelay > 0) {
			try {
				TimeUnit.SECONDS.sleep(retryDelay);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		return !ThreadHelper.isCancelled();
	}

	/**
	 * Log a begin entry for the given source
	 *
	 * @param <T>
	 *
	 * @param operationTag  the tag of the operation. E.g. source or compute
	 * @param execution     the source or the compute we want to log
	 * @param executionKey  the source or the compute unique key
	 * @param connectorId   the connector identifier
	 * @param hostname      the hostname
	 */
	private static <T> void logBeginOperation(
		final String operationTag,
		final T execution,
		final String executionKey,
		final String connectorId,
		final String hostname
	) {
		if (!log.isInfoEnabled()) {
			return;
		}

		log.info(
			"Hostname {} - Begin {} [{} {}] for connector [{}]:\n{}\n",
			hostname,
			operationTag,
			execution.getClass().getSimpleName(),
			executionKey,
			connectorId,
			execution.toString()
		);
	}

	private boolean isLogFileSourceDetails() {
		final HostConfiguration hostConfiguration = telemetryManager.getHostConfiguration();
		return hostConfiguration != null && hostConfiguration.isLogFileSourceDetails();
	}

	/**
	 * Log the {@link SourceResult}.
	 *
	 * @param operationTag         the tag of the operation. E.g. source or compute
	 * @param executionClassName   the source or the compute class name we want to log
	 * @param executionKey         the key of the source or the compute we want to log
	 * @param connectorId          the compiled file name of the connector (identifier)
	 * @param sourceResult         the source's result we wish to log
	 * @param hostname             the hostname of the source we wish to log
	 * @param details              whether to log the text or the table of the result, or only the header
	 */
	static void logSourceResult(
		final String operationTag,
		final String executionClassName,
		final String executionKey,
		final String connectorId,
		final SourceResult sourceResult,
		final String hostname,
		final boolean details
	) {
		if (log.isInfoEnabled()) {
			log.info(
				"{}",
				formatSourceResult(operationTag, executionClassName, executionKey, connectorId, sourceResult, hostname, details)
			);
		}
	}

	/**
	 * Formats the log line of a {@link SourceResult}: a header, followed by the text or the table of the result.
	 *
	 * @param operationTag       the tag of the operation. E.g. source or compute
	 * @param executionClassName the source or the compute class name
	 * @param executionKey       the key of the source or the compute
	 * @param connectorId        the identifier of the connector
	 * @param sourceResult       the result
	 * @param hostname           the hostname
	 * @param details            whether to add the text or the table of the result after the header
	 * @return the log line
	 */
	static String formatSourceResult(
		final String operationTag,
		final String executionClassName,
		final String executionKey,
		final String connectorId,
		final SourceResult sourceResult,
		final String hostname,
		final boolean details
	) {
		final String header = String.format(
			"Hostname %s - End of %s [%s %s] for connector [%s].\n",
			hostname,
			operationTag,
			executionClassName,
			executionKey,
			connectorId
		);
		if (!details) {
			return header;
		}
		if (sourceResult.getContentType() == ContentType.TEXT) {
			return header + "Raw result:\n" + sourceResult.getText() + "\n";
		}
		final List<List<String>> table = sourceResult.getTable();
		return header + "Table result:\n" + (table.isEmpty() ? "<empty>" : TextTableHelper.generateTextTable(table)) + "\n";
	}

	@Override
	public long getStrategyTimeout() {
		return telemetryManager.getHostConfiguration().getStrategyTimeout();
	}

	/**
	 * Determines if the given strategy job name matches any monitor job in the connector.
	 * Matching is case-insensitive and based on the job type and its components.
	 * Supported strategy job names:
	 * - "discovery": Matches a {@link StandardMonitorJob} with a non-null discovery component.
	 * - "collect": Matches a {@link StandardMonitorJob} with a non-null collect component.
	 * - "simple": Matches a {@link SimpleMonitorJob} with a non-null simple component.
	 *
	 * @param currentConnector the connector containing monitor jobs
	 * @param strategyJobName  the strategy job name to check (case-insensitive)
	 * @return {@code true} if a monitor job matches the strategy, {@code false} otherwise
	 */
	protected boolean hasExpectedJobTypes(final Connector currentConnector, final String strategyJobName) {
		if (currentConnector == null || currentConnector.getMonitors() == null) {
			return false;
		}

		return currentConnector.getMonitors().values().stream().anyMatch(monitorJob -> {
			switch (strategyJobName.toLowerCase()) {
				case "discovery":
					return monitorJob instanceof StandardMonitorJob standardJob && standardJob.getDiscovery() != null;
				case "collect":
					return monitorJob instanceof StandardMonitorJob standardJob && standardJob.getCollect() != null;
				case "simple":
					return monitorJob instanceof SimpleMonitorJob simpleJob && simpleJob.getSimple() != null;
				default:
					throw new IllegalArgumentException("Unknown strategy job name: " + strategyJobName);
			}
		});
	}

	/**
	 * Collects the authentication verdict of a connector whose criteria verify the credentials, as
	 * <code>metricshub.host.up{protocol, check="authentication", connector_id}</code>, the protocol being the one that
	 * the extension which processed the criterion gave the verdict: 1 when they are accepted, 0 when they are refused. When the criteria that ran verify the credentials but gave no verdict this
	 * time (no answer, an earlier criterion failed), the verdict of a previous run is removed, so that it is not read as
	 * the current one. Criteria that do not verify them (health checks without the flag) leave it as it is: the verdict
	 * of the detection is then exported at each collect, up to the next detection.
	 *
	 * @param connectorTestResult The criteria results of the connector
	 * @param criteria            The criteria that ran
	 */
	protected void collectAuthenticationVerdict(
		final ConnectorTestResult connectorTestResult,
		final List<Criterion> criteria
	) {
		final Monitor endpointHostMonitor = telemetryManager.getEndpointHostMonitor();
		if (
			endpointHostMonitor == null || criteria == null || criteria.stream().noneMatch(Criterion::isAuthenticationCheck)
		) {
			return;
		}
		final String connectorId = connectorTestResult.getConnector().getCompiledFilename();
		// The verdict is named after the protocol of the criterion that gave it: a verdict of another protocol, from a
		// previous run, is removed, the connector keeping a single verdict
		final Optional<CriterionTestResult> authenticationResult = connectorTestResult.getAuthenticationResult()
			.filter(result -> result.getAuthenticationProtocol() != null);
		final String verdictKey = authenticationResult.map(
			result -> authenticationVerdictKey(result.getAuthenticationProtocol(), connectorId)
		).orElse(null);
		removeAuthenticationVerdicts(endpointHostMonitor, connectorId, verdictKey);
		authenticationResult.ifPresent(result -> {
			final NumberMetric verdict = new MetricFactory(
				telemetryManager.getHostname(),
				telemetryManager.getConnectorStore()
			).collectNumberMetric(
				endpointHostMonitor,
				verdictKey,
				result.getAuthentication() ? ProtocolHealthCheckStrategy.UP : ProtocolHealthCheckStrategy.DOWN,
				telemetryManager.getStrategyTime()
			);
			// None for a command run on the collector: the configurations of local commands have no port
			setServerPort(verdict, protocolPort(result.getAuthenticationProtocol()));
			// No collect gives this verdict again: it is exported at each of them, up to the next detection
			verdict.setResetMetricTime(isVerifiedAtDetectionOnly(connectorTestResult.getConnector().getConnectorIdentity()));
		});
	}

	/**
	 * @param connectorIdentity The identity of a connector whose criteria verify the credentials
	 * @return whether its collects run health checks that do not verify them, instead of its detection criteria: a login
	 *         that opens a session on the device is sent at each detection, not at each collect
	 */
	private static boolean isVerifiedAtDetectionOnly(final ConnectorIdentity connectorIdentity) {
		final List<Criterion> healthChecks = connectorIdentity.getHealthChecks();
		return healthChecks != null &&
			!healthChecks.isEmpty() &&
			healthChecks.stream().noneMatch(Criterion::isAuthenticationCheck);
	}

	/**
	 * @param protocol A protocol, as {@code metricshub.host.up} names it
	 * @return the port of the configuration of this protocol on the host, {@code null} when it has none
	 */
	protected Integer protocolPort(final String protocol) {
		return telemetryManager.getHostConfiguration()
			.getConfigurations()
			.values()
			.stream()
			.filter(configuration -> configuration.isCorrespondingProtocol(protocol))
			.map(IConfiguration::getPort)
			.filter(Objects::nonNull)
			.findFirst()
			.orElse(null);
	}

	/**
	 * The port of a connector: the port of the configurations of the extensions that run its sources, as
	 * {@link ExtensionManager#findSourceExtension} selects them (WMI before WinRM on a remote Windows host), when they
	 * have exactly one. The OS command extension runs the commands and reads the files of localhost, and the commands
	 * with {@code executeLocally}, on the collector itself, through no port. The other extensions use their port, on
	 * localhost too (WinRM with a username runs the commands of localhost).
	 *
	 * @param connectorId The compiled file name of the connector
	 * @return the port, {@code null} when the connector uses no port, or several
	 */
	Integer connectorPort(final String connectorId) {
		final ConnectorStore connectorStore = telemetryManager.getConnectorStore();
		final Connector connector = connectorStore == null ? null : connectorStore.getStore().get(connectorId);
		if (connector == null) {
			return null;
		}
		final boolean localhost = telemetryManager.getHostProperties().isLocalhost();
		final Collection<IConfiguration> configurations = telemetryManager.getHostConfiguration()
			.getConfigurations()
			.values();
		final List<Integer> ports = sources(connector).map(
			source -> extensionManager.findSourceExtension(source, telemetryManager)
				.filter(extension -> !runsLocally(source, extension, localhost))
				.orElse(null)
		)
			.filter(Objects::nonNull)
			.distinct()
			.flatMap(extension -> configurations.stream().filter(extension::isValidConfiguration))
			.map(IConfiguration::getPort)
			.filter(Objects::nonNull)
			.distinct()
			.toList();
		return ports.size() == 1 ? ports.get(0) : null;
	}

	/**
	 * @param connector A connector
	 * @return the sources of its monitor jobs, of its beforeAll and of its afterAll
	 */
	private static Stream<Source> sources(final Connector connector) {
		final Stream<Map<String, Source>> jobSources = connector.getMonitors()
			.values()
			.stream()
			.flatMap(job -> switch (job) {
				case StandardMonitorJob standard -> Stream.of(standard.getDiscovery(), standard.getCollect());
				case SimpleMonitorJob simple -> Stream.of(simple.getSimple());
				default -> Stream.<AbstractMonitorTask>empty();
			})
			.filter(Objects::nonNull)
			.map(AbstractMonitorTask::getSources);
		return Stream.concat(jobSources, Stream.of(connector.getBeforeAll(), connector.getAfterAll()))
			.filter(Objects::nonNull)
			.flatMap(sources -> sources.values().stream());
	}

	/**
	 * @param source    A source
	 * @param extension The extension that runs it
	 * @param localhost Whether the host is the collector itself
	 * @return whether the OS command extension runs it on the collector: on localhost, or a command with
	 *         {@code executeLocally}, an option that the Windows extensions ignore
	 */
	private static boolean runsLocally(final Source source, final IProtocolExtension extension, final boolean localhost) {
		return (extension.isSupportedConfigurationType("oscommand") &&
			(localhost ||
				source instanceof CommandLineSource commandLine && Boolean.TRUE.equals(commandLine.getExecuteLocally())));
	}

	/**
	 * Sets the {@code server.port} attribute of a metric, or removes it when there is no port.
	 *
	 * @param metric The metric, {@code null} when it was not collected
	 * @param port   The port
	 */
	protected static void setServerPort(final AbstractMetric metric, final Integer port) {
		if (metric == null) {
			return;
		}
		if (port == null) {
			metric.getAttributes().remove(SERVER_PORT_ATTRIBUTE);
		} else {
			metric.getAttributes().put(SERVER_PORT_ATTRIBUTE, port.toString());
		}
	}

	/**
	 * Removes the authentication verdict of a connector, so that the verdict of a previous run is not read as the
	 * current one.
	 *
	 * @param connectorId The compiled file name of the connector
	 */
	protected void removeAuthenticationVerdict(final String connectorId) {
		final Monitor endpointHostMonitor = telemetryManager.getEndpointHostMonitor();
		if (endpointHostMonitor != null) {
			removeAuthenticationVerdicts(endpointHostMonitor, connectorId, null);
		}
	}

	/**
	 * Removes the authentication verdicts of a connector whatever their protocol, the one of the criterion that gave
	 * them, which the caller may not know.
	 *
	 * @param endpointHostMonitor The monitor of the host
	 * @param connectorId         The compiled file name of the connector
	 * @param keptKey             The name of the verdict to keep, {@code null} to remove them all
	 */
	private static void removeAuthenticationVerdicts(
		final Monitor endpointHostMonitor,
		final String connectorId,
		final String keptKey
	) {
		// The name of a verdict of this connector, split around its protocol
		final String[] parts = authenticationVerdictKey("", connectorId).split("\"\"", 2);
		endpointHostMonitor.getMetrics()
			.keySet()
			.removeIf(key -> key.startsWith(parts[0]) && key.endsWith(parts[1]) && !key.equals(keptKey));
	}

	/**
	 * @param protocol    The protocol of the criterion that verifies the credentials
	 * @param connectorId The compiled file name of the connector
	 * @return the name of its authentication verdict
	 */
	private static String authenticationVerdictKey(final String protocol, final String connectorId) {
		return ProtocolHealthCheckStrategy.CONNECTOR_UP_METRIC_FORMAT.formatted(
			protocol,
			ProtocolHealthCheckStrategy.AUTHENTICATION,
			connectorId
		);
	}

	/**
	 * Validates the connector's detection criteria.
	 * Uses health checks when they are defined, otherwise falls back to detection criteria.
	 *
	 * Uses a consecutive failure threshold to avoid stopping a connector's job
	 * due to a single transient failure (e.g. SNMP timeout). The connector is only
	 * considered to no longer match the host after {@code MAX_CONSECUTIVE_DETECTION_FAILURES}
	 * consecutive failures. The counter is reset on each successful validation.
	 *
	 * @param currentConnector	Connector instance
	 * @param hostname			Hostname
	 * @param jobName 			The strategy job name
	 * @return					boolean representing the success of the tests
	 */
	protected boolean validateConnectorDetectionCriteria(
		final Connector currentConnector,
		final String hostname,
		final String jobName
	) {
		final ConnectorIdentity connectorIdentity = currentConnector.getConnectorIdentity();
		final String connectorId = currentConnector.getCompiledFilename();
		final List<Criterion> healthChecks = connectorIdentity.getHealthChecks();
		final boolean useHealthChecks = healthChecks != null && !healthChecks.isEmpty();
		final String validationType = useHealthChecks ? "Health checks" : "Detection criteria";

		if (!useHealthChecks && connectorIdentity.getDetection() == null) {
			return true;
		}
		// Track the connector validation criteria execution start time
		final long jobStartTime = System.currentTimeMillis();

		final ConnectorSelection connectorSelection = new ConnectorSelection(
			telemetryManager,
			clientsExecutor,
			Collections.emptySet(),
			extensionManager,
			true
		);
		final ConnectorTestResult connectorTestResult = useHealthChecks
			? connectorSelection.runConnectorHealthCheckCriteria(currentConnector, hostname)
			: connectorSelection.runConnectorDetectionCriteria(currentConnector, hostname);

		// Track the connector validation criteria execution end time
		final long jobEndTime = System.currentTimeMillis();

		// Set the job duration metric of the connector monitor in the host monitor
		setJobDurationMetric(
			jobName,
			KnownMonitorType.CONNECTOR.getKey(),
			currentConnector.getCompiledFilename(),
			jobStartTime,
			jobEndTime
		);

		// A validation cut short by an interrupt (job timeout, reload) proves nothing: the connector status and its
		// failure counter are left as they are, and the job, whose sources are skipped, carries on
		if (Thread.currentThread().isInterrupted()) {
			log.warn(
				"Hostname {} - {} validation of connector {} interrupted. The connector status is left unchanged.",
				hostname,
				validationType,
				connectorId
			);
			return true;
		}

		collectAuthenticationVerdict(
			connectorTestResult,
			useHealthChecks ? healthChecks : connectorIdentity.getDetection().getCriteria()
		);

		final Monitor monitor = telemetryManager.findMonitorByTypeAndId(
			KnownMonitorType.CONNECTOR.getKey(),
			String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), connectorId)
		);

		// Add statusInformation to legacyTextParameters attribute of the connector monitor
		final String statusInformation = buildStatusInformation(hostname, connectorTestResult);
		monitor.addLegacyParameters(Map.of("StatusInformation", statusInformation));

		final boolean validationSuccess = connectorTestResult.isSuccess();

		// Get the connector's namespace to track consecutive validation failures
		final ConnectorNamespace connectorNamespace = telemetryManager.getHostProperties()
			.getConnectorNamespace(connectorId);

		if (validationSuccess) {
			// Validation passed: reset the consecutive failure counter
			connectorNamespace.resetDetectionFailures();
			collectConnectorStatus(true, connectorId, monitor);
			return true;
		}

		// Validation failed: increment the counter and check against the threshold
		final int failureCount = connectorNamespace.incrementDetectionFailures();

		if (failureCount < MAX_CONSECUTIVE_DETECTION_FAILURES) {
			// Transient failure: log a warning but do NOT stop the connector's job
			log.warn(
				"Hostname {} - {} re-validation failed for connector {} (failure {}/{}). " +
					"Treating as transient; the connector's {} job will continue.",
				hostname,
				validationType,
				connectorId,
				failureCount,
				MAX_CONSECUTIVE_DETECTION_FAILURES,
				jobName
			);
			// Report the status as FAILED while we tolerate the transient failure and keep the job running
			collectConnectorStatus(false, connectorId, monitor);
			return true;
		}

		// Threshold exceeded: this is a persistent failure
		log.error(
			"Hostname {} - {} re-validation failed {} consecutive times for connector {}. " +
				"The connector no longer matches the host. Stopping the connector's {} job.",
			hostname,
			validationType,
			failureCount,
			connectorId,
			jobName
		);
		collectConnectorStatus(false, connectorId, monitor);
		return false;
	}

	/**
	 * Builds the status information for the connector
	 * @param hostname   Hostname of the resource being monitored
	 * @param testResult Test result of the connector
	 * @return String representing the status information
	 */
	protected String buildStatusInformation(final String hostname, final ConnectorTestResult testResult) {
		final StringBuilder value = new StringBuilder();
		final String builtTestResult = testResult.getCriterionTestResults()
			.stream()
			.filter(
				criterionTestResult -> !(criterionTestResult.getResult() == null && criterionTestResult.getMessage() == null)
			)
			.map(CriterionTestResult::displayCriterionMessage)
			.collect(Collectors.joining("\n"));
		value.append(builtTestResult)
			.append("Conclusion:\n")
			.append(String.format("Test on %s %s", hostname, testResult.isSuccess() ? "SUCCEEDED" : "FAILED"));
		return value.toString();
	}

	/**
	 * Collects the connector status and sets the metric
	 *
	 * @param isSuccessCriteria Whether the connector's criteria are successfully executed or not
	 * @param connectorId       Connector ID
	 * @param monitor           Monitor instance
	 */
	protected void collectConnectorStatus(
		final boolean isSuccessCriteria,
		final String connectorId,
		final Monitor monitor
	) {
		// Initialize the metric factory to collect metrics
		final MetricFactory metricFactory = new MetricFactory(
			telemetryManager.getHostname(),
			telemetryManager.getConnectorStore()
		);

		// Get the connector's namespace containing related settings
		final ConnectorNamespace connectorNamespace = telemetryManager.getHostProperties()
			.getConnectorNamespace(connectorId);

		// Collect the metric
		final StateSetMetric statusMetric = metricFactory.collectStateSetMetric(
			monitor,
			CONNECTOR_STATUS_METRIC_KEY,
			isSuccessCriteria ? STATE_SET_METRIC_OK : STATE_SET_METRIC_FAILED,
			new String[] { STATE_SET_METRIC_OK, STATE_SET_METRIC_FAILED },
			strategyTime
		);
		setServerPort(statusMetric, connectorPort(connectorId));

		// Set isStatusOk to true in ConnectorNamespace
		connectorNamespace.setStatusOk(isSuccessCriteria);
	}

	/**
	 * Return true if the monitor type is to be filtered and not processed.
	 * @param monitorType The monitor type to check.
	 * @return boolean value.
	 */
	public boolean isMonitorFiltered(final String monitorType) {
		final HostConfiguration hostConfiguration = telemetryManager.getHostConfiguration();
		final Set<String> includedMonitors = hostConfiguration.getIncludedMonitors();
		final Set<String> excludedMonitors = hostConfiguration.getExcludedMonitors();
		return ((includedMonitors != null && !includedMonitors.contains(monitorType)) ||
			(excludedMonitors != null && excludedMonitors.contains(monitorType)));
	}

	/**
	 * Sets the job duration metric in the host monitor with a monitor type.
	 *
	 * @param jobName      the name of the job
	 * @param monitorType  the monitor type in the job
	 * @param connectorId  the ID of the connector
	 * @param jobStartTime the start time of the job in milliseconds
	 * @param jobEndTime   the end time of the job in milliseconds
	 */
	protected void setJobDurationMetric(
		final String jobName,
		final String monitorType,
		final String connectorId,
		final long jobStartTime,
		final long jobEndTime
	) {
		setJobDurationMetric(
			() -> generateJobDurationMetricKey(jobName, monitorType, connectorId),
			jobStartTime,
			jobEndTime
		);
	}

	/**
	 * Sets the job duration metric in the host monitor without a monitor type.
	 *
	 * @param jobName      the name of the job
	 * @param connectorId  the ID of the connector
	 * @param jobStartTime the start time of the job in milliseconds
	 * @param jobEndTime   the end time of the job in milliseconds
	 */
	protected void setJobDurationMetric(
		final String jobName,
		final String connectorId,
		final long jobStartTime,
		final long jobEndTime
	) {
		setJobDurationMetric(() -> generateJobDurationMetricKey(jobName, connectorId), jobStartTime, jobEndTime);
	}

	/**
	 * Sets the job duration metric in the host monitor with a monitor type.
	 *
	 * @param metricKeySupplier the supplier of the metric key
	 * @param startTime the start time of the job in milliseconds
	 * @param endTime   the end time of the job in milliseconds
	 */
	private void setJobDurationMetric(
		final Supplier<String> metricKeySupplier,
		final long startTime,
		final long endTime
	) {
		// If the enableSelfMonitoring flag is set to true, or it's not configured at all,
		// set the job duration metric on the monitor. Otherwise, don't set it.
		// By default, self monitoring is enabled. An interrupted thread writes nothing (see isAbandoned)
		if (telemetryManager.getHostConfiguration().isEnableSelfMonitoring() && !isInterrupted()) {
			// Build the job duration metric key
			final String jobDurationMetricKey = metricKeySupplier.get();
			// Collect the job duration metric
			collectJobDurationMetric(jobDurationMetricKey, startTime, endTime);
		}
	}

	/**
	 * Generates the job duration metric key.
	 * @param jobName     the name of the job
	 * @param monitorType the monitor type
	 * @param connectorId the ID of the connector
	 * @return the job duration metric key.
	 */
	private String generateJobDurationMetricKey(
		final String jobName,
		final String monitorType,
		final String connectorId
	) {
		return new StringBuilder().append("metricshub.job.duration{job.type=\"")
			.append(jobName)
			.append("\", monitor.type=\"")
			.append(monitorType)
			.append("\", connector_id=\"")
			.append(connectorId)
			.append("\"}")
			.toString();
	}

	/**
	 * Generate the job duration metric key.
	 * @param jobName      the name of the job
	 * @param connectorId  the ID of the
	 * @return the job duration metric key.
	 */
	private String generateJobDurationMetricKey(final String jobName, final String connectorId) {
		return new StringBuilder().append("metricshub.job.duration{job.type=\"")
			.append(jobName)
			.append("\", connector_id=\"")
			.append(connectorId)
			.append("\"}")
			.toString();
	}

	/**
	 * Collects and records the job duration metric.
	 *
	 * @param jobDurationMetricKey the key identifying the job duration metric
	 * @param startTime the start time of the job in milliseconds
	 * @param endTime the end time of the job in milliseconds
	 */
	private void collectJobDurationMetric(final String jobDurationMetricKey, final long startTime, final long endTime) {
		final Monitor endpointHostMonitor = telemetryManager.getEndpointHostMonitor();
		final MetricFactory metricFactory = new MetricFactory(
			telemetryManager.getHostname(),
			telemetryManager.getConnectorStore()
		);
		metricFactory.collectNumberMetric(
			endpointHostMonitor,
			jobDurationMetricKey,
			(endTime - startTime) / 1000.0, // Job duration in seconds
			strategyTime
		);
	}

	/**
	 * Collects the host configured metric.
	 *
	 * @param hostname The resource hostname.
	 */
	protected void collectHostConfigured(final String hostname) {
		if (isInterrupted()) {
			return;
		}
		final Monitor endpointHostMonitor = telemetryManager.getEndpointHostMonitor();
		final MetricFactory metricFactory = new MetricFactory(
			telemetryManager.getHostname(),
			telemetryManager.getConnectorStore()
		);
		metricFactory.collectNumberMetric(endpointHostMonitor, HOST_CONFIGURED_METRIC_NAME, 1.0, strategyTime);
	}

	/**
	 * Collects the host observed metric.
	 *
	 * @param observed {@code 1.0} when at least one configured protocol answers and its credentials are not refused,
	 *                 {@code 0.0} otherwise.
	 */
	protected void collectHostObserved(final Double observed) {
		if (isInterrupted()) {
			return;
		}
		final Monitor endpointHostMonitor = telemetryManager.getEndpointHostMonitor();
		final MetricFactory metricFactory = new MetricFactory(
			telemetryManager.getHostname(),
			telemetryManager.getConnectorStore()
		);
		metricFactory.collectNumberMetric(endpointHostMonitor, HOST_OBSERVED_METRIC_NAME, observed, strategyTime);
	}

	/**
	 * Collects the request counters of the resource ({@code metricshub.host.requests}, by state and operation
	 * type) on the endpoint host monitor, if self-monitoring is enabled. The three states are collected for every
	 * operation type that recorded at least one request.
	 */
	protected void collectRequestMetrics() {
		if (!telemetryManager.getHostConfiguration().isEnableSelfMonitoring() || isInterrupted()) {
			return;
		}
		final Map<String, Map<RequestOutcome, Long>> countersByOperation = telemetryManager.getRequestStats().snapshot();
		if (countersByOperation.isEmpty()) {
			return;
		}
		final Monitor endpointHostMonitor = telemetryManager.getEndpointHostMonitor();
		if (endpointHostMonitor == null) {
			return;
		}
		final MetricFactory metricFactory = new MetricFactory(
			telemetryManager.getHostname(),
			telemetryManager.getConnectorStore()
		);
		countersByOperation.forEach(
			(operationType, counters) -> counters.forEach(
				(outcome, count) -> metricFactory.collectNumberMetric(
					endpointHostMonitor,
					REQUESTS_METRIC_FORMAT.formatted(outcome.getLabel(), operationType),
					count.doubleValue(),
					strategyTime
				)
			)
		);
	}
}
