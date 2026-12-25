package org.metricshub.hardware.threshold;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Hardware Energy and Sustainability Module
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

import static org.metricshub.engine.strategy.utils.CollectHelper.getUpdatedNumberMetricValue;
import static org.metricshub.hardware.util.HwCollectHelper.findMetricByNamePrefixAndAttributes;

import java.util.Map;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.metric.NumberMetric;

/**
 * The LunMetricNormalizer class is responsible for normalizing LUN (Logical Unit Number)
 * metrics for a given monitor. It extends the AbstractMetricNormalizer class and implements
 * methods to normalize specific LUN path limits.
 */
public class LunMetricNormalizer extends AbstractMetricNormalizer {

	private static final String LOW_DEGRADED_LIMIT_METRIC = "hw.lun.paths.limit{limit_type=\"low.degraded\"}";

	/**
	 * Constructs a new instance of LunMetricNormalizer with the specified strategy time and hostname.
	 *
	 * @param strategyTime   The strategy time in milliseconds.
	 * @param hostname       The hostname of the monitor.
	 * @param connectorStore The connector store.
	 */
	public LunMetricNormalizer(long strategyTime, String hostname, ConnectorStore connectorStore) {
		super(strategyTime, hostname, connectorStore);
	}

	/**
	 * Sets the <code>low.degraded</code> limit of the available paths, unless the connector gives it: the highest number
	 * of available paths seen so far, minus one. The limit of the previous collects is kept, so that it does not follow
	 * the loss of a path. A LUN that never had more than one path has no limit.
	 *
	 * @param monitor The monitor instance containing the metrics to be normalized.
	 */
	private void normalizeLunPathsLimit(final Monitor monitor) {
		final Double available = getUpdatedNumberMetricValue(monitor, "hw.lun.paths");
		if (available == null) {
			return;
		}

		// A limit already updated in this collect comes from the connector
		if (
			findMetricByNamePrefixAndAttributes(hostname, monitor, "hw.lun.paths.limit", Map.of("limit_type", "low.degraded"))
				.isPresent()
		) {
			return;
		}

		// The limit of the previous collects, not updated yet in this one
		final NumberMetric previousLimit = monitor.getMetric(LOW_DEGRADED_LIMIT_METRIC, NumberMetric.class);
		final double limit = previousLimit == null ? available - 1 : Math.max(previousLimit.getValue(), available - 1);

		if (limit > 0) {
			collectMetric(monitor, LOW_DEGRADED_LIMIT_METRIC, limit);
		}
	}

	/**
	 * Normalizes the metrics for the given monitor by calling the appropriate normalization methods.
	 *
	 * @param monitor The monitor instance containing the metrics to be normalized.
	 */
	@Override
	public void normalize(Monitor monitor) {
		normalizeLunPathsLimit(monitor);
	}
}
