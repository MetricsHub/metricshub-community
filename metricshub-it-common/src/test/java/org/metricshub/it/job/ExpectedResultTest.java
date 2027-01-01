package org.metricshub.it.job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.metricshub.engine.telemetry.MetricFactory;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.AbstractMetric;
import org.metricshub.engine.telemetry.metric.NumberMetric;
import org.metricshub.engine.telemetry.metric.StateSetMetric;

class ExpectedResultTest {

	private static final String EXPECTED = """
		connector/connector_Test:
		  attributes:
		    id: "Test"
		  metrics:
		    metricshub.connector.status: "ok"
		fan/Test_fan_1:
		  attributes:
		    id: "1"
		    name: "Fan 1"
		  conditionalCollection:
		    hw.fan.speed: "1"
		  legacyTextParameters:
		    StatusInformation: "Spinning"
		  discoveryMetrics:
		    hw.fan.speed.limit: 500
		  metrics:
		    hw.fan.speed: 5000
		    hw.fan.speed_ratio: 0.75
		    hw.status{hw.type="fan"}: "ok"
		host/localhost:
		  endpoint: true
		  attributes:
		    id: "localhost"
		""";

	private static void add(final Monitor monitor, final AbstractMetric metric) {
		metric.setCollectTime(2000L);
		metric.setPreviousCollectTime(1000L);
		metric.setAttributes(MetricFactory.extractAttributesFromMetricName(metric.getName()));
		monitor.getMetrics().put(metric.getName(), metric);
	}

	private static NumberMetric number(final String name, final double value) {
		return NumberMetric.builder().name(name).value(value).build();
	}

	private static StateSetMetric state(final String name, final String value) {
		return StateSetMetric.builder().name(name).value(value).stateSet(new String[] { "ok", "failed" }).build();
	}

	private static Monitor monitor(final String type, final String id, final Map<String, String> attributes) {
		return Monitor.builder().type(type).id(id).attributes(new HashMap<>(attributes)).discoveryTime(1000L).build();
	}

	/** The monitors of {@link #EXPECTED}, not sorted, with everything that is not compared. */
	private static TelemetryManager telemetry() {
		final Monitor fan = monitor("fan", "Test_fan_1", Map.of("name", "Fan 1", "id", "1", "__id_count", "7"));
		fan.getConditionalCollection().put("hw.fan.speed", "1");
		fan.getLegacyTextParameters().put("StatusInformation", "Spinning");
		add(fan, state("hw.status{hw.type=\"fan\"}", "ok"));
		add(fan, number("hw.fan.speed_ratio", 0.75));
		add(fan, number("hw.fan.speed", 5000));
		final NumberMetric limit = number("hw.fan.speed.limit", 500);
		limit.setResetMetricTime(true);
		add(fan, limit);

		final Monitor host = monitor("host", "localhost", Map.of("id", "localhost", "agent.host.name", "my-laptop"));
		host.setIsEndpoint(true);
		add(host, number("metricshub.job.duration{job.type=\"collect\"}", 0.052));

		final Monitor connector = monitor("connector", "connector_Test", Map.of("id", "Test"));
		connector.getLegacyTextParameters().put("StatusInformation", "Executed CommandLineCriterion Criterion: ...");
		add(connector, state("metricshub.connector.status", "ok"));

		final TelemetryManager telemetryManager = new TelemetryManager();
		List.of(host, fan, connector)
			.forEach(
				monitor -> telemetryManager.getMonitors()
					.computeIfAbsent(monitor.getType(), _ -> new ConcurrentHashMap<>())
					.put(monitor.getId(), monitor)
			);
		return telemetryManager;
	}

	private static Monitor fan(final TelemetryManager telemetryManager) {
		return telemetryManager.findMonitorByTypeAndId("fan", "Test_fan_1");
	}

	private static List<String> verify(final String expected, final TelemetryManager actual) throws IOException {
		return ExpectedResult.verify(
			new ByteArrayInputStream(expected.getBytes(StandardCharsets.UTF_8)),
			actual.getVo().getMonitors()
		);
	}

	private static List<String> verifyAfter(final Consumer<TelemetryManager> change) throws IOException {
		final TelemetryManager actual = telemetry();
		change.accept(actual);
		return verify(EXPECTED, actual);
	}

