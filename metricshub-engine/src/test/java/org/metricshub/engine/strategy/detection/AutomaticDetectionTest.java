package org.metricshub.engine.strategy.detection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.DEFAULT_KEYS;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.MONITOR_ATTRIBUTE_ID;
import static org.metricshub.engine.constants.Constants.CONNECTOR;
import static org.metricshub.engine.constants.Constants.DETECTION_FOLDER;
import static org.metricshub.engine.constants.Constants.LOCALHOST;
import static org.metricshub.engine.constants.Constants.STRATEGY_TIME;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.when;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.helpers.KnownMonitorType;
import org.metricshub.engine.configuration.AdditionalConnector;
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
import org.metricshub.engine.connector.model.monitor.MonitorJob;
import org.metricshub.engine.connector.model.monitor.StandardMonitorJob;
import org.metricshub.engine.connector.model.monitor.task.Discovery;
import org.metricshub.engine.connector.model.monitor.task.Mapping;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpSource;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.extension.TestConfiguration;
import org.metricshub.engine.strategy.detection.ConnectorStagingManager.StagedConnectorIdentifiers;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;

class AutomaticDetectionTest {

	private static final String COLUMN_1_REF = "$1";
	private static final String CONNECTOR_LAST_RESORT_ENCLOSURE_ID = "connectorLastResortEnclosure";
	private static final String CONNECTOR_LAST_RESORT_DISK_CONTROLLER_1_ID = "connectorLastResortDiskController1";
	private static final String CONNECTOR_LAST_RESORT_DISK_CONTROLLER_2_ID = "connectorLastResortDiskController2";
	private static final String CONNECTOR_REGULAR_ENCLOSURE_ID = "connectorRegularEnclosure";
	private static final String CONNECTOR_LAST_RESORT_DISK_CONTROLLER_ID = "connectorLastResortDiskController";
	private static final String CONNECTOR_LAST_RESORT_GPU_ID = "connectorLastResortGpu";

	@Test
	void testRunNull() {
		final TelemetryManager telemetryManager = new TelemetryManager();
		final Set<String> emptySet = Collections.emptySet();
		final ClientsExecutor clientsExecutor = new ClientsExecutor(telemetryManager);
		// The extension manager is empty because it is not involved in this test
		final ExtensionManager extensionManager = ExtensionManager.empty();
		assertThrows(
			IllegalArgumentException.class,
			() -> new AutomaticDetection(null, clientsExecutor, emptySet, extensionManager)
		);
		assertThrows(
			IllegalArgumentException.class,
			() -> new AutomaticDetection(telemetryManager, null, emptySet, extensionManager)
		);
		assertThrows(
			IllegalArgumentException.class,
			() -> new AutomaticDetection(telemetryManager, clientsExecutor, null, extensionManager)
		);
		assertThrows(
			IllegalArgumentException.class,
			() -> new AutomaticDetection(telemetryManager, clientsExecutor, emptySet, null)
		);
	}

	@Test
	void testRunEmptyTelemetryManager() {
		final TelemetryManager telemetryManager = new TelemetryManager();
		final ClientsExecutor clientsExecutor = new ClientsExecutor(telemetryManager);
		assertEquals(
			Collections.emptyList(),
			new AutomaticDetection(telemetryManager, clientsExecutor, Collections.emptySet(), ExtensionManager.empty()).run()
		);
	}

	@Test
	void testRunExcludeAllConnectorsFiltering() {
		final Map<String, Map<String, Monitor>> monitors = new HashMap<>();
		final HostProperties hostProperties = new HostProperties();
		hostProperties.setLocalhost(true);

		final Set<String> connectors = new HashSet<>();
		connectors.add("-" + CONNECTOR);
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations = new HashMap<>();
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname(LOCALHOST)
			.hostId("hostId")
			.hostType(DeviceKind.WINDOWS)
			.resolveHostnameToFqdn(false)
			.connectors(connectors)
			.configurations(configurations)
			.retryDelay(0)
			.build();
		final File store = new File(DETECTION_FOLDER);
		final Path storePath = store.toPath();
		final ConnectorStore connectorStore = new ConnectorStore(storePath);
		connectorStore.getStore().put(CONNECTOR, new Connector());
		final TelemetryManager telemetryManager = new TelemetryManager(
			monitors,
			hostProperties,
			hostConfiguration,
			connectorStore,
			STRATEGY_TIME,
			null,
			null,
			false
		);
		final ClientsExecutor clientsExecutor = new ClientsExecutor(telemetryManager);
		final StagedConnectorIdentifiers stagedConnectorIdentifiers = new ConnectorStagingManager(LOCALHOST).stage(
			connectorStore,
			connectors
		);
		assertEquals(
			new ArrayList<>(),
			new AutomaticDetection(
				telemetryManager,
				clientsExecutor,
				stagedConnectorIdentifiers.getAutoDetectionConnectorIds(),
				ExtensionManager.empty()
			).run()
		);
	}

