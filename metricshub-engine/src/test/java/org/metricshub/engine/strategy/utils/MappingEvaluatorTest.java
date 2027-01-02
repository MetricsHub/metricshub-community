package org.metricshub.engine.strategy.utils;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.jawk.backend.SandboxedAVM;
import io.jawk.ext.GawkExtension;
import io.jawk.util.AwkSettings;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.awk.AwkExecutor;
import org.metricshub.engine.awk.AwkNames;
import org.metricshub.engine.awk.MappingExpression;
import org.metricshub.engine.awk.MappingExtensionForJawk;
import org.metricshub.engine.awk.MappingExtensionForJawk.NoValue;
import org.metricshub.engine.awk.TableInputSource;
import org.metricshub.engine.awk.UtilityExtensionForJawk;
import org.metricshub.engine.common.JobInfo;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.monitor.task.Mapping;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.utils.MappingEvaluator.Section;
import org.metricshub.engine.telemetry.MetricFactory;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.NumberMetric;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

class MappingEvaluatorTest {

	private static final String SECRET = "s3cr3t-session";

	private static final JobInfo JOB_INFO = JobInfo.builder()
		.hostname("host")
		.connectorId("connector")
		.monitorType("disk")
		.jobName("discovery")
		.build();

	/**
	 * A case-insensitive section map, as the deserializer builds it.
	 */
	private static Map<String, String> section(final String... keysAndValues) {
		final Map<String, String> map = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		for (int i = 0; i < keysAndValues.length; i += 2) {
			map.put(keysAndValues[i], keysAndValues[i + 1]);
		}
		return map;
	}

	private static Mapping attributes(final String... keysAndValues) {
		return Mapping.builder().attributes(section(keysAndValues)).build();
	}

	private static Mapping metrics(final String... keysAndValues) {
		return Mapping.builder().metrics(section(keysAndValues)).build();
	}

	private static Connector connector(final Map<String, String> constants, final Map<String, String> variableValues) {
		final Connector connector = new Connector();
		connector.setConstants(constants);
		connector.setVariableValues(variableValues);
		return connector;
	}

	private static MappingEvaluator evaluator(final Mapping mapping) {
		return evaluator(mapping, 0L, null);
	}

	private static MappingEvaluator evaluator(
		final Mapping mapping,
		final long collectTime,
		final Map<String, Object> namedSources
	) {
		return new MappingEvaluator(
			TelemetryManager.builder().build(),
			new Connector(),
			mapping,
			JOB_INFO,
			collectTime,
			namedSources
		);
	}

	private static Map<String, String> attributesOf(final MappingEvaluator evaluator, final String... row) {
		return evaluate(evaluator, Section.ATTRIBUTES, List.of(row), null);
	}

	/**
	 * Starts the row and evaluates one section of it.
	 */
	private static Map<String, String> evaluate(
		final MappingEvaluator evaluator,
		final Section section,
		final List<String> row,
		final Monitor monitor
	) {
		evaluator.nextRow(row);
		return evaluator.evaluate(section, monitor);
	}

	/**
	 * Runs the action with the logs of the evaluator enabled (DEBUG and above) and returns what they printed.
	 * slf4j-simple writes to the current {@link System#err}.
	 */
	private static String logsOf(final Runnable action) throws Exception {
		final Logger logger = LoggerFactory.getLogger(MappingEvaluator.class);
		final Field level = logger.getClass().getDeclaredField("currentLogLevel");
		level.setAccessible(true);
		final int previousLevel = level.getInt(logger);
		final PrintStream previousErr = System.err;
		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		try {
			level.setInt(logger, 0);
			System.setErr(new PrintStream(out, true, UTF_8));
			action.run();
		} finally {
			System.setErr(previousErr);
			level.setInt(logger, previousLevel);
		}
		return out.toString(UTF_8);
	}

	private static long warnings(final String logs) {
		return logs.lines().filter(line -> line.contains(" WARN ")).count();
	}

	@Test
	void legacyMappingKeepsTheTexts() {
		final Mapping mapping = attributes("id", "$1", "name", "= $2");
		final Mapping legacy = evaluator(mapping).getLegacyMapping();
		// compiled once for the mapping, not for each evaluator
		assertSame(legacy, evaluator(mapping).getLegacyMapping());
		assertEquals(Map.of("id", "$1"), legacy.getAttributes());
		assertEquals("$1", legacy.getAttributes().get("ID"));

		final Mapping texts = Mapping.builder().source("${source::s}").attributes(section("id", "$1")).build();
		assertSame(texts, evaluator(texts).getLegacyMapping());

		// The copy reads the same table and prepares the same way as the mapping
		final Mapping rows = Mapping.builder()
			.type(Mapping.Type.TABLE)
			.forEachRowOf("s")
			.source("${source::s}")
			.prepare(new Mapping.Prepare("${source::t}", "{ n++ }", false))
			.attributes(section("id", "$1", "name", "= $2"))
			.build();
		final Mapping rowsLegacy = evaluator(rows).getLegacyMapping();
		assertEquals(Map.of("id", "$1"), rowsLegacy.getAttributes());
		rowsLegacy.setAttributes(rows.getAttributes());
		assertEquals(rows, rowsLegacy);

		final Mapping entries = Mapping.builder()
			.forEachEntryOf("${source::o}")
			.source("${source::o}")
			.entries("/a/b")
			.entryAs("item")
			.where("= item[1]")
			.attributes(section("id", "constant", "name", "= item[2]"))
			.build();
		final Mapping entriesLegacy = evaluator(entries).getLegacyMapping();
		assertEquals(Map.of("id", "constant"), entriesLegacy.getAttributes());
		entriesLegacy.setAttributes(entries.getAttributes());
		assertEquals(entries, entriesLegacy);
		assertFalse(entries.isSimple());

		// A mapping that reads no table is simple, and so is its copy
		assertTrue(mapping.isSimple());
		assertTrue(legacy.isSimple());
		assertFalse(rows.isSimple());
		assertFalse(rowsLegacy.isSimple());
		assertFalse(Mapping.builder().forEachRowOf("s").build().isSimple());
		assertFalse(texts.isSimple());
	}

