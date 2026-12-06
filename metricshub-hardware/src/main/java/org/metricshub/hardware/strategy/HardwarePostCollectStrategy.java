package org.metricshub.hardware.strategy;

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

import static org.metricshub.hardware.constants.CommonConstants.PRESENT_STATUS;
import static org.metricshub.hardware.constants.PowerSupplyConstants.POWER_SUPPLY_LIMIT_METRIC;
import static org.metricshub.hardware.constants.PowerSupplyConstants.POWER_SUPPLY_USAGE_METRIC;
import static org.metricshub.hardware.constants.PowerSupplyConstants.POWER_SUPPLY_UTILIZATION_METRIC;

import java.util.Collection;
import java.util.Map;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.helpers.KnownMonitorType;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.strategy.AbstractStrategy;
import org.metricshub.engine.telemetry.MetricFactory;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.NumberMetric;

/**
 * Strategy responsible for executing post-collect actions for hardware monitors.<br>
 * This strategy is responsible for refreshing the collect time of <code>hw.status{hw.type="&lt;monitor-type&gt;", state="present"}</code> metrics,
 * and for computing <code>hw.power_supply.utilization</code> from the usage and the limit of a power supply that
 * does not collect it.
 */
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class HardwarePostCollectStrategy extends AbstractStrategy {

	/**
	 * Create a new {@link HardwarePostCollectStrategy} instance.<br>
	 * This strategy is responsible for refreshing the collect time of <code>hw.status{hw.type="&lt;monitor-type&gt;", state="present"}</code> metrics.
	 *
	 * @param telemetryManager The {@link TelemetryManager} instance wrapping the connector monitors.
	 * @param strategyTime     The strategy time (Collect time).
	 * @param clientsExecutor  The {@link ClientsExecutor} instance.
	 * @param extensionManager The {@link ExtensionManager} instance.
	 */
	public HardwarePostCollectStrategy(
		@NonNull final TelemetryManager telemetryManager,
		@NonNull final Long strategyTime,
		@NonNull final ClientsExecutor clientsExecutor,
		@NonNull final ExtensionManager extensionManager
	) {
		super(telemetryManager, strategyTime, clientsExecutor, extensionManager);
	}

	@Override
	public void run() {
		telemetryManager.getMonitors()
			.values()
			.stream()
			.map(Map::values)
			.flatMap(Collection::stream)
			.filter(telemetryManager::isConnectorStatusOk)
			.forEach(monitor -> {
				refreshPresentCollectTime(monitor);
				computePowerSupplyUtilization(monitor);
			});
	}

	/**
	 * Collects <code>hw.power_supply.utilization</code>, <code>hw.power_supply.usage</code> divided by
	 * <code>hw.power_supply.limit</code>, for a power supply whose usage was collected now and whose utilization was not.
	 *
	 * @param monitor The {@link Monitor}
	 */
	private void computePowerSupplyUtilization(final Monitor monitor) {
		if (!KnownMonitorType.POWER_SUPPLY.getKey().equals(monitor.getType())) {
			return;
		}
		final NumberMetric power = monitor.getMetric(POWER_SUPPLY_USAGE_METRIC, NumberMetric.class);
		final NumberMetric limit = monitor.getMetric(POWER_SUPPLY_LIMIT_METRIC, NumberMetric.class);
		final NumberMetric utilization = monitor.getMetric(POWER_SUPPLY_UTILIZATION_METRIC, NumberMetric.class);
		if (
			power == null ||
				!strategyTime.equals(power.getCollectTime()) ||
				limit == null ||
				limit.getValue() == null ||
				limit.getValue() <= 0 ||
				(utilization != null && strategyTime.equals(utilization.getCollectTime()))
		) {
			return;
		}
		new MetricFactory(telemetryManager.getHostname(), telemetryManager.getConnectorStore()).collectNumberMetric(
			monitor,
			POWER_SUPPLY_UTILIZATION_METRIC,
			power.getValue() / limit.getValue(),
			strategyTime
		);
	}

	/**
	 * Refresh the collect time of the {@link Monitor}'s
	 * hw.status{hw.type="&lt;monitor-type&gt;", state="present"} metric
	 * and set it to the current strategy time.
	 *
	 * @param monitor The {@link Monitor} to refresh
	 */
	private void refreshPresentCollectTime(final Monitor monitor) {
		final String presentMetricName = String.format(PRESENT_STATUS, monitor.getType());

		final NumberMetric presentMetric = monitor.getMetric(presentMetricName, NumberMetric.class);

		if (presentMetric != null) {
			presentMetric.setCollectTime(strategyTime);
		}
	}
}
