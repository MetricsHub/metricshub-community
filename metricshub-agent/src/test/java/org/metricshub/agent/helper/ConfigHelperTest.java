package org.metricshub.agent.helper;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.agent.helper.AgentConstants.CONFIG_EXAMPLE_FILENAME;
import static org.metricshub.agent.helper.AgentConstants.DEFAULT_CONFIG_FILENAME;
import static org.metricshub.agent.helper.ConfigHelper.TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY;
import static org.metricshub.agent.helper.TestConstants.PARIS_RESOURCE_GROUP_KEY;
import static org.metricshub.agent.helper.TestConstants.SERVER_1_RESOURCE_GROUP_KEY;
import static org.metricshub.agent.helper.TestConstants.TEST_CONFIG_DIRECTORY_PATH;
import static org.metricshub.agent.helper.TestConstants.TOP_LEVEL_RESOURCES_CONFIG_PATH;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.connector.model.monitor.task.Simple;
import org.metricshub.engine.connector.model.monitor.task.Mapping;
import org.metricshub.engine.connector.model.monitor.task.Discovery;
import org.metricshub.engine.connector.model.monitor.task.MultiInstanceCollect;
import org.metricshub.engine.connector.model.monitor.SimpleMonitorJob;
import org.metricshub.engine.connector.model.monitor.StandardMonitorJob;
import org.metricshub.agent.config.ResourceGroupConfig;
import org.metricshub.agent.config.ResourceConfig;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.config.StateSetMetricCompression;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.service.TestHelper;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.common.helpers.MetricsHubConstants;
import org.metricshub.engine.common.helpers.ResourceHelper;
import org.metricshub.engine.configuration.AdditionalConnector;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.deserializer.ConnectorDeserializer;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.RawConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.metric.MetricDefinition;
import org.metricshub.engine.connector.model.metric.StateSet;
import org.metricshub.engine.connector.model.monitor.MonitorJob;
import org.metricshub.engine.connector.parser.AdditionalConnectorsParsingResult;
import org.metricshub.engine.connector.parser.ConnectorParser;
import org.metricshub.engine.connector.parser.ConnectorStoreComposer;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.strategy.detection.ConnectorStagingManager;
import org.metricshub.engine.strategy.detection.ConnectorStagingManager.StagedConnectorIdentifiers;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.snmp.SnmpExtension;
import org.mockito.MockedStatic;

class ConfigHelperTest {

	private static final String RESOURCE_KEY = "resource-test-key";
	private static final String PURE_STORAGE_REST_CONNECTOR_ID = "PureStorageREST";

	@TempDir
	static Path tempDir;

	// Initialize the extension manager required by the agent context
	final ExtensionManager extensionManager = ExtensionManager.builder()
		.withProtocolExtensions(List.of(new SnmpExtension()))
		.build();

