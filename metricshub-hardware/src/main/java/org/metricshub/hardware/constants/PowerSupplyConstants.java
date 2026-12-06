package org.metricshub.hardware.constants;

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

import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Constants for power-supply related metrics.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class PowerSupplyConstants {

	public static final String POWER_SUPPLY_TYPE = "power_supply_type";
	public static final String POWER_SUPPLY_LIMIT_METRIC = "hw.power_supply.limit";
	public static final String POWER_SUPPLY_USAGE_METRIC = "hw.power_supply.usage";
	public static final String POWER_SUPPLY_UTILIZATION_METRIC = "hw.power_supply.utilization";
	public static final Pattern POWER_SUPPLY_TRIM_PATTERN = Pattern.compile("power|supply", Pattern.CASE_INSENSITIVE);
}
