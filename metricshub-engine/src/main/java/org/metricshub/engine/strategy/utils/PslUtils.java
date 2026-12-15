package org.metricshub.engine.strategy.utils;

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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.EMPTY;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.WHITE_SPACE;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.strategy.source.SourceResult;

/**
 * Utility class for the PSL (PATROL Script Language) functions used by the connectors:
 * ntharg, nthargf and the extended JSON format.
 */
@Slf4j
public class PslUtils {

	// Private constructor to prevent instantiation of PslUtils
	private PslUtils() {}

	/**
	 * Converts an entry and its result into an extended JSON format:
	 * 	{
	 * 		"Entry":{
	 * 			"Column(1)":"&lt;1st field value&gt;",
	 * 	    	"Column(2)":"&lt;2nd field value&gt;",
	 * 			"Column(3)":"&lt;3rd field value&gt;",
	 * 			"Value":&lt;result&gt; &lt;- Result must be properly formatted (either "result" or {"property":"value"}
	 * 		}
	 * 	}
	 *
	 * @param row The row of values as a List.
	 * @param tableResult The output returned by the SourceVisitor.
	 * @return String value
	 */
	public static String formatExtendedJSON(@NonNull List<String> row, @NonNull SourceResult tableResult)
		throws IllegalArgumentException {
		if (row.isEmpty()) {
			log.error("formatExtendedJSON received an empty row of values. Returning empty string.");
			return EMPTY;
		}

		final String text = tableResult.asText();
		if (text.isEmpty()) {
			log.error("formatExtendedJSON received Empty SourceResult data {}. Returning empty string.", tableResult);
			return EMPTY;
		}

		StringBuilder jsonContent = new StringBuilder();
		jsonContent.append("{\n\"Entry\":{\n");

		int i = 1;

		for (String value : row) {
			final String normalizedValue = value == null ? EMPTY : value;
			jsonContent.append("\"Column(").append(i).append(")\":\"").append(normalizedValue).append("\",\n");
			i++;
		}

		jsonContent.append("\"Value\":").append(text).append("\n}\n}");

		return jsonContent.toString();
	}

	/**
	 * Extracts and formats the nth group in the given text based on the specified columns, separators, and result separator.
	 *
	 * @param text              The text that should be parsed.
	 * @param selectColumns     The list/range(s) of columns that should be extracted from the text.
	 * @param separators        The set of characters used to split the given text.
	 * @param resultSeparator   The separator used to join the resulting elements.
	 * @return                  The nth group in the given text,
	 *                          formatted according to the given separators and column numbers.
	 */
	public static String nthArgf(String text, String selectColumns, String separators, String resultSeparator) {
		return nthArgCommon(text, selectColumns, separators, resultSeparator, false);
	}

	/**
	 * Extracts and formats the nth group in the given text based on the specified columns, separators, and result separator.
	 *
	 * @param text              The text that should be parsed.
	 * @param selectColumns     The list/range(s) of columns that should be extracted from the text.
	 * @param separators        The set of characters used to split the given text.
	 * @param resultSeparator   The separator used to join the resulting elements.
	 * @return                  The nth group in the given text,
	 *                          formatted according to the given separators and column numbers.
	 */
	public static String nthArg(String text, String selectColumns, String separators, String resultSeparator) {
		return nthArgCommon(text, selectColumns, separators, resultSeparator, true);
	}

	/**
	 * @param text				The text that should be parsed.
	 * @param selectColumns		The list/range(s) of columns that should be extracted from the text.
	 * @param separators		The set of characters used to split the given text.
	 * @param resultSeparator	The separator used to join the resulting elements.
	 * @param isNthArg			Indicates whether an <em>nthArg</em> operation should be performed
	 *                          (as opposed to a <em>nthArgf</em> operation).
	 *
	 * @return					The nth group in the given text,
	 * 							as formatted according to the given separators and column numbers.
	 */
	private static String nthArgCommon(
		String text,
		final String selectColumns,
		final String separators,
		String resultSeparator,
		final boolean isNthArg
	) {
		// If any arg is null, then return empty String
		if (
			text == null ||
				selectColumns == null ||
				separators == null ||
				text.isEmpty() ||
				selectColumns.isEmpty() ||
				separators.isEmpty()
		) {
			return "";
		}

		// Replace special chars with their literal equivalents
		final String separatorsRegExp = String.format(
			"[%s]",
			separators.replaceAll("([()\\[\\]{}\\\\^\\-$|?*+.])", "\\\\$1")
		);

		if (isNthArg) {
			// Remove redundant separators
			text = text.replaceAll(String.format("(%s)(%s)+", separatorsRegExp, separatorsRegExp), "$1");
			// Remove leading separators
			text = text.replaceAll("^" + separatorsRegExp + "+", "");
		}

		// Check the result separator
		if (resultSeparator == null) {
			resultSeparator = WHITE_SPACE;
		}

		// The list holding the final result
		final List<String> finalResult = new ArrayList<>();

		// Split the text value using the new line separator
		final String[] textArray = text.split(NEW_LINE);
		for (String line : textArray) {
			processText(line, selectColumns, separatorsRegExp, resultSeparator, finalResult, isNthArg);
		}

		// Alright, we did it!
		return finalResult.stream().collect(Collectors.joining(resultSeparator));
	}

