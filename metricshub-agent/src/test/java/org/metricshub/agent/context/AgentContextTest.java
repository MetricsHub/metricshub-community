package org.metricshub.agent.context;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;
import static org.metricshub.agent.helper.ConfigHelper.TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY;
import static org.metricshub.agent.helper.TestConstants.GRAFANA_DB_STATE_METRIC;
import static org.metricshub.agent.helper.TestConstants.GRAFANA_HEALTH_SOURCE_KEY;
import static org.metricshub.agent.helper.TestConstants.GRAFANA_HEALTH_SOURCE_REF;
import static org.metricshub.agent.helper.TestConstants.GRAFANA_MONITOR_JOB_KEY;
import static org.metricshub.agent.helper.TestConstants.GRAFANA_SERVICE_RESOURCE_CONFIG_KEY;
import static org.metricshub.agent.helper.TestConstants.HTTP_ACCEPT_HEADER;
import static org.metricshub.agent.helper.TestConstants.HTTP_KEY_TYPE;
import static org.metricshub.agent.helper.TestConstants.HTTP_SERVICE_URL;
import static org.metricshub.agent.helper.TestConstants.ID_ATTRIBUTE_KEY;
import static org.metricshub.agent.helper.TestConstants.PARIS_RESOURCE_GROUP_KEY;
import static org.metricshub.agent.helper.TestConstants.PARIS_SITE_VALUE;
import static org.metricshub.agent.helper.TestConstants.SERVER_1_RESOURCE_GROUP_KEY;
import static org.metricshub.agent.helper.TestConstants.SERVICE_VERSION_ATTRIBUTE_KEY;
import static org.metricshub.agent.helper.TestConstants.SITE_ATTRIBUTE_KEY;
import static org.metricshub.agent.helper.TestConstants.TEST_CONFIG_DIRECTORY_PATH;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.DEFAULT_KEYS;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.HOST_NAME;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.config.ResourceConfig;
import org.metricshub.agent.config.ResourceGroupConfig;
import org.metricshub.agent.fleet.AgentCredentialStore;
import org.metricshub.agent.opentelemetry.OtelConfigConstants;
import org.metricshub.agent.opentelemetry.client.HttpProtobufClient;
import org.metricshub.agent.opentelemetry.client.IOtelClient;
import org.metricshub.agent.security.PasswordEncrypt;
import org.metricshub.agent.service.TestHelper;
import org.metricshub.configuration.YamlConfigurationProvider;
import org.metricshub.engine.configuration.AdditionalConnector;
import org.metricshub.engine.configuration.ConnectorVariables;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.HttpMethod;
import org.metricshub.engine.connector.model.common.ResultContent;
import org.metricshub.engine.connector.model.monitor.SimpleMonitorJob;
import org.metricshub.engine.connector.model.monitor.task.Mapping;
import org.metricshub.engine.connector.model.monitor.task.Simple;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.connector.model.monitor.task.source.compute.ToTable;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.security.SecurityManager;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.snmp.SnmpExtension;
import org.mockito.MockedStatic;

class AgentContextTest {

	@BeforeAll
	static void loggingSetup() {
		TestHelper.configureGlobalLogger();
	}

	// Initialize the extension manager required by the agent context
	final ExtensionManager extensionManager = ExtensionManager.builder()
		.withProtocolExtensions(List.of(new SnmpExtension()))
		.withConfigurationProviderExtensions(List.of(new YamlConfigurationProvider()))
		.build();

	@Test
	void testInitialize() throws IOException {
		try (final AgentContext agentContext = new AgentContext(TEST_CONFIG_DIRECTORY_PATH, extensionManager)) {
			assertInitializedAgentContext(agentContext);
		}
	}

	@Test
	void testInitializeWithGivenConnectorStore() throws IOException {
		final ConnectorStore connectorStore;
		try (final AgentContext built = new AgentContext(TEST_CONFIG_DIRECTORY_PATH, extensionManager)) {
			connectorStore = built.getConnectorStore();
		}

		try (
			final AgentContext agentContext = new AgentContext(TEST_CONFIG_DIRECTORY_PATH, extensionManager, connectorStore)
		) {
			// The given store is used as is, and the context is complete
			assertSame(connectorStore, agentContext.getConnectorStore());
			assertInitializedAgentContext(agentContext);
		}
	}

