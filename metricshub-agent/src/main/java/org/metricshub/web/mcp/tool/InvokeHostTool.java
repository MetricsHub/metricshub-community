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
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.tunnel.HostToolsLookup;
import org.metricshub.web.mcp.MultiHostToolResponse;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

/**
 * The tool through which an MCP client runs a protocol or connector tool, when the agent's own MCP server
 * advertises only the agent's own tools: {@code GetHostDetails}, with {@code toolSchemas}, tells a host's tools and
 * their parameters, this one runs one of them on hosts it applies to. It never runs a destructive tool: the MCP server advertises each
 * of those on its own, so that the client asks for its approval.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class InvokeHostTool {

	/**
	 * The name the MCP clients call it by.
	 */
	public static final String NAME = "InvokeHostTool";

	/**
	 * The argument naming the tool to run.
	 */
	static final String TOOL = "name";

	/**
	 * The argument carrying the tool's own arguments.
	 */
	static final String ARGUMENTS = "arguments";

	private static final String SCHEMA = """
		{"type":"object","properties":{\
		"name":{"type":"string","description":"The protocol or connector tool to run, as GetHostDetails names it in tools."},\
		"hostname":{"type":"array","items":{"type":"string"},\
		"description":"The hosts to run it on, as configured in MetricsHub. The tool must apply to each of them."},\
		"arguments":{"type":"object",\
		"description":"The tool's own arguments, as its inputSchema in the toolSchemas of GetHostDetails declares them."}},\
		"required":["name","hostname"]}""";

	/**
	 * @param tools   the tools the agent's own MCP server and chat expose, read at each call: a tool they leave out
	 *                is not run, nor is a destructive one, which the MCP server advertises on its own
	 * @param context the running agent context, read at each call
	 * @return the tool, whose result the MCP server renders per host
	 */
	public static ToolCallback callback(final Supplier<ToolCallback[]> tools, final Supplier<AgentContext> context) {
		final ToolDefinition definition = ToolDefinition.builder()
			.name(NAME)
			.description(
				"Runs a protocol or connector tool on hosts it applies to. Call GetHostDetails with toolSchemas first: " +
					"it names, for each host, the tools that apply to it, and describes the arguments each takes."
			)
			.inputSchema(SCHEMA)
			.build();
		return new DynamicToolCallback(
			definition,
			arguments -> run(arguments, tools.get(), context.get()),
			false,
			null,
			null,
			true
		);
	}

	/**
	 * @param arguments the tool to run, the hosts and the tool's own arguments
	 * @param tools     the tools that may be run
	 * @param context   the running agent context
	 * @return the tool's result, or an error when it is not available or does not apply to one of the hosts
	 */
	static Object run(final JsonNode arguments, final ToolCallback[] tools, final AgentContext context) {
		final JsonNode name = arguments.get(TOOL);
		if (name == null || !name.isTextual() || name.asText().isBlank()) {
			return MultiHostToolResponse.buildError("The name argument is required.");
		}
		final DynamicToolCallback tool = Arrays.stream(tools)
			.filter(DynamicToolCallback.class::isInstance)
			.map(DynamicToolCallback.class::cast)
			.filter(callback -> callback.getToolDefinition().name().equalsIgnoreCase(name.asText()))
			.findFirst()
			.orElse(null);
		if (tool == null) {
			return MultiHostToolResponse.buildError("Tool %s is not available.".formatted(name.asText()));
		}
		// The MCP server advertises a destructive tool on its own, so that the client asks for its own approval: one
		// approval of this tool must not cover a write
		if (tool.isDestructive()) {
			return MultiHostToolResponse.buildError(
				"Tool %s changes the state of the host: call it directly.".formatted(tool.getToolDefinition().name())
			);
		}

		final ArrayNode hostnames = hostnamesOf(arguments.get(HostTools.HOSTNAME));
		if (hostnames == null) {
			return MultiHostToolResponse.buildError("The hostname argument must list at least one host.");
		}
		// Held to every host, as Central holds a host tool: a tool runs only where it applies
		final List<ToolCallback> available = List.of(tools);
		for (final JsonNode hostname : hostnames) {
			final List<ToolCallback> applicable;
			try {
				applicable = HostToolsLookup.forHost(hostname.asText(), context, available);
			} catch (IllegalStateException e) {
				return MultiHostToolResponse.buildError(e.getMessage());
			}
			if (!applicable.contains(tool)) {
				return MultiHostToolResponse.buildError(
					"Tool %s does not apply to host %s.".formatted(tool.getToolDefinition().name(), hostname.asText())
				);
			}
		}

		final JsonNode toolArguments = arguments.get(ARGUMENTS);
		final ObjectNode call;
		if (toolArguments == null || toolArguments.isNull()) {
			call = JsonNodeFactory.instance.objectNode();
		} else if (toolArguments.isObject()) {
			call = toolArguments.deepCopy();
		} else {
			return MultiHostToolResponse.buildError("The arguments argument must be an object.");
		}
		call.set(HostTools.HOSTNAME, hostnames);
		return tool.apply(call.toString());
	}

	/**
	 * @param node the {@code hostname} argument: an array of names, or a single name
	 * @return the names as an array, or {@code null} when there is none or one is not a name
	 */
	private static ArrayNode hostnamesOf(final JsonNode node) {
		final ArrayNode hostnames = JsonNodeFactory.instance.arrayNode();
		if (node != null && node.isTextual()) {
			hostnames.add(node);
		} else if (node != null && node.isArray()) {
			hostnames.addAll((ArrayNode) node);
		}
		for (final JsonNode hostname : hostnames) {
			if (!hostname.isTextual() || hostname.asText().isBlank()) {
				return null;
			}
		}
		return hostnames.isEmpty() ? null : hostnames;
	}
}
