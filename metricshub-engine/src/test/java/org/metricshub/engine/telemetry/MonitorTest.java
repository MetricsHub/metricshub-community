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
import org.junit.jupiter.api.Test;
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
}