	@Test
	void fieldAndConstant() {
		final MappingEvaluator evaluator = evaluator(attributes("a", "= $1", "b", "= \"x\"", "c", "= $5", "d", "= $5 + 0"));
		assertEquals(Map.of("a", "007", "b", "x", "c", ""), attributesOf(evaluator, "007", "y"));
	}

	@Test
	void noAvmForFieldsAndConstants() {
		final Mapping mapping = Mapping.builder()
			.attributes(section("id", "$1", "a", "= $1", "b", "= 2 * 3"))
			.metrics(section("m", "= $2"))
			.conditionalCollection(section("m", "= \"\""))
			.legacyTextParameters(section("t", "= \"x\""))
			.build();
		final MappingEvaluator evaluator = evaluator(mapping);
		final List<String> row = List.of("1", "2");
		final Monitor monitor = Monitor.builder().build();
		evaluator.nextRow(row);
		assertEquals(Map.of("a", "1", "b", "6"), evaluator.evaluate(Section.ATTRIBUTES, null));
		assertEquals(Map.of("m", "2"), evaluator.evaluate(Section.METRICS, monitor));
		assertEquals(Map.of("m", ""), evaluator.evaluate(Section.CONDITIONAL_COLLECTION, monitor));
		assertEquals(Map.of("t", "x"), evaluator.evaluate(Section.LEGACY_TEXT_PARAMETERS, monitor));
		assertFalse(evaluator.hasAvm());

		final MappingEvaluator withEval = evaluator(metrics("m", "= $2", "n", "= $2 * 2"));
		assertEquals(Map.of("m", "2", "n", "4"), evaluate(withEval, Section.METRICS, row, monitor));
		assertTrue(withEval.hasAvm());
	}

	@Test
	void onlyReferencedNamesAreSet() {
		final MappingEvaluator evaluator = new MappingEvaluator(
			TelemetryManager.builder().build(),
			connector(Map.of("A", "1", "B", "2"), Map.of("c", "3")),
			attributes("a", "= $1 * A", "b", "= d"),
			JOB_INFO,
			0L,
			Map.of("d", "x")
		);
		assertEquals(Set.of("A", "d"), evaluator.getInjectedNames());
		assertEquals(Map.of("a", "5", "b", "x"), attributesOf(evaluator, "5"));
	}

	@Test
	void noValuePerSection() {
		final String failing = "= megaBit2Bit($1)";
		final Mapping mapping = Mapping.builder()
			.attributes(section("k", failing))
			.metrics(section("k", failing))
			.conditionalCollection(section("k", failing))
			.legacyTextParameters(section("k", failing))
			.build();
		final MappingEvaluator evaluator = evaluator(mapping);
		final List<String> row = List.of("N/A");
		final Monitor monitor = Monitor.builder().build();
		evaluator.nextRow(row);
		assertEquals(Map.of(), evaluator.evaluate(Section.ATTRIBUTES, null));
		assertEquals(Map.of(), evaluator.evaluate(Section.METRICS, monitor));
		assertEquals(Map.of("k", ""), evaluator.evaluate(Section.CONDITIONAL_COLLECTION, monitor));
		assertEquals(Map.of(), evaluator.evaluate(Section.LEGACY_TEXT_PARAMETERS, monitor));
	}

	@Test
	void strictNumberErrorDoesNotLogTheValue() throws Exception {
		final Map<String, Object> texts = Map.of("token", SECRET);
		assertEquals(Map.of(), attributesOf(evaluator(attributes("a", "= token * 2"), 0L, texts), "1"));

		// The strict number error, as the evaluator gets it
		final AwkSettings settings = AwkExecutor.newAwkSettings(";");
		settings.setStrictNumbers(true);
		settings.putVariable("token", SECRET);
		final Exception strictError;
		try (
			SandboxedAVM avm = new SandboxedAVM(
				settings,
				Map.of(
					MappingExtensionForJawk.class.getName(),
					new MappingExtensionForJawk(),
					UtilityExtensionForJawk.class.getName(),
					UtilityExtensionForJawk.INSTANCE,
					GawkExtension.class.getName(),
					new GawkExtension()
				)
			)
		) {
			strictError = assertThrows(
				Exception.class,
				() -> avm.eval(MappingExpression.of("= token * 2").getExpression(), new TableInputSource(List.of(List.of())))
			);
		}
		final RuntimeException other = new RuntimeException(SECRET, new IllegalStateException(SECRET));
		for (final Throwable failure : List.of(strictError, other)) {
			final String description = MappingEvaluator.describe(failure);
			assertFalse(description.contains(SECRET), description);
			assertFalse(description.contains(failure.getMessage()), description);
		}
		assertEquals("an argument is not a number", MappingEvaluator.describe(NoValue.NOT_A_NUMBER));
		assertEquals("RuntimeException (IllegalStateException)", MappingEvaluator.describe(other));

		// What the evaluator logs: a strict number error, another exception, a second state call
		final TelemetryManager telemetryManager = mock(TelemetryManager.class);
		when(telemetryManager.findMonitorsByType(any())).thenThrow(other);
		final MappingEvaluator evaluator = new MappingEvaluator(
			telemetryManager,
			new Connector(),
			Mapping.builder()
				.attributes(section("a", "= token * 2", "b", "= lookup(\"x\", \"id\", \"serial\", $3)"))
				.metrics(section("r", "= rate($1) + rate($2)"))
				.build(),
			JOB_INFO,
			240000L,
			texts
		);
		final List<String> row = List.of("3000", "4000", SECRET);
		final String logs = logsOf(() -> {
			evaluator.nextRow(row);
			assertEquals(Map.of(), evaluator.evaluate(Section.ATTRIBUTES, null));
			assertEquals(Map.of(), evaluator.evaluate(Section.METRICS, rateMonitor()));
		});
		assertEquals(2, warnings(logs), logs);
		assertFalse(logs.contains(SECRET), logs);
	}