	@Test
	void testToYaml() throws IOException {
		assertEquals(EXPECTED, ExpectedResult.toYaml(ExpectedResult.of(telemetry().getVo().getMonitors())));
	}

	@Test
	void testVerifySame() throws IOException {
		assertEquals(List.of(), verifyAfter(_ -> {}));
	}

	@Test
	void testVerifyIgnoresWhatIsNotCompared() throws IOException {
		assertEquals(List.of(), verifyAfter(actual -> {
			fan(actual).addAttribute("__id_count", "8");
			fan(actual).getMetric("hw.fan.speed", NumberMetric.class).getAttributes().put("server.port", "1161");
			fan(actual).getMetric("hw.fan.speed", NumberMetric.class).setCollectTime(9999L);
			fan(actual).getMetric("hw.fan.speed", NumberMetric.class).setPreviousValue(1.0);
			actual.findMonitorByTypeAndId("connector", "connector_Test")
				.getLegacyTextParameters()
				.put("StatusInformation", "Another report");
		}));
	}

	@Test
	void testVerifyDifferences() throws IOException {
		final String fan = "fan/Test_fan_1: ";
		assertEquals(
			List.of(fan + "metrics: hw.fan.speed: expected <5000> but was <4999>"),
			verifyAfter(actual -> add(fan(actual), number("hw.fan.speed", 4999)))
		);
		assertEquals(
			List.of(fan + "metrics: hw.status{hw.type=\"fan\"}: expected <ok> but was <failed>"),
			verifyAfter(actual -> add(fan(actual), state("hw.status{hw.type=\"fan\"}", "failed")))
		);
		// The expected number is a state
		assertEquals(
			List.of(fan + "metrics: hw.fan.speed: expected <5000> but was <5000>"),
			verifyAfter(actual -> add(fan(actual), state("hw.fan.speed", "5000")))
		);
		assertEquals(
			List.of(fan + "metrics: missing hw.fan.speed"),
			verifyAfter(actual -> fan(actual).getMetrics().remove("hw.fan.speed"))
		);
		// A discovery metric that is now collected
		assertEquals(
			List.of(
				fan + "discoveryMetrics: missing hw.fan.speed.limit",
				fan + "metrics: unexpected hw.fan.speed.limit: <500>"
			),
			verifyAfter(actual -> add(fan(actual), number("hw.fan.speed.limit", 500)))
		);
		assertEquals(
			List.of(fan + "attributes: name: expected <Fan 1> but was <Fan 2>"),
			verifyAfter(actual -> fan(actual).addAttribute("name", "Fan 2"))
		);
		assertEquals(
			List.of(fan + "attributes: missing name"),
			verifyAfter(actual -> fan(actual).getAttributes().remove("name"))
		);
		assertEquals(
			List.of(fan + "conditionalCollection: missing hw.fan.speed"),
			verifyAfter(actual -> fan(actual).getConditionalCollection().clear())
		);
		assertEquals(
			List.of(fan + "attributes: unexpected other: <new>"),
			verifyAfter(actual -> fan(actual).addAttribute("other", "new"))
		);
		assertEquals(
			List.of(fan + "metrics: unexpected hw.fan.other: <0>"),
			verifyAfter(actual -> add(fan(actual), number("hw.fan.other", 0)))
		);
		assertEquals(
			List.of("host/localhost: legacyTextParameters: unexpected Text: <value>"),
			verifyAfter(
				actual -> actual.findMonitorByTypeAndId("host", "localhost").getLegacyTextParameters().put("Text", "value")
			)
		);
		assertEquals(
			List.of(fan + "legacyTextParameters: StatusInformation: expected <Spinning> but was <Stopped>"),
			verifyAfter(actual -> fan(actual).getLegacyTextParameters().put("StatusInformation", "Stopped"))
		);
		assertEquals(
			List.of("host/localhost: endpoint: expected true but was false"),
			verifyAfter(actual -> actual.findMonitorByTypeAndId("host", "localhost").setIsEndpoint(false))
		);
		assertEquals(
			List.of(fan + "attributes of hw.status{hw.type=\"fan\"}: expected {hw.type=fan} but was {}"),
			verifyAfter(
				actual -> fan(actual).getMetric("hw.status{hw.type=\"fan\"}", StateSetMetric.class)
					.setAttributes(new HashMap<>())
			)
		);
		assertEquals(
			List.of(fan + "name of hw.fan.speed: was hw.fan.speed_wrong"),
			verifyAfter(actual -> fan(actual).getMetric("hw.fan.speed", NumberMetric.class).setName("hw.fan.speed_wrong"))
		);
		assertEquals(List.of(fan + "no discovery time"), verifyAfter(actual -> fan(actual).setDiscoveryTime(null)));
		assertEquals(
			List.of(fan + "no collect time: hw.fan.speed"),
			verifyAfter(actual -> fan(actual).getMetric("hw.fan.speed", NumberMetric.class).setCollectTime(null))
		);
	}

