package org.metricshub.web.mcp;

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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.metricshub.agent.tunnel.HostToolsLookup;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.NumberMetric;
import org.metricshub.web.AgentContextHolder;
import org.metricshub.web.mcp.HostDetailsResponse.ToolSchema;
import org.metricshub.web.mcp.ToolAccess.Access;
import org.metricshub.web.mcp.tool.DynamicToolCallback;
import org.metricshub.web.mcp.tool.HostTools;
import org.metricshub.web.mcp.tool.MetricsHubToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.util.JacksonUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Service that exposes host-level details for use in the MCP layer.
 * <p>
 * This service provides access to:
 * <ul>
 *   <li>The set of working connectors defined for a given host,</li>
 *   <li>The configured protocols associated with "host up" metrics,</li>
 *   <li>The protocol and connector tools that apply to the host.</li>
 * </ul>
 * It relies on the {@link AgentContextHolder} to look up the current agent’s {@link TelemetryManager}
 * and builds a {@link HostDetails} object that can be consumed by MCP tools.
 */
@Service
public class HostDetailsService implements IMCPToolService {

	/**
	 * The name the tool is advertised under.
	 */
	public static final String TOOL_NAME = "GetHostDetails";

	/**
	 * Holds contextual information about the current agent instance.
	 */
	private final AgentContextHolder agentContextHolder;

	/**
	 * The tools the agent's own MCP server and chat expose, among which a host's tools are named.
	 */
	private final Supplier<ToolCallback[]> localTools;

	/**
	 * Default pool size for host details lookup.
	 */
	private static final int DEFAULT_HOST_DETAILS_POOL_SIZE = 60;

	/**
	 * Constructor for HostDetailsService.
	 *
	 * @param agentContextHolder   the {@link AgentContextHolder} instance to access the agent context
	 * @param toolCallbackProvider the tools the agent exposes, which are built from this service among others
	 */
	@Autowired
	public HostDetailsService(
		final AgentContextHolder agentContextHolder,
		final ObjectProvider<MetricsHubToolCallbackProvider> toolCallbackProvider
	) {
		this(agentContextHolder, () -> toolCallbackProvider.getObject().getToolCallbacks());
	}

	/**
	 * @param agentContextHolder the running agent context
	 * @param localTools         the tools the agent's own MCP server and chat expose
	 */
	HostDetailsService(final AgentContextHolder agentContextHolder, final Supplier<ToolCallback[]> localTools) {
		this.agentContextHolder = agentContextHolder;
		this.localTools = localTools;
	}

	/**
	 * Retrieves host details for the given hostname(s).
	 * Looks up matching {@link TelemetryManager} instances per hostname and returns one {@link HostDetails}
	 * per manager. Unknown hostnames yield an entry with an error message.
	 *
	 * @param hostname the hostname(s) to look up
	 * @param poolSize optional pool size for concurrent lookup; defaults to {@value #DEFAULT_HOST_DETAILS_POOL_SIZE} when {@code null} or ≤ 0
	 * @param toolSchemas whether to describe the tools the hosts name, for a client that runs them through
	 *                    {@code InvokeHostTool}; not when {@code null}
	 * @return a {@link HostDetailsResponse} where each input hostname maps to one or more {@link HostDetails},
	 *         or to an error message if the host cannot be found, with the tools described when asked for
	 */
	@ToolAccess(Access.READ)
	@Tool(
		name = TOOL_NAME,
		description = """
			Use this tool when you need to fetch details about how MetricsHub is monitoring specific host(s).
			The result is a structured list for each requested host, where each host object contains:

			- Protocols (e.g., SNMP, SSH, WMI) configured to check host reachability and provide raw data for connectors.
			- Working connectors that have been successfully detected and are usable to collect metrics.
			- Tools, the names of the protocol and connector tools that apply to the host (e.g., snmp_walk, ssh_runCommand, <connector>_<tool>), each taking the host in its hostname argument.

			With toolSchemas, the result also describes each of these tools once, in toolSchemas: its description, its access (read, or write for a tool that changes the state of the host, which is called directly) and the JSON schema of its arguments without hostname, as InvokeHostTool takes them.

			This information helps you:
			- Decide which connector or protocol to use when troubleshooting or collecting metrics.
			- Explain why certain data is or isn’t available for a host.
			- Run the appropriate tools for targeted tests (e.g., an SNMP walk or an HTTP request).

			If the hostname does not exist in the current agent configuration, the result will contain an error message instead.

			In addition to verification, tools may also be used (where explicitly permitted) to perform safe remote actions for corrective purposes.
			"""
	)
	public HostDetailsResponse getHostDetails(
		@ToolParam(description = "The hostname(s) to look up in the agent configuration") final List<String> hostname,
		@ToolParam(
			description = "Optional pool size for concurrent host details lookup. Defaults to 60.",
			required = false
		) final Integer poolSize,
		@ToolParam(
			description = "Whether to describe the hosts' tools in toolSchemas, needed only to run one through " +
				"InvokeHostTool. Defaults to false.",
			required = false
		) final Boolean toolSchemas
	) {
		final int resolvedPoolSize = resolvePoolSize(poolSize, DEFAULT_HOST_DETAILS_POOL_SIZE);
		// Read here, in the caller's thread: the hosts are looked up in other threads
		final Collection<ToolCallback> tools = HostToolsLookup.CALLER_TOOLS.isBound()
			? HostToolsLookup.CALLER_TOOLS.get()
			: List.of(localTools.get());
		// The tools of every host, each once, filled from the threads the hosts are looked up in
		final Map<String, ToolCallback> named = new ConcurrentHashMap<>();
		final MultiHostToolResponse<List<HostDetails>> hostsExecutionResults = executeForHosts(
			hostname,
			this::buildNullHostnameResponse,
			host -> {
				final List<HostDetails> hostResponses = new ArrayList<>();
				final List<TelemetryManager> telemetryManagers = MCPConfigHelper.findTelemetryManagerByHostname(
					host,
					agentContextHolder
				);
				if (telemetryManagers.isEmpty()) {
					final List<HostDetails> hostDetails = List.of(
						HostDetails.builder().errorMessage("Hostname not found in the current configuration.").build()
					);
					return HostToolResponse.<List<HostDetails>>builder().hostname(host).response(hostDetails).build();
				}
				final List<String> hostTools = new ArrayList<>();
				toolsOf(host, tools).forEach(tool -> {
					hostTools.add(tool.getToolDefinition().name());
					named.putIfAbsent(tool.getToolDefinition().name(), tool);
				});
				telemetryManagers.forEach(
					telemetryManager -> hostResponses.add(getHostDetailsIfPresent(telemetryManager, hostTools))
				);
				return HostToolResponse.<List<HostDetails>>builder().hostname(host).response(hostResponses).build();
			},
			resolvedPoolSize
		);

		return new HostDetailsResponse(
			MCPConfigHelper.flattenHostsResult(hostsExecutionResults),
			Boolean.TRUE.equals(toolSchemas) ? schemasOf(named.values()) : null
		);
	}