	@BeforeAll
	static void setUp() {
		TestHelper.configureGlobalLogger();
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void testGetProgramDataConfigDirectory() {
		// ProgramData invalid
		{
			try (
				final MockedStatic<ConfigHelper> mockedConfigHelper = mockStatic(ConfigHelper.class);
				final MockedStatic<ResourceHelper> mockedResourceHelper = mockStatic(ResourceHelper.class)
			) {
				mockedConfigHelper.when(ConfigHelper::getDefaultConfigDirectoryPath).thenCallRealMethod();
				mockedConfigHelper.when(ConfigHelper::getProgramDataPath).thenReturn(Optional.empty());
				mockedConfigHelper.when(ConfigHelper::getProgramDataConfigDirectory).thenCallRealMethod();
				mockedConfigHelper.when(() -> ConfigHelper.getSubPath(anyString())).thenCallRealMethod();
				mockedConfigHelper.when(ConfigHelper::getSourceDirectory).thenCallRealMethod();

				mockedResourceHelper.when(() -> ResourceHelper.findSourceDirectory(ConfigHelper.class))
					.thenAnswer(_ -> tempDir.resolve("metricshub/app/jar").toFile());

				final Path configDirOnWindows = ConfigHelper.getDefaultConfigDirectoryPath();

				final String expectedPath = "metricshub\\app\\..\\config";

				assertNotNull(configDirOnWindows, "Config directory path should not be null");
				assertTrue(
					() -> configDirOnWindows.endsWith("metricshub\\app\\..\\config"),
					String.format("Found path %s. Expected path ends with %s.", configDirOnWindows.toString(), expectedPath)
				);
			}
		}

		// ProgramData valid
		{
			try (final MockedStatic<ConfigHelper> mockedConfigHelper = mockStatic(ConfigHelper.class)) {
				mockedConfigHelper.when(ConfigHelper::getDefaultConfigDirectoryPath).thenCallRealMethod();
				mockedConfigHelper.when(ConfigHelper::getProgramDataPath).thenReturn(Optional.of(tempDir.toString()));
				mockedConfigHelper.when(() -> ConfigHelper.createDirectories(any(Path.class))).thenCallRealMethod();
				mockedConfigHelper.when(ConfigHelper::getProgramDataConfigDirectory).thenCallRealMethod();

				final Path configDirectoryOnWindows = ConfigHelper.getDefaultConfigDirectoryPath();

				final String expectedPath = "metricshub\\config\\";

				assertNotNull(configDirectoryOnWindows, "Config directory path should not be null");
				assertTrue(
					() -> configDirectoryOnWindows.endsWith(expectedPath),
					String.format("Found path %s. Expected path ends with %s.", configDirectoryOnWindows.toString(), expectedPath)
				);
			}
		}
	}

	@Test
	void testGenerateDefaultConfigurationFileIfEmptyDir() throws IOException {
		try (final MockedStatic<ConfigHelper> mockedConfigHelper = mockStatic(ConfigHelper.class)) {
			final Path configDir = Files.createDirectories(tempDir.resolve("config"));

			final Path examplePath = Files.createDirectories(configDir.resolve("example")).resolve(CONFIG_EXAMPLE_FILENAME);
			Files.copy(
				Path.of("src", "test", "resources", "config", "metricshub", DEFAULT_CONFIG_FILENAME),
				examplePath,
				StandardCopyOption.REPLACE_EXISTING
			);

			mockedConfigHelper.when(() -> ConfigHelper.generateDefaultConfigurationFileIfEmptyDir(configDir))
				.thenCallRealMethod();
			mockedConfigHelper.when(() -> ConfigHelper.getSubPath(anyString())).thenReturn(examplePath);

			ConfigHelper.generateDefaultConfigurationFileIfEmptyDir(configDir);

			assertTrue(
				Files.exists(configDir.resolve(DEFAULT_CONFIG_FILENAME)),
				"Default configuration file should be created in an empty directory"
			);
		}
	}

	@Test
	void testGenerateDefaultConfigurationFileFromExampleDirectory(@TempDir final Path installDirectory)
		throws IOException {
		// The packaged layout: the configuration directory holds the example directory and no YAML file
		final Path configDir = Files.createDirectories(installDirectory.resolve("config"));
		final Path examplePath = Files.createDirectories(configDir.resolve("example")).resolve(CONFIG_EXAMPLE_FILENAME);
		Files.copy(Path.of("src", "test", "resources", "config", "metricshub", DEFAULT_CONFIG_FILENAME), examplePath);
		Files.writeString(configDir.resolve("README"), "Not a configuration file");

		try (final MockedStatic<ConfigHelper> mockedConfigHelper = mockStatic(ConfigHelper.class)) {
			mockedConfigHelper.when(() -> ConfigHelper.generateDefaultConfigurationFileIfEmptyDir(configDir))
				.thenCallRealMethod();
			mockedConfigHelper.when(() -> ConfigHelper.getSubPath("config/example/" + CONFIG_EXAMPLE_FILENAME))
				.thenReturn(examplePath);

			ConfigHelper.generateDefaultConfigurationFileIfEmptyDir(configDir);
		}

		assertEquals(-1, Files.mismatch(examplePath, configDir.resolve(DEFAULT_CONFIG_FILENAME)));
	}

	@Test
	void testGenerateDefaultConfigurationFileSkipsProgrammableConfiguration(@TempDir final Path configDir)
		throws IOException {
		Files.writeString(configDir.resolve("resources.vm"), "resources: {}");

		ConfigHelper.generateDefaultConfigurationFileIfEmptyDir(configDir);

		assertFalse(Files.exists(configDir.resolve(DEFAULT_CONFIG_FILENAME)));
	}

	@Test
	void testGenerateDefaultConfigurationFileFromLegacyExample(@TempDir final Path installDirectory) throws IOException {
		// MetricsHub Enterprise packages still ship the example directly under the installation config directory
		final Path configDir = Files.createDirectories(installDirectory.resolve("programdata-config"));
		final Path examplePath = Files.createDirectories(installDirectory.resolve("config"))
			.resolve(CONFIG_EXAMPLE_FILENAME);
		Files.copy(Path.of("src", "test", "resources", "config", "metricshub", DEFAULT_CONFIG_FILENAME), examplePath);

		try (final MockedStatic<ConfigHelper> mockedConfigHelper = mockStatic(ConfigHelper.class)) {
			mockedConfigHelper.when(() -> ConfigHelper.generateDefaultConfigurationFileIfEmptyDir(configDir))
				.thenCallRealMethod();
			mockedConfigHelper.when(() -> ConfigHelper.getSubPath("config/example/" + CONFIG_EXAMPLE_FILENAME))
				.thenReturn(installDirectory.resolve("config").resolve("example").resolve(CONFIG_EXAMPLE_FILENAME));
			mockedConfigHelper.when(() -> ConfigHelper.getSubPath("config/" + CONFIG_EXAMPLE_FILENAME))
				.thenReturn(examplePath);

			ConfigHelper.generateDefaultConfigurationFileIfEmptyDir(configDir);
		}

		assertEquals(-1, Files.mismatch(examplePath, configDir.resolve(DEFAULT_CONFIG_FILENAME)));
	}

	@Test
	void testBuildTelemetryManagers() throws IOException {
		final Path configDirectory = ConfigHelper.findConfigDirectory("src/test/resources/config/metricshub-server1");

		final ConnectorStore connectorStore = ConnectorStoreComposer.builder()
			.withRawConnectorStore(new RawConnectorStore(Path.of("src/test/resources")))
			.withUpdateChain(ConnectorParser.createUpdateChain())
			.withDeserializer(new ConnectorDeserializer(JsonHelper.buildYamlMapper()))
			.withAdditionalConnectors(null)
			.build()
			.generateStaticConnectorStore();

		final Connector connector = new Connector();
		connector.getOrCreateConnectorIdentity().setCompiledFilename(PURE_STORAGE_REST_CONNECTOR_ID);
		connectorStore.addOne(PURE_STORAGE_REST_CONNECTOR_ID, connector);

		final AgentConfig agentConfig = JsonHelper.deserialize(
			AgentContext.newAgentConfigObjectMapper(extensionManager),
			Files.newInputStream(configDirectory.resolve(DEFAULT_CONFIG_FILENAME)),
			AgentConfig.class
		);
		ConfigHelper.normalizeAgentConfiguration(agentConfig);

		final Map<String, Map<String, TelemetryManager>> telemetryManagers = ConfigHelper.buildTelemetryManagers(
			agentConfig,
			connectorStore
		);

		final Map<String, TelemetryManager> resourceGroupTelemetryManagers = telemetryManagers.get(
			PARIS_RESOURCE_GROUP_KEY
		);
		assertNotNull(resourceGroupTelemetryManagers, "Resource group telemetry managers should not be null");
		final TelemetryManager telemetryManager = resourceGroupTelemetryManagers.get(SERVER_1_RESOURCE_GROUP_KEY);
		assertNotNull(telemetryManager, "Telemetry manager should not be null");
		final HostConfiguration hostConfiguration = telemetryManager.getHostConfiguration();
		assertEquals(
			agentConfig.getResourceGroups()
				.get(PARIS_RESOURCE_GROUP_KEY)
				.getResources()
				.get(SERVER_1_RESOURCE_GROUP_KEY)
				.getAttributes()
				.get(MetricsHubConstants.HOST_NAME),
			hostConfiguration.getHostname(),
			"Host name should match"
		);

		assertEquals(
			Set.of("+" + PURE_STORAGE_REST_CONNECTOR_ID),
			hostConfiguration.getConnectors(),
			"Connectors should match"
		);
	}

	@Test
	void testAdditionalConnectorKeepsTheOtherConnectorsDetected() {
		// A Linux resource without connectors, which reads log files through a forced additional connector
		final ConnectorStore connectorStore = new ConnectorStore(Path.of("src", "test", "resources", "mcp", "tool"));
		connectorStore.setConnectorsWithVariables(List.of("TestTemplateWithTool"));
		final ResourceConfig resource = ResourceConfig.builder()
			.attributes(new HashMap<>(Map.of(MetricsHubConstants.HOST_NAME, "babbage", "host.type", "linux")))
			.build();
		resource.getAdditionalConnectors()
			.put("lfTest", AdditionalConnector.builder().uses("TestTemplateWithTool").build());
		// A connector without variables: no instance is composed, the entry is ignored
		resource.getAdditionalConnectors().put("TestConnectorWithTool", AdditionalConnector.builder().build());
		final AgentConfig agentConfig = AgentConfig.builder().resources(new HashMap<>(Map.of("babbage", resource))).build();
		ConfigHelper.normalizeAgentConfiguration(agentConfig);

		final TelemetryManager babbage = ConfigHelper.buildTelemetryManagers(agentConfig, connectorStore)
			.get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY)
			.get("babbage");
		final HostConfiguration hostConfiguration = babbage.getHostConfiguration();
		assertEquals(Set.of("lfTest"), hostConfiguration.getAdditionalConnectors().keySet());
		assertEquals(Set.of(), resource.getConnectors(), "The configuration of the resource is unchanged");

		final StagedConnectorIdentifiers staged = new ConnectorStagingManager("babbage").stage(
			babbage.getConnectorStore(),
			hostConfiguration.getConnectors(),
			hostConfiguration.getAdditionalConnectors()
		);
		assertEquals(Set.of("lfTest"), staged.getForcedConnectorIds());
		// The other connectors are still detected, but not the connector lfTest replaces
		assertEquals(Set.of("TestConnectorWithTool"), staged.getAutoDetectionConnectorIds());
	}

