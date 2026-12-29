package org.metricshub.hardware.sustainability;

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

import static org.metricshub.hardware.constants.CommonConstants.HW_HOST_ESTIMATED_POWER;
import static org.metricshub.hardware.constants.CommonConstants.HW_HOST_MEASURED_POWER;
import static org.metricshub.hardware.constants.EnclosureConstants.HW_ENCLOSURE_POWER;
import static org.metricshub.hardware.constants.VmConstants.HW_ENERGY_VM_METRIC;
import static org.metricshub.hardware.constants.VmConstants.HW_POWER_VM_METRIC;
import static org.metricshub.hardware.constants.VmConstants.HW_VM_POWER_RATIO_METRIC;
import static org.metricshub.hardware.constants.VmConstants.POWER_SOURCE_ID_ATTRIBUTE;

import java.math.RoundingMode;
import java.util.Map;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import org.metricshub.engine.common.helpers.KnownMonitorType;
import org.metricshub.engine.common.helpers.NumberHelper;
import org.metricshub.engine.strategy.utils.CollectHelper;
import org.metricshub.engine.telemetry.MetricFactory;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.hardware.util.HwCollectHelper;

@Data
@NoArgsConstructor
@EqualsAndHashCode(callSuper = true)
public class VmPowerAndEnergyEstimator extends HardwarePowerAndEnergyEstimator {

	private Map<String, Double> totalPowerSharesByPowerSource;
	private boolean isPowerMeasured;

	/**
	 * The power of the VMs measured by the connector, by power source. This power is deducted from the power source
	 * before it is shared among the other VMs.
	 */
	private Map<String, Double> measuredVmPowerByPowerSource = Map.of();

	/**
	 * The power ratios collected by the connector, summed by power source. This share of the power source is
	 * deducted before the rest is shared among the other VMs.
	 */
	private Map<String, Double> mappedPowerRatioByPowerSource = Map.of();

	/**
	 * The power of the enclosures already shared among their own VMs. This power is deducted from the host power
	 * before it is shared among the VMs without a known enclosure, including those with a power ratio collected by
	 * the connector.
	 */
	private double enclosuresPower;

	public VmPowerAndEnergyEstimator(
		final Monitor monitor,
		final TelemetryManager telemetryManager,
		final Map<String, Double> totalPowerSharesByPowerSource,
		final boolean isPowerMeasured
	) {
		super(monitor, telemetryManager);
		this.totalPowerSharesByPowerSource = totalPowerSharesByPowerSource;
		this.isPowerMeasured = isPowerMeasured;
	}

	/**
	 * @param monitor                       The VM monitor
	 * @param telemetryManager              The telemetry manager wrapping the monitors
	 * @param totalPowerSharesByPowerSource The total power share of the VMs to estimate, by power source
	 * @param isPowerMeasured               Whether the host power is measured
	 * @param measuredVmPowerByPowerSource  The power of the VMs measured by the connector, by power source
	 * @param mappedPowerRatioByPowerSource The power ratios collected by the connector, summed by power source
	 * @param enclosuresPower               The power of the enclosures already shared among their own VMs
	 */
	public VmPowerAndEnergyEstimator(
		final Monitor monitor,
		final TelemetryManager telemetryManager,
		final Map<String, Double> totalPowerSharesByPowerSource,
		final boolean isPowerMeasured,
		final Map<String, Double> measuredVmPowerByPowerSource,
		final Map<String, Double> mappedPowerRatioByPowerSource,
		final double enclosuresPower
	) {
		this(monitor, telemetryManager, totalPowerSharesByPowerSource, isPowerMeasured);
		this.measuredVmPowerByPowerSource = measuredVmPowerByPowerSource;
		this.mappedPowerRatioByPowerSource = mappedPowerRatioByPowerSource;
		this.enclosuresPower = enclosuresPower;
	}

