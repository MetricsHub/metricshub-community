package org.metricshub.web.mcp.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.tunnel.HostToolsLookup;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.configuration.IProtocolScopedPropertyAccessor;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.tool.ConnectorTool;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.springframework.ai.tool.ToolCallback;

/**
 * Connector tools whose commands use <code>${sudo::command}</code>: host-01 enables sudo, host-02 does not.
 */
class InvokeHostToolWithSudoTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final String CONNECTOR = "TestConnectorWithSudo";
	private static final String DISK_USAGE = CONNECTOR + "_diskUsage";
	private static final String KILL = CONNECTOR + "_kill";

	private static AgentContext agentContext(final boolean host01EnablesSudo) {
		final ConnectorStore connectorStore = new ConnectorStore(Paths.get("src", "test", "resources", "mcp", "sudo"));
		// Shaped like an emulation configuration: it answers by protocol only
		final IConfiguration ssh = mock(
			IConfiguration.class,
			withSettings().extraInterfaces(IProtocolScopedPropertyAccessor.class)
		);
		when(ssh.copy()).thenReturn(ssh);
		when(ssh.getHostname()).thenReturn("host-01");
		when(ssh.getProperty(anyString())).thenThrow(new UnsupportedOperationException("by protocol"));
		when(ssh.isCorrespondingProtocol("ssh")).thenReturn(true);
		when(((IProtocolScopedPropertyAccessor) ssh).getProperty("ssh", "usesudo")).thenReturn(
			String.valueOf(host01EnablesSudo)
		);
		final AgentContext agentContext = mock(AgentContext.class);
		when(agentContext.getConnectorStore()).thenReturn(connectorStore);
		when(agentContext.getExtensionManager()).thenReturn(ExtensionManager.empty());
		when(agentContext.getTelemetryManagers()).thenReturn(
			Map.of(
				"group",
				Map.of(
					"host-01",
					host("host-01", connectorStore, Map.of(IConfiguration.class, ssh)),
					"host-02",
					host("host-02", connectorStore, Map.of())
				)
			)
		);
		return agentContext;
	}

	private static TelemetryManager host(
		final String hostname,
		final ConnectorStore connectorStore,
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations
	) {
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.connectorStore(connectorStore)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(hostname)
					.hostname(hostname)
					.hostType(DeviceKind.LINUX)
					.configurations(configurations)
					.build()
			)
			.build();
		telemetryManager.getHostProperties().getConnectorNamespace(CONNECTOR).setStatusOk(true);
		return telemetryManager;
	}

	private static ToolCallback tool(final List<ToolCallback> tools, final String name) {
		return tools.stream().filter(tool -> tool.getToolDefinition().name().equals(name)).findFirst().orElseThrow();
	}

	private static JsonNode call(final ToolCallback tool, final String arguments) throws Exception {
		return MAPPER.readTree(tool.call(arguments));
	}

	@Test
	void testBuiltOnlyWhenAHostEnablesSudo() {
		final List<ToolCallback> tools = ConnectorToolCallbacks.from(agentContext(true));
		assertEquals(
			List.of(DISK_USAGE, KILL, InvokeHostToolWithSudo.NAME),
			tools.stream().map(tool -> tool.getToolDefinition().name()).toList()
		);
		// Destructive: the user approves each call
		assertTrue(((DynamicToolCallback) tool(tools, InvokeHostToolWithSudo.NAME)).isDestructive());

		assertTrue(
			ConnectorToolCallbacks.from(agentContext(false))
				.stream()
				.noneMatch(tool -> tool.getToolDefinition().name().equals(InvokeHostToolWithSudo.NAME))
		);
	}

	@Test
	void testAToolThatChangesNothingRunsWithSudoThroughInvokeHostToolWithSudoOnly() throws Exception {
		final AgentContext agentContext = agentContext(true);
		final List<ToolCallback> tools = ConnectorToolCallbacks.from(agentContext);
		final ToolCallback diskUsage = tool(tools, DISK_USAGE);

		// useSudo is not advertised, the description tells where to go
		assertFalse(diskUsage.getToolDefinition().inputSchema().contains(ConnectorTool.USE_SUDO));
		assertTrue(diskUsage.getToolDefinition().description().contains(InvokeHostToolWithSudo.NAME));
		// and refused when passed anyway, directly or through InvokeHostTool
		assertTrue(
			call(diskUsage, "{\"hostname\":[\"host-01\"],\"useSudo\":true}").get("errorMessage")
				.asText()
				.contains(InvokeHostToolWithSudo.NAME)
		);
		assertTrue(
			MAPPER.valueToTree(
				InvokeHostTool.run(
					MAPPER.readTree(
						"{\"name\":\"" + DISK_USAGE + "\",\"hostname\":[\"host-01\"],\"arguments\":{\"useSudo\":true}}"
					),
					tools.toArray(ToolCallback[]::new),
					agentContext
				)
			).get("errorMessage").asText().contains(InvokeHostToolWithSudo.NAME)
		);
		// Without it, it runs
		assertEquals(
			"table",
			call(diskUsage, "{\"hostname\":[\"host-01\"]}").get("hosts").get(0).get("response").get("type").asText()
		);

		final ToolCallback sudo = tool(tools, InvokeHostToolWithSudo.NAME);
		final JsonNode elevated = call(sudo, "{\"name\":\"" + DISK_USAGE + "\",\"hostname\":[\"host-01\"]}");
		assertEquals("table", elevated.get("hosts").get(0).get("response").get("type").asText(), elevated.toString());

		// Not on a host that does not enable sudo, nor for a destructive tool, which takes useSudo itself
		assertTrue(
			call(sudo, "{\"name\":\"" + DISK_USAGE + "\",\"hostname\":[\"host-01\",\"host-02\"]}").get("errorMessage")
				.asText()
				.contains("host-02 does not enable sudo")
		);
		assertTrue(
			call(sudo, "{\"name\":\"" + KILL + "\",\"hostname\":[\"host-01\"]}").get("errorMessage")
				.asText()
				.contains("does not run with sudo")
		);
	}

	@Test
	void testAToolTheCallerIsNotGivenIsNotRun() throws Exception {
		final List<ToolCallback> tools = ConnectorToolCallbacks.from(agentContext(true));
		final ToolCallback sudo = tool(tools, InvokeHostToolWithSudo.NAME);
		final String arguments = "{\"name\":\"" + DISK_USAGE + "\",\"hostname\":[\"host-01\"]}";

		// Through the Central tunnel, a tool excluded there cannot be run with sudo
		final List<ToolCallback> offered = List.of(sudo, tool(tools, KILL));
		final JsonNode excluded = MAPPER.readTree(
			ScopedValue.where(HostToolsLookup.CALLER_TOOLS, offered).call(() -> sudo.call(arguments))
		);
		assertTrue(excluded.get("errorMessage").asText().contains("does not run with sudo"), excluded.toString());

		// Offered, it runs
		final JsonNode run = MAPPER.readTree(
			ScopedValue.where(HostToolsLookup.CALLER_TOOLS, tools).call(() -> sudo.call(arguments))
		);
		assertEquals("table", run.get("hosts").get(0).get("response").get("type").asText(), run.toString());
	}

	@Test
	void testADestructiveToolTakesUseSudo() throws Exception {
		final ToolCallback kill = tool(ConnectorToolCallbacks.from(agentContext(true)), KILL);
		assertTrue(kill.getToolDefinition().inputSchema().contains(ConnectorTool.USE_SUDO));

		assertEquals(
			"table",
			call(kill, "{\"hostname\":[\"host-01\"],\"useSudo\":true}").get("hosts")
				.get(0)
				.get("response")
				.get("type")
				.asText()
		);
		assertEquals(
			"Host host-02 does not enable sudo (useSudo).",
			call(kill, "{\"hostname\":[\"host-02\"],\"useSudo\":true}").get("hosts")
				.get(0)
				.get("response")
				.get("error")
				.asText()
		);
	}

	@Test
	void testListedForTheHostsThatEnableSudo() {
		final AgentContext agentContext = agentContext(true);
		final List<ToolCallback> tools = ConnectorToolCallbacks.from(agentContext);
		assertTrue(
			HostToolsLookup.forHost("host-01", agentContext, tools).contains(tool(tools, InvokeHostToolWithSudo.NAME))
		);
		assertEquals(
			List.of(DISK_USAGE, KILL),
			HostToolsLookup.forHost("host-02", agentContext, tools)
				.stream()
				.map(tool -> tool.getToolDefinition().name())
				.toList()
		);
	}
}
