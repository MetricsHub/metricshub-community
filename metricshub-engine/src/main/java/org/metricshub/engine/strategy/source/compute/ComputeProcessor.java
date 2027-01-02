package org.metricshub.engine.strategy.source.compute;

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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.COLUMN_PATTERN;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.COLUMN_REFERENCE_PATTERN;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.COMMA;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.DEFAULT;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.EMPTY;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.FILE_PATTERN;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.HEXA_PATTERN;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.LOG_COMPUTE_KEY_SUFFIX_TEMPLATE;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.VERTICAL_BAR;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonStreamContext;
import com.fasterxml.jackson.core.JsonToken;
import io.opentelemetry.instrumentation.annotations.SpanAttribute;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.awk.AwkExecutor;
import org.metricshub.engine.awk.AwkExitException;
import org.metricshub.engine.awk.AwkMemory;
import org.metricshub.engine.awk.AwkNames;
import org.metricshub.engine.awk.AwkVariableHelper;
import org.metricshub.engine.awk.MappingExpression;
import org.metricshub.engine.awk.TableInputSource;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.helpers.FilterResultHelper;
import org.metricshub.engine.common.helpers.NumberHelper;
import org.metricshub.engine.common.helpers.ObjectPath.Entry;
import org.metricshub.engine.common.helpers.StringHelper;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.common.ConversionType;
import org.metricshub.engine.connector.model.common.EmbeddedFile;
import org.metricshub.engine.connector.model.common.ForEach;
import org.metricshub.engine.connector.model.common.ITranslationTable;
import org.metricshub.engine.connector.model.common.ReferenceTranslationTable;
import org.metricshub.engine.connector.model.common.TranslationTable;
import org.metricshub.engine.connector.model.monitor.task.source.compute.AbstractConcat;
import org.metricshub.engine.connector.model.monitor.task.source.compute.AbstractMatchingLines;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Add;
import org.metricshub.engine.connector.model.monitor.task.source.compute.And;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Append;
import org.metricshub.engine.connector.model.monitor.task.source.compute.ArrayTranslate;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Awk;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Compute;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Convert;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Decode;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Divide;
import org.metricshub.engine.connector.model.monitor.task.source.compute.DuplicateColumn;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Encode;
import org.metricshub.engine.connector.model.monitor.task.source.compute.ExcludeMatchingLines;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Extract;
import org.metricshub.engine.connector.model.monitor.task.source.compute.ExtractPropertyFromWbemPath;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Head;
import org.metricshub.engine.connector.model.monitor.task.source.compute.InsertColumn;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Json2Csv;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Json2List;
import org.metricshub.engine.connector.model.monitor.task.source.compute.KeepColumns;
import org.metricshub.engine.connector.model.monitor.task.source.compute.KeepOnlyMatchingLines;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Multiply;
import org.metricshub.engine.connector.model.monitor.task.source.compute.PerBitTranslation;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Prepend;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Replace;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Sort;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Substring;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Subtract;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Tail;
import org.metricshub.engine.connector.model.monitor.task.source.compute.ToMap;
import org.metricshub.engine.connector.model.monitor.task.source.compute.ToObject;
import org.metricshub.engine.connector.model.monitor.task.source.compute.ToTable;
import org.metricshub.engine.connector.model.monitor.task.source.compute.ToText;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Translate;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Xml2Csv;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.utils.EmbeddedFileHelper;
import org.metricshub.engine.strategy.utils.EntryEvaluator;
import org.metricshub.engine.strategy.utils.PslUtils;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * Processor for handling various compute operations in the context of source data.
 * This class includes methods to execute operations like ArrayTranslate, And, Add, and Awk,
 * among others, on the source data table.
 *
 * <p>It relies on a TelemetryManager, connectorId, MatsyaClientsExecutor, sourceKey, hostname,
 * SourceResult, and index for its operations. It also uses a predefined map of mathematical functions
 * for certain operations.
 * </p>
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
@Slf4j
public class ComputeProcessor {

	private TelemetryManager telemetryManager;
	private String connectorId;
	private ClientsExecutor clientsExecutor;
	private String sourceKey;
	private String hostname;
	private SourceResult sourceResult;
	private Integer index;
	private Map<String, String> attributes;

	/**
	 * The id of the monitor when the job runs once per monitor, <code>null</code> otherwise: each monitor has the
	 * globals of its own persistent awk computes.
	 */
	private String monitorId;

	/**
	 * The sources that ran before this source in this run of the job, by name: the AWK variables of an awk compute.
	 */
	private Map<String, Object> namedSources;

	private static final Map<Class<? extends Compute>, BiFunction<String, String, String>> MATH_FUNCTIONS_MAP;

	/**
	 * The AWK name of the object that an awk compute reads.
	 */
	private static final String OBJECT_INPUT_NAME = "input";

	private static final Pattern NUMBER_PATTERN = Pattern.compile("\\d+");

	private static final JsonFactory JSON_FACTORY = new JsonFactory();

	private static final Function<ComputeValue, String> GET_VALUE_FROM_ROW = computeValue -> {
		if (computeValue.getColumnIndex() < computeValue.getRow().size()) {
			return computeValue.getRow().get(computeValue.getColumnIndex());
		}
		log.warn("Cannot get value at index {} from the row {}.", computeValue.getColumnIndex(), computeValue.getRow());
		return null;
	};

	private static final Function<ComputeValue, String> GET_VALUE = ComputeValue::getValue;

	static {
		MATH_FUNCTIONS_MAP = Map.of(
			Add.class,
			(op1, op2) -> Double.toString(Double.parseDouble(op1) + Double.parseDouble(op2)),
			Subtract.class,
			(op1, op2) -> Double.toString(Double.parseDouble(op1) - Double.parseDouble(op2)),
			Multiply.class,
			(op1, op2) -> Double.toString(Double.parseDouble(op1) * Double.parseDouble(op2)),
			Divide.class,
			(op1, op2) -> {
				Double op2Value = Double.parseDouble(op2);
				if (op2Value != 0) {
					return Double.toString(Double.parseDouble(op1) / op2Value);
				}
				return null;
			}
		);
	}

	/**
	 * Runs a compute on the source result of this processor.
	 *
	 * @param compute The compute, with its references resolved
	 */
	public void process(final Compute compute) {
		process(compute.getClass().getSimpleName(), compute);
	}

	/**
	 * Runs a compute in the span of a compute execution.
	 *
	 * @param type    The type of the compute, an attribute of the span
	 * @param compute The compute
	 */
	@WithSpan("Compute Exec")
	private void process(
		@SpanAttribute("compute.type") final String type,
		@SpanAttribute("compute.definition") final Compute compute
	) {
		switch (compute) {
			case Add add -> processAdd(add);
			case And and -> processAnd(and);
			case Append append -> processAppend(append);
			case ArrayTranslate arrayTranslate -> processArrayTranslate(arrayTranslate);
			case Awk awk -> processAwk(awk);
			case Convert convert -> processConvert(convert);
			case Decode decode -> processDecode(decode);
			case Divide divide -> processDivide(divide);
			case DuplicateColumn duplicateColumn -> processDuplicateColumn(duplicateColumn);
			case Encode encode -> processEncode(encode);
			case ExcludeMatchingLines excludeMatchingLines -> processExcludeMatchingLines(excludeMatchingLines);
			case Extract extract -> processExtract(extract);
			case ExtractPropertyFromWbemPath extractPropertyFromWbemPath ->
				processExtractPropertyFromWbemPath(extractPropertyFromWbemPath);
			case Head head -> processHead(head);
			case InsertColumn insertColumn -> processInsertColumn(insertColumn);
			case Json2Csv json2csv -> processJson2Csv(json2csv);
			case Json2List json2List -> processJson2List(json2List);
			case KeepColumns keepColumns -> processKeepColumns(keepColumns);
			case KeepOnlyMatchingLines keepOnlyMatchingLines -> processKeepOnlyMatchingLines(keepOnlyMatchingLines);
			case Multiply multiply -> processMultiply(multiply);
			case PerBitTranslation perBitTranslation -> processPerBitTranslation(perBitTranslation);
			case Prepend prepend -> processPrepend(prepend);
			case Replace replace -> processReplace(replace);
			case Sort sort -> processSort(sort);
			case Substring substring -> processSubstring(substring);
			case Subtract subtract -> processSubtract(subtract);
			case Tail tail -> processTail(tail);
			case ToMap toMap -> processToMap(toMap);
			case ToObject toObject -> processToObject(toObject);
			case ToTable toTable -> processToTable(toTable);
			case ToText toText -> processToText(toText);
			case Translate translate -> processTranslate(translate);
			case Xml2Csv xml2csv -> processXml2Csv(xml2csv);
			default -> throw new IllegalArgumentException("Unknown compute: " + type);
		}
	}

	private void processArrayTranslate(final ArrayTranslate arrayTranslate) {
		final ITranslationTable translationTable = arrayTranslate.getTranslationTable();
		if (translationTable == null) {
			log.warn(
				"Hostname {} - Translation Table is null, the array translate computation cannot be performed.",
				hostname
			);
			return;
		}

		final Map<String, String> translations = findTranslations(translationTable);

		if (translations == null) {
			log.warn(
				"Hostname {} - The Translation Map is null, the array translate computation cannot be performed.",
				hostname
			);
			return;
		}

		final int column = arrayTranslate.getColumn();
		if (column < 1) {
			log.warn(
				"Hostname {} - The column number to translate cannot be < 1, the translate computation cannot be performed.",
				hostname
			);
			return;
		}

		final int columnIndex = column - 1;

		String arraySeparator = arrayTranslate.getArraySeparator();
		if (arraySeparator == null || VERTICAL_BAR.equals(arraySeparator)) {
			arraySeparator = "\\|";
		}

		String resultSeparator = arrayTranslate.getResultSeparator();
		if (resultSeparator == null) {
			resultSeparator = VERTICAL_BAR;
		}

		final String defaultTranslation = translations.get(DEFAULT);

		final List<List<String>> resultTable = new ArrayList<>();
		List<String> resultRow;

		for (List<String> row : sourceResult.getTable()) {
			if (columnIndex >= row.size()) {
				log.warn(
					"Hostname {} - The index of the column is {} but the row size is {}, the translate computation cannot be performed.",
					hostname,
					column,
					row.size()
				);

				return;
			}

			resultRow = new ArrayList<>(row);

			final String arrayValue = row.get(columnIndex);
			if (arrayValue != null) {
				final String[] splitArrayValue = arrayValue.split(arraySeparator);

				final String translatedArrayValue = Arrays.stream(splitArrayValue)
					.map(value -> translations.getOrDefault(value.toLowerCase(), defaultTranslation))
					.filter(value -> value != null && !value.isBlank())
					.collect(Collectors.joining(resultSeparator));

				resultRow.set(columnIndex, translatedArrayValue);
			}

			resultTable.add(resultRow);
		}

		sourceResult.setTable(resultTable);
	}

