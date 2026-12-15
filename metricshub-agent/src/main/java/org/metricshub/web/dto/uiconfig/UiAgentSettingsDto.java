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

import java.util.HashMap;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Agent-level (global) settings edited through the agent configuration page.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class UiAgentSettingsDto {

	/**
	 * Agent-level settings defined in metricshub-ui.yaml, keyed by their YAML name. Only these are editable.
	 */
	@Builder.Default
	private Map<String, Object> settings = new HashMap<>();

	/**
	 * Values inherited from the other configuration files merged without metricshub-ui.yaml, with
	 * MetricsHub defaults for the keys no file sets: what applies when a setting is removed from
	 * metricshub-ui.yaml. Durations are in seconds.
	 */
	@Builder.Default
	private Map<String, Object> inherited = new HashMap<>();
}
