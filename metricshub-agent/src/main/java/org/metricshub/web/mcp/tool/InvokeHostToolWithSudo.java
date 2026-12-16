package org.metricshub.web.mcp.tool;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Agent
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2026 MetricsHub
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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Collection;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.tunnel.HostToolsLookup;
import org.metricshub.engine.connector.model.tool.ConnectorTool;
import org.metricshub.web.mcp.MCPConfigHelper;
import org.metricshub.web.mcp.MultiHostToolResponse;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * The tool through which a connector tool that does not change the state of a host runs with its
 * <code>${sudo::command}</code> elevated: a destructive tool, so that the user approves each call, rather than a
 * twin of each such tool, which would fill the LLM's context. A destructive connector tool, already approved on
 * every call, takes {@link ConnectorTool#USE_SUDO} itself.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class InvokeHostToolWithSudo {

	/**
	 * The name the MCP clients call it by.
	 */
	public static final String NAME = "InvokeHostToolWithSudo";

	/**
	 * Bound while this tool runs a connector tool: the only caller that may pass {@link ConnectorTool#USE_SUDO} to a
	 * tool that does not change the state of a host (see {@link HostTools}).
	 */
	static final ScopedValue<Boolean> APPROVED = ScopedValue.newInstance();

	private static final String SCHEMA = """
		{"type":"object","properties":{\
		"name":{"type":"string","description":"The connector tool to run with sudo, one that GetHostDetails says can."},\
		"hostname":{"type":"array","items":{"type":"string"},\
		"description":"The hosts to run it on, as configured in MetricsHub. Each must enable sudo."},\
		"arguments":{"type":"object","description":"The tool's own arguments."}},\
		"required":["name","hostname"]}""";

	/**
	 * @param tools   the connector tools it may run, built from {@code context}
	 * @param context the agent context
	 * @return the tool, destructive
	 */
	public static ToolCallback callback(final List<ToolCallback> tools, final AgentContext context) {
		final ToolDefinition definition = ToolDefinition.builder()
			.name(NAME)
			.description(
				"DESTRUCTIVE: Runs a connector tool with sudo, on hosts that enable it, when the tool fails without it " +
					"(permission denied). Each call needs the user's approval."
			)
			.inputSchema(SCHEMA)
			.build();
		return new DynamicToolCallback(definition, arguments -> run(arguments, tools, context), true, null, null, true);
	}

	/**
	 * @param tool a tool
	 * @return whether this tool runs it: a connector tool with sudo commands that does not change the state of a host
	 */
	public static boolean runs(final ToolCallback tool) {
		return (tool instanceof final DynamicToolCallback dynamic &&
			!dynamic.isDestructive() &&
			dynamic.getDeclaration() != null &&
			dynamic.getDeclaration().parameters().containsKey(ConnectorTool.USE_SUDO));
	}

	/**
	 * @param arguments the tool to run, the hosts and the tool's own arguments
	 * @param tools     the connector tools
	 * @param context   the agent context
	 * @return the tool's result, or an error when it does not run with sudo or a host does not allow it
	 */
	static Object run(final JsonNode arguments, final List<ToolCallback> tools, final AgentContext context) {
		final JsonNode name = arguments.get(InvokeHostTool.TOOL);
		if (name == null || !name.isTextual() || name.asText().isBlank()) {
			return MultiHostToolResponse.buildError("The name argument is required.");
		}
		// Only the tools the caller is given: through the Central tunnel, a tool excluded there is not run with sudo either
		final Collection<ToolCallback> permitted = HostToolsLookup.CALLER_TOOLS.isBound()
			? tools.stream().filter(HostToolsLookup.CALLER_TOOLS.get()::contains).toList()
			: tools;
		final ToolCallback tool = permitted.stream()
			.filter(callback -> callback.getToolDefinition().name().equalsIgnoreCase(name.asText()))
			.findFirst()
			.orElse(null);
		if (!runs(tool)) {
			return MultiHostToolResponse.buildError(
				"Tool %s does not run with sudo through %s.".formatted(name.asText(), NAME)
			);
		}

		final ArrayNode hostnames = InvokeHostTool.hostnamesOf(arguments.get(HostTools.HOSTNAME));
		if (hostnames == null) {
			return MultiHostToolResponse.buildError("The hostname argument must list at least one host.");
		}
		for (final JsonNode hostname : hostnames) {
			try {
				if (!HostToolsLookup.forHost(hostname.asText(), context, permitted).contains(tool)) {
					return MultiHostToolResponse.buildError(
						"Tool %s does not apply to host %s.".formatted(tool.getToolDefinition().name(), hostname.asText())
					);
				}
			} catch (IllegalStateException e) {
				return MultiHostToolResponse.buildError(e.getMessage());
			}
			if (
				MCPConfigHelper.findTelemetryManagerByHostname(hostname.asText(), context)
					.stream()
					.noneMatch(ConnectorToolCallbacks::enablesSudo)
			) {
				return MultiHostToolResponse.buildError("Host %s does not enable sudo (useSudo).".formatted(hostname.asText()));
			}
		}

		final JsonNode toolArguments = arguments.get(InvokeHostTool.ARGUMENTS);
		final ObjectNode call;
		if (toolArguments == null || toolArguments.isNull()) {
			call = JsonNodeFactory.instance.objectNode();
		} else if (toolArguments.isObject()) {
			call = toolArguments.deepCopy();
		} else {
			return MultiHostToolResponse.buildError("The arguments argument must be an object.");
		}
		call.set(HostTools.HOSTNAME, hostnames);
		call.put(ConnectorTool.USE_SUDO, true);
		return ScopedValue.where(APPROVED, true).call(() -> ((DynamicToolCallback) tool).apply(call.toString()));
	}
}