	@Test
	void testBuildTelemetryManagersWithTopLevelResources() throws IOException {
		// Find the configuration file
		final Path configDirectory = ConfigHelper.findConfigDirectory(TOP_LEVEL_RESOURCES_CONFIG_PATH);

		// Create the connector store
		final ConnectorStore connectorStore = ConnectorStoreComposer.builder()
			.withRawConnectorStore(new RawConnectorStore(Path.of("src/test/resources")))
			.withUpdateChain(ConnectorParser.createUpdateChain())
			.withDeserializer(new ConnectorDeserializer(JsonHelper.buildYamlMapper()))
			.withAdditionalConnectors(null)
			.build()
			.generateStaticConnectorStore();

		final Connector connector = new Connector();
		connector.getOrCreateConnectorIdentity().setCompiledFilename(PURE_STORAGE_REST_CONNECTOR_ID);
		connectorStore.addOne(PURE_STORAGE_REST_CONNECTOR_ID, connector);

		// Create the agent configuration
		final AgentConfig agentConfig = JsonHelper.deserialize(
			AgentContext.newAgentConfigObjectMapper(extensionManager),
			Files.newInputStream(configDirectory.resolve(DEFAULT_CONFIG_FILENAME)),
			AgentConfig.class
		);

		// Normalize agent configuration
		ConfigHelper.normalizeAgentConfiguration(agentConfig);

		final Map<String, Map<String, TelemetryManager>> telemetryManagers = ConfigHelper.buildTelemetryManagers(
			agentConfig,
			connectorStore
		);

		// Check that top-level resources are added to the telemetry managers map

		assertEquals(2, telemetryManagers.size(), "There should be 2 telemetry managers");

		// Check resources under resource groups

		final Map<String, TelemetryManager> resourceGroupTelemetryManagers = telemetryManagers.get(
			PARIS_RESOURCE_GROUP_KEY
		);
		assertNotNull(resourceGroupTelemetryManagers, "Resource group telemetry managers should not be null");
		final TelemetryManager telemetryManager = resourceGroupTelemetryManagers.get(SERVER_1_RESOURCE_GROUP_KEY);
		assertNotNull(telemetryManager, "Telemetry manager should not be null");
		final HostConfiguration hostConfiguration = telemetryManager.getHostConfiguration();
		assertEquals(
			agentConfig.getResourceGroups()
				.get(PARIS_RESOURCE_GROUP_KEY)
				.getResources()
				.get(SERVER_1_RESOURCE_GROUP_KEY)
				.getAttributes()
				.get(MetricsHubConstants.HOST_NAME),
			hostConfiguration.getHostname(),
			"Host name should match"
		);

		assertEquals(
			Set.of("+" + PURE_STORAGE_REST_CONNECTOR_ID),
			hostConfiguration.getConnectors(),
			"Connectors should match"
		);

		// Check resources under agent config (top-level resources)
		final Map<String, TelemetryManager> topLevelResourcesTelemetryManagers = telemetryManagers.get(
			TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY
		);
		assertNotNull(topLevelResourcesTelemetryManagers, "Top-level resources telemetry managers should not be null");
		final TelemetryManager topLevelTelemetryManager = topLevelResourcesTelemetryManagers.get("server-2");
		assertNotNull(topLevelTelemetryManager, "Telemetry manager should not be null");
		final HostConfiguration topLevelhostConfiguration = topLevelTelemetryManager.getHostConfiguration();
		assertEquals(
			agentConfig.getResources().get("server-2").getAttributes().get(MetricsHubConstants.HOST_NAME),
			topLevelhostConfiguration.getHostname(),
			"Host name should match"
		);
	}

