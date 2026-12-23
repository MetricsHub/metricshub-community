package org.metricshub.engine.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.metricshub.engine.telemetry.metric.NumberMetric;

class MonitorTest {

	@Test
	void testFormatIdentifyingAttributes() {
		{
			final Monitor monitor = Monitor.builder().attributes(Map.of("id", "1", "name", "test")).build();
			assertEquals("1", monitor.formatIdentifyingAttributes());
		}

		{
			final Monitor monitor = Monitor.builder()
				.identifyingAttributeKeys(Set.of("id", "name"))
				.attributes(Map.of("id", "1", "name", "test"))
				.build();
			assertEquals("1_test", monitor.formatIdentifyingAttributes());
		}

		{
			final Monitor monitor = Monitor.builder()
				.identifyingAttributeKeys(Set.of("id", "name"))
				.attributes(Map.of("id", "1"))
				.build();
			assertEquals("1_", monitor.formatIdentifyingAttributes());
		}
	}

	/**
	 * The parallel monitor jobs all record their duration in the monitor of the host
	 */
	@Test
	@Timeout(30)
	void testAddMetricFromParallelJobsLosesNothing() throws Exception {
		final int jobs = 8;
		final int metricsPerJob = 5000;
		final Monitor host = Monitor.builder().type("host").build();
		final CyclicBarrier start = new CyclicBarrier(jobs);

		final List<Callable<Void>> tasks = new ArrayList<>();
		for (int i = 0; i < jobs; i++) {
			final String prefix = "job" + i + ".metric";
			tasks.add(() -> {
				start.await();
				for (int j = 0; j < metricsPerJob; j++) {
					host.addMetric(prefix + j, NumberMetric.builder().name(prefix + j).value(1.0).build());
				}
				return null;
			});
		}

		final ExecutorService pool = Executors.newFixedThreadPool(jobs);
		try {
			for (final Future<Void> task : pool.invokeAll(tasks)) {
				task.get();
			}
		} finally {
			pool.shutdownNow();
		}

		// Look each metric up: a race can also leave the size of the map wrong
		long found = 0;
		for (int i = 0; i < jobs; i++) {
			for (int j = 0; j < metricsPerJob; j++) {
				if (host.getMetric("job" + i + ".metric" + j) != null) {
					found++;
				}
			}
		}
		assertEquals((long) jobs * metricsPerJob, found);
	}

	/**
	 * The web interface and the MCP tools read the attributes and the text parameters while a collect adds some
	 */
	@Test
	void testAddWhileReading() {
		assertReadNotDisturbed(Monitor::getAttributes, (monitor, key) -> monitor.addAttribute(key, "new"));
		assertReadNotDisturbed(Monitor::getAttributes, (monitor, key) -> monitor.addAttributes(Map.of(key, "new")));
		assertReadNotDisturbed(
			Monitor::getLegacyTextParameters,
			(monitor, key) -> monitor.addLegacyParameters(Map.of(key, "new"))
		);
	}

	private static void assertReadNotDisturbed(
		final Function<Monitor, Map<String, String>> getter,
		final BiConsumer<Monitor, String> addition
	) {
		final Monitor monitor = Monitor.builder().build();
		addition.accept(monitor, "first");
		addition.accept(monitor, "second");

		final Map<String, String> read = getter.apply(monitor);
		int entries = 0;
		for (final String key : read.keySet()) {
			addition.accept(monitor, "added to " + key);
			entries++;
		}
		assertEquals(2, entries);
		assertEquals(Set.of("first", "second", "added to first", "added to second"), getter.apply(monitor).keySet());
	}
}