	private void processAnd(final And and) {
		String operand2 = and.getValue();

		if (and.getColumn() == null || operand2 == null) {
			log.warn(
				"Hostname {} - Arguments in Compute Operation (And) : {} are wrong, the table remains unchanged.",
				hostname,
				and
			);
			return;
		}

		int columnIndex = and.getColumn() - 1;

		if (columnIndex < 0) {
			log.warn(
				"Hostname {} - The index of the column to which apply the And operation cannot be < 1, the And computation cannot be performed.",
				hostname
			);
			return;
		}

		int colOperand2 = getColumnIndex(operand2);

		for (List<String> line : sourceResult.getTable()) {
			try {
				if (columnIndex < line.size()) {
					// Set the column value of the 'line' at 'columnIndex' to the result of a bitwise 'AND' operation
					// between the long representation of the value located at column index retrieved through 'line.get(columnIndex)' and either
					// 'operand2' or the value at another column index 'colOperand2' retrieved through 'line.get(colOperand2)' based on the condition.
					line.set(columnIndex, String.valueOf((long) Double.parseDouble(line.get(columnIndex)) &
					// @formatter:off
								(
								colOperand2 == -1
									? (long) Double.parseDouble(operand2)
									: (long) Double.parseDouble(line.get(colOperand2))
							)
							// @formatter:on
					));
				}
			} catch (NumberFormatException e) {
				log.warn("Hostname {} - Data is not correctly formatted.", hostname);
			}
		}

	}

	private void processAdd(final Add add) {
		Integer columnIndex = add.getColumn();
		String operand2 = add.getValue();

		if (columnIndex == null || operand2 == null) {
			log.warn(
				"Hostname {} - Arguments in Compute Operation (Add) : {} are wrong, the table remains unchanged.",
				hostname,
				add
			);
			return;
		}

		if (columnIndex < 1) {
			log.warn(
				"Hostname {} - The index of the column to add cannot be < 1, the addition computation cannot be performed.",
				hostname
			);
			return;
		}

		performMathematicalOperation(add, columnIndex, operand2);
	}

	private void processAwk(final Awk awk) {
		final String script = awk.getScript();

		// An Awk Script is supposed to be only the reference to the EmbeddedFile, so the map contains only one item which is our EmbeddedFile
		final Optional<EmbeddedFile> maybeEmbeddedFile;

		if (!FILE_PATTERN.matcher(script).find()) {
			maybeEmbeddedFile = Optional.of(EmbeddedFile.fromString(script));
		} else {
			try {
				maybeEmbeddedFile = EmbeddedFileHelper.findEmbeddedFile(
					awk.getScript(),
					telemetryManager.getEmbeddedFiles(connectorId),
					hostname,
					connectorId
				);
			} catch (Exception exception) {
				log.warn(
					"Hostname {} - Compute Operation (Awk) script {} has not been set correctly, the table remains unchanged.",
					hostname,
					awk
				);
				return;
			}
		}

		if (maybeEmbeddedFile.isEmpty()) {
			log.warn(
				"Hostname {} - Compute Operation (Awk) script {} embedded file can't be found, the table remains unchanged.",
				hostname,
				awk
			);
			return;
		}

		// The input is the source result as it is at run time (#1559): a table is read structured (the rows are the
		// records, nothing is serialized), a text the traditional way
		final boolean tableInput = sourceResult.getContentType() == ContentType.TABLE;
		// An object is the array "input". The script has one empty record: its BEGIN and its rules both run, once
		final boolean objectInput = sourceResult.getContentType() == ContentType.OBJECT;
		final String input = tableInput ? null : objectInput ? NEW_LINE : sourceResult.getText();

		final String computeKey = String.format(LOG_COMPUTE_KEY_SUFFIX_TEMPLATE, sourceKey, this.index);

		final EmbeddedFile embeddedFile = maybeEmbeddedFile.get();
		final String awkScript = embeddedFile.getContentAsString();

		log.debug("Hostname {} - Compute Operation [{}]. AWK Script:\n{}\n", hostname, computeKey, awkScript);

		// hostTime() on the clock of the host
		final io.jawk.Awk engine = AwkExecutor.newAwk(
			null,
			telemetryManager == null ? null : telemetryManager.getHostProperties()
		);

		try {
			// Resolve the variables declared on the compute, in one pass: every textual reference is substituted and a
			// variable referencing a source is exposed to the script as an array holding that source's table. The
			// constants, connector variables and earlier sources the script uses are added
			final Map<String, Object> variables = AwkVariableHelper.resolveVariables(
				awk.getVariables(),
				telemetryManager,
				connectorId,
				attributes,
				computeKey,
				AwkExecutor.compile(awkScript, engine).getGlobalVariableOffsetMap().keySet(),
				objectInput ? withInput(namedSources, sourceResult.getObject()) : namedSources
			);

			final AwkMemory memory = awk.isPersistent()
				? telemetryManager.getHostProperties()
					.getConnectorNamespace(connectorId)
					.getAwkMemory(computeKey, awkScript, monitorId)
				: null;

			if (awk.getOutputContentType() == ContentType.TABLE) {
				// Each print is a row: no re-parsing
				final List<List<String>> rows = tableInput
					? AwkExecutor.executeAwkToTable(
						awkScript,
						new TableInputSource(sourceResult.getTable()),
						engine,
						variables,
						memory
					)
					: AwkExecutor.executeAwkToTable(awkScript, input, engine, variables, memory);
				sourceResult.setTable(rows);
				return;
			}

			String awkResult = tableInput
				? AwkExecutor.executeAwk(awkScript, new TableInputSource(sourceResult.getTable()), engine, variables, memory)
				: AwkExecutor.executeAwk(awkScript, input, engine, variables, memory);

			if (awkResult == null || awkResult.isEmpty()) {
				log.warn(
					"Hostname {} - {} Compute Operation (Awk) result is {}, the table will be empty.",
					hostname,
					computeKey,
					(awkResult == null ? "null" : "empty")
				);
				sourceResult.setText(EMPTY);
				return;
			}

			// The text the script printed
			sourceResult.setText(awkResult);
		} catch (AwkExitException e) {
			// An exit code other than 0 fails the source with what the code means: the strategy logs it, and stops
			// the job, or goes on when the source continues on failure
			sourceResult = SourceResult.failed("Awk compute: " + e.describe(awk.getExitCodes()));
		} catch (Exception e) {
			logComputeError(connectorId, computeKey, "AWK: " + embeddedFile.description(), e, hostname);
			if (objectInput) {
				// Left as it is, the object would go to computes that expect what the script prints
				final Throwable cause = e.getCause() == null ? e : e.getCause();
				sourceResult = SourceResult.failed("Awk compute: " + cause.getClass().getSimpleName());
			}
		}
	}

	private void processConvert(final Convert convert) {
		if (!checkConvert(convert)) {
			log.warn("Hostname {} - The convert {} is not valid, the table remains unchanged.", hostname, convert);
			return;
		}

		final Integer columnIndex = convert.getColumn() - 1;
		final ConversionType conversionType = convert.getConversion();

		if (ConversionType.HEX_2_DEC.equals(conversionType)) {
			convertHex2Dec(columnIndex);
		} else if (ConversionType.ARRAY_2_SIMPLE_STATUS.equals(conversionType)) {
			convertArray2SimpleStatus(columnIndex);
		}
	}

	/**
	 * Check the given {@link Convert} instance
	 *
	 * @param convert The instance we wish to check
	 * @return <code>true</code> if the {@link Convert} instance is valid
	 */
	static boolean checkConvert(final Convert convert) {
		return (convert != null && convert.getColumn() >= 1);
	}

	/**
	 * Convert the column value at the given columnIndex from hexadecimal to decimal
	 *
	 * @param columnIndex The column number
	 */
	void convertHex2Dec(final Integer columnIndex) {
		sourceResult.getTable().forEach(row -> {
			if (columnIndex < row.size()) {
				final String value = row.get(columnIndex).replace("0x", EMPTY).replace(":", EMPTY).replaceAll("\\s*", EMPTY);
				if (HEXA_PATTERN.matcher(value).matches()) {
					try {
						row.set(columnIndex, new BigInteger(value, 16).toString());
					} catch (NumberFormatException exception) {
						log.warn(
							"Hostname {} - Data is not correctly formatted for Hex2Dec conversion: {} at index {}.",
							hostname,
							value,
							columnIndex
						);
					}
					return;
				}
			}

			log.warn(
				"Hostname {} - Could not perform Hex2Dec conversion compute on row {} at index {}.",
				hostname,
				row,
				columnIndex
			);
		});
	}

	/**
	 * Covert the array located in the cell indexed by columnIndex to a simple status OK, WARN, ALARM or UNKNOWN
	 *
	 * @param columnIndex The column number
	 */
	void convertArray2SimpleStatus(final Integer columnIndex) {
		sourceResult.getTable().forEach(row -> {
			if (columnIndex < row.size()) {
				final String value = PslUtils.nthArg(row.get(columnIndex), "1-", VERTICAL_BAR, NEW_LINE);
				row.set(columnIndex, getWorstStatus(value.split(NEW_LINE)));
			}

			log.warn(
				"Hostname {} - Could not perform Array2SimpleStatus conversion compute on row {} at index {}.",
				hostname,
				row,
				columnIndex
			);
		});
	}