	/**
	 * Body of {@link #testInitialize()} moved to a helper so it can run inside try-with-resources
	 * without an extra level of indentation on every line.
	 */
	private static void assertInitializedAgentContext(final AgentContext agentContext) {
		assertNotNull(agentContext.getAgentInfo(), "AgentInfo should not be null");
		assertNotNull(agentContext.getConfigDirectory(), "ConfigDirectory should not be null");
		assertNotNull(agentContext.getPid(), "PID should not be null");

		final AgentConfig agentConfig = agentContext.getAgentConfig();
		assertNotNull(agentConfig, "AgentConfig should not be null");

		final Map<String, ResourceGroupConfig> resourceGroupsConfig = agentConfig.getResourceGroups();
		assertNotNull(resourceGroupsConfig, "ResourceGroupsConfig should not be null");
		final ResourceGroupConfig resourceGroupConfig = resourceGroupsConfig.get(PARIS_RESOURCE_GROUP_KEY);
		assertNotNull(resourceGroupConfig, "ResourceGroupConfig should not be null");
		final Map<String, ResourceConfig> resourcesConfigInTheGroup = resourceGroupConfig.getResources();
		assertNotNull(resourcesConfigInTheGroup, "ResourcesConfigInTheGroup should not be null");
		assertNotNull(resourcesConfigInTheGroup.get(SERVER_1_RESOURCE_GROUP_KEY), "ResourceConfig should not be null");
		final ResourceConfig grafanaServiceResourceConfig = resourcesConfigInTheGroup.get(
			GRAFANA_SERVICE_RESOURCE_CONFIG_KEY
		);
		assertNotNull(grafanaServiceResourceConfig, "GrafanaServiceResourceConfig should not be null");
		final Map<String, String> attributesConfig = grafanaServiceResourceConfig.getAttributes();
		assertNotNull(attributesConfig, "AttributesConfig should not be null");
		assertEquals(PARIS_SITE_VALUE, attributesConfig.get(SITE_ATTRIBUTE_KEY), "Site attribute should match");

		final Map<String, String> attributes = new LinkedHashMap<>();
		attributes.put(ID_ATTRIBUTE_KEY, "$1");
		attributes.put(SERVICE_VERSION_ATTRIBUTE_KEY, "$3");

		final Simple simple = Simple.builder()
			.sources(
				Map.of(
					GRAFANA_HEALTH_SOURCE_KEY,
					HttpSource.builder()
						.header(HTTP_ACCEPT_HEADER)
						.method(HttpMethod.GET)
						.resultContent(ResultContent.BODY)
						.url(HTTP_SERVICE_URL)
						.key(GRAFANA_HEALTH_SOURCE_REF)
						.type(HTTP_KEY_TYPE)
						.computes(List.of(ToTable.builder().type("toTable").build()))
						.build()
				)
			)
			.mapping(
				Mapping.builder()
					.source(GRAFANA_HEALTH_SOURCE_REF)
					.attributes(attributes)
					.metrics(Map.of(GRAFANA_DB_STATE_METRIC, "$2"))
					.build()
			)
			.build();

		simple.setSourceDep(List.of(Set.of(GRAFANA_HEALTH_SOURCE_KEY)));

		final SimpleMonitorJob simpleMonitorJobExpected = SimpleMonitorJob.simpleBuilder()
			.keys(DEFAULT_KEYS)
			.simple(simple)
			.metrics(new HashMap<>())
			.build();
		final Map<String, SimpleMonitorJob> expectedMonitors = Map.of(GRAFANA_MONITOR_JOB_KEY, simpleMonitorJobExpected);
		assertEquals(expectedMonitors, grafanaServiceResourceConfig.getMonitors(), "Monitors should match");

		// Multi-hosts checks
		final ResourceConfig server2ResourceConfig = resourcesConfigInTheGroup.get("snmp-resources-1-server-2");
		assertNotNull(server2ResourceConfig, "Server2ResourceConfig should not be null");
		assertEquals("server-2", server2ResourceConfig.getAttributes().get(HOST_NAME), "host.name should match");
		final ResourceConfig server3ResourceConfig = resourcesConfigInTheGroup.get("snmp-resources-2-server-3");
		assertEquals("server-3", server3ResourceConfig.getAttributes().get(HOST_NAME), "host.name should match");
		assertNotNull(server3ResourceConfig, "Server3ResourceConfig should not be null");

		// Check the TelemetryManager map is correctly created
		final Map<String, Map<String, TelemetryManager>> telemetryManagers = agentContext.getTelemetryManagers();
		final Map<String, TelemetryManager> parisTelemetryManagers = telemetryManagers.get(PARIS_RESOURCE_GROUP_KEY);
		assertEquals(4, parisTelemetryManagers.size(), "TelemetryManagers size should match");

		// Check otel: is kept with the destinations, as written
		assertEquals(
			Map.of(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL, "noop"),
			agentConfig.getOtelDestinations().get(AgentConfig.OTEL)
		);

		// Make sure the engine is notified with configuredConnectorId
		assertEquals(
			"MetricsHub-Configured-Connector-paris-grafana-service",
			parisTelemetryManagers.get(GRAFANA_SERVICE_RESOURCE_CONFIG_KEY).getHostConfiguration().getConfiguredConnectorId(),
			"ConfiguredConnectorId should match"
		);

		// The period of the clock offset measurement of the resource group, in seconds
		assertEquals(
			1800,
			parisTelemetryManagers.get(GRAFANA_SERVICE_RESOURCE_CONFIG_KEY).getHostConfiguration().getClockOffsetPeriod()
		);
	}