	@Test
	void testVerifyIgnoresRepeatedTotals() throws IOException {
		final String total = "__hw.fan.speed.fake_counter";
		// In the result only, then in the file only, as in a file written by a previous version
		assertEquals(List.of(), verifyAfter(actual -> add(fan(actual), number(total, 5000))));
		final String expected = EXPECTED.replace("    hw.fan.speed: 5000", "    " + total + ": 1\n    hw.fan.speed: 5000");
		assertEquals(List.of(), verify(expected, telemetry()));
	}

	@Test
	void testVerifyAnyNumber() throws IOException {
		final String expected = EXPECTED.replace("hw.fan.speed: 5000", "hw.fan.speed: \"*\"");
		final String metrics = "fan/Test_fan_1: metrics: ";
		final TelemetryManager actual = telemetry();
		assertEquals(List.of(), verify(expected, actual));
		add(fan(actual), number("hw.fan.speed", 12.5));
		assertEquals(List.of(), verify(expected, actual));
		add(fan(actual), state("hw.fan.speed", "ok"));
		assertEquals(List.of(metrics + "hw.fan.speed: expected <*> but was <ok>"), verify(expected, actual));
		fan(actual).getMetrics().remove("hw.fan.speed");
		assertEquals(List.of(metrics + "missing hw.fan.speed"), verify(expected, actual));
	}

	@Test
	void testVerifyMonitors() throws IOException {
		assertEquals(List.of("fan/Test_fan_1: missing monitor"), verifyAfter(actual -> actual.getMonitors().remove("fan")));
		final Consumer<TelemetryManager> addFan = actual -> actual.getMonitors()
			.get("fan")
			.put("Test_fan_2", monitor("fan", "Test_fan_2", Map.of("id", "2")));
		assertEquals(List.of("fan/Test_fan_2: unexpected monitor"), verifyAfter(addFan));
	}

	@Test
	void testVerifyRefusesUnknownOrRepeatedKeys() {
		assertThrows(
			IOException.class,
			() -> verify(EXPECTED.replace("discoveryMetrics:", "discoveryMetric:"), telemetry())
		);
		assertThrows(IOException.class, () -> verify(EXPECTED.replace("name:", "id:"), telemetry()));
	}

	@ParameterizedTest
	@CsvSource(
		{
			"0, 0",
			"-3, -3",
			"893474319755, 893474319755",
			"9007199254740991, 9007199254740991",
			"1.8446744073709552E19, 1.8446744073709552E19",
			"0.1, 0.1",
			"NaN, \"NaN\"" }
	)
	void testNumbers(final double value, final String written) throws IOException {
		final TelemetryManager actual = telemetry();
		add(fan(actual), number("hw.fan.speed", value));
		final String yaml = ExpectedResult.toYaml(ExpectedResult.of(actual.getVo().getMonitors()));
		assertTrue(yaml.contains("    hw.fan.speed: " + written + "\n"), yaml);
		assertEquals(List.of(), verify(yaml, actual));
	}

	@ParameterizedTest
	@ValueSource(
		strings = {
			"",
			" ",
			"1.0",
			"007",
			"1e5",
			"00000000:05:00.0",
			"2026-12-31",
			"on",
			"no",
			"null",
			"~",
			"- a",
			"a: b # c",
			"%{x}",
			"\"quoted\" 'text' \\",
			"two\nlines\n",
			"  \n indented\r\n\ttab ",
			"\u0000\u001b\u0085\u2028\ufeff\u00e9\u4e2d\ud83d\ude00" }
	)
	void testTexts(final String text) throws IOException {
		final TelemetryManager actual = telemetry();
		fan(actual).addAttribute("text", text);
		final String metric = "hw.status{hw.type=\"fan\", name=\"" + text + "\"}";
		add(fan(actual), state(metric, text));
		final String yaml = ExpectedResult.toYaml(ExpectedResult.of(actual.getVo().getMonitors()));
		assertEquals(List.of(), verify(yaml, actual), yaml);
	}

