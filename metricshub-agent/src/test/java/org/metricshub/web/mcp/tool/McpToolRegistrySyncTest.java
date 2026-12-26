package org.metricshub.web.mcp.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.engine.tool.ToolTable;
import org.metricshub.web.AgentContextHolder;
import org.metricshub.web.mcp.transport.LegacySseMcpServer;
import org.metricshub.web.service.AgentLifecycleService;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.mcp.McpToolUtils;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.beans.factory.ObjectProvider;

class McpToolRegistrySyncTest {

	/**
	 * A tool on hosts, as a connector or a protocol extension declares it: rebuilt on reload.
	 */
	private static ToolCallback callback(final String name, final String description) {
		return new DynamicToolCallback(
			ToolDefinition.builder().name(name).description(description).inputSchema("{\"type\":\"object\"}").build(),
			_ -> Map.of(),
			false,
			"Test",
			null,
			false
		);
	}

	/**
	 * A product tool: an annotated method, not rebuilt on reload.
	 */
	private static ToolCallback staticCallback(final String name, final String description) {
		final ToolDefinition definition = ToolDefinition.builder()
			.name(name)
			.description(description)
			.inputSchema("{\"type\":\"object\"}")
			.build();
		// Not a Mockito mock: its definition is read while another stubbing is in progress
		return new ToolCallback() {
			@Override
			public ToolDefinition getToolDefinition() {
				return definition;
			}

			@Override
			public String call(final String toolInput) {
				return "{}";
			}
		};
	}

	@Test
	void testRefreshAddsRemovesAndReplaces() {
		final ToolCallback kept = staticCallback("ListHosts", "Lists the hosts.");
		final ToolCallback changed = callback("Windows_listProcesses", "Lists the processes, now with I/O.");
		// Same schema as before, but a dynamic tool's body belongs to the new context
		final ToolCallback rebuilt = callback("ipmi_sensors", "Reads the sensors.");
		final ToolCallback added = callback("ipmi_sel", "Reads the SEL.");
		final ToolCallbackProvider provider = mock(ToolCallbackProvider.class);
		when(provider.getToolCallbacks()).thenReturn(new ToolCallback[] { kept, changed, rebuilt, added });

		final McpSyncServer server = mock(McpSyncServer.class);
		when(server.listTools()).thenReturn(
			List.of(
				McpToolUtils.toSyncToolSpecification(kept).tool(),
				McpToolUtils.toSyncToolSpecification(callback("Windows_listProcesses", "Lists the processes.")).tool(),
				McpToolUtils.toSyncToolSpecification(callback("ipmi_sensors", "Reads the sensors.")).tool(),
				McpToolUtils.toSyncToolSpecification(callback("Gone_tool", "Was removed by the reload.")).tool()
			)
		);

		new McpToolRegistrySync(provider, List.of(server), true, () -> null).refresh();

		verify(server).removeTool("Gone_tool");
		verify(server).removeTool("Windows_listProcesses");
		verify(server).removeTool("ipmi_sensors");
		verify(server, never()).removeTool("ListHosts");
		verify(server).addTool(argThat(specification -> "Windows_listProcesses".equals(specification.tool().name())));
		verify(server).addTool(argThat(specification -> "ipmi_sensors".equals(specification.tool().name())));
		verify(server).addTool(argThat(specification -> "ipmi_sel".equals(specification.tool().name())));
		verify(server, never()).addTool(argThat(specification -> "ListHosts".equals(specification.tool().name())));
	}

	/**
	 * A tool on hosts, as the connectors and the protocol extensions declare them.
	 */
	private static ToolCallback hostTool() {
		return HostTools.perHost(
			"Windows",
			"Windows_listProcesses",
			new org.metricshub.engine.tool.ToolDefinition("listProcesses", "Lists the processes.", Map.of(), false),
			(_, _) -> new ToolTable(List.of("pid"), List.of(List.of("4212")))
		);
	}

	private static List<String> texts(final CallToolResult result) {
		return result.content().stream().map(content -> ((TextContent) content).text()).toList();
	}

	@Test
	void testARenderedToolAnswersWithOneTextPerHost() {
		final var handler = McpToolRegistrySync.toSpecification(hostTool()).callHandler();

		final CallToolResult result = handler.apply(
			null,
			CallToolRequest.builder("Windows_listProcesses")
				.arguments(Map.of("hostname", List.of("win-01", "win-02")))
				.build()
		);
		assertEquals(
			List.of("## win-01\n\n| pid |\n| --- |\n| 4212 |", "## win-02\n\n| pid |\n| --- |\n| 4212 |"),
			texts(result)
		);
		assertFalse(result.isError());

		// The call as a whole failed
		final CallToolResult noHost = handler.apply(
			null,
			CallToolRequest.builder("Windows_listProcesses").arguments(Map.of()).build()
		);
		assertEquals(List.of("The hostname parameter is required."), texts(noHost));
		assertTrue(noHost.isError());
	}

	@Test
	void testAnyOtherToolAnswersWithItsJson() {
		final ToolCallback callback = callback("ListThings", "Lists the things.");

		final CallToolResult result = McpToolRegistrySync.toSpecification(callback)
			.callHandler()
			.apply(mock(McpSyncServerExchange.class), CallToolRequest.builder("ListThings").arguments(Map.of()).build());

		assertEquals(List.of("{}"), texts(result));
	}