	/**
	 * Estimates the power consumption of the VM monitor
	 *
	 * @return Double
	 */
	@Override
	protected Double doPowerEstimation() {
		final String powerSourceId = monitor.getAttribute(POWER_SOURCE_ID_ATTRIBUTE);

		// A power ratio collected by the connector wins: it applies to the whole power of the power source (for the
		// host, without the power of the enclosures already shared among their own VMs)
		final Double mappedPowerRatio = HwCollectHelper.getMappedVmPowerRatio(monitor);

		final double powerShareRatio;
		if (mappedPowerRatio != null) {
			powerShareRatio = mappedPowerRatio;
		} else {
			// The VM's share (its vCPU count) out of the shares of the VMs on the same power source
			final double vmPowerShare = HwCollectHelper.getVmPowerShare(monitor);
			final Double totalPowerShares = totalPowerSharesByPowerSource.get(powerSourceId);
			powerShareRatio = totalPowerShares != null && totalPowerShares > 0.0 ? vmPowerShare / totalPowerShares : 0.0;
		}

		// Getting the power source's power consumption value
		final Monitor powerSourceMonitor = telemetryManager.findMonitorById(powerSourceId);

		Double powerSourcePowerConsumption = null;

		if (powerSourceMonitor != null) {
			if (KnownMonitorType.HOST.getKey().equals(powerSourceMonitor.getType())) {
				// If the power of the power source monitor is measured
				if (isPowerMeasured) {
					powerSourcePowerConsumption = CollectHelper.getNumberMetricValue(
						powerSourceMonitor,
						HW_HOST_MEASURED_POWER,
						false
					);
				} else {
					// If the power of the power source monitor is estimated
					powerSourcePowerConsumption = CollectHelper.getNumberMetricValue(
						powerSourceMonitor,
						HW_HOST_ESTIMATED_POWER,
						false
					);
				}
			} else if (KnownMonitorType.ENCLOSURE.getKey().equals(powerSourceMonitor.getType())) {
				// Only the power of the current collect: an old value is not in the host power either
				powerSourcePowerConsumption = CollectHelper.getUpdatedNumberMetricValue(powerSourceMonitor, HW_ENCLOSURE_POWER);
			} else {
				powerSourcePowerConsumption = CollectHelper.getNumberMetricValue(
					powerSourceMonitor,
					HwCollectHelper.generateEnergyMetricNameForMonitorType(powerSourceMonitor.getType()),
					false
				);
			}
		}

		// The fraction of the power source shared by vCPU count: what the mapped ratios (and the measured VMs) leave
		double sharedFraction = Math.max(0.0, 1.0 - mappedPowerRatioByPowerSource.getOrDefault(powerSourceId, 0.0));

		// Setting the VM's power consumption, energy and energy usage values
		if (powerSourcePowerConsumption != null && powerSourcePowerConsumption >= 0.0) {
			// The VMs measured by the connector, or with a power ratio collected by the connector, keep their power:
			// only what remains is shared among the other VMs
			final double availablePower = KnownMonitorType.HOST.getKey().equals(powerSourceMonitor.getType())
				? Math.max(0.0, powerSourcePowerConsumption - enclosuresPower)
				: powerSourcePowerConsumption;
			final double sharedPowerConsumption = mappedPowerRatio != null
				? availablePower
				: Math.max(
					0.0,
					availablePower * sharedFraction - measuredVmPowerByPowerSource.getOrDefault(powerSourceId, 0.0)
				);
			estimatedPower = NumberHelper.round(sharedPowerConsumption * powerShareRatio, 2, RoundingMode.HALF_UP);
			if (powerSourcePowerConsumption > 0.0) {
				sharedFraction = sharedPowerConsumption / powerSourcePowerConsumption;
			}
		}

		// The power ratio collected by the connector is kept as is
		if (mappedPowerRatio != null) {
			return estimatedPower;
		}

		// The ratio is a share of the whole power source
		final MetricFactory metricFactory = new MetricFactory(
			telemetryManager.getHostname(),
			telemetryManager.getConnectorStore()
		);
		metricFactory.collectNumberMetric(
			monitor,
			HW_VM_POWER_RATIO_METRIC,
			powerShareRatio * sharedFraction,
			telemetryManager.getStrategyTime()
		);
		return estimatedPower;
	}

	/**
	 * Estimates the energy consumption of the VM monitor
	 *
	 * @return Double
	 */
	@Override
	public Double estimateEnergy() {
		return HwCollectHelper.estimateEnergyUsingPower(
			monitor,
			telemetryManager,
			estimatedPower,
			HW_POWER_VM_METRIC,
			HW_ENERGY_VM_METRIC,
			telemetryManager.getStrategyTime()
		);
	}
}
