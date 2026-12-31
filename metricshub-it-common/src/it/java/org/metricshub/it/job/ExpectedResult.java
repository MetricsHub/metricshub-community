package org.metricshub.it.job;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.common.helpers.KnownMonitorType;
import org.metricshub.engine.telemetry.MetricFactory;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.MonitorsVo;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.AbstractMetric;

/**
 * The <code>expected.yaml</code> files of the integration tests: what a test compares, and nothing else. A file has one
 * entry per monitor, <code>&lt;type&gt;/&lt;id&gt;</code>, sorted, and one line per attribute and per metric.
 */
public final class ExpectedResult {

	/**
	 * The metrics that are not compared: they measure the run itself, and an emulated resource replays recorded
	 * responses without sending any request.
	 */
	private static final Pattern SKIPPED_METRICS = Pattern.compile(
		"metricshub\\.(job\\.duration|host\\.response_time|host\\.requests)(\\{.*\\})?"
	);

	/**
	 * The attributes that are not compared: the rank of the monitor in the MD5 hashes of its siblings, which changes
	 * when an attribute of any of them changes, and the name of the machine that runs the test.
	 */
	private static final Set<String> SKIPPED_ATTRIBUTES = Set.of("__id_count", "agent.host.name");

	/**
	 * The text parameter that is not compared on a connector: the detection report, with the whole responses.
	 */
	private static final String STATUS_INFORMATION = "StatusInformation";

	/**
	 * The number of replays after which {@link #write(Path, Callable)} gives up getting another elapsed time.
	 */
	private static final int MAX_REPLAYS = 20;