	/**
	 * Get the worst status of the given values.
	 *
	 * @param values The array of string statuses to check, expected values are 'ok', 'degraded', 'failed'
	 *
	 * @return String value: ok, degraded, failed or unknown
	 */
	static String getWorstStatus(final String[] values) {
		String status = "UNKNOWN";
		for (final String value : values) {
			if ("failed".equalsIgnoreCase(value)) {
				return "failed";
			} else if ("degraded".equalsIgnoreCase(value)) {
				status = "degraded";
			} else if ("ok".equalsIgnoreCase(value) && "UNKNOWN".equals(status)) {
				status = "ok";
			}
		}

		return status;
	}

	private void processDecode(final Decode decode) {
		if (decode.getColumn() == null || decode.getColumn() == 0) {
			log.warn("Hostname {} - The column index in Decode cannot be null or 0, the table remains unchanged.", hostname);
			return;
		}

		if (decode.getEncoding() == null || decode.getEncoding().isEmpty()) {
			log.warn("Hostname {} - The type of encoding cannot be null or empty, the table remains unchanged.", hostname);
			return;
		}

		final int columnIndex = decode.getColumn() - 1;
		final String encoding = decode.getEncoding();

		for (final List<String> line : sourceResult.getTable()) {
			if (columnIndex < line.size()) {
				final String valueToBeDecoded = line.get(columnIndex);

				final String newValue;

				switch (encoding.toLowerCase()) {
					case "base64":
						newValue = new String(Base64.getDecoder().decode(valueToBeDecoded), StandardCharsets.UTF_8);
						break;
					case "url":
						newValue = URLDecoder.decode(valueToBeDecoded, StandardCharsets.UTF_8);
						break;
					default:
						log.warn("Hostname {} - The type of encoding is not recognized, the table remains unchanged.", hostname);
						return;
				}

				if (newValue != null) {
					line.set(columnIndex, newValue);
				} else {
					log.warn("Hostname {} - Error when encoding the value {}.", hostname, valueToBeDecoded);
				}
			}
		}

	}

	private void processDivide(final Divide divide) {
		if (divide.getColumn() == null || divide.getValue() == null) {
			log.warn(
				"Hostname {} - Arguments in Compute Operation (Divide) : {} are wrong, the table remains unchanged.",
				hostname,
				divide
			);
			return;
		}

		Integer columnIndex = divide.getColumn();
		String divideBy = divide.getValue();

		if (columnIndex < 1) {
			log.warn(
				"Hostname {} - The index of the column to divide cannot be < 1, the division computation cannot be performed.",
				hostname
			);
			return;
		}

		performMathematicalOperation(divide, columnIndex, divideBy);
	}

	/**
	 * This method processes {@link DuplicateColumn} compute
	 * @param duplicateColumn {@link DuplicateColumn} instance
	 */
	private void processDuplicateColumn(final DuplicateColumn duplicateColumn) {
		if (duplicateColumn.getColumn() == null || duplicateColumn.getColumn() == 0) {
			log.warn(
				"Hostname {} - The column index in DuplicateColumn cannot be null or 0, the table remains unchanged.",
				hostname
			);
			return;
		}

		// for each list in the list, duplicate the column of the given index
		int columnIndex = duplicateColumn.getColumn() - 1;

		for (List<String> elementList : sourceResult.getTable()) {
			if (columnIndex >= 0 && columnIndex < elementList.size()) {
				elementList.add(columnIndex, elementList.get(columnIndex));
			}
		}
	}

	private void processEncode(final Encode encode) {
		if (encode.getColumn() == null || encode.getColumn() == 0) {
			log.warn("Hostname {} - The column index in Encode cannot be null or 0, the table remains unchanged.", hostname);
			return;
		}

		if (encode.getEncoding() == null || encode.getEncoding().isEmpty()) {
			log.warn("Hostname {} - The type of encoding cannot be null or empty, the table remains unchanged.", hostname);
			return;
		}

		final int columnIndex = encode.getColumn() - 1;
		final String encoding = encode.getEncoding();

		for (final List<String> line : sourceResult.getTable()) {
			if (columnIndex < line.size()) {
				final String valueToBeEncoded = line.get(columnIndex);

				final String newValue;

				switch (encoding.toLowerCase()) {
					case "base64":
						newValue = Base64.getEncoder().encodeToString((valueToBeEncoded.trim()).getBytes(StandardCharsets.UTF_8));
						break;
					case "url":
						newValue = URLEncoder.encode(valueToBeEncoded, StandardCharsets.UTF_8);
						break;
					default:
						log.warn("Hostname {} - The type of encoding is not recognized, the table remains unchanged.", hostname);
						return;
				}

				if (newValue != null) {
					line.set(columnIndex, newValue);
				} else {
					log.warn("Hostname {} - Error when encoding the value {}.", hostname, valueToBeEncoded);
				}
			}
		}

	}

	private void processExcludeMatchingLines(final ExcludeMatchingLines excludeMatchingLines) {
		processAbstractMatchingLines(excludeMatchingLines);
	}

	/**
	 * Updates the {@link SourceResult}
	 * by keeping or removing lines
	 * according to the definition of the given {@link AbstractMatchingLines}.
	 *
	 * @param abstractMatchingLines	The {@link AbstractMatchingLines}
	 *                              describing the rules
	 *                              regarding which lines should be kept or removed in/from the {@link SourceResult}.
	 */
	private void processAbstractMatchingLines(final AbstractMatchingLines abstractMatchingLines) {
		if (isConsistentMatchingLinesInfo(abstractMatchingLines)) {
			final int columnIndex = abstractMatchingLines.getColumn() - 1;
			final List<String> abstractMatchingLinesValueList = abstractMatchingLines.getValueList();
			Set<String> valueSet = null;

			if (abstractMatchingLinesValueList != null) {
				valueSet = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
				valueSet.addAll(abstractMatchingLinesValueList);
			}

			final String regex = abstractMatchingLines.getRegExp();

			final Predicate<String> regexPredicate = regex != null && !regex.isEmpty()
				? getPredicate(regex, abstractMatchingLines)
				: null;

			final Predicate<String> valuePredicate = valueSet != null && !valueSet.isEmpty()
				? getPredicate(valueSet, abstractMatchingLines)
				: null;

			// If there are both a regex and a valueList, both are applied, one after the other.
			final List<List<String>> filteredTable = sourceResult.getTable()
				.stream()
				.filter(
					line -> columnIndex < line.size() &&
						(regexPredicate == null || regexPredicate.test(line.get(columnIndex))) &&
						(valuePredicate == null || valuePredicate.test(line.get(columnIndex)))
				)
				.collect(Collectors.toList());

			sourceResult.setTable(filteredTable);
		}
	}

	/**
	 * This method checks whether matching lines info is consistent
	 * @param abstractMatchingLines {@link AbstractMatchingLines} instance
	 * @return boolean
	 */
	private boolean isConsistentMatchingLinesInfo(AbstractMatchingLines abstractMatchingLines) {
		return (abstractMatchingLines != null &&
			abstractMatchingLines.getColumn() != null &&
			abstractMatchingLines.getColumn() > 0 &&
			sourceResult != null &&
			sourceResult.getTable() != null &&
			!sourceResult.getTable().isEmpty());
	}

	/**
	 * @param regex					The regular expression used to filter the lines in the {@link SourceResult}.
	 * @param abstractMatchingLines	The {@link AbstractMatchingLines}
	 *                              describing the rules
	 *                              regarding which lines should be kept or removed in/from the {@link SourceResult}.
	 *
	 * @return						A {@link Predicate},
	 * 								based on the given regular expression
	 * 								and the concrete type of the given {@link AbstractMatchingLines},
	 * 								that can be used to filter the lines in the {@link SourceResult}.
	 */
	private Predicate<String> getPredicate(final String regex, final AbstractMatchingLines abstractMatchingLines) {
		final Pattern pattern = Pattern.compile(regex, Pattern.CASE_INSENSITIVE);

		return abstractMatchingLines instanceof KeepOnlyMatchingLines
			? value -> pattern.matcher(value).find()
			: value -> !pattern.matcher(value).find();
	}

	/**
	 * @param valueSet				The set of values used to filter the lines in the {@link SourceResult}.
	 * @param abstractMatchingLines	The {@link AbstractMatchingLines}
	 *                              describing the rules
	 *                              regarding which lines should be kept or removed in/from the {@link SourceResult}.
	 *
	 * @return						A {@link Predicate},
	 * 								based on the given list of values
	 * 								and the concrete type of the given {@link AbstractMatchingLines},
	 * 								that can be used to filter the lines in the {@link SourceResult}.
	 */
	private Predicate<String> getPredicate(
		final Set<String> valueSet,
		final AbstractMatchingLines abstractMatchingLines
	) {
		return abstractMatchingLines instanceof KeepOnlyMatchingLines
			? value -> value != null && valueSet.contains(value)
			: value -> value != null && !valueSet.contains(value);
	}

	/**
	 * This method processes {@link Extract} compute
	 * @param extract {@link Extract} compute
	 */
	private void processExtract(final Extract extract) {
		Integer column = extract.getColumn();
		if (column == null || column < 1) {
			log.warn(
				"Hostname {} - The column number in Extract cannot be {}, the table remains unchanged.",
				hostname,
				column
			);
			return;
		}

		Integer subColumn = extract.getSubColumn();
		if (subColumn == null || subColumn < 1) {
			log.warn(
				"Hostname {} - The sub-column number in Extract cannot be {}, the table remains unchanged.",
				hostname,
				subColumn
			);
			return;
		}

		String subSeparators = extract.getSubSeparators();
		if (subSeparators == null || subSeparators.isEmpty()) {
			log.warn(
				"Hostname {} - The sub-columns separators in Extract cannot be null or empty, the table remains unchanged.",
				hostname
			);
			return;
		}

		int columnIndex = column - 1;

		String text;
		List<List<String>> resultTable = new ArrayList<>();
		List<String> resultRow;
		for (List<String> row : sourceResult.getTable()) {
			if (columnIndex >= row.size()) {
				log.warn("Hostname {} - Invalid column index: {}. The table remains unchanged.", hostname, column);
				return;
			}

			text = row.get(columnIndex);
			if (text == null) {
				log.warn("Hostname {} - Value at column {} cannot be null, the table remains unchanged.", hostname, column);
				return;
			}

			String extractedValue = PslUtils.nthArgf(text, String.valueOf(subColumn), subSeparators, null);

			resultRow = new ArrayList<>(row);
			resultRow.set(columnIndex, extractedValue);

			resultTable.add(resultRow);
		}

		sourceResult.setTable(resultTable);
	}

