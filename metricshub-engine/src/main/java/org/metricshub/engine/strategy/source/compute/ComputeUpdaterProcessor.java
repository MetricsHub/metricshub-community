package org.metricshub.engine.strategy.source.compute;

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

import java.util.ArrayList;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Compute;
import org.metricshub.engine.strategy.source.SourceUpdaterProcessor;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * Prepares a copy of a compute and runs it with the {@link ComputeProcessor}: it replaces the attribute and source
 * references of the compute.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class ComputeUpdaterProcessor {

	private ComputeProcessor computeProcessor;
	private TelemetryManager telemetryManager;
	private String connectorId;
	private Map<String, String> attributes;

	/**
	 * Resolves the references of a copy of the compute, then runs it with the {@link ComputeProcessor}.
	 *
	 * @param origin The compute of the connector, left as it is
	 */
	public void process(final Compute origin) {
		// Deep copy
		final Compute copy = origin.copy();

		// Replace resource attributes references
		copy.update(
			value -> SourceUpdaterProcessor.replaceResourceAttributeReferences(
				value,
				telemetryManager.getHostConfiguration().getAttributes()
			)
		);

		// Replace device id (mono instance)
		copy.update(value -> SourceUpdaterProcessor.replaceAttributeReferences(value, attributes));

		// Replace source reference
		copy.update(value -> replaceSourceReference(value, copy));

		// A table compute on a text or on an object reads no rows and gives an empty table, whatever it changes in place
		if (
			computeProcessor.getSourceResult() != null &&
				computeProcessor.getSourceResult().getContentType() != ContentType.TABLE &&
				copy.getInputContentType() == ContentType.TABLE &&
				copy.getOutputContentType() == ContentType.TABLE
		) {
			computeProcessor.getSourceResult().setTable(new ArrayList<>());
		}

		computeProcessor.process(copy);
	}

	/**
	 * Replace referenced source in the given compute attributes
	 *
	 * @param value The value containing a source reference such as %Enclosure.Discovery.Source(1)%.
	 * @param compute {@link Compute} instance we wish to update with the content of the referenced source
	 * @return String value
	 */
	private String replaceSourceReference(final String value, final Compute compute) {
		// Null check
		if (value == null) {
			return value;
		}

		return SourceUpdaterProcessor.replaceSourceReferenceContent(
			value,
			telemetryManager,
			connectorId,
			compute.getClass().getSimpleName(),
			compute.getType()
		);
	}
}
