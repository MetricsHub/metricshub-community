package org.metricshub.engine.strategy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.CONNECTOR_STATUS_METRIC_KEY;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.MAX_CONSECUTIVE_DETECTION_FAILURES;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.STATE_SET_METRIC_FAILED;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.STATE_SET_METRIC_OK;
import static org.metricshub.engine.constants.Constants.CONNECTOR;
import static org.metricshub.engine.constants.Constants.HOST;
import static org.metricshub.engine.constants.Constants.HOST_ID;
import static org.metricshub.engine.constants.Constants.HOST_NAME;
import static org.metricshub.engine.constants.Constants.MONITOR_ID_ATTRIBUTE_VALUE;
import static org.metricshub.engine.constants.Constants.TEST_CONNECTOR_ID;
import static org.metricshub.engine.strategy.AbstractStrategy.CONNECTOR_ID_FORMAT;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.withSettings;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.extension.ICommandTransportExtension;
import org.metricshub.engine.strategy.command.CommandTransportMock;
import org.mockito.MockedStatic;
import org.metricshub.engine.awk.AwkExecutor;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.JobInfo;
import org.metricshub.engine.common.exception.SourceFailedException;
import org.metricshub.engine.common.helpers.KnownMonitorType;
import org.metricshub.engine.common.helpers.MetricsHubConstants;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.configuration.LocalCommandTestConfiguration;
import org.metricshub.engine.configuration.SshTestConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.ConnectorIdentity;
import org.metricshub.engine.connector.model.identity.Detection;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.identity.criterion.DeviceTypeCriterion;
import org.metricshub.engine.connector.model.identity.criterion.HttpCriterion;
import org.metricshub.engine.connector.model.identity.criterion.SnmpGetCriterion;
import org.metricshub.engine.connector.model.monitor.MonitorJob;
import org.metricshub.engine.connector.model.monitor.SimpleMonitorJob;
import org.metricshub.engine.connector.model.monitor.task.Simple;
import org.metricshub.engine.connector.model.common.ExecuteForEachEntryOf;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.CopySource;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.connector.model.monitor.task.source.IpmiSelSource;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpTableSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.TableUnionSource;
import org.metricshub.engine.connector.model.monitor.task.source.TextUnionSource;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Append;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Awk;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Divide;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Json2Csv;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.extension.TestConfiguration;
import org.metricshub.engine.strategy.collect.CollectStrategy;
import org.metricshub.engine.strategy.collect.PrepareCollectStrategy;
import org.metricshub.engine.strategy.detection.ConnectorSelection;
import org.metricshub.engine.strategy.detection.ConnectorTestResult;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.simple.SimpleStrategy;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.source.file.FileCursor;
import org.metricshub.engine.strategy.surrounding.BeforeAllStrategy;
import org.metricshub.engine.strategy.tool.ToolStrategy;
import org.metricshub.engine.strategy.utils.ForceSerializationHelper;
import org.metricshub.engine.telemetry.ConnectorNamespace;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.MonitorFactory;
import org.metricshub.engine.telemetry.PollTimes;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.NumberMetric;
import org.metricshub.engine.telemetry.metric.StateSetMetric;

class AbstractStrategyTest {

	private static final long STRATEGY_TIME = 1234L;

