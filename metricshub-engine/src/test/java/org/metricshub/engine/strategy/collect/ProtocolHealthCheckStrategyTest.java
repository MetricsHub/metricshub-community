package org.metricshub.engine.strategy.collect;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.KnownMonitorType.HOST;
import static org.metricshub.engine.constants.Constants.HOSTNAME;
import static org.metricshub.engine.strategy.AbstractStrategy.HOST_OBSERVED_METRIC_NAME;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.extension.TestConfiguration;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.NumberMetric;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ProtocolHealthCheckStrategyTest {

	private static final long CURRENT_TIME_MILLIS = System.currentTimeMillis();

	@Mock
	private static ClientsExecutor clientsExecutorMock;

	@Mock
	private static IProtocolExtension protocolExtensionMock;

	@Mock
	private static IProtocolExtension additionalProtocolExtensionMock;

	static Map<String, Map<String, Monitor>> monitors;

	/**
	 * Sets up the test environment before each test method is executed.
	 * Creates a endpoint host monitor with specific properties and initializes the monitors map.
	 */
	@BeforeEach
	void setup() {
		Monitor hostMonitor = Monitor.builder().type(HOST.getKey()).isEndpoint(true).build();
		monitors = new HashMap<>(Map.of(HOST.getKey(), Map.of(HOSTNAME, hostMonitor)));
	}

	/**
	 * Creates and returns a TelemetryManager instance with a Test configuration.
	 *
	 * @return A TelemetryManager instance configured with a Test configuration.
	 */
	private TelemetryManager createTelemetryManagerWithTestConfig() {
		// Create a telemetry manager
		return TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(HOSTNAME)
					.hostname(HOSTNAME)
					.configurations(Map.of(TestConfiguration.class, TestConfiguration.builder().build()))
					.build()
			)
			.strategyTime(System.currentTimeMillis())
			.build();
	}

	@Test
	void testCheckHealth() {
		// Create a telemetry manager using a test configuration.
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();

		// Create the Extension Manager
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(protocolExtensionMock))
			.build();

		doReturn(true).when(protocolExtensionMock)
			.isValidConfiguration(telemetryManager.getHostConfiguration().getConfigurations().get(TestConfiguration.class));

		final String protocol = "snmp";

		doReturn(protocol).when(protocolExtensionMock).getIdentifier(any(TelemetryManager.class));

		doReturn(Optional.of(true)).when(protocolExtensionMock).checkProtocol(any(TelemetryManager.class));

		// Create a new protocol health check strategy
		final ProtocolHealthCheckStrategy healthCheckStrategy = new ProtocolHealthCheckStrategy(
			telemetryManager,
			CURRENT_TIME_MILLIS,
			clientsExecutorMock,
			extensionManager
		);
		assertDoesNotThrow(() -> healthCheckStrategy.run());

		assertEquals(
			ProtocolHealthCheckStrategy.UP,
			telemetryManager.getEndpointHostMonitor()
				.getMetric(
					ProtocolHealthCheckStrategy.UP_METRIC_FORMAT.formatted(protocol, ProtocolHealthCheckStrategy.CONNECTIVITY),
					NumberMetric.class
				)
				.getValue()
		);
		assertNotNull(
			telemetryManager.getEndpointHostMonitor()
				.getMetric(
					ProtocolHealthCheckStrategy.RESPONSE_TIME_METRIC_FORMAT.formatted(
						protocol,
						ProtocolHealthCheckStrategy.CONNECTIVITY
					),
					NumberMetric.class
				)
		);
		// No connectivity probe: checkProtocol reports the connectivity, there is no authentication verdict
		assertNull(upMetric(telemetryManager, protocol, ProtocolHealthCheckStrategy.AUTHENTICATION));
		assertEquals(
			ProtocolHealthCheckStrategy.UP,
			telemetryManager.getEndpointHostMonitor().getMetric(HOST_OBSERVED_METRIC_NAME, NumberMetric.class).getValue()
		);
	}

	@Test
	void testClockOffsetIsMeasuredWithThePreferredProtocolOncePerPeriod() {
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();
		final ProtocolHealthCheckStrategy strategy = new ProtocolHealthCheckStrategy(
			telemetryManager,
			CURRENT_TIME_MILLIS,
			clientsExecutorMock,
			ExtensionManager.empty()
		);
		doReturn("ipmi").when(protocolExtensionMock).getIdentifier(any(TelemetryManager.class));
		doReturn("ssh").when(additionalProtocolExtensionMock).getIdentifier(any(TelemetryManager.class));
		// The host is an hour ahead
		doReturn(Optional.of(System.currentTimeMillis() / 1000 + 3600)).when(additionalProtocolExtensionMock)
			.getHostTime(any(TelemetryManager.class));

		strategy.measureClockOffset(List.of(protocolExtensionMock, additionalProtocolExtensionMock));

		// SSH reads the clock of the operating system: the BMC is not asked
		verify(protocolExtensionMock, never()).getHostTime(any(TelemetryManager.class));
		final long offset = telemetryManager.getHostProperties().getClockOffset();
		assertTrue(offset == 3600 || offset == 3599, () -> "offset " + offset);
		assertEquals(
			(double) offset,
			telemetryManager.getEndpointHostMonitor()
				.getMetric(ProtocolHealthCheckStrategy.CLOCK_OFFSET_METRIC, NumberMetric.class)
				.getValue()
		);

		// Not measured again within the period
		strategy.measureClockOffset(List.of(protocolExtensionMock, additionalProtocolExtensionMock));
		verify(additionalProtocolExtensionMock, times(1)).getHostTime(any(TelemetryManager.class));
	}

	@Test
	void testClockOffsetUnreadableOrDisabled() {
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();
		final ProtocolHealthCheckStrategy strategy = new ProtocolHealthCheckStrategy(
			telemetryManager,
			CURRENT_TIME_MILLIS,
			clientsExecutorMock,
			ExtensionManager.empty()
		);

		// No protocol reads the time: no offset, no metric, not asked again before the next period
		strategy.measureClockOffset(List.of(protocolExtensionMock));
		assertNull(telemetryManager.getHostProperties().getClockOffset());
		assertNotNull(telemetryManager.getHostProperties().getClockOffsetMeasuredAt());
		assertNull(
			telemetryManager.getEndpointHostMonitor()
				.getMetric(ProtocolHealthCheckStrategy.CLOCK_OFFSET_METRIC, NumberMetric.class)
		);
		strategy.measureClockOffset(List.of(protocolExtensionMock));
		verify(protocolExtensionMock, times(1)).getHostTime(any(TelemetryManager.class));

		// Disabled: never asked
		telemetryManager.getHostConfiguration().setClockOffsetPeriod(0);
		telemetryManager.getHostProperties().setClockOffsetMeasuredAt(null);
		strategy.measureClockOffset(List.of(additionalProtocolExtensionMock));
		verify(additionalProtocolExtensionMock, never()).getHostTime(any(TelemetryManager.class));
	}

	@Test
	void testInterruptedCheckReportsNothing() {
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(protocolExtensionMock, additionalProtocolExtensionMock))
			.build();
		final TestConfiguration configuration = (TestConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(TestConfiguration.class);
		doReturn(true).when(protocolExtensionMock).isValidConfiguration(configuration);
		doReturn(true).when(additionalProtocolExtensionMock).isValidConfiguration(configuration);

		// The job deadline expires during the first check, which then reports the host as not up
		doAnswer(invocation -> {
			Thread.currentThread().interrupt();
			return Optional.of(false);
		}).when(protocolExtensionMock).checkProtocol(any(TelemetryManager.class));

		try {
			new ProtocolHealthCheckStrategy(telemetryManager, CURRENT_TIME_MILLIS, clientsExecutorMock, extensionManager)
				.run();

			// No more check, and a check cut short reports neither the protocol nor the host down
			verify(additionalProtocolExtensionMock, never()).checkProtocol(any(TelemetryManager.class));
			assertTrue(telemetryManager.getEndpointHostMonitor().getMetrics().isEmpty());
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
		}
	}

	@Test
	void testCheckHealthCollectsObservedDownWhenNoProtocolAnswers() {
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(protocolExtensionMock))
			.build();

		doReturn(true).when(protocolExtensionMock)
			.isValidConfiguration(telemetryManager.getHostConfiguration().getConfigurations().get(TestConfiguration.class));

		final String protocol = "ssh";
		doReturn(protocol).when(protocolExtensionMock).getIdentifier(any(TelemetryManager.class));
		doReturn(Optional.of(false)).when(protocolExtensionMock).checkProtocol(any(TelemetryManager.class));

		final ProtocolHealthCheckStrategy healthCheckStrategy = new ProtocolHealthCheckStrategy(
			telemetryManager,
			CURRENT_TIME_MILLIS,
			clientsExecutorMock,
			extensionManager
		);

		assertDoesNotThrow(healthCheckStrategy::run);
		assertEquals(
			ProtocolHealthCheckStrategy.DOWN,
			telemetryManager.getEndpointHostMonitor()
				.getMetric(
					ProtocolHealthCheckStrategy.UP_METRIC_FORMAT.formatted(protocol, ProtocolHealthCheckStrategy.CONNECTIVITY),
					NumberMetric.class
				)
				.getValue()
		);
		assertEquals(
			ProtocolHealthCheckStrategy.DOWN,
			telemetryManager.getEndpointHostMonitor().getMetric(HOST_OBSERVED_METRIC_NAME, NumberMetric.class).getValue()
		);
	}

	@Test
	void testCheckHealthCollectsObservedUpWhenAtLeastOneProtocolAnswersWithoutVerdict() {
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(protocolExtensionMock, additionalProtocolExtensionMock))
			.build();

		doReturn(true).when(protocolExtensionMock)
			.isValidConfiguration(telemetryManager.getHostConfiguration().getConfigurations().get(TestConfiguration.class));
		doReturn(true).when(additionalProtocolExtensionMock)
			.isValidConfiguration(telemetryManager.getHostConfiguration().getConfigurations().get(TestConfiguration.class));

		doReturn("snmp").when(protocolExtensionMock).getIdentifier(any(TelemetryManager.class));
		doReturn("ssh").when(additionalProtocolExtensionMock).getIdentifier(any(TelemetryManager.class));
		doReturn(Optional.of(false)).when(protocolExtensionMock).checkProtocol(any(TelemetryManager.class));
		doReturn(Optional.of(true)).when(additionalProtocolExtensionMock).checkProtocol(any(TelemetryManager.class));

		final ProtocolHealthCheckStrategy healthCheckStrategy = new ProtocolHealthCheckStrategy(
			telemetryManager,
			CURRENT_TIME_MILLIS,
			clientsExecutorMock,
			extensionManager
		);

		assertDoesNotThrow(healthCheckStrategy::run);
		assertEquals(
			ProtocolHealthCheckStrategy.DOWN,
			telemetryManager.getEndpointHostMonitor()
				.getMetric(
					ProtocolHealthCheckStrategy.UP_METRIC_FORMAT.formatted("snmp", ProtocolHealthCheckStrategy.CONNECTIVITY),
					NumberMetric.class
				)
				.getValue()
		);
		assertEquals(
			ProtocolHealthCheckStrategy.UP,
			telemetryManager.getEndpointHostMonitor()
				.getMetric(
					ProtocolHealthCheckStrategy.UP_METRIC_FORMAT.formatted("ssh", ProtocolHealthCheckStrategy.CONNECTIVITY),
					NumberMetric.class
				)
				.getValue()
		);
		assertEquals(
			ProtocolHealthCheckStrategy.UP,
			telemetryManager.getEndpointHostMonitor().getMetric(HOST_OBSERVED_METRIC_NAME, NumberMetric.class).getValue()
		);
	}

	/**
	 * Runs one health check cycle of a WBEM extension that has a connectivity probe.
	 *
	 * @param connectivity   What {@code checkConnectivity} returns
	 * @param authentication What {@code checkProtocol} returns, {@code null} when it must not be stubbed
	 * @return The telemetry manager of the host
	 */
	private TelemetryManager runCheck(final Optional<Boolean> connectivity, final Optional<Boolean> authentication) {
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();
		runCheck(telemetryManager, connectivity, authentication);
		return telemetryManager;
	}

	/**
	 * Runs the checks of a WBEM service on the given host.
	 *
	 * @param telemetryManager The telemetry manager of the host
	 * @param connectivity     What {@code checkConnectivity} returns
	 * @param authentication   What {@code checkProtocol} returns, {@code null} when it must not be stubbed
	 */
	private void runCheck(
		final TelemetryManager telemetryManager,
		final Optional<Boolean> connectivity,
		final Optional<Boolean> authentication
	) {
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(protocolExtensionMock))
			.build();
		doReturn(true).when(protocolExtensionMock)
			.isValidConfiguration(telemetryManager.getHostConfiguration().getConfigurations().get(TestConfiguration.class));
		lenient().doReturn("wbem").when(protocolExtensionMock).getIdentifier(any(TelemetryManager.class));
		doReturn(connectivity).when(protocolExtensionMock).checkConnectivity(any(TelemetryManager.class));
		if (authentication != null) {
			doReturn(authentication).when(protocolExtensionMock).checkProtocol(any(TelemetryManager.class));
		}
		new ProtocolHealthCheckStrategy(telemetryManager, CURRENT_TIME_MILLIS, clientsExecutorMock, extensionManager).run();
	}

	/**
	 * Runs the checks of an HTTP service, whose extension has no authentication verdict of its own.
	 *
	 * @param telemetryManager The telemetry manager of the host
	 * @param connectivity     What {@code checkConnectivity} returns
	 */
	private void runHttpCheck(final TelemetryManager telemetryManager, final boolean connectivity) {
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(protocolExtensionMock))
			.build();
		doReturn(true).when(protocolExtensionMock)
			.isValidConfiguration(telemetryManager.getHostConfiguration().getConfigurations().get(TestConfiguration.class));
		lenient().doReturn("http").when(protocolExtensionMock).getIdentifier(any(TelemetryManager.class));
		doReturn(Optional.of(connectivity)).when(protocolExtensionMock).checkConnectivity(any(TelemetryManager.class));
		lenient().doReturn(Optional.empty()).when(protocolExtensionMock).checkProtocol(any(TelemetryManager.class));
		new ProtocolHealthCheckStrategy(telemetryManager, CURRENT_TIME_MILLIS, clientsExecutorMock, extensionManager).run();
	}

	private static Double observed(final TelemetryManager telemetryManager) {
		return telemetryManager.getEndpointHostMonitor()
			.getMetric(HOST_OBSERVED_METRIC_NAME, NumberMetric.class)
			.getValue();
	}

	@Test
	void testHttpHostLevelAuthenticationWhileTheCredentialsAreRefused() {
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();
		telemetryManager.getHostProperties().setCredentialsRefusedProtocols(Set.of("http"));

		// At every collect up to the next detection
		for (int collect = 0; collect < 2; collect++) {
			runHttpCheck(telemetryManager, true);
			assertEquals(ProtocolHealthCheckStrategy.DOWN, upMetric(telemetryManager, "http", "authentication").getValue());
			assertEquals(
				Map.of("protocol", "http", "check", "authentication"),
				upMetric(telemetryManager, "http", "authentication").getAttributes()
			);
			// No request was timed for it
			assertNull(
				telemetryManager.getEndpointHostMonitor()
					.getMetric(
						ProtocolHealthCheckStrategy.RESPONSE_TIME_METRIC_FORMAT.formatted("http", "authentication"),
						NumberMetric.class
					)
			);
			assertEquals(ProtocolHealthCheckStrategy.DOWN, observed(telemetryManager));
		}

		// HTTP does not answer: nothing
		runHttpCheck(telemetryManager, false);
		assertNull(upMetric(telemetryManager, "http", "authentication"));

		// The next detection clears the flag: the 0 is removed
		runHttpCheck(telemetryManager, true);
		assertEquals(ProtocolHealthCheckStrategy.DOWN, upMetric(telemetryManager, "http", "authentication").getValue());
		telemetryManager.getHostProperties().setCredentialsRefusedProtocols(Set.of());
		runHttpCheck(telemetryManager, true);
		assertNull(upMetric(telemetryManager, "http", "authentication"));
		assertEquals(ProtocolHealthCheckStrategy.UP, observed(telemetryManager));
	}

	@Test
	void testCredentialsRefusedConcernTheirProtocolOnly() {
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();
		telemetryManager.getHostProperties().setCredentialsRefusedProtocols(Set.of("http"));
		runCheck(telemetryManager, Optional.of(true), Optional.empty());
		assertNull(upMetric(telemetryManager, "wbem", "authentication"));
		assertEquals(ProtocolHealthCheckStrategy.UP, observed(telemetryManager));
	}

	/**
	 * HTTP counts toward host.observed on its connectivity, unless the connectors that verify the credentials all have
	 * them refused.
	 */
	@Test
	void testHttpObservedFollowsTheVerdictsOfTheConnectors() {
		// No connector verifies the credentials
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();
		runHttpCheck(telemetryManager, true);
		assertEquals(ProtocolHealthCheckStrategy.UP, observed(telemetryManager));

		// One refuses them, none accepts them
		collectConnectorVerdict(telemetryManager, "web", ProtocolHealthCheckStrategy.DOWN);
		runHttpCheck(telemetryManager, true);
		assertEquals(ProtocolHealthCheckStrategy.DOWN, observed(telemetryManager));

		// Another accepts them
		collectConnectorVerdict(telemetryManager, "api", ProtocolHealthCheckStrategy.UP);
		runHttpCheck(telemetryManager, true);
		assertEquals(ProtocolHealthCheckStrategy.UP, observed(telemetryManager));

		// The verdicts of the HTTP connectors do not concern another protocol (a host of its own)
		setup();
		final TelemetryManager wbemHost = createTelemetryManagerWithTestConfig();
		collectConnectorVerdict(wbemHost, "web", ProtocolHealthCheckStrategy.DOWN);
		runCheck(wbemHost, Optional.of(true), Optional.empty());
		assertEquals(ProtocolHealthCheckStrategy.UP, observed(wbemHost));
	}

	private static void collectConnectorVerdict(
		final TelemetryManager telemetryManager,
		final String connectorId,
		final Double verdict
	) {
		telemetryManager.getEndpointHostMonitor()
			.getMetrics()
			.put(
				ProtocolHealthCheckStrategy.CONNECTOR_UP_METRIC_FORMAT.formatted(
					"http",
					ProtocolHealthCheckStrategy.AUTHENTICATION,
					connectorId
				),
				NumberMetric.builder().value(verdict).build()
			);
	}

	@Test
	void testHostUpAndResponseTimeCarryThePortOfTheProtocol() {
		final TestConfiguration http = mock(TestConfiguration.class);
		doReturn(true).when(http).isCorrespondingProtocol("http");
		doReturn(8000).when(http).getPort();
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(HOSTNAME)
					.hostname(HOSTNAME)
					.configurations(Map.of(TestConfiguration.class, http))
					.build()
			)
			.strategyTime(System.currentTimeMillis())
			.build();
		doReturn(true).when(protocolExtensionMock).isValidConfiguration(http);
		doReturn("http").when(protocolExtensionMock).getIdentifier(any(TelemetryManager.class));
		// The service answers and refuses the credentials: all four series carry the port
		doReturn(Optional.of(true)).when(protocolExtensionMock).checkConnectivity(any(TelemetryManager.class));
		doReturn(Optional.of(false)).when(protocolExtensionMock).checkProtocol(any(TelemetryManager.class));

		new ProtocolHealthCheckStrategy(
			telemetryManager,
			CURRENT_TIME_MILLIS,
			clientsExecutorMock,
			ExtensionManager.builder().withProtocolExtensions(List.of(protocolExtensionMock)).build()
		).run();

		for (final String check : List.of(
			ProtocolHealthCheckStrategy.CONNECTIVITY,
			ProtocolHealthCheckStrategy.AUTHENTICATION
		)) {
			final Map<String, String> attributes = Map.of("protocol", "http", "check", check, "server.port", "8000");
			assertEquals(attributes, upMetric(telemetryManager, "http", check).getAttributes());
			assertEquals(attributes, responseTimeMetric(telemetryManager, "http", check).getAttributes());
		}
	}

	@Test
	void testHostUpAndResponseTimeOfAProtocolWithoutPortCarryNone() {
		// The test configuration has no port, as ping, WMI, IPMI and the local commands
		final TelemetryManager telemetryManager = runCheck(Optional.of(true), Optional.of(true));

		for (final String check : List.of(
			ProtocolHealthCheckStrategy.CONNECTIVITY,
			ProtocolHealthCheckStrategy.AUTHENTICATION
		)) {
			final Map<String, String> attributes = Map.of("protocol", "wbem", "check", check);
			assertEquals(attributes, upMetric(telemetryManager, "wbem", check).getAttributes());
			assertEquals(attributes, responseTimeMetric(telemetryManager, "wbem", check).getAttributes());
		}
	}

	private static NumberMetric upMetric(
		final TelemetryManager telemetryManager,
		final String protocol,
		final String check
	) {
		return telemetryManager.getEndpointHostMonitor()
			.getMetric(ProtocolHealthCheckStrategy.UP_METRIC_FORMAT.formatted(protocol, check), NumberMetric.class);
	}

	private static NumberMetric responseTimeMetric(final TelemetryManager telemetryManager, final String check) {
		return responseTimeMetric(telemetryManager, "wbem", check);
	}

	private static NumberMetric responseTimeMetric(
		final TelemetryManager telemetryManager,
		final String protocol,
		final String check
	) {
		return telemetryManager.getEndpointHostMonitor()
			.getMetric(
				ProtocolHealthCheckStrategy.RESPONSE_TIME_METRIC_FORMAT.formatted(protocol, check),
				NumberMetric.class
			);
	}

	@Test
	void testEachCheckIsTimedSeparately() {
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(protocolExtensionMock))
			.build();
		doReturn(true).when(protocolExtensionMock)
			.isValidConfiguration(telemetryManager.getHostConfiguration().getConfigurations().get(TestConfiguration.class));
		lenient().doReturn("wbem").when(protocolExtensionMock).getIdentifier(any(TelemetryManager.class));
		doAnswer(invocation -> {
			Thread.sleep(300);
			return Optional.of(true);
		}).when(protocolExtensionMock).checkConnectivity(any(TelemetryManager.class));
		doAnswer(invocation -> {
			Thread.sleep(300);
			return Optional.of(true);
		}).when(protocolExtensionMock).checkProtocol(any(TelemetryManager.class));
		new ProtocolHealthCheckStrategy(telemetryManager, CURRENT_TIME_MILLIS, clientsExecutorMock, extensionManager).run();

		// Each call takes 300 ms: a series that also timed the other call would read 600 ms
		final double connectivity = responseTimeMetric(telemetryManager, "connectivity").getValue();
		final double authentication = responseTimeMetric(telemetryManager, "authentication").getValue();
		assertTrue(connectivity >= 0.3 && connectivity < 0.6, "connectivity " + connectivity);
		assertTrue(authentication >= 0.3 && authentication < 0.6, "authentication " + authentication);
		assertEquals(
			Map.of("protocol", "wbem", "check", "authentication"),
			responseTimeMetric(telemetryManager, "authentication").getAttributes()
		);
	}

	@Test
	void testConnectivityUpAuthenticationRefused() {
		final TelemetryManager telemetryManager = runCheck(Optional.of(true), Optional.of(false));

		assertEquals(ProtocolHealthCheckStrategy.UP, upMetric(telemetryManager, "wbem", "connectivity").getValue());
		assertEquals(ProtocolHealthCheckStrategy.DOWN, upMetric(telemetryManager, "wbem", "authentication").getValue());
		assertEquals(
			Map.of("protocol", "wbem", "check", "authentication"),
			upMetric(telemetryManager, "wbem", "authentication").getAttributes()
		);
		assertNotNull(responseTimeMetric(telemetryManager, "connectivity"));
		assertNotNull(responseTimeMetric(telemetryManager, "authentication"));
		// The only protocol answers but refuses the credentials: it collects nothing, the host is not observed
		assertEquals(
			ProtocolHealthCheckStrategy.DOWN,
			telemetryManager.getEndpointHostMonitor().getMetric(HOST_OBSERVED_METRIC_NAME, NumberMetric.class).getValue()
		);
	}

	@Test
	void testConnectivityDownSendsNoCredentials() {
		final TelemetryManager telemetryManager = runCheck(Optional.of(false), null);

		verify(protocolExtensionMock, never()).checkProtocol(any(TelemetryManager.class));
		assertEquals(ProtocolHealthCheckStrategy.DOWN, upMetric(telemetryManager, "wbem", "connectivity").getValue());
		assertNull(upMetric(telemetryManager, "wbem", "authentication"));
		assertNull(responseTimeMetric(telemetryManager, "connectivity"));
		assertEquals(
			ProtocolHealthCheckStrategy.DOWN,
			telemetryManager.getEndpointHostMonitor().getMetric(HOST_OBSERVED_METRIC_NAME, NumberMetric.class).getValue()
		);
	}

	@Test
	void testConnectivityUpWithoutAuthenticationVerdict() {
		final TelemetryManager telemetryManager = runCheck(Optional.of(true), Optional.empty());

		assertEquals(ProtocolHealthCheckStrategy.UP, upMetric(telemetryManager, "wbem", "connectivity").getValue());
		assertNull(upMetric(telemetryManager, "wbem", "authentication"));
		assertNotNull(responseTimeMetric(telemetryManager, "connectivity"));
		assertNull(responseTimeMetric(telemetryManager, "authentication"));
		// No authentication verdict: the connectivity alone makes the host observed
		assertEquals(
			ProtocolHealthCheckStrategy.UP,
			telemetryManager.getEndpointHostMonitor().getMetric(HOST_OBSERVED_METRIC_NAME, NumberMetric.class).getValue()
		);
	}

	@Test
	void testAuthenticationVerdictOfAPreviousCycleIsRemovedWithoutAVerdict() {
		final TelemetryManager telemetryManager = runCheck(Optional.of(true), Optional.of(false));
		assertEquals(ProtocolHealthCheckStrategy.DOWN, upMetric(telemetryManager, "wbem", "authentication").getValue());
		assertNotNull(responseTimeMetric(telemetryManager, "authentication"));

		// Next cycle: the service answers, the authentication check has no verdict (a timeout)
		doReturn(Optional.empty()).when(protocolExtensionMock).checkProtocol(any(TelemetryManager.class));
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(protocolExtensionMock))
			.build();
		new ProtocolHealthCheckStrategy(
			telemetryManager,
			CURRENT_TIME_MILLIS + 120_000,
			clientsExecutorMock,
			extensionManager
		).run();

		assertEquals(ProtocolHealthCheckStrategy.UP, upMetric(telemetryManager, "wbem", "connectivity").getValue());
		assertNull(upMetric(telemetryManager, "wbem", "authentication"));
		assertNull(responseTimeMetric(telemetryManager, "authentication"));
		assertEquals(
			ProtocolHealthCheckStrategy.UP,
			telemetryManager.getEndpointHostMonitor().getMetric(HOST_OBSERVED_METRIC_NAME, NumberMetric.class).getValue()
		);
	}

	@Test
	void testObservedWhenOneProtocolRefusesTheCredentialsAndAnotherAcceptsThem() {
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();
		// The accepted protocol is checked first: the refused one checked last must not undo the observation
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(additionalProtocolExtensionMock, protocolExtensionMock))
			.build();
		final TestConfiguration configuration = (TestConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(TestConfiguration.class);
		doReturn(true).when(protocolExtensionMock).isValidConfiguration(configuration);
		doReturn(true).when(additionalProtocolExtensionMock).isValidConfiguration(configuration);
		doReturn("wbem").when(protocolExtensionMock).getIdentifier(any(TelemetryManager.class));
		doReturn("ssh").when(additionalProtocolExtensionMock).getIdentifier(any(TelemetryManager.class));
		doReturn(Optional.of(true)).when(protocolExtensionMock).checkConnectivity(any(TelemetryManager.class));
		doReturn(Optional.of(false)).when(protocolExtensionMock).checkProtocol(any(TelemetryManager.class));
		doReturn(Optional.of(true)).when(additionalProtocolExtensionMock).checkConnectivity(any(TelemetryManager.class));
		doReturn(Optional.of(true)).when(additionalProtocolExtensionMock).checkProtocol(any(TelemetryManager.class));

		new ProtocolHealthCheckStrategy(telemetryManager, CURRENT_TIME_MILLIS, clientsExecutorMock, extensionManager).run();

		assertEquals(ProtocolHealthCheckStrategy.DOWN, upMetric(telemetryManager, "wbem", "authentication").getValue());
		assertEquals(ProtocolHealthCheckStrategy.UP, upMetric(telemetryManager, "ssh", "authentication").getValue());
		assertEquals(
			ProtocolHealthCheckStrategy.UP,
			telemetryManager.getEndpointHostMonitor().getMetric(HOST_OBSERVED_METRIC_NAME, NumberMetric.class).getValue()
		);
	}

	@Test
	void testNoConnectivityProbeServiceDown() {
		final TelemetryManager telemetryManager = runCheck(Optional.empty(), Optional.of(false));

		// The legacy checkProtocol reports the connectivity: a service that is down still reads 0
		assertEquals(ProtocolHealthCheckStrategy.DOWN, upMetric(telemetryManager, "wbem", "connectivity").getValue());
		assertNull(upMetric(telemetryManager, "wbem", "authentication"));
		assertNull(responseTimeMetric(telemetryManager, "connectivity"));
	}

	@Test
	void testNoVerdictAtAllReportsNothing() {
		// Legacy extension whose check has no verdict (a timeout): nothing is written, as before
		final TelemetryManager telemetryManager = runCheck(Optional.empty(), Optional.empty());

		assertNull(upMetric(telemetryManager, "wbem", "connectivity"));
		assertNull(upMetric(telemetryManager, "wbem", "authentication"));
		assertNull(responseTimeMetric(telemetryManager, "connectivity"));
	}

	@Test
	void testCancellationDuringTheConnectivityCheckReportsNothing() {
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(protocolExtensionMock, additionalProtocolExtensionMock))
			.build();
		final TestConfiguration configuration = (TestConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(TestConfiguration.class);
		doReturn(true).when(protocolExtensionMock).isValidConfiguration(configuration);
		doReturn(true).when(additionalProtocolExtensionMock).isValidConfiguration(configuration);
		// The job deadline expires during the connectivity probe, which then reports the service down
		doAnswer(invocation -> {
			Thread.currentThread().interrupt();
			return Optional.of(false);
		}).when(protocolExtensionMock).checkConnectivity(any(TelemetryManager.class));

		try {
			new ProtocolHealthCheckStrategy(telemetryManager, CURRENT_TIME_MILLIS, clientsExecutorMock, extensionManager)
				.run();

			verify(protocolExtensionMock, never()).checkProtocol(any(TelemetryManager.class));
			assertTrue(telemetryManager.getEndpointHostMonitor().getMetrics().isEmpty());
		} finally {
			Thread.interrupted();
		}
	}

	@Test
	void testCancellationBetweenTheChecksReportsNothing() {
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(protocolExtensionMock, additionalProtocolExtensionMock))
			.build();
		final TestConfiguration configuration = (TestConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(TestConfiguration.class);
		doReturn(true).when(protocolExtensionMock).isValidConfiguration(configuration);
		doReturn(true).when(additionalProtocolExtensionMock).isValidConfiguration(configuration);
		doReturn(Optional.of(true)).when(protocolExtensionMock).checkConnectivity(any(TelemetryManager.class));
		// The job deadline expires during the authentication check
		doAnswer(invocation -> {
			Thread.currentThread().interrupt();
			return Optional.of(false);
		}).when(protocolExtensionMock).checkProtocol(any(TelemetryManager.class));

		try {
			new ProtocolHealthCheckStrategy(telemetryManager, CURRENT_TIME_MILLIS, clientsExecutorMock, extensionManager)
				.run();

			// The connectivity verdict is dropped with the cut-short authentication check
			verify(additionalProtocolExtensionMock, never()).checkConnectivity(any(TelemetryManager.class));
			assertTrue(telemetryManager.getEndpointHostMonitor().getMetrics().isEmpty());
		} finally {
			Thread.interrupted();
		}
	}

	/**
	 * Runs one health check cycle where the protocol check sends one completed and one failed request, the failed
	 * one being accepted by the health check policy (the host is reported up).
	 */
	private void runCycleRecordingRequests(final TelemetryManager telemetryManager, final long strategyTime) {
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(protocolExtensionMock))
			.build();
		doReturn(true).when(protocolExtensionMock)
			.isValidConfiguration(telemetryManager.getHostConfiguration().getConfigurations().get(TestConfiguration.class));
		doReturn("wbem").when(protocolExtensionMock).getIdentifier(any(TelemetryManager.class));
		doAnswer(invocation -> {
			final TelemetryManager manager = invocation.getArgument(0);
			manager.getRequestStats().record("wbem", RequestOutcome.COMPLETED);
			manager.getRequestStats().record("wbem", RequestOutcome.FAILED);
			return Optional.of(true);
		}).when(protocolExtensionMock).checkProtocol(any(TelemetryManager.class));
		telemetryManager.setStrategyTime(strategyTime);
		new ProtocolHealthCheckStrategy(telemetryManager, strategyTime, clientsExecutorMock, extensionManager).run();
	}

	private static NumberMetric requestMetric(final TelemetryManager telemetryManager, final String state) {
		return telemetryManager.getEndpointHostMonitor()
			.getMetric(
				"metricshub.host.requests{state=\"%s\", operation_type=\"wbem\"}".formatted(state),
				NumberMetric.class
			);
	}

	@Test
	void testRequestMetricsAreCumulativeAcrossCycles() {
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();

		runCycleRecordingRequests(telemetryManager, CURRENT_TIME_MILLIS);
		assertEquals(1.0, requestMetric(telemetryManager, "completed").getValue());
		assertEquals(1.0, requestMetric(telemetryManager, "failed").getValue());
		assertEquals(0.0, requestMetric(telemetryManager, "timeout").getValue());
		assertEquals(
			Map.of("state", "failed", "operation_type", "wbem"),
			requestMetric(telemetryManager, "failed").getAttributes()
		);
		assertEquals("Counter", requestMetric(telemetryManager, "completed").getMetricType());
		// The health check policy is unchanged: a failed request does not make the host down
		assertEquals(
			ProtocolHealthCheckStrategy.UP,
			telemetryManager.getEndpointHostMonitor().getMetric(HOST_OBSERVED_METRIC_NAME, NumberMetric.class).getValue()
		);

		runCycleRecordingRequests(telemetryManager, CURRENT_TIME_MILLIS + 60_000);
		assertEquals(2.0, requestMetric(telemetryManager, "completed").getValue());
		assertEquals(2.0, requestMetric(telemetryManager, "failed").getValue());
		assertEquals(0.0, requestMetric(telemetryManager, "timeout").getValue());
		assertEquals(CURRENT_TIME_MILLIS + 60_000, requestMetric(telemetryManager, "completed").getCollectTime());
	}

	@Test
	void testRequestMetricsAreNotCollectedWithoutSelfMonitoring() {
		final TelemetryManager telemetryManager = createTelemetryManagerWithTestConfig();
		telemetryManager.getHostConfiguration().setEnableSelfMonitoring(false);

		runCycleRecordingRequests(telemetryManager, CURRENT_TIME_MILLIS);

		// The requests are counted, but not collected
		assertEquals(1L, telemetryManager.getRequestStats().snapshot().get("wbem").get(RequestOutcome.FAILED));
		assertTrue(
			telemetryManager.getEndpointHostMonitor()
				.getMetrics()
				.keySet()
				.stream()
				.noneMatch(name -> name.startsWith("metricshub.host.requests"))
		);
	}
}