	private void processExtractPropertyFromWbemPath(final ExtractPropertyFromWbemPath extractPropertyFromWbemPath) {
		Integer columnIndex = extractPropertyFromWbemPath.getColumn();
		final String property = extractPropertyFromWbemPath.getProperty();

		if (columnIndex < 1) {
			log.warn(
				"Hostname {} - Arguments in Compute Operation (ExtractPropertyFromWbemPath) : {} are wrong, the table remains unchanged.",
				hostname,
				extractPropertyFromWbemPath
			);

			return;
		}

		columnIndex--;

		for (final List<String> line : sourceResult.getTable()) {
			if (columnIndex < line.size()) {
				final String columnValue = line.get(columnIndex);

				for (final String objectPath : columnValue.split(COMMA)) {
					// objectPath here should look like "<key>=<value>".
					final String[] splitedValue = objectPath.split("=", 2);

					final String key = splitedValue[0];
					/*
					 * The key we are looking for can either be like "<propertyName>" or "<systemName>.<propertyName>".
					 * So we add a dot at the beginning of the key and see if it ends with ".<propertyName>".
					 */
					if (
						key.length() >= property.length() &&
							".".concat(key).toLowerCase().endsWith(".".concat(property).toLowerCase())
					) {
						line.set(columnIndex, splitedValue[1].replace("\"", EMPTY).trim());
						break;
					}
				}
			}
		}
	}

	private void processHead(final Head head) {
		keepLines(head.getLines(), "Head", false);
	}

	/**
	 * Keeps the given number of lines of the table, the first ones or the last ones.
	 *
	 * @param lines       The number of lines to keep, as set in the compute.
	 * @param computeName The name of the compute, for the logs.
	 * @param last        Whether the last lines are kept rather than the first ones.
	 */
	private void keepLines(final String lines, final String computeName, final boolean last) {
		final Integer count = NumberHelper.parseInt(lines, null);
		if (count == null || count < 0) {
			log.warn(
				"Hostname {} - The number of lines in {} must be an integer, 0 or more, not {}. The table remains unchanged.",
				hostname,
				computeName,
				lines
			);
			return;
		}

		final List<List<String>> table = sourceResult.getTable();
		final int kept = Math.min(count, table.size());
		sourceResult.setTable(
			new ArrayList<>(last ? table.subList(table.size() - kept, table.size()) : table.subList(0, kept))
		);
	}

