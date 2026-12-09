package org.metricshub.engine.connector.model.monitor;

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

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.io.Serializable;
import java.util.Map;
import java.util.Set;
import org.metricshub.engine.connector.model.metric.MetricDefinition;

/**
 * Represents an interface for monitor jobs.
 *
 * <p>
 * This interface is designed to be implemented by various monitor job classes, providing a common base for different
 * types of monitor jobs.
 * </p>
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.DEDUCTION, defaultImpl = StandardMonitorJob.class)
@JsonSubTypes({ @JsonSubTypes.Type(SimpleMonitorJob.class), @JsonSubTypes.Type(StandardMonitorJob.class) })
public interface MonitorJob extends Serializable {
	/**
	 * Returns the monitor job keys used to create the monitor id: none for a singleton
	 * @return A set of String representing the monitor job keys
	 */
	Set<String> getKeys();

	/**
	 * Whether the job maps exactly one monitor instance of its type for the connector: the mapping that creates its
	 * monitors (<code>discovery</code>, or <code>simple</code>) is simple
	 * ({@link org.metricshub.engine.connector.model.monitor.task.Mapping#isSimple()}), it reads no table. The engine
	 * identifies that instance by the connector and the monitor type, with no key attribute.
	 * @return true for a singleton
	 */
	@JsonIgnore
	default boolean isSingleton() {
		return false;
	}

	/**
	 * Returns how long (in seconds) a monitor may stay without being rediscovered by its job before it is removed.
	 * @return The removal delay in seconds, 0 to remove the monitor at the first trusted run of its job that no longer returns it
	 */
	Long getRemovalDelay();

	/**
	 * Returns a map of metric definitions associated with the monitor job.
	 * @return A map where the key is a String representing the metric name and the value is a MetricDefinition object.
	 */
	Map<String, MetricDefinition> getMetrics();
}
