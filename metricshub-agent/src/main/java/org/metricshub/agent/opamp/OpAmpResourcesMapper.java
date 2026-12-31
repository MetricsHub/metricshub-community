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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.CONNECTOR_STATUS_METRIC_KEY;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.MONITOR_ATTRIBUTE_CONNECTOR_ID;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.STATE_SET_METRIC_FAILED;
import static org.metricshub.engine.strategy.AbstractStrategy.HOST_OBSERVED_METRIC_NAME;
import static org.metricshub.engine.strategy.collect.ProtocolHealthCheckStrategy.AUTHENTICATION;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.config.ResourceConfig;
import org.metricshub.agent.helper.OtelHelper;
import org.metricshub.agent.tunnel.HostInventory;
import org.metricshub.engine.common.helpers.KnownMonitorType;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.AbstractMetric;
import org.metricshub.engine.telemetry.metric.NumberMetric;
import org.metricshub.engine.telemetry.metric.StateSetMetric;
import org.metricshub.opamp.proto.AnyValue;
import org.metricshub.opamp.proto.ComponentHealth;
import org.metricshub.opamp.proto.KeyValue;

/**
 * Builds the {@code resources} component of the OpAMP health: one light state sheet per monitored resource, keyed
 * {@code <resource_group>/<resource_key>} like the host inventory of the tunnel ({@link HostInventory}), see
 * {@link #key(String, String)}. It carries
 * states and counts only, never a metric value nor a collect time, so that it changes only when a state changes.
 * <p>
 * Read from the telemetry managers by the OpAMP supervisor, without a lock: the collect pool is never blocked, and a
 * read during a collect sees each value either before or after it.
 * </p>
 */
public final class OpAmpResourcesMapper {

	/**
	 * Name of the resources sub-component in the health map.
	 */
	static final String RESOURCES_COMPONENT = "resources";

	static final String OK = "ok";
	static final String WARNING = "warning";
	static final String CRITICAL = "critical";
	static final String UNREACHABLE = "unreachable";
	static final String NO_CONNECTOR = "no_connector";
	static final String DISCOVERING = "discovering";
	static final String UP = "up";
	static final String DOWN = "down";

	/**
	 * Longest {@code last_error} reported.
	 */
	static final int MAX_ERROR_LENGTH = 512;

	/**
	 * A collect is late when none ended for that many collect periods.
	 */
	static final int LATE_PERIODS = 2;

	private static final String HW_STATUS = "hw.status";
	private static final String PRESENT = "present";
	private static final String DEGRADED = "degraded";
	private static final String MISSING = "missing";
	private static final String STATUS_INFORMATION = "StatusInformation";

	private OpAmpResourcesMapper() {}

	/**
	 * Builds the {@code resources} component. A status that did not change keeps its status time, and a resource keeps
	 * the time it was first reported, so that two reads with no change give an equal component.
	 *
	 * @param telemetryManagers the telemetry managers by resource group key then resource key
	 * @param agentConfig       the agent configuration, which gives each resource its collect period
	 * @param previous          the component built last time, {@code null} at first
	 * @param nowNanos          the current time, in nanoseconds since the epoch
	 * @param monotonicNanos    the current {@link System#nanoTime()}
	 * @return the {@code resources} component
	 */
	public static ComponentHealth map(
		final Map<String, Map<String, TelemetryManager>> telemetryManagers,
		final AgentConfig agentConfig,
		final ComponentHealth previous,
		final long nowNanos,
		final long monotonicNanos
	) {
		final ComponentHealth.Builder builder = ComponentHealth.newBuilder();
		if (telemetryManagers != null) {
			telemetryManagers.forEach((groupKey, resources) -> {
				if (resources != null) {
					resources.forEach((resourceKey, telemetryManager) -> {
						final String key = key(groupKey, resourceKey);
						builder.putComponentHealthMap(
							key,
							resource(
								telemetryManager,
								agentConfig == null ? null : HostInventory.resourceConfig(agentConfig, groupKey, resourceKey),
								child(previous, key),
								nowNanos,
								monotonicNanos
							)
						);
					});
				}
			});
		}
		final boolean healthy = builder.getComponentHealthMapMap().values().stream().allMatch(ComponentHealth::getHealthy);
		final String status = builder.getComponentHealthMapCount() + " resources";
		return builder.setHealthy(healthy)
			.setStatus(status)
			.setStatusTimeUnixNano(OpAmpHealthMapper.since(previous, healthy, status, nowNanos))
			.build();
	}