	@Test
	void numbersAsIntegers() {
		final MappingEvaluator evaluator = evaluator(attributes("double", "= $1 * 2", "third", "= $2 / 3"));
		assertEquals(Map.of("double", "3", "third", "3.33333333333333"), attributesOf(evaluator, "1.50", "10"));
	}

	@Test
	void strictNumbers() {
		final MappingEvaluator evaluator = evaluator(metrics("m", "= $1 / $2 * 100"));
		assertEquals(Map.of(), evaluate(evaluator, Section.METRICS, List.of(""), Monitor.builder().build()));
		assertEquals(Map.of(), evaluate(evaluator, Section.METRICS, List.of("N/A", "2"), Monitor.builder().build()));
		assertEquals(Map.of("m", "50"), evaluate(evaluator, Section.METRICS, List.of("1", "2"), Monitor.builder().build()));
	}

	@Test
	void connectorValues() {
		final Mapping mapping = attributes(
			"size",
			"= $1 * BLOCK_SIZE * scale",
			"name",
			"= model \" (\" $2 \")\"",
			"product",
			"= unset * 2",
			"label",
			"= unset \"\""
		);
		final MappingEvaluator evaluator = new MappingEvaluator(
			TelemetryManager.builder().build(),
			connector(Map.of("BLOCK_SIZE", "512"), Map.of("scale", "2")),
			mapping,
			JOB_INFO,
			0L,
			Map.of("model", "X1")
		);
		assertEquals(Map.of("size", "3072", "name", "X1 (b)", "label", ""), attributesOf(evaluator, "3", "b"));

		final MappingEvaluator notANumber = evaluator(attributes("double", "= model * 2"), 0L, Map.of("model", "N/A"));
		assertEquals(Map.of(), attributesOf(notANumber));
	}

	@Test
	void textsAreStrnum() {
		final MappingEvaluator evaluator = evaluator(
			attributes("above", "= limit > 5", "code", "= code"),
			0L,
			Map.of("limit", "10", "code", "007")
		);
		assertEquals(Map.of("above", "1", "code", "007"), attributesOf(evaluator));
	}

	@Test
	void tableSourceIsAnArray() {
		final MappingEvaluator evaluator = evaluator(
			attributes("speed", "= speeds[$1][1]", "count", "= length(speeds)"),
			0L,
			Map.of("speeds", List.of(List.of("eth0", "1000"), List.of("eth1", "10000")))
		);
		assertEquals(Map.of("speed", "10000", "count", "2"), attributesOf(evaluator, "1"));
	}

	@Test
	void keyedTableSourceIsAMap() {
		final Map<String, Object> namedSources = Map.of(
			"status",
			AwkNames.tableValue(
				List.of(
					List.of("master", "CACHE_SIZE", "1024"),
					List.of("master", "CACHE_HITS", "90"),
					List.of("master", "CACHE_READS", "120"),
					List.of("master", "STATE", "ON")
				),
				List.of(1, 2)
			),
			"disks",
			AwkNames.tableValue(List.of(List.of("disk1", "SSD", "500"), List.of("disk2", "HDD", "2000")), List.of(1)),
			"serials",
			AwkNames.tableValue(List.of(List.of("3", "SN-3"), List.of("10", "SN-10")), List.of(1))
		);
		final MappingEvaluator evaluator = evaluator(
			Mapping.builder()
				.attributes(
					section(
						"size",
						"= status[\"master\", \"CACHE_SIZE\"]",
						"state",
						"= status[\"master\", \"STATE\"] == \"ON\" ? \"ok\" : \"failed\"",
						"known",
						"= ((\"master\", \"TYPO\") in status) ? 1 : 0",
						"type",
						"= disks[\"disk2\"][1]",
						"disks",
						"= length(disks)",
						// A key read from the row, and a number key, as AWK writes it
						"serial",
						"= serials[$1]",
						"tenth",
						"= serials[5 * 2]",
						// A missing key is the empty text, as an AWK element never set
						"typo",
						"= status[\"master\", \"TYPO\"]"
					)
				)
				.metrics(
					section(
						"double",
						"= status[\"master\", \"CACHE_SIZE\"] * 2",
						"ratio",
						"= status[\"master\", \"CACHE_HITS\"] / status[\"master\", \"CACHE_READS\"]",
						"capacity",
						"= disks[\"disk1\"][2] + disks[\"disk2\"][2]",
						// Strict numbers: no value
						"typo",
						"= status[\"master\", \"TYPO\"] * 2"
					)
				)
				.build(),
			0L,
			namedSources
		);
		assertEquals(
			Map.of(
				"size",
				"1024",
				"state",
				"ok",
				"known",
				"0",
				"type",
				"HDD",
				"disks",
				"2",
				"serial",
				"SN-3",
				"tenth",
				"SN-10",
				"typo",
				""
			),
			attributesOf(evaluator, "3")
		);
		assertEquals(
			Map.of("double", "2048", "ratio", "0.75", "capacity", "2500"),
			evaluator.evaluate(Section.METRICS, Monitor.builder().build())
		);
	}

