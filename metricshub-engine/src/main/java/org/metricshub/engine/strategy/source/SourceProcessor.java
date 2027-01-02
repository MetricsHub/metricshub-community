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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;

import io.opentelemetry.instrumentation.annotations.SpanAttribute;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.helpers.TextTableHelper;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.CopySource;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.connector.model.monitor.task.source.InternalDbQuerySource;
import org.metricshub.engine.connector.model.monitor.task.source.JawkSource;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.StaticSource;
import org.metricshub.engine.connector.model.monitor.task.source.TableJoinSource;
import org.metricshub.engine.connector.model.monitor.task.source.TableUnionSource;
import org.metricshub.engine.connector.model.monitor.task.source.TextUnionSource;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.HttpResult;
import org.metricshub.engine.extension.ICompositeSourceScriptExtension;
import org.metricshub.engine.extension.IHttpRequestExtension;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.extension.ISourceComputationExtension;
import org.metricshub.engine.strategy.command.CommandRunner;
import org.metricshub.engine.strategy.source.file.FileSourceRunner;
import org.metricshub.engine.strategy.source.file.FileTransport;
import org.metricshub.engine.strategy.source.file.LocalFileTransport;
import org.metricshub.engine.telemetry.ConnectorNamespace;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * Runs a monitor source: the engine runs its own sources (copy, static, tableJoin, tableUnion, textUnion,
 * listFiles, readFile, commandLine), and the extensions run the others.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
@Slf4j
public class SourceProcessor implements AutoCloseable {

	private TelemetryManager telemetryManager;
	private String connectorId;
	private ClientsExecutor clientsExecutor;
	private ExtensionManager extensionManager;

	/**
	 * Monitor attributes of the current mono-instance collect, used to resolve ${attribute::...} references.
	 */
	private Map<String, String> attributes;

	/**
	 * The id of the monitor when the job runs once per monitor, <code>null</code> otherwise: each monitor has the
	 * globals of its own persistent awk sources and computes.
	 */
	private String monitorId;

	/**
	 * The time of the strategy that runs the sources, when the telemetry manager has none (a strategy run outside
	 * {@link TelemetryManager#run}, such as a connector tool).
	 */
	private Long strategyTime;

	/**
	 * The file transport of a remote host, opened by the first <code>listFiles</code> or <code>readFile</code> this
	 * processor runs: the <code>executeForEachEntryOf</code> entries of its source share it. Closed by
	 * {@link #close()}.
	 */
	private FileTransport fileTransport;

	/**
	 * The sources that ran before this source in this run of the job, by name: the AWK variables of an awk source.
	 */
	private Map<String, Object> namedSources;

	/**
	 * A processor that runs sources as this one does, with other named sources. To be closed on its own.
	 *
	 * @param names What an awk source reads by name
	 * @return the processor
	 */
	SourceProcessor withNamedSources(final Map<String, Object> names) {
		return builder().telemetryManager(telemetryManager)
			.connectorId(connectorId)
			.clientsExecutor(clientsExecutor)
			.extensionManager(extensionManager)
			.attributes(attributes)
			.monitorId(monitorId)
			.strategyTime(strategyTime)
			.namedSources(names)
			.build();
	}

	/**
	 * Runs a source: the engine runs its own sources, the extension that supports the source runs the others.
	 *
	 * @param source The source, with its references resolved
	 * @return the result of the source, a failure when no extension runs it
	 */
	public SourceResult process(final Source source) {
		return process(source.getClass().getSimpleName(), source);
	}