	/**
	 * The key of a resource's sheet: {@code <resource_group>/<resource_key>}, each part with {@code %} written
	 * {@code %25} and {@code /} written {@code %2F}, so that two resources never share a key (group {@code a/b} with
	 * resource {@code c}, group {@code a} with resource {@code b/c}) and the pair is read back by splitting at the
	 * {@code /} then decoding each part. A key without these characters is written as it is.
	 *
	 * @param groupKey    the key of the resource group, the top-level virtual one for a top-level resource
	 * @param resourceKey the key of the resource in its group
	 * @return the key of the resource's sheet
	 */
	static String key(final String groupKey, final String resourceKey) {
		return escape(groupKey) + "/" + escape(resourceKey);
	}

	private static String escape(final String part) {
		return part.replace("%", "%25").replace("/", "%2F");
	}

	/**
	 * Builds the state sheet of one resource.
	 *
	 * @param telemetryManager the telemetry manager of the resource
	 * @param resourceConfig   its configuration, {@code null} when not found
	 * @param previous         its sheet as built last time, {@code null} if it was not there
	 * @param nowNanos         the current time, in nanoseconds since the epoch
	 * @param monotonicNanos   the current {@link System#nanoTime()}
	 * @return the state sheet
	 */
	static ComponentHealth resource(
		final TelemetryManager telemetryManager,
		final ResourceConfig resourceConfig,
		final ComponentHealth previous,
		final long nowNanos,
		final long monotonicNanos
	) {
		final ComponentHealth.Builder builder = ComponentHealth.newBuilder();
		final Monitor host = telemetryManager.getEndpointHostMonitor();

		// Connectors: the failed ones and the text of their failure
		final Map<String, String> failedConnectors = new TreeMap<>();
		int okConnectors = 0;
		final Map<String, Monitor> connectors = telemetryManager.findMonitorsByType(KnownMonitorType.CONNECTOR.getKey());
		if (connectors != null) {
			for (final Monitor connector : connectors.values()) {
				final String connectorId = connector.getAttribute(MONITOR_ATTRIBUTE_CONNECTOR_ID);
				if (connectorId == null) {
					continue;
				}
				final StateSetMetric status = connector.getMetric(CONNECTOR_STATUS_METRIC_KEY, StateSetMetric.class);
				final boolean connectorFailed = status != null && STATE_SET_METRIC_FAILED.equals(status.getValue());
				final String error = connectorFailed
					? truncate(Objects.toString(connector.getLegacyTextParameters().get(STATUS_INFORMATION), "").strip())
					: "";
				if (connectorFailed) {
					failedConnectors.put(connectorId, error);
				} else {
					okConnectors++;
				}
				putChild(
					builder,
					previous,
					"connector:" + connectorId,
					!connectorFailed,
					connectorFailed ? STATE_SET_METRIC_FAILED : OK,
					error,
					nowNanos
				);
			}
		}

		// Protocols: down when the service does not answer, or refuses the credentials
		final Map<String, String> downProtocols = new TreeMap<>();
		if (host != null) {
			final Map<String, Boolean> protocols = new TreeMap<>();
			host.getMetrics().values().forEach(metric -> {
				final Map<String, String> attributes = metric.getAttributes();
				final String protocol = attributes.get("protocol");
				// A connector's own authentication check belongs to the connector
				if (
					!(metric instanceof NumberMetric number) ||
						!metric.getName().startsWith("metricshub.host.up{") ||
						protocol == null ||
						attributes.containsKey(MONITOR_ATTRIBUTE_CONNECTOR_ID) ||
						number.getValue() == null
				) {
					return;
				}
				final boolean up = number.getValue() > 0;
				protocols.merge(protocol, up, Boolean::logicalAnd);
				if (!up) {
					downProtocols.merge(
						protocol,
						AUTHENTICATION.equals(attributes.get("check")) ? "credentials refused" : "not answering",
						(first, second) -> first.equals(second) ? first : "not answering"
					);
				}
			});
			protocols.forEach(
				(protocol, up) -> putChild(
					builder,
					previous,
					"protocol:" + protocol,
					up,
					up ? UP : DOWN,
					up ? "" : downProtocols.get(protocol),
					nowNanos
				)
			);
		}

		// Monitors: counted once each, in their worst state
		int total = 0;
		final Map<String, Integer> problems = new TreeMap<>();
		int failed = 0;
		int degraded = 0;
		int missing = 0;
		for (final Map<String, Monitor> monitors : telemetryManager.getMonitors().values()) {
			for (final Monitor monitor : monitors.values()) {
				total++;
				final String state = worstState(monitor);
				if (state != null) {
					problems.merge(monitor.getType().replace('_', ' ') + " " + state, 1, Integer::sum);
					switch (state) {
						case MISSING -> missing++;
						case STATE_SET_METRIC_FAILED -> failed++;
						default -> degraded++;
					}
				}
			}
		}

		// The state of the resource, from the most to the least blocking
		final NumberMetric observed = host == null ? null : host.getMetric(HOST_OBSERVED_METRIC_NAME, NumberMetric.class);
		final String status;
		final String error;
		if (observed == null || observed.getValue() == null) {
			status = DISCOVERING;
			error = "";
		} else if (observed.getValue() <= 0) {
			status = UNREACHABLE;
			error = downProtocols.isEmpty()
				? "No protocol answers"
				: downProtocols.entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).collect(Collectors.joining(", "));
		} else if (okConnectors == 0) {
			status = NO_CONNECTOR;
			error = failedConnectors.isEmpty()
				? "No connector matches the host"
				: failedConnectors.entrySet().iterator().next().getKey() + ": " + failedConnectors.values().iterator().next();
		} else {
			if (!failedConnectors.isEmpty()) {
				problems.put("connector failed", failedConnectors.size());
			}
			status = failed + missing > 0 ? CRITICAL : degraded > 0 || !failedConnectors.isEmpty() ? WARNING : OK;
			error = problems.entrySet().stream().map(e -> e.getValue() + " " + e.getKey()).collect(Collectors.joining(", "));
		}

