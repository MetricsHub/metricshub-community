package org.metricshub.web.mcp.tool;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.tool.ToolDefinition;
import org.springframework.ai.tool.ToolCallback;

/**
 * Two hosts and the protocol and connector tools of the agent: host-01 has IPMI configured and the connector
 * {@value #CONNECTOR} detected, so the tools ipmi_sel, ipmi_chassis (destructive), TestConnectorWithTool_listThings,
 * TestConnectorWithTool_readNotes and TestConnectorWithTool_reboot (destructive) apply to it; host-02 has neither.
 */
public final class HostToolsFixture {

	/**
	 * The connector detected on host-01.
	 */
	public static final String CONNECTOR = "TestConnectorWithTool";

	private HostToolsFixture() {}

	/**
	 * @return the agent context of the two hosts
	 */
	public static AgentContext agentContext() {
		final IProtocolExtension ipmi = mock(IProtocolExtension.class);
		when(ipmi.getIdentifier()).thenReturn("ipmi");
		when(ipmi.getTools()).thenReturn(
			List.of(
				new ToolDefinition("sel", "Reads the System Event Log.", Map.of(), false),
				new ToolDefinition("chassis", "Powers the chassis.", Map.of(), true)
			)
		);
		final IConfiguration ipmiConfiguration = mock(IConfiguration.class);
		when(ipmiConfiguration.copy()).thenReturn(ipmiConfiguration);
		when(ipmiConfiguration.getHostname()).thenReturn("host-01");
		when(ipmi.isToolConfiguration(ipmiConfiguration)).thenReturn(true);

		final ConnectorStore connectorStore = new ConnectorStore(Paths.get("src", "test", "resources", "mcp", "tool"));
		final TelemetryManager host01 = host("host-01", connectorStore, Map.of(IConfiguration.class, ipmiConfiguration));
		host01.getHostProperties().getConnectorNamespace(CONNECTOR).setStatusOk(true);
		final TelemetryManager host02 = host("host-02", connectorStore, Map.of());
		host02.getHostProperties().getConnectorNamespace(CONNECTOR).setStatusOk(false);

		final AgentContext agentContext = mock(AgentContext.class);
		when(agentContext.getConnectorStore()).thenReturn(connectorStore);
		when(agentContext.getExtensionManager()).thenReturn(
			ExtensionManager.builder().withProtocolExtensions(List.of(ipmi)).build()
		);
		when(agentContext.getTelemetryManagers()).thenReturn(Map.of("group", Map.of("host-01", host01, "host-02", host02)));
		return agentContext;
	}

	private static TelemetryManager host(
		final String hostname,
		final ConnectorStore connectorStore,
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations
	) {
		return TelemetryManager.builder()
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
	}

	/**
	 * @param agentContext the context of {@link #agentContext()}
	 * @return every protocol and connector tool of the agent, the destructive ones included
	 */
	public static List<ToolCallback> hostTools(final AgentContext agentContext) {
		final List<ToolCallback> callbacks = new ArrayList<>(ProtocolToolCallbacks.from(agentContext));
		callbacks.addAll(ConnectorToolCallbacks.from(agentContext));
		return callbacks;
	}

	/**
	 * @param agentContext the context of {@link #agentContext()}
	 * @return the protocol and connector tools the agent's own MCP server and chat expose by default
	 */
	public static List<ToolCallback> safeHostTools(final AgentContext agentContext) {
		return hostTools(agentContext).stream().filter(tool -> !((DynamicToolCallback) tool).isDestructive()).toList();
	}

	/**
	 * @param name the name of the tool
	 * @return one of the agent's own tools, which answers with an empty object
	 */
	public static ToolCallback productTool(final String name) {
		final org.springframework.ai.tool.definition.ToolDefinition definition = org.springframework.ai.tool.definition.ToolDefinition
			.builder()
			.name(name)
			.description(name)
			.inputSchema("{\"type\":\"object\",\"properties\":{}}")
			.build();
		// Not a Mockito mock: its definition is read while another stubbing is in progress
		return new ToolCallback() {
			@Override
			public org.springframework.ai.tool.definition.ToolDefinition getToolDefinition() {
				return definition;
			}

			@Override
			public String call(final String toolInput) {
				return "{}";
			}
		};
	}
}
