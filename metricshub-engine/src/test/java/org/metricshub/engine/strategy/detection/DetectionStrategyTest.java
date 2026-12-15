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
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import org.metricshub.engine.connector.model.identity.criterion.DeviceTypeCriterion;
import org.metricshub.engine.connector.model.metric.MetricDefinition;
import org.metricshub.engine.connector.model.metric.MetricType;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.extension.TestConfiguration;
import org.metricshub.engine.strategy.collect.ProtocolHealthCheckStrategy;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.AbstractMetric;
import org.metricshub.engine.telemetry.metric.NumberMetric;
import org.metricshub.engine.telemetry.metric.StateSetMetric;
import org.mockito.MockedStatic;

class DetectionStrategyTest {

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
