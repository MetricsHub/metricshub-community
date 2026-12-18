package org.metricshub.web.dto.uiconfig;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Agent
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2026 MetricsHub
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

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * UI-facing result of a protocol health check: the {@code check="connectivity"} and
 * {@code check="authentication"} series of {@code metricshub.host.up}.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class HostUpCheckResponseDto {

	/**
	 * {@code 1} when the service answers, {@code 0} when it does not. {@code null} when the check could not complete.
	 */
	private Integer hostUp;

	/**
	 * {@code 1} when the configured credentials are accepted, {@code 0} when they are refused,
	 * {@code null} when they were not checked.
	 */
	private Integer authentication;

	private boolean timedOut;

	private String errorMessage;

	private Double responseTimeMs;
}