	@Test
	void rowIsOneRecord() {
		// evaluated in key order: a changes $1, b and c read the change, in attributes and in metrics
		final Mapping mapping = Mapping.builder()
			.attributes(section("a", "= (sub(/a/, \"b\", $1)) \":\" $1", "b", "= $1", "c", "= $1 \"\""))
			.metrics(section("m", "= $1", "n", "= NF + 0"))
			.build();
		final MappingEvaluator evaluator = evaluator(mapping);
		final Monitor monitor = Monitor.builder().build();
		assertEquals(Map.of("a", "1:bbc", "b", "bbc", "c", "bbc"), attributesOf(evaluator, "abc"));
		assertEquals(Map.of("m", "bbc", "n", "1"), evaluator.evaluate(Section.METRICS, monitor));

		// the next row is a new record
		assertEquals(Map.of("a", "0:xyz", "b", "xyz", "c", "xyz"), attributesOf(evaluator, "xyz"));
		assertEquals(Map.of("m", "xyz", "n", "1"), evaluator.evaluate(Section.METRICS, monitor));

		// a field set to a number reads as print writes it, with = $n as with any expression
		final MappingEvaluator numbers = evaluator(
			attributes(
				"a",
				"= ($2 = $2 * 1.5) \"\"",
				"b",
				"= $2",
				"c",
				"= $2 \"\"",
				"d",
				"= ($3 = 1e15 * 12.345) \"\"",
				"e",
				"= $3"
			)
		);
		assertEquals(
			Map.of("a", "3", "b", "3", "c", "3", "d", "12345000000000000", "e", "12345000000000000"),
			attributesOf(numbers, "x", "2")
		);
	}

	@Test
	void globalsKeptForTheTable() {
		final MappingEvaluator evaluator = new MappingEvaluator(
			TelemetryManager.builder().build(),
			connector(Map.of(), Map.of("scale", "2")),
			attributes("count", "= ++n", "scaled", "= (scale = scale * 10) \"\"", "seen", "= n \":\" scale"),
			JOB_INFO,
			0L,
			null
		);
		// evaluated in key order: count, scaled, seen
		assertEquals(Map.of("count", "1", "scaled", "20", "seen", "1:20"), attributesOf(evaluator, "x"));
		assertEquals(Map.of("count", "2", "scaled", "200", "seen", "2:200"), attributesOf(evaluator, "y"));
	}

	@Test
	void recordCountersSameForEveryValue() {
		// Each row is the one record of its own input: NR is 1, whatever the value or the row
		final MappingEvaluator evaluator = evaluator(attributes("a", "= NR + 0", "b", "= NR + 0", "c", "= NR + 0"));
		assertEquals(Map.of("a", "1", "b", "1", "c", "1"), attributesOf(evaluator, "x"));
		assertEquals(Map.of("a", "1", "b", "1", "c", "1"), attributesOf(evaluator, "y"));
	}

	@Test
	void environmentIsEmpty() {
		// the sandbox of Jawk keeps ENVIRON empty, also when it is reached through SYMTAB
		// evaluated in key order: count, path, symtab
		final MappingEvaluator evaluator = evaluator(
			attributes(
				"count",
				"= length(ENVIRON)",
				"path",
				"= \"[\" ENVIRON[\"PATH\"] \"]\"",
				"symtab",
				"= length(SYMTAB[\"ENVIRON\"])"
			)
		);
		assertEquals(Map.of("count", "0", "path", "[]", "symtab", "0"), attributesOf(evaluator, "x"));
	}

	@Test
	void notFiniteHasNoValue() {
		// An overflow, computed or constant, is no value: never the text "Infinity"
		final MappingEvaluator evaluator = evaluator(
			attributes("big", "= $1 * 1e308", "constant", "= 1e400", "small", "= $1 * 2")
		);
		assertEquals(Map.of("small", "20"), attributesOf(evaluator, "10"));
	}

	@Test
	void emptyAndInvalidExpressions() throws Exception {
		final MappingEvaluator evaluator = evaluator(attributes("e", "= # todo", "f", "= foo($1)", "g", "="));
		final String logs = logsOf(() -> {
			for (int i = 0; i < 3; i++) {
				assertEquals(Map.of(), attributesOf(evaluator, "1"));
			}
		});
		assertEquals(3, warnings(logs), logs);
	}

	@Test
	void stateFunctionsSeeTheMonitor() {
		final Mapping mapping = metrics("k", "= rate($1)");
		final Monitor monitor = Monitor.builder().build();
		assertEquals(Map.of(), evaluate(evaluator(mapping, 120000L, null), Section.METRICS, List.of("1000"), monitor));
		monitor.getMetric("__k.rate_from", NumberMetric.class).save();
		assertEquals(
			Map.of("k", "8.33333333333333"),
			evaluate(evaluator(mapping, 240000L, null), Section.METRICS, List.of("2000"), monitor)
		);
	}

	/**
	 * A monitor whose counter r was 1000 at 120000 ms, saved as the previous value: the first rate() call answers.
	 */
	private static Monitor rateMonitor() {
		final Monitor monitor = Monitor.builder().build();
		new MetricFactory("host", null).collectNumberMetric(monitor, "__r.rate_from", 1000.0, 120000L);
		monitor.getMetric("__r.rate_from", NumberMetric.class).save();
		return monitor;
	}

