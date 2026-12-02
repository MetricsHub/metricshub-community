package org.metricshub.engine.awk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URISyntaxException;
import java.net.URL;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class AwkTest {

	@Test
	void UnitTestPresence() throws URISyntaxException {
		// Do we have our unit tests?
		assertTrue(listUnitTests().size() > 0);
	}

	@ParameterizedTest
	@MethodSource("listUnitTests")
	void testAwkAgainstNAwk(String testName) throws URISyntaxException, RuntimeException, ParseException, AwkException {
		// Get the script, the input to process, and the expected result
		String script = getResourceAsString("/awk/scripts/" + testName + ".awk");
		String input = getResourceAsString("/awk/inputs/" + testName + ".INP.txt");
		String expectedResult = getResourceAsString("/awk/expected-results/" + testName + ".EXP.txt");

		// Do we have everything?
		assertNotNull(script, "Script " + testName + " is null");
		assertNotNull(input, "Input " + testName + " is null");
		assertNotNull(expectedResult, "Expected Result " + testName + " is null");

		// Let's do the actual test
		String result = AwkExecutor.executeAwk(script, input);
		assertEquals(expectedResult, result, "Results don't match for " + testName);
		AwkExecutor.resetCache();
	}

	/**
	 * A script runs in the Jawk sandbox: it cannot run a command, nor read or write a file. The script is rejected
	 * when it is compiled, whether the statement would be reached or not.
	 */
	@ParameterizedTest
	@ValueSource(
		strings = {
			"BEGIN { system(\"echo x\") }",
			"BEGIN { \"echo x\" | getline line }",
			"BEGIN { print \"x\" | \"cat\" }",
			"BEGIN { getline line < \"pom.xml\" }",
			"BEGIN { print \"x\" > \"target/sandbox.txt\" }",
			"BEGIN { printf \"x\" >> \"target/sandbox.txt\" }",
			"BEGIN { if (0) { system(\"echo x\") } }" }
	)
	void testSandboxRejectsScript(final String script) {
		assertThrows(AwkException.class, () -> AwkExecutor.executeAwk(script, ""));
		assertFalse(new File("target/sandbox.txt").exists());
	}

	@Test
	void testSandboxRejectsExpression() {
		assertThrows(AwkException.class, () -> AwkExecutor.evalAwk("system(\"echo x\")", ""));
	}

	@Test
	void testProgramCacheKeyedByFunctions() throws AwkException {
		// Compiled first by an engine of the awk sources, then refused by the engine of the computes, which lacks the
		// function
		final String script = "BEGIN { executeHttpRequest(a) }";
		final io.jawk.Awk sourceEngine = AwkExecutor.newAwk(null, MetricsHubExtensionForJawk.builder().build());
		assertNotNull(AwkExecutor.compile(script, sourceEngine));
		assertThrows(AwkException.class, () -> AwkExecutor.compile(script, AwkExecutor.getUtilityEngine()));
		// Another engine with the same functions reuses the program
		assertTrue(
			AwkExecutor.compile(script, sourceEngine) == AwkExecutor.compile(
				script,
				AwkExecutor.newAwk(null, MetricsHubExtensionForJawk.builder().build())
			)
		);
	}

	/**
	 * A script that exits with a code other than 0 fails with its code (#1672), whatever its output type: its error is
	 * what the <code>exitCodes</code> of its source or compute say of that code. <code>exit</code> and
	 * <code>exit 0</code> end the script with what it printed.
	 */
	@Test
	void testExitCode() throws Exception {
		assertEquals("a\n", AwkExecutor.executeAwk("BEGIN { print \"a\"; exit; print \"b\" }", ""));
		assertEquals("a\n", AwkExecutor.executeAwk("BEGIN { print \"a\"; exit 0 }", ""));

		final String script = "BEGIN { print \"a\"; exit 3 }";
		final AwkExitException exit = assertThrows(AwkExitException.class, () -> AwkExecutor.executeAwk(script, ""));
		assertEquals(3, exit.getCode());
		assertEquals("The script exited with code 3.", exit.getMessage());
		assertEquals("No such system (exit code 3)", exit.describe(Map.of(2, "Login refused", 3, "No such system")));
		assertEquals("Unspecified error (exit code 3)", exit.describe(Map.of(2, "Login refused")));
		assertEquals("Unspecified error (exit code 3)", exit.describe(null));
		assertEquals(
			3,
			assertThrows(
				AwkExitException.class,
				() -> AwkExecutor.executeAwkToTable(script, "", AwkExecutor.getUtilityEngine(), null)
			).getCode()
		);
	}

	/**
	 * Lists the Awk unit tests in the `scripts` resource directory
	 * @return The list of unit tests
	 * @throws URISyntaxException when something is wrong with the URL
	 */
	public static ArrayList<String> listUnitTests() throws URISyntaxException {
		ArrayList<String> unitTestList = new ArrayList<String>();

		// Get the scripts resource directory
		URL scriptsUrl = AwkTest.class.getResource("/awk/scripts");
		if (scriptsUrl != null) {
			File scriptsDir = new File(scriptsUrl.toURI());

			if (scriptsDir.isDirectory()) {
				// List the Awk script files in this directory
				for (File scriptFile : scriptsDir.listFiles()) {
					String scriptName = scriptFile.getName();
					if (scriptName.toLowerCase().endsWith(".awk")) {
						unitTestList.add(scriptName.substring(0, scriptName.length() - 4));
					}
				}
			}
		}

		return unitTestList;
	}

	/**
	 * Reads the specified resource file and returns its content as a String
	 *
	 * @param path Path to the resource file
	 * @return The content of the resource file as a String
	 */
	private static String getResourceAsString(String path) {
		BufferedReader reader = new BufferedReader(new InputStreamReader(AwkTest.class.getResourceAsStream(path)));
		StringBuilder builder = new StringBuilder();
		String l;
		try {
			while ((l = reader.readLine()) != null) {
				builder.append(l).append('\n');
			}
		} catch (IOException e) {
			return null;
		}

		return builder.toString();
	}
}