	/**
	 * Parses a value as an exact number: an integer or a decimal, negative or with an exponent (1.5E3).
	 *
	 * @param value The value to parse.
	 * @return The number, or null when the value is not a number.
	 */
	private static BigDecimal toExactNumber(final String value) {
		if (value == null) {
			return null;
		}
		try {
			return new BigDecimal(value.trim());
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/**
	 * The names that an awk compute of an object reads: the sources that ran before, and the object as
	 * {@link #OBJECT_INPUT_NAME}, which hides a source of that name.
	 *
	 * @param namedSources The sources, by name, or <code>null</code>
	 * @param object       The object
	 * @return the names
	 */
	private static Map<String, Object> withInput(final Map<String, Object> namedSources, final Object object) {
		final Map<String, Object> names = namedSources == null ? new HashMap<>() : new HashMap<>(namedSources);
		names.put(OBJECT_INPUT_NAME, object);
		return names;
	}

	/**
	 * Parses the text into an object. A text that does not parse fails the source.
	 *
	 * @param toObject The {@link ToObject} compute
	 */
	private void processToObject(final ToObject toObject) {
		if (sourceResult.getContentType() != ContentType.TEXT) {
			log.warn("Hostname {} - ToObject compute: not on a text, the result remains unchanged.", hostname);
			return;
		}
		sourceResult = SourceResult.parseObject("toObject compute", sourceResult.getText(), toObject.getFrom());
	}

	/**
	 * Turns the rows of the table, or the entries of the object, into a map of them by key. Of two rows or entries with
	 * the same key, the last one wins. An entry whose key has no value is left out.
	 *
	 * @param toMap The {@link ToMap} compute
	 */
	private void processToMap(final ToMap toMap) {
		if (toMap.getKeyColumns() != null) {
			sourceResult.setObject(AwkNames.tableValue(sourceResult.getTable(), toMap.getKeyColumns()));
			return;
		}
		final MappingExpression key = MappingExpression.of(toMap.getKey());
		final EntryEvaluator evaluator = new EntryEvaluator(
			telemetryManager,
			connectorId,
			ForEach.DEFAULT_ENTRY_NAME,
			List.of(key),
			namedSources
		);
		final Map<String, Object> map = new LinkedHashMap<>();
		int skipped = 0;
		String reason = null;
		for (final Entry entry : EntryEvaluator.entriesOf(sourceResult.getObject(), toMap.getEntries())) {
			evaluator.next(entry);
			try {
				map.put(evaluator.evaluateValue(key, true), entry.value());
			} catch (IllegalStateException e) {
				skipped++;
				reason = e.getMessage();
			}
		}
		if (skipped > 0) {
			log.warn(
				"Hostname {} - Compute [{}] of connector {}: {} entries have no key and are left out: {}.",
				hostname,
				String.format(LOG_COMPUTE_KEY_SUFFIX_TEMPLATE, sourceKey, this.index),
				connectorId,
				skipped,
				reason
			);
		}
		sourceResult.setObject(map);
	}

	/**
	 * This method processes Json2Csv compute
	 * @param json2csv {@link Json2Csv} instance
	 */
	private void processJson2Csv(final Json2Csv json2csv) {
		if (sourceResult.getContentType() == ContentType.TABLE) {
			log.warn("Hostname {} - Json2CSV compute on a table: nothing to parse, the table remains unchanged.", hostname);
			return;
		}

		if (isEmptyObject()) {
			// As an empty text: the source that gives the object failed, or its body is blank
			sourceResult.setTable(new ArrayList<>());
			return;
		}

		// An unconfigured parse gives no rows, like a failed one: the result is a table all the same
		final List<String> properties = json2csv.getProperties();
		if (properties == null) {
			log.warn(
				"Hostname {} - Json2CSV processor encountered null properties. As a result, the table is empty.",
				hostname
			);
			sourceResult.setTable(new ArrayList<>());
			return;
		}

		try {
			// A document that does not parse gives no rows: the result is a table all the same
			sourceResult.setTable(clientsExecutor.executeJson2Table(jsonInput(), json2csv.getEntryKey(), properties));
		} catch (Exception e) {
			logComputeError(
				connectorId,
				String.format(LOG_COMPUTE_KEY_SUFFIX_TEMPLATE, sourceKey, this.index),
				"Json2CSV",
				e,
				hostname
			);
			sourceResult.setTable(new ArrayList<>());
		}
	}

	private boolean isEmptyObject() {
		return sourceResult.getContentType() == ContentType.OBJECT && sourceResult.isEmpty();
	}

	/**
	 * The JSON document that a json2Table or a json2List reads: the text, or the object as JSON.
	 */
	private String jsonInput() {
		return sourceResult.getContentType() == ContentType.OBJECT ? sourceResult.asText() : sourceResult.getText();
	}

	/**
	 * Turns the JSON document into a table of two columns, the JFlat path of each leaf value and the value, whole. A
	 * document that does not parse, or that is not an object or an array, gives an empty table.
	 *
	 * @param json2List {@link Json2List} instance
	 */
	private void processJson2List(final Json2List json2List) {
		if (sourceResult.getContentType() == ContentType.TABLE) {
			log.warn("Hostname {} - Json2List compute on a table: nothing to parse, the table remains unchanged.", hostname);
			return;
		}

		try {
			sourceResult.setTable(jsonToList(jsonInput()));
		} catch (IOException | NumberFormatException e) {
			// The kind and the location only: the message of the parser quotes the document. A number whose exponent
			// overflows a BigDecimal throws a NumberFormatException
			log.warn(
				"Hostname {} - Json2List compute: the document does not read as a JSON object or array ({} {}). " +
					"The table is empty.",
				hostname,
				e.getClass().getSimpleName(),
				e instanceof JsonProcessingException jpe && jpe.getLocation() != null
					? jpe.getLocation().offsetDescription()
					: "no location"
			);
			sourceResult.setTable(new ArrayList<>());
		}
	}

	/**
	 * The leaf values of a JSON object or array, in document order: one row per value, its path in the JFlat syntax
	 * (<code>/key</code> for an object member, <code>[i]</code> for an array element) and the value as JFlat writes
	 * it (a string as is, a number as {@link BigDecimal#toString()}, <code>TRUE</code>, <code>FALSE</code>,
	 * <code>NULL</code>). An empty object or array has no row.
	 *
	 * @param json The JSON document
	 * @return The rows
	 * @throws IOException when the document does not parse or is not an object or an array
	 */
	public static List<List<String>> jsonToList(final String json) throws IOException {
		// Not JFlat's map of the document: that map is sorted ([10] before [2]) and case-insensitive (keys that
		// differ only in case collapse). This walk keeps the document order and every value.
		// ponytail: the whole document and its rows are in memory; stream the rows if documents get huge.
		final List<List<String>> rows = new ArrayList<>();
		try (JsonParser parser = JSON_FACTORY.createParser(json)) {
			final JsonToken first = parser.nextToken();
			if (first != JsonToken.START_OBJECT && first != JsonToken.START_ARRAY) {
				throw new JsonParseException(parser, "Not a JSON object or array");
			}
			// Stop when the root closes: what follows is ignored, as JFlat does. A truncated document throws.
			while (!parser.getParsingContext().inRoot()) {
				final String value = switch (parser.nextToken()) {
					case VALUE_STRING -> parser.getText();
					case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> parser.getDecimalValue().toString();
					case VALUE_TRUE -> "TRUE";
					case VALUE_FALSE -> "FALSE";
					case VALUE_NULL -> "NULL";
					default -> null;
				};
				if (value != null) {
					rows.add(new ArrayList<>(List.of(jflatPath(parser.getParsingContext()), value)));
				}
			}
		}
		return rows;
	}

	/**
	 * The JFlat path of the current value: <code>/key</code> for each object member, <code>[i]</code> for each array
	 * element, from the root (<code>/items[0]/name</code>, <code>[1][0]</code> in a root array).
	 *
	 * @param context The parsing context of the value
	 * @return The path
	 */
	private static String jflatPath(final JsonStreamContext context) {
		final StringBuilder path = new StringBuilder();
		for (JsonStreamContext c = context; !c.inRoot(); c = c.getParent()) {
			path.insert(0, c.inArray() ? "[" + c.getCurrentIndex() + "]" : "/" + c.getCurrentName());
		}
		return path.toString();
	}

	/**
	 * Log the given throwable
	 *
	 * @param connectorId   The identifier of the connector defining the compute
	 * @param computeKey    The key of the compute
	 * @param context       Additional information about the operation
	 * @param throwable     The caught throwable to log
	 */
	private static void logComputeError(
		final String connectorId,
		final String computeKey,
		final String context,
		final Throwable throwable,
		final String hostname
	) {
		if (log.isErrorEnabled()) {
			log.error(
				"Hostname {} - Compute Operation [{}] has failed. Context [{}]. Connector [{}]. Errors:\n{}\n",
				hostname,
				computeKey,
				context,
				connectorId,
				StringHelper.getStackMessages(throwable)
			);
		}

		if (log.isDebugEnabled()) {
			log.debug(
				String.format(
					"Hostname %s - Compute Operation [%s] has failed. Context [%s]. Connector [%s]. Stack trace:",
					hostname,
					computeKey,
					context,
					connectorId
				),
				throwable
			);
		}
	}

	private void processKeepColumns(final KeepColumns keepColumns) {
		List<Integer> columnNumbers = keepColumns.getColumnNumbers();

		if (columnNumbers == null || columnNumbers.isEmpty()) {
			log.warn(
				"Hostname {} - The column number list in KeepColumns cannot be null or empty. The table remains unchanged.",
				hostname
			);
			return;
		}

		List<List<String>> resultTable = new ArrayList<>();
		List<String> resultRow;
		columnNumbers = columnNumbers.stream().filter(Objects::nonNull).sorted().collect(Collectors.toList());
		for (List<String> row : sourceResult.getTable()) {
			resultRow = new ArrayList<>();
			for (Integer columnIndex : columnNumbers) {
				if (columnIndex < 1 || columnIndex > row.size()) {
					log.warn(
						"Hostname {} - Invalid index for a {}-sized row: {}. The table remains unchanged.",
						hostname,
						row.size(),
						columnIndex
					);

					return;
				}

				resultRow.add(row.get(columnIndex - 1));
			}

			resultTable.add(resultRow);
		}

		sourceResult.setTable(resultTable);
	}

	/**
	 * This method processes the {@link KeepOnlyMatchingLines} compute
	 * @param keepOnlyMatchingLines {@link KeepOnlyMatchingLines} instance
	 */
	private void processKeepOnlyMatchingLines(final KeepOnlyMatchingLines keepOnlyMatchingLines) {
		processAbstractMatchingLines(keepOnlyMatchingLines);
	}

	private void processPrepend(final Prepend prepend) {
		processAbstractConcat(prepend);
	}

	private void processMultiply(final Multiply multiply) {
		Integer columnIndex = multiply.getColumn();
		String operand2 = multiply.getValue();

		if (columnIndex == null || operand2 == null) {
			log.warn(
				"Hostname {} - Arguments in Compute Operation (Multiply) : {} are wrong, the table remains unchanged.",
				hostname,
				multiply
			);
			return;
		}

		if (columnIndex < 1) {
			log.warn(
				"Hostname {} - The index of the column to multiply cannot be < 1, the multiplication computation cannot be performed.",
				hostname
			);
			return;
		}

		performMathematicalOperation(multiply, columnIndex, operand2);
	}

	/**
	 * This method processes the {@link PerBitTranslation} compute
	 * @param perBitTranslation {@link PerBitTranslation} instance
	 */
	private void processPerBitTranslation(final PerBitTranslation perBitTranslation) {
		final ITranslationTable translationTable = perBitTranslation.getTranslationTable();
		if (translationTable == null) {
			log.warn(
				"Hostname {} - Translation Table is null, the array translate computation cannot be performed.",
				hostname
			);
			return;
		}

		final Map<String, String> translations = findTranslations(translationTable);

		if (translations == null) {
			log.warn(
				"Hostname {} - The Translation Map is null, the array translate computation cannot be performed.",
				hostname
			);
			return;
		}

		int columnIndex = perBitTranslation.getColumn() - 1;

		if (columnIndex < 0) {
			log.warn(
				"Hostname {} - The index of the column to translate cannot be < 1, the Per Bit Translation computation cannot be performed.",
				hostname
			);
			return;
		}
		final List<Integer> bitList = perBitTranslation.getBitList();

		for (List<String> line : sourceResult.getTable()) {
			// A cell without a value has nothing to translate
			if (columnIndex < line.size() && StringHelper.nonNullNonBlank(line.get(columnIndex))) {
				long valueToBeReplacedLong;

				try {
					// The integer value could be modified and converted to a double by a prior compute
					valueToBeReplacedLong = (long) Double.parseDouble(line.get(columnIndex));
				} catch (NumberFormatException e) {
					log.warn("Hostname {} - Data is not correctly formatted.", hostname);
					continue;
				}

				final String columnResult = bitList.stream()
					.map(bit -> String.format("%d,%d", bit, ((int) Math.pow(2, bit) & valueToBeReplacedLong) != 0 ? 1 : 0))
					.map(translations::get)
					.filter(value -> value != null && !value.isBlank())
					.collect(Collectors.joining(" - "));

				line.set(columnIndex, columnResult);
			}
		}
	}

	/**
	 * This method processes the replace compute operation.
	 *
	 * @param replace The replace object containing details of the operation.
	 */
	private void processReplace(final Replace replace) {
		final Integer columnToReplace = replace.getColumn();
		final String strToReplace = replace.getExistingValue();
		final String replacement = replace.getNewValue();

		if (strToReplace == null || replacement == null) {
			log.warn(
				"Hostname {} - Arguments in Compute Operation (Replace): {} are wrong, the table remains unchanged.",
				hostname,
				replace
			);
			return;
		}

		if (isContentTypeMismatch(columnToReplace, "Replace")) {
			return;
		}

		// No column: every occurrence in the whole text, the values taken literally (a text has no column)
		if (columnToReplace == null) {
			sourceResult.setText(sourceResult.getText().replace(strToReplace, replacement));
			return;
		}

		if (columnToReplace < 1) {
			log.warn(
				"Hostname {} - The index of the column to replace cannot be < 1, the replacement computation cannot be performed.",
				hostname
			);
			return;
		}

		final int columnIndex = columnToReplace - 1;

		// If replacement is like "$n", we replace the strToReplace by the content of the column n.
		if (COLUMN_PATTERN.matcher(replacement).matches()) {
			final int replacementColumnIndex = getColumnIndex(replacement);

			if (!sourceResult.getTable().isEmpty()) {
				// If strToReplace is like "$n", the strToReplace is actually the content of the column n.
				if (COLUMN_PATTERN.matcher(strToReplace).matches()) {
					final int strToReplaceColumnIndex = getColumnIndex(strToReplace);
					sourceResult.getTable().forEach(line -> {
						if (validateSizeAndIndices(line.size(), columnIndex, replacementColumnIndex, strToReplaceColumnIndex)) {
							line.set(
								columnIndex,
								line.get(columnIndex).replace(line.get(strToReplaceColumnIndex), line.get(replacementColumnIndex))
							);
						}
					});
				} else {
					sourceResult.getTable().forEach(line -> {
						if (validateSizeAndIndices(line.size(), columnIndex, replacementColumnIndex)) {
							line.set(columnIndex, line.get(columnIndex).replace(strToReplace, line.get(replacementColumnIndex)));
						}
					});
				}
			}
		} else {
			// If strToReplace is like "$n", the strToReplace is actually the content of the column n.
			if (COLUMN_PATTERN.matcher(strToReplace).matches()) {
				final int strToReplaceColumnIndex = getColumnIndex(strToReplace);
				if (!sourceResult.getTable().isEmpty()) {
					sourceResult.getTable().forEach(line -> {
						if (validateSizeAndIndices(line.size(), columnIndex, strToReplaceColumnIndex)) {
							line.set(columnIndex, line.get(columnIndex).replace(line.get(strToReplaceColumnIndex), replacement));
						}
					});
				}
			} else {
				sourceResult.getTable().forEach(line -> {
					if (validateSizeAndIndices(line.size(), columnIndex)) {
						line.set(columnIndex, line.get(columnIndex).replace(strToReplace, replacement));
					}
				});
			}
		}
	}

	/**
	 * Validates the size and index values of a collection.
	 *
	 * @param collectionSize The size of the collection.
	 * @param indices        The index values to be validated.
	 * @return {@code true} if all index values are within the bounds of the collection size, {@code false} otherwise.
	 */
	boolean validateSizeAndIndices(final int collectionSize, final int... indices) {
		for (int indexValue : indices) {
			if (indexValue < 0 || indexValue >= collectionSize) {
				return false;
			}
		}
		return true;
	}

	private void processSort(final Sort sort) {
		if (sort.getColumn() == null || sort.getColumn() < 1) {
			log.warn("Hostname {} - The column index in Sort must be 1 or more, the table remains unchanged.", hostname);
			return;
		}

		final int columnIndex = sort.getColumn() - 1;

		// The lines without the column, or without a number in a numeric sort, go last in their order, whatever the
		// direction
		final List<List<String>> sorted = new ArrayList<>();
		final List<List<String>> others = new ArrayList<>();
		for (final List<String> line : sourceResult.getTable()) {
			final String value = columnIndex < line.size() ? line.get(columnIndex) : null;
			if (sort.isNumeric() ? toExactNumber(value) != null : value != null) {
				sorted.add(line);
			} else {
				others.add(line);
			}
		}

		Comparator<String> comparator;
		if (sort.isNumeric()) {
			// Exact, unlike a double, which makes the 64-bit counters above 2^53 equal
			comparator = Comparator.comparing(ComputeProcessor::toExactNumber);
		} else if (sort.isIgnoreCase()) {
			comparator = String.CASE_INSENSITIVE_ORDER;
		} else {
			comparator = Comparator.naturalOrder();
		}
		if (sort.isDescending()) {
			comparator = comparator.reversed();
		}

		// List.sort is stable: the lines with equal values keep their order
		sorted.sort(Comparator.comparing(line -> line.get(columnIndex), comparator));
		sorted.addAll(others);

		sourceResult.setTable(sorted);
	}

	private void processAppend(final Append append) {
		processAbstractConcat(append);
	}

	private void processSubtract(final Subtract subtract) {
		Integer columnIndex = subtract.getColumn();
		String operand2 = subtract.getValue();

		if (columnIndex == null || operand2 == null) {
			log.warn(
				"Hostname {} - Arguments in Compute Operation (Subtract) : {} are wrong, the table remains unchanged.",
				hostname,
				subtract
			);
			return;
		}

		if (columnIndex < 1) {
			log.warn(
				"Hostname {} - The index of the column to add cannot be < 1, the addition computation cannot be performed.",
				hostname
			);
			return;
		}

		performMathematicalOperation(subtract, columnIndex, operand2);
	}

	private void processTail(final Tail tail) {
		keepLines(tail.getLines(), "Tail", true);
	}

	private void processSubstring(final Substring substring) {
		if (isContentTypeMismatch(substring.getColumn(), "Substring")) {
			return;
		}

		// No column: the substring of the whole text, with the start and the end of a cell (a text has no column to
		// read them from)
		if (substring.getColumn() == null) {
			final String text = sourceResult.getText();
			final Integer beginIndex = toSubstringIndex(substring.getStart());
			final Integer endIndex = toSubstringIndex(substring.getLength());
			if (checkSubstringArguments(beginIndex, endIndex, text.length())) {
				sourceResult.setText(text.substring(beginIndex - 1, endIndex));
			} else {
				log.warn("Hostname {} - The substring {} is not valid, the text remains unchanged.", hostname, substring);
			}
			return;
		}

		if (!checkSubstring(substring)) {
			log.warn("Hostname {} - The substring {} is not valid, the table remains unchanged.", hostname, substring);
			return;
		}

		final String start = substring.getStart();
		final String length = substring.getLength();

		final Integer startColumnIndex = getColumnIndex(start);
		if (!checkValueAndColumnIndexConsistency(start, startColumnIndex)) {
			log.warn("Hostname {} - Inconsistent substring start value {}, the table remains unchanged.", hostname, start);
			return;
		}

		final Integer lengthColumnIndex = getColumnIndex(length);
		if (!checkValueAndColumnIndexConsistency(length, lengthColumnIndex)) {
			log.warn("Hostname {} - Inconsistent substring length value {}, the table remains unchanged.", hostname, length);
			return;
		}

		performSubstring(substring.getColumn() - 1, start, startColumnIndex, length, lengthColumnIndex);
	}

	/**
	 * The start or the end of a substring on a text: a number, never a column reference.
	 *
	 * @param value The value as written
	 * @return the index, null when the value is not a number
	 */
	private static Integer toSubstringIndex(final String value) {
		return value != null && NUMBER_PATTERN.matcher(value).matches() ? transformToIntegerValue(value) : null;
	}

	/**
	 * Whether the compute and the result disagree: a compute without column needs a text, a compute with a column
	 * needs a table. A mismatch is logged, and the caller leaves the result unchanged.
	 *
	 * @param column  The column of the compute, null when it works on the whole text
	 * @param compute The name of the compute in the message
	 * @return whether the compute cannot run on the result
	 */
	private boolean isContentTypeMismatch(final Integer column, final String compute) {
		final ContentType type = sourceResult.getContentType();
		if (type != ContentType.OBJECT && (column == null) == (type == ContentType.TEXT)) {
			return false;
		}
		log.warn(
			"Hostname {} - Compute Operation ({}) {} on a {}, the result remains unchanged.",
			hostname,
			compute,
			column == null ? "without column" : "with a column",
			type.name().toLowerCase()
		);
		return true;
	}

	/**
	 * Check value and column index consistency. At least we need one data available
	 *
	 * @param value              The string value as a number
	 * @param foreignColumnIndex The index of the column already extracted from a value expected as <em>$index</em>
	 * @return <code>true</code> if data is consistent
	 */
	static boolean checkValueAndColumnIndexConsistency(final String value, final Integer foreignColumnIndex) {
		return foreignColumnIndex >= 0 || NUMBER_PATTERN.matcher(value).matches();
	}

	/**
	 * Check the given {@link Substring} instance
	 *
	 * @param substring The substring instance we wish to check
	 * @return true if the substring is valid
	 */
	static boolean checkSubstring(final Substring substring) {
		return substring != null && substring.getColumn() >= 1;
	}

	/**
	 * Perform a substring operation on the column identified by the given <code>columnIndex</code>
	 *
	 * @param columnIndex      The column number in the current {@link SourceResult}
	 * @param start            The begin index, inclusive and starts at 1
	 * @param startColumnIndex The column index, so that we extract the start index. If equals -1 then it is not used
	 * @param end              The ending index, exclusive
	 * @param endColumnIndex   The column index, so that we extract the length index. If equals -1 then it is not used
	 */
	void performSubstring(
		final int columnIndex,
		final String start,
		final int startColumnIndex,
		final String end,
		final int endColumnIndex
	) {
		final Function<ComputeValue, String> startFunction = getValueFunction(startColumnIndex);
		final Function<ComputeValue, String> endFunction = getValueFunction(endColumnIndex);

		sourceResult.getTable().forEach(row -> {
			if (columnIndex < row.size()) {
				final String columnValue = row.get(columnIndex);

				final Integer beginIndex = transformToIntegerValue(
					startFunction.apply(new ComputeValue(row, startColumnIndex, start))
				);

				final Integer endIndex = transformToIntegerValue(endFunction.apply(new ComputeValue(row, endColumnIndex, end)));

				if (checkSubstringArguments(beginIndex, endIndex, columnValue.length())) {
					// No need to put endIndex -1 as the String substring end index is exclusive
					// PSL substr(1,3) is equivalent to Java String substring(0, 3)
					row.set(columnIndex, columnValue.substring(beginIndex - 1, endIndex));
					return;
				}
				log.warn(
					"Hostname {} - Substring arguments are not valid: start={}, end={}," +
						" startColumnIndex={}, endColumnIndex={}," +
						" computed beginIndex={}, computed endIndex={}," +
						" row={}, columnValue={}",
					hostname,
					start,
					end,
					startColumnIndex,
					endColumnIndex,
					beginIndex,
					endIndex,
					row,
					columnValue
				);
			}

			log.warn("Hostname {} - Cannot perform substring on row {} on column index {}", hostname, row, columnIndex);
		});

	}

	/**
	 * Check the substring argument to avoid the {@link StringIndexOutOfBoundsException}
	 *
	 * @param begin  Starts from 1
	 * @param end    The end index of the string
	 * @param length The length of the {@link String}
	 * @return <code>true</code> if a {@link String} substring can be performed
	 */
	static boolean checkSubstringArguments(final Integer begin, final Integer end, final int length) {
		return begin != null && end != null && (begin - 1) >= 0 && (begin - 1) <= end && end <= length;
	}

	/**
	 * Return the right {@link Function} based on the <code>foreignColumnIndex</code>
	 *
	 * @param foreignColumnIndex The index of the column we wish to check so that we choose the right function to return
	 * @return {@link Function} used to get the value
	 */
	static Function<ComputeValue, String> getValueFunction(final int foreignColumnIndex) {
		return (foreignColumnIndex >= 0) ? GET_VALUE_FROM_ROW : GET_VALUE;
	}

	/**
	 * Transform the given {@link String} value to an {@link Integer} value
	 *
	 * @param value The value we wish to parse
	 * @return {@link Integer} value
	 */
	static Integer transformToIntegerValue(final String value) {
		final var d = NumberHelper.parseDouble(value, null);
		if (d != null) {
			return d.intValue();
		}
		return null;
	}

	@AllArgsConstructor
	private static class ComputeValue {

		@Getter
		private final List<String> row;

		@Getter
		private final int columnIndex;

		@Getter
		private final String value;
	}

	private void processTranslate(final Translate translate) {
		final ITranslationTable translationTable = translate.getTranslationTable();
		if (translationTable == null) {
			log.warn("Hostname {} - Translation Table is null, the translate computation cannot be performed.", hostname);
			return;
		}

		final Map<String, String> translations = findTranslations(translationTable);

		if (translations == null) {
			log.warn("Hostname {} - The Translation Map is null, the translate computation cannot be performed.", hostname);
			return;
		}

		int columnIndex = translate.getColumn() - 1;
		if (columnIndex < 0) {
			log.warn(
				"Hostname {} - The index of the column to translate cannot be < 1, the translate computation cannot be performed.",
				hostname
			);
			return;
		}

		final String defaultTranslation = translations.get(DEFAULT);

		for (List<String> line : sourceResult.getTable()) {
			if (columnIndex < line.size()) {
				final String valueToBeReplaced = line.get(columnIndex).toLowerCase();
				final String newValue = translations.getOrDefault(valueToBeReplaced, defaultTranslation);

				if (newValue != null) {
					line.set(columnIndex, newValue);
				} else {
					log.warn(
						"Hostname {} - The Translation Map {} does not contain the following value {} or default.",
						hostname,
						translationTable,
						valueToBeReplaced
					);
				}
			}
		}
	}

	/**
	 * Converts the text into a table: one row per line, split on the separator by
	 * {@link SourceResult#textToTable(String, String)} (what {@link SourceResult#asTable()} does with <code>;</code>),
	 * after the line filters and before the column selection of the compute (the <code>commandLine</code> semantics).
	 * A table is already a table: it remains unchanged, unless the compute filters lines, selects columns or sets a
	 * separator, which then apply to {@link SourceResult#asText()} as they did to the legacy raw text of a table.
	 *
	 * @param toTable The {@link ToTable} compute
	 */
	private void processToTable(final ToTable toTable) {
		final boolean hasOptions = toTable.getKeep() != null ||
			toTable.getExclude() != null ||
			toTable.getSelectColumns() != null ||
			!SourceResult.DEFAULT_SEPARATOR.equals(toTable.getSeparator());
		if (sourceResult.getContentType() == ContentType.TABLE && !hasOptions) {
			log.debug("Hostname {} - Compute Operation (ToTable) on a table: the table remains unchanged.", hostname);
			return;
		}

		if (sourceResult.getContentType() == ContentType.OBJECT) {
			// Refused at load: a compute before this one left the object as it was
			sourceResult = SourceResult.failed("toTable: the result is an object");
			return;
		}

		// A table with line filters or a column selection is read as its text, as the legacy toTable read the raw
		// text of a table. The text has LF line endings: the result does not depend on the host
		final List<String> filteredLines = FilterResultHelper.filterLines(
			SourceResult.lineToList(sourceResult.asText(), NEW_LINE),
			null,
			null,
			toTable.getExclude(),
			toTable.getKeep()
		);
		final List<int[]> columns = columnRanges(toTable.getSelectColumns());

		// A blank line, or a line of blank separators only, gives no row; a line whose selected columns are all
		// absent gives empty cells
		final List<List<String>> table = SourceResult.textToTable(
			String.join(NEW_LINE, filteredLines),
			toTable.getSeparator()
		);
		sourceResult.setTable(
			columns == null
				? table
				: table.stream().map(cells -> selectCells(cells, columns)).collect(Collectors.toCollection(ArrayList::new))
		);
	}

	/**
	 * Parses a column selection such as <code>[ 1, 3-5, 8- ]</code> into 1-based ranges.
	 *
	 * @param selectColumns The selection, null or empty for every column
	 * @return the ranges as <code>{from, to}</code> pairs, <code>to</code> being {@link #OPEN_RANGE} for an open
	 *         range, or null for every column; a range ending at 0 or below selects nothing
	 */
	static List<int[]> columnRanges(final List<String> selectColumns) {
		if (selectColumns == null || selectColumns.isEmpty()) {
			return null;
		}
		final List<int[]> ranges = new ArrayList<>();
		for (final String item : selectColumns) {
			final String token = item.replaceAll("\\s+", EMPTY);
			if (token.isEmpty()) {
				continue;
			}
			final int dash = token.indexOf('-');
			try {
				if (dash < 0) {
					final int column = Integer.parseInt(token);
					ranges.add(new int[] { column, column });
				} else {
					final int from = dash == 0 ? 1 : Integer.parseInt(token.substring(0, dash));
					final int to = dash == token.length() - 1 ? OPEN_RANGE : Integer.parseInt(token.substring(dash + 1));
					ranges.add(new int[] { from, to });
				}
			} catch (NumberFormatException e) {
				log.warn("Invalid column selection {}: {} is ignored.", selectColumns, token);
			}
		}
		return ranges;
	}

	/**
	 * The most cells a closed range of a <code>toTable</code> selection can pad with: a range such as
	 * <code>1-2147483647</code> must not materialize billions of empty cells. The cells present are always kept.
	 */
	static final int MAX_RANGE_PADDING = 1000;

	/**
	 * The end of an open range such as <code>3-</code>: distinct from any column number, 0 included.
	 */
	private static final int OPEN_RANGE = -1;

	/**
	 * Keeps the cells of the selected columns, in selection order: an absent column of a closed range gives an empty
	 * cell (at most {@link #MAX_RANGE_PADDING} cells past the ones present), an open range stops at the last cell.
	 */
	private static List<String> selectCells(final List<String> cells, final List<int[]> ranges) {
		final List<String> selected = new ArrayList<>();
		for (final int[] range : ranges) {
			final int from = Math.max(range[0], 1);
			final int to = range[1] == OPEN_RANGE
				? cells.size()
				: (int) Math.min(range[1], Math.max(cells.size(), (long) from + MAX_RANGE_PADDING - 1));
			// A long counter: a range ending at Integer.MAX_VALUE must not wrap around
			for (long column = from; column <= to; column++) {
				selected.add(column <= cells.size() ? cells.get((int) column - 1) : EMPTY);
			}
		}
		return selected;
	}

	/**
	 * Converts the table into text with {@link SourceResult#asText()}: one line per row, cells joined with
	 * <code>;</code> and a trailing <code>;</code>, a <code>;</code> inside a cell replaced by <code>,</code> (what
	 * the <code>awk</code> compute read from a table so far), never a CRLF. A text remains unchanged.
	 *
	 * @param toText The {@link ToText} compute
	 */
	private void processToText(final ToText toText) {
		sourceResult.setText(sourceResult.asText());
	}

	/**
	 * Inserts a column at the given 1-based position in every row. The value is a literal where <code>$n</code> is
	 * replaced by the content of column <em>n</em> of the row (an absent column gives an empty string). A row
	 * shorter than <em>column - 1</em> is padded with empty cells first, so the new cell always lands at
	 * <em>column</em> (an awk whose last printed field is empty gives such rows). A row that would need more than
	 * {@value #MAX_RANGE_PADDING} empty cells is left unchanged (a mistyped column).
	 *
	 * @param insertColumn The {@link InsertColumn} compute
	 */
	private void processInsertColumn(final InsertColumn insertColumn) {
		final Integer column = insertColumn.getColumn();
		final String value = insertColumn.getValue();
		if (column == null || column < 1 || value == null) {
			log.warn(
				"Hostname {} - Arguments in Compute Operation (InsertColumn): {} are wrong, the table remains unchanged.",
				hostname,
				insertColumn
			);
			return;
		}
		final int columnIndex = column - 1;
		// Fresh rows: a source may hand out fixed-size rows (Arrays.asList)
		final List<List<String>> table = new ArrayList<>();
		boolean tooFar = false;
		for (final List<String> original : sourceResult.getTable()) {
			final List<String> row = new ArrayList<>(original);
			table.add(row);
			// More than MAX_RANGE_PADDING missing cells is a mistake in the connector (a mistyped column): padding up to
			// it would exhaust the memory, so the row is left unchanged
			if (columnIndex - row.size() > MAX_RANGE_PADDING) {
				tooFar = true;
				continue;
			}
			// A short row (its trailing empty cells dropped by a split) gets empty cells up to the new column
			while (row.size() < columnIndex) {
				row.add(EMPTY);
			}
			final Matcher matcher = COLUMN_REFERENCE_PATTERN.matcher(value);
			final StringBuilder resolved = new StringBuilder();
			while (matcher.find()) {
				// An absent column (a number too large for an int included), or a null cell, is an empty value
				String cell = null;
				try {
					final int referenced = Integer.parseInt(matcher.group(1)) - 1;
					cell = referenced < row.size() ? row.get(referenced) : null;
				} catch (NumberFormatException e) {
					cell = null;
				}
				matcher.appendReplacement(resolved, Matcher.quoteReplacement(cell == null ? EMPTY : cell));
			}
			matcher.appendTail(resolved);
			row.add(columnIndex, resolved.toString());
		}
		if (tooFar) {
			log.warn(
				"Hostname {} - Compute Operation (InsertColumn) {}: column {} is more than {} cells past some rows, which remain unchanged.",
				hostname,
				insertColumn,
				column,
				MAX_RANGE_PADDING
			);
		}
		sourceResult.setTable(table);
	}

	/**
	 * This method processes {@link Xml2Csv} compute
	 *
	 * @param xml2csv {@link Xml2Csv} instance
	 */
	private void processXml2Csv(final Xml2Csv xml2csv) {
		if (sourceResult.getContentType() == ContentType.TABLE) {
			log.warn("Hostname {} - Xml2Csv compute on a table: nothing to parse, the table remains unchanged.", hostname);
			return;
		}

		try {
			final List<List<String>> xmlResult = clientsExecutor.executeXmlParsing(
				sourceResult.getText(),
				xml2csv.getProperties(),
				xml2csv.getRecordTag()
			);

			// A document that does not parse gives no rows: the result is a table all the same
			sourceResult.setTable(xmlResult == null ? new ArrayList<>() : xmlResult);
		} catch (Exception e) {
			logComputeError(
				connectorId,
				String.format(LOG_COMPUTE_KEY_SUFFIX_TEMPLATE, sourceKey, this.index),
				"Xml2Csv",
				e,
				hostname
			);
			sourceResult.setTable(new ArrayList<>());
		}
	}

	/**
	 * Perform a mathematical computation (add, subtract, multiply or divide) on a given column in the sourceResult
	 * Check if the operand2 is a reference to a column or a raw value
	 * @param computeOperation The compute operation must be one of : Add, Subtract, Multiply, Divide.
	 * @param column           Column to be changed
	 * @param operand2         Can be a reference to another column or a raw value
	 */
	private void performMathematicalOperation(
		final Compute computeOperation,
		final Integer column,
		final String operand2
	) {
		if (!MATH_FUNCTIONS_MAP.containsKey(computeOperation.getClass())) {
			log.warn("Hostname {} - The compute operation must be one of : Add, Subtract, Multiply, Divide.", hostname);
			return;
		}

		Integer columnIndex = column - 1;
		int operandByIndex = -1;

		Matcher matcher = COLUMN_PATTERN.matcher(operand2);
		if (matcher.matches()) {
			try {
				operandByIndex = Integer.parseInt(matcher.group(1)) - 1;
				if (operandByIndex < 0) {
					log.warn(
						"Hostname {} - The operand2 column index cannot be < 1, the {} computation cannot be performed, the table remains unchanged.",
						hostname,
						computeOperation.getClass()
					);
					return;
				}
			} catch (NumberFormatException e) {
				log.warn(
					"Hostname {} - NumberFormatException: {} is not a correct operand2 for {}, the table remains unchanged.",
					hostname,
					operand2,
					computeOperation
				);
				log.debug("Hostname {} - Stack trace:", hostname, e);
				return;
			}
		} else if (!NumberHelper.isNumeric(operand2)) {
			log.warn("Hostname {} - operand2 is not a number: {}, the table remains unchanged.", hostname, operand2);
			return;
		}

		performMathComputeOnTable(computeOperation, columnIndex, operand2, operandByIndex);
	}

	/**
	 * Execute the computational operation (Add, Subtract, Divide or Multiply) on each row of the tableSource.
	 *
	 * @param computeOperation The {@link Compute} operation that should be performed.
	 * @param columnIndex      The index of the column on which the operation should be performed.
	 * @param operand2         The second operand of the operation.
	 * @param operand2Index    The column holding the value of the second operand in the {@link SourceResult}.
	 */
	private void performMathComputeOnTable(
		final Compute computeOperation,
		final Integer columnIndex,
		final String operand2,
		final int operand2Index
	) {
		for (List<String> line : sourceResult.getTable()) {
			performMathComputeOnLine(computeOperation, columnIndex, operand2, operand2Index, line);
		}

	}

	/**
	 * @param computeOperation The {@link Compute} operation that should be performed.
	 * @param columnIndex      The index of the column on which the operation should be performed.
	 * @param operand2         The second operand of the operation.
	 * @param operand2Index	   The column holding the value of the second operand in the {@link SourceResult}.
	 * @param line             The line that is being processed.
	 */
	private void performMathComputeOnLine(
		final Compute computeOperation,
		final Integer columnIndex,
		final String operand2,
		final int operand2Index,
		final List<String> line
	) {
		if (columnIndex < line.size()) {
			String operand1 = line.get(columnIndex);
			// A null cell (a SQL NULL) is left unchanged, like a blank one
			if (StringHelper.nonNullNonBlank(operand1)) {
				if (operand2Index != -1) {
					if (operand2Index < line.size()) {
						performMathComputeOnLine(computeOperation.getClass(), columnIndex, line, operand1, line.get(operand2Index));
					}
				} else {
					performMathComputeOnLine(computeOperation.getClass(), columnIndex, line, operand1, operand2);
				}
			}
		}
	}

	/**
	 * Given two operands, perform an addition, subtraction, multiplication or division
	 * and modify the given line on the given columnIndex.
	 *
	 * @param computeOperation The {@link Compute} operation that should be performed.
	 * @param columnIndex      The index of the column on which the operation should be performed.
	 * @param line             The row of the {@link SourceResult} that is being operated on.
	 * @param operand1         The first operand of the operation.
	 * @param operand2         The second operand of the operation.
	 */
	private void performMathComputeOnLine(
		final Class<? extends Compute> computeOperation,
		final Integer columnIndex,
		final List<String> line,
		final String operand1,
		final String operand2
	) {
		if (!StringHelper.nonNullNonBlank(operand1) || !StringHelper.nonNullNonBlank(operand2)) {
			return;
		}

		try {
			if (MATH_FUNCTIONS_MAP.containsKey(computeOperation)) {
				String resultFunction = MATH_FUNCTIONS_MAP.get(computeOperation).apply(operand1, operand2);
				if (resultFunction != null) {
					line.set(columnIndex, resultFunction);
				}
			}
		} catch (NumberFormatException e) {
			log.warn(
				"Hostname {} - There is a NumberFormatException on operand 1: {} or the operand 2: {}.",
				hostname,
				operand1,
				operand2
			);
			log.debug("Hostname {} - Stack trace:", hostname, e);
		}
	}

	/**
	 * Get the column index for the given value
	 *
	 * @param value The value we wish to parse
	 * @return {@link Integer} value or -1 if value is not in the column pattern format
	 */
	static Integer getColumnIndex(final String value) {
		final Matcher matcher = COLUMN_PATTERN.matcher(value);
		return matcher.matches() ? Integer.parseInt(matcher.group(1)) - 1 : -1;
	}

	/**
	 * Process the Prepend and Append Computes
	 * @param abstractConcat
	 */
	private void processAbstractConcat(final AbstractConcat abstractConcat) {
		if (abstractConcat.getValue() != null && sourceResult != null) {
			if (isContentTypeMismatch(abstractConcat.getColumn(), abstractConcat.getClass().getSimpleName())) {
				return;
			}

			// No column: the value before or after the whole text, taken literally (a text has no column)
			if (abstractConcat.getColumn() == null) {
				final String text = sourceResult.getText();
				final String value = abstractConcat.getValue();
				sourceResult.setText(abstractConcat instanceof Prepend ? value.concat(text) : text.concat(value));
				return;
			}
		}

		boolean firstChecks = abstractConcat != null &&
			abstractConcat.getValue() != null &&
			abstractConcat.getColumn() != null &&
			abstractConcat.getColumn() > 0 &&
			sourceResult != null &&
			sourceResult.getTable() != null &&
			!sourceResult.getTable().isEmpty();

		if (firstChecks) {
			// Case 1 : concatenation with an exiting column
			if (abstractConcat.getColumn() <= sourceResult.getTable().get(0).size()) {
				int columnIndex = abstractConcat.getColumn() - 1;
				String concatString = abstractConcat.getValue();

				// If abstractConcat.getValue() is like "$n",
				// we concat the column n instead of abstractConcat.getString()
				Matcher matcher = COLUMN_PATTERN.matcher(concatString);
				if (matcher.matches()) {
					int concatColumnIndex = Integer.parseInt(matcher.group(1)) - 1;
					sourceResult.getTable().forEach(line -> concatColumns(line, columnIndex, concatColumnIndex, abstractConcat));
				} else {
					sourceResult.getTable().forEach(line -> concatString(line, columnIndex, abstractConcat));
				}
			} else if (abstractConcat.getColumn() == sourceResult.getTable().get(0).size() + 1) {
				// Case 2 : concatenation with non existing column

				// add at the end of the list (or at the beginning if the list is empty)
				sourceResult.getTable().forEach(line -> line.add(abstractConcat.getValue()));
			}
		}
	}

	/**
	 * Concatenates the values at <i>columnIndex</i> and <i>concatColumnIndex</i> on the given line,
	 * and stores the result at <i>columnIndex</i>.<br>
	 *
	 * Whether the value at <i>concatColumnIndex</i> goes to the left or to the right of the value at <i>columnIndex</i>
	 * depends on the type of the given {@link AbstractConcat}.
	 *
	 * @param line				The line on which the concatenation will be performed.
	 * @param columnIndex		The index of the column
	 *                          holding the value that should be concatenated to the value at <i>concatColumnIndex</i>.
	 *                          The result will be stored at <i>columnIndex</i>.
	 * @param concatColumnIndex	The index of the column
	 *                          holding the value that should be concatenated to the value at <i>columnIndex</i>.
	 * @param abstractConcat	The {@link AbstractConcat} used to determine
	 *                          whether the concatenation should be a left concatenation or a right concatenation.
	 */
	private void concatColumns(
		final List<String> line,
		final int columnIndex,
		final int concatColumnIndex,
		final AbstractConcat abstractConcat
	) {
		// Avoid the IndexOutOfBoundsException
		if (!validateSizeAndIndices(line.size(), concatColumnIndex, columnIndex)) {
			return;
		}

		final String result = abstractConcat instanceof Prepend
			? line.get(concatColumnIndex).concat(line.get(columnIndex))
			: line.get(columnIndex).concat(line.get(concatColumnIndex));

		line.set(columnIndex, result);
	}

	/**
	 * Concatenates the value at <i>columnIndex</i> on the given line
	 * with the given {@link AbstractConcat}'s <i>getString()</i> value,
	 * and stores the result at <i>columnIndex</i>.<br>
	 *
	 * Whether {@link AbstractConcat#toString()} ()} goes to the left or to the right of the value at <i>columnIndex</i>
	 * depends on the type of {@link AbstractConcat}.
	 *
	 * @param line				The line on which the concatenation will be performed.
	 * @param columnIndex		The index of the column
	 *                          holding the value that should be concatenated to {@link AbstractConcat#toString()} ()}.
	 *                          The result will be stored at <i>columnIndex</i>.
	 * @param abstractConcat	The {@link AbstractConcat} used to determine
	 *                          whether the concatenation should be a left concatenation or a right concatenation.
	 */
	private void concatString(final List<String> line, final int columnIndex, final AbstractConcat abstractConcat) {
		// Avoid the IndexOutOfBoundsException
		if (!validateSizeAndIndices(line.size(), columnIndex)) {
			return;
		}

		String concatValue = abstractConcat.getValue();
		Matcher matcher = COLUMN_REFERENCE_PATTERN.matcher(concatValue);

		while (matcher.find()) {
			int concatColumnIndex = Integer.parseInt(matcher.group(1)) - 1;

			concatValue = concatValue.replace(matcher.group(0), line.get(concatColumnIndex));
		}

		final String result = abstractConcat instanceof Prepend
			? concatValue.concat(line.get(columnIndex))
			: line.get(columnIndex).concat(concatValue);

		line.set(columnIndex, result);
	}

	/**
	 * Find the translation map associated with the {@link ITranslationTable} in parameter.
	 *
	 * @param translation The translation table to find translations for.
	 * @return The translation map if found, otherwise null.
	 */
	public Map<String, String> findTranslations(final ITranslationTable translation) {
		// In case of a ReferenceTranslationTable, we try to find its TranslationTable in the connector if the translations Map has not already been found.
		// In case of an InLineTranslationTable, the Map retrieved through translationTable.getTranslations()
		if (translation instanceof ReferenceTranslationTable referenceTranslationTable) {
			final Connector connector = telemetryManager.getConnectorStore().getStore().get(connectorId);
			if (connector != null && connector.getTranslations() != null) {
				final TranslationTable translationTable = connector.getTranslations()
					.get(referenceTranslationTable.getTableId());
				if (translationTable == null) {
					return null;
				}
				return translationTable.getTranslations();
			}
		}

		return ((TranslationTable) translation).getTranslations();
	}
}