	@Test
	void secondStateCall() throws Exception {
		final MappingEvaluator evaluator = evaluator(metrics("r", "= rate($1) + rate($2)"), 240000L, null);
		final Monitor monitor = rateMonitor();
		final String logs = logsOf(() -> {
			for (int i = 0; i < 3; i++) {
				assertEquals(Map.of(), evaluate(evaluator, Section.METRICS, List.of("3000", "4000"), monitor));
			}
		});
		assertEquals(1, warnings(logs), logs);
		assertTrue(logs.contains("a second call of a function that keeps a state"), logs);
		assertEquals(3000.0, CollectHelper.getNumberMetricValue(monitor, "__r.rate_from", false));
	}

	@Test
	void missingColumnWarnsOnce() throws Exception {
		final MappingEvaluator evaluator = evaluator(attributes("c", "= $5"));
		final String logs = logsOf(() -> {
			for (int i = 0; i < 3; i++) {
				assertEquals(Map.of("c", ""), attributesOf(evaluator, SECRET, SECRET));
			}
		});
		assertEquals(1, warnings(logs), logs);
		assertFalse(logs.contains(SECRET), logs);

		// also when the mapping has an AWK value, for a column past the end and for a null cell
		final MappingEvaluator withAwk = evaluator(attributes("c", "= $5", "n", "= $1", "x", "= $2 * 2"));
		final String awkLogs = logsOf(
			() -> assertEquals(
				Map.of("c", "", "n", "", "x", "4"),
				evaluate(withAwk, Section.ATTRIBUTES, Arrays.asList(null, "2"), null)
			)
		);
		assertEquals(2, warnings(awkLogs), awkLogs);
	}

	private static final String PREPARE_INPUT = "${source::monitors.disk.discovery.sources.text}";

	/**
	 * A mapping that prepares with the script, on the text source of its job when <code>withInput</code>.
	 */
	private static Mapping prepareMapping(final String script, final boolean withInput, final String... attributes) {
		return Mapping.builder()
			.prepare(new Mapping.Prepare(withInput ? PREPARE_INPUT : null, script, false))
			.attributes(section(attributes))
			.build();
	}

	/**
	 * The evaluator of a mapping, on a host where the text source of the job stored the text (nothing for
	 * <code>null</code>).
	 */
	private static MappingEvaluator prepared(
		final Mapping mapping,
		final String text,
		final Connector connector,
		final Map<String, Object> namedSources
	) {
		final TelemetryManager telemetryManager = TelemetryManager.builder().build();
		if (text != null) {
			telemetryManager.getHostProperties()
				.getConnectorNamespace(JOB_INFO.getConnectorId())
				.addSourceResult(PREPARE_INPUT, SourceResult.ofText(text));
		}
		return new MappingEvaluator(telemetryManager, connector, mapping, JOB_INFO, 0L, namedSources);
	}

	private static MappingEvaluator prepared(final String script, final String text, final String... attributes) {
		return prepared(prepareMapping(script, true, attributes), text, new Connector(), null);
	}

	@Test
	void prepareScalarsAndArraysFeedTheValues() {
		final MappingEvaluator evaluator = prepared(
			"""
				BEGIN { errors = 0 }
				/^Name: / { name = $2 }
				/^Temp / { temp[$2] = $3 }
				/^[0-9]+ error/ { errors = $1 }
				END { lines = NR }
				""",
			"Name: array0\nTemp d1 40\nTemp d2 45\n3 errors found\n",
			"id",
			"= $1",
			"array",
			"= name",
			"errors",
			"= errors + 0",
			"lines",
			"= lines",
			"temperature",
			"= temp[$1]"
		);
		assertFalse(evaluator.hasFailedPrepare());
		// The script ran once, when the evaluator was built: each row reads what it left
		assertEquals(
			Map.of("id", "d1", "array", "array0", "errors", "3", "lines", "4", "temperature", "40"),
			attributesOf(evaluator, "d1")
		);
		assertEquals(
			Map.of("id", "d2", "array", "array0", "errors", "3", "lines", "4", "temperature", "45"),
			attributesOf(evaluator, "d2")
		);
		// A key that the array does not hold is the empty text
		assertEquals(
			Map.of("id", "d3", "array", "array0", "errors", "3", "lines", "4", "temperature", ""),
			attributesOf(evaluator, "d3")
		);

		// The functions of an awk compute (join, toupper, gensub) work in prepare
		final MappingEvaluator functions = prepared(
			"/^Name: / { name = join(\"-\", toupper($2), gensub(/a/, \"b\", \"g\", $2)) }",
			"Name: aaa\n",
			"name",
			"= name"
		);
		assertEquals(Map.of("name", "AAA-bbb"), attributesOf(functions));
	}

