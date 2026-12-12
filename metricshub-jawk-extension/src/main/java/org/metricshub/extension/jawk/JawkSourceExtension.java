package org.metricshub.extension.jawk;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Jawk Extension
 * ჻჻჻჻჻჻
 * Copyright (C) 2023 - 2025 MetricsHub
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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.FILE_PATTERN;

import io.jawk.Awk;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.awk.AwkException;
import org.metricshub.engine.awk.AwkExecutor;
import org.metricshub.engine.awk.AwkExitException;
import org.metricshub.engine.awk.AwkVariableHelper;
import org.metricshub.engine.awk.MetricsHubExtensionForJawk;
import org.metricshub.engine.awk.TableInputSource;
import org.metricshub.engine.awk.UtilityExtensionForJawk;
import org.metricshub.engine.common.helpers.LoggingHelper;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.common.EmbeddedFile;
import org.metricshub.engine.connector.model.monitor.task.source.JawkSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.extension.ICompositeSourceScriptExtension;
import org.metricshub.engine.strategy.source.SourceProcessor;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.source.SourceUpdaterProcessor;
import org.metricshub.engine.strategy.utils.EmbeddedFileHelper;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * This class implements the {@link ICompositeSourceScriptExtension} contract, reports the supported features,
 * processes HTTP sources and criteria.
 */
@Slf4j
public class JawkSourceExtension implements ICompositeSourceScriptExtension {

	@Override
	public boolean isValidSource(final Source source) {
		return source instanceof JawkSource;
	}

	@Override
	public SourceResult processSource(
		final Source source,
		final String connectorId,
		final TelemetryManager telemetryManager,
		final SourceProcessor sourceProcessor
	) {
		// hostTime() on the clock of the host
		return ScopedValue.where(UtilityExtensionForJawk.HOST, telemetryManager.getHostProperties())
			.call(() -> runSource(source, connectorId, telemetryManager, sourceProcessor));
	}

	/**
	 * Runs an <code>awk</code> source.
	 *
	 * @param source           The source
	 * @param connectorId      The connector of the source
	 * @param telemetryManager The telemetry manager of the host
	 * @param sourceProcessor  The source processor, which runs the sources that the script calls
	 * @return the result of the script
	 */
	private SourceResult runSource(
		final Source source,
		final String connectorId,
		final TelemetryManager telemetryManager,
		final SourceProcessor sourceProcessor
	) {
		final String hostname = telemetryManager.getHostname();

		if (source == null) {
			return SourceResult.failed("Malformed Awk source.");
		}

		if (!(source instanceof JawkSource jawkSource)) {
			return SourceResult.failed("Malformed Awk source.");
		}

		final String script = jawkSource.getScript();

		// An Awk Script is supposed to be only the reference to the EmbeddedFile, so the map contains only one item which is our EmbeddedFile
		final Optional<EmbeddedFile> maybeEmbeddedFile;

		if (!FILE_PATTERN.matcher(script).find()) {
			maybeEmbeddedFile = Optional.of(EmbeddedFile.fromString(script));
		} else {
			try {
				maybeEmbeddedFile = EmbeddedFileHelper.findEmbeddedFile(
					script,
					telemetryManager.getEmbeddedFiles(connectorId),
					hostname,
					connectorId
				);
			} catch (Exception exception) {
				return SourceResult.failed("Awk script %s: not set correctly.".formatted(script));
			}
		}

		if (maybeEmbeddedFile.isEmpty()) {
			return SourceResult.failed("Awk script %s: the embedded file is not found.".formatted(script));
		}

		final EmbeddedFile embeddedFile = maybeEmbeddedFile.get();
		final String awkScript = embeddedFile.getContentAsString();

		log.debug("Hostname {} - Awk Operation. Awk Script:\n{}\n", hostname, awkScript);

		// The input has already been resolved by SourceUpdaterProcessor, like every other source field, unless it is a
		// single source reference: the script reads that source as it is (#1559), a table structured, a text (or a
		// source that is not available, logged) as the source updater expands it
		final String input = jawkSource.getInput();
		final boolean reference = JawkSource.isSourceReference(input);
		final List<List<String>> inputTable = reference
			? SourceResult.lookupSourceResult(input.trim(), connectorId, telemetryManager)
				.filter(table -> table.getContentType() == ContentType.TABLE)
				.map(SourceResult::getTable)
				.orElse(null)
			: null;
		final boolean tableInput = inputTable != null;
		final String inputContent = tableInput
			? null
			: reference
				? SourceUpdaterProcessor.replaceSourceReferenceContent(
					input,
					telemetryManager,
					connectorId,
					"JawkSource",
					source.getKey()
				)
				: input;

		// Instantiate the MetricsHub extension for Jawk with the proper context
		MetricsHubExtensionForJawk extension = new MetricsHubExtensionForJawk(sourceProcessor, hostname, connectorId);

		// Execute
		try {
			Awk awkEngine = AwkExecutor.newAwk(null, extension);

			// Resolve the variables declared on the source, in one pass: every textual reference is substituted and a
			// variable referencing a source is exposed to the script as an array holding that source's table. The
			// constants, connector variables and earlier sources the script uses are added
			final Map<String, Object> variables = AwkVariableHelper.resolveVariables(
				jawkSource.getVariables(),
				telemetryManager,
				connectorId,
				sourceProcessor.getAttributes(),
				source.getKey(),
				AwkExecutor.compile(awkScript, awkEngine).getGlobalVariableOffsetMap().keySet(),
				sourceProcessor.getNamedSources()
			);

			if (jawkSource.getOutput() == ContentType.TABLE) {
				// Each print is a row
				return SourceResult.ofTable(
					tableInput
						? AwkExecutor.executeAwkToTable(awkScript, new TableInputSource(inputTable), awkEngine, variables)
						: AwkExecutor.executeAwkToTable(awkScript, inputContent, awkEngine, variables)
				);
			}
			return SourceResult.ofText(
				tableInput
					? AwkExecutor.executeAwk(awkScript, new TableInputSource(inputTable), awkEngine, variables)
					: AwkExecutor.executeAwk(awkScript, inputContent, awkEngine, variables)
			);
		} catch (Exception e) {
			LoggingHelper.logSourceError(connectorId, source.getKey(), "AwkSource script", hostname, e);
			// An exit code other than 0 fails the source with what the code means
			if (e instanceof AwkExitException exit) {
				return SourceResult.failed("Awk script: " + exit.describe(jawkSource.getExitCodes()));
			}
			// A script that does not compile holds the error of the compiler as its cause. Anything else a run throws
			// (a failed request, a runtime error) holds its error as its message, whatever its class.
			return e instanceof AwkException
				? SourceResult.failed("Awk script", e)
				: SourceResult.failed("Awk script: " + e.getMessage());
		}
	}
}