	@Test
	void testEnableSelfMonitoringWithTopLevelResources() throws IOException {
		// Find the configuration directory
		final Path configDirectory = ConfigHelper.findConfigDirectory(TOP_LEVEL_RESOURCES_CONFIG_PATH);

		// Create the agent configuration
		final AgentConfig agentConfig = JsonHelper.deserialize(
			AgentContext.newAgentConfigObjectMapper(extensionManager),
			Files.newInputStream(configDirectory.resolve(DEFAULT_CONFIG_FILENAME)),
			AgentConfig.class
		);

		// Normalize agent configuration
		ConfigHelper.normalizeAgentConfiguration(agentConfig);

		// Check self monitoring configuration for top-level resources
		assertFalse(
			agentConfig.getResources().get("server-2").getEnableSelfMonitoring(),
			"Self monitoring should be disabled"
		);
	}

	@Test
	void testEnableSelfMonitoringOnlyGlobalConfiguration() throws IOException {
		// Find the configuration directory
		final Path configDirectory = ConfigHelper.findConfigDirectory(TEST_CONFIG_DIRECTORY_PATH);

		// Create the agent configuration
		final AgentConfig agentConfig = JsonHelper.deserialize(
			AgentContext.newAgentConfigObjectMapper(extensionManager),
			Files.newInputStream(configDirectory.resolve(DEFAULT_CONFIG_FILENAME)),
			AgentConfig.class
		);

		// Normalize agent configuration
		ConfigHelper.normalizeAgentConfiguration(agentConfig);

		// Check self monitoring configuration
		assertTrue(
			agentConfig.getResourceGroups().get("paris").getResources().get("server-1").getEnableSelfMonitoring(),
			"Self monitoring should be enabled"
		);
	}

	@Test
	void testEnableSelfMonitoringConfigurationOverride() throws IOException {
		// Find the configuration directory
		final Path configDirectory = ConfigHelper.findConfigDirectory(
			"src/test/resources/config/metricshub-enable-self-monitoring-override"
		);

		// Create the agent configuration
		final AgentConfig agentConfig = JsonHelper.deserialize(
			AgentContext.newAgentConfigObjectMapper(extensionManager),
			Files.newInputStream(configDirectory.resolve(DEFAULT_CONFIG_FILENAME)),
			AgentConfig.class
		);

		// Normalize agent configuration
		ConfigHelper.normalizeAgentConfiguration(agentConfig);

		// Check self monitoring configuration
		assertFalse(
			agentConfig.getResourceGroups().get("paris").getResources().get("server-1").getEnableSelfMonitoring(),
			"Self monitoring should be disabled"
		);
	}

