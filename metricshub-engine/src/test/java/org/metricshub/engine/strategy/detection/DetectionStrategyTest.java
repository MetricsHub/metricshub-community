package org.metricshub.engine.strategy.detection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.KnownMonitorType.HOST;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.CONNECTOR_STATUS_METRIC_KEY;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.MONITOR_ATTRIBUTE_APPLIES_TO_OS;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.MONITOR_ATTRIBUTE_CONNECTOR_ID;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.MONITOR_ATTRIBUTE_ID;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.MONITOR_ATTRIBUTE_NAME;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.MONITOR_ATTRIBUTE_PARENT_ID;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.STATE_SET_METRIC_FAILED;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.STATE_SET_METRIC_OK;
import static org.metricshub.engine.constants.Constants.AAC_CONNECTOR_ID;
import static org.metricshub.engine.constants.Constants.AAC_CONNECTOR_NAME;
import static org.metricshub.engine.constants.Constants.HOSTNAME;
import static org.metricshub.engine.constants.Constants.HOST_ID;
import static org.metricshub.engine.constants.Constants.LOCALHOST;
import static org.metricshub.engine.strategy.AbstractStrategy.CONNECTOR_ID_FORMAT;
import static org.metricshub.engine.strategy.AbstractStrategy.HOST_OBSERVED_METRIC_NAME;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.helpers.KnownMonitorType;
import org.metricshub.engine.common.helpers.MetricsHubConstants;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.ConnectorIdentity;
import org.metricshub.engine.connector.model.identity.Detection;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.identity.criterion.DeviceTypeCriterion;
import org.metricshub.engine.connector.model.identity.criterion.HttpCriterion;
import org.metricshub.engine.connector.model.metric.MetricDefinition;
import org.metricshub.engine.connector.model.metric.MetricType;
import org.metricshub.engine.connector.model.monitor.MonitorJob;
import org.metricshub.engine.connector.model.monitor.StandardMonitorJob;
import org.metricshub.engine.connector.model.monitor.task.Discovery;
import org.metricshub.engine.connector.model.monitor.task.Mapping;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpSource;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.ICommandTransportExtension;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.extension.TestConfiguration;
import org.metricshub.engine.strategy.collect.ProtocolHealthCheckStrategy;
import org.metricshub.engine.strategy.command.CommandTransportMock;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.AbstractMetric;
import org.metricshub.engine.telemetry.metric.NumberMetric;
import org.metricshub.engine.telemetry.metric.StateSetMetric;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

class DetectionStrategyTest {

	/**
	 * The protocol that the HTTP extension names in its verdicts
	 */
	private static final String HTTP = "http";

	private static final String METRICS_HUB_CONFIGURED_CONNECTOR_ID = "MetricsHub-Configured-Connector";
	private static final String METRICS_HUB_CONFIGURED_CONNECTOR_NAME = "MetricsHub-Configured-Connector-Name";
	private static final long CURRENT_TIME_MILLIS = System.currentTimeMillis();
	private static final Set<DeviceKind> LINUX_OR_DEVICE = HostTypeDetector.fromSystemDescription("Linux");

	Connector getConnector() throws IOException {
		// Retrieve connectors from connectors directory
		final Path yamlTestPath = Paths.get(
			"src",
			"test",
			"resources",
			"test-files",
			"connector",
			"connectorLibraryParser"
		);
		final Map<String, Connector> connectors = new ConnectorStore(yamlTestPath).getStore();
		return connectors.get(AAC_CONNECTOR_ID);
	}

	@Test
	void testCreateMonitors() throws IOException {
		// Retrieve connector from connectors directory
		final Connector connector = getConnector();
		final Map<String, MetricDefinition> connectorMetrics = new HashMap<>();
		connectorMetrics.put(CONNECTOR_STATUS_METRIC_KEY, MetricDefinition.builder().type(MetricType.GAUGE).build());
		connector.setMetrics(connectorMetrics);

		// Initiate telemetryManager with host configuration
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder().hostId(HOST_ID).hostType(DeviceKind.LINUX).hostname(LOCALHOST).build()
			)
			.build();

		// Create detectionStrategy with the previously created telemetryManager
		final DetectionStrategy detectionStrategy = new DetectionStrategy(
			telemetryManager,
			new Date().getTime(),
			new ClientsExecutor(telemetryManager),
			ExtensionManager.empty()
		);

		// Create a list of CriterionTestResult
		final List<CriterionTestResult> criterionTestResultList = new ArrayList<>();

		// Create an instance of CriterionTestResult with success set to true and add to the CriterionTestResult list
		final CriterionTestResult criterionTestResult = CriterionTestResult.builder().success(true).build();
		criterionTestResultList.add(criterionTestResult);

		// Create a ConnectorTestResult instance and set the connector and the previously created criterionTestResultList
		final ConnectorTestResult connectorTestResult = ConnectorTestResult.builder()
			.connector(connector)
			.criterionTestResults(criterionTestResultList)
			.build();

		// Create a ConnectorTestResult list and add the previously created connectorTestResult to it
		final List<ConnectorTestResult> connectorTestResultList = new ArrayList<>();
		connectorTestResultList.add(connectorTestResult);

		// Call DetectionStrategy and invoke create monitors with the previously created connectorTestResultList instance
		detectionStrategy.createConnectorMonitors(connectorTestResultList);

		final String compiledFilename = connector.getCompiledFilename();

		// Check monitor attributes
		final String monitorId = String.format("%s_%s", KnownMonitorType.CONNECTOR.getKey(), compiledFilename);

		assertEquals(1, telemetryManager.getMonitors().size());
		assertEquals(1, telemetryManager.getMonitors().get(KnownMonitorType.CONNECTOR.getKey()).size());
		assertEquals(
			"AAC",
			telemetryManager.getMonitors()
				.get(KnownMonitorType.CONNECTOR.getKey())
				.get(monitorId)
				.getAttributes()
				.get(MONITOR_ATTRIBUTE_ID)
		);
		assertEquals(
			AAC_CONNECTOR_NAME,
			telemetryManager.getMonitors()
				.get(KnownMonitorType.CONNECTOR.getKey())
				.get(monitorId)
				.getAttributes()
				.get(MONITOR_ATTRIBUTE_NAME)
		);
		assertEquals(
			AAC_CONNECTOR_ID,
			telemetryManager.getMonitors()
				.get(KnownMonitorType.CONNECTOR.getKey())
				.get(monitorId)
				.getAttributes()
				.get(MONITOR_ATTRIBUTE_CONNECTOR_ID)
		);
		assertEquals(
			Stream.of(DeviceKind.LINUX, DeviceKind.WINDOWS)
				.sorted()
				.map(deviceKind -> deviceKind.toString().toLowerCase())
				.collect(Collectors.joining(",")),
			telemetryManager.getMonitors()
				.get(KnownMonitorType.CONNECTOR.getKey())
				.get(monitorId)
				.getAttributes()
				.get(MONITOR_ATTRIBUTE_APPLIES_TO_OS)
		);

		// Check monitor metrics
		StateSetMetric stateSetMetric = telemetryManager.getMonitors()
			.get(KnownMonitorType.CONNECTOR.getKey())
			.get(monitorId)
			.getMetric(CONNECTOR_STATUS_METRIC_KEY, StateSetMetric.class);
		assertEquals(MetricsHubConstants.STATE_SET_METRIC_OK, stateSetMetric.getValue());

