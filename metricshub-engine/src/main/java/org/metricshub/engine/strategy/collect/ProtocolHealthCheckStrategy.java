package org.metricshub.engine.strategy.collect;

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

import java.util.List;
import lombok.Builder;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.AbstractStrategy;
import org.metricshub.engine.telemetry.MetricFactory;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * A strategy that aims to perform health check over a hostname on each protocol
 * (HTTP, SNMP, IPMI, ...).
 *
 * <p>
 * The health check is performed at the beginning of each data collection cycle. For each protocol,
 * {@code metricshub.host.up{check="connectivity"}} reports whether the service answers and, when the
 * extension can tell, {@code metricshub.host.up{check="authentication"}} reports whether it accepts the
 * credentials (see {@link ProtocolCheckResult}). The host is observed when at least one service answers and
 * its credentials are not refused.
 * </p>
 */
@Slf4j
public class ProtocolHealthCheckStrategy extends AbstractStrategy {

	/**
	 * Protocol up status value '1.0'
	 */
	static final Double UP = 1.0;

	/**
	 * Protocol down status value '0.0'
	 */
	static final Double DOWN = 0.0;

	/**
	 * Protocol up metric format: the protocol, then the check ({@link #CONNECTIVITY} or {@link #AUTHENTICATION})
	 */
	static final String UP_METRIC_FORMAT = "metricshub.host.up{protocol=\"%s\", check=\"%s\"}";

	/**
	 * The check of the service answering, without credentials
	 */
	static final String CONNECTIVITY = "connectivity";

	/**
	 * The check of the credentials being accepted
	 */
	static final String AUTHENTICATION = "authentication";

	/**
	 * Protocol response time metric format: the protocol, then the check that was timed
	 */
	static final String RESPONSE_TIME_METRIC_FORMAT = "metricshub.host.response_time{protocol=\"%s\", check=\"%s\"}";

	/**
	 * Constructs a new {@code HealthCheckStrategy} using the provided telemetry
	 * manager, strategy time, and clients executor.
	 *
	 * @param telemetryManager The telemetry manager responsible for managing
	 *                         telemetry-related operations.
	 * @param strategyTime     The time when the strategy is executed.
	 * @param clientsExecutor  The executor for managing clients used in the
	 *                         strategy.
	 * @param extensionManager The extension manager where all the required extensions are handled.
	 */
	@Builder
	public ProtocolHealthCheckStrategy(
		@NonNull final TelemetryManager telemetryManager,
		@NonNull final Long strategyTime,
		@NonNull final ClientsExecutor clientsExecutor,
		@NonNull final ExtensionManager extensionManager
	) {
		super(telemetryManager, strategyTime, clientsExecutor, extensionManager);
	}

	@Override
	public void run() {
		// Call the extensions to check the protocol health
		final List<IProtocolExtension> protocolExtensions = extensionManager.findProtocolCheckExtensions(telemetryManager);

		boolean observed = false;
		for (final IProtocolExtension protocolExtension : protocolExtensions) {
			// Interrupted (job timeout, reload): no more check, and a check cut short must not report the host down
			if (isInterrupted()) {
				log.warn("Hostname {} - Thread interrupted: skipping the protocol checks.", telemetryManager.getHostname());
				return;
			}
			if (checkAndCollectProtocolMetrics(protocolExtension)) {
				observed = true;
			}
		}
		collectHostObserved(observed ? UP : DOWN);
		// Export the requests of the health checks now: the collect strategies do not run when no connector is detected
		collectRequestMetrics();
	}

	/**
	 * Executes the protocol checks and collects the metricshub.host.up and metricshub.host.response_time metrics.
	 *
	 * @param protocolExtension the protocol extension to check and collect metrics for
	 * @return {@code true} when the service answers and its credentials are not refused (no authentication verdict
	 *         counts as not refused), {@code false} otherwise
	 */
	private boolean checkAndCollectProtocolMetrics(final IProtocolExtension protocolExtension) {
		final ProtocolCheckResult result = ProtocolCheckResult.check(protocolExtension, telemetryManager);
		if (result.connectivity() == null) {
			return false;
		}

		final Monitor endpointHostMonitor = telemetryManager.getEndpointHostMonitor();
		final Long strategyTime = telemetryManager.getStrategyTime();
		final MetricFactory metricFactory = new MetricFactory(
			telemetryManager.getHostname(),
			telemetryManager.getConnectorStore()
		);
		// The protocol that was really checked: an extension handling several protocols
		// reports the one it exercised for this host
		final String identifier = protocolExtension.getIdentifier(telemetryManager);

		final boolean answers = result.connectivity();
		if (answers) {
			metricFactory.collectNumberMetric(
				endpointHostMonitor,
				RESPONSE_TIME_METRIC_FORMAT.formatted(identifier, CONNECTIVITY),
				result.connectivityTimeMillis() / 1000.0,
				strategyTime
			);
		}
		metricFactory.collectNumberMetric(
			endpointHostMonitor,
			UP_METRIC_FORMAT.formatted(identifier, CONNECTIVITY),
			answers ? UP : DOWN,
			strategyTime
		);

		if (result.authentication() != null) {
			metricFactory.collectNumberMetric(
				endpointHostMonitor,
				UP_METRIC_FORMAT.formatted(identifier, AUTHENTICATION),
				result.authentication() ? UP : DOWN,
				strategyTime
			);
			metricFactory.collectNumberMetric(
				endpointHostMonitor,
				RESPONSE_TIME_METRIC_FORMAT.formatted(identifier, AUTHENTICATION),
				result.authenticationTimeMillis() / 1000.0,
				strategyTime
			);
		}
		// A protocol whose credentials are refused collects nothing: it does not make the host observed
		return answers && !Boolean.FALSE.equals(result.authentication());
	}

	@Override
	public long getStrategyTimeout() {
		return telemetryManager.getHostConfiguration().getStrategyTimeout();
	}

	@Override
	public Long getStrategyTime() {
		return telemetryManager.getStrategyTime();
	}
}