	@Test
	void testEnableSelfMonitoringNoConfiguration() throws IOException {
		// Find the configuration directory
		final Path configDirectory = ConfigHelper.findConfigDirectory(
			"src/test/resources/config/metricshub-enable-self-monitoring-no-config"
		);

		// Create the agent configuration
		final AgentConfig agentConfig = JsonHelper.deserialize(
			AgentContext.newAgentConfigObjectMapper(extensionManager),
			Files.newInputStream(configDirectory.resolve(DEFAULT_CONFIG_FILENAME)),
			AgentConfig.class
		);

		// Normalize agent configuration
		ConfigHelper.normalizeAgentConfiguration(agentConfig);

		// Check self monitoring configuration
		assertTrue(
			agentConfig.getResourceGroups().get("paris").getResources().get("server-1").getEnableSelfMonitoring(),
			"Self monitoring should be enabled"
		);
	}

	@Test
	void testNormalizeConfiguredConnector() {
		assertDoesNotThrow(
			() -> ConfigHelper.normalizeConfiguredConnector(PARIS_RESOURCE_GROUP_KEY, RESOURCE_KEY, null),
			"Should not throw exception for null configured connector"
		);
		final Connector configuredConnector = new Connector();
		ConfigHelper.normalizeConfiguredConnector(PARIS_RESOURCE_GROUP_KEY, RESOURCE_KEY, configuredConnector);
		assertEquals(
			"MetricsHub-Configured-Connector-paris-resource-test-key",
			configuredConnector.getCompiledFilename(),
			"Configured connector filename should match"
		);
	}

	@Test
	void testAddConfiguredConnector() {
		// Create a ConnectorStore with a specified path
		final ConnectorStore connectorStore = new ConnectorStore(Path.of("src/test/resources"));
		final int initialSize = connectorStore.getStore().size();

		// Test Case 1: No configured connector
		{
			// Attempt to add a null configured connector
			assertDoesNotThrow(
				() -> ConfigHelper.addConfiguredConnector(connectorStore, null),
				"Should not throw exception for null configured connector"
			);

			// Ensure that the ConnectorStore size has remained unchanged
			assertEquals(initialSize, connectorStore.getStore().size(), "Store size should remain unchanged");
		}

		// Test Case 2: Existing configured connector
		{
			// Create a new Connector and configure it
			final Connector configuredConnector = new Connector();
			ConfigHelper.normalizeConfiguredConnector(PARIS_RESOURCE_GROUP_KEY, RESOURCE_KEY, configuredConnector);

			// Attempt to add the configured connector
			ConfigHelper.addConfiguredConnector(connectorStore, configuredConnector);

			// Verify that the configured connector is now in the ConnectorStore
			assertEquals(
				configuredConnector,
				connectorStore.getStore().get("MetricsHub-Configured-Connector-paris-resource-test-key"),
				"Configured connector should be present in the store"
			);
		}
	}

	@Test
	void testFetchMetricDefinitions() {
		final ConnectorStore connectorStore = new ConnectorStore();
		final Map<String, MetricDefinition> metricDefintionMap = Map.of(
			"metric",
			MetricDefinition.builder().unit("unit").build()
		);
		connectorStore.setStore(
			Map.of(PURE_STORAGE_REST_CONNECTOR_ID, Connector.builder().metrics(metricDefintionMap).build())
		);

		final Map<String, MetricDefinition> defaultMetricDefinitionMap = Map.of(
			MetricsHubConstants.CONNECTOR_STATUS_METRIC_KEY,
			MetricsHubConstants.CONNECTOR_STATUS_METRIC_DEFINITION
		);

		final Map<String, MetricDefinition> expected = new HashMap<>();
		expected.putAll(metricDefintionMap);
		expected.putAll(defaultMetricDefinitionMap);

		assertEquals(
			expected,
			ConfigHelper.fetchMetricDefinitions(connectorStore, PURE_STORAGE_REST_CONNECTOR_ID, "anyType"),
			"Should return the expected metric definitions"
		);
		assertEquals(
			defaultMetricDefinitionMap,
			ConfigHelper.fetchMetricDefinitions(connectorStore, "other", "anyType"),
			"Should return the default metric definitions"
		);
		assertEquals(
			defaultMetricDefinitionMap,
			ConfigHelper.fetchMetricDefinitions(null, null, "anyType"),
			"Should return the default metric definitions"
		);
		assertEquals(
			defaultMetricDefinitionMap,
			ConfigHelper.fetchMetricDefinitions(null, PURE_STORAGE_REST_CONNECTOR_ID, "anyType"),
			"Should return the default metric definitions"
		);
		assertEquals(
			defaultMetricDefinitionMap,
			ConfigHelper.fetchMetricDefinitions(connectorStore, null, "anyType"),
			"Should return the default metric definitions"
		);
	}

	@Test
	void testCalculateDirectoryMD5ChecksumFixedContent() {
		final Path dir = Path.of("src", "test", "resources", "md5Checksum");
		final Predicate<Path> filesFilter = path -> path.toString().endsWith(".txt");
		final String checksum1 = ConfigHelper.calculateDirectoryMD5ChecksumSafe(dir, filesFilter);
		final String checksum2 = ConfigHelper.calculateDirectoryMD5ChecksumSafe(dir, filesFilter);
		assertNotNull(checksum1, "Checksum 1 should be present");
		assertNotNull(checksum2, "Checksum 2 should be present");
		assertEquals(checksum1, checksum2, "Checksums should match for the same directory content");
	}