	/**
	 * @param hostname a configured host
	 * @param tools    the tools the caller may run
	 * @return those that apply to the host, sorted by name
	 */
	private List<ToolCallback> toolsOf(final String hostname, final Collection<ToolCallback> tools) {
		try {
			return HostToolsLookup.forHost(hostname, agentContextHolder.getAgentContext(), tools);
		} catch (IllegalStateException e) {
			// A reload removed the host since it was found
			return List.of();
		}
	}

	/**
	 * @param tools protocol and connector tools
	 * @return their descriptions, by name
	 */
	static Map<String, ToolSchema> schemasOf(final Collection<ToolCallback> tools) {
		final Map<String, ToolSchema> schemas = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		tools.forEach(tool -> schemas.put(tool.getToolDefinition().name(), schemaOf(tool)));
		return schemas;
	}

	/**
	 * @param tool a protocol or connector tool
	 * @return its description, its access and the schema of its arguments without {@code hostname}, which
	 *         {@code InvokeHostTool} takes apart; only its access for a destructive tool, which the MCP server
	 *         advertises on its own with its schema
	 */
	private static ToolSchema schemaOf(final ToolCallback tool) {
		if (tool instanceof final DynamicToolCallback dynamic && dynamic.isDestructive()) {
			return new ToolSchema(null, Access.WRITE.wire(), null);
		}
		final ToolDefinition definition = tool.getToolDefinition();
		final JsonNode schema = JacksonUtils.getDefaultJsonMapper().readTree(definition.inputSchema());
		if (schema.get("properties") instanceof final ObjectNode properties) {
			properties.remove(HostTools.HOSTNAME);
		}
		if (schema.get("required") instanceof final ArrayNode required) {
			required.removeIf(name -> HostTools.HOSTNAME.equals(name.asString()));
		}
		return new ToolSchema(definition.description(), Access.READ.wire(), schema);
	}

	/**
	 * Builds a {@link HostDetails} object from a {@link TelemetryManager}.
	 * Extracts the working connectors and the configured "host up" protocols.
	 *
	 * @param telemetryManager the telemetry manager associated with a host
	 * @param tools            the names of the tools that apply to the host
	 * @return a populated {@link HostDetails} instance
	 */
	private HostDetails getHostDetailsIfPresent(final TelemetryManager telemetryManager, final List<String> tools) {
		// Collect connector IDs from the "connector" monitor group (empty if none present).
		final Set<String> connectors = Optional.ofNullable(telemetryManager.getMonitors())
			.map(m -> m.get("connector"))
			.orElse(Map.of())
			.values()
			.stream()
			.map(monitor -> monitor.getAttributes().get("connector_id"))
			.collect(Collectors.toSet());

		// Collect metrics that represent "host up" status for this host.
		final Set<NumberMetric> hostUpMetrics = Optional.ofNullable(telemetryManager.getEndpointHostMonitor())
			.map(Monitor::getMetrics)
			.orElse(Collections.emptyMap())
			.entrySet()
			.stream()
			.filter(metric -> metric.getKey().startsWith("metricshub.host.up"))
			.map(Map.Entry::getValue)
			.filter(NumberMetric.class::isInstance)
			.map(NumberMetric.class::cast)
			.collect(Collectors.toSet());

		// Extract protocol identifiers from the collected metrics.
		final Set<String> protocols = hostUpMetrics.stream()
			.map(metric -> metric.getAttributes().get("protocol"))
			.collect(Collectors.toSet());

		// Build and return the final HostDetails object.
		return HostDetails.builder().configuredProtocols(protocols).workingConnectors(connectors).tools(tools).build();
	}

	/**
	 * Builds a {@link HostToolResponse} signalling that the hostname argument is missing.
	 *
	 * @return a host-level response containing an error payload for the null hostname
	 */
	private HostToolResponse<List<HostDetails>> buildNullHostnameResponse() {
		return IMCPToolService.super.buildNullHostnameResponse(
			() -> List.of(HostDetails.builder().errorMessage(NULL_HOSTNAME_ERROR).build())
		);
	}
}