	/**
	 * Runs a source in the span of a source execution.
	 *
	 * @param type   The type of the source, an attribute of the span
	 * @param source The source
	 * @return the result of the source
	 */
	@WithSpan("Source Exec")
	private SourceResult process(
		@SpanAttribute("source.type") final String type,
		@SpanAttribute("source.definition") final Source source
	) {
		return switch (source) {
			case CopySource copySource -> processCopy(copySource);
			case StaticSource staticSource -> processStatic(staticSource);
			case TableJoinSource tableJoinSource -> processTableJoin(tableJoinSource);
			case TableUnionSource tableUnionSource -> processTableUnion(tableUnionSource);
			case TextUnionSource textUnionSource -> processTextUnion(textUnionSource);
			case ListFilesSource listFilesSource -> processListFiles(listFilesSource);
			case ReadFileSource readFileSource -> processReadFile(readFileSource);
			case CommandLineSource commandLineSource -> processCommandLine(commandLineSource);
			case InternalDbQuerySource internalDbQuerySource ->
				processSourceComputationThroughExtension(internalDbQuerySource);
			case JawkSource jawkSource -> processCompositeSourceScriptThroughExtension(jawkSource);
			case HttpSource httpSource -> processHttp(httpSource);
			default -> processSourceThroughExtension(source);
		};
	}

	private SourceResult processCopy(final CopySource copySource) {
		final String hostname = telemetryManager.getHostname();

		final String copyFrom = copySource.getFrom();

		if (copyFrom == null || copyFrom.isEmpty()) {
			log.error(
				"Hostname {} - CopySource reference cannot be null. Returning an empty table for source {}.",
				hostname,
				copySource
			);
			return SourceResult.empty();
		}

		final Optional<SourceResult> maybeOrigin = SourceResult.lookupSourceResult(copyFrom, connectorId, telemetryManager);

		if (maybeOrigin.isEmpty()) {
			return SourceResult.empty();
		}

		final SourceResult origin = maybeOrigin.get();

		// A text and an object are copied as they are, nothing changes them in place. A table is copied row by row (a deep
		// copy), without its rows of no cell
		final SourceResult sourceResult = switch (origin.getContentType()) {
			case TEXT -> SourceResult.ofText(origin.getText());
			case OBJECT -> SourceResult.ofObject(origin.getObject());
			case TABLE ->
				SourceResult.ofTable(
					origin.getTable().stream().map(ArrayList::new).filter(row -> !row.isEmpty()).collect(Collectors.toList()) // NOSONAR
				);
		};

		logSourceCopy(connectorId, copyFrom, copySource.getKey(), sourceResult, hostname);

		return sourceResult;
	}

	/**
	 * Runs an HTTP source through its extension, then parses the body when the source has <code>output: object</code>.
	 * The document is parsed here, above the extensions: a live request and a replayed one give the same object. A blank
	 * body is no document: read as an empty object, it would tell the jobs that the device has nothing left.
	 *
	 * @param httpSource The source
	 * @return the result of the source, failed when the body is not a JSON or XML document
	 */
	private SourceResult processHttp(final HttpSource httpSource) {
		final SourceResult sourceResult = processSourceThroughExtension(httpSource);
		if (httpSource.getOutputContentType() != ContentType.OBJECT || sourceResult.isFailed()) {
			return sourceResult;
		}
		final String body = sourceResult.getText();
		return body == null || body.isBlank()
			? SourceResult.failed("HTTP response: an empty body")
			: SourceResult.parseObject("HTTP response", body, null);
	}

	/**
	 * Executes the HTTP request of a source and gives the response itself, with its status code, where
	 * {@link #process(Source)} gives the text the source asks for.
	 *
	 * @param httpSource The request.
	 * @return The response, <code>null</code> when the request got none or when no extension executes it.
	 */
	public HttpResult executeHttpRequest(final HttpSource httpSource) {
		// The job deadline expired or the job was cancelled: send no more request (a Jawk script may loop on requests)
		if (ThreadHelper.isCancelled()) {
			return null;
		}
		return extensionManager.findSourceExtension(httpSource, telemetryManager)
			.filter(IHttpRequestExtension.class::isInstance)
			.map(IHttpRequestExtension.class::cast)
			.map(extension -> extension.executeHttpRequest(httpSource, connectorId, telemetryManager))
			.orElse(null);
	}

