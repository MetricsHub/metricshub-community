package org.metricshub.web.mcp.tool;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Agent
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2025 MetricsHub
 * ჻჻჻჻჻჻
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 * ╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱
 */

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.web.AgentContextHolder;
import org.metricshub.web.mcp.MultiHostToolResponse;
import org.metricshub.web.mcp.transport.LegacySseMcpServer;
import org.metricshub.web.service.AgentLifecycleService;
import org.springframework.ai.mcp.McpToolUtils;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.util.JsonHelper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Keeps the MCP servers' tool lists in step with {@link ToolCallbackProvider}. The servers take their tools once,
 * at startup; the connector and protocol tools change with every configuration reload, so after each of them the
 * tools that went away are removed and the new or changed ones added, which notifies the connected clients.
 * <p>
 * It also runs once the application is ready: Spring AI registered every tool with a specification that answers
 * with the JSON of the result, and a connector or protocol tool answers with its result rendered (see
 * {@link #toSpecification(ToolCallback)}).
 * </p>
 * <p>
 * A connector or protocol tool applies to some hosts only, and there may be hundreds: unless
 * {@value #HOST_TOOLS_ADVERTISED} is set, the servers advertise the agent's own tools only, among which
 * {@code GetHostDetails} names a host's tools and, with {@code toolSchemas}, describes them, and
 * {@link InvokeHostTool#NAME}, which runs one of them.
 * A destructive tool, exposed only under the destructive flag, is still advertised on its own.
 * </p>
 */
@Slf4j
@Service
public class McpToolRegistrySync {

	/**
	 * The property that makes the servers advertise every connector and protocol tool.
	 */
	static final String HOST_TOOLS_ADVERTISED = "mcp.host-tools.advertised";

	private static final JsonHelper JSON_HELPER = new JsonHelper();

	private final ToolCallbackProvider toolCallbackProvider;
	private final List<McpSyncServer> servers;
	private final boolean hostToolsAdvertised;
	private final Supplier<AgentContext> agentContext;

	/**
	 * @param toolCallbackProvider  the tools the agent exposes
	 * @param servers               the Streamable HTTP MCP server, when enabled
	 * @param legacySseServer       the legacy SSE MCP server, when enabled
	 * @param agentLifecycleService where to register for the restarts
	 * @param agentContextHolder    the running agent context, which a host's tools are looked up in, and where to
	 *                              register for the reloads that only change resources
	 * @param hostToolsAdvertised   whether every connector and protocol tool is advertised
	 */
	@Autowired
	public McpToolRegistrySync(
		final ToolCallbackProvider toolCallbackProvider,
		final ObjectProvider<McpSyncServer> servers,
		final ObjectProvider<LegacySseMcpServer> legacySseServer,
		final AgentLifecycleService agentLifecycleService,
		final AgentContextHolder agentContextHolder,
		@Value("${" + HOST_TOOLS_ADVERTISED + ":false}") final boolean hostToolsAdvertised
	) {
		this(
			toolCallbackProvider,
			Stream.concat(servers.stream(), legacySseServer.stream().map(LegacySseMcpServer::getServer)).toList(),
			hostToolsAdvertised,
			agentContextHolder::getAgentContext
		);
		agentLifecycleService.addPostRestartHook(_ -> refresh());
		agentContextHolder.addRepublishListener(this::refresh);
	}

	McpToolRegistrySync(
		final ToolCallbackProvider toolCallbackProvider,
		final List<McpSyncServer> servers,
		final boolean hostToolsAdvertised,
		final Supplier<AgentContext> agentContext
	) {
		this.toolCallbackProvider = toolCallbackProvider;
		this.servers = servers;
		this.hostToolsAdvertised = hostToolsAdvertised;
		this.agentContext = agentContext;
	}

	/**
	 * Brings every server's tool list to what the provider exposes now.
	 */
	@EventListener(ApplicationReadyEvent.class)
	public synchronized void refresh() {
		final Map<String, ToolCallback> current = new LinkedHashMap<>();
		for (final ToolCallback callback : toolCallbackProvider.getToolCallbacks()) {
			// A destructive tool, offered only under the destructive flag, is always advertised on its own: an MCP client
			// asks for the approval of each tool, and InvokeHostTool must not carry a write under a read's approval
			if (hostToolsAdvertised || !(callback instanceof final DynamicToolCallback dynamic) || dynamic.isDestructive()) {
				current.put(callback.getToolDefinition().name(), callback);
			}
		}
		if (!hostToolsAdvertised) {
			// It reads the provider and the context at each call, so it never needs re-registering
			current.put(InvokeHostTool.NAME, InvokeHostTool.callback(toolCallbackProvider::getToolCallbacks, agentContext));
		}
		for (final McpSyncServer server : servers) {
			try {
				sync(server, current);
			} catch (Exception e) {
				log.error("Failed to refresh the MCP tools: {}", e.getMessage());
				log.debug("Failed to refresh the MCP tools:", e);
			}
		}
	}

	private static void sync(final McpSyncServer server, final Map<String, ToolCallback> current) {
		final Map<String, McpSchema.Tool> advertised = new LinkedHashMap<>();
		server.listTools().forEach(tool -> advertised.put(tool.name(), tool));
		final Map<String, SyncToolSpecification> specifications = new LinkedHashMap<>();
		current.forEach((name, callback) -> specifications.put(name, toSpecification(callback)));

		int removed = 0;
		int added = 0;
		for (final Map.Entry<String, McpSchema.Tool> entry : advertised.entrySet()) {
			final ToolCallback callback = current.get(entry.getKey());
			if (callback == null || mustReplace(callback, specifications.get(entry.getKey()), entry.getValue())) {
				server.removeTool(entry.getKey());
				removed++;
			}
		}
		for (final Map.Entry<String, ToolCallback> entry : current.entrySet()) {
			final McpSchema.Tool tool = advertised.get(entry.getKey());
			if (tool == null || mustReplace(entry.getValue(), specifications.get(entry.getKey()), tool)) {
				server.addTool(specifications.get(entry.getKey()));
				added++;
			}
		}
		if (removed > 0 || added > 0) {
			log.info("MCP tools refreshed: {} removed, {} added, {} advertised.", removed, added, current.size());
		}
	}

	/**
	 * @param callback a tool
	 * @return its MCP specification: Spring AI's, which answers with the JSON of the result in one text, or, for a
	 *         tool whose result is {@link DynamicToolCallback#isRendered() rendered}, one that answers with one text
	 *         per host
	 */
	static SyncToolSpecification toSpecification(final ToolCallback callback) {
		final SyncToolSpecification specification = McpToolUtils.toSyncToolSpecification(callback);
		if (!(callback instanceof final DynamicToolCallback dynamic) || !dynamic.isRendered()) {
			return specification;
		}
		return SyncToolSpecification.builder().tool(specification.tool()).callHandler((_, request) -> {
			try {
				// The arguments as JSON, as Spring AI passes them to call(); a rendered tool comes from HostTools
				final MultiHostToolResponse<?> result = (MultiHostToolResponse<?>) dynamic.apply(
					JSON_HELPER.toJson(request.arguments(), true)
				);
				return McpSchema.CallToolResult.builder()
					.textContent(ConnectorToolCallbacks.render(result))
					.isError(result.getErrorMessage() != null)
					.build();
			} catch (Exception e) {
				// As Spring AI answers for a tool that throws
				return McpSchema.CallToolResult.builder().addTextContent(String.valueOf(e.getMessage())).isError(true).build();
			}
		}).build();
	}

	/**
	 * A connector or protocol tool, and {@link InvokeHostToolWithSudo#NAME}, are always re-registered: their body
	 * captures the connectors, extensions or tools of the context it was built from, which a reload replaces even when the advertised schema stays the same. Any other
	 * tool, {@link InvokeHostTool#NAME} included, which reads the tools at each call, is re-registered only when its schema
	 * changed.
	 *
	 * @param callback      the tool as the provider exposes it now
	 * @param specification its MCP specification
	 * @param advertised    what the server advertises under that name
	 * @return whether the server's registration must be replaced
	 */
	private static boolean mustReplace(
		final ToolCallback callback,
		final SyncToolSpecification specification,
		final McpSchema.Tool advertised
	) {
		final boolean capturesContext = callback instanceof final DynamicToolCallback dynamic &&
			(dynamic.getOwner() != null || InvokeHostToolWithSudo.NAME.equals(dynamic.getToolDefinition().name()));
		return capturesContext || !specification.tool().equals(advertised);
	}
}
