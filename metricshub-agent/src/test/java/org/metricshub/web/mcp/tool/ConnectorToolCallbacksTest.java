package org.metricshub.web.mcp.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.helper.ConfigHelper;
import org.metricshub.engine.configuration.AdditionalConnector;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.ICommandTransportExtension;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.command.CommandTransport;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.wmi.WmiConfiguration;
import org.metricshub.web.AgentContextHolder;
import org.springframework.ai.tool.ToolCallback;

class ConnectorToolCallbacksTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final String HOSTNAME = "host-01";
	private static final String TEMPLATE = "TestTemplateWithTool";

	private AgentContextHolder agentContextHolder;
	private TelemetryManager telemetryManager;

	@BeforeEach
	void setUp() {
		final ConnectorStore connectorStore = new ConnectorStore(Paths.get("src", "test", "resources", "mcp", "tool"));
		telemetryManager = TelemetryManager.builder()
			.connectorStore(connectorStore)
			.hostConfiguration(
				HostConfiguration.builder().hostId(HOSTNAME).hostname(HOSTNAME).hostType(DeviceKind.LINUX).build()
			)
			.build();

		final AgentContext agentContext = mock(AgentContext.class);
		when(agentContext.getConnectorStore()).thenReturn(connectorStore);
		when(agentContext.getExtensionManager()).thenReturn(ExtensionManager.empty());
		when(agentContext.getTelemetryManagers()).thenReturn(Map.of("group", Map.of(HOSTNAME, telemetryManager)));
		agentContextHolder = new AgentContextHolder(agentContext);
	}

	@AfterEach
	void tearDown() {
		System.clearProperty(HostTools.DESTRUCTIVE_TOOLS_FLAG);
	}

	@Test
	void testDestructiveToolsAreBuiltWhateverTheFlag() {
		// The flag applies where the tools are exposed, not where they are built: Central gets them all
		final List<ToolCallback> callbacks = ConnectorToolCallbacks.from(agentContextHolder.getAgentContext());

		assertEquals(
			List.of("TestConnectorWithTool_listThings", "TestConnectorWithTool_readNotes", "TestConnectorWithTool_reboot"),
			names(callbacks)
		);
		assertTrue(((DynamicToolCallback) callbacks.get(2)).isDestructive());
		// The agent's MCP servers render the result of a connector tool
		assertTrue(callbacks.stream().allMatch(callback -> ((DynamicToolCallback) callback).isRendered()));
	}

	@Test
	void testToolRunsTheConnectorSourcesOnTheHost() throws Exception {
		final ToolCallback callback = ConnectorToolCallbacks.from(agentContextHolder.getAgentContext()).get(0);
		assertEquals("Lists the things whose name matches a pattern.", callback.getToolDefinition().description());

		final JsonNode result = MAPPER.readTree(
			callback.call("{\"hostname\":[\"host-01\"],\"pattern\":\"^b\",\"owner\":\"me\"}")
		);

		final JsonNode response = result.get("hosts").get(0).get("response");
		assertEquals("table", response.get("type").asText());
		assertEquals(List.of("name", "value"), MAPPER.convertValue(response.get("columns"), List.class));
		assertEquals(List.of(List.of("beta", "2-me")), MAPPER.convertValue(response.get("rows"), List.class));

		// The collected telemetry manager was left alone
		assertEquals(0, telemetryManager.getMonitors().size());
	}

	/**
	 * A tool without columns whose result source ends in text returns that text as it is: no table, no split on ";".
	 */
	@Test
	void testTextToolReturnsItsText() throws Exception {
		final ToolCallback callback = ConnectorToolCallbacks.from(agentContextHolder.getAgentContext()).get(1);
		final JsonNode response = MAPPER.readTree(callback.call("{\"hostname\":[\"host-01\"]}"))
			.get("hosts")
			.get(0)
			.get("response");
		// Exactly what the script printed: the ";" inside a line kept, no ";" added at the end of a line
		assertEquals("text", response.get("type").asText());
		assertEquals("first note\nsecond, then a semicolon; here\n", response.get("text").asText());
		assertTrue(response.get("rows") == null, response.toString());
	}

	@Test
	void testToolsOfEveryResourceStoreRunOnTheResourceWithTheTool() throws Exception {
		final ConnectorStore connectorStore = telemetryManager.getConnectorStore();
		// host-01 is in two resources, the second one with an additional connector; on host-02, another connector
		// has the same identifier
		final ConnectorStore otherConnectorStore = connectorStore.newConnectorStore();
		otherConnectorStore.addOne("myThing", connectorStore.getStore().get("TestConnectorWithTool"));
		resources(
			telemetryManager,
			telemetryManager(HOSTNAME, resolved(connectorStore, "omega")),
			telemetryManager("host-02", otherConnectorStore)
		);

		final List<ToolCallback> callbacks = ConnectorToolCallbacks.from(agentContextHolder.getAgentContext());

		assertEquals(
			List.of(
				"myThing_showThing",
				"myThing_listThings",
				"myThing_readNotes",
				"myThing_reboot",
				"TestConnectorWithTool_listThings",
				"TestConnectorWithTool_readNotes",
				"TestConnectorWithTool_reboot",
				"TestTemplateWithTool_showThing"
			),
			names(callbacks)
		);

		final JsonNode result = MAPPER.readTree(callbacks.get(0).call("{\"hostname\":[\"host-01\",\"host-02\"]}"));
		assertEquals(List.of(List.of("omega")), MAPPER.convertValue(response(result, HOSTNAME).get("rows"), List.class));
		assertEquals(
			"Connector myThing has no tool showThing on host host-02.",
			response(result, "host-02").get("error").asText()
		);

		// The template itself, with its default variables
		final JsonNode defaultResult = MAPPER.readTree(callbacks.get(7).call("{\"hostname\":[\"host-01\"]}"));
		assertEquals(
			List.of(List.of("alpha")),
			MAPPER.convertValue(response(defaultResult, HOSTNAME).get("rows"), List.class)
		);
	}

	@Test
	void testToolRunsOnlyWhereTheVariablesLeaveItAsAdvertised() throws Exception {
		final ConnectorStore connectorStore = telemetryManager.getConnectorStore();
		// host-02 is in two resources, the second one as host-01's
		resources(
			telemetryManager(HOSTNAME, resolved(connectorStore, "omega")),
			telemetryManager("host-02", resolved(connectorStore, "delta")),
			telemetryManager("host-02", resolved(connectorStore, "omega")),
			telemetryManager("host-03", resolved(connectorStore, "delta"))
		);

		final ToolCallback callback = ConnectorToolCallbacks.from(agentContextHolder.getAgentContext()).get(0);

		// The arguments were completed with the default of host-01's connector, the advertised one
		final JsonNode result = MAPPER.readTree(callback.call("{\"hostname\":[\"host-01\",\"host-02\",\"host-03\"]}"));
		assertEquals(List.of(List.of("omega")), MAPPER.convertValue(response(result, HOSTNAME).get("rows"), List.class));
		assertEquals(List.of(List.of("omega")), MAPPER.convertValue(response(result, "host-02").get("rows"), List.class));
		assertEquals(
			"Connector myThing declares tool showThing otherwise on host host-03, through its variables: another description, other parameters or another destructive flag.",
			response(result, "host-03").get("error").asText()
		);
	}

	@Test
	void testUnknownHostIsReported() throws Exception {
		final ToolCallback callback = ConnectorToolCallbacks.from(agentContextHolder.getAgentContext()).get(0);

		final JsonNode result = MAPPER.readTree(callback.call("{\"hostname\":[\"nope\"],\"owner\":\"me\"}"));

		assertEquals("Host nope is not configured.", result.get("hosts").get(0).get("response").get("error").asText());
	}

	/**
	 * On the agent's own Windows host reached by WMI without a username, a tool's command line runs locally, as in
	 * detection and collect: WMI could not run it.
	 */
	@Test
	void testToolRunsItsCommandLineLocallyOnTheAgentHost() throws Exception {
		final TelemetryManager agentHost = TelemetryManager.builder()
			.connectorStore(new ConnectorStore(Paths.get("src", "test", "resources", "mcp", "tool-local")))
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(HOSTNAME)
					.hostname(HOSTNAME)
					.hostType(DeviceKind.WINDOWS)
					.configurations(Map.of(WmiConfiguration.class, WmiConfiguration.builder().hostname(HOSTNAME).build()))
					.build()
			)
			.build();
		// Set by the host's detection
		agentHost.getHostProperties().setLocalhost(true);
		resources(agentHost);
		final IProtocolExtension wmi = commandLineExtension("wmi", true);
		final IProtocolExtension osCommand = commandLineExtension("oscommand", false);
		final CommandTransport transport = mock(CommandTransport.class);
		when(transport.execute(any())).thenReturn("agent-host");
		when(((ICommandTransportExtension) osCommand).openCommandTransport(any(), anyBoolean())).thenReturn(transport);
		final AgentContext agentContext = agentContextHolder.getAgentContext();
		when(agentContext.getExtensionManager()).thenReturn(
			ExtensionManager.builder().withProtocolExtensions(List.of(wmi, osCommand)).build()
		);

		final ToolCallback callback = ConnectorToolCallbacks.from(agentContext)
			.stream()
			.filter(candidate -> "LocalCommandTool_showHostname".equals(candidate.getToolDefinition().name()))
			.findFirst()
			.orElseThrow();
		final JsonNode result = MAPPER.readTree(callback.call("{\"hostname\":[\"host-01\"]}"));

		assertEquals("agent-host", response(result, HOSTNAME).get("text").asText());
		verify((ICommandTransportExtension) wmi, never()).openCommandTransport(any(), anyBoolean());
	}

	/**
	 * @return a mocked extension of the given configuration type that runs command lines
	 */
	private static IProtocolExtension commandLineExtension(final String type, final boolean validConfiguration) {
		final IProtocolExtension extension = mock(
			IProtocolExtension.class,
			withSettings().extraInterfaces(ICommandTransportExtension.class)
		);
		when(extension.isSupportedConfigurationType(type)).thenReturn(true);
		when(extension.isValidConfiguration(any())).thenReturn(validConfiguration);
		when(extension.getSupportedSources()).thenReturn(Set.of(CommandLineSource.class));
		return extension;
	}

	/**
	 * @return a copy of the store with the connectors with variables resolved, as the agent does for each resource,
	 *         and an additional connector myThing using the template with the given thing
	 */
	private static ConnectorStore resolved(final ConnectorStore connectorStore, final String thing) {
		final ConnectorStore resourceConnectorStore = connectorStore.newConnectorStore();
		resourceConnectorStore.setConnectorsWithVariables(List.of(TEMPLATE));
		resourceConnectorStore.addMany(
			ConfigHelper.buildAdditionalConnectors(
				resourceConnectorStore,
				Map.of("myThing", AdditionalConnector.builder().uses(TEMPLATE).variables(Map.of("thing", thing)).build()),
				resourceConnectorStore.getRawConnectorStore()
			).getCustomConnectorsMap()
		);
		return resourceConnectorStore;
	}

	private static TelemetryManager telemetryManager(final String hostname, final ConnectorStore connectorStore) {
		return TelemetryManager.builder()
			.connectorStore(connectorStore)
			.hostConfiguration(
				HostConfiguration.builder().hostId(hostname).hostname(hostname).hostType(DeviceKind.LINUX).build()
			)
			.build();
	}

	/**
	 * Configures one resource per telemetry manager, in this order.
	 */
	private void resources(final TelemetryManager... telemetryManagers) {
		final Map<String, TelemetryManager> resources = new LinkedHashMap<>();
		for (final TelemetryManager resource : telemetryManagers) {
			resources.put("resource-" + resources.size(), resource);
		}
		when(agentContextHolder.getAgentContext().getTelemetryManagers()).thenReturn(Map.of("group", resources));
	}

	private static List<String> names(final List<ToolCallback> callbacks) {
		return callbacks.stream().map(callback -> callback.getToolDefinition().name()).toList();
	}

	private static JsonNode response(final JsonNode result, final String hostname) {
		for (final JsonNode host : result.get("hosts")) {
			if (hostname.equals(host.get("hostname").asText())) {
				return host.get("response");
			}
		}
		throw new AssertionError("No response for " + hostname + " in " + result);
	}
}