	/**
	 * Processes a given {@link Source} by using an appropriate {@link IProtocolExtension} found through
	 * an {@link ExtensionManager}. This method delegates the processing of the source to the protocol extension
	 * if available, or fails if no suitable extension is found.
	 *
	 * @param source The source data to be processed.
	 * @return A {@link SourceResult} containing the results from processing the source through the extension,
	 *         or a failure if no extension can process the source.
	 */
	private SourceResult processSourceThroughExtension(Source source) {
		// The job deadline expired or the job was cancelled: send no more request, whatever runs it (a source, an
		// executeForEachEntryOf entry, a Jawk script)
		if (ThreadHelper.isCancelled()) {
			return SourceResult.failed("Not executed: the job was interrupted.");
		}
		return extensionManager.findSourceExtension(source, telemetryManager)
			.map(ext -> ext.processSource(source, connectorId, telemetryManager))
			.orElseGet(() -> SourceResult.noExtension(source));
	}

	/**
	 * Processes a given {@link Source} by using an appropriate {@link ISourceComputationExtension} found through
	 * an {@link ExtensionManager}. This method delegates the processing of the source to the extension
	 * if available, or fails if no suitable extension is found.
	 *
	 * @param source The source data to be processed.
	 * @return A {@link SourceResult} containing the results from processing the source through the extension,
	 *         or a failure if no extension can process the source.
	 */
	private SourceResult processSourceComputationThroughExtension(final Source source) {
		final Optional<ISourceComputationExtension> maybeExtension = extensionManager.findSourceComputationExtension(
			source
		);
		return maybeExtension.map(extension -> extension.processSource(source, connectorId, telemetryManager))
			.orElseGet(() -> SourceResult.noExtension(source));
	}

	/**
	 * Processes a given {@link Source} by using an appropriate {@link ICompositeSourceScriptExtension} found through
	 * an {@link ExtensionManager}. This method delegates the processing of the source to the extension
	 * if available, or fails if no suitable extension is found.
	 *
	 * @param source The source data to be processed.
	 * @return A {@link SourceResult} containing the results from processing the source through the extension,
	 *         or a failure if no extension can process the source.
	 */
	private SourceResult processCompositeSourceScriptThroughExtension(final Source source) {
		final Optional<ICompositeSourceScriptExtension> maybeExtension = extensionManager
			.findCompositeSourceScriptExtension(source);
		return maybeExtension.map(extension -> extension.processSource(source, connectorId, telemetryManager, this))
			.orElseGet(() -> SourceResult.noExtension(source));
	}

	private SourceResult processStatic(final StaticSource staticSource) {
		final String hostname = telemetryManager.getHostname();

		if (staticSource.getValue() == null) {
			log.error(
				"Hostname {} - The value of a Static Source cannot be null, the StaticSource operation will return an empty result.",
				hostname
			);
			return SourceResult.empty();
		}

		// Exactly these rows and cells, an empty list being an empty table
		return SourceResult.ofTable(
			staticSource.getValue()
				.stream()
				// Map each row in the table to a new ArrayList, effectively performing a deep copy of each row.
				.map(ArrayList::new)
				.filter(row -> !row.isEmpty())
				.collect(Collectors.toList())
		);
	}

