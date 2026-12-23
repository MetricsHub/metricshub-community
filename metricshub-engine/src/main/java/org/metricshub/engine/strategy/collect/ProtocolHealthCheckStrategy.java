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

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import lombok.Builder;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.AbstractStrategy;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.MetricFactory;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.NumberMetric;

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
	public static final Double UP = 1.0;

	/**
	 * Protocol down status value '0.0'
	 */
	public static final Double DOWN = 0.0;

	/**
	 * Protocol up metric format: the protocol, then the check ({@link #CONNECTIVITY} or {@link #AUTHENTICATION})
	 */
	public static final String UP_METRIC_FORMAT = "metricshub.host.up{protocol=\"%s\", check=\"%s\"}";

	/**
	 * Protocol up metric format of a connector whose criterion verifies the credentials: the protocol, the check, then
	 * the connector
	 */
	public static final String CONNECTOR_UP_METRIC_FORMAT = UP_METRIC_FORMAT.replace("}", ", connector_id=\"%s\"}");

	/**
	 * The check of the service answering, without credentials
	 */
	static final String CONNECTIVITY = "connectivity";

	/**
	 * The check of the credentials being accepted
	 */
	public static final String AUTHENTICATION = "authentication";

	/**
	 * Protocol response time metric format: the protocol, then the check that was timed
	 */
	static final String RESPONSE_TIME_METRIC_FORMAT = "metricshub.host.response_time{protocol=\"%s\", check=\"%s\"}";

	/**
	 * Clock offset metric
	 */
	static final String CLOCK_OFFSET_METRIC = "metricshub.host.clock_offset";

	/**
	 * The protocols that read the clock offset, by preference: the clock of the operating system before the one of a
	 * management controller (HTTP is often a BMC's REST API), then the clock of a database server or a JVM.
	 */
	static final List<String> CLOCK_PROTOCOLS = List.of(
		"ssh",
		"winrm",
		"wmi",
		"wbem",
		"snmp",
		"snmpv3",
		"http",
		"ipmi",
		"jdbc",
		"jmx"
	);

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
		measureClockOffset(protocolExtensions);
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
		// The resources of one host on different ports write different series
		final Integer port = protocolPort(identifier);

		final boolean answers = result.connectivity();
		if (answers) {
			setServerPort(
				metricFactory.collectNumberMetric(
					endpointHostMonitor,
					RESPONSE_TIME_METRIC_FORMAT.formatted(identifier, CONNECTIVITY),
					result.connectivityTimeMillis() / 1000.0,
					strategyTime
				),
				port
			);
		}
		setServerPort(
			metricFactory.collectNumberMetric(
				endpointHostMonitor,
				UP_METRIC_FORMAT.formatted(identifier, CONNECTIVITY),
				answers ? UP : DOWN,
				strategyTime
			),
			port
		);

		final String authenticationKey = UP_METRIC_FORMAT.formatted(identifier, AUTHENTICATION);
		final String authenticationTimeKey = RESPONSE_TIME_METRIC_FORMAT.formatted(identifier, AUTHENTICATION);
		final Boolean authentication = result.authentication() == null && answers
			? hostLevelAuthentication(identifier)
			: result.authentication();
		if (authentication != null) {
			setServerPort(
				metricFactory.collectNumberMetric(
					endpointHostMonitor,
					authenticationKey,
					authentication ? UP : DOWN,
					strategyTime
				),
				port
			);
		} else {
			// No verdict this cycle: the verdict of a previous cycle must not be read as the current one
			endpointHostMonitor.getMetrics().remove(authenticationKey);
		}
		if (result.authenticationTimeMillis() != null) {
			setServerPort(
				metricFactory.collectNumberMetric(
					endpointHostMonitor,
					authenticationTimeKey,
					result.authenticationTimeMillis() / 1000.0,
					strategyTime
				),
				port
			);
		} else {
			endpointHostMonitor.getMetrics().remove(authenticationTimeKey);
		}
		// A protocol whose credentials are refused collects nothing: it does not make the host observed
		return answers && !Boolean.FALSE.equals(authentication) && !connectorsRefuseCredentials(identifier);
	}

	/**
	 * A protocol whose check gives no verdict of its own (HTTP) gets one from automatic detection: the 0 when it had
	 * the credentials refused and no connector of the host uses the protocol, at every collect up to the next
	 * detection.
	 *
	 * @param identifier The protocol, which answers and has no verdict of its own
	 * @return {@code false} while automatic detection has the credentials of this protocol refused, {@code null}
	 *         otherwise
	 */
	private Boolean hostLevelAuthentication(final String identifier) {
		return telemetryManager.getHostProperties().getCredentialsRefusedProtocols().contains(identifier)
			? Boolean.FALSE
			: null;
	}

	/**
	 * The verdicts of the connectors are the ones of their last validation: the detection of this cycle, or the previous
	 * collect, the collect strategies validating the connectors after the protocol checks.
	 *
	 * @param identifier The protocol
	 * @return whether the connectors of the host that verify the credentials of this protocol have verdicts, and all
	 *         of them are refusals
	 */
	private boolean connectorsRefuseCredentials(final String identifier) {
		// The name of a verdict, up to the identifier of its connector
		final String prefix = CONNECTOR_UP_METRIC_FORMAT.formatted(identifier, AUTHENTICATION, "").replace("\"}", "");
		final List<Double> verdicts = telemetryManager.getEndpointHostMonitor()
			.getMetrics()
			.entrySet()
			.stream()
			.filter(entry -> entry.getKey().startsWith(prefix))
			.map(entry -> ((NumberMetric) entry.getValue()).getValue())
			.toList();
		return !verdicts.isEmpty() && verdicts.stream().noneMatch(UP::equals);
	}

	/**
	 * Measures the clock offset of the host when it was never measured or its period elapsed, with the first protocol
	 * that reads the time of the host, and collects it. The offset is the time of the host minus the middle of its
	 * request, the time of the host being rounded down to the second. A host whose time no protocol reads keeps its
	 * previous offset, none at first, and is not asked again before the next period.
	 *
	 * @param protocolExtensions the extensions of the protocols of the host
	 */
	void measureClockOffset(final List<IProtocolExtension> protocolExtensions) {
		final HostProperties hostProperties = telemetryManager.getHostProperties();
		final long period = telemetryManager.getHostConfiguration().getClockOffsetPeriod();
		// The collector reads the files and runs the commands of localhost itself: no offset
		if (period <= 0 || hostProperties.isLocalhost()) {
			return;
		}
		final Long measuredAt = hostProperties.getClockOffsetMeasuredAt();
		if (measuredAt == null || System.currentTimeMillis() - measuredAt >= period * 1000) {
			final String hostname = telemetryManager.getHostname();
			for (final IProtocolExtension extension : protocolExtensions.stream()
				.sorted(Comparator.comparingInt(extension -> clockPreference(extension.getIdentifier(telemetryManager))))
				.toList()) {
				if (isInterrupted()) {
					return;
				}
				final long start = System.currentTimeMillis();
				final Optional<Long> hostTime = readHostTime(extension);
				if (hostTime.isPresent()) {
					final long middle = (start + System.currentTimeMillis()) / 2;
					hostProperties.setClockOffset(Math.round((hostTime.get() * 1000 + 500 - middle) / 1000.0));
					log.info(
						"Hostname {} - Clock offset {} s, read through {}.",
						hostname,
						hostProperties.getClockOffset(),
						extension.getIdentifier(telemetryManager)
					);
					break;
				}
			}
			// Measured or not: no protocol is asked again before the next period, the offset kept
			hostProperties.setClockOffsetMeasuredAt(System.currentTimeMillis());
		}
		if (hostProperties.getClockOffset() != null) {
			new MetricFactory(telemetryManager.getHostname(), telemetryManager.getConnectorStore()).collectNumberMetric(
				telemetryManager.getEndpointHostMonitor(),
				CLOCK_OFFSET_METRIC,
				(double) hostProperties.getClockOffset(),
				telemetryManager.getStrategyTime()
			);
		}
	}

	/**
	 * @param identifier the identifier of a protocol
	 * @return its rank in {@link #CLOCK_PROTOCOLS}, the others last
	 */
	private static int clockPreference(final String identifier) {
		final int rank = CLOCK_PROTOCOLS.indexOf(identifier);
		return rank < 0 ? CLOCK_PROTOCOLS.size() : rank;
	}

	/**
	 * @param extension a protocol extension
	 * @return the time of the host in seconds, empty when the extension cannot read it or fails
	 */
	private Optional<Long> readHostTime(final IProtocolExtension extension) {
		try {
			return extension.getHostTime(telemetryManager);
		} catch (Exception e) {
			log.debug(
				"Hostname {} - Unable to read the time of the host through {}: {}",
				telemetryManager.getHostname(),
				extension.getIdentifier(telemetryManager),
				e.getMessage()
			);
			return Optional.empty();
		}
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