		// Set criterion test result to isSuccess = false, call DetectionStrategy and expect the metric to be set to failed
		criterionTestResult.setSuccess(false);
		detectionStrategy.createConnectorMonitors(connectorTestResultList);
		stateSetMetric = telemetryManager.getMonitors()
			.get(KnownMonitorType.CONNECTOR.getKey())
			.get(monitorId)
			.getMetric(CONNECTOR_STATUS_METRIC_KEY, StateSetMetric.class);
		assertEquals(MetricsHubConstants.STATE_SET_METRIC_FAILED, stateSetMetric.getValue());
	}

	@Test
	void testCollectConnectorStatusMetricUsingConnectorResult() throws IOException {
		// Retrieve connector from connectors directory
		final Connector connector = getConnector();

		// Create a list of CriterionTestResult
		final List<CriterionTestResult> criterionTestResultList = new ArrayList<>();

		// Create an instance of CriterionTestResult with success set to true and add to the CriterionTestResult list
		final CriterionTestResult criterionTestResult = CriterionTestResult.builder().success(true).build();
		criterionTestResultList.add(criterionTestResult);

		// Create a ConnectorTestResult instance and set the connector and the previously created criterionTestResultList
		final ConnectorTestResult connectorTestResult = ConnectorTestResult.builder()
			.connector(connector)
			.criterionTestResults(criterionTestResultList)
			.build();

		// Initiate telemetryManager with host configuration
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder().hostId(HOST_ID).hostType(DeviceKind.LINUX).hostname(LOCALHOST).build()
			)
			.build();

		// Create detectionStrategy with the previously created telemetryManager
		final DetectionStrategy detectionStrategy = new DetectionStrategy(
			telemetryManager,
			new Date().getTime(),
			new ClientsExecutor(telemetryManager),
			ExtensionManager.empty()
		);

		detectionStrategy.createConnectorMonitor(connectorTestResult);

		// Retrieve the created monitor
		final Map<String, Monitor> connectorMonitorMap = telemetryManager.getMonitors()
			.get(KnownMonitorType.CONNECTOR.getKey());
		final String compiledFilename = connector.getConnectorIdentity().getCompiledFilename();
		final Monitor monitor = connectorMonitorMap.get(
			String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), compiledFilename)
		);
		// Retrieve monitor's metric value (ConnectorResult is successful)
		AbstractMetric metric = monitor.getMetrics().get(CONNECTOR_STATUS_METRIC_KEY);
		assertTrue(metric instanceof StateSetMetric);
		assertEquals(STATE_SET_METRIC_OK, ((StateSetMetric) metric).getValue());

		// Switch CriterionTestResult success to false
		criterionTestResult.setSuccess(false);

		// Call create monitor again with criterionTestResult set to failed
		detectionStrategy.createConnectorMonitor(connectorTestResult);

		// Retrieve monitor's metric value (ConnectorResult is failed)
		metric = monitor.getMetrics().get(CONNECTOR_STATUS_METRIC_KEY);
		assertEquals(STATE_SET_METRIC_FAILED, ((StateSetMetric) metric).getValue());
	}

	@Test
	void testRunResolvesHostnameOnlyWhenConfigurationsDo() {
		final String host = "resolved-to-loopback.invalid";
		final InetAddress loopback = InetAddress.getLoopbackAddress();
		for (final boolean resolves : new boolean[] { true, false }) {
			final IConfiguration configuration = mock(IConfiguration.class);
			when(configuration.getHostname()).thenReturn(host);
			when(configuration.resolvesHostname()).thenReturn(resolves);
			final TelemetryManager telemetryManager = TelemetryManager.builder()
				.hostConfiguration(
					HostConfiguration.builder()
						.hostId(HOST_ID)
						.hostType(DeviceKind.LINUX)
						.hostname(host)
						.configurations(Map.of(TestConfiguration.class, configuration))
						.build()
				)
				.connectorStore(new ConnectorStore())
				.build();

			try (MockedStatic<InetAddress> inetAddress = mockStatic(InetAddress.class, CALLS_REAL_METHODS)) {
				// Resolved, the name is the loopback: the host is local only when its configurations resolve it
				inetAddress.when(() -> InetAddress.getByName(host)).thenReturn(loopback);
				new DetectionStrategy(
					telemetryManager,
					new Date().getTime(),
					new ClientsExecutor(telemetryManager),
					ExtensionManager.empty()
				).run();
			}
			assertEquals(resolves, telemetryManager.getHostProperties().isLocalhost());
		}
	}

	@Test
	void testInterruptedDetectionLeavesConnectorMonitors() {
		final Connector connector = new Connector();
		final ConnectorIdentity identity = new ConnectorIdentity();
		identity.setDisplayName(METRICS_HUB_CONFIGURED_CONNECTOR_NAME);
		connector.setConnectorIdentity(identity);
		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(Map.of(METRICS_HUB_CONFIGURED_CONNECTOR_ID, connector));
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(HOST_ID)
					.hostType(DeviceKind.LINUX)
					.hostname(LOCALHOST)
					.configuredConnectorId(METRICS_HUB_CONFIGURED_CONNECTOR_ID)
					.configurations(Map.of(TestConfiguration.class, TestConfiguration.builder().build()))
					.build()
			)
			.connectorStore(connectorStore)
			.build();

		// An abandoned detection (job timeout, reload) writes no connector monitor and no connector status
		Thread.currentThread().interrupt();
		try {
			new DetectionStrategy(
				telemetryManager,
				new Date().getTime(),
				new ClientsExecutor(telemetryManager),
				ExtensionManager.empty()
			).run();

			assertNull(
				telemetryManager.findMonitorByTypeAndId(
					KnownMonitorType.CONNECTOR.getKey(),
					"connector_" + METRICS_HUB_CONFIGURED_CONNECTOR_ID
				)
			);
		} finally {
			Thread.interrupted();
		}
	}

	/**
	 * A forced connector whose criterion verifies the credentials gets its verdict at the first detection, passed or
	 * failed by a refusal. An interrupted detection leaves the verdicts as they are.
	 */
	/**
	 * A detection is complete when every forced connector has its result: one cut short by the timeout of the threads
	 * pool makes the caller run it again.
	 */
	@Test
	void testForcedConnectorWithoutResultLeavesTheDetectionIncomplete() {
		final TelemetryManager telemetryManager = newAuthenticationTelemetryManager(Set.of("+web", "+api"));
		final IProtocolExtension extension = newAuthenticationExtension();
		assertTrue(runDetection(telemetryManager, extension).isComplete());

		try (
			MockedConstruction<ConnectorSelection> _ = mockConstruction(
				ConnectorSelection.class,
				(mock, _) -> when(mock.run()).thenReturn(List.of())
			)
		) {
			assertFalse(runDetection(telemetryManager, extension).isComplete());
		}
	}

	@Test
	void testForcedConnectorsCollectTheAuthenticationVerdict() {
		final TelemetryManager telemetryManager = newAuthenticationTelemetryManager(Set.of("+web", "+api"));
		final IProtocolExtension extension = newAuthenticationExtension();

		runDetection(telemetryManager, extension);
		assertEquals(0.0, authenticationVerdict(telemetryManager, "web"));
		assertEquals(1.0, authenticationVerdict(telemetryManager, "api"));

		// Interrupted while a criterion runs (the host is sequential: on the strategy thread), with a verdict
		doAnswer(_ -> {
			Thread.currentThread().interrupt();
			return CriterionTestResult.builder().success(true).authentication(true).authenticationProtocol(HTTP).build();
		}).when(extension).processCriterion(any(), anyString(), any(), anyBoolean());
		try {
			runDetection(telemetryManager, extension);
		} finally {
			Thread.interrupted();
		}
		assertEquals(0.0, authenticationVerdict(telemetryManager, "web"));
	}

	/**
	 * Automatic detection: a verdict for each connector it keeps, none for a candidate it drops that no detection
	 * established; an established one gets the verdict of this detection.
	 */
	@Test
	void testAutomaticDetectionCollectsTheVerdictOfKeptConnectors() {
		final TelemetryManager telemetryManager = newAuthenticationTelemetryManager(null);
		final IProtocolExtension extension = newAuthenticationExtension();

		runDetection(telemetryManager, extension);
		assertEquals(1.0, authenticationVerdict(telemetryManager, "api"));
		assertNull(authenticationVerdict(telemetryManager, "web"));

		// The credentials of "api" are now refused: automatic detection drops it, the connector stays established with
		// the verdict of this detection, not its earlier 1; "web", never established, still has none
		doReturn(CriterionTestResult.builder().success(false).authentication(false).authenticationProtocol(HTTP).build())
			.when(extension)
			.processCriterion(any(), anyString(), any(), anyBoolean());
		runDetection(telemetryManager, extension);
		assertEquals(0.0, authenticationVerdict(telemetryManager, "api"));
		assertNull(authenticationVerdict(telemetryManager, "web"));

		// No answer this time: no verdict
		doReturn(CriterionTestResult.builder().success(false).build()).when(extension)
			.processCriterion(any(), anyString(), any(), anyBoolean());
		runDetection(telemetryManager, extension);
		assertNull(authenticationVerdict(telemetryManager, "api"));
	}

	/**
	 * Automatic detection stops the criteria of a connector at the first failed one: the next criteria are not sent,
	 * whether they verify the credentials or not. A criterion that verifies the credentials and comes first is sent and
	 * gives its verdict.
	 */
	@Test
	void testAutomaticDetectionStopsAtTheFirstFailedCriterion() {
		final TelemetryManager telemetryManager = newIdentityTelemetryManager(null);
		final IProtocolExtension extension = newAuthenticationExtension();

		runDetection(telemetryManager, extension);
		verifyRequests(extension, "/web", 3);
		verifyRequests(extension, "/api", 1);
		verifyRequests(extension, "/other", 0);

		final AutomaticDetection automaticDetection = new AutomaticDetection(
			telemetryManager,
			new ClientsExecutor(telemetryManager),
			Set.of(),
			ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build()
		);
		final Map<String, Connector> store = telemetryManager.getConnectorStore().getStore();
		final ConnectorTestResult identity = automaticDetection.runConnectorDetectionCriteria(
			store.get("identity"),
			LOCALHOST
		);
		assertEquals(1, identity.getCriterionTestResults().size());
		assertFalse(identity.isSuccess());
		assertEquals(
			Optional.of(true),
			automaticDetection.runConnectorDetectionCriteria(store.get("first"), LOCALHOST).getAuthenticationVerdict()
		);
	}

	/**
	 * Forced connectors (connector selection) test every criterion, also after a failure.
	 */
	@Test
	void testForcedConnectorsTestEveryCriterionAfterAFailure() {
		final IProtocolExtension extension = newAuthenticationExtension();

		runDetection(newIdentityTelemetryManager(Set.of("+identity", "+plain", "+first")), extension);
		verifyRequests(extension, "/web", 3);
		verifyRequests(extension, "/api", 2);
		verifyRequests(extension, "/other", 1);
	}

	/**
	 * @param connectors The connector directives of the host
	 * @return a telemetry manager with three connectors: "identity" tests the refused "/web" then the accepted "/api"
	 *         that verifies the credentials, "plain" tests "/web" then "/other", "first" tests "/api" then "/web"
	 */
	private static TelemetryManager newIdentityTelemetryManager(final Set<String> connectors) {
		final TelemetryManager telemetryManager = newAuthenticationTelemetryManager(connectors);
		final HttpCriterion web = HttpCriterion.builder().type("http").url("/web").build();
		final HttpCriterion other = HttpCriterion.builder().type("http").url("/other").build();
		final HttpCriterion api = HttpCriterion.builder().type("http").url("/api").authenticationCheck(true).build();
		telemetryManager.getConnectorStore()
			.setStore(
				Map.of(
					"identity",
					newAuthenticationConnector("identity", List.of(web, api)),
					"plain",
					newAuthenticationConnector("plain", List.of(web, other)),
					"first",
					newAuthenticationConnector("first", List.of(api, web))
				)
			);
		return telemetryManager;
	}

	private static void verifyRequests(final IProtocolExtension extension, final String url, final int count) {
		verify(extension, times(count)).processCriterion(
			argThat(criterion -> url.equals(((HttpCriterion) criterion).getUrl())),
			anyString(),
			any(),
			anyBoolean()
		);
	}

	/**
	 * @param connectors The connector directives of the host
	 * @return a telemetry manager with two connectors whose criterion verifies the credentials: "web" is refused,
	 *         "api" accepted
	 */
	private static TelemetryManager newAuthenticationTelemetryManager(final Set<String> connectors) {
		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(
			Map.of("web", newAuthenticationConnector("web", "/web"), "api", newAuthenticationConnector("api", "/api"))
		);
		return TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(HOST_ID)
					.hostType(DeviceKind.LINUX)
					.hostname(LOCALHOST)
					.connectors(connectors)
					.sequential(true)
					.configurations(Map.of(TestConfiguration.class, TestConfiguration.builder().build()))
					.build()
			)
			.connectorStore(connectorStore)
			.build();
	}

	private static Connector newAuthenticationConnector(final String id, final String url) {
		return newAuthenticationConnector(
			id,
			List.of(HttpCriterion.builder().type("http").url(url).authenticationCheck(true).build())
		);
	}

	private static Connector newAuthenticationConnector(final String id, final List<Criterion> criteria) {
		return Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(id)
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).criteria(criteria).build())
					.build()
			)
			.sourceTypes(new HashSet<>(Set.of(HttpSource.class)))
			.build();
	}

	/**
	 * @return an extension that refuses the credentials of "/web" and accepts those of "/api"
	 */
	private static IProtocolExtension newAuthenticationExtension() {
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		when(extension.isValidConfiguration(any())).thenReturn(true);
		when(extension.getIdentifier(any(TelemetryManager.class))).thenReturn(HTTP);
		when(extension.getSupportedSources()).thenReturn(Set.of(HttpSource.class));
		when(extension.getSupportedCriteria()).thenReturn(Set.of(HttpCriterion.class));
		when(extension.getConfigurationToSourceMapping()).thenReturn(
			Map.of(TestConfiguration.class, Set.of(HttpSource.class))
		);
		when(extension.processCriterion(any(), anyString(), any(), anyBoolean())).thenAnswer(invocation -> {
			final boolean accepted = "/api".equals(invocation.<HttpCriterion>getArgument(0).getUrl());
			return CriterionTestResult.builder()
				.success(accepted)
				.authentication(accepted)
				.authenticationProtocol(HTTP)
				.build();
		});
		return extension;
	}

	private static DetectionStrategy runDetection(
		final TelemetryManager telemetryManager,
		final IProtocolExtension extension
	) {
		final DetectionStrategy detection = new DetectionStrategy(
			telemetryManager,
			new Date().getTime(),
			new ClientsExecutor(telemetryManager),
			ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build()
		);
		detection.run();
		return detection;
	}

	private static Double authenticationVerdict(final TelemetryManager telemetryManager, final String connectorId) {
		final NumberMetric metric = telemetryManager.getEndpointHostMonitor()
			.getMetric(
				"metricshub.host.up{protocol=\"http\", check=\"authentication\", connector_id=\"" + connectorId + "\"}",
				NumberMetric.class
			);
		return metric == null ? null : metric.getValue();
	}

	/**
	 * Host-level HTTP authentication: automatic detection had the credentials refused (401 or 403) by a criterion that
	 * verifies them, none accepted them, and no connector of the host uses HTTP.
	 */
	@Test
	void testHttpCredentialsRefusedByAutomaticDetection() {
		final Map<String, CriterionTestResult> results = new HashMap<>(Map.of("/web", refused(), "/api", notFound()));
		final TelemetryManager telemetryManager = newAuthenticationTelemetryManager(null);
		final IProtocolExtension extension = newVerdictExtension(results);

		runDetection(telemetryManager, extension);
		assertTrue(telemetryManager.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));

		// Interrupted while a criterion runs: the detection proves nothing, the flag is left as it is
		doAnswer(_ -> {
			Thread.currentThread().interrupt();
			return notFound();
		}).when(extension).processCriterion(any(), anyString(), any(), anyBoolean());
		try {
			runDetection(telemetryManager, extension);
		} finally {
			Thread.interrupted();
		}
		assertTrue(telemetryManager.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));

		// The next detection, where "api" accepts them, clears it and removes the host-level 0 of the protocol checks
		final String hostLevelKey = "metricshub.host.up{protocol=\"http\", check=\"authentication\"}";
		telemetryManager.getEndpointHostMonitor().getMetrics().put(hostLevelKey, NumberMetric.builder().value(0.0).build());
		results.put("/api", accepted());
		runDetection(telemetryManager, newVerdictExtension(results));
		assertFalse(telemetryManager.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));
		assertNull(telemetryManager.getEndpointHostMonitor().getMetric(hostLevelKey, NumberMetric.class));
		assertEquals(1.0, authenticationVerdict(telemetryManager, "api"));

		// A connector detected that uses HTTP without verifying the credentials: the refusals of
		// the candidates that do not match the device tell nothing, no host-level 0
		final TelemetryManager plainHost = newAuthenticationTelemetryManager(null);
		final Connector plain = newAuthenticationConnector("plain", "/plain");
		plain.getConnectorIdentity()
			.getDetection()
			.setCriteria(List.of(HttpCriterion.builder().type("http").url("/plain").build()));
		plainHost.getConnectorStore().setStore(Map.of("web", newAuthenticationConnector("web", "/web"), "plain", plain));
		runDetection(
			plainHost,
			newVerdictExtension(Map.of("/web", refused(), "/plain", CriterionTestResult.builder().success(true).build()))
		);
		assertNotNull(
			plainHost.findMonitorByTypeAndId(
				KnownMonitorType.CONNECTOR.getKey(),
				String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), "plain")
			)
		);
		assertFalse(plainHost.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));

		// A connector detected earlier that does not use HTTP (SNMP): no HTTP connector could be detected, the 0 stays
		final TelemetryManager snmpHost = newAuthenticationTelemetryManager(null);
		final Connector snmp = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().compiledFilename("snmp").build())
			.sourceTypes(new HashSet<>(Set.of(SnmpSource.class)))
			.build();
		snmpHost.getConnectorStore()
			.setStore(
				Map.of(
					"web",
					newAuthenticationConnector("web", "/web"),
					"api",
					newAuthenticationConnector("api", "/api"),
					"snmp",
					snmp
				)
			);
		final Monitor snmpMonitor = Monitor.builder().type(KnownMonitorType.CONNECTOR.getKey()).build();
		snmpMonitor.addAttribute(MONITOR_ATTRIBUTE_ID, "snmp");
		snmpHost.addNewMonitor(
			snmpMonitor,
			KnownMonitorType.CONNECTOR.getKey(),
			String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), "snmp")
		);
		final IProtocolExtension snmpExtension = newVerdictExtension(Map.of("/web", refused(), "/api", notFound()));
		runDetection(snmpHost, snmpExtension);
		assertTrue(snmpHost.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));
		// With an HTTP source, it uses HTTP
		snmp.getSourceTypes().add(HttpSource.class);
		runDetection(snmpHost, snmpExtension);
		assertFalse(snmpHost.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));

		// Answered failures that are not a 401 or a 403 (an unknown device): not a refusal
		final TelemetryManager notFoundHost = newAuthenticationTelemetryManager(null);
		runDetection(notFoundHost, newVerdictExtension(Map.of("/web", notFound(), "/api", notFound())));
		assertFalse(notFoundHost.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));

		// No verdict at all (no answer, or criteria without the flag)
		final TelemetryManager noVerdictHost = newAuthenticationTelemetryManager(null);
		final CriterionTestResult noAnswer = CriterionTestResult.builder().success(false).build();
		runDetection(noVerdictHost, newVerdictExtension(Map.of("/web", noAnswer, "/api", noAnswer)));
		assertFalse(noVerdictHost.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));

		// Custom monitors: automatic detection does not run, the refusal of an earlier detection is cleared
		final TelemetryManager customHost = newAuthenticationTelemetryManager(Set.of("web"));
		customHost.getHostConfiguration().setConfiguredConnectorId("custom");
		final Connector custom = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().compiledFilename("custom").displayName("Custom").build())
			.build();
		customHost.getConnectorStore().setStore(Map.of("web", newAuthenticationConnector("web", "/web"), "custom", custom));
		final IProtocolExtension customExtension = newVerdictExtension(Map.of("/web", refused()));
		runDetection(customHost, customExtension);
		customHost.getHostProperties().setCredentialsRefusedProtocols(Set.of(HTTP));
		customHost.getEndpointHostMonitor().getMetrics().put(hostLevelKey, NumberMetric.builder().value(0.0).build());
		runDetection(customHost, customExtension);
		verify(customExtension, times(0)).processCriterion(any(), anyString(), any(), anyBoolean());
		assertFalse(customHost.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));
		assertNull(customHost.getEndpointHostMonitor().getMetric(hostLevelKey, NumberMetric.class));
	}

	/**
	 * A candidate that accepted the credentials proves they are right, even one that automatic detection does not keep
	 * (another criterion failed, superseded, last resort).
	 */
	@Test
	void testHttpCredentialsAcceptedByADroppedCandidate() {
		final TelemetryManager telemetryManager = newAuthenticationTelemetryManager(null);
		final CriterionTestResult acceptedButFailed = CriterionTestResult.builder()
			.success(false)
			.authentication(true)
			.authenticationProtocol(HTTP)
			.build();
		runDetection(telemetryManager, newVerdictExtension(Map.of("/web", refused(), "/api", acceptedButFailed)));
		assertFalse(telemetryManager.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));
		assertNull(telemetryManager.findMonitorsByType(KnownMonitorType.CONNECTOR.getKey()));

		// "api" has two criteria that verify the credentials: the first passes without accepting them (its expected
		// result matches the refusal), the second accepts them; a last criterion fails, so "api" is not detected
		// (automatic detection stops at a failed criterion only)
		final TelemetryManager twoCriteriaHost = newAuthenticationTelemetryManager(null);
		final Connector api = newAuthenticationConnector("api", "/api");
		api.getConnectorIdentity()
			.getDetection()
			.setCriteria(
				List.of(
					HttpCriterion.builder().type("http").url("/legacy").authenticationCheck(true).build(),
					HttpCriterion.builder().type("http").url("/api").authenticationCheck(true).build(),
					HttpCriterion.builder().type("http").url("/missing").build()
				)
			);
		twoCriteriaHost.getConnectorStore().setStore(Map.of("web", newAuthenticationConnector("web", "/web"), "api", api));
		runDetection(
			twoCriteriaHost,
			newVerdictExtension(
				Map.of(
					"/web",
					refused(),
					"/legacy",
					CriterionTestResult.builder().success(true).authentication(false).authenticationProtocol(HTTP).build(),
					"/api",
					accepted(),
					"/missing",
					notFound()
				)
			)
		);
		assertNull(
			twoCriteriaHost.findMonitorByTypeAndId(
				KnownMonitorType.CONNECTOR.getKey(),
				String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), "api")
			)
		);
		assertFalse(twoCriteriaHost.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));

		// "api" passes and accepts them, but "boss" supersedes it (no host-level 0 either way: "boss" uses HTTP)
		final TelemetryManager supersededHost = newAuthenticationTelemetryManager(null);
		final Connector boss = newAuthenticationConnector("boss", "/boss");
		boss.getConnectorIdentity()
			.getDetection()
			.setCriteria(List.of(HttpCriterion.builder().type("http").url("/boss").build()));
		boss.getConnectorIdentity().getDetection().setSupersedes(Set.of("api"));
		supersededHost.getConnectorStore()
			.setStore(
				Map.of(
					"web",
					newAuthenticationConnector("web", "/web"),
					"api",
					newAuthenticationConnector("api", "/api"),
					"boss",
					boss
				)
			);
		runDetection(
			supersededHost,
			newVerdictExtension(
				Map.of("/web", refused(), "/api", accepted(), "/boss", CriterionTestResult.builder().success(true).build())
			)
		);
		assertNull(
			supersededHost.findMonitorByTypeAndId(
				KnownMonitorType.CONNECTOR.getKey(),
				String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), "api")
			)
		);
		assertFalse(supersededHost.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));
	}

	/**
	 * A connector detected earlier that a matching connector supersedes now loses its connector monitor, its monitors
	 * and its verdict: both would report the same entities. A candidate dropped because a criterion failed keeps them.
	 */
	@Test
	void testSupersededConnectorRemovedAtRediscovery() {
		final TelemetryManager telemetryManager = newAuthenticationTelemetryManager(null);
		final Connector boss = newAuthenticationConnector("boss", "/boss");
		boss.getConnectorIdentity()
			.getDetection()
			.setCriteria(List.of(HttpCriterion.builder().type("http").url("/boss").build()));
		boss.getConnectorIdentity().getDetection().setSupersedes(Set.of("API"));
		telemetryManager.getConnectorStore()
			.setStore(
				Map.of(
					"web",
					newAuthenticationConnector("web", "/web"),
					"api",
					newAuthenticationConnector("api", "/api"),
					"boss",
					boss
				)
			);
		final Map<String, CriterionTestResult> results = new HashMap<>(
			Map.of("/web", notFound(), "/api", accepted(), "/boss", CriterionTestResult.builder().success(false).build())
		);
		final IProtocolExtension extension = newVerdictExtension(results);
		final String apiMonitorId = String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), "api");

		// "boss" does not answer: "api" is detected and discovers a port
		runDetection(telemetryManager, extension);
		assertNotNull(telemetryManager.findMonitorByTypeAndId(KnownMonitorType.CONNECTOR.getKey(), apiMonitorId));
		final Monitor port = Monitor.builder().type("network").build();
		port.addAttribute(MONITOR_ATTRIBUTE_CONNECTOR_ID, "api");
		telemetryManager.addNewMonitor(port, "network", "api_network_eno1");

		// The credentials of "api" are refused: dropped, not superseded, it keeps its monitors and its 0
		results.put("/api", refused());
		runDetection(telemetryManager, extension);
		assertNotNull(telemetryManager.findMonitorByTypeAndId(KnownMonitorType.CONNECTOR.getKey(), apiMonitorId));
		assertEquals(1, telemetryManager.findMonitorsByType("network").size());
		assertEquals(0.0, authenticationVerdict(telemetryManager, "api"));

		// "boss" matches and supersedes "api", which matches too: "api" and its port are removed
		results.put("/api", accepted());
		results.put("/boss", CriterionTestResult.builder().success(true).build());
		runDetection(telemetryManager, extension);
		assertNotNull(
			telemetryManager.findMonitorByTypeAndId(
				KnownMonitorType.CONNECTOR.getKey(),
				String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), "boss")
			)
		);
		assertNull(telemetryManager.findMonitorByTypeAndId(KnownMonitorType.CONNECTOR.getKey(), apiMonitorId));
		assertTrue(telemetryManager.findMonitorsByType("network").isEmpty());
		assertNull(authenticationVerdict(telemetryManager, "api"));
	}

	/**
	 * A last resort connector that a regular connector replaces supersedes nothing: the connector it lists keeps its
	 * monitors when it fails.
	 */
	@Test
	void testReplacedLastResortConnectorRemovesNothing() {
		final String network = KnownMonitorType.NETWORK.getKey();
		final String enclosure = KnownMonitorType.ENCLOSURE.getKey();
		final TelemetryManager telemetryManager = newAuthenticationTelemetryManager(null);
		// A last resort for the ports and the enclosure, which supersedes the generic ports
		final Connector genericSwitch = newAuthenticationConnector("genericSwitch", "/switch");
		genericSwitch.getConnectorIdentity().getDetection().setOnLastResort(Set.of(network, enclosure));
		genericSwitch.getConnectorIdentity().getDetection().setSupersedes(Set.of("genericPorts"));
		genericSwitch.setMonitors(discovers(network));
		final Connector genericPorts = newAuthenticationConnector("genericPorts", "/ports");
		genericPorts.setMonitors(discovers(network));
		final Connector device = newAuthenticationConnector("device", "/device");
		device.setMonitors(discovers(enclosure));
		telemetryManager.getConnectorStore()
			.setStore(Map.of("genericSwitch", genericSwitch, "genericPorts", genericPorts, "device", device));
		final CriterionTestResult noAnswer = CriterionTestResult.builder().success(false).build();
		final Map<String, CriterionTestResult> results = new HashMap<>(
			Map.of("/switch", noAnswer, "/ports", accepted(), "/device", noAnswer)
		);
		final IProtocolExtension extension = newVerdictExtension(results);
		final String portsMonitorId = String.format(
			CONNECTOR_ID_FORMAT,
			KnownMonitorType.CONNECTOR.getKey(),
			"genericPorts"
		);

		// The generic ports are detected and discover a port
		runDetection(telemetryManager, extension);
		assertNotNull(telemetryManager.findMonitorByTypeAndId(KnownMonitorType.CONNECTOR.getKey(), portsMonitorId));
		final Monitor port = Monitor.builder().type(network).build();
		port.addAttribute(MONITOR_ATTRIBUTE_CONNECTOR_ID, "genericPorts");
		telemetryManager.addNewMonitor(port, network, "genericPorts_network_1");

		// The generic ports fail; the generic switch matches but the device replaces it (it reports the enclosure)
		results.put("/ports", noAnswer);
		results.put("/switch", CriterionTestResult.builder().success(true).build());
		results.put("/device", CriterionTestResult.builder().success(true).build());
		runDetection(telemetryManager, extension);
		assertNull(
			telemetryManager.findMonitorByTypeAndId(
				KnownMonitorType.CONNECTOR.getKey(),
				String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), "genericSwitch")
			)
		);
		assertNotNull(telemetryManager.findMonitorByTypeAndId(KnownMonitorType.CONNECTOR.getKey(), portsMonitorId));
		assertEquals(1, telemetryManager.findMonitorsByType(network).size());
	}

	/**
	 * A discovery job, with a mapping, for the given monitor type.
	 */
	private static Map<String, MonitorJob> discovers(final String monitorType) {
		return Map.of(
			monitorType,
			StandardMonitorJob.standardBuilder()
				.discovery(Discovery.builder().mapping(Mapping.builder().build()).build())
				.build()
		);
	}

	/**
	 * A connector of the host that uses HTTP, forced or detected by an earlier detection, has its own verdict or tells
	 * nothing about the credentials: no host-level 0, also after a password rotation.
	 */
	@Test
	void testHttpCredentialsRefusedClearedByAConnectorThatUsesHttp() {
		// Forced "web", refused, and automatic "api", refused
		final TelemetryManager forcedHost = newAuthenticationTelemetryManager(Set.of("+web", "api"));
		final IProtocolExtension forcedExtension = newVerdictExtension(Map.of("/web", refused(), "/api", refused()));
		runDetection(forcedHost, forcedExtension);
		verify(forcedExtension, times(2)).processCriterion(any(), anyString(), any(), anyBoolean());
		assertEquals(0.0, authenticationVerdict(forcedHost, "web"));
		assertFalse(forcedHost.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));

		// "api" accepted, then its password rotates: automatic detection drops it, its monitor stays
		final Map<String, CriterionTestResult> results = new HashMap<>(Map.of("/web", refused(), "/api", accepted()));
		final TelemetryManager rotatedHost = newAuthenticationTelemetryManager(null);
		final IProtocolExtension rotatedExtension = newVerdictExtension(results);
		runDetection(rotatedHost, rotatedExtension);
		assertFalse(rotatedHost.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));
		results.put("/api", refused());
		runDetection(rotatedHost, rotatedExtension);
		assertFalse(rotatedHost.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));
		// "api" keeps a verdict, the one of this detection: HTTP is not observed in the same cycle
		assertEquals(0.0, authenticationVerdict(rotatedHost, "api"));
		when(rotatedExtension.getIdentifier(any(TelemetryManager.class))).thenReturn("http");
		when(rotatedExtension.checkConnectivity(any(TelemetryManager.class))).thenReturn(Optional.of(true));
		when(rotatedExtension.checkProtocol(any(TelemetryManager.class))).thenReturn(Optional.empty());
		rotatedHost.setStrategyTime(new Date().getTime());
		new ProtocolHealthCheckStrategy(
			rotatedHost,
			rotatedHost.getStrategyTime(),
			new ClientsExecutor(rotatedHost),
			ExtensionManager.builder().withProtocolExtensions(List.of(rotatedExtension)).build()
		).run();
		assertEquals(
			0.0,
			rotatedHost.getEndpointHostMonitor().getMetric(HOST_OBSERVED_METRIC_NAME, NumberMetric.class).getValue()
		);

		// The same rotation, the connector named in another case
		final Map<String, CriterionTestResult> upperCaseResults = new HashMap<>(Map.of("/api", accepted()));
		final TelemetryManager upperCaseHost = newAuthenticationTelemetryManager(Set.of("API"));
		// As the connector store of the agent: case-insensitive
		final Map<String, Connector> caseInsensitiveStore = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		caseInsensitiveStore.putAll(upperCaseHost.getConnectorStore().getStore());
		upperCaseHost.getConnectorStore().setStore(caseInsensitiveStore);
		final IProtocolExtension upperCaseExtension = newVerdictExtension(upperCaseResults);
		runDetection(upperCaseHost, upperCaseExtension);
		assertEquals(1.0, authenticationVerdict(upperCaseHost, "api"));
		upperCaseResults.put("/api", refused());
		runDetection(upperCaseHost, upperCaseExtension);
		assertEquals(0.0, authenticationVerdict(upperCaseHost, "api"));

		// Forced "web" uses HTTP in its health checks only, which verify the credentials
		final TelemetryManager healthCheckHost = newAuthenticationTelemetryManager(Set.of("+web", "api"));
		final Connector web = newAuthenticationConnector("web", "/web");
		web.getConnectorIdentity().getDetection().setCriteria(List.of());
		web.setSourceTypes(new HashSet<>());
		web.getConnectorIdentity()
			.setHealthChecks(List.of(HttpCriterion.builder().type("http").url("/health").authenticationCheck(true).build()));
		healthCheckHost.getConnectorStore().setStore(Map.of("web", web, "api", newAuthenticationConnector("api", "/api")));
		final CriterionTestResult answered = CriterionTestResult.builder().success(true).build();
		runDetection(healthCheckHost, newVerdictExtension(Map.of("/web", answered, "/api", refused())));
		assertFalse(healthCheckHost.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));

		// Forced "plain" uses HTTP, in a criterion only, without verifying the credentials
		final TelemetryManager forcedPlainHost = newAuthenticationTelemetryManager(Set.of("+plain", "api"));
		final Connector plain = newAuthenticationConnector("plain", "/plain");
		plain.getConnectorIdentity()
			.getDetection()
			.setCriteria(List.of(HttpCriterion.builder().type("http").url("/plain").build()));
		plain.setSourceTypes(new HashSet<>());
		forcedPlainHost.getConnectorStore()
			.setStore(Map.of("plain", plain, "api", newAuthenticationConnector("api", "/api")));
		runDetection(forcedPlainHost, newVerdictExtension(Map.of("/plain", answered, "/api", refused())));
		assertNull(authenticationVerdict(forcedPlainHost, "plain"));
		assertFalse(forcedPlainHost.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));

		// Forced "plain" cut short by the timeout of the threads pool: no result, no connector monitor yet
		final TelemetryManager cutShortHost = newAuthenticationTelemetryManager(Set.of("+plain", "api"));
		cutShortHost.getConnectorStore().setStore(Map.of("plain", plain, "api", newAuthenticationConnector("api", "/api")));
		try (
			MockedConstruction<ConnectorSelection> _ = mockConstruction(
				ConnectorSelection.class,
				(mock, _) -> when(mock.run()).thenReturn(List.of())
			)
		) {
			runDetection(cutShortHost, newVerdictExtension(Map.of("/plain", answered, "/api", refused())));
		}
		assertNull(
			cutShortHost.findMonitorByTypeAndId(
				KnownMonitorType.CONNECTOR.getKey(),
				String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), "plain")
			)
		);
		assertFalse(cutShortHost.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));
	}

	/**
	 * A detection cut short by the timeout of the threads pool: a candidate without a result keeps its verdict, the
	 * refusals of the candidates that finished do not set the host-level 0, and only an acceptance or a connector that
	 * uses HTTP clears it.
	 */
	@Test
	void testHttpCredentialsWithAnIncompleteDetection() {
		// "api" detected, then it does not finish: its verdict stays
		final TelemetryManager apiHost = newAuthenticationTelemetryManager(null);
		final IProtocolExtension apiExtension = newVerdictExtension(Map.of("/web", refused(), "/api", accepted()));
		runDetection(apiHost, apiExtension);
		assertEquals(1.0, authenticationVerdict(apiHost, "api"));
		runIncompleteDetection(apiHost, apiExtension, List.of(candidateResult(apiHost, "web", refused())));
		assertEquals(1.0, authenticationVerdict(apiHost, "api"));
		// Refused by an earlier detection: "api" uses HTTP, an incomplete detection clears it
		apiHost.getHostProperties().setCredentialsRefusedProtocols(Set.of(HTTP));
		runIncompleteDetection(apiHost, apiExtension, List.of());
		assertFalse(apiHost.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));

		// No refusal yet: the refusal of an incomplete detection does not set the host-level 0
		final TelemetryManager telemetryManager = newAuthenticationTelemetryManager(null);
		final IProtocolExtension extension = newVerdictExtension(Map.of("/web", notFound(), "/api", notFound()));
		runDetection(telemetryManager, extension);
		assertFalse(telemetryManager.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));
		runIncompleteDetection(telemetryManager, extension, List.of(candidateResult(telemetryManager, "web", refused())));
		assertFalse(telemetryManager.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));

		// Refused by the last complete detection: an incomplete one without a refusal keeps it
		telemetryManager.getHostProperties().setCredentialsRefusedProtocols(Set.of(HTTP));
		runIncompleteDetection(telemetryManager, extension, List.of());
		assertTrue(telemetryManager.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));

		// An acceptance clears it (the result as the criteria of the connector give it, with the protocol of the
		// criterion), but not the one of a command run on the collector
		final CriterionTestResult acceptedButFailed = CriterionTestResult.builder()
			.success(false)
			.authentication(true)
			.authenticationProtocol("oscommand")
			.build();
		runIncompleteDetection(
			telemetryManager,
			extension,
			List.of(candidateResult(telemetryManager, "api", acceptedButFailed))
		);
		assertTrue(telemetryManager.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));
		acceptedButFailed.setAuthenticationProtocol("http");
		runIncompleteDetection(
			telemetryManager,
			extension,
			List.of(candidateResult(telemetryManager, "api", acceptedButFailed))
		);
		assertFalse(telemetryManager.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));
	}

	/**
	 * Automatic detection is complete when every candidate has its result.
	 */
	@Test
	void testAutomaticDetectionComplete() {
		final TelemetryManager telemetryManager = newAuthenticationTelemetryManager(null);
		final AutomaticDetection automaticDetection = new AutomaticDetection(
			telemetryManager,
			new ClientsExecutor(telemetryManager),
			Set.of("web", "api"),
			ExtensionManager.builder()
				.withProtocolExtensions(List.of(newVerdictExtension(Map.of("/web", refused(), "/api", accepted()))))
				.build()
		);
		automaticDetection.run();
		assertTrue(automaticDetection.isComplete());

		// A candidate that fails in the threads pool has no result
		final TelemetryManager failureHost = newAuthenticationTelemetryManager(null);
		failureHost.getHostConfiguration().setSequential(false);
		final IProtocolExtension failingExtension = newAuthenticationExtension();
		doAnswer(invocation -> {
			if ("/web".equals(invocation.<HttpCriterion>getArgument(0).getUrl())) {
				throw new IllegalStateException("A failed criterion");
			}
			return accepted();
		}).when(failingExtension).processCriterion(any(), anyString(), any(), anyBoolean());
		final AutomaticDetection partialDetection = new AutomaticDetection(
			failureHost,
			new ClientsExecutor(failureHost),
			Set.of("web", "api"),
			ExtensionManager.builder().withProtocolExtensions(List.of(failingExtension)).build()
		);
		partialDetection.run();
		assertEquals(1, partialDetection.getCandidateResults().size());
		assertFalse(partialDetection.isComplete());

		// Interrupted, the threads pool runs no candidate
		telemetryManager.getHostConfiguration().setSequential(false);
		Thread.currentThread().interrupt();
		try {
			automaticDetection.run();
		} finally {
			Thread.interrupted();
		}
		assertFalse(automaticDetection.isComplete());
	}

	/**
	 * Runs a detection where automatic detection, cut short, gives the given candidate results only.
	 */
	private static void runIncompleteDetection(
		final TelemetryManager telemetryManager,
		final IProtocolExtension extension,
		final List<ConnectorTestResult> candidateResults
	) {
		try (MockedConstruction<AutomaticDetection> _ = mockConstruction(AutomaticDetection.class, (mock, _) -> {
			when(mock.run()).thenReturn(List.of());
			when(mock.getCandidateResults()).thenReturn(candidateResults);
			when(mock.isComplete()).thenReturn(false);
		})) {
			runDetection(telemetryManager, extension);
		}
	}

	private static ConnectorTestResult candidateResult(
		final TelemetryManager telemetryManager,
		final String connectorId,
		final CriterionTestResult criterionTestResult
	) {
		return ConnectorTestResult.builder()
			.connector(telemetryManager.getConnectorStore().getStore().get(connectorId))
			.criterionTestResults(List.of(criterionTestResult))
			.build();
	}

	private static CriterionTestResult refused() {
		return CriterionTestResult.builder()
			.success(false)
			.authentication(false)
			.authenticationProtocol(HTTP)
			.credentialsRefused(true)
			.build();
	}

	private static CriterionTestResult notFound() {
		return CriterionTestResult.builder().success(false).authentication(false).authenticationProtocol(HTTP).build();
	}

	private static CriterionTestResult accepted() {
		return CriterionTestResult.builder().success(true).authentication(true).authenticationProtocol(HTTP).build();
	}

	/**
	 * A command run on the collector that sends the credentials (EMCuemcli) gives the verdict of the oscommand protocol:
	 * its acceptance proves nothing about the HTTP credentials that another candidate had refused.
	 */
	@Test
	void testLocalCommandVerdictLeavesTheHttpRefusal() {
		final TelemetryManager telemetryManager = newAuthenticationTelemetryManager(null);
		// The utility runs on the collector to reach another host: it is not tested on localhost.
		// The mock is an emulation (resolvesHostname is false): the command goes through the mocked extension
		final IConfiguration remote = mock(IConfiguration.class);
		when(remote.getHostname()).thenReturn("192.0.2.1");
		telemetryManager.getHostConfiguration()
			.setConfigurations(Map.of(TestConfiguration.class, remote, IConfiguration.class, remote));
		final Connector uemcli = newAuthenticationConnector(
			"uemcli",
			List.of(
				CommandLineCriterion.builder()
					.type("commandLine")
					.commandLine("uemcli -u ${USERNAME} -p ${PASSWORD} /sys/general show")
					.expectedResult("Model")
					.executeLocally(true)
					.authenticationCheck(true)
					.build()
			)
		);
		uemcli.setSourceTypes(new HashSet<>(Set.of(CommandLineSource.class)));
		telemetryManager.getConnectorStore()
			.setStore(Map.of("web", newAuthenticationConnector("web", "/web"), "uemcli", uemcli));
		// The OS command extension names its verdict after its own protocol
		final IProtocolExtension osCommandExtension = mock(
			IProtocolExtension.class,
			withSettings().extraInterfaces(ICommandTransportExtension.class)
		);
		when(osCommandExtension.isValidConfiguration(any())).thenReturn(true);
		when(osCommandExtension.getIdentifier(any(TelemetryManager.class))).thenReturn("oscommand");
		when(osCommandExtension.getSupportedSources()).thenReturn(Set.of(CommandLineSource.class));
		when(osCommandExtension.getSupportedCriteria()).thenReturn(Set.of(CommandLineCriterion.class));
		when(osCommandExtension.getConfigurationToSourceMapping()).thenReturn(
			Map.of(IConfiguration.class, Set.of(CommandLineSource.class))
		);
		CommandTransportMock.answer(osCommandExtension, _ -> "Model = Unity 300");

		new DetectionStrategy(
			telemetryManager,
			new Date().getTime(),
			new ClientsExecutor(telemetryManager),
			ExtensionManager.builder()
				.withProtocolExtensions(List.of(newVerdictExtension(Map.of("/web", refused())), osCommandExtension))
				.build()
		).run();

		assertEquals(
			1.0,
			telemetryManager.getEndpointHostMonitor()
				.getMetric(
					"metricshub.host.up{protocol=\"oscommand\", check=\"authentication\", connector_id=\"uemcli\"}",
					NumberMetric.class
				)
				.getValue()
		);
		assertNull(authenticationVerdict(telemetryManager, "uemcli"));
		assertTrue(telemetryManager.getHostProperties().getCredentialsRefusedProtocols().contains(HTTP));
	}

	/**
	 * The engine names no protocol: the refusal of an extension that it does not know is the host-level 0 of the
	 * protocol that this extension names, and a connector that uses this protocol clears it.
	 */
	@Test
	void testCredentialsRefusedOfAnyProtocol() {
		final TelemetryManager telemetryManager = newAuthenticationTelemetryManager(null);
		final CriterionTestResult wbemRefused = CriterionTestResult.builder()
			.success(false)
			.authentication(false)
			.authenticationProtocol("wbem")
			.credentialsRefused(true)
			.build();
		final IProtocolExtension extension = newVerdictExtension(Map.of("/web", wbemRefused, "/api", notFound()));
		when(extension.getIdentifier(any(TelemetryManager.class))).thenReturn("wbem");

		runDetection(telemetryManager, extension);
		assertEquals(Set.of("wbem"), telemetryManager.getHostProperties().getCredentialsRefusedProtocols());

		// "api" detected: a connector uses the protocol of the extension, which tells by its own verdict
		runDetection(telemetryManager, newVerdictExtension(Map.of("/web", wbemRefused, "/api", accepted())));
		// Its HTTP extension does not process the protocol of the refusal
		assertEquals(Set.of("wbem"), telemetryManager.getHostProperties().getCredentialsRefusedProtocols());
		final IProtocolExtension detectedExtension = newVerdictExtension(Map.of("/web", wbemRefused, "/api", notFound()));
		when(detectedExtension.getIdentifier(any(TelemetryManager.class))).thenReturn("wbem");
		runDetection(telemetryManager, detectedExtension);
		assertEquals(Set.of(), telemetryManager.getHostProperties().getCredentialsRefusedProtocols());
	}

	/**
	 * @param resultsByUrl The result of the criterion of each connector, by its URL, read at each call
	 * @return an extension that gives these results
	 */
	private static IProtocolExtension newVerdictExtension(final Map<String, CriterionTestResult> resultsByUrl) {
		final IProtocolExtension extension = newAuthenticationExtension();
		doAnswer(invocation -> resultsByUrl.get(invocation.<HttpCriterion>getArgument(0).getUrl())).when(extension)
			.processCriterion(any(), anyString(), any(), anyBoolean());
		return extension;
	}

	@Test
	void testCreateConfiguredConnectorMonitor() {
		final Connector connector = new Connector();
		final ConnectorIdentity identity = new ConnectorIdentity();
		identity.setDisplayName(METRICS_HUB_CONFIGURED_CONNECTOR_NAME);
		connector.setConnectorIdentity(identity);
		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(Map.of(METRICS_HUB_CONFIGURED_CONNECTOR_ID, connector));
		// Initiate telemetryManager with host configuration
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(HOST_ID)
					.hostType(DeviceKind.LINUX)
					.hostname(LOCALHOST)
					.configuredConnectorId(METRICS_HUB_CONFIGURED_CONNECTOR_ID)
					.configurations(Map.of(TestConfiguration.class, TestConfiguration.builder().build()))
					.build()
			)
			.connectorStore(connectorStore)
			.build();

		// Create detectionStrategy with the previously created telemetryManager
		new DetectionStrategy(
			telemetryManager,
			new Date().getTime(),
			new ClientsExecutor(telemetryManager),
			ExtensionManager.empty()
		).run();

		final Monitor configuredConnectorMonitor = telemetryManager.findMonitorByTypeAndId(
			KnownMonitorType.CONNECTOR.getKey(),
			"connector_" + METRICS_HUB_CONFIGURED_CONNECTOR_ID
		);

		assertNotNull(configuredConnectorMonitor);
		assertEquals(METRICS_HUB_CONFIGURED_CONNECTOR_ID, configuredConnectorMonitor.getAttribute(MONITOR_ATTRIBUTE_ID));
		assertEquals(
			METRICS_HUB_CONFIGURED_CONNECTOR_NAME,
			configuredConnectorMonitor.getAttribute(MONITOR_ATTRIBUTE_NAME)
		);
		assertEquals(LOCALHOST, configuredConnectorMonitor.getAttribute(MONITOR_ATTRIBUTE_PARENT_ID));
		assertTrue(
			telemetryManager.getHostProperties().getConnectorNamespace(METRICS_HUB_CONFIGURED_CONNECTOR_ID).isStatusOk()
		);
		assertEquals(
			MetricsHubConstants.STATE_SET_METRIC_OK,
			configuredConnectorMonitor.getMetric(CONNECTOR_STATUS_METRIC_KEY, StateSetMetric.class).getValue()
		);
	}

	/**
	 * Creates and parameterizes a DetectionStrategy instance
	 * @return a ready-to-use Detection Strategy
	 */
	DetectionStrategy getDetectionStrategy() {
		// Create a host monitor
		Monitor hostMonitor = Monitor.builder().type(HOST.getKey()).isEndpoint(true).build();

		Map<String, Map<String, Monitor>> monitors = new HashMap<>(Map.of(HOST.getKey(), Map.of(HOSTNAME, hostMonitor)));

		// Create a connector with connector identity and a detection
		Connector connector = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().detection(new Detection()).build())
			.build();

		ConnectorStore store = new ConnectorStore();
		store.setStore(Map.of("connector", connector));

		// Create a telemetry manager without configuration
		TelemetryManager telemetryManager = TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(HostConfiguration.builder().hostId(HOSTNAME).hostname(HOSTNAME).build())
			.connectorStore(store)
			.build();

		return new DetectionStrategy(
			telemetryManager,
			CURRENT_TIME_MILLIS,
			new ClientsExecutor(),
			ExtensionManager.empty()
		);
	}

	@Test
	void testVerifySsh() throws IOException {
		// Call getDetectionStrategy to retrieve a ready-to-use detection strategy
		DetectionStrategy detectionStrategy = getDetectionStrategy();
		TelemetryManager telemetryManager = detectionStrategy.getTelemetryManager();
		Connector connector = telemetryManager.getConnectorStore().getStore().get("connector");

		// verify SSH protocol using
		detectionStrategy.verifySsh(connector);

		// verify Ssh without Source Type and CommandLineCriteria
		assertFalse(telemetryManager.getHostProperties().isMustCheckSshStatus());
		assertFalse(telemetryManager.getHostProperties().isOsCommandExecutesLocally());
		assertFalse(telemetryManager.getHostProperties().isOsCommandExecutesRemotely());

		// verify Ssh with CommandLineSource and CommandLineCriterion that executes locally
		connector.setSourceTypes(Set.of(CommandLineSource.class));
		CommandLineCriterion localCriterion = CommandLineCriterion.builder()
			.executeLocally(true)
			.commandLine("command")
			.build();
		connector.getConnectorIdentity().getDetection().setCriteria(List.of(localCriterion));

		detectionStrategy.verifySsh(connector);

		assertTrue(telemetryManager.getHostProperties().isMustCheckSshStatus());
		assertTrue(telemetryManager.getHostProperties().isOsCommandExecutesLocally());
		assertFalse(telemetryManager.getHostProperties().isOsCommandExecutesRemotely());

		// verify Ssh with CommandLineSource and CommandLineCriterion that executes remotely
		CommandLineCriterion remoteCriterion = CommandLineCriterion.builder().commandLine("command").build();
		connector.getConnectorIdentity().getDetection().setCriteria(List.of(remoteCriterion));

		detectionStrategy.verifySsh(connector);

		assertTrue(telemetryManager.getHostProperties().isMustCheckSshStatus());
		assertTrue(telemetryManager.getHostProperties().isOsCommandExecutesLocally());
		assertTrue(telemetryManager.getHostProperties().isOsCommandExecutesRemotely());

		// verify Ssh with CommandLineSource and CommandLineCriteria that executes locally and remotely
		connector.getConnectorIdentity().getDetection().setCriteria(List.of(localCriterion, remoteCriterion));

		detectionStrategy.verifySsh(connector);

		assertTrue(telemetryManager.getHostProperties().isMustCheckSshStatus());
		assertTrue(telemetryManager.getHostProperties().isOsCommandExecutesLocally());
		assertTrue(telemetryManager.getHostProperties().isOsCommandExecutesRemotely());
	}

	@Test
	void testVerifySshWithLocalHealthCheckCriterion() {
		// Call getDetectionStrategy to retrieve a ready-to-use detection strategy
		DetectionStrategy detectionStrategy = getDetectionStrategy();
		TelemetryManager telemetryManager = detectionStrategy.getTelemetryManager();
		Connector connector = telemetryManager.getConnectorStore().getStore().get("connector");

		connector.setSourceTypes(Set.of(CommandLineSource.class));
		CommandLineCriterion localHealthCheckCriterion = CommandLineCriterion.builder()
			.executeLocally(true)
			.commandLine("command")
			.build();
		connector.getConnectorIdentity().setHealthChecks(List.of(localHealthCheckCriterion));

		detectionStrategy.verifySsh(connector);

		assertTrue(telemetryManager.getHostProperties().isMustCheckSshStatus());
		assertTrue(telemetryManager.getHostProperties().isOsCommandExecutesLocally());
		assertFalse(telemetryManager.getHostProperties().isOsCommandExecutesRemotely());
	}

	@Test
	void testVerifySshWithRemoteHealthCheckCriterion() {
		// Call getDetectionStrategy to retrieve a ready-to-use detection strategy
		DetectionStrategy detectionStrategy = getDetectionStrategy();
		TelemetryManager telemetryManager = detectionStrategy.getTelemetryManager();
		Connector connector = telemetryManager.getConnectorStore().getStore().get("connector");

		connector.setSourceTypes(Set.of(CommandLineSource.class));
		CommandLineCriterion remoteHealthCheckCriterion = CommandLineCriterion.builder().commandLine("command").build();
		connector.getConnectorIdentity().setHealthChecks(List.of(remoteHealthCheckCriterion));

		detectionStrategy.verifySsh(connector);

		assertTrue(telemetryManager.getHostProperties().isMustCheckSshStatus());
		assertFalse(telemetryManager.getHostProperties().isOsCommandExecutesLocally());
		assertTrue(telemetryManager.getHostProperties().isOsCommandExecutesRemotely());
	}

	@Test
	void testVerifySshCriteria() {
		// Call getDetectionStrategy to retrieve a ready-to-use detection strategy
		DetectionStrategy detectionStrategy = getDetectionStrategy();
		TelemetryManager telemetryManager = detectionStrategy.getTelemetryManager();
		Connector connector = telemetryManager.getConnectorStore().getStore().get("connector");

		// Verify that verifySshCriteria correctly handles a CommandLineCriterion configured to execute only locally
		CommandLineCriterion localCriterion = CommandLineCriterion.builder()
			.executeLocally(true)
			.commandLine("command")
			.build();
		connector.getConnectorIdentity().getDetection().setCriteria(List.of(localCriterion));

		detectionStrategy.verifySshCriteria(connector.getConnectorIdentity().getDetection().getCriteria());

		assertTrue(telemetryManager.getHostProperties().isOsCommandExecutesLocally());
		assertFalse(telemetryManager.getHostProperties().isOsCommandExecutesRemotely());

		// Verify that verifySshCriteria correctly handles a CommandLineCriterion configured to execute only remotely
		CommandLineCriterion remoteCriterion = CommandLineCriterion.builder().commandLine("command").build();
		connector.getConnectorIdentity().getDetection().setCriteria(List.of(remoteCriterion));

		detectionStrategy.verifySshCriteria(connector.getConnectorIdentity().getDetection().getCriteria());

		assertFalse(telemetryManager.getHostProperties().isOsCommandExecutesLocally());
		assertTrue(telemetryManager.getHostProperties().isOsCommandExecutesRemotely());

		// Verify that verifySshCriteria correctly handles CommandLineCriteria that executes locally and remotely
		connector.getConnectorIdentity().getDetection().setCriteria(List.of(localCriterion, remoteCriterion));

		detectionStrategy.verifySshCriteria(connector.getConnectorIdentity().getDetection().getCriteria());

		assertTrue(telemetryManager.getHostProperties().isOsCommandExecutesLocally());
		assertTrue(telemetryManager.getHostProperties().isOsCommandExecutesRemotely());

		// Verify that verifySshCriteria correctly return false when there are no CommandLineCriteria
		connector.getConnectorIdentity().getDetection().setCriteria(Collections.emptyList());

		detectionStrategy.verifySshCriteria(connector.getConnectorIdentity().getDetection().getCriteria());

		assertFalse(telemetryManager.getHostProperties().isOsCommandExecutesLocally());
		assertFalse(telemetryManager.getHostProperties().isOsCommandExecutesRemotely());
	}

	@Test
	void testVerifySource() {
		// Call getDetectionStrategy to retrieve a ready-to-use detection strategy
		DetectionStrategy detectionStrategy = getDetectionStrategy();
		TelemetryManager telemetryManager = detectionStrategy.getTelemetryManager();
		Connector connector = telemetryManager.getConnectorStore().getStore().get("connector");

		// check that "IsMustCheckSshStatus" is false when there are no CommandLineSources
		detectionStrategy.verifySshSources(connector.getSourceTypes());
		assertFalse(telemetryManager.getHostProperties().isMustCheckSshStatus());

		// check that "IsMustCheckSshStatus" is true when there are CommandLineSources
		connector.setSourceTypes(Set.of(CommandLineSource.class));
		detectionStrategy.verifySshSources(connector.getSourceTypes());
		assertTrue(telemetryManager.getHostProperties().isMustCheckSshStatus());
	}

	@Test
	void testVerifySshAccumulatesDirectionsAcrossConnectors() {
		DetectionStrategy detectionStrategy = getDetectionStrategy();
		TelemetryManager telemetryManager = detectionStrategy.getTelemetryManager();

		// First connector requires local command execution
		CommandLineCriterion localCriterion = CommandLineCriterion.builder()
			.executeLocally(true)
			.commandLine("localCommand")
			.build();

		Detection localDetection = new Detection();
		localDetection.setCriteria(List.of(localCriterion));

		Connector localConnector = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().detection(localDetection).build())
			.sourceTypes(Set.of(CommandLineSource.class))
			.build();

		// Second connector has no detection but requires a remote health check
		CommandLineCriterion remoteHealthCheck = CommandLineCriterion.builder().commandLine("remoteCommand").build();

		Connector remoteConnector = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().detection(null).healthChecks(List.of(remoteHealthCheck)).build())
			.build();

		// Process the first connector
		detectionStrategy.verifySsh(localConnector);

		assertTrue(telemetryManager.getHostProperties().isOsCommandExecutesLocally());
		assertFalse(telemetryManager.getHostProperties().isOsCommandExecutesRemotely());

		// Process the second connector
		detectionStrategy.verifySsh(remoteConnector);

		// The local requirement from the first connector must be preserved,
		// while the remote requirement from the second connector must be added.
		assertTrue(telemetryManager.getHostProperties().isOsCommandExecutesLocally());
		assertTrue(telemetryManager.getHostProperties().isOsCommandExecutesRemotely());
	}

	@Test
	void testHostMonitorCreatedWhenDetectionFails() {
		// The connector tests fail, as when the detection times out
		final ConnectorStore connectorStore = mock(ConnectorStore.class);
		when(connectorStore.getStore()).thenThrow(new IllegalStateException("Detection interrupted"));
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(HOST_ID)
					.hostType(DeviceKind.WINDOWS)
					.hostname(HOSTNAME)
					.configurations(Map.of(TestConfiguration.class, TestConfiguration.builder().build()))
					.build()
			)
			.connectorStore(connectorStore)
			.build();
		final ClientsExecutor clientsExecutor = new ClientsExecutor(telemetryManager);
		final long strategyTime = new Date().getTime();

		telemetryManager.run(
			new DetectionStrategy(telemetryManager, strategyTime, clientsExecutor, ExtensionManager.empty()),
			new ProtocolHealthCheckStrategy(telemetryManager, strategyTime, clientsExecutor, ExtensionManager.empty())
		);

		// The host monitor exists, and the protocol health check collected its metric on it
		final Monitor hostMonitor = telemetryManager.getEndpointHostMonitor();
		assertNotNull(hostMonitor);
		assertEquals(0.0, hostMonitor.getMetric(HOST_OBSERVED_METRIC_NAME, NumberMetric.class).getValue());
	}

	/**
	 * A protocol extension, valid for any configuration, that tells the given host types.
	 */
	private static IProtocolExtension hostTypeExtension(final Set<DeviceKind> answer) {
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		when(extension.isValidConfiguration(any())).thenReturn(true);
		when(extension.detectHostTypes(any())).thenReturn(answer);
		return extension;
	}

	private static HostConfiguration remoteHost(final DeviceKind hostType, final Set<DeviceKind> detectedHostTypes) {
		return HostConfiguration.builder()
			.hostId(HOST_ID)
			.hostname(HOSTNAME)
			.hostType(hostType)
			.detectedHostTypes(detectedHostTypes)
			.configurations(Map.of(TestConfiguration.class, TestConfiguration.builder().build()))
			.build();
	}

	private static DetectionStrategy detectionStrategy(
		final HostConfiguration hostConfiguration,
		final ExtensionManager extensionManager
	) {
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(hostConfiguration)
			.connectorStore(new ConnectorStore())
			.build();
		return new DetectionStrategy(
			telemetryManager,
			new Date().getTime(),
			new ClientsExecutor(telemetryManager),
			extensionManager
		);
	}

	private static ExtensionManager extensionManager(final IProtocolExtension extension) {
		return ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build();
	}

	@Test
	void testDetectHostTypesLeavesADeclaredTypeAlone() {
		final IProtocolExtension extension = hostTypeExtension(Set.of(DeviceKind.WINDOWS));
		final HostConfiguration hostConfiguration = remoteHost(DeviceKind.LINUX, null);

		detectionStrategy(hostConfiguration, extensionManager(extension)).detectHostTypes();

		assertNull(hostConfiguration.getDetectedHostTypes());
		verify(extension, never()).detectHostTypes(any());
	}

	@Test
	void testDetectHostTypesStoresTheDetection() {
		final HostConfiguration hostConfiguration = remoteHost(null, null);

		detectionStrategy(hostConfiguration, extensionManager(hostTypeExtension(Set.of(DeviceKind.AIX)))).detectHostTypes();

		assertEquals(Set.of(DeviceKind.AIX), hostConfiguration.getDetectedHostTypes());
	}

	@Test
	void testDetectHostTypesKeepsAPreviousDetection() {
		final IProtocolExtension extension = hostTypeExtension(Set.of(DeviceKind.AIX));
		final HostConfiguration hostConfiguration = remoteHost(null, Set.of(DeviceKind.LINUX, DeviceKind.STORAGE));

		detectionStrategy(hostConfiguration, extensionManager(extension)).detectHostTypes();

		assertEquals(Set.of(DeviceKind.LINUX, DeviceKind.STORAGE), hostConfiguration.getDetectedHostTypes());
		verify(extension, never()).detectHostTypes(any());
	}

	@Test
	void testDetectHostTypesStoresNothingWhenNoProtocolTells() {
		final HostConfiguration hostConfiguration = remoteHost(null, null);

		detectionStrategy(hostConfiguration, extensionManager(hostTypeExtension(Set.of()))).detectHostTypes();

		// Probed again at the next discovery
		assertNull(hostConfiguration.getDetectedHostTypes());
	}

	private static ConnectorTestResult connectorTestResult(final boolean success, final DeviceKind... appliesTo) {
		return ConnectorTestResult.builder()
			.connector(
				Connector.builder()
					.connectorIdentity(
						ConnectorIdentity.builder().detection(Detection.builder().appliesTo(Set.of(appliesTo)).build()).build()
					)
					.build()
			)
			.criterionTestResults(List.of(CriterionTestResult.builder().success(success).build()))
			.build();
	}

	@Test
	void testNarrowHostTypesKeepsTheTypeEveryMatchedConnectorAppliesTo() {
		final HostConfiguration hostConfiguration = remoteHost(null, LINUX_OR_DEVICE);

		detectionStrategy(hostConfiguration, ExtensionManager.empty()).narrowHostTypes(
			List.of(
				connectorTestResult(true, DeviceKind.LINUX, DeviceKind.WINDOWS),
				connectorTestResult(true, DeviceKind.LINUX),
				// A connector that failed tells nothing
				connectorTestResult(false, DeviceKind.STORAGE)
			)
		);

		// The management card the probes allow stays: its connectors may have failed this time
		assertEquals(Set.of(DeviceKind.LINUX, DeviceKind.OOB), hostConfiguration.getDetectedHostTypes());
		assertEquals(DeviceKind.LINUX, hostConfiguration.getEffectiveHostType());
	}

	@Test
	void testNarrowHostTypesWithoutManagementCard() {
		// The probes exclude a management card (an SSH host that says it runs AIX, for example)
		final HostConfiguration hostConfiguration = remoteHost(null, Set.of(DeviceKind.AIX, DeviceKind.LINUX));

		detectionStrategy(hostConfiguration, ExtensionManager.empty()).narrowHostTypes(
			List.of(connectorTestResult(true, DeviceKind.LINUX))
		);

		assertEquals(Set.of(DeviceKind.LINUX), hostConfiguration.getDetectedHostTypes());
	}

	@Test
	void testNarrowHostTypesKeepsTheCandidatesWhenTheConnectorsDisagree() {
		final HostConfiguration hostConfiguration = remoteHost(null, LINUX_OR_DEVICE);
		final DetectionStrategy detectionStrategy = detectionStrategy(hostConfiguration, ExtensionManager.empty());

		detectionStrategy.narrowHostTypes(
			List.of(connectorTestResult(true, DeviceKind.LINUX), connectorTestResult(true, DeviceKind.STORAGE))
		);
		assertEquals(LINUX_OR_DEVICE, hostConfiguration.getDetectedHostTypes());

		// A connector that applies to two of the candidates does not choose
		detectionStrategy.narrowHostTypes(List.of(connectorTestResult(true, DeviceKind.LINUX, DeviceKind.STORAGE)));
		assertEquals(LINUX_OR_DEVICE, hostConfiguration.getDetectedHostTypes());
	}

	@Test
	void testNarrowHostTypesKeepsTheManagementCardBesideTheSystem() {
		final HostConfiguration hostConfiguration = remoteHost(null, LINUX_OR_DEVICE);
		final DetectionStrategy detectionStrategy = detectionStrategy(hostConfiguration, ExtensionManager.empty());

		// A network connector and a management connector that applies only to OOB, on the same agent
		final List<ConnectorTestResult> results = List.of(
			connectorTestResult(true, DeviceKind.NETWORK),
			connectorTestResult(true, DeviceKind.OOB)
		);
		detectionStrategy.narrowHostTypes(results);
		assertEquals(Set.of(DeviceKind.NETWORK, DeviceKind.OOB), hostConfiguration.getDetectedHostTypes());
		// The management card does not change the type of the system
		assertEquals(DeviceKind.NETWORK, hostConfiguration.getEffectiveHostType());

		// The next detections keep both
		detectionStrategy.narrowHostTypes(results);
		assertEquals(Set.of(DeviceKind.NETWORK, DeviceKind.OOB), hostConfiguration.getDetectedHostTypes());
	}

	@Test
	void testNarrowHostTypesKeepsTheCandidatesWhenOnlyTheManagementCardMatches() {
		// The system connector failed this time (a timeout): narrowing to OOB would stop testing it for good
		final HostConfiguration hostConfiguration = remoteHost(null, LINUX_OR_DEVICE);

		detectionStrategy(hostConfiguration, ExtensionManager.empty()).narrowHostTypes(
			List.of(connectorTestResult(true, DeviceKind.OOB), connectorTestResult(false, DeviceKind.LINUX))
		);

		assertEquals(LINUX_OR_DEVICE, hostConfiguration.getDetectedHostTypes());
	}

	@Test
	void testNarrowHostTypesKeepsTheCandidatesWhenNoConnectorMatched() {
		final HostConfiguration hostConfiguration = remoteHost(null, LINUX_OR_DEVICE);
		final DetectionStrategy detectionStrategy = detectionStrategy(hostConfiguration, ExtensionManager.empty());

		detectionStrategy.narrowHostTypes(List.of(connectorTestResult(false, DeviceKind.LINUX)));
		assertEquals(LINUX_OR_DEVICE, hostConfiguration.getDetectedHostTypes());

		detectionStrategy.narrowHostTypes(List.of());
		assertEquals(LINUX_OR_DEVICE, hostConfiguration.getDetectedHostTypes());
	}

	@Test
	void testNarrowHostTypesLeavesADeclaredTypeAlone() {
		final HostConfiguration hostConfiguration = remoteHost(DeviceKind.LINUX, null);

		detectionStrategy(hostConfiguration, ExtensionManager.empty()).narrowHostTypes(
			List.of(connectorTestResult(true, DeviceKind.STORAGE))
		);

		assertNull(hostConfiguration.getDetectedHostTypes());
		assertEquals(DeviceKind.LINUX, hostConfiguration.getEffectiveHostType());
	}

	@Test
	void testNarrowHostTypesWaitsForTheDetection() {
		// The probes did not answer yet: the connector of a management card beside the system must not decide the type
		final HostConfiguration hostConfiguration = remoteHost(null, null);

		detectionStrategy(hostConfiguration, ExtensionManager.empty()).narrowHostTypes(
			List.of(connectorTestResult(true, DeviceKind.OOB))
		);

		assertNull(hostConfiguration.getDetectedHostTypes());
		assertNull(hostConfiguration.getEffectiveHostType());
	}

	@Test
	void testRunNamesTheNarrowedTypeOnTheHostMonitor() {
		// A remote host that says it runs Linux: a server or an appliance
		final IProtocolExtension ssh = hostTypeExtension(LINUX_OR_DEVICE);
		when(ssh.getConfigurationToSourceMapping()).thenReturn(
			Map.of(TestConfiguration.class, Set.of(CommandLineSource.class))
		);
		final IConfiguration configuration = mock(IConfiguration.class);
		when(configuration.getHostname()).thenReturn("remote-host.invalid");
		when(configuration.resolvesHostname()).thenReturn(false);

		// The connector that matches applies to Linux servers only
		final Connector connector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename("LinuxConnector")
					.detection(
						Detection.builder()
							.appliesTo(Set.of(DeviceKind.LINUX))
							.criteria(
								List.of(DeviceTypeCriterion.builder().type("deviceType").keep(Set.of(DeviceKind.LINUX)).build())
							)
							.build()
					)
					.build()
			)
			.sourceTypes(Set.of(CommandLineSource.class))
			.build();
		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(Map.of("LinuxConnector", connector));
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId(HOST_ID)
			.hostname("remote-host.invalid")
			.configurations(Map.of(TestConfiguration.class, configuration))
			.build();
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(hostConfiguration)
			.connectorStore(connectorStore)
			.build();

		new DetectionStrategy(
			telemetryManager,
			new Date().getTime(),
			new ClientsExecutor(telemetryManager),
			extensionManager(ssh)
		).run();

		// A management card stays a candidate beside the system: the host is reported as a Linux system
		assertEquals(Set.of(DeviceKind.LINUX, DeviceKind.OOB), hostConfiguration.getDetectedHostTypes());
		final Monitor hostMonitor = telemetryManager.getEndpointHostMonitor();
		assertEquals("linux", hostMonitor.getAttribute("os.type"));
		assertEquals("compute", hostMonitor.getAttribute("host.type"));
	}
}
