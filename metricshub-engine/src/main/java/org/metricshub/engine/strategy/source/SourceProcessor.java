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
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.CopySource;
import org.metricshub.engine.connector.model.monitor.task.source.EventLogSource;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.connector.model.monitor.task.source.InternalDbQuerySource;
import org.metricshub.engine.connector.model.monitor.task.source.IpmiRawSource;
import org.metricshub.engine.connector.model.monitor.task.source.IpmiSelSource;
import org.metricshub.engine.connector.model.monitor.task.source.IpmiSource;
import org.metricshub.engine.connector.model.monitor.task.source.JawkSource;
import org.metricshub.engine.connector.model.monitor.task.source.JmxSource;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpGetSource;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpTableSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.SqlSource;
import org.metricshub.engine.connector.model.monitor.task.source.StaticSource;
import org.metricshub.engine.connector.model.monitor.task.source.TableJoinSource;
import org.metricshub.engine.connector.model.monitor.task.source.TableUnionSource;
import org.metricshub.engine.connector.model.monitor.task.source.TextUnionSource;
import org.metricshub.engine.connector.model.monitor.task.source.WbemSource;
import org.metricshub.engine.connector.model.monitor.task.source.WmiSource;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.HttpResult;
import org.metricshub.engine.extension.ICompositeSourceScriptExtension;
import org.metricshub.engine.extension.IFileTransportExtension;
import org.metricshub.engine.extension.IHttpRequestExtension;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.extension.ISourceComputationExtension;
import org.metricshub.engine.extension.TcclClassLoaderDecorator;
import org.metricshub.engine.strategy.source.file.FileSourceRunner;
import org.metricshub.engine.strategy.source.file.FileTransport;
import org.metricshub.engine.strategy.source.file.LocalFileTransport;
import org.metricshub.engine.telemetry.ConnectorNamespace;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * The {@code SourceProcessor} class is responsible for processing various types of monitor sources.
 * It implements the {@link ISourceProcessor} interface and provides methods for executing source-related tasks.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
@Slf4j
public class SourceProcessor implements ISourceProcessor, AutoCloseable {

	private TelemetryManager telemetryManager;
	private String connectorId;
	private ClientsExecutor clientsExecutor;
	private ExtensionManager extensionManager;

	/**
	 * Monitor attributes of the current mono-instance collect, used to resolve ${attribute::...} references.
	 */
	private Map<String, String> attributes;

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

	@WithSpan("Source Copy Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final CopySource copySource) {
		final String hostname = telemetryManager.getHostname();

		if (copySource == null) {
			log.error(
				"Hostname {} - CopySource cannot be null, the CopySource operation will return an empty result.",
				hostname
			);
			return SourceResult.empty();
		}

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

		// A text is copied as is, a table row by row (a deep copy), without its rows of no cell
		final SourceResult sourceResult = origin.getContentType() == ContentType.TEXT
			? SourceResult.ofText(origin.getText())
			: SourceResult.ofTable(
				origin.getTable().stream().map(ArrayList::new).filter(row -> !row.isEmpty()).collect(Collectors.toList()) // NOSONAR
			);

		logSourceCopy(connectorId, copyFrom, copySource.getKey(), sourceResult, hostname);

		return sourceResult;
	}

	@WithSpan("Source HTTP Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final HttpSource httpSource) {
		return processSourceThroughExtension(httpSource);
	}

	/**
	 * Executes the HTTP request of a source and gives the response itself, with its status code, where
	 * {@link #process(HttpSource)} gives the text the source asks for.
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
			.orElseGet(() -> noExtension(source));
	}

	/**
	 * The failure of a source that no extension executes.
	 *
	 * @param source The source
	 * @return a failed source table
	 */
	private static SourceResult noExtension(final Source source) {
		return SourceResult.failed(
			"Not executed: no extension for the %s source, or no configuration for its protocol on the host.".formatted(
				source.getClass().getSimpleName()
			)
		);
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
			.orElseGet(() -> noExtension(source));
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
			.orElseGet(() -> noExtension(source));
	}