	@Test
	void testInitializeWithTopLevelResources() throws IOException {
		// Create the agent context using the configuration file path
		try (
			final AgentContext agentContext = new AgentContext(
				"src/test/resources/config/top-level-resource-agent-context-test",
				extensionManager
			)
		) {
			// Check AgentContext fields
			assertNotNull(agentContext.getAgentInfo(), "AgentInfo should not be null");
			assertNotNull(agentContext.getConfigDirectory(), "ConfigDirectory should not be null");
			assertNotNull(agentContext.getPid(), "PID should not be null");

			// Verify that the agent configuration is not null
			final AgentConfig agentConfig = agentContext.getAgentConfig();
			assertNotNull(agentConfig, "AgentConfig should not be null");

			// Check whether top-level resources are included in the telemetry managers
			final Map<String, Map<String, TelemetryManager>> telemetryManagers = agentContext.getTelemetryManagers();
			assertEquals(2, telemetryManagers.size(), "TelemetryManagers size should be 2");

			// Check the presence of the top-level resources and the resources inside resource groups
			assertNotNull(
				telemetryManagers.get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY).get("server-2"),
				"server-2 should not be null"
			);
			assertNotNull(telemetryManagers.get(PARIS_RESOURCE_GROUP_KEY).get("server-1"), "server-1 should not be null");
		}
	}

	@Test
	void testInitializeWithConnectorVariables() throws IOException {
		try (
			final AgentContext agentContext = new AgentContext(
				"src/test/resources/config/metricshub-connectorVariables",
				extensionManager
			)
		) {
			assertConnectorVariablesContext(agentContext);
		}
	}

	/**
	 * Body of {@link #testInitializeWithConnectorVariables()} moved to a helper so it can run
	 * inside try-with-resources without an extra level of indentation on every line.
	 */
	private static void assertConnectorVariablesContext(final AgentContext agentContext) {
		assertNotNull(agentContext.getAgentInfo(), "AgentInfo should not be null");
		assertNotNull(agentContext.getConfigDirectory(), "ConfigDirectory should not be null");
		assertNotNull(agentContext.getPid(), "PID should not be null");

		final AgentConfig agentConfig = agentContext.getAgentConfig();
		assertNotNull(agentConfig, "AgentConfig should not be null");

		final ResourceConfig resourceConfig = agentConfig.getResourceGroups()
			.get(PARIS_RESOURCE_GROUP_KEY)
			.getResources()
			.get(SERVER_1_RESOURCE_GROUP_KEY);

		final Map<String, AdditionalConnector> additionalConnectors = resourceConfig.getAdditionalConnectors();
		// Check the number of additional connectors
		assertEquals(5, additionalConnectors.size(), "AdditionalConnectors size should be 5");

		final Map<String, ConnectorVariables> variables = resourceConfig.getConnectorVariables();

		// Check the number of configured ConnectorVariables
		assertEquals(4, variables.size(), "ConnectorVariables size should be 4");

		AdditionalConnector pureStorageREST = AdditionalConnector.builder()
			.uses("PureStorageREST")
			.variables(Map.of("restQueryPath", "/pure/api/v2"))
			.force(false)
			.build();
		assertEquals(pureStorageREST, additionalConnectors.get("PureStorageREST"), "PureStorageREST should match");
		AdditionalConnector windows = AdditionalConnector.builder()
			.uses("Windows")
			.variables(Map.of("osType", "windows"))
			.build();
		AdditionalConnector linux = AdditionalConnector.builder().uses("Linux").variables(null).build();
		AdditionalConnector ipmiTool = AdditionalConnector.builder().uses("IpmiTool").variables(Map.of()).build();
		AdditionalConnector linuxProcess = AdditionalConnector.builder().uses("LinuxProcess").build();
		final Map<String, AdditionalConnector> expectedAdditionalConnectors = new LinkedHashMap<>();

		expectedAdditionalConnectors.put("PureStorageREST", pureStorageREST);
		expectedAdditionalConnectors.put("Windows", windows);
		expectedAdditionalConnectors.put("Linux", linux);
		expectedAdditionalConnectors.put("IpmiTool", ipmiTool);
		expectedAdditionalConnectors.put("LinuxProcess", linuxProcess);
		assertEquals(expectedAdditionalConnectors, additionalConnectors, "AdditionalConnectors should match");
	}

	@Test
	void testInitializeWithEnvironmentVariables() throws IOException {
		try (
			final AgentContext agentContext = new AgentContext(
				"src/test/resources/config/metricshub-environmentVariables",
				extensionManager
			)
		) {
			assertNotEquals(
				"${env::JAVA_HOME}",
				agentContext.getAgentConfig().getOutputDirectory(),
				"Output directory should not be the same"
			);
		}
	}

	@Test
	void testCloseStopsServicesKeepsFieldsAndIsIdempotent() throws IOException {
		final AgentContext agentContext = new AgentContext(TEST_CONFIG_DIRECTORY_PATH, extensionManager);

		// Sanity: heavy state is populated before close()
		assertNotNull(agentContext.getTelemetryManagers(), "TelemetryManagers should be populated before close");
		assertNotNull(agentContext.getConnectorStore(), "ConnectorStore should be populated before close");
		assertNotNull(agentContext.getMetricsExporter(), "MetricsExporter should be populated before close");
		assertNotNull(agentContext.getTaskSchedulingService(), "TaskSchedulingService should be populated before close");
		assertNotNull(
			agentContext.getOtelCollectorProcessService(),
			"OtelCollectorProcessService should be populated before close"
		);
		assertFalse(agentContext.isClosed(), "Context should not be closed initially");

		agentContext.close();

		// The context reports closed, but every field survives: threads that grabbed this
		// context just before it was replaced must see a stopped-but-intact object, never null.
		assertTrue(agentContext.isClosed(), "Context should report closed after close()");
		assertNotNull(agentContext.getTelemetryManagers(), "TelemetryManagers should survive close");
		assertNotNull(agentContext.getConnectorStore(), "ConnectorStore should survive close");
		assertNotNull(agentContext.getMetricsExporter(), "MetricsExporter should survive close");
		assertNotNull(agentContext.getTaskSchedulingService(), "TaskSchedulingService should survive close");
		assertNotNull(agentContext.getOtelCollectorProcessService(), "OtelCollectorProcessService should survive close");
		assertNotNull(agentContext.getAgentInfo(), "AgentInfo should survive close() for diagnostics");
		assertNotNull(agentContext.getAgentConfig(), "AgentConfig should survive close() for diagnostics");
		assertNotNull(agentContext.getConfigDirectory(), "ConfigDirectory should survive close() for diagnostics");

		// close() is idempotent
		assertDoesNotThrow(agentContext::close, "close() should be idempotent");
		assertTrue(agentContext.isClosed(), "Context should still report closed");
	}

	@ParameterizedTest
	@CsvSource(
		delimiter = '|',
		value = {
			"'central:\n  metrics:\n    endpoint: http://metrics.example.com/v1' | central.metrics.endpoint",
			"'central:\n  metrics:\n    headers:\n      Authorization: Bearer x' | central.metrics.headers",
			"'central:\n  metrics:\n    timeout: 0' | central.metrics.timeout" }
	)
	void testOtelSettingsTheAgentCannotRunWithAreRefused(
		final String yaml,
		final String named,
		@TempDir final Path configDirectory
	) throws IOException {
		Files.writeString(configDirectory.resolve("metricshub.yaml"), yaml.replace("\\n", "\n"));
		final IllegalStateException refused = assertThrows(
			IllegalStateException.class,
			() -> new AgentContext(configDirectory.toString(), extensionManager).close()
		);
		assertTrue(refused.getMessage().contains(named), refused.getMessage());
	}

	@ParameterizedTest
	@CsvSource(
		delimiter = '|',
		value = {
			"'otel/:\n  otel.exporter.otlp.metrics.protocol: noop'                                       | 'otel/: the id'",
			"'otel/lab:'                                                                                 | otel/lab must hold",
			"'otel/lab:\n  otel.exporter.otlp.metrics.auth: central'                                     | otel/lab.otel.exporter.otlp.metrics.auth",
			"'otel/lab:\n  otel.exporter.otlp.metrics.timeout: 0'                                        | otel/lab.otel.exporter.otlp.metrics.timeout",
			"'otel/lab:\n  otel.exporter.otlp.metrics.headers:\n    Authorization: x'                     | otel/lab.otel.exporter.otlp.metrics.headers must be a value",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:1/v1/metrics\n  otel.exporter.otlp.metrics.headers: Bearer secret-token'                     | 'otel/lab.otel.exporter.otlp.metrics.headers: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:1/v1/metrics\n  otel.exporter.otlp.metrics.headers: Bad Name=secret-token'                   | 'otel/lab.otel.exporter.otlp.metrics.headers: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:1\n  otel.exporter.otlp.metrics.headers: X+Site=secret-token'                                | 'otel/lab.otel.exporter.otlp.metrics.headers: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:1\n  otel.exporter.otlp.metrics.headers: X-Key-Bin=secret-token'                             | 'otel/lab.otel.exporter.otlp.metrics.headers: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:1\n  otel.exporter.otlp.metrics.headers: X-Key=secrét-token'                                 | 'otel/lab.otel.exporter.otlp.metrics.headers: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: https://collector:4317/v1/metrics?api_key=secret-token'                         | 'otel/lab: the metrics destination cannot be built: a gRPC endpoint is a host and a port'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: https://user:secret-token@collector:4317'                                   | 'otel/lab.otel.exporter.otlp.metrics.endpoint: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.protocol: http/protobuf\n  otel.exporter.otlp.metrics.endpoint: https://user:secret-token@collector:4318/v1/metrics' | 'otel/lab.otel.exporter.otlp.metrics.endpoint: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: grpc://collector:4317'                  | 'otel/lab.otel.exporter.otlp.metrics.endpoint: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: file:/tmp'                              | 'otel/lab.otel.exporter.otlp.metrics.endpoint: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: mailto:user@example.com'                | 'otel/lab.otel.exporter.otlp.metrics.endpoint: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: mailto:123@example.com'                 | 'otel/lab.otel.exporter.otlp.metrics.endpoint: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:99999/v1/metrics'      | 'otel/lab.otel.exporter.otlp.metrics.endpoint: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:0/v1/metrics'          | 'otel/lab.otel.exporter.otlp.metrics.endpoint: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.protocol: http/protobuf\n  otel.exporter.otlp.metrics.endpoint: http:///v1/metrics' | 'otel/lab.otel.exporter.otlp.metrics.endpoint: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.protocol: http/protobuf\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:1/v1/metrics\n  otel.exporter.otlp.metrics.headers: Host=secret-token' | 'otel/lab.otel.exporter.otlp.metrics.headers: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.protocol: grpc'                                    | 'otel/lab: otel.exporter.otlp.metrics.endpoint is required'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://bad host:4317'                    | 'otel/lab.otel.exporter.otlp.metrics.endpoint: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.protocol: http/protobuf\n  otel.exporter.otlp.metrics.endpoint: https://collector:4318/v1/metrics#backup' | 'otel/lab.otel.exporter.otlp.metrics.endpoint: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:1\n  otel.exporter.otlp.metrics.headers: User-Agent=site' | 'otel/lab: the metrics destination cannot be built: the grpc client never sends the header User-Agent as configured'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:1\n  otel.exporter.otlp.metrics.headers: TE=trailers' | 'otel/lab: the metrics destination cannot be built: the grpc client never sends the header TE as configured'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:1\n  otel.exporter.otlp.metrics.headers: grpc-encoding=gzip' | 'otel/lab: the metrics destination cannot be built: the grpc client never sends the header grpc-encoding as configured'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.protocol: http/protobuf\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:1/v1/metrics\n  otel.exporter.otlp.metrics.headers: Content-Type=application/json' | 'otel/lab: the metrics destination cannot be built: the http/protobuf client never sends the header Content-Type as configured'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:1\n  otel.exporter.otlp.metrics.headers: \",\"' | 'otel/lab.otel.exporter.otlp.metrics.headers: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:1\n  otel.exporter.otlp.metrics.headers: \",Authorization=secret-token\"' | 'otel/lab.otel.exporter.otlp.metrics.headers: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:1\n  otel.exporter.otlp.metrics.headers: Authorization=secret-token,' | 'otel/lab.otel.exporter.otlp.metrics.headers: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: https://x:4317\n  otel.exporter.otlp.metrics.certificate: secret-token.crt' | 'otel/lab: otel.exporter.otlp.metrics.certificate cannot be read as PEM certificates'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: https://x:4317\n  otel.exporter.otlp.metrics.certificate: ${env::METRICSHUB_TEST_UNSET_CERTIFICATE:-secret-token.crt}' | 'otel/lab: otel.exporter.otlp.metrics.certificate cannot be read as PEM certificates'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: \"[fe80::1%25eth0]:4317\"' | 'otel/lab.otel.exporter.otlp.metrics.endpoint: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.protocol: http/protobuf\n  otel.exporter.otlp.metrics.endpoint: http://[fe80::1%25eth0]:4318/v1/metrics' | 'otel/lab.otel.exporter.otlp.metrics.endpoint: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.protocol: http/protobuf\n  otel.exporter.otlp.metrics.endpoint: http://127.0.0.1:1/v1/metrics\n  otel.exporter.otlp.metrics.headers: Authorization=Bearer secret-token,authorization=Bearer secret-token' | 'otel/lab.otel.exporter.otlp.metrics.headers: invalid value'",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: https://x:4317\n  otel.exporter.otlp.metrics.certificate: pom.xml' | 'otel/lab: otel.exporter.otlp.metrics.certificate cannot be read as PEM certificates'" }
	)
	void testOtelDestinationsTheAgentCannotRunWithAreRefused(
		final String yaml,
		final String named,
		@TempDir final Path configDirectory
	) throws IOException {
		Files.writeString(configDirectory.resolve("metricshub.yaml"), yaml.replace("\\n", "\n"));
		final Exception refused = assertThrows(
			Exception.class,
			() -> new AgentContext(configDirectory.toString(), extensionManager).close()
		);
		assertTrue(refused.getMessage().contains(named), refused.getMessage());
		assertFalse(refused.getMessage().contains("secret-token"), "never a header value nor a certificate path");
	}

	@ParameterizedTest
	@CsvSource({ "collector:4317", "[::1]:4317", "HTTPS://collector:4318/v1/metrics", "http://[::1]:4318" })
	void testOtelDestinationEndpointsTheClientCanSendToAreAccepted(final String endpoint) throws IOException {
		final AgentConfig config = AgentContext.newAgentConfigObjectMapper(extensionManager)
			.readValue("otel/lab:\n  otel.exporter.otlp.metrics.endpoint: '%s'\n".formatted(endpoint), AgentConfig.class);

		assertEquals(
			endpoint,
			config.getOtelDestinations().get("otel/lab").get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT)
		);
	}

	@Test
	void testOtelDestinationsAreReadInTheirOrderOtherUnknownKeysIgnored() throws IOException {
		final AgentConfig config = AgentContext.newAgentConfigObjectMapper(extensionManager).readValue("""
			otel/zeta:
			  otel.exporter.otlp.metrics.protocol: noop
			  otel.exporter.otlp.metrics.endpoint: collector:4317
			  otel.exporter.otlp.metrics.headers: ''
			unknownKey: 1
			otel/alpha:
			  otel.exporter.otlp.metrics.protocol: http/protobuf
			  otel.exporter.otlp.metrics.timeout: 5s
			  otel.exporter.otlp.metrics.endpoint: HTTPS://collector.example.com:4318/v1/metrics
			  otel.exporter.otlp.metrics.headers: X-Token=${env::METRICSHUB_TEST_UNSET_TOKEN:-x}
			""", AgentConfig.class);
		assertEquals(List.of("otel/zeta", "otel/alpha"), List.copyOf(config.getOtelDestinations().keySet()));
		// Kept as read: the startup substitutes the merged configuration once, before it is read, never twice
		assertEquals(
			Map.of(
				OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL,
				"http/protobuf",
				OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_TIMEOUT,
				"5s",
				OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT,
				"HTTPS://collector.example.com:4318/v1/metrics",
				OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_HEADERS,
				"X-Token=${env::METRICSHUB_TEST_UNSET_TOKEN:-x}"
			),
			config.getOtelDestinations().get("otel/alpha")
		);
	}

	@Test
	void testAnOtelDestinationSplitOverTwoFilesIsMerged(@TempDir final Path configDirectory) throws IOException {
		Files.writeString(
			configDirectory.resolve("metricshub.yaml"),
			"otel/lab:\n  otel.exporter.otlp.metrics.protocol: http/protobuf\n"
		);
		Files.writeString(
			configDirectory.resolve("lab.yaml"),
			"otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://localhost:14318/v1/metrics\n"
		);
		try (AgentContext agentContext = new AgentContext(configDirectory.toString(), extensionManager)) {
			assertEquals(
				Map.of(
					OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL,
					"http/protobuf",
					OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT,
					"http://localhost:14318/v1/metrics"
				),
				agentContext.getAgentConfig().getOtelDestinations().get("otel/lab")
			);
			final HttpProtobufClient lab = (HttpProtobufClient) agentContext.getMetricsExporter().getClients().get(0);
			assertEquals("otel/lab", lab.getName());
		}
	}

	/**
	 * An enabled Central with central.auth, not enrolled yet: the agent will send its metrics to Central, without a
	 * metrics URL before the enrollment.
	 */
	private static final String CENTRAL = """
		central:
		  enabled: true
		  auth:
		    issuerUrl: http://127.0.0.1:4320
		    enrollmentKey: mh_enr_test
		""";

	@ParameterizedTest
	@CsvSource(
		delimiter = '|',
		value = {
			"-        | none         | ''                                                                     | GrpcClient                    | ''",
			"-        | central      | ''                                                                     | ''                            | ''",
			"-        | central      | 'otel:\n  otel.exporter.otlp.metrics.append_resource_attributes: true' | ''                            | ''",
			"-        | central      | 'otel:\n  otel.exporter.otlp.metrics.endpoint: http://localhost:4317'   | GrpcClient                    | ''",
			"-        | central-off-metrics | ''                                                                     | GrpcClient                    | ''",
			"-        | central-off  | ''                                                                     | GrpcClient                    | ''",
			"-        | headers-only | ''                                                                     | GrpcClient                    | ''",
			"enrolled | none         | ''                                                                     | HttpProtobufClient            | https://central.example.com/v1/metrics",
			"enrolled | none         | 'otel:\n  otel.exporter.otlp.metrics.endpoint: http://localhost:4317'   | HttpProtobufClient,GrpcClient | https://central.example.com/v1/metrics",
			"enrolled | metrics-only | ''                                                                     | HttpProtobufClient            | https://metrics.example.com/override",
			"enrolled | central-off  | ''                                                                     | GrpcClient                    | ''",
			"-        | none         | 'otel/lab:\n  otel.exporter.otlp.metrics.protocol: noop'               | ''                            | ''",
			"-        | none         | 'otel:\n  otel.exporter.otlp.metrics.append_resource_attributes: true\notel/lab:\n  otel.exporter.otlp.metrics.protocol: noop' | '' | ''",
			"-        | none         | 'otel:\n  otel.exporter.otlp.metrics.endpoint: http://localhost:4317\notel/lab:\n  otel.exporter.otlp.metrics.protocol: noop' | GrpcClient | ''",
			"-        | central      | 'otel/lab:\n  otel.exporter.otlp.metrics.protocol: http/protobuf\n  otel.exporter.otlp.metrics.endpoint: http://localhost:14318/v1/metrics' | HttpProtobufClient | ''" }
	)
	void testTheDefaultDestinationAppliesOnlyWithoutCentralAndWithoutOtel(
		final String identity,
		final String central,
		final String otel,
		final String clients,
		final String centralEndpoint,
		@TempDir final Path configDirectory,
		@TempDir final Path security
	) throws IOException {
		final String centralYaml = switch (central) {
			case "central" -> CENTRAL;
			case "central-off-metrics" -> CENTRAL + "  metrics:\n    enabled: false\n";
			case "central-off" -> CENTRAL.replace("enabled: true", "enabled: false");
			case "headers-only" ->
				"central:\n  enabled: true\n  url: https://central.example.com\n  headers:\n    X-Site: lab\n";
			case "metrics-only" -> "central:\n  metrics:\n    endpoint: https://metrics.example.com/override\n";
			default -> "";
		};
		Files.writeString(configDirectory.resolve("metricshub.yaml"), centralYaml + otel + "\n");
		if ("enrolled".equals(identity)) {
			final AgentCredentialStore store = new AgentCredentialStore(security);
			store.beginAttempt("a5ccfb10-f1fa-4ae9-803d-32bd1b74b49d", "proof".getBytes(StandardCharsets.US_ASCII));
			store.complete("0192a6f4-7c1e-7b3a-9f20-4d5e6a7b8c91", "secret".toCharArray());
			store.writeBootstrap(
				"""
					{"issuer_url": "https://central.example.com", "opamp_url": "https://central.example.com/v1/opamp",
					 "tunnel_url": "wss://central.example.com/ws/agent", "metrics_url": "https://central.example.com/v1/metrics"}"""
					.getBytes(StandardCharsets.UTF_8)
			);
		}

		// The security directory of this test, never the machine's
		try (MockedStatic<PasswordEncrypt> passwordEncrypt = mockStatic(PasswordEncrypt.class, CALLS_REAL_METHODS)) {
			passwordEncrypt.when(() -> PasswordEncrypt.getKeyStoreFile(anyBoolean()))
				.thenReturn(security.resolve(SecurityManager.METRICSHUB_KEY_STORE_FILE_NAME).toFile());
			final AgentContext agentContext = new AgentContext(configDirectory.toString(), extensionManager);
			try {
				final List<IOtelClient> built = agentContext.getMetricsExporter().getClients();
				// The appending ones too: an otel: holding only append_resource_attributes is no destination either
				assertEquals(
					clients,
					Stream.concat(built.stream(), agentContext.getMetricsExporter().getAppendingClients().stream())
						.map(client -> client.getClass().getSimpleName())
						.collect(Collectors.joining(","))
				);
				if (!centralEndpoint.isEmpty()) {
					assertEquals(centralEndpoint, ((HttpProtobufClient) built.get(0)).getUri().toString());
					assertTrue(agentContext.getAgentConfig().getCentral().isEnabled(), "a central: block without enabled");
				}
			} finally {
				agentContext.close();
			}
		}
	}
}
