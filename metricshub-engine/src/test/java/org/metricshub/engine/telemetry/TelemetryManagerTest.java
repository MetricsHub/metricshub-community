package org.metricshub.engine.telemetry;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.KnownMonitorType.CONNECTOR;
import static org.metricshub.engine.common.helpers.KnownMonitorType.DISK_CONTROLLER;
import static org.metricshub.engine.common.helpers.KnownMonitorType.HOST;
import static org.metricshub.engine.common.helpers.KnownMonitorType.LOGICAL_DISK;
import static org.metricshub.engine.common.helpers.KnownMonitorType.PHYSICAL_DISK;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.IS_ENDPOINT;
import static org.metricshub.engine.constants.Constants.HOST_ID;
import static org.metricshub.engine.constants.Constants.HOST_NAME;
import static org.metricshub.engine.strategy.AbstractStrategy.CONNECTOR_ID_FORMAT;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.helpers.MetricsHubConstants;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.LocalCommandTestConfiguration;
import org.metricshub.engine.configuration.SshTestConfiguration;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.identity.criterion.SnmpCriterion;
import org.metricshub.engine.connector.model.identity.criterion.SnmpGetCriterion;
import org.metricshub.engine.connector.model.identity.criterion.SnmpGetNextCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpGetSource;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpTableSource;
import org.metricshub.engine.connector.model.monitor.task.source.compute.KeepOnlyMatchingLines;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Multiply;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.extension.TestConfiguration;
import org.metricshub.engine.strategy.IStrategy;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.discovery.DiscoveryStrategy;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.utils.MappingFunctions;
import org.metricshub.engine.telemetry.metric.NumberMetric;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TelemetryManagerTest {

	private static final Path YAML_TEST_PATH = Paths.get(
		"src",
		"test",
		"resources",
		"test-files",
		"strategy",
		"discovery"
	);
	private static final String AAC_CONNECTOR_ID = "AAC";

	@Mock
	private ClientsExecutor clientsExecutorMock;

	@Mock
	private IProtocolExtension protocolExtensionMock;

	static Long strategyTime = new Date().getTime();

	@Test
	void testRunStartsNoStrategyWhenInterrupted() {
		final AtomicBoolean ran = new AtomicBoolean();
		final IStrategy strategy = new IStrategy() {
			@Override
			public void run() {
				ran.set(true);
			}

			@Override
			public long getStrategyTimeout() {
				return 10;
			}

			@Override
			public Long getStrategyTime() {
				return strategyTime;
			}
		};
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(HostConfiguration.builder().hostId(HOST_ID).hostname(HOST_NAME).build())
			.build();

		// Cancelled (a reload): the strategy would run on a new thread that does not inherit the interrupt
		Thread.currentThread().interrupt();
		try {
			telemetryManager.run(strategy);

			assertFalse(ran.get());
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
		}
	}

	@Test
	void testRun() throws Exception {
		// Create host and connector monitors and set them in the telemetry manager
		final Monitor hostMonitor = Monitor.builder().type(HOST.getKey()).build();
		final Monitor connectorMonitor = Monitor.builder().type(CONNECTOR.getKey()).build();
		final Map<String, Map<String, Monitor>> monitors = new HashMap<>(
			Map.of(
				HOST.getKey(),
				Map.of("anyMonitorId", hostMonitor),
				CONNECTOR.getKey(),
				Map.of(String.format(CONNECTOR_ID_FORMAT, CONNECTOR.getKey(), AAC_CONNECTOR_ID), connectorMonitor)
			)
		);

		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(protocolExtensionMock))
			.build();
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
		hostMonitor.getAttributes().put(IS_ENDPOINT, "true");
		hostMonitor.setIsEndpoint(true);
		connectorMonitor.getAttributes().put("id", AAC_CONNECTOR_ID);
		// Create the connector store
		final ConnectorStore connectorStore = new ConnectorStore(YAML_TEST_PATH);
		telemetryManager.setConnectorStore(connectorStore);

		doReturn(true).when(protocolExtensionMock).isValidConfiguration(snmpConfig);
		doReturn(Set.of(SnmpGetSource.class, SnmpTableSource.class)).when(protocolExtensionMock).getSupportedSources();
		doReturn(Set.of(SnmpGetNextCriterion.class, SnmpGetCriterion.class)).when(protocolExtensionMock)
			.getSupportedCriteria();

		final SnmpCriterion snmpCriterion = SnmpGetNextCriterion.builder()
			.oid("1.3.6.1.4.1.795.10.1.1.3.1.1")
			.type("snmpGetNext")
			.build();

		// Mock detection criteria result
		doReturn(CriterionTestResult.success(snmpCriterion, "1.3.6.1.4.1.795.10.1.1.3.1.1.0	ASN_OCTET_STR	Test")).when(
			protocolExtensionMock
		).processCriterion(eq(snmpCriterion), anyString(), any(TelemetryManager.class), anyBoolean());
		// Mock Disk Controller Source
		final SnmpTableSource diskControllerSource = SnmpTableSource.builder()
			.oid("1.3.6.1.4.1.795.10.1.1.3.1")
			.selectColumns(List.of("ID", "1", "3", "7", "8"))
			.type("snmpTable")
			.key("${source::monitors.disk_controller.discovery.sources.source(1)}")
			.build();
		// Mock source table information for disk controller
		doReturn(SourceResult.ofTable(SourceResult.csvToTable("controller-1;1;Adaptec1;bios53v2;firmware32", ";"))).when(
			protocolExtensionMock
		).processSource(eq(diskControllerSource), anyString(), any(TelemetryManager.class));
		// Mock Physical Disk Source
		final SnmpTableSource physicalDiskSource = SnmpTableSource.builder()
			.oid("1.3.6.1.4.1.795.10.1.1.5.1")
			.selectColumns(List.of("ID", "2", "6", "7", "8", "10", "11"))
			.type("snmpTable")
			.key("${source::monitors.physical_disk.discovery.sources.source(1)}")
			.computes(
				List.of(
					KeepOnlyMatchingLines.builder().column(3).valueList(List.of("0")).type("keepOnlyMatchingLines").build(),
					Multiply.builder().column(6).value("$7").type("multiply").build()
				)
			)
			.build();
		// Mock source table information for physical_disk
		doReturn(SourceResult.ofTable(SourceResult.csvToTable("disk-1;1;0;vendor-1;5;500000;512", ";"))).when(
			protocolExtensionMock
		).processSource(eq(physicalDiskSource), anyString(), any(TelemetryManager.class));

		// Mock Logical Disk Source
		final SnmpTableSource logicalDiskSource = SnmpTableSource.builder()
			.oid("1.3.6.1.4.1.795.10.1.1.4.1")
			.selectColumns(List.of("ID", "2", "4", "6"))
			.type("snmpTable")
			.key("${source::monitors.logical_disk.discovery.sources.source(1)}")
			.computes(List.of(Multiply.builder().column(3).value("1048576").type("multiply").build()))
			.build();
		// Mock source table information for logical_disk
		doReturn(SourceResult.ofTable(SourceResult.csvToTable("logical-disk-1;1;500;RAID-5", ";"))).when(
			protocolExtensionMock
		).processSource(eq(logicalDiskSource), anyString(), any(TelemetryManager.class));

		// Call DiscoveryStrategy to discover the monitors
		assertDoesNotThrow(
			() -> telemetryManager.run(
				new DiscoveryStrategy(telemetryManager, System.currentTimeMillis(), clientsExecutorMock, extensionManager)
			)
		);

		// Check discovered monitors
		final Map<String, Map<String, Monitor>> discoveredMonitors = telemetryManager.getMonitors();
		assertEquals(5, discoveredMonitors.size());
		assertEquals(1, discoveredMonitors.get(HOST.getKey()).size());
		assertEquals(1, discoveredMonitors.get(CONNECTOR.getKey()).size());
		assertEquals(1, discoveredMonitors.get(DISK_CONTROLLER.getKey()).size());
		assertEquals(1, discoveredMonitors.get(PHYSICAL_DISK.getKey()).size());
		assertEquals(1, discoveredMonitors.get(LOGICAL_DISK.getKey()).size());

		// Check discovered monitors order
		final Set<String> expectedOrder = Set.of(
			HOST.getKey(),
			DISK_CONTROLLER.getKey(),
			CONNECTOR.getKey(),
			LOGICAL_DISK.getKey(),
			PHYSICAL_DISK.getKey()
		);
		assertEquals(expectedOrder, discoveredMonitors.keySet());
	}

	@Test
	void testRemoveMonitorsNotDiscoveredAt() {
		final long discoveryTime = strategyTime;
		final Monitor stale = buildMonitor(AAC_CONNECTOR_ID, discoveryTime - 1);
		final Monitor refreshed = buildMonitor(AAC_CONNECTOR_ID, discoveryTime);
		final NumberMetric refreshedMetric = NumberMetric.builder().value(1.0).build();
		refreshed.addMetric("hw.status", refreshedMetric);
		final Monitor endpoint = buildMonitor(AAC_CONNECTOR_ID, discoveryTime - 1);
		endpoint.setIsEndpoint(true);

		final Map<String, Monitor> physicalDisks = new HashMap<>(
			Map.of(
				"stale",
				stale,
				"refreshed",
				refreshed,
				"newer",
				buildMonitor(AAC_CONNECTOR_ID, discoveryTime + 1),
				"neverDiscovered",
				buildMonitor(AAC_CONNECTOR_ID, null),
				"otherConnector",
				buildMonitor("OtherConnector", discoveryTime - 1),
				"endpoint",
				endpoint
			)
		);
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.monitors(
				new HashMap<>(
					Map.of(
						PHYSICAL_DISK.getKey(),
						physicalDisks,
						DISK_CONTROLLER.getKey(),
						Map.of("stale", buildMonitor(AAC_CONNECTOR_ID, discoveryTime - 1))
					)
				)
			)
			.build();

		// A lock-free reader iterating the physical disks during the removal
		final Iterator<Monitor> physicalDisksIterator = physicalDisks.values().iterator();
		physicalDisksIterator.next();

		assertEquals(
			1,
			telemetryManager.removeMonitorsNotDiscoveredAt(PHYSICAL_DISK.getKey(), AAC_CONNECTOR_ID, discoveryTime)
		);

		// Copy-on-write: the previous map is left untouched and its reader completes
		assertDoesNotThrow(() -> physicalDisksIterator.forEachRemaining(_ -> {}));
		assertEquals(6, physicalDisks.size());

		// Only the stale monitor of the connector is removed, the other monitors are the same instances
		final Map<String, Monitor> keptPhysicalDisks = telemetryManager.getMonitors().get(PHYSICAL_DISK.getKey());
		assertEquals(
			Set.of("refreshed", "newer", "neverDiscovered", "otherConnector", "endpoint"),
			keptPhysicalDisks.keySet()
		);
		assertSame(refreshed, keptPhysicalDisks.get("refreshed"));
		assertSame(refreshedMetric, keptPhysicalDisks.get("refreshed").getMetric("hw.status"));
		assertSame(endpoint, keptPhysicalDisks.get("endpoint"));
		assertInstanceOf(ConcurrentHashMap.class, keptPhysicalDisks);

		// The other types are untouched
		assertEquals(Set.of("stale"), telemetryManager.getMonitors().get(DISK_CONTROLLER.getKey()).keySet());

		// No match: nothing is removed and the map is not replaced
		assertEquals(
			0,
			telemetryManager.removeMonitorsNotDiscoveredAt(PHYSICAL_DISK.getKey(), AAC_CONNECTOR_ID, discoveryTime)
		);
		assertSame(keptPhysicalDisks, telemetryManager.getMonitors().get(PHYSICAL_DISK.getKey()));
		assertEquals(0, telemetryManager.removeMonitorsNotDiscoveredAt("unknown", AAC_CONNECTOR_ID, discoveryTime));

		// Immutable map: its last monitor is removed and the monitor type is kept with an empty map
		assertEquals(
			1,
			telemetryManager.removeMonitorsNotDiscoveredAt(DISK_CONTROLLER.getKey(), AAC_CONNECTOR_ID, discoveryTime)
		);
		assertEquals(Map.of(), telemetryManager.getMonitors().get(DISK_CONTROLLER.getKey()));
	}

	@Test
	void testLookupWhileMonitorsOfTheSameTypeAreAdded() {
		final TelemetryManager telemetryManager = new TelemetryManager();
		final AtomicBoolean added = new AtomicBoolean();
		// The first attribute read of the lookup adds a disk controller, as a parallel monitor job does
		for (int i = 1; i <= 3; i++) {
			final Map<String, String> attributes = new HashMap<>() {
				@Override
				public String get(final Object key) {
					if (added.compareAndSet(false, true)) {
						telemetryManager.addNewMonitor(Monitor.builder().build(), DISK_CONTROLLER.getKey(), "added");
					}
					return super.get(key);
				}
			};
			attributes.put("controller_number", String.valueOf(i));
			attributes.put("id", "controller-" + i);
			telemetryManager.addNewMonitor(
				Monitor.builder().attributes(attributes).build(),
				DISK_CONTROLLER.getKey(),
				"controller-" + i
			);
		}

		final Monitor found = MappingFunctions.findMonitor(
			telemetryManager.findMonitorsByType(DISK_CONTROLLER.getKey()),
			"controller_number",
			"3"
		);

		assertEquals("controller-3", found.getAttributes().get("id"));
		assertTrue(added.get());
		assertEquals(4, telemetryManager.findMonitorsByType(DISK_CONTROLLER.getKey()).size());
	}

	@Test
	void testReadMonitorTypesWhileANewTypeIsAdded() {
		final TelemetryManager telemetryManager = new TelemetryManager();
		telemetryManager.addNewMonitor(Monitor.builder().build(), DISK_CONTROLLER.getKey(), "controller-1");
		telemetryManager.addNewMonitor(Monitor.builder().build(), PHYSICAL_DISK.getKey(), "disk-1");

		// A reader iterates the types while a parallel monitor job adds the first monitor of new types
		final Iterator<Map<String, Monitor>> types = telemetryManager.getMonitors().values().iterator();
		types.next();
		for (int i = 0; i < 30; i++) {
			telemetryManager.addNewMonitor(Monitor.builder().build(), "type" + i, "monitor-" + i);
		}

		assertDoesNotThrow(() -> types.forEachRemaining(_ -> {}));
		assertEquals(Set.of("controller-1"), telemetryManager.findMonitorsByType(DISK_CONTROLLER.getKey()).keySet());
	}

	/**
	 * Build a monitor produced by the given connector.
	 *
	 * @param connectorId   The connector identifier
	 * @param discoveryTime The discovery time of the monitor
	 * @return a new {@link Monitor}
	 */
	private static Monitor buildMonitor(final String connectorId, final Long discoveryTime) {
		return Monitor.builder()
			.attributes(new HashMap<>(Map.of(MetricsHubConstants.MONITOR_ATTRIBUTE_CONNECTOR_ID, connectorId)))
			.discoveryTime(discoveryTime)
			.build();
	}

	@Test
	void testGetHostname() {
		// Create two configurations, with a different hostname each.
		LocalCommandTestConfiguration localCommandConfiguration = LocalCommandTestConfiguration.builder()
			.hostname("LocalCommandHostname")
			.build();
		SshTestConfiguration sshConfiguration = SshTestConfiguration.builder().hostname("SshHostname").build();
		// Inject the configurations in the hostConfiguration
		HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname("TelemetryManagerHostname")
			.configurations(
				Map.of(
					LocalCommandTestConfiguration.class,
					localCommandConfiguration,
					SshTestConfiguration.class,
					sshConfiguration
				)
			)
			.build();
		TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		// Test that the order is maintained
		assertEquals(
			"SshHostname",
			telemetryManager.getHostname(List.of(SshTestConfiguration.class, LocalCommandTestConfiguration.class))
		);
		assertEquals(
			"LocalCommandHostname",
			telemetryManager.getHostname(List.of(LocalCommandTestConfiguration.class, SshTestConfiguration.class))
		);
		assertEquals("TelemetryManagerHostname", telemetryManager.getHostname(List.of()));
	}
}