	private SourceResult processTableJoin(final TableJoinSource tableJoinSource) {
		final String hostname = telemetryManager.getHostname();

		final Object left = tableJoinSource.getLeftTableRows() != null
			? tableJoinSource.getLeftTableRows()
			: tableJoinSource.getLeftTable();
		if (left == null) {
			log.debug(
				"Hostname {} - Left table cannot be null, the Join {} will return an empty result.",
				hostname,
				tableJoinSource
			);
			return SourceResult.empty();
		}

		final Optional<SourceResult> maybeLeftTable = SourceResult.lookupTableOrLiteral(
			left,
			connectorId,
			telemetryManager
		);
		if (maybeLeftTable.isEmpty()) {
			log.debug(
				"Hostname {} - Reference to Left table cannot be found, the Join {} will return an empty result.",
				hostname,
				tableJoinSource
			);
			return SourceResult.empty();
		}

		final Object right = tableJoinSource.getRightTableRows() != null
			? tableJoinSource.getRightTableRows()
			: tableJoinSource.getRightTable();
		if (right == null) {
			log.debug(
				"Hostname {} - Right table cannot be null, the Join {} will return an empty result.",
				hostname,
				tableJoinSource
			);
			return SourceResult.empty();
		}

		final Optional<SourceResult> maybeRightTable = SourceResult.lookupTableOrLiteral(
			right,
			connectorId,
			telemetryManager
		);
		if (maybeRightTable.isEmpty()) {
			log.debug(
				"Hostname {} - Reference to Right table cannot be found, the Join {} will return an empty result.",
				hostname,
				tableJoinSource
			);
			return SourceResult.empty();
		}

		if (tableJoinSource.getLeftKeyColumn() < 1 || tableJoinSource.getRightKeyColumn() < 1) {
			log.error(
				"Hostname {} - Invalid key column number (leftKeyColumnNumber={}, rightKeyColumnNumber={}).",
				hostname,
				tableJoinSource.getLeftKeyColumn(),
				tableJoinSource.getRightKeyColumn()
			);
			return SourceResult.empty();
		}

		final SourceResult leftTable = maybeLeftTable.get();
		final SourceResult rightTable = maybeRightTable.get();
		logTableJoin(
			tableJoinSource.getKey(),
			tableJoinSource.getLeftTableRows() != null ? "table literal" : tableJoinSource.getLeftTable(),
			tableJoinSource.getRightTableRows() != null ? "table literal" : tableJoinSource.getRightTable(),
			leftTable,
			rightTable,
			hostname
		);

		return SourceResult.ofTable(
			TableJoin.join(
				leftTable.getTable(),
				rightTable.getTable(),
				tableJoinSource.getLeftKeyColumn(),
				tableJoinSource.getRightKeyColumn(),
				tableJoinSource.getJoinType(),
				tableJoinSource.getRightColumns(),
				tableJoinSource.getDefaultRightLine(),
				"wbem".equalsIgnoreCase(tableJoinSource.getKeyType())
			)
		);
	}

	/**
	 * Log the table join left and right tables
	 *
	 * @param sourceKey      the table join source key
	 * @param leftSourceKey  the source key referencing the left source
	 * @param rightSourceKey the source key referencing the right source
	 * @param leftTable      the left table
	 * @param rightTable     the right table
	 */
	private static void logTableJoin(
		final String sourceKey,
		final String leftSourceKey,
		final String rightSourceKey,
		final SourceResult leftTable,
		final SourceResult rightTable,
		final String hostname
	) {
		if (!log.isDebugEnabled()) {
			return;
		}

		log.debug(
			"Hostname {} - Table Join Source [{}]:\nLeft table [{}]:\n{}\nRight table [{}]:\n{}\n",
			hostname,
			sourceKey,
			leftSourceKey,
			TextTableHelper.generateTextTable(leftTable.getTable()),
			rightSourceKey,
			TextTableHelper.generateTextTable(rightTable.getTable())
		);
	}

	private SourceResult processTableUnion(final TableUnionSource tableUnionSource) {
		final String hostname = telemetryManager.getHostname();

		final List<Object> unionTables = tableUnionSource.getTables();
		if (unionTables == null) {
			log.debug(
				"Hostname {} - Table list in the Union cannot be null, the Union operation {} will return an empty result.",
				hostname,
				tableUnionSource
			);
			return SourceResult.empty();
		}

		final List<SourceResult> sourceResultsToConcat = unionTables.stream()
			.map(table -> SourceResult.lookupTableOrLiteral(table, connectorId, telemetryManager))
			.filter(Optional::isPresent)
			.map(Optional::get)
			.collect(Collectors.toList()); //NOSONAR

		// The rows of the members, copied (a compute on the union must not change them)
		return SourceResult.ofTable(
			sourceResultsToConcat.stream()
				.map(SourceResult::getTable)
				.flatMap(Collection::stream)
				.map(row -> row == null ? null : new ArrayList<>(row))
				.collect(Collectors.toList()) //NOSONAR
		);
	}