	@Test
	void testRunAutoDetectionFiltering() {
		final Map<String, Map<String, Monitor>> monitors = new HashMap<>();
		final HostProperties hostProperties = new HostProperties();
		hostProperties.setLocalhost(true);

		final Set<String> connectors = new HashSet<>();
		connectors.add(CONNECTOR);
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations = new HashMap<>();
		configurations.put(TestConfiguration.class, new TestConfiguration());
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname(LOCALHOST)
			.hostId("hostId")
			.hostType(DeviceKind.WINDOWS)
			.resolveHostnameToFqdn(false)
			.connectors(connectors)
			.configurations(configurations)
			.retryDelay(0)
			.build();

		final File store = new File(DETECTION_FOLDER);
		final Path storePath = store.toPath();

		final Detection detection = new Detection();
		// Disable Auto detection
		detection.setDisableAutoDetection(true);
		detection.setAppliesTo(Set.of(DeviceKind.WINDOWS));

		final ConnectorIdentity connectorIdentity = new ConnectorIdentity();
		connectorIdentity.setDetection(detection);

		final Connector connector = new Connector();
		connector.setConnectorIdentity(connectorIdentity);
		connector.setSourceTypes(Set.of(SnmpSource.class));

		final ConnectorStore connectorStore = new ConnectorStore(storePath);
		connectorStore.getStore().put(CONNECTOR, connector);

		final TelemetryManager telemetryManager = new TelemetryManager(
			monitors,
			hostProperties,
			hostConfiguration,
			connectorStore,
			STRATEGY_TIME,
			null,
			null,
			false
		);
		final ClientsExecutor clientsExecutor = new ClientsExecutor(telemetryManager);
		final StagedConnectorIdentifiers stagedConnectorIdentifiers = new ConnectorStagingManager(LOCALHOST).stage(
			connectorStore,
			connectors
		);
		assertEquals(
			new ArrayList<>(),
			new AutomaticDetection(
				telemetryManager,
				clientsExecutor,
				stagedConnectorIdentifiers.getAutoDetectionConnectorIds(),
				ExtensionManager.empty()
			).run()
		);
	}

	@Test
	void testDeviceKindFiltering() {
		final Map<String, Map<String, Monitor>> monitors = new HashMap<>();
		final HostProperties hostProperties = new HostProperties();
		hostProperties.setLocalhost(true);

		final Set<String> connectors = new HashSet<>();
		connectors.add(CONNECTOR);
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations = new HashMap<>();
		configurations.put(TestConfiguration.class, new TestConfiguration());
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname(LOCALHOST)
			.hostId("hostId")
			.hostType(DeviceKind.WINDOWS)
			.resolveHostnameToFqdn(false)
			.connectors(connectors)
			.configurations(configurations)
			.retryDelay(0)
			.build();

		final File store = new File(DETECTION_FOLDER);
		final Path storePath = store.toPath();

		final Detection detection = new Detection();
		detection.setDisableAutoDetection(false);
		// appliesTo Linux when host is Windows
		detection.setAppliesTo(Set.of(DeviceKind.LINUX));

		final ConnectorIdentity connectorIdentity = new ConnectorIdentity();
		connectorIdentity.setDetection(detection);

		final Connector connector = new Connector();
		connector.setConnectorIdentity(connectorIdentity);
		connector.setSourceTypes(Set.of(SnmpSource.class));

		final ConnectorStore connectorStore = new ConnectorStore(storePath);
		connectorStore.getStore().put(CONNECTOR, connector);

		final TelemetryManager telemetryManager = new TelemetryManager(
			monitors,
			hostProperties,
			hostConfiguration,
			connectorStore,
			STRATEGY_TIME,
			null,
			null,
			false
		);
		final ClientsExecutor clientsExecutor = new ClientsExecutor(telemetryManager);
		final StagedConnectorIdentifiers stagedConnectorIdentifiers = new ConnectorStagingManager(LOCALHOST).stage(
			connectorStore,
			connectors
		);
		assertEquals(
			new ArrayList<>(),
			new AutomaticDetection(
				telemetryManager,
				clientsExecutor,
				stagedConnectorIdentifiers.getAutoDetectionConnectorIds(),
				ExtensionManager.empty()
			).run()
		);
	}

	@Test
	void testAcceptedSourcesFiltering() {
		final Map<String, Map<String, Monitor>> monitors = new HashMap<>();
		final HostProperties hostProperties = new HostProperties();
		hostProperties.setLocalhost(true);

		final Set<String> connectors = new HashSet<>();
		connectors.add(CONNECTOR);
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations = new HashMap<>();
		configurations.put(TestConfiguration.class, new TestConfiguration());
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname(LOCALHOST)
			.hostId("hostId")
			.hostType(DeviceKind.WINDOWS)
			.resolveHostnameToFqdn(false)
			.connectors(connectors)
			.configurations(configurations)
			.retryDelay(0)
			.build();

		final File store = new File(DETECTION_FOLDER);
		final Path storePath = store.toPath();

		final Detection detection = new Detection();
		detection.setDisableAutoDetection(false);
		detection.setAppliesTo(Set.of(DeviceKind.WINDOWS));

		final ConnectorIdentity connectorIdentity = new ConnectorIdentity();
		connectorIdentity.setDetection(detection);

		final Connector connector = new Connector();
		connector.setConnectorIdentity(connectorIdentity);
		// Http Source when host is configured with Snmp
		connector.setSourceTypes(Set.of(HttpSource.class));

		final ConnectorStore connectorStore = new ConnectorStore(storePath);
		connectorStore.getStore().put(CONNECTOR, connector);

		final TelemetryManager telemetryManager = new TelemetryManager(
			monitors,
			hostProperties,
			hostConfiguration,
			connectorStore,
			STRATEGY_TIME,
			null,
			null,
			false
		);
		final ClientsExecutor clientsExecutor = new ClientsExecutor(telemetryManager);
		final StagedConnectorIdentifiers stagedConnectorIdentifiers = new ConnectorStagingManager(LOCALHOST).stage(
			connectorStore,
			connectors
		);
		assertEquals(
			new ArrayList<>(),
			new AutomaticDetection(
				telemetryManager,
				clientsExecutor,
				stagedConnectorIdentifiers.getAutoDetectionConnectorIds(),
				ExtensionManager.empty()
			).run()
		);
	}