	@Test
	void testAFailingServerDoesNotStopTheOthers() {
		final ToolCallbackProvider provider = mock(ToolCallbackProvider.class);
		when(provider.getToolCallbacks()).thenReturn(new ToolCallback[] { callback("ListHosts", "Lists the hosts.") });

		final McpSyncServer failing = mock(McpSyncServer.class);
		when(failing.listTools()).thenThrow(new IllegalStateException("closed"));
		final McpSyncServer healthy = mock(McpSyncServer.class);
		when(healthy.listTools()).thenReturn(List.of());

		new McpToolRegistrySync(provider, List.of(failing, healthy), true, () -> null).refresh();

		verify(healthy).addTool(any());
	}

	@Test
	void testByDefaultAHostsToolsAreRunThroughInvokeHostTool() {
		final AgentContext agentContext = HostToolsFixture.agentContext();
		final List<ToolCallback> exposed = new ArrayList<>(HostToolsFixture.safeHostTools(agentContext));
		exposed.add(staticCallback("ListHosts", "Lists the hosts."));
		final ToolCallbackProvider provider = mock(ToolCallbackProvider.class);
		when(provider.getToolCallbacks()).thenReturn(exposed.toArray(ToolCallback[]::new));
		final McpSyncServer server = mock(McpSyncServer.class);
		// As Spring AI registered every tool at startup
		when(server.listTools()).thenReturn(
			exposed.stream().map(tool -> McpToolUtils.toSyncToolSpecification(tool).tool()).toList()
		);

		new McpToolRegistrySync(provider, List.of(server), false, () -> agentContext).refresh();

		// GetHostDetails, one of the agent's own tools, names and describes a host's tools: no ListHostTools
		final ArgumentCaptor<SyncToolSpecification> added = ArgumentCaptor.forClass(SyncToolSpecification.class);
		verify(server).addTool(added.capture());
		assertEquals(InvokeHostTool.NAME, added.getValue().tool().name());
		verify(server).removeTool("ipmi_sel");
		verify(server).removeTool("TestConnectorWithTool_listThings");
		verify(server, never()).removeTool("ListHosts");
		final SyncToolSpecification invoke = added.getValue();
		assertFalse(invokeSel(invoke).isError(), "ipmi_sel runs on host-01");

		// A reload that drops a tool: it stays registered as it is, and runs from the new tools
		exposed.removeIf(tool -> "ipmi_sel".equals(tool.getToolDefinition().name()));
		when(provider.getToolCallbacks()).thenReturn(exposed.toArray(ToolCallback[]::new));
		when(server.listTools()).thenReturn(
			List.of(
				McpToolUtils.toSyncToolSpecification(staticCallback("ListHosts", "Lists the hosts.")).tool(),
				invoke.tool()
			)
		);
		new McpToolRegistrySync(provider, List.of(server), false, () -> agentContext).refresh();

		verify(server, never()).removeTool(InvokeHostTool.NAME);
		verify(server, times(1)).addTool(any());
		final CallToolResult gone = invokeSel(invoke);
		assertEquals(List.of("Tool ipmi_sel is not available."), texts(gone));
		assertTrue(gone.isError());
	}

	@Test
	void testByDefaultADestructiveToolIsStillAdvertisedOnItsOwn() {
		// Under the destructive flag: the provider exposes the destructive tools too
		final AgentContext agentContext = HostToolsFixture.agentContext();
		// Built before the stubbing: building them reads the context's mocks
		final ToolCallback[] exposed = HostToolsFixture.hostTools(agentContext).toArray(ToolCallback[]::new);
		final ToolCallbackProvider provider = mock(ToolCallbackProvider.class);
		when(provider.getToolCallbacks()).thenReturn(exposed);
		final McpSyncServer server = mock(McpSyncServer.class);
		when(server.listTools()).thenReturn(List.of());

		new McpToolRegistrySync(provider, List.of(server), false, () -> agentContext).refresh();

		final ArgumentCaptor<SyncToolSpecification> added = ArgumentCaptor.forClass(SyncToolSpecification.class);
		verify(server, times(3)).addTool(added.capture());
		assertEquals(
			List.of("ipmi_chassis", "TestConnectorWithTool_reboot", InvokeHostTool.NAME),
			added.getAllValues().stream().map(specification -> specification.tool().name()).toList()
		);
	}

	private static CallToolResult invokeSel(final SyncToolSpecification invoke) {
		return invoke.callHandler()
			.apply(
				mock(McpSyncServerExchange.class),
				CallToolRequest.builder(InvokeHostTool.NAME)
					.arguments(Map.of("name", "ipmi_sel", "hostname", List.of("host-01")))
					.build()
			);
	}

	@Test
	void testAReloadThatOnlyChangesResourcesRefreshesTheTools() {
		final ToolCallbackProvider provider = mock(ToolCallbackProvider.class);
		final ToolCallback[] tools = { callback("ipmi_sel", "Reads the SEL.") };
		when(provider.getToolCallbacks()).thenReturn(tools);
		final McpSyncServer server = mock(McpSyncServer.class);
		when(server.listTools()).thenReturn(List.of());
		final ObjectProvider<McpSyncServer> servers = mock();
		when(servers.stream()).thenReturn(Stream.of(server));
		final ObjectProvider<LegacySseMcpServer> legacyServers = mock();
		when(legacyServers.stream()).thenReturn(Stream.empty());
		final AgentContext agentContext = mock(AgentContext.class);
		final AgentContextHolder holder = new AgentContextHolder(agentContext);
		new McpToolRegistrySync(provider, servers, legacyServers, mock(AgentLifecycleService.class), holder, true);
		verify(server, never()).addTool(any());

		// Another context's reload changes nothing here
		holder.republish(mock(AgentContext.class));
		verify(server, never()).addTool(any());

		holder.republish(agentContext);
		verify(server).addTool(argThat(specification -> "ipmi_sel".equals(specification.tool().name())));
	}
}