	private SourceResult processTextUnion(final TextUnionSource textUnionSource) {
		if (textUnionSource.getTexts() == null) {
			log.debug(
				"Hostname {} - The texts of a Text Union Source cannot be null, the Text Union will return an empty text.",
				telemetryManager.getHostname()
			);
			return SourceResult.ofText(null);
		}

		// A member that is a table is joined as its text: the load-time check reports it
		return SourceResult.ofText(
			joinTexts(
				textUnionSource.getTexts()
					.stream()
					.map(text -> SourceResult.lookupSourceResult(text, connectorId, telemetryManager))
					.flatMap(Optional::stream)
					.toList()
			)
		);
	}

	/**
	 * Joins the texts of the members of a union: the non-empty members, whose line endings are LF, one after the
	 * other, a line feed added only when the text so far does not end with one; the blank lines of the members are
	 * kept.
	 *
	 * @param members The members, a table being read as its text ({@link SourceResult#asText()})
	 * @return the joined text
	 */
	static String joinTexts(final List<SourceResult> members) {
		final StringBuilder text = new StringBuilder();
		members.stream().filter(member -> !member.isEmpty()).map(SourceResult::asText).forEach(memberText -> {
			if (!text.isEmpty() && text.charAt(text.length() - 1) != '\n') {
				text.append(NEW_LINE);
			}
			text.append(memberText);
		});
		return text.toString();
	}

	/**
	 * Log the source copy data
	 *
	 * @param connectorId     the identifier of the connector defining the source
	 * @param parentSourceKey the parent source key referenced in the source copy
	 * @param childSourceKey  the source key referencing the parent source
	 * @param sourceResult     the source's result we wish to log
	 * @param hostname        the host's name
	 */
	private static void logSourceCopy(
		final String connectorId,
		final String parentSourceKey,
		final String childSourceKey,
		final SourceResult sourceResult,
		final String hostname
	) {
		if (!log.isDebugEnabled()) {
			return;
		}

		if (sourceResult.getContentType() != ContentType.TABLE) {
			log.debug(
				"Hostname {} - Got Source [{}] referenced in Source [{}]. Connector: [{}].\nRaw result:\n{}\n",
				hostname,
				parentSourceKey,
				childSourceKey,
				connectorId,
				sourceResult.asText()
			);
			return;
		}

		log.debug(
			"Hostname {} - Got Source [{}] referenced in Source [{}]. Connector: [{}].\nTable result:\n{}\n",
			hostname,
			parentSourceKey,
			childSourceKey,
			connectorId,
			TextTableHelper.generateTextTable(sourceResult.getTable())
		);
	}

	/**
	 * Lists files: the files of the collector itself on localhost, whatever the protocols of the host (except an
	 * emulation), else through the file transport of the host's protocol.
	 *
	 * @param listFilesSource {@link ListFilesSource} source instance
	 * @return {@link SourceResult} instance
	 */
	private SourceResult processListFiles(final ListFilesSource listFilesSource) {
		return processSourceThroughFileTransport(
			listFilesSource,
			transport -> listFilesSource.isModifiedSinceLastPoll()
				? FileSourceRunner.listFilesSinceLastPoll(
					listFilesSource,
					transport,
					transport.hostType(),
					telemetryManager.getHostProperties().getConnectorNamespace(connectorId),
					strategyTime(),
					telemetryManager.getHostProperties().toHostTime(strategyTime()),
					telemetryManager.getHostname()
				)
				: FileSourceRunner.listFiles(
					listFilesSource,
					transport,
					transport.hostType(),
					// modifiedSince is compared with the modification times of the files, on the clock of the host
					telemetryManager.getHostProperties().toHostTime(strategyTime()),
					telemetryManager.getHostname()
				)
		);
	}

	/**
	 * Reads a file: a file of the collector itself on localhost, whatever the protocols of the host (except an
	 * emulation), else through the file transport of the host's protocol.
	 *
	 * @param readFileSource {@link ReadFileSource} source instance
	 * @return {@link SourceResult} instance
	 */
	private SourceResult processReadFile(final ReadFileSource readFileSource) {
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(connectorId);
		final SourceResult result = processSourceThroughFileTransport(
			readFileSource,
			transport -> FileSourceRunner.readFile(
				readFileSource,
				transport,
				transport.hostType(),
				namespace,
				strategyTime(),
				Objects.requireNonNullElse(telemetryManager.getHostProperties().getClockOffset(), 0L),
				telemetryManager.getHostname()
			)
		);
		if (result.isFailed()) {
			FileSourceRunner.readFailed(readFileSource, namespace, strategyTime());
		}
		return result;
	}

