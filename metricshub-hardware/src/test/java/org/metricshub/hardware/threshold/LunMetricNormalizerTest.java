package org.metricshub.hardware.threshold;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.strategy.collect.PrepareCollectStrategy;
import org.metricshub.engine.telemetry.MetricFactory;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.NumberMetric;
import org.metricshub.hardware.MetricNormalizationService;

class LunMetricNormalizerTest {

	private static final String HOSTNAME = "hostname";
	private static final String PATHS = "hw.lun.paths";
	private static final String LIMIT = "hw.lun.paths.limit{limit_type=\"low.degraded\"}";

	private final Monitor lun = Monitor.builder().id("lun1").type("lun").metrics(new HashMap<>()).build();
	private TelemetryManager telemetryManager;
	private long time = 1_700_000_000_000L;

	@BeforeEach
	void init() {
		telemetryManager = TelemetryManager.builder()
			.hostConfiguration(HostConfiguration.builder().hostname(HOSTNAME).build())
			.connectorStore(new ConnectorStore())
			.monitors(new HashMap<>(Map.of("lun", new HashMap<>(Map.of("lun1", lun)))))
			.build();
	}

	/**
	 * Runs one collect cycle, as the agent does: prepare, collect, normalize.
	 *
	 * @param metrics The metrics that the connector gives in this collect
	 */
	private void collect(final Map<String, Double> metrics) {
		time += 120_000;
		telemetryManager.setStrategyTime(time);
		new PrepareCollectStrategy(telemetryManager, time, new ClientsExecutor(telemetryManager), ExtensionManager.empty())
			.run();
		metrics.forEach(this::setMetric);
		new MetricNormalizationService(telemetryManager).run();
	}

	private NumberMetric setMetric(final String name, final Double value) {
		return new MetricFactory(HOSTNAME, telemetryManager.getConnectorStore()).collectNumberMetric(
			lun,
			name,
			value,
			time
		);
	}

	private void assertLimit(final double expected) {
		final NumberMetric limit = lun.getMetric(LIMIT, NumberMetric.class);
		assertEquals(expected, limit.getValue());
		assertTrue(limit.isUpdated(), "The limit must be exported at each collect");
	}

	@Test
	void testLimitIsKeptWhenPathsAreLost() {
		collect(Map.of(PATHS, 4.0));
		assertLimit(3.0);
		assertEquals(Set.of(PATHS, LIMIT), lun.getMetrics().keySet());

		// One path lost, then still lost at the next collect
		collect(Map.of(PATHS, 3.0));
		assertLimit(3.0);
		collect(Map.of(PATHS, 3.0));
		assertLimit(3.0);

		// All the paths lost
		collect(Map.of(PATHS, 0.0));
		assertLimit(3.0);

		// All the paths are back
		collect(Map.of(PATHS, 4.0));
		assertLimit(3.0);
	}

	@Test
	void testLimitRisesWithMorePaths() {
		collect(Map.of(PATHS, 2.0));
		assertLimit(1.0);
		collect(Map.of(PATHS, 8.0));
		assertLimit(7.0);
		collect(Map.of(PATHS, 2.0));
		assertLimit(7.0);
	}

	@Test
	void testNoLimitWithoutRedundancy() {
		collect(Map.of(PATHS, 1.0));
		collect(Map.of(PATHS, 0.0));
		assertEquals(Set.of(PATHS), lun.getMetrics().keySet());

		// A second path appears
		collect(Map.of(PATHS, 2.0));
		assertLimit(1.0);
	}

	@Test
	void testLimitSurvivesACollectWithoutPaths() {
		collect(Map.of(PATHS, 4.0));

		// Nothing collected: the limit is not exported alone
		collect(Map.of());
		assertFalse(lun.getMetric(LIMIT, NumberMetric.class).isUpdated());

		collect(Map.of(PATHS, 3.0));
		assertLimit(3.0);
	}

	@Test
	void testNoMetrics() {
		collect(Map.of());
		assertNull(lun.getMetric(LIMIT));
	}

	@Test
	void testLimitOfTheConnectorIsNotChanged() {
		// Given at the discovery, which refreshes it at each collect
		setMetric(LIMIT, 1.0).setResetMetricTime(true);
		collect(Map.of(PATHS, 4.0));
		assertLimit(1.0);
		collect(Map.of(PATHS, 0.0));
		assertLimit(1.0);
	}

	@Test
	void testCollectedLimitOfTheConnectorIsNotChanged() {
		collect(Map.of(PATHS, 4.0, LIMIT, 2.0));
		assertLimit(2.0);
		collect(Map.of(PATHS, 4.0, LIMIT, 1.0));
		assertLimit(1.0);
	}
}