	@Test
	void testSetJobDurationMetricWithMonitorTypeNoConfiguration() {
		// The job duration metrics are not configured in metricshub.yaml

		// Create host and connector monitors and set them in the telemetry manager
		final Monitor hostMonitor = Monitor.builder().type(KnownMonitorType.HOST.getKey()).isEndpoint(true).build();
		final Monitor connectorMonitor = Monitor.builder().type(KnownMonitorType.CONNECTOR.getKey()).build();
		final Map<String, Map<String, Monitor>> monitors = new HashMap<>(
			Map.of(
				HOST,
				Map.of(MONITOR_ID_ATTRIBUTE_VALUE, hostMonitor),
				CONNECTOR,
				Map.of(
					String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), TEST_CONNECTOR_ID),
					connectorMonitor
				)
			)
		);

		final TestConfiguration snmpConfig = TestConfiguration.builder().build();

		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(HOST_ID)
					.hostname(HOST_NAME)
					.sequential(false)
					.configurations(Map.of(TestConfiguration.class, snmpConfig))
					.build()
			)
			.build();
		final CollectStrategy collectStrategy = CollectStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(new Date().getTime())
			.clientsExecutor(new ClientsExecutor())
			.extensionManager(new ExtensionManager())
			.build();
		collectStrategy.setJobDurationMetric(
			"collect",
			KnownMonitorType.CONNECTOR.getKey(),
			TEST_CONNECTOR_ID,
			System.currentTimeMillis() - 200,
			System.currentTimeMillis()
		);
		// Check job duration metrics values
		assertNotNull(
			telemetryManager.getMonitors()
				.get("host")
				.get("anyMonitorId")
				.getMetric(
					"metricshub.job.duration{job.type=\"collect\", monitor.type=\"connector\", connector_id=\"TestConnector\"}"
				)
				.getValue()
		);
	}

	@Test
	void testInterruptedThreadWritesNoHostMetric() {
		final Monitor hostMonitor = Monitor.builder().type(KnownMonitorType.HOST.getKey()).isEndpoint(true).build();
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.monitors(new HashMap<>(Map.of(HOST, Map.of(MONITOR_ID_ATTRIBUTE_VALUE, hostMonitor))))
			.hostConfiguration(
				HostConfiguration.builder().hostId(HOST_ID).hostname(HOST_NAME).enableSelfMonitoring(true).build()
			)
			.build();
		final CollectStrategy collectStrategy = CollectStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(STRATEGY_TIME)
			.clientsExecutor(new ClientsExecutor())
			.extensionManager(new ExtensionManager())
			.build();

		// An abandoned thread shares the host monitor with the next run: it writes nothing there
		Thread.currentThread().interrupt();
		try {
			collectStrategy.setJobDurationMetric("collect", "enclosure", TEST_CONNECTOR_ID, 0L, 1000L);
			collectStrategy.collectHostConfigured(HOST_NAME);
			collectStrategy.collectHostObserved(1.0);

			assertTrue(hostMonitor.getMetrics().isEmpty());
		} finally {
			Thread.interrupted();
		}
	}

	@Test
	void testSetJobDurationMetricWithMonitorTypeEnabledConfiguration() {
		// The job duration metrics are configured and enabled

		// Create host and connector monitors and set them in the telemetry manager
		final Monitor hostMonitor = Monitor.builder().type(KnownMonitorType.HOST.getKey()).isEndpoint(true).build();
		final Monitor connectorMonitor = Monitor.builder().type(KnownMonitorType.CONNECTOR.getKey()).build();
		final Map<String, Map<String, Monitor>> monitors = new HashMap<>(
			Map.of(
				HOST,
				Map.of(MONITOR_ID_ATTRIBUTE_VALUE, hostMonitor),
				CONNECTOR,
				Map.of(
					String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), TEST_CONNECTOR_ID),
					connectorMonitor
				)
			)
		);

		final TestConfiguration snmpConfig = TestConfiguration.builder().build();

		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(HOST_ID)
					.hostname(HOST_NAME)
					.sequential(false)
					.enableSelfMonitoring(true)
					.configurations(Map.of(TestConfiguration.class, snmpConfig))
					.build()
			)
			.build();
		final CollectStrategy collectStrategy = CollectStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(new Date().getTime())
			.clientsExecutor(new ClientsExecutor())
			.extensionManager(new ExtensionManager())
			.build();
		collectStrategy.setJobDurationMetric(
			"collect",
			KnownMonitorType.CONNECTOR.getKey(),
			TEST_CONNECTOR_ID,
			System.currentTimeMillis() - 200,
			System.currentTimeMillis()
		);
		// Check job duration metrics values
		assertNotNull(
			telemetryManager.getMonitors()
				.get("host")
				.get("anyMonitorId")
				.getMetric(
					"metricshub.job.duration{job.type=\"collect\", monitor.type=\"connector\", connector_id=\"TestConnector\"}"
				)
				.getValue()
		);
	}

	@Test
	void testSetJobDurationMetricWithMonitorTypeDisabledConfiguration() {
		// The job duration metrics are configured and disabled

		// Create host and connector monitors and set them in the telemetry manager
		final Monitor hostMonitor = Monitor.builder().type(KnownMonitorType.HOST.getKey()).isEndpoint(true).build();
		final Monitor connectorMonitor = Monitor.builder().type(KnownMonitorType.CONNECTOR.getKey()).build();
		final Map<String, Map<String, Monitor>> monitors = new HashMap<>(
			Map.of(
				HOST,
				Map.of(MONITOR_ID_ATTRIBUTE_VALUE, hostMonitor),
				CONNECTOR,
				Map.of(
					String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), TEST_CONNECTOR_ID),
					connectorMonitor
				)
			)
		);

		final TestConfiguration snmpConfig = TestConfiguration.builder().build();

		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(HOST_ID)
					.hostname(HOST_NAME)
					.sequential(false)
					.enableSelfMonitoring(false)
					.configurations(Map.of(TestConfiguration.class, snmpConfig))
					.build()
			)
			.build();
		final CollectStrategy collectStrategy = CollectStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(new Date().getTime())
			.clientsExecutor(new ClientsExecutor())
			.extensionManager(new ExtensionManager())
			.build();
		collectStrategy.setJobDurationMetric(
			"collect",
			KnownMonitorType.CONNECTOR.getKey(),
			TEST_CONNECTOR_ID,
			System.currentTimeMillis() - 200,
			System.currentTimeMillis()
		);
		// Check job duration metrics values
		assertNull(
			telemetryManager.getMonitors()
				.get("host")
				.get("anyMonitorId")
				.getMetric(
					"metricshub.job.duration{job.type=\"collect\", monitor.type=\"connector\", connector_id=\"TestConnector\"}"
				)
		);
	}

	@Test
	void testSetJobDurationMetricWithSurroundingStrategy() {
		// The job duration metrics are configured and enabled

		// Create host and connector monitors and set them in the telemetry manager
		final Monitor hostMonitor = Monitor.builder().type(KnownMonitorType.HOST.getKey()).isEndpoint(true).build();
		final Monitor connectorMonitor = Monitor.builder().type(KnownMonitorType.CONNECTOR.getKey()).build();
		final Map<String, Map<String, Monitor>> monitors = new HashMap<>(
			Map.of(
				HOST,
				Map.of(MONITOR_ID_ATTRIBUTE_VALUE, hostMonitor),
				CONNECTOR,
				Map.of(
					String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), TEST_CONNECTOR_ID),
					connectorMonitor
				)
			)
		);

		final TestConfiguration snmpConfig = TestConfiguration.builder().build();

		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(HOST_ID)
					.hostname(HOST_NAME)
					.sequential(false)
					.enableSelfMonitoring(true)
					.configurations(Map.of(TestConfiguration.class, snmpConfig))
					.build()
			)
			.build();
		final BeforeAllStrategy beforeAllStrategy = BeforeAllStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(new Date().getTime())
			.clientsExecutor(new ClientsExecutor())
			.extensionManager(new ExtensionManager())
			.connector(new Connector())
			.build();
		beforeAllStrategy.setJobDurationMetric(
			"beforeAll",
			TEST_CONNECTOR_ID,
			System.currentTimeMillis() - 200,
			System.currentTimeMillis()
		);
		// Check job duration metrics values
		assertNotNull(
			telemetryManager.getMonitors()
				.get("host")
				.get("anyMonitorId")
				.getMetric("metricshub.job.duration{job.type=\"beforeAll\", connector_id=\"TestConnector\"}")
				.getValue()
		);
	}

	@Test
	void testHasExpectedJobTypesMatching() {
		// Set the monitor jobs in the connector
		final Connector connector = new Connector();
		final SimpleMonitorJob simpleJob = SimpleMonitorJob.simpleBuilder().simple(new Simple()).build();
		final Map<String, MonitorJob> monitors = new HashMap<>(Map.of("simple", simpleJob));
		connector.setMonitors(monitors);

		// Check whether there is a connector monitor job that matches the strategy job name
		final SimpleStrategy simpleStrategy = SimpleStrategy.builder()
			.strategyTime(120L)
			.telemetryManager(TelemetryManager.builder().build())
			.clientsExecutor(new ClientsExecutor())
			.extensionManager(new ExtensionManager())
			.build();
		assertTrue(simpleStrategy.hasExpectedJobTypes(connector, "simple"));
	}

	@Test
	void testHasExpectedJobTypesNotMatching() {
		// Set the monitor jobs in the connector
		final Connector connector = new Connector();
		final SimpleMonitorJob simpleJob = SimpleMonitorJob.simpleBuilder().simple(new Simple()).build();
		final Map<String, MonitorJob> monitors = new HashMap<>(Map.of("simple", simpleJob));
		connector.setMonitors(monitors);

		// Check whether there is a connector monitor job that matches the strategy job name
		final SimpleStrategy simpleStrategy = SimpleStrategy.builder()
			.strategyTime(120L)
			.telemetryManager(TelemetryManager.builder().build())
			.clientsExecutor(new ClientsExecutor())
			.extensionManager(new ExtensionManager())
			.build();
		assertFalse(simpleStrategy.hasExpectedJobTypes(connector, "collect"));
	}

	@Test
	void testHasExpectedJobTypesUnknownJobType() {
		// Set the monitor jobs in the connector
		final Connector connector = new Connector();
		final SimpleMonitorJob simpleJob = SimpleMonitorJob.simpleBuilder().simple(new Simple()).build();
		final Map<String, MonitorJob> monitors = new HashMap<>(Map.of("simple", simpleJob));
		connector.setMonitors(monitors);

		// Check whether an IllegalArgumentException is thrown when the strategy job name is invalid
		final SimpleStrategy simpleStrategy = SimpleStrategy.builder()
			.strategyTime(120L)
			.telemetryManager(TelemetryManager.builder().build())
			.clientsExecutor(new ClientsExecutor())
			.extensionManager(new ExtensionManager())
			.build();
		final IllegalArgumentException exception = assertThrows(
			IllegalArgumentException.class,
			() -> simpleStrategy.hasExpectedJobTypes(connector, "unknown")
		);
		assertEquals("Unknown strategy job name: unknown", exception.getMessage());
	}

	@Test
	void testHealthCheckFailure() {
		final Criterion detectionCriterion = DeviceTypeCriterion.builder()
			.type("deviceType")
			.keep(Set.of(DeviceKind.LINUX))
			.build();
		final Criterion healthCheckCriterion = DeviceTypeCriterion.builder()
			.type("deviceType")
			.keep(Set.of(DeviceKind.WINDOWS))
			.build();
		final Connector connector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(TEST_CONNECTOR_ID)
					.detection(
						Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).criteria(List.of(detectionCriterion)).build()
					)
					.healthChecks(List.of(healthCheckCriterion))
					.build()
			)
			.build();
		final CollectStrategy strategy = newValidationStrategy(connector);

		assertTrue(strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect"));
		assertConnectorStatus(strategy.getTelemetryManager(), STATE_SET_METRIC_FAILED, false, 1);

		for (int failureCount = 2; failureCount < MAX_CONSECUTIVE_DETECTION_FAILURES; failureCount++) {
			assertTrue(strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect"));
			assertConnectorStatus(strategy.getTelemetryManager(), STATE_SET_METRIC_FAILED, false, failureCount);
		}

		assertFalse(strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect"));
		assertConnectorStatus(
			strategy.getTelemetryManager(),
			STATE_SET_METRIC_FAILED,
			false,
			MAX_CONSECUTIVE_DETECTION_FAILURES
		);
	}

	@Test
	void testInterruptedValidationLeavesConnectorStatus() {
		final Connector connector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(TEST_CONNECTOR_ID)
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
			.build();
		final CollectStrategy strategy = newValidationStrategy(connector);
		assertTrue(strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect"));
		assertConnectorStatus(strategy.getTelemetryManager(), STATE_SET_METRIC_OK, true, 0);

		// Interrupted validations (job timeout, reload) count no failure and never stop the connector's job
		Thread.currentThread().interrupt();
		try {
			for (int run = 0; run < MAX_CONSECUTIVE_DETECTION_FAILURES; run++) {
				assertTrue(strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect"));
			}
			assertConnectorStatus(strategy.getTelemetryManager(), STATE_SET_METRIC_OK, true, 0);
		} finally {
			Thread.interrupted();
		}
	}

	@Test
	void testOneHealthCheckValidation() {
		final Criterion detectionCriterion = DeviceTypeCriterion.builder()
			.type("deviceType")
			.keep(Set.of(DeviceKind.WINDOWS))
			.build();
		final Criterion healthCheckCriterion = DeviceTypeCriterion.builder()
			.type("deviceType")
			.keep(Set.of(DeviceKind.LINUX))
			.build();
		final Connector connector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(TEST_CONNECTOR_ID)
					.detection(
						Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).criteria(List.of(detectionCriterion)).build()
					)
					.healthChecks(List.of(healthCheckCriterion))
					.build()
			)
			.build();
		final CollectStrategy strategy = newValidationStrategy(connector);

		assertTrue(strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect"));
		assertConnectorStatus(strategy.getTelemetryManager(), STATE_SET_METRIC_OK, true, 0);

		final Monitor validatedConnectorMonitor = strategy.getTelemetryManager()
			.findMonitorByTypeAndId(
				KnownMonitorType.CONNECTOR.getKey(),
				String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), TEST_CONNECTOR_ID)
			);
		final String statusInformation = validatedConnectorMonitor.getLegacyTextParameters().get("StatusInformation");

		assertNotNull(statusInformation);
		assertEquals(1, statusInformation.split("Executed DeviceTypeCriterion Criterion", -1).length - 1);
		assertTrue(statusInformation.contains("- Keep: [LINUX]"));
		assertFalse(statusInformation.contains("- Keep: [WINDOWS]"));
	}

	@Test
	void testThreeHealthChecksValidation() {
		final Criterion detectionCriterion = DeviceTypeCriterion.builder()
			.type("deviceType")
			.keep(Set.of(DeviceKind.AIX))
			.build();
		final Criterion firstHealthCheckCriterion = DeviceTypeCriterion.builder()
			.type("deviceType")
			.keep(Set.of(DeviceKind.LINUX))
			.build();
		final Criterion secondHealthCheckCriterion = DeviceTypeCriterion.builder()
			.type("deviceType")
			.exclude(Set.of(DeviceKind.WINDOWS))
			.build();
		final Criterion thirdHealthCheckCriterion = DeviceTypeCriterion.builder()
			.type("deviceType")
			.keep(Set.of(DeviceKind.STORAGE))
			.build();
		final Connector connector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(TEST_CONNECTOR_ID)
					.detection(
						Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).criteria(List.of(detectionCriterion)).build()
					)
					.healthChecks(List.of(firstHealthCheckCriterion, secondHealthCheckCriterion, thirdHealthCheckCriterion))
					.build()
			)
			.build();
		final CollectStrategy strategy = newValidationStrategy(connector);

		assertTrue(strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect"));
		assertConnectorStatus(strategy.getTelemetryManager(), STATE_SET_METRIC_FAILED, false, 1);

		final Monitor validatedConnectorMonitor = strategy.getTelemetryManager()
			.findMonitorByTypeAndId(
				KnownMonitorType.CONNECTOR.getKey(),
				String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), TEST_CONNECTOR_ID)
			);
		final String statusInformation = validatedConnectorMonitor.getLegacyTextParameters().get("StatusInformation");

		assertNotNull(statusInformation);
		assertEquals(3, statusInformation.split("Executed DeviceTypeCriterion Criterion", -1).length - 1);
		assertTrue(statusInformation.contains("- Keep: [LINUX]"));
		assertTrue(statusInformation.contains("- Exclude: [WINDOWS]"));
		assertTrue(statusInformation.contains("- Keep: [STORAGE]"));
		assertFalse(statusInformation.contains("- Keep: [AIX]"));
	}

	@Test
	void testHealthChecksWithoutDetection() {
		final Criterion healthCheckCriterion = DeviceTypeCriterion.builder()
			.type("deviceType")
			.keep(Set.of(DeviceKind.WINDOWS))
			.build();
		final Connector connector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(TEST_CONNECTOR_ID)
					.healthChecks(List.of(healthCheckCriterion))
					.build()
			)
			.build();
		final CollectStrategy strategy = newValidationStrategy(connector);

		assertTrue(strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect"));
		assertConnectorStatus(strategy.getTelemetryManager(), STATE_SET_METRIC_FAILED, false, 1);
	}

	@Test
	void testDetectionThenHealthChecks() {
		final Set<DeviceKind> detectionPlatforms = new HashSet<>(Set.of(DeviceKind.LINUX));
		final Criterion detectionCriterion = DeviceTypeCriterion.builder()
			.type("deviceType")
			.keep(detectionPlatforms)
			.build();
		final Criterion healthCheckCriterion = DeviceTypeCriterion.builder()
			.type("deviceType")
			.keep(Set.of(DeviceKind.LINUX))
			.build();
		final Connector connector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(TEST_CONNECTOR_ID)
					.detection(
						Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).criteria(List.of(detectionCriterion)).build()
					)
					.healthChecks(List.of(healthCheckCriterion))
					.build()
			)
			.build();
		final TelemetryManager telemetryManager = newTelemetryManager(connector);
		final ClientsExecutor clientsExecutor = new ClientsExecutor(telemetryManager);

		final List<ConnectorTestResult> detectionResults = new ConnectorSelection(
			telemetryManager,
			clientsExecutor,
			Set.of(TEST_CONNECTOR_ID),
			new ExtensionManager()
		).run();
		assertEquals(1, detectionResults.size());
		assertTrue(detectionResults.get(0).isSuccess());

		detectionPlatforms.clear();
		detectionPlatforms.add(DeviceKind.WINDOWS);
		final CollectStrategy strategy = newValidationStrategy(telemetryManager, clientsExecutor);

		assertTrue(strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect"));
		assertConnectorStatus(strategy.getTelemetryManager(), STATE_SET_METRIC_OK, true, 0);
	}

	@Test
	void testNullHealthChecksFallback() {
		final Criterion detectionCriterion = DeviceTypeCriterion.builder()
			.type("deviceType")
			.keep(Set.of(DeviceKind.LINUX))
			.build();
		final Connector connector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(TEST_CONNECTOR_ID)
					.detection(
						Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).criteria(List.of(detectionCriterion)).build()
					)
					.build()
			)
			.build();
		final CollectStrategy strategy = newValidationStrategy(connector);

		assertNotNull(connector.getConnectorIdentity().getHealthChecks());
		assertTrue(connector.getConnectorIdentity().getHealthChecks().isEmpty());
		assertTrue(strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect"));
		assertTrue(strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect"));
		assertConnectorStatus(strategy.getTelemetryManager(), STATE_SET_METRIC_OK, true, 0);
	}

	@Test
	void testEmptyHealthChecksFallback() {
		final Criterion detectionCriterion = DeviceTypeCriterion.builder()
			.type("deviceType")
			.keep(Set.of(DeviceKind.LINUX))
			.build();
		final Connector connector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(TEST_CONNECTOR_ID)
					.detection(
						Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).criteria(List.of(detectionCriterion)).build()
					)
					.healthChecks(List.of())
					.build()
			)
			.build();
		final CollectStrategy strategy = newValidationStrategy(connector);

		assertTrue(connector.getConnectorIdentity().getHealthChecks().isEmpty());
		assertTrue(strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect"));
		assertTrue(strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect"));
		assertConnectorStatus(strategy.getTelemetryManager(), STATE_SET_METRIC_OK, true, 0);
	}

	/**
	 * Each validation of a connector whose health check verifies the credentials writes its verdict: 1 when they are
	 * accepted, 0 when they are refused, no series without a verdict or when the validation is interrupted.
	 */
	@Test
	void testValidationCollectsTheAuthenticationVerdict() {
		final Connector connector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(TEST_CONNECTOR_ID)
					.detection(
						Detection.builder()
							.appliesTo(Set.of(DeviceKind.LINUX))
							.criteria(
								List.of(DeviceTypeCriterion.builder().type("deviceType").keep(Set.of(DeviceKind.LINUX)).build())
							)
							.build()
					)
					.healthChecks(List.of(HttpCriterion.builder().type("http").url("/session").authenticationCheck(true).build()))
					.build()
			)
			.build();
		final TelemetryManager telemetryManager = newTelemetryManager(connector);
		final TestConfiguration http = spy(TestConfiguration.builder().build());
		doAnswer(invocation -> "http".equals(invocation.getArgument(0))).when(http).isCorrespondingProtocol(anyString());
		doReturn(8000).when(http).getPort();
		telemetryManager.getHostConfiguration().setConfigurations(Map.of(TestConfiguration.class, http));
		final Monitor hostMonitor = Monitor.builder().type(KnownMonitorType.HOST.getKey()).isEndpoint(true).build();
		telemetryManager.getMonitors().put(HOST, new HashMap<>(Map.of(MONITOR_ID_ATTRIBUTE_VALUE, hostMonitor)));

		final IProtocolExtension extension = mock(IProtocolExtension.class);
		doReturn(true).when(extension).isValidConfiguration(any());
		doReturn(Set.of(HttpCriterion.class)).when(extension).getSupportedCriteria();
		final AtomicReference<CriterionTestResult> answer = new AtomicReference<>();
		doAnswer(_ -> answer.get()).when(extension).processCriterion(any(), anyString(), any(), anyBoolean());
		final CollectStrategy strategy = CollectStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(STRATEGY_TIME)
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();
		final String key = "metricshub.host.up{protocol=\"http\", check=\"authentication\", connector_id=\"" +
			TEST_CONNECTOR_ID +
			"\"}";

		answer.set(CriterionTestResult.builder().success(true).authentication(true).authenticationProtocol("http").build());
		strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect");
		assertEquals(1.0, hostMonitor.getMetric(key, NumberMetric.class).getValue());
		// The port of the HTTP configuration
		assertEquals(
			"8000",
			hostMonitor.getMetric(key, NumberMetric.class).getAttributes().get(MetricsHubConstants.SERVER_PORT_ATTRIBUTE)
		);

		// Interrupted: the verdict is left as it is
		answer.set(CriterionTestResult.builder().success(false).build());
		Thread.currentThread().interrupt();
		try {
			strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect");
		} finally {
			Thread.interrupted();
		}
		assertEquals(1.0, hostMonitor.getMetric(key, NumberMetric.class).getValue());

		answer.set(
			CriterionTestResult.builder().success(false).authentication(false).authenticationProtocol("http").build()
		);
		strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect");
		assertEquals(0.0, hostMonitor.getMetric(key, NumberMetric.class).getValue());

		// Health checks without the flag leave the verdict of the detection as it is
		connector.getConnectorIdentity().setHealthChecks(List.of(HttpCriterion.builder().type("http").url("/x").build()));
		answer.set(CriterionTestResult.builder().success(true).build());
		strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect");
		assertEquals(0.0, hostMonitor.getMetric(key, NumberMetric.class).getValue());
		connector.getConnectorIdentity()
			.setHealthChecks(List.of(HttpCriterion.builder().type("http").url("/session").authenticationCheck(true).build()));

		// No answer (timeout, refused connection): the verdict of the previous validation is not the current one
		answer.set(CriterionTestResult.builder().success(false).build());
		strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect");
		assertNull(hostMonitor.getMetric(key));
	}

	/**
	 * A connector whose detection verifies the credentials with a login, and whose health checks do not (HPESynergy):
	 * the verdict of the detection is exported at each collect. A connector that verifies them at each collect exports
	 * only the verdicts of its collects.
	 */
	@Test
	void testVerdictOfTheDetectionIsExportedAtEachCollect() {
		final List<Criterion> login = List.of(
			HttpCriterion.builder().type("http").url("/login").authenticationCheck(true).build()
		);
		final List<Criterion> anonymous = List.of(HttpCriterion.builder().type("http").url("/version").build());

		assertTrue(isVerdictExportedAtNextCollect(login, anonymous));
		assertFalse(isVerdictExportedAtNextCollect(login, login));
		assertFalse(isVerdictExportedAtNextCollect(login, null));
		assertFalse(isVerdictExportedAtNextCollect(login, List.of()));
	}

	private boolean isVerdictExportedAtNextCollect(final List<Criterion> criteria, final List<Criterion> healthChecks) {
		final Connector connector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(TEST_CONNECTOR_ID)
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).criteria(criteria).build())
					.healthChecks(healthChecks)
					.build()
			)
			.build();
		final TelemetryManager telemetryManager = newTelemetryManager(connector);
		telemetryManager.setStrategyTime(STRATEGY_TIME);
		final Monitor hostMonitor = Monitor.builder().type(KnownMonitorType.HOST.getKey()).isEndpoint(true).build();
		telemetryManager.getMonitors().put(HOST, new HashMap<>(Map.of(MONITOR_ID_ATTRIBUTE_VALUE, hostMonitor)));
		final ClientsExecutor clientsExecutor = new ClientsExecutor(telemetryManager);

		newValidationStrategy(telemetryManager, clientsExecutor).collectAuthenticationVerdict(
			ConnectorTestResult.builder()
				.connector(connector)
				.criterionTestResults(
					List.of(
						CriterionTestResult.builder().success(true).authentication(true).authenticationProtocol("http").build()
					)
				)
				.build(),
			criteria
		);
		final NumberMetric verdict = hostMonitor.getMetric(
			"metricshub.host.up{protocol=\"http\", check=\"authentication\", connector_id=\"" + TEST_CONNECTOR_ID + "\"}",
			NumberMetric.class
		);
		assertTrue(verdict.isUpdated());

		// Two collects later: the time is refreshed at each of them
		for (int collect = 1; collect <= 2; collect++) {
			new PrepareCollectStrategy(
				telemetryManager,
				STRATEGY_TIME + collect * 60_000L,
				clientsExecutor,
				new ExtensionManager()
			).run();
		}
		assertEquals(1.0, verdict.getValue());
		return verdict.isUpdated();
	}

	/**
	 * The verdict of a command run on the collector (EMCuemcli) is named after the protocol that the extension gives
	 * it, and has no port: the configurations of local commands have none.
	 */
	@Test
	void testValidationCollectsTheAuthenticationVerdictOfALocalCommand() {
		final CommandLineCriterion uemcli = CommandLineCriterion.builder()
			.type("commandLine")
			.commandLine("uemcli -u ${USERNAME} -p ${PASSWORD} /sys/general show")
			.expectedResult("Model")
			.executeLocally(true)
			.authenticationCheck(true)
			.build();
		final Connector connector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(TEST_CONNECTOR_ID)
					.detection(
						Detection.builder()
							.appliesTo(Set.of(DeviceKind.LINUX))
							.criteria(
								List.of(DeviceTypeCriterion.builder().type("deviceType").keep(Set.of(DeviceKind.LINUX)).build())
							)
							.build()
					)
					.healthChecks(List.of(uemcli))
					.build()
			)
			.build();
		final TelemetryManager telemetryManager = newTelemetryManager(connector);
		final TestConfiguration localcommand = spy(TestConfiguration.builder().build());
		// An emulated host: its commands go through the mocked extension
		doReturn(false).when(localcommand).resolvesHostname();
		doReturn(8000).when(localcommand).getPort();
		telemetryManager.getHostConfiguration().setConfigurations(Map.of(TestConfiguration.class, localcommand));
		final Monitor hostMonitor = Monitor.builder().type(KnownMonitorType.HOST.getKey()).isEndpoint(true).build();
		telemetryManager.getMonitors().put(HOST, new HashMap<>(Map.of(MONITOR_ID_ATTRIBUTE_VALUE, hostMonitor)));

		final IProtocolExtension extension = mock(
			IProtocolExtension.class,
			withSettings().extraInterfaces(ICommandTransportExtension.class)
		);
		doReturn(true).when(extension).isValidConfiguration(any());
		final AtomicReference<String> output = new AtomicReference<>("Operation failed.");
		CommandTransportMock.answer(extension, _ -> output.get());
		final CollectStrategy strategy = CollectStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(STRATEGY_TIME)
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();
		final String key = "metricshub.host.up{protocol=\"localcommand\", check=\"authentication\", connector_id=\"" +
			TEST_CONNECTOR_ID +
			"\"}";

		strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect");
		assertEquals(0.0, hostMonitor.getMetric(key, NumberMetric.class).getValue());
		assertNull(
			hostMonitor.getMetric(key, NumberMetric.class).getAttributes().get(MetricsHubConstants.SERVER_PORT_ATTRIBUTE)
		);
		assertNull(hostMonitor.getMetric(key.replace("localcommand", "http")));

		output.set("Model = Unity 300");
		strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect");
		assertEquals(1.0, hostMonitor.getMetric(key, NumberMetric.class).getValue());

		// The command did not answer: the verdict of the previous validation is not the current one
		output.set("");
		strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect");
		assertNull(hostMonitor.getMetric(key));
	}

	/**
	 * A connector whose health checks verify the credentials of both protocols keeps the verdict of the first criterion
	 * that gave one, named after the protocol of that criterion.
	 */
	@Test
	void testValidationNamesTheVerdictAfterTheCriterionThatGaveIt() {
		final CommandLineCriterion uemcli = CommandLineCriterion.builder()
			.type("commandLine")
			.commandLine("uemcli -u ${USERNAME} -p ${PASSWORD} /sys/general show")
			.expectedResult("Model")
			.executeLocally(true)
			.authenticationCheck(true)
			.build();
		final HttpCriterion session = HttpCriterion.builder()
			.type("http")
			.url("/session")
			.authenticationCheck(true)
			.build();
		final Connector connector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(TEST_CONNECTOR_ID)
					.detection(
						Detection.builder()
							.appliesTo(Set.of(DeviceKind.LINUX))
							.criteria(
								List.of(DeviceTypeCriterion.builder().type("deviceType").keep(Set.of(DeviceKind.LINUX)).build())
							)
							.build()
					)
					.healthChecks(List.of(uemcli, session))
					.build()
			)
			.build();
		final TelemetryManager telemetryManager = newTelemetryManager(connector);
		// An emulated host: its commands go through the mocked extension
		final TestConfiguration emulation = spy(TestConfiguration.builder().build());
		doReturn(false).when(emulation).resolvesHostname();
		telemetryManager.getHostConfiguration().setConfigurations(Map.of(TestConfiguration.class, emulation));
		final Monitor hostMonitor = Monitor.builder().type(KnownMonitorType.HOST.getKey()).isEndpoint(true).build();
		telemetryManager.getMonitors().put(HOST, new HashMap<>(Map.of(MONITOR_ID_ATTRIBUTE_VALUE, hostMonitor)));

		final IProtocolExtension extension = mock(
			IProtocolExtension.class,
			withSettings().extraInterfaces(ICommandTransportExtension.class)
		);
		doReturn(true).when(extension).isValidConfiguration(any());
		doReturn(Set.of(HttpCriterion.class)).when(extension).getSupportedCriteria();
		final AtomicReference<String> output = new AtomicReference<>("Model = Unity 300");
		CommandTransportMock.answer(extension, _ -> output.get());
		final AtomicReference<CriterionTestResult> httpAnswer = new AtomicReference<>();
		doAnswer(_ -> httpAnswer.get()).when(extension).processCriterion(any(), anyString(), any(), anyBoolean());
		final CollectStrategy strategy = CollectStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(STRATEGY_TIME)
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();
		final String localcommandKey = "metricshub.host.up{protocol=\"localcommand\", check=\"authentication\", connector_id=\"" +
			TEST_CONNECTOR_ID +
			"\"}";
		final String httpKey = localcommandKey.replace("localcommand", "http");

		httpAnswer.set(
			CriterionTestResult.builder().success(true).authentication(true).authenticationProtocol("http").build()
		);
		strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect");
		assertEquals(1.0, hostMonitor.getMetric(localcommandKey, NumberMetric.class).getValue());
		assertNull(hostMonitor.getMetric(httpKey));

		// The command does not answer, the server refuses the credentials: the refusal is the HTTP one
		output.set("");
		httpAnswer.set(
			CriterionTestResult.builder().success(false).authentication(false).authenticationProtocol("http").build()
		);
		strategy.validateConnectorDetectionCriteria(connector, HOST_NAME, "collect");
		assertEquals(0.0, hostMonitor.getMetric(httpKey, NumberMetric.class).getValue());
		assertNull(hostMonitor.getMetric(localcommandKey));
	}

	/**
	 * The caller that removes a verdict does not know the criteria: the verdict is removed whatever its protocol, one
	 * that no code names included. The verdicts of other connectors and the host-level verdict stay.
	 */
	@Test
	void testRemoveAuthenticationVerdictOfAnyProtocol() {
		final TelemetryManager telemetryManager = newTelemetryManager(Connector.builder().build());
		final Monitor hostMonitor = Monitor.builder().type(KnownMonitorType.HOST.getKey()).isEndpoint(true).build();
		telemetryManager.getMonitors().put(HOST, new HashMap<>(Map.of(MONITOR_ID_ATTRIBUTE_VALUE, hostMonitor)));
		final String key = "metricshub.host.up{protocol=\"wbem\", check=\"authentication\", connector_id=\"" +
			TEST_CONNECTOR_ID +
			"\"}";
		final String otherConnectorKey = key.replace("connector_id=\"", "connector_id=\"other");
		final String hostLevelKey = "metricshub.host.up{protocol=\"wbem\", check=\"authentication\"}";
		for (final String name : List.of(key, otherConnectorKey, hostLevelKey)) {
			hostMonitor.getMetrics().put(name, NumberMetric.builder().name(name).value(1.0).build());
		}

		newValidationStrategy(telemetryManager, new ClientsExecutor(telemetryManager)).removeAuthenticationVerdict(
			TEST_CONNECTOR_ID
		);

		assertNull(hostMonitor.getMetric(key));
		assertNotNull(hostMonitor.getMetric(otherConnectorKey));
		assertNotNull(hostMonitor.getMetric(hostLevelKey));
	}

	private CollectStrategy newValidationStrategy(final Connector connector) {
		final TelemetryManager telemetryManager = newTelemetryManager(connector);
		return newValidationStrategy(telemetryManager, new ClientsExecutor(telemetryManager));
	}

	private CollectStrategy newValidationStrategy(
		final TelemetryManager telemetryManager,
		final ClientsExecutor clientsExecutor
	) {
		return CollectStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(STRATEGY_TIME)
			.clientsExecutor(clientsExecutor)
			.extensionManager(new ExtensionManager())
			.build();
	}

	private TelemetryManager newTelemetryManager(final Connector connector) {
		final Monitor connectorMonitor = Monitor.builder().type(KnownMonitorType.CONNECTOR.getKey()).build();
		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.addOne(TEST_CONNECTOR_ID, connector);

		return TelemetryManager.builder()
			.monitors(
				new HashMap<>(
					Map.of(
						CONNECTOR,
						Map.of(
							String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), TEST_CONNECTOR_ID),
							connectorMonitor
						)
					)
				)
			)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOST_NAME)
					.hostId(HOST_NAME)
					.hostType(DeviceKind.LINUX)
					.enableSelfMonitoring(false)
					.sequential(true)
					.build()
			)
			.connectorStore(connectorStore)
			.build();
	}

	@Test
	void testEmptyResultTypedBySource() {
		final CopySource copy = CopySource.builder().from("${source::a}").build();
		final TableUnionSource union = TableUnionSource.builder().tables(List.of("${source::a}")).build();
		final HttpSource http = HttpSource.builder().url("/x").build();
		final SnmpTableSource snmp = SnmpTableSource.builder().oid("1.3").selectColumns(List.of("1")).build();
		final TextUnionSource textUnion = TextUnionSource.builder().texts(List.of("${source::a}")).build();

		// Each source is typed statically: a copy by what it copies, as the load-time check found it
		assertEquals(ContentType.TABLE, AbstractStrategy.emptyResult(copy).getContentType());
		copy.setOutputContentType(ContentType.TEXT);
		assertEquals(ContentType.TEXT, AbstractStrategy.emptyResult(copy).getContentType());
		assertEquals(ContentType.TEXT, AbstractStrategy.emptyResult(copy.copy()).getContentType());
		assertEquals(ContentType.TABLE, AbstractStrategy.emptyResult(union).getContentType());
		assertEquals(ContentType.TEXT, AbstractStrategy.emptyResult(http).getContentType());
		assertEquals(ContentType.TABLE, AbstractStrategy.emptyResult(snmp).getContentType());
		assertEquals(ContentType.TEXT, AbstractStrategy.emptyResult(textUnion).getContentType());

		// A fresh result every time
		assertFalse(AbstractStrategy.emptyResult(copy) == AbstractStrategy.emptyResult(copy));
	}

	@Test
	void testInterruptedJobSkipsRemainingSources() throws Exception {
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		doReturn(true).when(extension).isValidConfiguration(any());
		doReturn(Set.of(SnmpTableSource.class)).when(extension).getSupportedSources();
		final AtomicInteger requests = new AtomicInteger();
		doAnswer(_ -> {
			// The job deadline expires during the second source, which still returns a table
			if (requests.incrementAndGet() == 2) {
				Thread.currentThread().interrupt();
			}
			return SourceResult.ofTable(SourceResult.csvToTable("a;1", ";"));
		}).when(extension).processSource(any(), anyString(), any());

		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);
		// A table written by another run (the next run, when this thread is an abandoned one)
		namespace.addSourceResult("${source::c}", SourceResult.ofTable(SourceResult.csvToTable("old;1", ";")));

		final List<Source> sources = List.of("a", "b", "c")
			.stream()
			.map(
				key -> (Source) SnmpTableSource.builder()
					.oid("1.3")
					.selectColumns(List.of("1"))
					.key("${source::" + key + "}")
					.build()
			)
			.toList();
		final SimpleStrategy strategy = SimpleStrategy.builder()
			.strategyTime(STRATEGY_TIME)
			.telemetryManager(telemetryManager)
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();

		try {
			strategy.processSourcesAndComputes(
				sources,
				JobInfo.builder()
					.hostname(HOST_NAME)
					.connectorId(TEST_CONNECTOR_ID)
					.jobName("simple")
					.monitorType("enclosure")
					.build()
			);

			assertEquals(2, requests.get());
			assertTrue(Thread.currentThread().isInterrupted());
			assertEquals(List.of(List.of("a", "1")), namespace.getSourceResult("${source::a}").getTable());
			// The source interrupted while it ran may have been cut short: it did not answer, whatever it returned.
			// The interrupted thread writes nothing more: the table of another run is left alone
			assertNull(namespace.getSourceResult("${source::b}"));
			assertEquals(List.of(List.of("old", "1")), namespace.getSourceResult("${source::c}").getTable());
			assertTrue(namespace.getUnansweredSourceKeys().isEmpty());
		} finally {
			Thread.interrupted();
		}
	}

	@Test
	void testInterruptedJobRollsBackIncrementalCursors() throws Exception {
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);
		namespace.setSourceCursor("${source::sel}", "sel-10");

		final IProtocolExtension extension = mock(IProtocolExtension.class);
		doReturn(true).when(extension).isValidConfiguration(any());
		doReturn(Set.of(IpmiSelSource.class, SnmpTableSource.class)).when(extension).getSupportedSources();
		// The SEL poll answers and moves its cursor, then the job deadline expires during the next source
		doAnswer(invocation -> {
			if (invocation.getArgument(0) instanceof IpmiSelSource) {
				namespace.setSourceCursor("${source::sel}", "sel-20");
				return SourceResult.ofTable(SourceResult.csvToTable("event;1", ";"));
			}
			Thread.currentThread().interrupt();
			return SourceResult.empty();
		}).when(extension).processSource(any(), anyString(), any());

		final SimpleStrategy strategy = SimpleStrategy.builder()
			.strategyTime(STRATEGY_TIME)
			.telemetryManager(telemetryManager)
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();

		final List<Runnable> cursorRollbacks = new ArrayList<>();
		try {
			strategy.processSourcesAndComputes(
				List.of(
					IpmiSelSource.builder().key("${source::sel}").build(),
					SnmpTableSource.builder().oid("1.3").selectColumns(List.of("1")).key("${source::next}").build()
				),
				null,
				JobInfo.builder()
					.hostname(HOST_NAME)
					.connectorId(TEST_CONNECTOR_ID)
					.jobName("discovery")
					.monitorType("enclosure")
					.build(),
				cursorRollbacks
			);

			// The job is not mapped: the next poll must return the SEL events again
			assertEquals("sel-10", namespace.getSourceCursor("${source::sel}"));
			// The rollbacks already ran: the check before the mapping runs none again
			assertTrue(cursorRollbacks.isEmpty());
			assertTrue(AbstractStrategy.skipMappingIfInterrupted(cursorRollbacks, TEST_CONNECTOR_ID, HOST_NAME));
			assertEquals("sel-10", namespace.getSourceCursor("${source::sel}"));
		} finally {
			Thread.interrupted();
		}
	}

	/**
	 * The globals of a persistent awk compute go back with the job: a later source that fails or an interrupt rolls
	 * them back, as it rolls back the cursors, so the next poll does not count the same entries twice.
	 */
	@Test
	void testPersistentAwkComputeRollsBackWithTheJob() throws Exception {
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		doReturn(true).when(extension).isValidConfiguration(any());
		doReturn(Set.of(SnmpTableSource.class)).when(extension).getSupportedSources();
		final AtomicReference<String> second = new AtomicReference<>("ok");
		doAnswer(invocation -> {
			final Source source = invocation.getArgument(0);
			if ("${source::b}".equals(source.getKey())) {
				switch (second.get()) {
					case "fail":
						return SourceResult.failed("boom");
					case "interrupt":
						Thread.currentThread().interrupt();
						break;
					default:
						break;
				}
			}
			return SourceResult.ofTable(SourceResult.csvToTable("x;1", ";"));
		}).when(extension).processSource(any(), anyString(), any());

		final SimpleStrategy strategy = SimpleStrategy.builder()
			.strategyTime(STRATEGY_TIME)
			.telemetryManager(telemetryManager)
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();
		final Supplier<List<Source>> sources = () -> List.of(
			SnmpTableSource.builder()
				.oid("1.3")
				.selectColumns(List.of("1"))
				.key("${source::a}")
				.computes(List.of(Awk.builder().script("{ n++ } END { print n }").persistent(true).build()))
				.build(),
			SnmpTableSource.builder().oid("1.3").selectColumns(List.of("1")).key("${source::b}").build()
		);

		strategy.processSourcesAndComputes(sources.get(), SIMPLE_JOB);
		assertEquals("1\n", namespace.getSourceResult("${source::a}").getText());

		// The second source fails: the job stops, and the compute is rolled back
		second.set("fail");
		assertThrows(SourceFailedException.class, () -> strategy.processSourcesAndComputes(sources.get(), SIMPLE_JOB));
		second.set("ok");
		strategy.processSourcesAndComputes(sources.get(), SIMPLE_JOB);
		assertEquals("2\n", namespace.getSourceResult("${source::a}").getText());

		// The job is interrupted: the same
		second.set("interrupt");
		try {
			strategy.processSourcesAndComputes(sources.get(), SIMPLE_JOB);
		} finally {
			Thread.interrupted();
		}
		second.set("ok");
		strategy.processSourcesAndComputes(sources.get(), SIMPLE_JOB);
		assertEquals("3\n", namespace.getSourceResult("${source::a}").getText());
	}

	/**
	 * A persistent source that gives nothing while it gave data before is retried from its globals before the poll:
	 * the retry does not count the poll twice.
	 */
	@Test
	void testPersistentSourceRetriedFromItsGlobalsBeforeThePoll() throws Exception {
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		telemetryManager.getHostConfiguration().setRetryDelay(0L);
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		doReturn(true).when(extension).isValidConfiguration(any());
		doReturn(Set.of(SnmpTableSource.class)).when(extension).getSupportedSources();
		// Like a persistent awk source: it counts its runs, and its first run of the second poll gives nothing
		final String script = "END { n++; print n }";
		final AtomicInteger runs = new AtomicInteger();
		doAnswer(_ -> {
			final String count = AwkExecutor.executeAwk(
				script,
				"",
				AwkExecutor.getUtilityEngine(),
				null,
				namespace.getAwkMemory("${source::a}", script, null)
			);
			return runs.incrementAndGet() == 2 ? SourceResult.empty() : SourceResult.ofTable(List.of(List.of(count.trim())));
		}).when(extension).processSource(any(), anyString(), any());

		final SimpleStrategy strategy = SimpleStrategy.builder()
			.strategyTime(STRATEGY_TIME)
			.telemetryManager(telemetryManager)
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();
		final Supplier<List<Source>> sources = () -> List.of(
			SnmpTableSource.builder().oid("1.3").selectColumns(List.of("1")).key("${source::a}").build()
		);

		strategy.processSourcesAndComputes(sources.get(), SIMPLE_JOB);
		assertEquals(List.of(List.of("1")), namespace.getSourceResult("${source::a}").getTable());
		strategy.processSourcesAndComputes(sources.get(), SIMPLE_JOB);
		assertEquals(3, runs.get());
		assertEquals(List.of(List.of("2")), namespace.getSourceResult("${source::a}").getTable());
	}

	@Test
	void testInterruptAfterTheLastSourceCheckRollsBackAtTheMappingCheck() throws Exception {
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		final ConnectorNamespace namespace = spy(ConnectorNamespace.builder().build());
		telemetryManager.getHostProperties().getConnectorNamespaces().put(TEST_CONNECTOR_ID, namespace);
		namespace.setSourceCursor("${source::sel}", "sel-10");

		final IProtocolExtension extension = mock(IProtocolExtension.class);
		doReturn(true).when(extension).isValidConfiguration(any());
		doReturn(Set.of(IpmiSelSource.class)).when(extension).getSupportedSources();
		doAnswer(_ -> {
			namespace.setSourceCursor("${source::sel}", "sel-20");
			return SourceResult.ofTable(SourceResult.csvToTable("event;1", ";"));
		}).when(extension).processSource(any(), anyString(), any());

		// The job deadline expires while the table of the last source is stored: after the last check of the sources
		doAnswer(invocation -> {
			Thread.currentThread().interrupt();
			return invocation.callRealMethod();
		}).when(namespace).addSourceResult(eq("${source::sel}"), any());

		final SimpleStrategy strategy = SimpleStrategy.builder()
			.strategyTime(STRATEGY_TIME)
			.telemetryManager(telemetryManager)
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();

		final List<Runnable> cursorRollbacks = new ArrayList<>();
		try {
			strategy.processSourcesAndComputes(
				List.of(IpmiSelSource.builder().key("${source::sel}").build()),
				null,
				JobInfo.builder()
					.hostname(HOST_NAME)
					.connectorId(TEST_CONNECTOR_ID)
					.jobName("discovery")
					.monitorType("enclosure")
					.build(),
				cursorRollbacks
			);

			// The sources ran to their end: their rollback is left to the caller
			assertTrue(Thread.currentThread().isInterrupted());
			assertEquals("sel-20", namespace.getSourceCursor("${source::sel}"));
			assertEquals(1, cursorRollbacks.size());

			// The check before the mapping skips it and rolls the cursor back in the same decision
			assertTrue(AbstractStrategy.skipMappingIfInterrupted(cursorRollbacks, TEST_CONNECTOR_ID, HOST_NAME));
			assertEquals("sel-10", namespace.getSourceCursor("${source::sel}"));
			assertTrue(cursorRollbacks.isEmpty());

			// A second check rolls back nothing more
			assertTrue(AbstractStrategy.skipMappingIfInterrupted(cursorRollbacks, TEST_CONNECTOR_ID, HOST_NAME));
			assertEquals("sel-10", namespace.getSourceCursor("${source::sel}"));
		} finally {
			Thread.interrupted();
		}
	}

	@Test
	void testMappingCheckWithoutInterruptKeepsTheCursors() {
		final AtomicInteger rollbacks = new AtomicInteger();
		final List<Runnable> cursorRollbacks = new ArrayList<>();
		cursorRollbacks.add(rollbacks::incrementAndGet);

		assertFalse(AbstractStrategy.skipMappingIfInterrupted(cursorRollbacks, TEST_CONNECTOR_ID, HOST_NAME));
		assertEquals(0, rollbacks.get());
		assertEquals(1, cursorRollbacks.size());
	}

	@Test
	void testInterruptedLastComputeStoresNoTable() throws Exception {
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		doReturn(true).when(extension).isValidConfiguration(any());
		doReturn(Set.of(HttpSource.class)).when(extension).getSupportedSources();
		doReturn(SourceResult.ofText("{\"a\":1}")).when(extension).processSource(any(), anyString(), any());

		// The job deadline expires during the last (and only) compute of the source
		final ClientsExecutor clientsExecutor = mock(ClientsExecutor.class);
		doAnswer(_ -> {
			Thread.currentThread().interrupt();
			return List.of(List.of("x", "1"));
		}).when(clientsExecutor).executeJson2Table(any(), any(), any());

		final HttpSource source = HttpSource.builder()
			.url("/x")
			.key("${source::a}")
			.computes(List.of(Json2Csv.builder().properties(List.of("a")).build()))
			.build();
		final SimpleStrategy strategy = SimpleStrategy.builder()
			.strategyTime(STRATEGY_TIME)
			.telemetryManager(telemetryManager)
			.clientsExecutor(clientsExecutor)
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();

		try {
			strategy.processSourcesAndComputes(
				List.of(source),
				JobInfo.builder()
					.hostname(HOST_NAME)
					.connectorId(TEST_CONNECTOR_ID)
					.jobName("simple")
					.monitorType("enclosure")
					.build()
			);

			// The half computed table is not stored: the namespace may be the next run's
			assertNull(
				telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID).getSourceResult("${source::a}")
			);
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
		}
	}

	@Test
	void testInterruptedDetectionSkipsRemainingCriteria() {
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		doReturn(true).when(extension).isValidConfiguration(any());
		doReturn(Set.of(SnmpGetCriterion.class)).when(extension).getSupportedCriteria();
		final AtomicInteger requests = new AtomicInteger();
		doAnswer(invocation -> {
			requests.incrementAndGet();
			Thread.currentThread().interrupt();
			return CriterionTestResult.success(invocation.getArgument(0), "ok");
		}).when(extension).processCriterion(any(), anyString(), any(), anyBoolean());

		final Connector connector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(TEST_CONNECTOR_ID)
					.detection(
						Detection.builder()
							.appliesTo(Set.of(DeviceKind.LINUX))
							.criteria(
								List.of(
									SnmpGetCriterion.builder().oid("1.3.1").build(),
									SnmpGetCriterion.builder().oid("1.3.2").build()
								)
							)
							.build()
					)
					.build()
			)
			.build();

		try {
			final ConnectorTestResult result = new ConnectorSelection(
				telemetryManager,
				new ClientsExecutor(telemetryManager),
				Set.of(TEST_CONNECTOR_ID),
				ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build()
			).runConnectorDetectionCriteria(connector, HOST_NAME);

			assertEquals(1, requests.get());
			// A detection cut short never matches
			assertFalse(result.isSuccess());
			assertEquals(2, result.getCriterionTestResults().size());
			assertTrue(Thread.currentThread().isInterrupted());

			// The only criterion reports a success, but the interrupt arrived while it was tested
			Thread.interrupted();
			connector.getConnectorIdentity()
				.getDetection()
				.setCriteria(List.of(SnmpGetCriterion.builder().oid("1.3.1").build()));
			final ConnectorTestResult lastCriterionResult = new ConnectorSelection(
				telemetryManager,
				new ClientsExecutor(telemetryManager),
				Set.of(TEST_CONNECTOR_ID),
				ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build()
			).runConnectorDetectionCriteria(connector, HOST_NAME);

			assertEquals(2, requests.get());
			assertFalse(lastCriterionResult.isSuccess());
			assertEquals(2, lastCriterionResult.getCriterionTestResults().size());
		} finally {
			Thread.interrupted();
		}
	}

	/**
	 * A strategy whose extension fails every HTTP source and answers every SNMP table source with one row.
	 *
	 * @param telemetryManager The telemetry manager
	 * @param extension        The mocked extension, configured here
	 * @param clientsExecutor  The clients executor
	 * @return the strategy
	 */
	private static SimpleStrategy newFailingHttpStrategy(
		final TelemetryManager telemetryManager,
		final IProtocolExtension extension,
		final ClientsExecutor clientsExecutor
	) {
		doReturn(true).when(extension).isValidConfiguration(any());
		doReturn(Set.of(HttpSource.class, SnmpTableSource.class)).when(extension).getSupportedSources();
		doReturn(SourceResult.failed("HTTP GET /x: status 401")).when(extension)
			.processSource(any(HttpSource.class), anyString(), any());
		doReturn(SourceResult.ofTable(SourceResult.csvToTable("b;1", ";"))).when(extension)
			.processSource(any(SnmpTableSource.class), anyString(), any());
		return SimpleStrategy.builder()
			.strategyTime(STRATEGY_TIME)
			.telemetryManager(telemetryManager)
			.clientsExecutor(clientsExecutor)
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();
	}

	private static final JobInfo SIMPLE_JOB = JobInfo.builder()
		.hostname(HOST_NAME)
		.connectorId(TEST_CONNECTOR_ID)
		.jobName("simple")
		.monitorType("enclosure")
		.build();

	@Test
	void testFailedSourceStopsTheJob() throws Exception {
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		final ClientsExecutor clientsExecutor = mock(ClientsExecutor.class);
		final SimpleStrategy strategy = newFailingHttpStrategy(telemetryManager, extension, clientsExecutor);
		final HttpSource failing = HttpSource.builder()
			.url("/x")
			.key("${source::a}")
			.computes(List.of(Json2Csv.builder().properties(List.of("a")).build()))
			.build();
		final AtomicBoolean rolledBack = new AtomicBoolean();
		final List<Runnable> cursorRollbacks = new ArrayList<>(List.of(() -> rolledBack.set(true)));

		final SourceFailedException failure = assertThrows(
			SourceFailedException.class,
			() -> strategy.processSourcesAndComputes(
				List.of(failing, SnmpTableSource.builder().oid("1.3").selectColumns(List.of("1")).key("${source::b}").build()),
				null,
				SIMPLE_JOB,
				cursorRollbacks
			)
		);

		// The error is thrown, the computes and the next source are skipped, the polled cursors are rolled back
		assertEquals("HTTP GET /x: status 401", failure.getMessage());
		verifyNoInteractions(clientsExecutor);
		verify(extension, never()).processSource(any(SnmpTableSource.class), anyString(), any());
		assertTrue(rolledBack.get());
		// The failure is stored, for the sources that read it
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);
		assertEquals(SourceResult.failed("HTTP GET /x: status 401"), namespace.getSourceResult("${source::a}"));
		// The skipped source fails too: another job reading it must not get its table of a former run
		final SourceResult skipped = namespace.getSourceResult("${source::b}");
		assertEquals(SourceResult.failed("Not executed: source ${source::a} failed: HTTP GET /x: status 401"), skipped);
		assertEquals(Set.of("${source::a}", "${source::b}"), namespace.getUnansweredSourceKeys());
	}

	@Test
	void testFailedSourceContinuesOnFailureWithTheEmptyResultOfItsType() throws Exception {
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		final SimpleStrategy strategy = newFailingHttpStrategy(
			telemetryManager,
			extension,
			new ClientsExecutor(telemetryManager)
		);
		final HttpSource failing = HttpSource.builder()
			.url("/x")
			.key("${source::a}")
			.continueOnFailure(true)
			.computes(List.of(Append.builder().value("default").build()))
			.build();

		strategy.processSourcesAndComputes(
			List.of(failing, SnmpTableSource.builder().oid("1.3").selectColumns(List.of("1")).key("${source::b}").build()),
			SIMPLE_JOB
		);

		// Today's behavior: the computes run on an empty text, the job goes on
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);
		assertEquals(SourceResult.ofText("default"), namespace.getSourceResult("${source::a}"));
		assertEquals(List.of(List.of("b", "1")), namespace.getSourceResult("${source::b}").getTable());
		// Not reliable for the removal of the monitors
		assertEquals(Set.of("${source::a}"), namespace.getUnansweredSourceKeys());
	}

	/**
	 * An awk compute whose script exits with a code other than 0 fails its source (#1672): the job stops with what
	 * the code means, or goes on with the empty result of the compute when the source continues on failure.
	 */
	@Test
	void testAwkComputeExitCodeFailsTheSource() throws Exception {
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		final SimpleStrategy strategy = newFailingHttpStrategy(
			telemetryManager,
			mock(IProtocolExtension.class),
			new ClientsExecutor(telemetryManager)
		);
		final SnmpTableSource source = SnmpTableSource.builder()
			.oid("1.3")
			.selectColumns(List.of("1"))
			.key("${source::b}")
			.computes(
				List.of(
					Awk.builder().script("$1 == \"b\" { exit 2 }").exitCodes(Map.of(2, "No sensor")).build(),
					Append.builder().value("default").build()
				)
			)
			.build();
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);

		assertEquals(
			"Awk compute: No sensor (exit code 2)",
			assertThrows(SourceFailedException.class, () -> strategy.processSourcesAndComputes(List.of(source), SIMPLE_JOB))
				.getMessage()
		);
		assertEquals(
			SourceResult.failed("Awk compute: No sensor (exit code 2)"),
			namespace.getSourceResult("${source::b}")
		);
		assertEquals(Set.of("${source::b}"), namespace.getUnansweredSourceKeys());

		// With continueOnFailure, the next compute runs on the empty text of the awk, and the source has not answered
		source.setContinueOnFailure(true);
		strategy.processSourcesAndComputes(List.of(source), SIMPLE_JOB);
		assertEquals(SourceResult.ofText("default"), namespace.getSourceResult("${source::b}"));
		assertEquals(Set.of("${source::b}"), namespace.getUnansweredSourceKeys());
	}

	/**
	 * A compute that throws fails its source like one that leaves a failed result: the exception never leaves the job,
	 * where the thread pool of the parallel jobs would drop it without a log (metricshub-enterprise#338).
	 */
	@Test
	void testComputeExceptionFailsTheSource() throws Exception {
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		final SimpleStrategy strategy = newFailingHttpStrategy(
			telemetryManager,
			mock(IProtocolExtension.class),
			new ClientsExecutor(telemetryManager)
		);
		final Divide throwing = spy(Divide.builder().column(1).value("2").build());
		doThrow(new IllegalStateException("bug")).when(throwing).copy();
		final SnmpTableSource source = SnmpTableSource.builder()
			.oid("1.3")
			.selectColumns(List.of("1"))
			.key("${source::b}")
			.computes(List.of(throwing))
			.build();
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);

		assertEquals(
			"${source::b} -> computes[0]: IllegalStateException: bug",
			assertThrows(SourceFailedException.class, () -> strategy.processSourcesAndComputes(List.of(source), SIMPLE_JOB))
				.getMessage()
		);
		assertEquals(Set.of("${source::b}"), namespace.getUnansweredSourceKeys());

		// With continueOnFailure, the job goes on with the empty result of the compute
		source.setContinueOnFailure(true);
		strategy.processSourcesAndComputes(List.of(source), SIMPLE_JOB);
		assertEquals(SourceResult.empty(), namespace.getSourceResult("${source::b}"));
	}

	@Test
	void testSourceThatSkippedAFailedEntryIsUnanswered() throws Exception {
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		final SimpleStrategy strategy = newFailingHttpStrategy(
			telemetryManager,
			extension,
			new ClientsExecutor(telemetryManager)
		);
		final SourceResult partial = SourceResult.ofTable(SourceResult.csvToTable("b;1", ";"));
		partial.setPartial(true);
		doReturn(partial).when(extension).processSource(any(SnmpTableSource.class), anyString(), any());

		strategy.processSourcesAndComputes(
			List.of(SnmpTableSource.builder().oid("1.3").selectColumns(List.of("1")).key("${source::b}").build()),
			SIMPLE_JOB
		);

		// Its rows are kept, but a missing row does not remove a monitor
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);
		assertEquals(List.of(List.of("b", "1")), namespace.getSourceResult("${source::b}").getTable());
		assertEquals(Set.of("${source::b}"), namespace.getUnansweredSourceKeys());
	}

	@Test
	void testSourceReadingAFailedSourceFails() throws Exception {
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);
		final SourceResult failed = SourceResult.failed("SNMP Table: 1.3: timeout");
		namespace.addSourceResult("${source::a}", failed);
		final CopySource copy = CopySource.builder().from("${source::a}").key("${source::b}").build();
		copy.setReferences(Set.of("${source::a}"));
		final SimpleStrategy strategy = SimpleStrategy.builder()
			.strategyTime(STRATEGY_TIME)
			.telemetryManager(telemetryManager)
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.empty())
			.build();

		assertEquals(
			"${source::a} failed: SNMP Table: 1.3: timeout",
			assertThrows(SourceFailedException.class, () -> strategy.processSourcesAndComputes(List.of(copy), SIMPLE_JOB))
				.getMessage()
		);
		assertTrue(namespace.getSourceResult("${source::b}").isFailed());

		// The same with continueOnFailure: the copy gives an empty table, the source that failed is not run again
		copy.setContinueOnFailure(true);
		strategy.processSourcesAndComputes(List.of(copy), SIMPLE_JOB);
		assertEquals(SourceResult.empty(), namespace.getSourceResult("${source::b}"));
	}

	@Test
	void testFailedTableFailsItsReadersUntilItsSourceAnswers() throws Exception {
		// A collect source that reads a discovery source: the collects of the cycles that follow a failed discovery run
		// at other strategy times
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		doReturn(true).when(extension).isValidConfiguration(any());
		doReturn(Set.of(HttpSource.class)).when(extension).getSupportedSources();
		doReturn(SourceResult.failed("HTTP GET /x: status 500"), SourceResult.ofText("x")).when(extension)
			.processSource(any(HttpSource.class), anyString(), any());
		final HttpSource discovery = HttpSource.builder().url("/x").key("${source::x}").build();
		final CopySource collect = CopySource.builder().from("${source::x}").key("${source::y}").build();
		collect.setReferences(Set.of("${source::x}"));
		final LongFunction<SimpleStrategy> run = time -> SimpleStrategy.builder()
			.strategyTime(time)
			.telemetryManager(telemetryManager)
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();

		assertThrows(
			SourceFailedException.class,
			() -> run.apply(STRATEGY_TIME).processSourcesAndComputes(List.of(discovery), SIMPLE_JOB)
		);
		for (long collectTime = STRATEGY_TIME + 1; collectTime < STRATEGY_TIME + 3; collectTime++) {
			final SimpleStrategy collectRun = run.apply(collectTime);
			assertEquals(
				"${source::x} failed: HTTP GET /x: status 500",
				assertThrows(
					SourceFailedException.class,
					() -> collectRun.processSourcesAndComputes(List.of(collect), SIMPLE_JOB)
				).getMessage()
			);
		}

		// The next discovery answers: the collect reads it again
		run.apply(STRATEGY_TIME + 3).processSourcesAndComputes(List.of(discovery), SIMPLE_JOB);
		run.apply(STRATEGY_TIME + 4).processSourcesAndComputes(List.of(collect), SIMPLE_JOB);
		assertEquals(SourceResult.ofText("x"), namespace.getSourceResult("${source::y}"));
	}

	private TelemetryManager newInterruptibleTelemetryManager() {
		return TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(HOST_ID)
					.hostname(HOST_NAME)
					.hostType(DeviceKind.LINUX)
					.sequential(true)
					.configurations(Map.of(TestConfiguration.class, TestConfiguration.builder().build()))
					.build()
			)
			.build();
	}

	@Test
	void testConnectorStatusCarriesThePortOfTheProtocolOfTheConnector() {
		final IConfiguration http = mock(TestConfiguration.class);
		doReturn(8000).when(http).getPort();
		final IConfiguration ssh = mock(LocalCommandTestConfiguration.class);
		doReturn(22).when(ssh).getPort();
		// WMI has no port; WinRM runs the commands of a remote Windows host before it
		final IConfiguration wmi = mock(IConfiguration.class);
		doReturn(null).when(wmi).getPort();
		final IConfiguration winrm = mock(SshTestConfiguration.class);
		doReturn(5985).when(winrm).getPort();
		final Map<String, IConfiguration> protocols = Map.of("http", http, "ssh", ssh, "wmi", wmi, "winrm", winrm);
		protocols.forEach((protocol, configuration) -> {
			doReturn(true).when(configuration).resolvesHostname();
			doReturn(true).when(configuration).isCorrespondingProtocol(protocol);
		});
		// WMI listed before WinRM: the extension manager still selects WinRM first
		final List<IProtocolExtension> extensions = List.of(
			extensionOf(http, Set.of(HttpSource.class), "http"),
			extensionOf(wmi, Set.of(CommandLineSource.class), "wmi"),
			extensionOf(winrm, Set.of(CommandLineSource.class), "winrm"),
			extensionOf(ssh, Set.of(CommandLineSource.class), "ssh")
		);

		final Source httpSource = HttpSource.builder().url("/x").build();
		final Source command = CommandLineSource.builder().commandLine("x").build();
		final Source localCommand = CommandLineSource.builder().commandLine("x").executeLocally(true).build();
		final ConnectorStore connectorStore = new ConnectorStore();
		for (final String connectorId : List.of("http", "ssh", "both", "local")) {
			final Connector connector = new Connector();
			connector.setConnectorIdentity(ConnectorIdentity.builder().compiledFilename(connectorId).build());
			final Map<String, Source> sources = new LinkedHashMap<>();
			if (!"ssh".equals(connectorId)) {
				sources.put("http", httpSource);
			}
			if ("local".equals(connectorId)) {
				sources.put("command", localCommand);
			}
			connector.getMonitors()
				.put("monitor", SimpleMonitorJob.simpleBuilder().simple(new Simple(sources, null, null)).build());
			if ("ssh".equals(connectorId) || "both".equals(connectorId)) {
				// The sources of beforeAll count too
				connector.getBeforeAll().put("command", command);
			}
			connectorStore.getStore().put(connectorId, connector);
		}
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations = new HashMap<>(
			Map.of(TestConfiguration.class, http, LocalCommandTestConfiguration.class, ssh, SshTestConfiguration.class, winrm)
		);
		configurations.put(IConfiguration.class, wmi);
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.connectorStore(connectorStore)
			.hostConfiguration(
				HostConfiguration.builder().hostId(HOST_ID).hostname(HOST_NAME).configurations(configurations).build()
			)
			.build();
		final SimpleStrategy strategy = SimpleStrategy.builder()
			.strategyTime(STRATEGY_TIME)
			.telemetryManager(telemetryManager)
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(extensions).build())
			.build();
		// One monitor: a port collected before is removed when there is none
		final Monitor monitor = Monitor.builder().type(CONNECTOR).build();
		final Function<String, String> port = connectorId -> {
			strategy.collectConnectorStatus(true, connectorId, monitor);
			return monitor.getMetric(CONNECTOR_STATUS_METRIC_KEY, StateSetMetric.class)
				.getAttributes()
				.get(MetricsHubConstants.SERVER_PORT_ATTRIBUTE);
		};

		assertEquals("8000", port.apply("http"));
		assertEquals("22", port.apply("ssh"));
		// Two ports: none tells the series of the connector
		assertNull(port.apply("both"));
		// A command with executeLocally runs on the collector, through no port
		assertEquals("8000", port.apply("local"));
		// The commands of localhost run locally, through no port
		telemetryManager.getHostProperties().setLocalhost(true);
		assertNull(port.apply("ssh"));
		assertEquals("8000", port.apply("both"));
		// The commands of a remote Windows host run through WinRM
		telemetryManager.getHostProperties().setLocalhost(false);
		telemetryManager.getHostConfiguration().setHostType(DeviceKind.WINDOWS);
		assertEquals("5985", port.apply("ssh"));
		assertNull(port.apply("both"));
		// On localhost, WinRM runs them too without ssh nor localCommand, but not those with executeLocally
		telemetryManager.getHostProperties().setLocalhost(true);
		configurations.remove(LocalCommandTestConfiguration.class);
		assertEquals("5985", port.apply("ssh"));
		assertEquals("8000", port.apply("local"));
		// WMI has no port, and runs no command of localhost
		configurations.remove(SshTestConfiguration.class);
		assertNull(port.apply("ssh"));
		assertEquals("8000", port.apply("both"));
	}

	/**
	 * @param configuration The only configuration the extension accepts
	 * @param sources       The sources it runs
	 * @param type          Its configuration type
	 * @return a protocol extension
	 */
	private static IProtocolExtension extensionOf(
		final IConfiguration configuration,
		final Set<Class<? extends Source>> sources,
		final String type
	) {
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		doReturn(sources).when(extension).getSupportedSources();
		doAnswer(invocation -> invocation.getArgument(0) == configuration).when(extension).isValidConfiguration(any());
		doReturn(true).when(extension).isSupportedConfigurationType(type);
		return extension;
	}

	private void assertConnectorStatus(
		final TelemetryManager telemetryManager,
		final String expectedMetricValue,
		final boolean expectedStatusOk,
		final int expectedConsecutiveFailures
	) {
		final Monitor connectorMonitor = telemetryManager.findMonitorByTypeAndId(
			KnownMonitorType.CONNECTOR.getKey(),
			String.format(CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), TEST_CONNECTOR_ID)
		);
		final StateSetMetric statusMetric = connectorMonitor.getMetric(CONNECTOR_STATUS_METRIC_KEY, StateSetMetric.class);
		final ConnectorNamespace connectorNamespace = telemetryManager.getHostProperties()
			.getConnectorNamespace(TEST_CONNECTOR_ID);

		assertEquals(expectedMetricValue, statusMetric.getValue());
		assertEquals(expectedStatusOk, connectorNamespace.isStatusOk());
		assertEquals(expectedConsecutiveFailures, connectorNamespace.getConsecutiveDetectionFailures());
	}

	@Test
	void testCancelledToolRollsBackTheCursorsOfItsSources() throws Exception {
		final ConnectorStore connectorStore = new ConnectorStore(
			Paths.get("src", "test", "resources", "test-files", "strategy", "tool")
		);
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.connectorStore(connectorStore)
			.hostConfiguration(
				HostConfiguration.builder().hostId("host-01").hostname("host-01").hostType(DeviceKind.LINUX).build()
			)
			.build();
		MonitorFactory.builder()
			.telemetryManager(telemetryManager)
			.discoveryTime(System.currentTimeMillis())
			.keys(new HashSet<>(Set.of(MetricsHubConstants.HOST_NAME)))
			.build()
			.createEndpointHostMonitor();
		final ToolStrategy strategy = spy(
			ToolStrategy.builder()
				.telemetryManager(telemetryManager)
				.strategyTime(System.currentTimeMillis())
				.clientsExecutor(new ClientsExecutor(telemetryManager))
				.extensionManager(ExtensionManager.empty())
				.connector(connectorStore.getStore().get("TestConnectorWithTool"))
				.toolName("listThings")
				.arguments(Map.of("owner", "me"))
				.build()
		);
		final AtomicBoolean rolledBack = new AtomicBoolean();
		// The tool polls an incremental source, then is cancelled once its sources passed their last check
		doAnswer(invocation -> {
			final Object answered = invocation.callRealMethod();
			invocation.<List<Runnable>>getArgument(3).add(() -> rolledBack.set(true));
			Thread.currentThread().interrupt();
			return answered;
		}).when(strategy).processSourcesAndComputes(any(), any(), any(), any());

		try {
			strategy.run();
		} finally {
			Thread.interrupted();
		}

		// Its rows are not returned: the next call must poll them again
		assertTrue(strategy.getResult().isEmpty());
		assertTrue(rolledBack.get());
	}

	@Test
	void testIncrementalSourceIsNotRetriedWhenItGivesNothing() throws Exception {
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);
		namespace.addSourceResult("${source::sel}", SourceResult.ofTable(SourceResult.csvToTable("event;1", ";")));
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		doReturn(true).when(extension).isValidConfiguration(any());
		doReturn(Set.of(IpmiSelSource.class)).when(extension).getSupportedSources();
		doReturn(SourceResult.empty()).when(extension).processSource(any(), anyString(), any());
		final SimpleStrategy strategy = SimpleStrategy.builder()
			.strategyTime(STRATEGY_TIME)
			.telemetryManager(telemetryManager)
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();

		strategy.processSourcesAndComputes(List.of(IpmiSelSource.builder().key("${source::sel}").build()), SIMPLE_JOB);

		// Nothing new is not an error: a retry would lose what the first attempt read
		verify(extension).processSource(any(), anyString(), any());
	}

	@Test
	void testReadFileLogPollIsRolledBackWhenItsJobFails(@TempDir final Path directory) throws Exception {
		final Path file = directory.resolve("app.log");
		Files.writeString(file, "a\n");
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		telemetryManager.getHostProperties().setLocalhost(true);
		final SimpleStrategy strategy = newFailingHttpStrategy(
			telemetryManager,
			mock(IProtocolExtension.class),
			new ClientsExecutor(telemetryManager)
		);
		final ReadFileSource lines = ReadFileSource.builder()
			.path(file.toString())
			.log(true)
			.key("${source::lines}")
			.build();
		final HttpSource failing = HttpSource.builder().url("/x").key("${source::a}").build();
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);

		// The first poll starts at the end of the file
		telemetryManager.setStrategyTime(1000L);
		strategy.processSourcesAndComputes(List.of(lines), SIMPLE_JOB);
		final Map<String, FileCursor> before = Map.copyOf(namespace.getFileCursors("${source::lines}"));
		assertEquals(2, before.values().iterator().next().offset());

		// A poll that reads a new line, then its job fails: the cursor and the poll marker go back
		Files.writeString(file, "a\nb\n");
		telemetryManager.setStrategyTime(2000L);
		assertThrows(
			SourceFailedException.class,
			() -> strategy.processSourcesAndComputes(List.of(lines, failing), SIMPLE_JOB)
		);
		assertEquals(before, namespace.getFileCursors("${source::lines}"));
		assertEquals(new PollTimes(1000L, null, 1000L), namespace.getPollTimes("${source::lines}"));

		// The next poll reads the line again
		telemetryManager.setStrategyTime(3000L);
		strategy.processSourcesAndComputes(List.of(lines), SIMPLE_JOB);
		assertEquals("b\n", namespace.getSourceResult("${source::lines}").getText());
	}

	@Test
	void testReadFileLogSkippedForAFailedReferenceDoesNotPoll(@TempDir final Path directory) throws Exception {
		final Path file = directory.resolve("app.log");
		Files.writeString(file, "old\n");
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		telemetryManager.getHostProperties().setLocalhost(true);
		final SimpleStrategy strategy = newFailingHttpStrategy(
			telemetryManager,
			mock(IProtocolExtension.class),
			new ClientsExecutor(telemetryManager)
		);
		final ReadFileSource lines = ReadFileSource.builder()
			.path("$1")
			.log(true)
			.continueOnFailure(true)
			.key("${source::lines}")
			.executeForEachEntryOf(ExecuteForEachEntryOf.builder().source("${source::files}").build())
			.build();
		lines.setReferences(Set.of("${source::files}"));
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);

		// The listing failed: the readFile source does not run, and does not poll
		namespace.addSourceResult("${source::files}", SourceResult.failed("No connection"));
		telemetryManager.setStrategyTime(1000L);
		strategy.processSourcesAndComputes(List.of(lines), SIMPLE_JOB);
		assertNull(namespace.getPollTimes("${source::lines}"));

		// The listing answers again: the first poll starts at the end of the file
		namespace.addSourceResult("${source::files}", SourceResult.ofTable(SourceResult.csvToTable(file.toString(), ";")));
		telemetryManager.setStrategyTime(2000L);
		strategy.processSourcesAndComputes(List.of(lines), SIMPLE_JOB);
		assertEquals("", namespace.getSourceResult("${source::lines}").getText());
		assertEquals(4, namespace.getFileCursors("${source::lines}").values().iterator().next().offset());
	}

	@Test
	void testReadFileLogSkippedByTheForceSerializationLockDoesNotPoll(@TempDir final Path directory) throws Exception {
		final Path file = directory.resolve("app.log");
		Files.writeString(file, "old\n");
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		telemetryManager.getHostProperties().setLocalhost(true);
		final SimpleStrategy strategy = newFailingHttpStrategy(
			telemetryManager,
			mock(IProtocolExtension.class),
			new ClientsExecutor(telemetryManager)
		);
		final ReadFileSource lines = ReadFileSource.builder()
			.path(file.toString())
			.log(true)
			.forceSerialization(true)
			.continueOnFailure(true)
			.key("${source::lines}")
			.build();
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);

		// The lock is not available: the source does not run, and does not poll
		try (MockedStatic<ForceSerializationHelper> helper = mockStatic(ForceSerializationHelper.class)) {
			helper.when(
				() -> ForceSerializationHelper.forceSerialization(
					any(),
					any(TelemetryManager.class),
					anyString(),
					any(),
					anyString(),
					any()
				)
			).thenAnswer(invocation -> invocation.getArgument(5));
			telemetryManager.setStrategyTime(1000L);
			strategy.processSourcesAndComputes(List.of(lines), SIMPLE_JOB);
		}
		assertNull(namespace.getPollTimes("${source::lines}"));

		// The lock is available: the first poll starts at the end of the file
		telemetryManager.setStrategyTime(2000L);
		strategy.processSourcesAndComputes(List.of(lines), SIMPLE_JOB);
		assertEquals("", namespace.getSourceResult("${source::lines}").getText());
		assertEquals(4, namespace.getFileCursors("${source::lines}").values().iterator().next().offset());
	}

	@Test
	void testReadFileLogEntriesOfAStrategyRunOutsideTheTelemetryManagerAreOnePoll(@TempDir final Path directory)
		throws Exception {
		Files.writeString(directory.resolve("a.log"), "old\n");
		Files.writeString(directory.resolve("b.log"), "old\n");
		// No strategy time in the telemetry manager: the strategy runs on its own, like a connector tool
		final TelemetryManager telemetryManager = newInterruptibleTelemetryManager();
		telemetryManager.getHostProperties().setLocalhost(true);
		final SimpleStrategy strategy = newFailingHttpStrategy(
			telemetryManager,
			mock(IProtocolExtension.class),
			new ClientsExecutor(telemetryManager)
		);
		final ListFilesSource files = ListFilesSource.builder()
			.path(new LinkedHashSet<>(List.of(directory + File.separator + "*.log")))
			.key("${source::files}")
			.build();
		final ReadFileSource lines = ReadFileSource.builder()
			.path("$1")
			.log(true)
			.key("${source::lines}")
			.executeForEachEntryOf(ExecuteForEachEntryOf.builder().source("${source::files}").build())
			.build();

		// Both files start at their end: their entries are the first poll, at the time of the strategy
		strategy.processSourcesAndComputes(List.of(files, lines), SIMPLE_JOB);
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(TEST_CONNECTOR_ID);
		assertEquals("", namespace.getSourceResult("${source::lines}").getText());
		assertEquals(new PollTimes(STRATEGY_TIME, null, STRATEGY_TIME), namespace.getPollTimes("${source::lines}"));
	}

	@Test
	void testFormatSourceResultLogsTheContentOfAFileOnDemandOnly() {
		assertTrue(new ReadFileSource().isResultLoggedOnDemand());
		assertFalse(new ListFilesSource().isResultLoggedOnDemand());
		assertFalse(new HttpSource().isResultLoggedOnDemand());

		final String header = "Hostname host - End of source [ReadFileSource key] for connector [connector].\n";
		final SourceResult text = SourceResult.ofText("secret line");
		assertEquals(
			header,
			AbstractStrategy.formatSourceResult("source", "ReadFileSource", "key", "connector", text, "host", false)
		);
		assertEquals(
			header + "Raw result:\nsecret line\n",
			AbstractStrategy.formatSourceResult("source", "ReadFileSource", "key", "connector", text, "host", true)
		);
		final String table = AbstractStrategy.formatSourceResult(
			"source",
			"ReadFileSource",
			"key",
			"connector",
			SourceResult.ofTable(List.of(List.of("cell"))),
			"host",
			true
		);
		assertTrue(table.startsWith(header + "Table result:\n"));
		assertTrue(table.contains("cell"));
		assertEquals(
			header + "Table result:\n<empty>\n",
			AbstractStrategy.formatSourceResult(
				"source",
				"ReadFileSource",
				"key",
				"connector",
				SourceResult.empty(),
				"host",
				true
			)
		);
	}
}