	/**
	 * Process the given text value and update the finalResult {@link List}
	 *
	 * @param text             The text we wish to process
	 * @param selectColumns    The columns to select. E.g. <em>1-2</em> <em>1,2,3</em> <em>1-</em> <em>-4</em>
	 * @param separatorsRegExp The separator used to split the text value
	 * @param resultSeparator  The separator of the final result
	 * @param finalResult      The final result as {@link List}
	 * @param isNthArg         Indicate whether we want ntharg or nthargf.
	 */
	static void processText(
		final String text,
		final String selectColumns,
		final String separatorsRegExp,
		final String resultSeparator,
		final List<String> finalResult,
		final boolean isNthArg
	) {
		// Split the input text into a String array thanks to the separatorsRegExp
		final String[] splitText = text.split(separatorsRegExp, -1);

		// The user can specify several columns.
		// Split the selectColumns into an array too.
		final String[] columnsArray = selectColumns.split(",");

		// So, for each columns group requested
		String result = null;
		int[] columnsRange;
		int fromColumnNumber;
		int toColumnNumber;
		for (final String columns : columnsArray) {
			// Get the columns range
			columnsRange = getColumnsRange(columns, splitText.length);
			fromColumnNumber = columnsRange[0];
			toColumnNumber = columnsRange[1];

			// If we have valid fromColumnNumber and toColumnNumber, then retrieve these columns
			// which are actually items in the splitText array
			if (fromColumnNumber > 0 && fromColumnNumber <= toColumnNumber) {
				result = Arrays.stream(splitText, fromColumnNumber - 1, toColumnNumber)
					.filter(value -> !isNthArg || !value.trim().isEmpty())
					.collect(Collectors.joining(resultSeparator));

				finalResult.add(result);
			}
		}
	}

	/**
	 * @param columns       The {@link String} denoting the range of columns, in one of the following forms:
	 *                      "m-n", "m-" or "-n".
	 * @param columnCount	The total number of columns.
	 *
	 * @return				A 2-element array A with:
	 * 						<ul>
	 * 							<li>A[0] being the start of the range, inclusive</li>
	 * 							<li>A[1] being the end of the range, inclusive</li>
	 * 						</ul>
	 */
	private static int[] getColumnsRange(final String columns, final int columnCount) {
		int fromColumnNumber;
		int toColumnNumber;

		try {
			final int dashIndex = columns.indexOf("-");
			final int columnsLength = columns.length();

			// If it is a simple number, we'll retrieve only that column number
			if (dashIndex == -1) {
				fromColumnNumber = Integer.parseInt(columns);
				toColumnNumber = fromColumnNumber;
			} else if (dashIndex == 0) {
				// If it is "-n", then we'll retrieve all columns til number n
				fromColumnNumber = 1;
				toColumnNumber = Integer.parseInt(columns.substring(1));
			} else if (dashIndex == columnsLength - 1) {
				// If it is "n-", then we'll retrieve all columns starting from n
				fromColumnNumber = Integer.parseInt(columns.substring(0, columnsLength - 1));
				toColumnNumber = columnCount;
			} else {
				// Else, if it is "m-n", we'll retrieve all columns starting from m til n
				fromColumnNumber = Integer.parseInt(columns.substring(0, dashIndex));
				toColumnNumber = Integer.parseInt(columns.substring(dashIndex + 1));
				if (toColumnNumber > columnCount) {
					toColumnNumber = columnCount;
				}
			}

			if (fromColumnNumber > columnCount || toColumnNumber > columnCount) {
				log.warn(
					"getColumnRange: Invalid range for a {}-length array: [{}-{}].",
					columnCount,
					fromColumnNumber,
					toColumnNumber
				);

				fromColumnNumber = 0;
				toColumnNumber = 0;
			}
		} catch (NumberFormatException e) {
			log.warn("getColumnRange: Could not determine the range denoted by {}: {}.", columns, e.getMessage());

			fromColumnNumber = 0;
			toColumnNumber = 0;
		}

		return new int[] { fromColumnNumber, toColumnNumber };
	}
}