		final boolean healthy = OK.equals(status);
		builder.setHealthy(healthy)
			.setStatus(status)
			.setLastError(truncate(error))
			.setStatusTimeUnixNano(OpAmpHealthMapper.since(previous, healthy, status, nowNanos))
			.setStartTimeUnixNano(previous != null ? previous.getStartTimeUnixNano() : nowNanos);

		if (host != null) {
			final Map<String, String> hostAttributes = OtelHelper.buildHostAttributes(
				host.getAttributes(),
				resourceConfig == null || resourceConfig.getAttributes() == null ? Map.of() : resourceConfig.getAttributes()
			);
			for (final String key : List.of("host.name", "host.type", "os.type")) {
				final String value = hostAttributes.get(key);
				if (value != null) {
					builder.addAttributes(attribute(key, AnyValue.newBuilder().setStringValue(value)));
				}
			}
		}
		builder.addAttributes(attribute("metricshub.monitors.total", AnyValue.newBuilder().setIntValue(total)))
			.addAttributes(attribute("metricshub.monitors.failed", AnyValue.newBuilder().setIntValue(failed)))
			.addAttributes(attribute("metricshub.monitors.degraded", AnyValue.newBuilder().setIntValue(degraded)))
			.addAttributes(attribute("metricshub.monitors.missing", AnyValue.newBuilder().setIntValue(missing)))
			.addAttributes(
				attribute(
					"metricshub.collect.late",
					AnyValue.newBuilder().setBoolValue(isLate(telemetryManager, resourceConfig, monotonicNanos))
				)
			);
		return builder.build();
	}

	/**
	 * @param monitor a monitor
	 * @return {@code missing} when its {@code hw.status{state="present"}} is 0, else {@code failed} or {@code degraded}
	 *         when one of its {@code hw.status} says so, else {@code null}
	 */
	private static String worstState(final Monitor monitor) {
		String worst = null;
		for (final AbstractMetric metric : new ArrayList<>(monitor.getMetrics().values())) {
			if (!HW_STATUS.equals(metric.getName()) && !metric.getName().startsWith(HW_STATUS + "{")) {
				continue;
			}
			if (metric instanceof NumberMetric number) {
				if (
					PRESENT.equals(metric.getAttributes().get("state")) && number.getValue() != null && number.getValue() == 0
				) {
					return MISSING;
				}
			} else if (metric instanceof StateSetMetric stateSet) {
				final String value = stateSet.getValue();
				if (STATE_SET_METRIC_FAILED.equals(value)) {
					worst = STATE_SET_METRIC_FAILED;
				} else if (DEGRADED.equals(value) && worst == null) {
					worst = DEGRADED;
				}
			}
		}
		return worst;
	}

	/**
	 * @param telemetryManager the telemetry manager of the resource
	 * @param resourceConfig   its configuration, {@code null} when not found
	 * @param monotonicNanos   the current {@link System#nanoTime()}
	 * @return whether no collect ended for {@link #LATE_PERIODS} collect periods; never before the first collect, which
	 *         the {@code discovering} status covers
	 */
	static boolean isLate(
		final TelemetryManager telemetryManager,
		final ResourceConfig resourceConfig,
		final long monotonicNanos
	) {
		final long lastCollectEnd = telemetryManager.getLastCollectEnd().get();
		if (lastCollectEnd == 0 || resourceConfig == null || resourceConfig.getCollectPeriod() == null) {
			return false;
		}
		return monotonicNanos - lastCollectEnd > TimeUnit.SECONDS.toNanos(LATE_PERIODS * resourceConfig.getCollectPeriod());
	}

	/**
	 * Adds a sub-component (a connector, a protocol) to a resource's sheet, keeping its status time when unchanged.
	 */
	private static void putChild(
		final ComponentHealth.Builder builder,
		final ComponentHealth previousResource,
		final String key,
		final boolean healthy,
		final String status,
		final String error,
		final long nowNanos
	) {
		builder.putComponentHealthMap(
			key,
			ComponentHealth.newBuilder()
				.setHealthy(healthy)
				.setStatus(status)
				.setLastError(error)
				.setStatusTimeUnixNano(OpAmpHealthMapper.since(child(previousResource, key), healthy, status, nowNanos))
				.build()
		);
	}

	/**
	 * @param parent a component, {@code null} if none
	 * @param key    the key of one of its sub-components
	 * @return that sub-component, {@code null} if there is none
	 */
	private static ComponentHealth child(final ComponentHealth parent, final String key) {
		return parent == null ? null : parent.getComponentHealthMapOrDefault(key, null);
	}

	private static KeyValue attribute(final String key, final AnyValue.Builder value) {
		return KeyValue.newBuilder().setKey(key).setValue(value).build();
	}

	/**
	 * @param text a text
	 * @return the text cut to {@link #MAX_ERROR_LENGTH} characters
	 */
	static String truncate(final String text) {
		return text.length() <= MAX_ERROR_LENGTH ? text : text.substring(0, MAX_ERROR_LENGTH);
	}
}
