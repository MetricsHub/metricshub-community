package org.metricshub.engine.telemetry;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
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

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Builder.Default;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import org.metricshub.engine.alert.AlertRule;
import org.metricshub.engine.common.helpers.KnownMonitorType;
import org.metricshub.engine.common.helpers.MetricsHubConstants;
import org.metricshub.engine.telemetry.metric.AbstractMetric;

/**
 * Represents a monitoring entity with associated metrics, attributes, and alert rules.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@EqualsAndHashCode
public class Monitor {

	/**
	 * Concurrent: the parallel monitor jobs all record their duration in the monitor of the host
	 */
	@Default
	private Map<String, AbstractMetric> metrics = new ConcurrentHashMap<>();

	/**
	 * Copied by each addition, never changed in place: the web interface and the MCP tools read it during a collect.
	 * Not a ConcurrentHashMap: the values can be null.
	 */
	@Default
	private volatile Map<String, String> attributes = new HashMap<>();

	@Default
	private Map<String, String> conditionalCollection = new HashMap<>();

	/**
	 * Copied by each addition, like the attributes
	 */
	@Default
	private volatile Map<String, String> legacyTextParameters = new HashMap<>();

	@Default
	private Map<String, List<AlertRule>> alertRules = new HashMap<>();

	private Long discoveryTime;
	private String type;
	private String id;

	@JsonProperty("is_endpoint")
	private boolean isEndpoint;

	@Default
	private Set<String> identifyingAttributeKeys = new HashSet<>(MetricsHubConstants.DEFAULT_KEYS);

	/**
	 * Gets a metric of the specified type by name.
	 *
	 * @param metricName The unique name of the metric.
	 * @param type       The type of the metric.
	 * @param <T>        The metric type T
	 * @return The metric instance, or {@code null} if not found.
	 */
	public <T extends AbstractMetric> T getMetric(final String metricName, final Class<T> type) {
		return type.cast(metrics.get(metricName));
	}

	/**
	 * Get a metric by metric name
	 *
	 * @param metricName The unique name of the metric
	 * @return {@link AbstractMetric} instance
	 */
	public AbstractMetric getMetric(final String metricName) {
		return metrics.get(metricName);
	}

	/***
	 * Add a new metric in the map of metrics
	 *
	 * @param metricName The unique name of the metric
	 * @param metric     The metric instance to add
	 */
	public void addMetric(final String metricName, final AbstractMetric metric) {
		metrics.put(metricName, metric);
	}

	/**
	 * Add the given attributes to the current map of attributes
	 *
	 * @param attributes Map of key-pair values to be added to the current map of attributes
	 */
	public synchronized void addAttributes(@NonNull final Map<String, String> attributes) {
		this.attributes = merge(this.attributes, attributes);
	}

	/**
	 * Add the given conditionalCollection map to the current map of conditionalCollection
	 *
	 * @param conditionalCollection Map of key-pair values to be added to the current map of conditionalCollection
	 */
	public void addConditionalCollection(Map<String, String> conditionalCollection) {
		this.conditionalCollection.putAll(conditionalCollection);
	}

	/**
	 * Add the given legacyTextParameters map to the current map of legacyTextParameters
	 *
	 * @param legacyTextParameters Map of key-pair values to be added to the current map of legacyTextParameters
	 */
	public synchronized void addLegacyParameters(Map<String, String> legacyTextParameters) {
		this.legacyTextParameters = merge(this.legacyTextParameters, legacyTextParameters);
	}

	/**
	 * Merge two maps without changing them, so that a thread reading the current one is not disturbed
	 *
	 * @param current   The current map
	 * @param additions The entries to add
	 * @return the current map when there is nothing to add, otherwise a new map
	 */
	private static Map<String, String> merge(final Map<String, String> current, final Map<String, String> additions) {
		if (additions.isEmpty()) {
			return current;
		}
		final Map<String, String> merged = new HashMap<>(current);
		merged.putAll(additions);
		return merged;
	}

	/**
	 * This method adds a new attribute to the current monitor
	 * @param key attribute key
	 * @param value attribute value
	 */
	public void addAttribute(final String key, final String value) {
		addAttributes(Collections.singletonMap(key, value));
	}

	/**
	 * This method gets an attribute from the current monitor using its key
	 * @param key attribute key
	 * @return attribute value
	 */
	public String getAttribute(final String key) {
		return attributes.get(key);
	}

	/**
	 * This method returns whether a metric is deactivated
	 * @param key metric key
	 * @return boolean
	 */
	public boolean isMetricDeactivated(final String key) {
		return MetricsHubConstants.EMPTY.equals(conditionalCollection.get(key));
	}

	/**
	 * This method checks if the monitor type is {@code host} and represents an endpoint.
	 *
	 * @return {@code true} if the monitor is of type "host" and is an endpoint; {@code false} otherwise.
	 */
	public boolean isEndpointHost() {
		return KnownMonitorType.HOST.getKey().equals(type) && isEndpoint();
	}

	/**
	 * Set isEndpoint to <code>true</code> or <code>false</code>
	 *
	 * @param isEndpoint boolean value
	 */
	public void setIsEndpoint(final boolean isEndpoint) {
		this.isEndpoint = isEndpoint;
	}

	/**
	 * Set the current monitor as endpoint
	 */
	public void setAsEndpoint() {
		setIsEndpoint(true);
	}

	/**
	 * Format the identifying attributes
	 *
	 * @return formatted identifying attributes separated by "_"
	 */
	public String formatIdentifyingAttributes() {
		return identifyingAttributeKeys.stream()
			.sorted()
			.map(key -> Optional.ofNullable(attributes.get(key)).orElse(""))
			.collect(Collectors.joining("_"));
	}

	/**
	 * Checks if the monitor is a connector type.
	 *
	 * @return {@code true} if the monitor type is a connector, {@code false} otherwise.
	 */
	public boolean isConnector() {
		return KnownMonitorType.isConnector(type);
	}
}