	@Test
	void testCalculateDirectoryMD5ChecksumEmptyDirectory(@TempDir Path emptyDir) {
		final String checksum1 = ConfigHelper.calculateDirectoryMD5ChecksumSafe(emptyDir, _ -> true);
		assertNotNull(checksum1, "Checksum 1 should not be null");
		assertFalse(checksum1.isEmpty(), "Checksum 1 should not be empty string");

		final String checksum2 = ConfigHelper.calculateDirectoryMD5ChecksumSafe(emptyDir, _ -> true);
		assertNotNull(checksum2, "Checksum 2 should not be null");
		assertFalse(checksum2.isEmpty(), "Checksum 2 should not be empty string");
		assertEquals(checksum1, checksum2, "Checksums should match for the same empty directory");
	}

	@Test
	void testIsSuppressZerosCompressionShouldReturnTrueForMatchingValue() {
		assertTrue(
			ConfigHelper.isSuppressZerosCompression(StateSetMetricCompression.SUPPRESS_ZEROS),
			"Should return true for suppress_zeros"
		);
	}

	@Test
	void testIsSuppressZerosCompressionShouldReturnFalseForNonMatchingValue() {
		assertFalse(
			ConfigHelper.isSuppressZerosCompression(StateSetMetricCompression.NONE),
			"Should return false for non-matching value"
		);
	}

	@Test
	void testFetchMetricDefinitionsOverrideConnectorMetrics() {
		final ConnectorStore connectorStore = new ConnectorStore();

		// Define connector-level metrics
		final Map<String, MetricDefinition> connectorMetrics = Map.of(
			"metric1",
			MetricDefinition.builder().unit("connUnit").build()
		);

		// Define monitor-level metrics
		final Map<String, MetricDefinition> monitorMetrics = Map.of(
			"metric1",
			MetricDefinition.builder().unit("monUnit").build()
		);

		// Create a monitor job with its metrics
		final MonitorJob monitorJob = mock(MonitorJob.class);
		when(monitorJob.getMetrics()).thenReturn(monitorMetrics);

		// Create a connector with both connector metrics and a monitor
		final Connector connector = Connector.builder()
			.metrics(connectorMetrics)
			.monitors(Map.of("testMonitor", monitorJob))
			.build();

		connectorStore.setStore(Map.of(PURE_STORAGE_REST_CONNECTOR_ID, connector));

		// Expected map should contain connector metrics, monitor metrics, and the default connector status metric
		final Map<String, MetricDefinition> expected = new HashMap<>();
		expected.putAll(connectorMetrics);
		expected.putAll(monitorMetrics);
		expected.put(
			MetricsHubConstants.CONNECTOR_STATUS_METRIC_KEY,
			MetricsHubConstants.CONNECTOR_STATUS_METRIC_DEFINITION
		);

		final Map<String, MetricDefinition> actual = ConfigHelper.fetchMetricDefinitions(
			connectorStore,
			PURE_STORAGE_REST_CONNECTOR_ID,
			"testMonitor"
		);

		assertEquals(expected, actual);
		assertTrue(actual.containsKey(MetricsHubConstants.CONNECTOR_STATUS_METRIC_KEY));
		assertTrue(actual.get("metric1").getUnit().equals("monUnit"), "Monitor metric should override connector metric");
	}

	@Test
	void testFetchMetricDefinitionsMonitorOnlyMetric() {
		final ConnectorStore connectorStore = new ConnectorStore();

		// Monitor-only metrics
		final Map<String, MetricDefinition> monitorMetrics = Map.of(
			"monitorMetric",
			MetricDefinition.builder().unit("monUnit").build()
		);

		final MonitorJob monitorJob = mock(MonitorJob.class);
		when(monitorJob.getMetrics()).thenReturn(monitorMetrics);

		final Connector connector = Connector.builder()
			.metrics(null) // No connector metrics
			.monitors(Map.of("testMonitor", monitorJob))
			.build();

		connectorStore.setStore(Map.of(PURE_STORAGE_REST_CONNECTOR_ID, connector));

		final Map<String, MetricDefinition> actual = ConfigHelper.fetchMetricDefinitions(
			connectorStore,
			PURE_STORAGE_REST_CONNECTOR_ID,
			"testMonitor"
		);

		assertTrue(actual.containsKey("monitorMetric"), "Monitor metric should be present");
		assertEquals("monUnit", actual.get("monitorMetric").getUnit(), "Monitor metric should be used");
		assertTrue(
			actual.containsKey(MetricsHubConstants.CONNECTOR_STATUS_METRIC_KEY),
			"Default connector status metric should always be present"
		);
	}

