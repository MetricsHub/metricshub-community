package org.metricshub.engine.awk;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;

import io.jawk.Awk;
import io.jawk.AwkExpression;
import io.jawk.AwkProgram;
import io.jawk.ExitException;
import io.jawk.SandboxedAwk;
import io.jawk.backend.AVM;
import io.jawk.ext.GawkExtension;
import io.jawk.ext.JawkExtension;
import io.jawk.jrt.AwkSink;
import io.jawk.jrt.InputSource;
import io.jawk.util.AwkSettings;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.telemetry.HostProperties;

/**
 * Utility class for executing AWK scripts and expressions.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class AwkExecutor {

	/**
	 * The gawk functions of every engine: a new instance would look up its functions again (about 130 µs an engine),
	 * and its state is thread-safe
	 */
	private static final GawkExtension GAWK = new GawkExtension();

	/**
	 * Standard Jawk instance, with the MetricsHub utility extension and the gawk functions
	 */
	private static final Awk AWK_PLUS_UTILITY = newAwk(null);

	/**
	 * The field separator of the expression evaluation, which also joins the cells of the row in <code>$0</code>
	 */
	private static final String EVAL_FIELD_SEPARATOR = ";";

	/**
	 * Jawk instance dedicated to expression evaluation, where the record is a table row
	 */
	private static final Awk AWK_FOR_EVAL = newAwk(EVAL_FIELD_SEPARATOR);

	/**
	 * Map of the scripts that have already been compiled to intermediate code
	 */
	private static final ConcurrentHashMap<String, AwkProgram> PROGRAM_CACHE = new ConcurrentHashMap<>();

	/**
	 * Map of the expressions that have already been compiled to intermediate code
	 */
	private static final ConcurrentHashMap<String, AwkExpression> EXPRESSION_CACHE = new ConcurrentHashMap<>();

	/**
	 * The <code>OFMT</code> a script whose output is a table starts with
	 */
	static final String TABLE_OFMT = "%.15g";

	/**
	 * Build a Jawk engine with the extensions every MetricsHub script can call: the given ones, the MetricsHub utility
	 * functions ({@link UtilityExtensionForJawk}) and the gawk functions ({@link GawkExtension}: <code>asort</code>,
	 * <code>asorti</code>, <code>gensub</code>, <code>strftime</code>, <code>strtonum</code>...). Jawk loads
	 * {@link GawkExtension} by default only when no extension list is given, so it is listed here.
	 *
	 * @param fieldSeparator The field separator (FS) to force, or <code>null</code> to keep the Jawk default
	 * @param extensions     The extensions of this engine, besides the utility and gawk functions
	 * @return a new engine
	 */
	public static Awk newAwk(final String fieldSeparator, final JawkExtension... extensions) {
		return newAwk(fieldSeparator, (HostProperties) null, extensions);
	}

	/**
	 * Build a Jawk engine for the scripts of a host, as {@link #newAwk(String, JawkExtension...)}: its
	 * <code>hostTime()</code> is on the clock of that host.
	 *
	 * @param fieldSeparator The field separator (FS) to force, or <code>null</code> to keep the Jawk default
	 * @param host           The properties of the host whose scripts the engine runs, or <code>null</code> for none
	 * @param extensions     The extensions of this engine, besides the utility and gawk functions
	 * @return a new engine
	 */
	public static Awk newAwk(final String fieldSeparator, final HostProperties host, final JawkExtension... extensions) {
		final List<JawkExtension> all = new ArrayList<>(Arrays.asList(extensions));
		all.add(host == null ? UtilityExtensionForJawk.INSTANCE : new UtilityExtensionForJawk(host));
		all.add(GAWK);
		return new SandboxedAwk(all, newAwkSettings(fieldSeparator));
	}

	/**
	 * Build the {@link AwkSettings} MetricsHub expects from a Jawk engine.
	 *
	 * @param fieldSeparator The field separator (FS) to force, or <code>null</code> to keep the Jawk default.
	 * @return a new {@link AwkSettings} instance
	 */
	public static AwkSettings newAwkSettings(final String fieldSeparator) {
		final AwkSettings settings = new AwkSettings();

		// We force \n as the Record Separator (RS) because even when running on Windows
		// we are passing Java strings, where end of lines are simple \n.
		// The Output Record Separator (ORS) is \n on every platform since Jawk 6.
		settings.setDefaultRS(NEW_LINE);

		if (fieldSeparator != null) {
			settings.setFieldSeparator(fieldSeparator);
		}

		return settings;
	}

	/**
	 * Compiles the specified script into an {@link AwkProgram}.
	 * <p>
	 * Retrieves the program from the cache if present to avoid compiling the same
	 * script again and again.
	 *
	 * @param awkScript Script to compile
	 * @param awkEngine The Awk engine used to compile the script
	 * @return the corresponding AwkProgram
	 * @throws AwkException when unable to compile the script
	 */
	public static AwkProgram compile(final String awkScript, final Awk awkEngine) throws AwkException {
		// We're using our ConcurrentHashMap to cache the intermediate
		// code, so we don't "compile" it every time.
		// This saves a lot of CPU.
		try {
			return PROGRAM_CACHE.computeIfAbsent(awkScript, code -> {
				try {
					return awkEngine.compile(code);
				} catch (IOException e) {
					// Throw a RuntimeException so the e.getMessage() can be passed
					// through the call stack
					throw new RuntimeException(e.getMessage());
				}
			});
		} catch (Exception e) {
			throw new AwkException("Failed to compile Awk script:\n" + awkScript, e);
		}
	}

	/**
	 * Compiles the specified expression into an {@link AwkExpression}.
	 * <p>
	 * Retrieves the expression from the cache if present to avoid compiling the same
	 * expression again and again.
	 * <p>
	 *
	 * @param awkExpression Expression to compile
	 * @return the corresponding AwkExpression
	 * @throws AwkException when unable to compile the expression
	 */
	private static AwkExpression getAwkExpression(String awkExpression) throws AwkException {
		// We're using our ConcurrentHashMap to cache the intermediate
		// code, so we don't "compile" it every time.
		// This saves a lot of CPU.
		try {
			return EXPRESSION_CACHE.computeIfAbsent(awkExpression, code -> {
				try {
					return AWK_FOR_EVAL.compileExpression(code);
				} catch (IOException e) {
					// Throw a RuntimeException so the e.getMessage() can be passed
					// through the call stack
					throw new RuntimeException(e.getMessage());
				}
			});
		} catch (Exception e) {
			throw new AwkException("Failed to compile Awk expression: " + awkExpression, e);
		}
	}

	/**
	 * Execute the given <code>awkScript</code> on the <code>awkInput</code>.
	 *
	 * @param awkScript The AWK script to process and interpret
	 * @param awkInput The input to modify via the AWK script
	 * @return The result of the AWK script
	 * @throws AwkException if execution fails
	 */
	public static String executeAwk(final String awkScript, final String awkInput) throws AwkException {
		return executeAwk(awkScript, awkInput, AWK_PLUS_UTILITY);
	}

	/**
	 * Return the standard Jawk engine, the one carrying the MetricsHub utility functions.
	 * <p>
	 * Use it to reach {@link #executeAwk(String, String, Awk, Map)} without having to build an engine. There is
	 * deliberately no <code>executeAwk(script, input, variables)</code> overload: it would have the same arity as
	 * {@link #executeAwk(String, String, Awk)} and make the call site ambiguous.
	 *
	 * @return the standard Jawk engine
	 */
	public static Awk getUtilityEngine() {
		return AWK_PLUS_UTILITY;
	}

	/**
	 * Execute the given <code>awkScript</code> on the <code>awkInput</code>
	 * on the specified Awk engine.
	 * <p>
	 * Use this method when you need to execute Awk scripts with specific extensions.
	 *
	 * @param awkScript The AWK script to process and interpret
	 * @param awkInput The input to modify via the AWK script
	 * @param awkEngine The Awk engine where the script needs to be executed
	 * @return The result of the AWK script
	 * @throws AwkException if execution fails
	 */
	public static String executeAwk(final String awkScript, final String awkInput, final Awk awkEngine)
		throws AwkException {
		return executeAwk(awkScript, awkInput, awkEngine, null);
	}

	/**
	 * Execute the given <code>awkScript</code> on the <code>awkInput</code>
	 * on the specified Awk engine, seeding the given variables.
	 * <p>
	 * Use this method when you need to execute Awk scripts with specific extensions or variables.
	 *
	 * @param awkScript The AWK script to process and interpret
	 * @param awkInput The input to modify via the AWK script
	 * @param awkEngine The Awk engine where the script needs to be executed
	 * @param awkVariables The variables to expose to the script, can be <code>null</code>. A {@link List} or a
	 *                     {@link Map} value is exposed to the script as an AWK array.
	 * @return The result of the AWK script
	 * @throws AwkException if execution fails
	 */
	public static String executeAwk(
		final String awkScript,
		final String awkInput,
		final Awk awkEngine,
		final Map<String, Object> awkVariables
	) throws AwkException {
		return executeAwk(awkScript, awkInput, awkEngine, awkVariables, null);
	}

	/**
	 * Execute the given <code>awkScript</code> on the <code>awkInput</code> text and return the printed text.
	 *
	 * @param awkScript    The AWK script to process and interpret
	 * @param awkInput     The input to modify via the AWK script
	 * @param awkEngine    The Awk engine where the script needs to be executed
	 * @param awkVariables The variables to expose to the script, can be <code>null</code>
	 * @param memory       The globals the script keeps from one run to the next, <code>null</code> for none
	 * @return The result of the AWK script
	 * @throws AwkException if execution fails
	 */
	public static String executeAwk(
		final String awkScript,
		final String awkInput,
		final Awk awkEngine,
		final Map<String, Object> awkVariables,
		final AwkMemory memory
	) throws AwkException {
		return executeToText(request(awkScript, awkEngine).input(awkInput), awkEngine, awkVariables, memory);
	}

	/**
	 * Execute the given <code>awkScript</code> on structured records (a table) and return the printed text.
	 *
	 * @param awkScript    The AWK script to process and interpret
	 * @param input        The records exposed to the script, each one as <code>$1..$NF</code>
	 * @param awkEngine    The Awk engine where the script needs to be executed
	 * @param awkVariables The variables to expose to the script, can be <code>null</code>
	 * @return The result of the AWK script
	 * @throws AwkException if execution fails
	 */
	public static String executeAwk(
		final String awkScript,
		final InputSource input,
		final Awk awkEngine,
		final Map<String, Object> awkVariables
	) throws AwkException {
		return executeAwk(awkScript, input, awkEngine, awkVariables, null);
	}

	/**
	 * Execute the given <code>awkScript</code> on structured records (a table) and return the printed text.
	 *
	 * @param awkScript    The AWK script to process and interpret
	 * @param input        The records exposed to the script, each one as <code>$1..$NF</code>
	 * @param awkEngine    The Awk engine where the script needs to be executed
	 * @param awkVariables The variables to expose to the script, can be <code>null</code>
	 * @param memory       The globals the script keeps from one run to the next, <code>null</code> for none
	 * @return The result of the AWK script
	 * @throws AwkException if execution fails
	 */
	public static String executeAwk(
		final String awkScript,
		final InputSource input,
		final Awk awkEngine,
		final Map<String, Object> awkVariables,
		final AwkMemory memory
	) throws AwkException {
		return executeToText(request(awkScript, awkEngine).input(input), awkEngine, awkVariables, memory);
	}

	/**
	 * Execute the given <code>awkScript</code> on the <code>awkInput</code> text and collect its output as a
	 * table: each <code>print</code> is one row holding its values, the text of <code>printf</code> is split into
	* rows on <code>ORS</code> and into cells on <code>OFS</code>. <code>OFMT</code> starts as <code>%.15g</code>.
	 *
	 * @param awkScript    The AWK script to process and interpret
	 * @param awkInput     The input to modify via the AWK script
	 * @param awkEngine    The Awk engine where the script needs to be executed
	 * @param awkVariables The variables to expose to the script, can be <code>null</code>
	 * @return The rows printed by the script
	 * @throws AwkException if execution fails
	 */
	public static List<List<String>> executeAwkToTable(
		final String awkScript,
		final String awkInput,
		final Awk awkEngine,
		final Map<String, Object> awkVariables
	) throws AwkException {
		return executeAwkToTable(awkScript, awkInput, awkEngine, awkVariables, null);
	}

	/**
	 * Execute the given <code>awkScript</code> on the <code>awkInput</code> text and collect its output as a
	 * table, as {@link #executeAwkToTable(String, String, Awk, Map)} does.
	 *
	 * @param awkScript    The AWK script to process and interpret
	 * @param awkInput     The input to modify via the AWK script
	 * @param awkEngine    The Awk engine where the script needs to be executed
	 * @param awkVariables The variables to expose to the script, can be <code>null</code>
	 * @param memory       The globals the script keeps from one run to the next, <code>null</code> for none
	 * @return The rows printed by the script
	 * @throws AwkException if execution fails
	 */
	public static List<List<String>> executeAwkToTable(
		final String awkScript,
		final String awkInput,
		final Awk awkEngine,
		final Map<String, Object> awkVariables,
		final AwkMemory memory
	) throws AwkException {
		return executeToTable(request(awkScript, awkEngine).input(awkInput), awkEngine, awkVariables, memory);
	}

	/**
	 * Execute the given <code>awkScript</code> on structured records (a table) and collect its output as a table:
	 * each <code>print</code> is one row holding its values, the text of <code>printf</code> is split into rows on
	* <code>ORS</code> and into cells on <code>OFS</code>. <code>OFMT</code> starts as <code>%.15g</code>.
	 *
	 * @param awkScript    The AWK script to process and interpret
	 * @param input        The records exposed to the script, each one as <code>$1..$NF</code>
	 * @param awkEngine    The Awk engine where the script needs to be executed
	 * @param awkVariables The variables to expose to the script, can be <code>null</code>
	 * @return The rows printed by the script
	 * @throws AwkException if execution fails
	 */
	public static List<List<String>> executeAwkToTable(
		final String awkScript,
		final InputSource input,
		final Awk awkEngine,
		final Map<String, Object> awkVariables
	) throws AwkException {
		return executeAwkToTable(awkScript, input, awkEngine, awkVariables, null);
	}

	/**
	 * Execute the given <code>awkScript</code> on structured records (a table) and collect its output as a table, as
	 * {@link #executeAwkToTable(String, InputSource, Awk, Map)} does.
	 *
	 * @param awkScript    The AWK script to process and interpret
	 * @param input        The records exposed to the script, each one as <code>$1..$NF</code>
	 * @param awkEngine    The Awk engine where the script needs to be executed
	 * @param awkVariables The variables to expose to the script, can be <code>null</code>
	 * @param memory       The globals the script keeps from one run to the next, <code>null</code> for none
	 * @return The rows printed by the script
	 * @throws AwkException if execution fails
	 */
	public static List<List<String>> executeAwkToTable(
		final String awkScript,
		final InputSource input,
		final Awk awkEngine,
		final Map<String, Object> awkVariables,
		final AwkMemory memory
	) throws AwkException {
		return executeToTable(request(awkScript, awkEngine).input(input), awkEngine, awkVariables, memory);
	}

	/**
	 * Start the run request of the script, whose input is set next.
	 *
	 * @param awkScript The AWK script
	 * @param awkEngine The Awk engine where the script runs
	 * @return the run request
	 * @throws AwkException when the script does not compile
	 */
	private static Awk.AwkRunBuilder request(final String awkScript, final Awk awkEngine) throws AwkException {
		return awkEngine.script(compile(awkScript, awkEngine));
	}

	/**
	 * Run the script and return the text it printed.
	 */
	private static String executeToText(
		final Awk.AwkRunBuilder request,
		final Awk awkEngine,
		final Map<String, Object> awkVariables,
		final AwkMemory memory
	) {
		final StringBuilder output = new StringBuilder();
		run(request, awkEngine, awkVariables, AwkSink.from(output, awkEngine.getSettings().getLocale()), memory);
		return output.toString();
	}

	/**
	 * Run the script and collect what it printed as a table.
	 */
	private static List<List<String>> executeToTable(
		final Awk.AwkRunBuilder request,
		final Awk awkEngine,
		final Map<String, Object> awkVariables,
		final AwkMemory memory
	) {
		// A number printed into a table keeps 15 significant digits instead of the 6 of the AWK default OFMT. Like any
		// -v assignment, it is made before BEGIN, so a script that sets OFMT keeps its own.
		final Map<String, Object> variables = new HashMap<>();
		variables.put("OFMT", TABLE_OFMT);
		if (awkVariables != null) {
			variables.putAll(awkVariables);
		}
		final TableSink sink = new TableSink();
		run(request, awkEngine, variables, sink, memory);
		return sink.getRows();
	}

	/**
	 * Run the request of a script. With a memory, the run takes place on an AVM that starts with the globals of the
	 * last run that succeeded, and the memory keeps those it leaves when the run succeeds: no exit code other than 0,
	 * no error, no interrupt.
	 *
	 * @param request      The run request of the script, with its input
	 * @param awkEngine    The Awk engine where the script runs
	 * @param awkVariables The variables to expose to the script, can be <code>null</code>
	 * @param sink         Where the script prints
	 * @param memory       The globals the script keeps from one run to the next, <code>null</code> for none
	 */
	private static void run(
		final Awk.AwkRunBuilder request,
		final Awk awkEngine,
		final Map<String, Object> awkVariables,
		final AwkSink sink,
		final AwkMemory memory
	) {
		final Map<String, Object> variables = awkVariables == null ? Map.of() : awkVariables;
		request.variables(variables);
		try {
			// Jawk swallows a zero exit code, so any exception reaching us is a real failure
			if (memory == null) {
				request.execute(sink);
				return;
			}
			memory.lockInterruptibly();
			try (AVM avm = awkEngine.createAvm()) {
				memory.restore(avm, variables.keySet());
				request.avm(avm).execute(sink);
				// A cancelled thread may be an abandoned one, still running while the next poll of the host runs
				if (!ThreadHelper.isCancelled()) {
					memory.store(avm, variables.keySet());
				}
			} finally {
				memory.unlock();
			}
		} catch (InterruptedException e) {
			// The job is cut short while it waits for the memory: the strategy must still see it
			Thread.currentThread().interrupt();
			throw failure(e);
		} catch (Exception e) {
			throw failure(e);
		}
	}

	/**
	 * The failure of a script run, whose message is the error of the source. A script that exits with a code other
	 * than 0 fails with an {@link AwkExitException} that holds the code (Jawk gives no exception for <code>exit</code>
	 * or <code>exit 0</code>).
	 *
	 * @param e What the run threw
	 * @return the exception to throw
	 */
	private static RuntimeException failure(final Exception e) {
		return e instanceof ExitException exit
			? new AwkExitException(exit.getCode())
			: new RuntimeException(e.getMessage());
	}

	/**
	 * Evaluate the given <code>awkExpression</code> on one table row: the cells are <code>$1..$NF</code>, whatever
	 * they contain, and <code>$0</code> is the row joined with <code>;</code>, as it has always been.
	 *
	 * @param awkExpression The AWK expression to process and interpret
	 * @param row           The row exposed to the expression
	 * @return The result of the Awk expression
	 * @throws AwkException if evaluation fails
	 */
	public static String evalAwk(final String awkExpression, final List<String> row) throws AwkException {
		final AwkExpression expression = getAwkExpression(awkExpression);
		if (expression == null) {
			throw new AwkException("Failed to compile Awk expression: " + awkExpression);
		}
		try {
			// FS is ";": Jawk joins the cells with it when the expression reads $0
			return String.valueOf(AWK_FOR_EVAL.eval(expression, new TableInputSource(Collections.singletonList(row))));
		} catch (Exception e) {
			throw new RuntimeException(e.getMessage());
		}
	}

	/**
	 * Evaluate the given <code>awkExpression</code> on the <code>awkInput</code>
	 *
	 * @param awkExpression The AWK expression to process and interpret
	 * @param awkInput The record exposed to the expression as <code>$0</code>
	 * @return The result of the Awk expression
	 * @throws AwkException if evaluation fails
	 */
	public static String evalAwk(final String awkExpression, final String awkInput) throws AwkException {
		final AwkExpression expression = getAwkExpression(awkExpression);
		if (expression == null) {
			throw new AwkException("Failed to compile Awk expression: " + awkExpression);
		}

		// Interpret
		try {
			return String.valueOf(AWK_FOR_EVAL.eval(expression, awkInput));
		} catch (Exception e) {
			throw new RuntimeException(e.getMessage());
		}
	}

	/**
	 * Clear the compiled program and expression caches
	 */
	public static void resetCache() {
		PROGRAM_CACHE.clear();
		EXPRESSION_CACHE.clear();
	}
}