	@Test
	void testDetectionIgnoresHealthChecks() {
		final Map<String, Map<String, Monitor>> monitors = new HashMap<>();
		final HostProperties hostProperties = new HostProperties();
		hostProperties.setLocalhost(true);

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname(LOCALHOST)
			.hostId("hostId")
			.hostType(DeviceKind.LINUX)
			.resolveHostnameToFqdn(false)
			.retryDelay(0)
			.sequential(true)
			.build();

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
					.compiledFilename(CONNECTOR)
					.detection(
						Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).criteria(List.of(detectionCriterion)).build()
					)
					.healthChecks(List.of(healthCheckCriterion))
					.build()
			)
			.sourceTypes(Set.of(ReadFileSource.class))
			.build();

		final File store = new File(DETECTION_FOLDER);
		final Path storePath = store.toPath();
		final ConnectorStore connectorStore = new ConnectorStore(storePath);
		connectorStore.getStore().put(CONNECTOR, connector);

		final TelemetryManager telemetryManager = new TelemetryManager(
			monitors,
			hostProperties,
			hostConfiguration,
			connectorStore,
			STRATEGY_TIME,
			null,
			null,
			false
		);
		final ClientsExecutor clientsExecutor = new ClientsExecutor(telemetryManager);

		final List<ConnectorTestResult> results = new AutomaticDetection(
			telemetryManager,
			clientsExecutor,
			Set.of(CONNECTOR),
			ExtensionManager.empty()
		).run();

		assertEquals(1, results.size());
		assertTrue(results.get(0).isSuccess());
	}

	/**
	 * A connector of the given types, detected by the given criteria, that runs commands.
	 */
	private static Connector connector(final String id, final Set<DeviceKind> appliesTo, final Criterion... criteria) {
		return Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(id)
					.detection(Detection.builder().appliesTo(appliesTo).criteria(List.of(criteria)).build())
					.build()
			)
			.sourceTypes(Set.of(ReadFileSource.class))
			.build();
	}

	private static TelemetryManager localTelemetryManager(
		final HostConfiguration hostConfiguration,
		final Connector... connectors
	) {
		final ConnectorStore connectorStore = new ConnectorStore();
		final Map<String, Connector> store = new HashMap<>();
		for (final Connector connector : connectors) {
			store.put(connector.getCompiledFilename(), connector);
		}
		connectorStore.setStore(store);
		return TelemetryManager.builder()
			.hostConfiguration(hostConfiguration)
			.hostProperties(HostProperties.builder().isLocalhost(true).build())
			.connectorStore(connectorStore)
			.build();
	}

	@Test
	void testCandidateConnectorsApplyToOneOfTheDetectedTypes() {
		final Criterion anyType = DeviceTypeCriterion.builder().type("deviceType").build();
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname(LOCALHOST)
			.hostId("hostId")
			.detectedHostTypes(Set.of(DeviceKind.LINUX, DeviceKind.STORAGE))
			.sequential(true)
			.build();
		final TelemetryManager telemetryManager = localTelemetryManager(
			hostConfiguration,
			connector("windows", Set.of(DeviceKind.WINDOWS), anyType),
			connector("linux", Set.of(DeviceKind.LINUX), anyType),
			connector("storage", Set.of(DeviceKind.STORAGE, DeviceKind.NETWORK), anyType)
		);

		final List<ConnectorTestResult> results = new AutomaticDetection(
			telemetryManager,
			new ClientsExecutor(telemetryManager),
			Set.of("windows", "linux", "storage"),
			ExtensionManager.empty()
		).run();

		assertEquals(
			Set.of("linux", "storage"),
			results.stream().map(result -> result.getConnector().getCompiledFilename()).collect(Collectors.toSet())
		);
	}

	@Test
	void testLocalhostRunsNoCommandOfItsManagementCard() {
		final Criterion anyType = DeviceTypeCriterion.builder().type("deviceType").build();
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname(LOCALHOST)
			.hostId("hostId")
			.detectedHostTypes(Set.of(DeviceKind.LINUX, DeviceKind.OOB))
			.configurations(Map.of(IConfiguration.class, mock(IConfiguration.class)))
			.sequential(true)
			.build();
		final Connector linux = connector("linux", Set.of(DeviceKind.LINUX, DeviceKind.OOB), anyType);
		final Connector card = connector("card", Set.of(DeviceKind.OOB), anyType);
		final Connector cardShell = connector("cardShell", Set.of(DeviceKind.OOB), anyType);
		linux.setSourceTypes(Set.of(CommandLineSource.class));
		card.setSourceTypes(Set.of(HttpSource.class));
		cardShell.setSourceTypes(Set.of(CommandLineSource.class, HttpSource.class));
		final ExtensionManager extensionManager = mock(ExtensionManager.class);
		when(extensionManager.findConfigurationToSourceMapping()).thenReturn(
			Map.of(IConfiguration.class, Set.of(CommandLineSource.class, HttpSource.class))
		);
		final TelemetryManager telemetryManager = localTelemetryManager(hostConfiguration, linux, card, cardShell);

		final Set<String> detected = new AutomaticDetection(
			telemetryManager,
			new ClientsExecutor(telemetryManager),
			Set.of("linux", "card", "cardShell"),
			extensionManager
		).run().stream().map(result -> result.getConnector().getCompiledFilename()).collect(Collectors.toSet());

		assertEquals(Set.of("linux", "card"), detected);
	}

	@Test
	void testDisabledAutoDetectionRunsForANamedConnector() {
		final Connector lfTest = connector(
			"lfTest",
			Set.of(DeviceKind.LINUX),
			DeviceTypeCriterion.builder().type("deviceType").keep(Set.of(DeviceKind.LINUX)).build()
		);
		lfTest.getConnectorIdentity().getDetection().setDisableAutoDetection(true);
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname(LOCALHOST)
			.hostId("hostId")
			.hostType(DeviceKind.LINUX)
			.sequential(true)
			.build();
		final TelemetryManager telemetryManager = localTelemetryManager(hostConfiguration, lfTest);
		final ClientsExecutor clientsExecutor = new ClientsExecutor(telemetryManager);

		// Not an additional connector of the host: skipped
		assertEquals(
			List.of(),
			new AutomaticDetection(telemetryManager, clientsExecutor, Set.of("lfTest"), ExtensionManager.empty()).run()
		);

		// Selected through a category: skipped
		hostConfiguration.setConnectors(Set.of("#system"));
		assertEquals(
			List.of(),
			new AutomaticDetection(telemetryManager, clientsExecutor, Set.of("lfTest"), ExtensionManager.empty()).run()
		);

		// Named in the connectors, in any case: tested
		hostConfiguration.setConnectors(Set.of("#system", "LFTEST"));
		assertEquals(
			1,
			new AutomaticDetection(telemetryManager, clientsExecutor, Set.of("lfTest"), ExtensionManager.empty()).run().size()
		);

		// An additional connector of the host: tested
		hostConfiguration.setConnectors(null);
		hostConfiguration.getAdditionalConnectors()
			.put("lfTest", AdditionalConnector.builder().uses("LogFiles").force(false).build());
		final List<ConnectorTestResult> results = new AutomaticDetection(
			telemetryManager,
			clientsExecutor,
			Set.of("lfTest"),
			ExtensionManager.empty()
		).run();
		assertEquals(1, results.size());
		assertTrue(results.get(0).isSuccess());
	}

	@Test
	void testExecuteLocallyIsTestedOnlyWhenAccepted() {
		// Localhost: never, whatever the type and the protocols
		assertEquals(Set.of("remote"), candidates(true, DeviceKind.STORAGE, "ssh", null));
		assertEquals(Set.of("remote"), candidates(true, null, "localCommand", null));
		// Localhost: a connector that the user named
		assertEquals(Set.of("local", "remote"), candidates(true, DeviceKind.STORAGE, "ssh", "local"));

		// Another host: ssh alone, without a declared type
		assertEquals(Set.of("remote"), candidates(false, null, "ssh", null));
		assertEquals(Set.of("remote"), candidates(false, null, "ssh", "#hardware"));
		assertEquals(Set.of("local", "remote"), candidates(false, null, "ssh", "local"));
		// Another host: a declared type, or localCommand
		assertEquals(Set.of("local", "remote"), candidates(false, DeviceKind.STORAGE, "ssh", null));
		assertEquals(Set.of("local", "remote"), candidates(false, null, "localCommand", null));
	}

	/**
	 * The connectors that the automatic detection tests, whether they match or not: "local" has a criterion with
	 * executeLocally, "remote" has none.
	 *
	 * @param localhost Whether the host is the agent's machine
	 * @param hostType  The declared type of the host, or null: it may be a Linux server or a storage system
	 * @param protocol  The protocol configured for the host
	 * @param directive The directive in the connectors of the host, or null
	 */
	private static Set<String> candidates(
		final boolean localhost,
		final DeviceKind hostType,
		final String protocol,
		final String directive
	) {
		final Connector local = connector(
			"local",
			Set.of(DeviceKind.STORAGE),
			DeviceTypeCriterion.builder().type("deviceType").keep(Set.of(DeviceKind.STORAGE)).build(),
			CommandLineCriterion.builder().type("commandLine").commandLine("vendorcli").executeLocally(true).build()
		);
		final Connector remote = connector(
			"remote",
			Set.of(DeviceKind.STORAGE),
			CommandLineCriterion.builder().type("commandLine").commandLine("uname").executeLocally(false).build()
		);
		List.of(local, remote).forEach(connector -> connector.setSourceTypes(Set.of(CommandLineSource.class)));
		final IConfiguration configuration = mock(IConfiguration.class);
		when(configuration.isCorrespondingProtocol(anyString())).thenAnswer(
			invocation -> protocol.equalsIgnoreCase(invocation.getArgument(0))
		);
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname("host")
			.hostId("hostId")
			.hostType(hostType)
			.detectedHostTypes(Set.of(DeviceKind.LINUX, DeviceKind.STORAGE))
			.sequential(true)
			.configurations(Map.of(IConfiguration.class, configuration))
			.connectors(directive == null ? null : Set.of(directive))
			.build();
		final TelemetryManager telemetryManager = localTelemetryManager(hostConfiguration, local, remote);
		telemetryManager.getHostProperties().setLocalhost(localhost);
		// Runs commands on a remote host too
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		when(extension.getConfigurationToSourceMapping()).thenReturn(
			Map.of(IConfiguration.class, Set.of(CommandLineSource.class))
		);
		final AutomaticDetection detection = new AutomaticDetection(
			telemetryManager,
			new ClientsExecutor(telemetryManager),
			Set.of("local", "remote"),
			ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build()
		);
		detection.run();
		return detection.getCandidateResults()
			.stream()
			.map(result -> result.getConnector().getCompiledFilename())
			.collect(Collectors.toSet());
	}

	@Test
	void testDetectionStopsAtTheFirstFailedCriterion() {
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname(LOCALHOST)
			.hostId("hostId")
			.hostType(DeviceKind.LINUX)
			.build();
		final Connector connector = connector(
			CONNECTOR,
			Set.of(DeviceKind.LINUX),
			DeviceTypeCriterion.builder().type("deviceType").keep(Set.of(DeviceKind.WINDOWS)).build(),
			DeviceTypeCriterion.builder().type("deviceType").keep(Set.of(DeviceKind.LINUX)).build()
		);
		final TelemetryManager telemetryManager = localTelemetryManager(hostConfiguration, connector);
		final ClientsExecutor clientsExecutor = new ClientsExecutor(telemetryManager);

		final ConnectorTestResult result = new AutomaticDetection(
			telemetryManager,
			clientsExecutor,
			Set.of(CONNECTOR),
			ExtensionManager.empty()
		).runConnectorDetectionCriteria(connector, LOCALHOST);
		assertEquals(1, result.getCriterionTestResults().size());

		// A forced connector reports every criterion
		final ConnectorTestResult forcedResult = new ConnectorSelection(
			telemetryManager,
			clientsExecutor,
			Set.of(CONNECTOR),
			ExtensionManager.empty()
		).runConnectorDetectionCriteria(connector, LOCALHOST);
		assertEquals(2, forcedResult.getCriterionTestResults().size());
	}

	@Test
	void testFilterLastResortConnectors() {
		final TelemetryManager telemetryManager = new TelemetryManager();
		final ClientsExecutor clientsExecutor = new ClientsExecutor(telemetryManager);
		{
			// A single "last resort" connector discovering the same hardware monitor as a
			// regular connector
			final Connector lastResortConnector = Connector.builder()
				.connectorIdentity(
					ConnectorIdentity.builder()
						.compiledFilename(CONNECTOR_LAST_RESORT_ENCLOSURE_ID)
						.detection(
							Detection.builder()
								.appliesTo(Set.of(DeviceKind.LINUX))
								.onLastResort(Set.of(KnownMonitorType.ENCLOSURE.getKey()))
								.build()
						)
						.build()
				)
				.build();

			final ConnectorTestResult lastResortConnectorTestResult = ConnectorTestResult.builder()
				.connector(lastResortConnector)
				.build();

			final List<ConnectorTestResult> connectorTestResultList = new ArrayList<>(List.of(lastResortConnectorTestResult));

			new AutomaticDetection(telemetryManager, clientsExecutor, Collections.emptySet(), ExtensionManager.empty())
				.filterLastResortConnectors(connectorTestResultList, LOCALHOST);

			// The last resort connector should be kept
			assertEquals(1, connectorTestResultList.size());
			assertTrue(connectorTestResultList.contains(lastResortConnectorTestResult));

			final Map<String, MonitorJob> enclosureMonitorJobs = Map.of(
				KnownMonitorType.ENCLOSURE.getKey(),
				StandardMonitorJob.standardBuilder()
					.discovery(
						Discovery.builder()
							.mapping(Mapping.builder().attributes(Map.of(MONITOR_ATTRIBUTE_ID, COLUMN_1_REF)).build())
							.build()
					)
					.keys(DEFAULT_KEYS)
					.build()
			);
			// Test with two connectors: the last resort and a regular one with a matching
			// monitor type
			final Connector regularConnector = Connector.builder()
				.connectorIdentity(
					ConnectorIdentity.builder()
						.compiledFilename(CONNECTOR_REGULAR_ENCLOSURE_ID)
						.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).build())
						.build()
				)
				.monitors(enclosureMonitorJobs)
				.build();

			final ConnectorTestResult regularConnectorTestResult = ConnectorTestResult.builder()
				.connector(regularConnector)
				.build();
			connectorTestResultList.add(regularConnectorTestResult);

			new AutomaticDetection(telemetryManager, clientsExecutor, Collections.emptySet(), ExtensionManager.empty())
				.filterLastResortConnectors(connectorTestResultList, LOCALHOST);

			// We should only have the regular connector left
			assertEquals(1, connectorTestResultList.size());
			assertTrue(connectorTestResultList.contains(regularConnectorTestResult));
		}

		{
			// A single "last resort" connector discovering something else than the regular
			// connector
			// Build a list of two connectors: a regular one and a last resort of Disk
			// Controllers
			final Connector lastResortConnector = Connector.builder()
				.connectorIdentity(
					ConnectorIdentity.builder()
						.compiledFilename(CONNECTOR_LAST_RESORT_DISK_CONTROLLER_ID)
						.detection(
							Detection.builder()
								.appliesTo(Set.of(DeviceKind.LINUX))
								.onLastResort(Set.of(KnownMonitorType.DISK_CONTROLLER.getKey()))
								.build()
						)
						.build()
				)
				.build();
			final ConnectorTestResult lastResortConnectorTestResult = ConnectorTestResult.builder()
				.connector(lastResortConnector)
				.build();

			final Map<String, MonitorJob> monitorJobs = Map.of(
				KnownMonitorType.ENCLOSURE.getKey(),
				StandardMonitorJob.standardBuilder()
					.discovery(
						Discovery.builder()
							.mapping(Mapping.builder().attributes(Map.of(MONITOR_ATTRIBUTE_ID, COLUMN_1_REF)).build())
							.build()
					)
					.keys(DEFAULT_KEYS)
					.build()
			);
			final Connector regularConnector = Connector.builder()
				.connectorIdentity(
					ConnectorIdentity.builder()
						.compiledFilename(CONNECTOR_REGULAR_ENCLOSURE_ID)
						.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).build())
						.build()
				)
				.monitors(monitorJobs)
				.build();

			final ConnectorTestResult regularConnectorTestResult = ConnectorTestResult.builder()
				.connector(regularConnector)
				.build();

			final List<ConnectorTestResult> connectorTestResultList = new ArrayList<>(
				List.of(lastResortConnectorTestResult, regularConnectorTestResult)
			);

			new AutomaticDetection(telemetryManager, clientsExecutor, Collections.emptySet(), ExtensionManager.empty())
				.filterLastResortConnectors(connectorTestResultList, LOCALHOST);

			// Our two connectors should still be in the list as the regular connector does
			// not discover disk controllers
			assertEquals(2, connectorTestResultList.size());
			assertTrue(connectorTestResultList.contains(regularConnectorTestResult));
			assertTrue(connectorTestResultList.contains(lastResortConnectorTestResult));
		}

		{
			// Two identical "last resort" connectors discovering something else than the
			// regular connector

			// Regular connector with an enclosure job
			final Map<String, MonitorJob> enclosureMonitorJobs = Map.of(
				KnownMonitorType.ENCLOSURE.getKey(),
				StandardMonitorJob.standardBuilder()
					.discovery(
						Discovery.builder()
							.mapping(Mapping.builder().attributes(Map.of(MONITOR_ATTRIBUTE_ID, COLUMN_1_REF)).build())
							.build()
					)
					.keys(DEFAULT_KEYS)
					.build()
			);
			final Connector regularConnector = Connector.builder()
				.connectorIdentity(
					ConnectorIdentity.builder()
						.compiledFilename(CONNECTOR_REGULAR_ENCLOSURE_ID)
						.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).build())
						.build()
				)
				.monitors(enclosureMonitorJobs)
				.build();
			final ConnectorTestResult regularConnectorTestResult = ConnectorTestResult.builder()
				.connector(regularConnector)
				.build();

			// Last resort connector 1 with a disk controller job
			final Map<String, MonitorJob> diskControllerMonitorJobs = Map.of(
				KnownMonitorType.DISK_CONTROLLER.getKey(),
				StandardMonitorJob.standardBuilder()
					.discovery(
						Discovery.builder()
							.mapping(Mapping.builder().attributes(Map.of(MONITOR_ATTRIBUTE_ID, COLUMN_1_REF)).build())
							.build()
					)
					.keys(DEFAULT_KEYS)
					.build()
			);
			final Connector lastResortConnector1 = Connector.builder()
				.connectorIdentity(
					ConnectorIdentity.builder()
						.compiledFilename(CONNECTOR_LAST_RESORT_DISK_CONTROLLER_1_ID)
						.detection(
							Detection.builder()
								.appliesTo(Set.of(DeviceKind.LINUX))
								.onLastResort(Set.of(KnownMonitorType.DISK_CONTROLLER.getKey()))
								.build()
						)
						.build()
				)
				.monitors(diskControllerMonitorJobs)
				.build();
			final ConnectorTestResult lastResortConnectorTestResult1 = ConnectorTestResult.builder()
				.connector(lastResortConnector1)
				.build();

			// Last resort connector 2 with Disk controller monitor type, no discovery job
			// (no need)
			final Connector lastResortConnector2 = Connector.builder()
				.connectorIdentity(
					ConnectorIdentity.builder()
						.compiledFilename(CONNECTOR_LAST_RESORT_DISK_CONTROLLER_2_ID)
						.detection(
							Detection.builder()
								.appliesTo(Set.of(DeviceKind.LINUX))
								.onLastResort(Set.of(KnownMonitorType.DISK_CONTROLLER.getKey()))
								.build()
						)
						.build()
				)
				.build();
			final ConnectorTestResult lastResortConnectorTestResult2 = ConnectorTestResult.builder()
				.connector(lastResortConnector2)
				.build();

			// Build the list
			final List<ConnectorTestResult> testedConnectors = new ArrayList<>(
				List.of(lastResortConnectorTestResult1, lastResortConnectorTestResult2, regularConnectorTestResult)
			);

			new AutomaticDetection(telemetryManager, clientsExecutor, Collections.emptySet(), ExtensionManager.empty())
				.filterLastResortConnectors(testedConnectors, LOCALHOST);

			// The regular connector and the first last resort connector should be in the
			// list. The second last resort connector should
			// have been removed because we already have a connector that discovers the same
			// monitor type (the first last resort connector)
			assertEquals(2, testedConnectors.size());
			assertTrue(testedConnectors.contains(regularConnectorTestResult));
			assertTrue(testedConnectors.contains(lastResortConnectorTestResult1));
		}

		{
			// Two different "last resort" connectors discovering something else than the
			// regular connector

			// Regular connector with an enclosure job
			final Map<String, MonitorJob> enclosureMonitorJobs = Map.of(
				KnownMonitorType.ENCLOSURE.getKey(),
				StandardMonitorJob.standardBuilder()
					.discovery(
						Discovery.builder()
							.mapping(Mapping.builder().attributes(Map.of(MONITOR_ATTRIBUTE_ID, COLUMN_1_REF)).build())
							.build()
					)
					.keys(DEFAULT_KEYS)
					.build()
			);
			final Connector regularConnector = Connector.builder()
				.connectorIdentity(
					ConnectorIdentity.builder()
						.compiledFilename(CONNECTOR_REGULAR_ENCLOSURE_ID)
						.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).build())
						.build()
				)
				.monitors(enclosureMonitorJobs)
				.build();
			final ConnectorTestResult regularConnectorTestResultEnclosure = ConnectorTestResult.builder()
				.connector(regularConnector)
				.build();

			// Last resort connector 1 with a disk controller monitor job
			final Map<String, MonitorJob> diskControllerMonitorJobs = Map.of(
				KnownMonitorType.DISK_CONTROLLER.getKey(),
				StandardMonitorJob.standardBuilder()
					.discovery(
						Discovery.builder()
							.mapping(Mapping.builder().attributes(Map.of(MONITOR_ATTRIBUTE_ID, COLUMN_1_REF)).build())
							.build()
					)
					.keys(DEFAULT_KEYS)
					.build()
			);
			final Connector lastResortConnectorDiskController = Connector.builder()
				.connectorIdentity(
					ConnectorIdentity.builder()
						.compiledFilename(CONNECTOR_LAST_RESORT_DISK_CONTROLLER_ID)
						.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).build())
						.build()
				)
				.monitors(diskControllerMonitorJobs)
				.build();
			final ConnectorTestResult lastResortConnectorTestResultDiskController = ConnectorTestResult.builder()
				.connector(lastResortConnectorDiskController)
				.build();

			// Last resort connector 2 with a GPU monitor job
			final Map<String, MonitorJob> gpuMonitorJobs = Map.of(
				KnownMonitorType.GPU.getKey(),
				StandardMonitorJob.standardBuilder()
					.discovery(
						Discovery.builder()
							.mapping(Mapping.builder().attributes(Map.of(MONITOR_ATTRIBUTE_ID, COLUMN_1_REF)).build())
							.build()
					)
					.keys(DEFAULT_KEYS)
					.build()
			);

			final Connector lastResortConnectorGpu = Connector.builder()
				.connectorIdentity(
					ConnectorIdentity.builder()
						.compiledFilename(CONNECTOR_LAST_RESORT_GPU_ID)
						.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).build())
						.build()
				)
				.monitors(gpuMonitorJobs)
				.build();
			final ConnectorTestResult lastResortConnectorTestResultGpu = ConnectorTestResult.builder()
				.connector(lastResortConnectorGpu)
				.build();

			// Build the list
			final List<ConnectorTestResult> testedConnectors = new ArrayList<>(
				List.of(
					lastResortConnectorTestResultDiskController,
					lastResortConnectorTestResultGpu,
					regularConnectorTestResultEnclosure
				)
			);

			new AutomaticDetection(telemetryManager, clientsExecutor, Collections.emptySet(), ExtensionManager.empty())
				.filterLastResortConnectors(testedConnectors, LOCALHOST);

			// All connectors should be kept
			assertEquals(3, testedConnectors.size());
			assertTrue(testedConnectors.contains(regularConnectorTestResultEnclosure));
			assertTrue(testedConnectors.contains(lastResortConnectorTestResultDiskController));
			assertTrue(testedConnectors.contains(lastResortConnectorTestResultGpu));
		}
	}

	/**
	 * A Windows connector, with one criterion that keeps Windows.
	 */
	private static Connector windowsConnector(
		final String id,
		final Set<String> onLastResort,
		final Set<String> supersedes,
		final Map<String, MonitorJob> monitors
	) {
		return Connector.builder()
			.sourceTypes(Set.of(ReadFileSource.class))
			.monitors(monitors)
			.connectorIdentity(
				ConnectorIdentity.builder()
					.compiledFilename(id)
					.detection(
						Detection.builder()
							.appliesTo(Set.of(DeviceKind.WINDOWS))
							.onLastResort(onLastResort)
							.supersedes(supersedes)
							.criteria(
								List.of(DeviceTypeCriterion.builder().type("deviceType").keep(Set.of(DeviceKind.WINDOWS)).build())
							)
							.build()
					)
					.build()
			)
			.build();
	}

	@Test
	void testLastResortConnectorIsTestedOnlyWhenNeeded() {
		final String logicalDisk = KnownMonitorType.LOGICAL_DISK.getKey();
		final Connector lastResort = windowsConnector("lastResort", Set.of(logicalDisk), Set.of(), Map.of());
		final Connector withLogicalDisks = windowsConnector("withLogicalDisks", Set.of(), Set.of(), discovers(logicalDisk));
		final Connector withoutLogicalDisks = windowsConnector("withoutLogicalDisks", Set.of(), Set.of(), Map.of());

		// Another connector reports the logical disks: the last resort connector is not even tested
		AutomaticDetection detection = localDetection(lastResort, withLogicalDisks);
		assertEquals(Set.of("withLogicalDisks"), matchedIds(detection.run()));
		verify(detection, never()).runConnectorDetectionCriteria(eq(lastResort), any());
		// A last resort connector left out this way is not a lost result
		assertEquals(Set.of("withLogicalDisks"), matchedIds(detection.getCandidateResults()));
		assertTrue(detection.isComplete());

		// No other connector reports them: the last resort connector is tested, and kept
		detection = localDetection(lastResort, withoutLogicalDisks);
		assertEquals(Set.of("lastResort", "withoutLogicalDisks"), matchedIds(detection.run()));
		verify(detection).runConnectorDetectionCriteria(eq(lastResort), any());
		assertEquals(Set.of("lastResort", "withoutLogicalDisks"), matchedIds(detection.getCandidateResults()));
		assertTrue(detection.isComplete());
	}

	@Test
	void testLastResortConnectorOfSeveralTypes() {
		final String network = KnownMonitorType.NETWORK.getKey();
		final String enclosure = KnownMonitorType.ENCLOSURE.getKey();
		// A generic switch connector: a last resort for the ports and the enclosure, which supersedes the generic ports
		final Connector genericSwitch = windowsConnector(
			"genericSwitch",
			Set.of(network, enclosure),
			Set.of("genericPorts"),
			discovers(network)
		);
		final Connector genericPorts = windowsConnector("genericPorts", Set.of(), Set.of(), discovers(network));
		final Connector device = windowsConnector("device", Set.of(), Set.of(), discovers(enclosure));

		// A switch nothing else reports: the generic switch connector stays, and supersedes the generic ports
		assertEquals(Set.of("genericSwitch"), matchedIds(localDetection(genericSwitch, genericPorts).run()));

		// A device whose enclosure another connector reports: the generic switch connector is left out, and supersedes
		// nothing, so the generic ports stay
		assertEquals(
			Set.of("device", "genericPorts"),
			matchedIds(localDetection(genericSwitch, genericPorts, device).run())
		);
	}

	@Test
	void testReplacedLastResortConnectorsFreeWhatTheySupersede() {
		final String network = KnownMonitorType.NETWORK.getKey();
		final String enclosure = KnownMonitorType.ENCLOSURE.getKey();
		final String temperature = KnownMonitorType.TEMPERATURE.getKey();
		final Connector device = windowsConnector("device", Set.of(), Set.of(), discovers(enclosure));
		// Replaced by the device, it frees the ports and the sensors
		final Connector enclosureLastResort = windowsConnector(
			"enclosureLastResort",
			Set.of(enclosure),
			Set.of("ports", "sensors"),
			Map.of()
		);
		// Then replaced by the ports, it frees the other connector
		final Connector networkLastResort = windowsConnector(
			"networkLastResort",
			Set.of(network),
			Set.of("other"),
			Map.of()
		);
		final Connector ports = windowsConnector("ports", Set.of(), Set.of(), discovers(network));
		final Connector other = windowsConnector("other", Set.of(), Set.of(), Map.of());
		// Deferred, and superseded only by a replaced connector: it is tested
		final Connector sensors = windowsConnector("sensors", Set.of(temperature), Set.of(), Map.of());

		final AutomaticDetection detection = localDetection(
			device,
			enclosureLastResort,
			networkLastResort,
			ports,
			other,
			sensors
		);
		assertEquals(Set.of("device", "ports", "other", "sensors"), matchedIds(detection.run()));
		verify(detection).runConnectorDetectionCriteria(eq(sensors), any());
	}

	/**
	 * A discovery job, with a mapping, for the given monitor type.
	 */
	private static Map<String, MonitorJob> discovers(final String monitorType) {
		return Map.of(
			monitorType,
			StandardMonitorJob.standardBuilder()
				.discovery(
					Discovery.builder()
						.mapping(Mapping.builder().attributes(Map.of(MONITOR_ATTRIBUTE_ID, COLUMN_1_REF)).build())
						.build()
				)
				.keys(DEFAULT_KEYS)
				.build()
		);
	}

	private static Set<String> matchedIds(final List<ConnectorTestResult> results) {
		return results.stream().map(result -> result.getConnector().getCompiledFilename()).collect(Collectors.toSet());
	}

	private static AutomaticDetection localDetection(final Connector... connectors) {
		final ConnectorStore connectorStore = new ConnectorStore();
		final Map<String, Connector> store = new HashMap<>();
		for (final Connector connector : connectors) {
			store.put(connector.getCompiledFilename(), connector);
		}
		connectorStore.setStore(store);
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(LOCALHOST)
					.hostId("hostId")
					.hostType(DeviceKind.WINDOWS)
					.sequential(true)
					.build()
			)
			.hostProperties(HostProperties.builder().isLocalhost(true).build())
			.connectorStore(connectorStore)
			.build();
		return spy(
			new AutomaticDetection(
				telemetryManager,
				new ClientsExecutor(telemetryManager),
				store.keySet(),
				ExtensionManager.empty()
			)
		);
	}
}