	/**
	 * Runs a command, over the connection that the commands of the job share.
	 *
	 * @param commandLineSource {@link CommandLineSource} source instance
	 * @return {@link SourceResult} instance
	 */
	private SourceResult processCommandLine(final CommandLineSource commandLineSource) {
		if (ThreadHelper.isCancelled()) {
			return SourceResult.failed("Not executed: the job was interrupted.");
		}
		return CommandRunner.with(telemetryManager, extensionManager, connectorId, runner -> runner.run(commandLineSource));
	}

	/**
	 * Processes a <code>listFiles</code> or <code>readFile</code> source like {@link #processSourceThroughExtension}
	 * processes the other sources, except that the extension only gives access to the files ({@link FileTransport})
	 * and the engine runs the source, with the same semantics on every protocol. On localhost, the engine reads the
	 * files of the collector itself, whatever the protocols of the host, unless an emulation stands in for it (see
	 * {@link #readsLocalFiles()}). Otherwise, the transport of the extension is
	 * opened once and shared by the <code>executeForEachEntryOf</code> entries of the source.
	 *
	 * @param source The source
	 * @param run    Runs the source on a transport
	 * @return the result of the source, a failure when the host has no file transport or cannot be reached
	 */
	private SourceResult processSourceThroughFileTransport(
		final Source source,
		final Function<FileTransport, SourceResult> run
	) {
		if (ThreadHelper.isCancelled()) {
			return SourceResult.failed("Not executed: the job was interrupted.");
		}
		if (readsLocalFiles()) {
			return run.apply(new LocalFileTransport());
		}
		final FileTransport transport;
		try {
			transport = remoteFileTransport(source);
		} catch (IOException e) {
			return SourceResult.failed("Source %s: %s".formatted(source.getKey(), e.getMessage()));
		}
		return transport == null ? SourceResult.noExtension(source) : run.apply(transport);
	}

	/**
	 * Whether the engine reads the files of the host itself: the host is localhost, and none of its configurations
	 * stands in for it without contacting it (an emulation replays recorded results only, its file sources fail).
	 *
	 * @return whether to use the local file system
	 */
	private boolean readsLocalFiles() {
		return telemetryManager.getHostProperties().isLocalhost() && !telemetryManager.getHostConfiguration().isEmulated();
	}

	/**
	 * Gives the file transport of the remote host, opened by the first call. A transport that cannot be opened is not
	 * kept: the next entry tries again.
	 *
	 * @param source The source, which selects the extension
	 * @return the transport, <code>null</code> when no extension gives access to the files of the host
	 * @throws IOException When the host cannot be reached or refuses the credentials
	 */
	private synchronized FileTransport remoteFileTransport(final Source source) throws IOException {
		if (fileTransport == null) {
			fileTransport = extensionManager.openFileTransport(source, telemetryManager).orElse(null);
		}
		return fileTransport;
	}

	/**
	 * Releases what the source of this processor opened for its entries: the file transport of a <code>listFiles</code>
	 * or <code>readFile</code> source, if any. Never throws.
	 */
	@Override
	public synchronized void close() {
		if (fileTransport != null) {
			try {
				fileTransport.close();
			} catch (Exception e) {
				log.debug(
					"Hostname {} - Failed to close the file transport: {}",
					telemetryManager.getHostname(),
					e.getMessage()
				);
			}
			fileTransport = null;
		}
	}

	/**
	 * @return the time of the running strategy, now when there is none
	 */
	private long strategyTime() {
		if (telemetryManager.getStrategyTime() != null) {
			return telemetryManager.getStrategyTime();
		}
		return strategyTime != null ? strategyTime : System.currentTimeMillis();
	}
}