	@WithSpan("Source IPMI Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final IpmiSource ipmiSource) {
		return processSourceThroughExtension(ipmiSource);
	}

	@WithSpan("Source IPMI SEL Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final IpmiSelSource ipmiSelSource) {
		return processSourceThroughExtension(ipmiSelSource);
	}

	@WithSpan("Source IPMI Raw Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final IpmiRawSource ipmiRawSource) {
		return processSourceThroughExtension(ipmiRawSource);
	}

	@WithSpan("Source OS Command Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final CommandLineSource commandLineSource) {
		return processSourceThroughExtension(commandLineSource);
	}

	@WithSpan("Source SNMP Get Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final SnmpGetSource snmpGetSource) {
		return processSourceThroughExtension(snmpGetSource);
	}

	@WithSpan("Source SNMP Table Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final SnmpTableSource snmpTableSource) {
		return processSourceThroughExtension(snmpTableSource);
	}

	@WithSpan("Source Static Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final StaticSource staticSource) {
		final String hostname = telemetryManager.getHostname();

		if (staticSource == null || staticSource.getValue() == null) {
			log.error(
				"Hostname {} - Static Source cannot be null, the StaticSource operation will return an empty result.",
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

	@WithSpan("Source TableJoin Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final TableJoinSource tableJoinSource) {
		final String hostname = telemetryManager.getHostname();

		if (tableJoinSource == null) {
			log.error(
				"Hostname {} - Table Join Source cannot be null, the Table Join will return an empty result.",
				hostname
			);
			return SourceResult.empty();
		}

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

	@WithSpan("Source TableUnion Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final TableUnionSource tableUnionSource) {
		final String hostname = telemetryManager.getHostname();

		if (tableUnionSource == null) {
			log.warn(
				"Hostname {} - Table Union Source cannot be null, the Table Union operation will return an empty result.",
				hostname
			);
			return SourceResult.empty();
		}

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

	@WithSpan("Source TextUnion Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final TextUnionSource textUnionSource) {
		if (textUnionSource == null || textUnionSource.getTexts() == null) {
			log.debug(
				"Hostname {} - Text Union Source or its texts cannot be null, the Text Union will return an empty text.",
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
	 * This method processes {@link WbemSource} instance
	 * @param wbemSource {@link WbemSource} instance
	 * @return {@link SourceResult} instance
	 */

	@WithSpan("Source WBEM HTTP Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final WbemSource wbemSource) {
		return processSourceThroughExtension(wbemSource);
	}

	/**
	 * This method processes {@link WmiSource} source
	 * @param wmiSource {@link WmiSource} source instance
	 * @return {@link SourceResult} instance
	 */
	@WithSpan("Source WMI Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final WmiSource wmiSource) {
		return processSourceThroughExtension(wmiSource);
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

		if (sourceResult.getContentType() == ContentType.TEXT) {
			log.debug(
				"Hostname {} - Got Source [{}] referenced in Source [{}]. Connector: [{}].\nRaw result:\n{}\n",
				hostname,
				parentSourceKey,
				childSourceKey,
				connectorId,
				sourceResult.getText()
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

	@WithSpan("Source InternalDbQuerySource Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final InternalDbQuerySource internalDbQuery) {
		return processSourceComputationThroughExtension(internalDbQuery);
	}

	@WithSpan("Source JawkSource Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final JawkSource jawkSource) {
		return processCompositeSourceScriptThroughExtension(jawkSource);
	}

	/**
	 * This method processes {@link SqlSource} source
	 * @param sqlSource {@link SqlSource} source instance
	 * @return {@link SourceResult} instance
	 */
	@WithSpan("Source SQL Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final SqlSource sqlSource) {
		return processSourceThroughExtension(sqlSource);
	}

	/**
	 * This method processes {@link JmxSource} source
	 *
	 * @param jmxSource {@link JmxSource} source instance
	 * @return {@link SourceResult} instance
	 */
	@WithSpan("Source JmxSource Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") JmxSource jmxSource) {
		return processSourceThroughExtension(jmxSource);
	}

	/**
	 * This method processes {@link EventLogSource} source
	 *
	 * @param eventLogSource {@link EventLogSource} source instance
	 * @return {@link SourceResult} instance
	 */
	@WithSpan("Source EventLogSource Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") EventLogSource eventLogSource) {
		return processSourceThroughExtension(eventLogSource);
	}

	/**
	 * Lists files: the files of the collector itself on localhost, whatever the protocols of the host, else through
	 * the file transport of the host's protocol.
	 *
	 * @param listFilesSource {@link ListFilesSource} source instance
	 * @return {@link SourceResult} instance
	 */
	@WithSpan("Source ListFiles Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final ListFilesSource listFilesSource) {
		return runOnFileTransport(
			listFilesSource,
			transport -> FileSourceRunner.listFiles(
				listFilesSource,
				transport,
				transport.hostType(),
				strategyTime(),
				telemetryManager.getHostname()
			)
		);
	}

	/**
	 * Reads a file: a file of the collector itself on localhost, whatever the protocols of the host, else through the
	 * file transport of the host's protocol.
	 *
	 * @param readFileSource {@link ReadFileSource} source instance
	 * @return {@link SourceResult} instance
	 */
	@WithSpan("Source ReadFile Exec")
	@Override
	public SourceResult process(@SpanAttribute("source.definition") final ReadFileSource readFileSource) {
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(connectorId);
		final SourceResult result = runOnFileTransport(
			readFileSource,
			transport -> FileSourceRunner.readFile(
				readFileSource,
				transport,
				transport.hostType(),
				namespace,
				strategyTime(),
				telemetryManager.getHostname()
			)
		);
		if (result.isFailed()) {
			FileSourceRunner.readFailed(readFileSource, namespace, strategyTime());
		}
		return result;
	}

	/**
	 * Runs a <code>listFiles</code> or <code>readFile</code> source on the file transport of the host: the local file
	 * system on localhost, the shared transport of the host's protocol otherwise.
	 *
	 * @param source The source
	 * @param run    Runs the source on a transport
	 * @return the result of the source, a failure when the host has no file transport or cannot be reached
	 */
	private SourceResult runOnFileTransport(final Source source, final Function<FileTransport, SourceResult> run) {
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
		return transport == null ? noExtension(source) : run.apply(transport);
	}

	/**
	 * Whether the engine reads the files of the host itself: the host is localhost, and none of its configurations
	 * stands in for it without contacting it (an emulation replays recorded results only, its file sources fail).
	 *
	 * @return whether to use the local file system
	 */
	private boolean readsLocalFiles() {
		if (!telemetryManager.getHostProperties().isLocalhost()) {
			return false;
		}
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations = telemetryManager.getHostConfiguration()
			.getConfigurations();
		return configurations == null || configurations.values().stream().allMatch(IConfiguration::resolvesHostname);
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
			final Optional<IFileTransportExtension> extension = extensionManager.findSourceExtension(source, telemetryManager)
				.filter(IFileTransportExtension.class::isInstance)
				.map(IFileTransportExtension.class::cast);
			if (extension.isEmpty()) {
				return null;
			}
			final FileTransport transport = extension.get().openFileTransport(telemetryManager);
			// The transport outlives openFileTransport(), so the SPI proxy of the extension does not cover its methods:
			// wrap it too, so that the code of the extension always runs under its own context class loader
			fileTransport = TcclClassLoaderDecorator.wrap(
				FileTransport.class,
				transport,
				transport.getClass().getClassLoader()
			);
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