	@Test
	void testFetchMetricDefinitionsConnectorOnlyMetric() {
		final ConnectorStore connectorStore = new ConnectorStore();

		// Connector-only metrics
		final Map<String, MetricDefinition> connectorMetrics = Map.of(
			"connectorMetric",
			MetricDefinition.builder().unit("connUnit").build()
		);

		final Connector connector = Connector.builder()
			.metrics(connectorMetrics)
			.monitors(Map.of()) // No monitor
			.build();

		connectorStore.setStore(Map.of(PURE_STORAGE_REST_CONNECTOR_ID, connector));

		final Map<String, MetricDefinition> actual = ConfigHelper.fetchMetricDefinitions(
			connectorStore,
			PURE_STORAGE_REST_CONNECTOR_ID,
			"testMonitor"
		);

		assertTrue(actual.containsKey("connectorMetric"), "Connector metric should be present");
		assertEquals("connUnit", actual.get("connectorMetric").getUnit(), "Connector metric should be used");
		assertTrue(
			actual.containsKey(MetricsHubConstants.CONNECTOR_STATUS_METRIC_KEY),
			"Default connector status metric should always be present"
		);
	}

	@Test
	void testFetchMetricDefinitionsNoMetrics() {
		final ConnectorStore connectorStore = new ConnectorStore();

		// Connector with no metrics and no monitors
		final Connector connector = Connector.builder().build();
		connectorStore.setStore(Map.of(PURE_STORAGE_REST_CONNECTOR_ID, connector));

		final Map<String, MetricDefinition> actual = ConfigHelper.fetchMetricDefinitions(
			connectorStore,
			PURE_STORAGE_REST_CONNECTOR_ID,
			"testMonitor"
		);

		// Should only contain the default metric
		assertEquals(1, actual.size(), "Only default metric should be present");
		assertTrue(
			actual.containsKey(MetricsHubConstants.CONNECTOR_STATUS_METRIC_KEY),
			"Default connector status metric should always be present"
		);
	}

	@Test
	void testFetchMetricDefinitionsConnectorStatusOverrideByMonitor() {
		final ConnectorStore connectorStore = new ConnectorStore();

		// Connector-level definition: failure / success
		final MetricDefinition connectorStatusMetric = MetricDefinition.builder()
			.description("Connector operational status (connector-level).")
			.type(StateSet.builder().set(Set.of("failure", "success")).build())
			.build();

		final Map<String, MetricDefinition> connectorMetrics = Map.of(
			MetricsHubConstants.CONNECTOR_STATUS_METRIC_KEY,
			connectorStatusMetric
		);

		// Monitor-level definition: ok / not ok
		final MetricDefinition monitorStatusMetric = MetricDefinition.builder()
			.description("Connector operational status (monitor-level).")
			.type(StateSet.builder().set(Set.of("ok", "not ok")).build())
			.build();

		final MonitorJob monitorJob = mock(MonitorJob.class);
		when(monitorJob.getMetrics()).thenReturn(
			Map.of(MetricsHubConstants.CONNECTOR_STATUS_METRIC_KEY, monitorStatusMetric)
		);

		// Connector with both connector and monitor metrics
		final Connector connector = Connector.builder()
			.metrics(connectorMetrics)
			.monitors(Map.of("testMonitor", monitorJob))
			.build();

		connectorStore.setStore(Map.of(PURE_STORAGE_REST_CONNECTOR_ID, connector));

		// Act
		final Map<String, MetricDefinition> actual = ConfigHelper.fetchMetricDefinitions(
			connectorStore,
			PURE_STORAGE_REST_CONNECTOR_ID,
			"testMonitor"
		);

		// Assert: monitor overrides connector
		assertTrue(
			actual.containsKey(MetricsHubConstants.CONNECTOR_STATUS_METRIC_KEY),
			"Connector status metric should be present"
		);

		final MetricDefinition resultMetric = actual.get(MetricsHubConstants.CONNECTOR_STATUS_METRIC_KEY);
		final StateSet resultStateSet = (StateSet) resultMetric.getType();

		assertEquals(
			Set.of("ok", "not ok"),
			resultStateSet.getSet(),
			"Monitor definition should override connector definition"
		);
		assertEquals(
			"Connector operational status (monitor-level).",
			resultMetric.getDescription(),
			"Monitor description should override connector description"
		);
	}

	@Test
	void testBuildAdditionalConnectorsWithEmptyStoreReturnsEmptyCustomConnectors() {
		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(Map.of());
		final RawConnectorStore rawConnectorStore = new RawConnectorStore();
		rawConnectorStore.setStore(Map.of());
		connectorStore.setRawConnectorStore(rawConnectorStore);

		final AdditionalConnectorsParsingResult result = ConfigHelper.buildAdditionalConnectors(
			connectorStore,
			null,
			rawConnectorStore
		);

		assertNotNull(result);
		assertTrue(result.getCustomConnectorsMap().isEmpty());
	}

	@Test
	void testBuildConnectorStoreFlagsPatchConnectors(@TempDir Path patchDirectory) throws IOException {
		Files.writeString(
			patchDirectory.resolve("PatchConnector.yaml"),
			"connector:\n  displayName: Patch Connector\n  detection:\n    appliesTo: [ Linux ]\n"
		);

		final ConnectorStore connectorStore = ConfigHelper.buildConnectorStore(
			ExtensionManager.empty(),
			patchDirectory.toString()
		);

		assertTrue(connectorStore.getStore().get("PatchConnector").isPatched());
	}