	/**
	 * Writes the texts in quotes: without them, YAML reads some as numbers (<code>00000000:05:00.0</code>,
	 * <code>1.0</code>) or as booleans (<code>on</code>). A metric is one line, however long its name or its value.
	 */
	private static final ObjectMapper MAPPER = YAMLMapper.builder()
		.disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER, YAMLGenerator.Feature.SPLIT_LINES)
		.enable(YAMLGenerator.Feature.ALLOW_LONG_KEYS)
		.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
		.build();

	private ExpectedResult() {}

	/**
	 * What is compared on a monitor.
	 *
	 * @param endpoint              Whether the monitor is the endpoint
	 * @param attributes            The attributes
	 * @param conditionalCollection The conditional collection
	 * @param legacyTextParameters  The text parameters
	 * @param discoveryMetrics      The metrics set by the discovery only, whose time is reset at each collect
	 * @param metrics               The other metrics
	 */
	@JsonInclude(JsonInclude.Include.NON_EMPTY)
	@JsonPropertyOrder(
		{ "endpoint", "attributes", "conditionalCollection", "legacyTextParameters", "discoveryMetrics", "metrics" }
	)
	record ExpectedMonitor(
		@JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean endpoint,
		SortedMap<String, String> attributes,
		SortedMap<String, String> conditionalCollection,
		SortedMap<String, String> legacyTextParameters,
		SortedMap<String, Object> discoveryMetrics,
		SortedMap<String, Object> metrics
	) {
		ExpectedMonitor {
			attributes = attributes == null ? new TreeMap<>() : attributes;
			conditionalCollection = conditionalCollection == null ? new TreeMap<>() : conditionalCollection;
			legacyTextParameters = legacyTextParameters == null ? new TreeMap<>() : legacyTextParameters;
			discoveryMetrics = discoveryMetrics == null ? new TreeMap<>() : discoveryMetrics;
			metrics = metrics == null ? new TreeMap<>() : metrics;
		}

		/**
		 * Keep what is compared of the given monitor.
		 *
		 * @param monitor The monitor
		 * @return what is compared
		 */
		static ExpectedMonitor of(final Monitor monitor) {
			final var attributes = new TreeMap<>(monitor.getAttributes());
			attributes.keySet().removeAll(SKIPPED_ATTRIBUTES);

			final var textParameters = new TreeMap<>(monitor.getLegacyTextParameters());
			if (KnownMonitorType.CONNECTOR.getKey().equals(monitor.getType())) {
				textParameters.remove(STATUS_INFORMATION);
			}

			final var discoveryMetrics = new TreeMap<String, Object>();
			final var metrics = new TreeMap<String, Object>();
			monitor.getMetrics().forEach((name, metric) -> {
				if (!isSkipped(name)) {
					(metric.isResetMetricTime() ? discoveryMetrics : metrics).put(name, valueOf(metric));
				}
			});

			return new ExpectedMonitor(
				monitor.isEndpoint(),
				attributes,
				new TreeMap<>(monitor.getConditionalCollection()),
				textParameters,
				discoveryMetrics,
				metrics
			);
		}
	}

	/**
	 * Whether the given metric is not compared.
	 *
	 * @param metricName The name of the metric, with its attributes
	 * @return <code>true</code> when the metric is not compared
	 */
	static boolean isSkipped(final String metricName) {
		return SKIPPED_METRICS.matcher(metricName).matches();
	}

	/**
	 * The value of a metric, as written: a whole number has no decimals and no exponent.
	 *
	 * @param metric The metric
	 * @return a {@link Long}, a {@link Double} or a {@link String}
	 */
	private static Object valueOf(final AbstractMetric metric) {
		final Object value = metric.getValue();
		if (value instanceof Double number) {
			if (!Double.isFinite(number)) {
				return number.toString();
			}
			// Below 2^53, a whole double is exactly a long
			if (number == Math.rint(number) && Math.abs(number) < 1L << 53) {
				return number.longValue();
			}
		}
		return value;
	}

	/**
	 * Keep what is compared of the given monitors.
	 *
	 * @param monitors The monitors
	 * @return what is compared, by <code>type/id</code>
	 */
	static SortedMap<String, ExpectedMonitor> of(final Collection<Monitor> monitors) {
		final var result = new TreeMap<String, ExpectedMonitor>();
		monitors.forEach(monitor -> result.put(monitor.getType() + "/" + monitor.getId(), ExpectedMonitor.of(monitor)));
		return result;
	}

	/**
	 * Write the given monitors as YAML.
	 *
	 * @param monitors The monitors, by <code>type/id</code>
	 * @return the YAML text, with LF line endings
	 * @throws IOException when the monitors cannot be written
	 */
	static String toYaml(final SortedMap<String, ExpectedMonitor> monitors) throws IOException {
		return MAPPER.writeValueAsString(monitors);
	}

	/**
	 * Write the <code>expected.yaml</code> file of a replay. The replay runs twice, with a different time between the
	 * discovery and the collect: the numbers that differ (a rate, a counter made from a rate) depend on this time, and
	 * are not written.
	 *
	 * @param path   The file to write
	 * @param replay Runs the replay from scratch and returns its result
	 * @throws Exception when a replay fails, or when the two replays differ by more than some numbers
	 */
	public static void write(final Path path, final Callable<TelemetryManager> replay) throws Exception {
		final List<Monitor> first = replay.call().getVo().getMonitors();
		List<Monitor> second = replay.call().getVo().getMonitors();
		// Without two collects (no connector detected), nothing depends on the time between them
		for (int replays = 2; elapsedTime(first) != 0 && elapsedTime(first) == elapsedTime(second); replays++) {
			if (replays == MAX_REPLAYS) {
				throw new IllegalStateException("The time between the discovery and the collect is always the same.");
			}
			second = replay.call().getVo().getMonitors();
		}

		final var expected = of(first);
		final var other = of(second);
		final List<String> omitted = removeVaryingNumbers(expected, other);

		final List<String> differences = compare(expected, other);
		differences.addAll(compare(other, expected));
		if (!differences.isEmpty()) {
			throw new IllegalStateException("Two replays give different results:\n" + String.join("\n", differences));
		}

		Files.createDirectories(path.toAbsolutePath().getParent());
		Files.writeString(path, toYaml(expected));
		omitted.forEach(metric -> System.out.println("Not in " + path + ", the value depends on the time: " + metric));
	}

	/**
	 * The time between the last two collects of the monitors.
	 *
	 * @param monitors The monitors
	 * @return the time in milliseconds, 0 without two collects
	 */
	private static long elapsedTime(final Collection<Monitor> monitors) {
		return monitors.stream()
			.flatMap(monitor -> monitor.getMetrics().values().stream())
			.filter(metric -> metric.getCollectTime() != null && metric.getPreviousCollectTime() != null)
			.mapToLong(metric -> metric.getCollectTime() - metric.getPreviousCollectTime())
			.max()
			.orElse(0);
	}

	/**
	 * Remove, from both results, the numeric metrics that they both have with a different value.
	 *
	 * @param one   The result of a replay
	 * @param other The result of another replay
	 * @return the metrics removed
	 */
	static List<String> removeVaryingNumbers(
		final Map<String, ExpectedMonitor> one,
		final Map<String, ExpectedMonitor> other
	) {
		final List<String> removed = new ArrayList<>();
		one.forEach((key, monitor) -> {
			final ExpectedMonitor otherMonitor = other.get(key);
			if (otherMonitor != null) {
				removeVaryingNumbers(key, monitor.discoveryMetrics(), otherMonitor.discoveryMetrics(), removed);
				removeVaryingNumbers(key, monitor.metrics(), otherMonitor.metrics(), removed);
			}
		});
		return removed;
	}

	private static void removeVaryingNumbers(
		final String monitor,
		final Map<String, Object> one,
		final Map<String, Object> other,
		final List<String> removed
	) {
		for (final String name : List.copyOf(one.keySet())) {
			if (
				one.get(name) instanceof Number && other.get(name) instanceof Number && !isSame(one.get(name), other.get(name))
			) {
				one.remove(name);
				other.remove(name);
				removed.add(monitor + " " + name);
			}
		}
	}

	/**
	 * Compare the given <code>expected.yaml</code> with the result of a test. The monitors must be the same. On a
	 * monitor, what is expected must be there: anything more is ignored.
	 *
	 * @param input  The <code>expected.yaml</code> file
	 * @param actual The monitors of the test
	 * @return the differences, one line each
	 * @throws IOException when the file cannot be read
	 */
	static List<String> verify(final InputStream input, final Collection<Monitor> actual) throws IOException {
		final var expected = MAPPER.readValue(input, new TypeReference<TreeMap<String, ExpectedMonitor>>() {});
		final List<String> differences = new ArrayList<>();
		of(actual).keySet()
			.stream()
			.filter(key -> !expected.containsKey(key))
			.forEach(key -> differences.add(key + ": unexpected monitor"));
		differences.addAll(verify(expected, actual));
		return differences;
	}

	/**
	 * Compare the given <code>expected.json</code>, a dump of the whole monitors as the files were before issue #2036,
	 * with the result of a test.
	 * <p>
	 * ponytail: only for the time it takes to convert the files of the connector repositories, then remove it.
	 * </p>
	 *
	 * @param input  The <code>expected.json</code> file
	 * @param actual The monitors of the test
	 * @return the differences, one line each
	 * @throws IOException when the file cannot be read
	 */
	static List<String> verifyDump(final InputStream input, final Collection<Monitor> actual) throws IOException {
		final MonitorsVo dump = JsonHelper.buildObjectMapper().readValue(input, MonitorsVo.class);
		final List<String> differences = new ArrayList<>();
		if (dump.getTotal() != actual.size()) {
			differences.add("monitors: expected " + dump.getTotal() + " but was " + actual.size());
		}
		differences.addAll(verify(of(dump.getMonitors()), actual));
		return differences;
	}

	private static List<String> verify(final Map<String, ExpectedMonitor> expected, final Collection<Monitor> actual) {
		final List<String> differences = compare(expected, of(actual));
		for (final Monitor monitor : actual) {
			final String key = monitor.getType() + "/" + monitor.getId();
			if (monitor.getDiscoveryTime() == null) {
				differences.add(key + ": no discovery time");
			}
			monitor.getMetrics().forEach((name, metric) -> {
				if (metric.getCollectTime() == null) {
					differences.add(key + ": no collect time: " + name);
				}
				// The name and the attributes of the metric are exported: the file does not repeat them, they are those of the
				// key. The engine may add other attributes, such as server.port
				if (!name.equals(metric.getName())) {
					differences.add(key + ": name of " + name + ": was " + metric.getName());
				}
				final Map<String, String> attributes = MetricFactory.extractAttributesFromMetricName(name);
				if (!metric.getAttributes().entrySet().containsAll(attributes.entrySet())) {
					differences.add(
						key + ": attributes of " + name + ": expected " + attributes + " but was " + metric.getAttributes()
					);
				}
			});
		}
		return differences;
	}

	/**
	 * List what is expected and not in the actual monitors.
	 *
	 * @param expected The expected monitors
	 * @param actual   The actual monitors
	 * @return the differences, one line each
	 */
	static List<String> compare(final Map<String, ExpectedMonitor> expected, final Map<String, ExpectedMonitor> actual) {
		final List<String> differences = new ArrayList<>();
		expected.forEach((key, monitor) -> {
			final ExpectedMonitor actualMonitor = actual.get(key);
			if (actualMonitor == null) {
				differences.add(key + ": missing monitor");
				return;
			}
			if (monitor.endpoint() != actualMonitor.endpoint()) {
				differences.add(key + ": endpoint: expected " + monitor.endpoint() + " but was " + actualMonitor.endpoint());
			}
			compare(key + ": attributes", monitor.attributes(), actualMonitor.attributes(), differences);
			compare(
				key + ": conditionalCollection",
				monitor.conditionalCollection(),
				actualMonitor.conditionalCollection(),
				differences
			);
			compare(
				key + ": legacyTextParameters",
				monitor.legacyTextParameters(),
				actualMonitor.legacyTextParameters(),
				differences
			);
			compare(key + ": discoveryMetrics", monitor.discoveryMetrics(), actualMonitor.discoveryMetrics(), differences);
			compare(key + ": metrics", monitor.metrics(), actualMonitor.metrics(), differences);
		});
		return differences;
	}

	private static void compare(
		final String label,
		final Map<String, ?> expected,
		final Map<String, ?> actual,
		final List<String> differences
	) {
		expected.forEach((name, value) -> {
			if (!actual.containsKey(name)) {
				differences.add(label + ": missing " + name);
			} else if (!isSame(value, actual.get(name))) {
				differences.add(label + ": " + name + ": expected <" + value + "> but was <" + actual.get(name) + ">");
			}
		});
	}

	private static boolean isSame(final Object expected, final Object actual) {
		if (expected instanceof Number one && actual instanceof Number other) {
			return one.doubleValue() == other.doubleValue();
		}
		return Objects.equals(expected, actual);
	}
}
