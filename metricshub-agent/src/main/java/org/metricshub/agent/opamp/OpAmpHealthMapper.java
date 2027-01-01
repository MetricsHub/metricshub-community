package org.metricshub.agent.opamp;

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

import java.lang.management.ManagementFactory;
import java.util.concurrent.TimeUnit;
import org.metricshub.opamp.proto.ComponentHealth;
import org.metricshub.web.dto.ApplicationStatus;
import org.metricshub.web.dto.ApplicationStatus.Status;

/**
 * Maps the MetricsHub {@link ApplicationStatus} to the OpAMP {@code ComponentHealth} message: a
 * top-level health with the agent status, plus an {@code otel_collector} sub-component. Resource
 * counters, memory and CPU are deliberately excluded — they are already exported as metrics
 * through the OTLP self-monitoring pipeline.
 */
public class OpAmpHealthMapper {

	/**
	 * Name of the OpenTelemetry Collector sub-component in the health map.
	 */
	static final String OTEL_COLLECTOR_COMPONENT = "otel_collector";

	private OpAmpHealthMapper() {}

	/**
	 * Builds the OpAMP {@code ComponentHealth} from the application status. A status that did not change keeps the
	 * time it was first observed, so that an unchanged health is equal to the previous one and the client does not
	 * send it again.
	 *
	 * @param applicationStatus the current application status
	 * @param previous          the health built last time, {@code null} at first
	 * @return the corresponding {@code ComponentHealth}
	 */
	public static ComponentHealth map(final ApplicationStatus applicationStatus, final ComponentHealth previous) {
		final boolean healthy = applicationStatus.getStatus() == Status.UP;
		final String status = applicationStatus.getStatus().toString();
		final long nowNanos = TimeUnit.MILLISECONDS.toNanos(System.currentTimeMillis());
		final long startTimeNanos = TimeUnit.MILLISECONDS.toNanos(ManagementFactory.getRuntimeMXBean().getStartTime());

		final ComponentHealth.Builder builder = ComponentHealth.newBuilder()
			.setHealthy(healthy)
			.setStatus(status)
			.setStartTimeUnixNano(startTimeNanos)
			.setStatusTimeUnixNano(since(previous, healthy, status, nowNanos));

		final String otelCollectorStatus = applicationStatus.getOtelCollectorStatus();
		if (otelCollectorStatus != null) {
			final boolean collectorHealthy = "running".equals(otelCollectorStatus) || "disabled".equals(otelCollectorStatus);
			final ComponentHealth previousCollector = previous == null
				? null
				: previous.getComponentHealthMapOrDefault(OTEL_COLLECTOR_COMPONENT, null);
			builder.putComponentHealthMap(
				OTEL_COLLECTOR_COMPONENT,
				ComponentHealth.newBuilder()
					.setHealthy(collectorHealthy)
					.setStatus(otelCollectorStatus)
					.setStatusTimeUnixNano(since(previousCollector, collectorHealthy, otelCollectorStatus, nowNanos))
					.build()
			);
		}

		return builder.build();
	}

	/**
	 * The time a component's status was first observed: the previous one's while the status is the same, now when it
	 * changed or was not there.
	 *
	 * @param previous the component as built last time, {@code null} if it was not there
	 * @param healthy  whether the component is healthy now
	 * @param status   the component's status now
	 * @param nowNanos the current time, in nanoseconds since the epoch
	 * @return the status time to report
	 */
	static long since(final ComponentHealth previous, final boolean healthy, final String status, final long nowNanos) {
		return previous != null && previous.getHealthy() == healthy && previous.getStatus().equals(status)
			? previous.getStatusTimeUnixNano()
			: nowNanos;
	}
}