	@Test
	void testLongName() throws IOException {
		final TelemetryManager actual = telemetry();
		final String metric = "hw.status{name=\"" + "long name, ".repeat(80) + "\"}";
		add(fan(actual), state(metric, "ok"));
		final String yaml = ExpectedResult.toYaml(ExpectedResult.of(actual.getVo().getMonitors()));
		assertTrue(yaml.contains("    " + metric + ": \"ok\"\n"), yaml);
		assertEquals(List.of(), verify(yaml, actual));
	}

	@Test
	void testWrite(@TempDir final Path directory) throws Exception {
		final Path path = directory.resolve("expected/expected.yaml");
		final int[] replays = { 0 };
		ExpectedResult.write(path, () -> {
			replays[0]++;
			// The first two replays take the same time: they cannot tell which numbers depend on it
			final long elapsed = replays[0] < 3 ? 1000 : 1001;
			final TelemetryManager telemetryManager = telemetry();
			add(fan(telemetryManager), number("hw.energy{hw.type=\"fan\"}", 12.5 * elapsed));
			fan(telemetryManager).getMetrics().values().forEach(metric -> metric.setCollectTime(1000 + elapsed));
			return telemetryManager;
		});
		assertEquals(3, replays[0]);
		assertEquals(
			EXPECTED.replace("    hw.fan.speed: 5000", "    hw.energy{hw.type=\"fan\"}: \"*\"\n    hw.fan.speed: 5000"),
			Files.readString(path)
		);
	}

	@Test
	void testWriteRefusesDifferentReplays(@TempDir final Path directory) {
		final Path path = directory.resolve("expected.yaml");
		final int[] replays = { 0 };
		final var exception = assertThrows(IllegalStateException.class, () -> ExpectedResult.write(path, () -> {
			final TelemetryManager telemetryManager = telemetry();
			fan(telemetryManager).getMetrics().values().forEach(metric -> metric.setCollectTime(2000L + replays[0]));
			fan(telemetryManager).addAttribute("name", "Fan " + ++replays[0]);
			return telemetryManager;
		}));
		assertTrue(exception.getMessage().contains("name: expected <Fan 1> but was <Fan 2>"), exception.getMessage());
		assertFalse(Files.exists(path));
	}

	@Test
	void testWriteWithoutTwoCollects(@TempDir final Path directory) throws Exception {
		final Path path = directory.resolve("expected.yaml");
		ExpectedResult.write(path, () -> {
			final TelemetryManager telemetryManager = telemetry();
			telemetryManager.getVo()
				.getMonitors()
				.forEach(monitor -> monitor.getMetrics().values().forEach(metric -> metric.setPreviousCollectTime(null)));
			return telemetryManager;
		});
		assertEquals(EXPECTED, Files.readString(path));
	}

	@Test
	void testWriteRefusesConstantTime(@TempDir final Path directory) {
		final Path path = directory.resolve("expected.yaml");
		assertThrows(IllegalStateException.class, () -> ExpectedResult.write(path, ExpectedResultTest::telemetry));
		assertFalse(Files.exists(path));
	}

	@ParameterizedTest
	@CsvSource(
		delimiter = ';',
		value = {
			"metricshub.job.duration;true",
			"metricshub.job.duration.last_run;false",
			"metricshub.job.duration{};true",
			"metricshub.job.duration{job.type=\"discovery\", monitor.type=\"connector\"};true",
			"metricshub.job.success;false",
			"metricshub.host.response_time{protocol=\"http\"};true",
			"metricshub.host.requests{state=\"completed\", operation_type=\"snmp\"};true",
			"metricshub.host.requests.total;false",
			"metricshub.system.cpu.usage;false",
			"__storage.io{storage.io.direction=\"read\"}.fake_counter;true",
			"__hw.enclosure.energy.fake_counter;true",
			"__storage.operations{storage.io.direction=\"read\"}.accumulate;true",
			"__hw.enclosure.energy.fake_counter_from;false",
			"__system.cpu.utilization{system.cpu.state=\"idle\"}.rate_from;false" }
	)
	void testIsSkipped(final String metricName, final boolean expected) {
		assertEquals(expected, ExpectedResult.isSkipped(metricName));
	}
}