	/**
	 * A persistent prepare script keeps the globals it leaves from one evaluator (one run of the job) to the next, on
	 * its host and for its monitor: not what the values assign, not the connector values, not after a failure.
	 */
	@Test
	void persistentPrepareKeepsItsGlobals() {
		final TelemetryManager telemetryManager = TelemetryManager.builder().build();
		final Connector connector = new Connector();
		connector.setConstants(Map.of("LIMIT", "100"));
		final Mapping mapping = Mapping.builder()
			.prepare(new Mapping.Prepare(PREPARE_INPUT, "/fail/ { exit 3 } { lines++ } END { LIMIT = LIMIT + 1 }", true))
			.attributes(section("lines", "= lines", "limit", "= LIMIT", "seen", "= ++seen"))
			.build();
		final BiFunction<String, JobInfo, Map<String, String>> poll = (text, jobInfo) -> {
			telemetryManager.getHostProperties()
				.getConnectorNamespace(JOB_INFO.getConnectorId())
				.addSourceResult(PREPARE_INPUT, SourceResult.ofText(text));
			final MappingEvaluator evaluator = new MappingEvaluator(telemetryManager, connector, mapping, jobInfo, 0L, null);
			return evaluator.hasFailedPrepare() ? null : attributesOf(evaluator);
		};

		assertEquals(Map.of("lines", "2", "limit", "101", "seen", "1"), poll.apply("a\nb\n", JOB_INFO));
		// What the values assign is not kept, nor is the connector value that the script changed
		assertEquals(Map.of("lines", "3", "limit", "101", "seen", "1"), poll.apply("c\n", JOB_INFO));
		// A failed run keeps nothing
		assertNull(poll.apply("d\nfail\n", JOB_INFO));
		assertEquals(Map.of("lines", "4", "limit", "101", "seen", "1"), poll.apply("e\n", JOB_INFO));

		// Another monitor of a job that runs once per monitor, another job, another host: their own globals
		assertEquals(
			Map.of("lines", "1", "limit", "101", "seen", "1"),
			poll.apply("a\n", JOB_INFO.toBuilder().monitorId("m1").build())
		);
		assertEquals(
			Map.of("lines", "1", "limit", "101", "seen", "1"),
			poll.apply("a\n", JOB_INFO.toBuilder().jobName("collect").build())
		);
		assertEquals(
			Map.of("lines", "1", "limit", "101", "seen", "1"),
			attributesOf(prepared(mapping, "a\n", connector, null))
		);

		// Not persistent: every run starts with no variable
		final Mapping stateless = prepareMapping("{ lines++ }", true, "lines", "= lines");
		final MappingEvaluator first = new MappingEvaluator(telemetryManager, connector, stateless, JOB_INFO, 0L, null);
		assertEquals("1", attributesOf(first).get("lines"));
		final MappingEvaluator second = new MappingEvaluator(telemetryManager, connector, stateless, JOB_INFO, 0L, null);
		assertEquals("1", attributesOf(second).get("lines"));
	}

	@Test
	void prepareIsLenientWhileTheValuesAreStrict() throws Exception {
		final String text = "a 1\nb " + SECRET + "\nc 3\n";
		// The script reads what a device wrote: a text that is not a number is 0, as in an awk source, and so are a
		// variable never assigned and a field the line does not have
		final MappingEvaluator evaluator = prepared(
			"{ total += $2; count += ($2 == $2 + 0) + $9 + never }\nEND { label = \"N/A\" }",
			text,
			"total",
			"= total",
			"mean",
			"= total / count",
			"label",
			"= label",
			"double",
			"= label * 2"
		);
		// The values are strict again: "= label * 2" has no value, where the script would have computed 0
		final String logs = logsOf(
			() -> assertEquals(Map.of("total", "4", "mean", "2", "label", "N/A"), attributesOf(evaluator))
		);
		assertFalse(evaluator.hasFailedPrepare());
		assertEquals(0, warnings(logs), logs);
	}

	@Test
	void scalarThatPrepareNeverSetsIsTheEmptyText() {
		final Mapping mapping = prepareMapping("""
			BEGIN { errors = 0 }
			/^Name: / { name = $2 }
			/^Sensor ID: / { id = $3 }
			/^[0-9]+ error/ { errors = $1 }
			""", true, "id", "= id", "both", "= name \"-\" id", "errors", "= errors", "double", "= id * 2");
		// No Sensor ID line: id is an AWK variable that was never assigned, the empty text, and not a number. A default is
		// set in BEGIN
		assertEquals(
			Map.of("id", "", "both", "cpu0-", "errors", "0"),
			attributesOf(prepared(mapping, "Name: cpu0\n", new Connector(), null))
		);
		assertEquals(
			Map.of("id", "42", "both", "cpu0-42", "errors", "3", "double", "84"),
			attributesOf(prepared(mapping, "Name: cpu0\nSensor ID: 42\n3 errors\n", new Connector(), null))
		);
	}

	@Test
	void prepareReadsATableRowByRow() {
		final TelemetryManager telemetryManager = TelemetryManager.builder().build();
		telemetryManager.getHostProperties()
			.getConnectorNamespace(JOB_INFO.getConnectorId())
			.addSourceResult(
				PREPARE_INPUT,
				SourceResult.ofTable(List.of(List.of("d1", "40 C; ok"), List.of("d2", "45"), List.of("d3")))
			);
		// The cells are the fields, whatever they hold: nothing is joined and split again
		final MappingEvaluator evaluator = new MappingEvaluator(
			telemetryManager,
			new Connector(),
			prepareMapping(
				"{ temp[$1] = $2; fields = fields NF }\nEND { rows = NR }",
				true,
				"temperature",
				"= temp[$1]",
				"fields",
				"= fields",
				"rows",
				"= rows"
			),
			JOB_INFO,
			0L,
			null
		);
		assertFalse(evaluator.hasFailedPrepare());
		assertEquals(Map.of("temperature", "40 C; ok", "fields", "221", "rows", "3"), attributesOf(evaluator, "d1"));
	}