	@Test
	void legacyMappingValues() {
		final AgentConfig agentConfig = new AgentConfig();
		assertEquals(Optional.empty(), ConfigHelper.legacyMappingValues(agentConfig));

		// two resources share one connector: its values count once
		final Connector connector = new Connector();
		connector.setMonitors(
			Map.of(
				"service",
				SimpleMonitorJob.simpleBuilder()
					.simple(
						Simple.builder()
							.mapping(
								Mapping.builder()
									.attributes(Map.of("id", "$1", "name", "= $2", "type", "service"))
									.metrics(Map.of("service.calls", "rate($3)"))
									.build()
							)
							.build()
					)
					.build()
			)
		);
		final ResourceConfig shared = new ResourceConfig();
		shared.setConnector(connector);
		agentConfig.getResources().put("web-1", shared);
		final ResourceGroupConfig group = new ResourceGroupConfig();
		group.getResources().put("web", shared);
		agentConfig.getResourceGroups().put("paris", group);
		agentConfig.getResources().put("plain", new ResourceConfig());

		assertEquals(
			Optional.of(
				"Configuration - 2 mapping values of the monitors of the resources use the legacy syntax, which the next " +
					"version refuses: write each of them as an = expression (see the upgrade notes). First: " +
					"resourceGroups.paris.resources.web.monitors.service.simple.mapping.attributes.id: write = $1."
			),
			ConfigHelper.legacyMappingValues(agentConfig)
		);

		// This mapping writes neither type nor source
		assertEquals(Optional.empty(), ConfigHelper.legacyMappingTables(agentConfig));
	}

	@Test
	void legacyMappingTables() {
		final AgentConfig agentConfig = new AgentConfig();
		assertEquals(Optional.empty(), ConfigHelper.legacyMappingTables(agentConfig));

		final Connector connector = new Connector();
		connector.setMonitors(
			Map.of(
				// a written type
				"cpu",
				SimpleMonitorJob.simpleBuilder()
					.simple(Simple.builder().mapping(Mapping.builder().type(Mapping.Type.SIMPLE).build()).build())
					.build(),
				"disk",
				StandardMonitorJob.standardBuilder()
					// a written source
					.discovery(
						Discovery.builder()
							.mapping(Mapping.builder().source("${source::monitors.disk.discovery.sources.disks}").build())
							.build()
					)
					// forEachRowOf, which the parser set as the source
					.collect(
						MultiInstanceCollect.builder()
							.mapping(
								Mapping.builder()
									.forEachRowOf("${source::monitors.disk.collect.sources.stats}")
									.source("${source::monitors.disk.collect.sources.stats}")
									.build()
							)
							.build()
					)
					.build(),
				// forEachEntryOf, which the parser set as the source
				"fan",
				SimpleMonitorJob.simpleBuilder()
					.simple(
						Simple.builder()
							.mapping(Mapping.builder().forEachEntryOf("${source::x}").source("${source::x}").build())
							.build()
					)
					.build(),
				// neither
				"memory",
				SimpleMonitorJob.simpleBuilder().simple(Simple.builder().mapping(Mapping.builder().build()).build()).build()
			)
		);
		// two resources share one connector: its mappings count once
		final ResourceConfig shared = new ResourceConfig();
		shared.setConnector(connector);
		agentConfig.getResources().put("web-1", shared);
		agentConfig.getResources().put("web-2", shared);
		agentConfig.getResources().put("plain", new ResourceConfig());

		assertEquals(
			Optional.of(
				"Configuration - 2 mappings of the monitors of the resources set type or source, which are deprecated: " +
					"write forEachRowOf instead of source, and no type. " +
					"First: resources.web-1.monitors.cpu.simple.mapping."
			),
			ConfigHelper.legacyMappingTables(agentConfig)
		);
	}

	@Test
	void testDetectHostTypeFromAttribute() {
		assertNull(ConfigHelper.detectHostTypeFromAttribute(null, "resource"));
		assertNull(ConfigHelper.detectHostTypeFromAttribute("  ", "resource"));
		assertEquals(DeviceKind.LINUX, ConfigHelper.detectHostTypeFromAttribute("linux", "resource"));
		assertEquals(DeviceKind.WINDOWS, ConfigHelper.detectHostTypeFromAttribute("WIN", "resource"));
		// Unknown: detected by the engine, as if absent
		assertNull(ConfigHelper.detectHostTypeFromAttribute("bogus", "resource"));
		assertNull(ConfigHelper.detectHostTypeFromAttribute("library", "resource"));
	}

	@Test
	void testBuildHostConfigurationWithoutHostTypeLeavesItToDetection() {
		final ResourceConfig resourceConfig = ResourceConfig.builder()
			.attributes(new HashMap<>(Map.of(MetricsHubConstants.HOST_NAME, "server-1")))
			.jobTimeout(120L)
			.clockOffsetPeriod(3600L)
			.resolveHostnameToFqdn(false)
			.build();

		final HostConfiguration hostConfiguration = ConfigHelper.buildHostConfiguration(resourceConfig, Set.of(), "res");

		assertNull(hostConfiguration.getHostType());
		assertNull(hostConfiguration.getEffectiveHostType());
	}
}