	@Test
	void prepareWinsOverAConstantOfTheSameName() {
		final Connector connector = connector(Map.of("MODEL", "fromConstant", "VENDOR", "Acme"), Map.of("scale", "2"));
		final Mapping mapping = prepareMapping("""
			BEGIN { seen = MODEL; vendor = VENDOR; scale = scale * 10 }
			/^Model: / { MODEL = $2 }
			""", true, "model", "= MODEL", "seen", "= seen", "vendor", "= vendor \"/\" VENDOR", "scale", "= scale + 0");
		// The constant is the initial value of the variable in the script; what the script leaves is what the values read
		assertEquals(
			Map.of("model", "fromPrepare", "seen", "fromConstant", "vendor", "Acme/Acme", "scale", "20"),
			attributesOf(prepared(mapping, "Model: fromPrepare\n", connector, null))
		);
		// A constant that the script only reads, or does not assign this time, is still there
		assertEquals(
			Map.of("model", "fromConstant", "seen", "fromConstant", "vendor", "Acme/Acme", "scale", "20"),
			attributesOf(prepared(mapping, "Nothing\n", connector, null))
		);
		// Also when the only rule that names it does not run
		final Mapping named = prepareMapping(
			"/^Model: / { seen = VENDOR; MODEL = $2 }",
			true,
			"model",
			"= MODEL",
			"vendor",
			"= VENDOR"
		);
		assertEquals(
			Map.of("model", "fromConstant", "vendor", "Acme"),
			attributesOf(prepared(named, "Nothing\n", connector, null))
		);
	}

	@Test
	void failedPrepareMapsNothing() throws Exception {
		final String text = "Name: " + SECRET + "\n";
		final Map<String, String> failures = Map.of(
			// does not compile
			"/^Name: / { name = \n",
			"does not compile",
			// the sandbox, at compile time too
			"/^Name: / { getline line < \"/etc/passwd\" }",
			"does not compile",
			// a mapping function is not a function of an awk compute
			"/^Name: / { name = megaBit2Bit($2) }",
			"does not compile",
			// throws
			"/^Name: / { name = $2 }\nEND { if (match(name, \"(\")) x = 1 }",
			"failed with AwkRuntimeException",
			"/^Name: / { name = $2; exit 3 }",
			"exited with code 3",
			// an embedded file that the connector does not have
			"${file::7}",
			"does not reference one embedded file of the connector"
		);
		for (final Map.Entry<String, String> failure : failures.entrySet()) {
			final MappingEvaluator[] evaluator = new MappingEvaluator[1];
			final String logs = logsOf(() -> evaluator[0] = prepared(failure.getKey(), text, "name", "= name"));
			assertTrue(evaluator[0].hasFailedPrepare(), failure.getKey());
			assertEquals(1, warnings(logs), logs);
			assertTrue(logs.contains("the prepare script " + failure.getValue()), logs);
			assertFalse(logs.contains(SECRET), logs);
		}

		// The script reads a source that failed, of another job or of beforeAll: as a source that reads it, it fails
		final TelemetryManager telemetryManager = TelemetryManager.builder().build();
		telemetryManager.getHostProperties()
			.getConnectorNamespace(JOB_INFO.getConnectorId())
			.addSourceResult(PREPARE_INPUT, SourceResult.failed("No answer"));
		final Mapping readsFailed = prepareMapping("END { name = NR }", true, "name", "= name");
		final MappingEvaluator[] failedInput = new MappingEvaluator[1];
		final String failedInputLogs = logsOf(
			() -> failedInput[0] = new MappingEvaluator(telemetryManager, new Connector(), readsFailed, JOB_INFO, 0L, null)
		);
		assertTrue(failedInput[0].hasFailedPrepare());
		assertTrue(failedInputLogs.contains("the prepare script reads a source that failed"), failedInputLogs);

		// The script fails the mapping also when no value is an expression
		final MappingEvaluator legacyOnly = prepared("{ name = \n", text, "id", "$1");
		assertTrue(legacyOnly.hasFailedPrepare());
		assertFalse(legacyOnly.hasAvm());

		// exit and exit 0 end the script: what it set before is kept, its END rules run, and what it did not set is an
		// AWK variable that was never assigned
		for (final String exit : List.of("exit", "exit 0")) {
			final MappingEvaluator evaluator = prepared(
				"/^Name: / { name = $2; " + exit + " }\n/^Other: / { other = $2 }\nEND { ended = 1 }",
				"Name: a\nOther: b\n",
				"name",
				"= name",
				"other",
				"= other",
				"ended",
				"= ended",
				// The values are strict again after an exit too: no value, where the lenient script would compute 0
				"double",
				"= name * 2"
			);
			assertFalse(evaluator.hasFailedPrepare(), exit);
			assertEquals(Map.of("name", "a", "other", "", "ended", "1"), attributesOf(evaluator), exit);
		}

		// No script, or a blank one: no prepare
		for (final String script : Arrays.asList(null, "", " \n")) {
			final MappingEvaluator evaluator = prepared(script, text, "name", "= name \"\"");
			assertFalse(evaluator.hasFailedPrepare());
			assertEquals(Map.of("name", ""), attributesOf(evaluator));
		}
	}

	@Test
	void whatPreparePrintsGoesNowhere() throws Exception {
		final PrintStream previousOut = System.out;
		final ByteArrayOutputStream out = new ByteArrayOutputStream();
		System.setOut(new PrintStream(out, true, UTF_8));
		final String logs;
		try {
			logs = logsOf(() -> {
				final MappingEvaluator evaluator = prepared(
					"{ print \"LEAK \" $0 }\nEND { printf \"LEAKF %s\\n\", NR; lines = NR }",
					SECRET + "\n" + SECRET + "\n",
					"lines",
					"= lines"
				);
				assertFalse(evaluator.hasFailedPrepare());
				assertEquals(Map.of("lines", "2"), attributesOf(evaluator));
			});
		} finally {
			System.setOut(previousOut);
		}
		assertEquals("", out.toString(UTF_8));
		assertFalse(logs.contains("LEAK"), logs);
		assertFalse(logs.contains(SECRET), logs);
	}

	@Test
	void sourcesOfTheRunAreVariablesOfPrepare() {
		final Map<String, Object> namedSources = Map.of(
			"model",
			"X1\nline 2",
			"speeds",
			List.of(List.of("eth0", "1000"), List.of("eth1", "10000"))
		);
		// No input: the script has its BEGIN and END rules, and no line
		final MappingEvaluator evaluator = prepared(
			prepareMapping(
				"BEGIN { n = split(model, lines, \"\\n\"); first = lines[1]; speed = speeds[1][1] }\nEND { read = NR }",
				false,
				"first",
				"= first",
				"n",
				"= n",
				"speed",
				"= speed",
				"read",
				"= read",
				"model",
				"= model"
			),
			null,
			new Connector(),
			namedSources
		);
		assertFalse(evaluator.hasFailedPrepare());
		assertEquals(
			Map.of("first", "X1", "n", "2", "speed", "10000", "read", "0", "model", "X1\nline 2"),
			attributesOf(evaluator)
		);

		// An input that stored nothing gives no line
		final MappingEvaluator nothingStored = prepared("END { read = NR }", null, "read", "= read");
		assertFalse(nothingStored.hasFailedPrepare());
		assertEquals(Map.of("read", "0"), attributesOf(nothingStored));
	}

	@Test
	void hostTimeOnTheClockOfTheHost() {
		final TelemetryManager telemetryManager = TelemetryManager.builder().build();
		telemetryManager.getHostProperties().setClockOffset(86400L);
		final MappingEvaluator evaluator = new MappingEvaluator(
			telemetryManager,
			new Connector(),
			prepareMapping(
				"BEGIN { prepared = hostTime() - systime() }",
				false,
				"prepared",
				"= sprintf(\"%.0f\", prepared / 3600)",
				"value",
				"= sprintf(\"%.0f\", (hostTime() - systime()) / 3600)"
			),
			JOB_INFO,
			0L,
			null
		);
		assertEquals(Map.of("prepared", "24", "value", "24"), attributesOf(evaluator));
	}

	private static Mapping ofEntries(final String where, final String... keysAndValues) {
		return Mapping.builder()
			.forEachEntryOf("${source::o}")
			.source("${source::o}")
			.entryAs("item")
			.where(where)
			.attributes(section(keysAndValues))
			.build();
	}

	/**
	 * The attributes of each entry, null for one that is left out.
	 */
	private static List<Map<String, String>> attributesOfEntries(
		final MappingEvaluator evaluator,
		final Object document
	) {
		final List<Map<String, String>> all = new ArrayList<>();
		for (final Object item : evaluator.items(SourceResult.ofObject(document))) {
			all.add(evaluator.next(item) == null ? null : evaluator.evaluate(Section.ATTRIBUTES, null));
		}
		return all;
	}

	@Test
	void entriesOfAnyShape() {
		// An entry of another shape than the others has no member, and does not change what the next ones give
		final Mapping mapping = ofEntries(null, "a", "= item[\"a\"]", "b", "= item[\"b\"][\"c\"]");
		assertEquals(
			List.of(
				Map.of("a", "1", "b", "x"),
				Map.of("a", "", "b", ""),
				Map.of("a", "2", "b", ""),
				Map.of("a", "", "b", "")
			),
			attributesOfEntries(
				evaluator(mapping),
				List.of(Map.of("a", 1L, "b", Map.of("c", "x")), "a text", Map.of("a", 2L), List.of("x"))
			)
		);
		// A list of texts
		assertEquals(
			List.of(Map.of("t", "x!", "k", "0"), Map.of("t", "y!", "k", "1")),
			attributesOfEntries(evaluator(ofEntries(null, "t", "= item \"!\"", "k", "= entryKey")), List.of("x", "y"))
		);
		// A text where the mapping reads a member has no value
		assertEquals(
			List.of(Map.of(), Map.of("b", "z")),
			attributesOfEntries(
				evaluator(ofEntries(null, "b", "= item[\"b\"][\"c\"]")),
				List.of(Map.of("b", "text"), Map.of("b", Map.of("c", "z")))
			)
		);
	}

	@Test
	void entryHidesASourceOfItsName() {
		final MappingEvaluator evaluator = evaluator(
			ofEntries(null, "a", "= item[\"a\"] other parents[0][\"x\"]"),
			0L,
			Map.of("item", "hidden", "other", "!", "parents", "hidden")
		);
		assertEquals(List.of(Map.of("a", "1!")), attributesOfEntries(evaluator, List.of(Map.of("a", 1L))));
	}

	@Test
	void whereLeavesOut() throws Exception {
		final Object document = List.of(Map.of("a", 1L), Map.of("a", 0L), Map.of("a", "x"), Map.of());
		assertEquals(
			Arrays.asList(Map.of("i", "1"), null, Map.of("i", "x"), null),
			attributesOfEntries(evaluator(ofEntries("= item[\"a\"]", "i", "= item[\"a\"]")), document)
		);
		// A condition without a value leaves the entry out, and says it once without the value
		final String logs = logsOf(
			() -> assertEquals(
				Arrays.asList(null, null, null, null),
				attributesOfEntries(evaluator(ofEntries("= translate(\"T\", item[\"a\"])", "i", "= item[\"a\"]")), document)
			)
		);
		assertEquals(1, warnings(logs), logs);
		assertTrue(logs.contains("the where condition"), logs);
	}
}
