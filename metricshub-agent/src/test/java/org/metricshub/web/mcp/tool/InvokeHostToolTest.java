package org.metricshub.web.mcp.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.web.mcp.HostToolResponse;
import org.metricshub.web.mcp.MultiHostToolResponse;
import org.springframework.ai.tool.ToolCallback;

/**
 * A protocol or connector tool run through {@link InvokeHostTool#NAME} on the agent's own MCP server.
 */
class InvokeHostToolTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private AgentContext agentContext;
	private ToolCallback[] tools;

	@BeforeEach
	void setUp() {
		agentContext = HostToolsFixture.agentContext();
		// What the MCP server exposes by default: the agent's own tools, and no destructive one
		final List<ToolCallback> exposed = new ArrayList<>(HostToolsFixture.safeHostTools(agentContext));
		exposed.add(HostToolsFixture.productTool("ListHosts"));
		tools = exposed.toArray(ToolCallback[]::new);
	}

	private MultiHostToolResponse<?> run(final String arguments) throws Exception {
		return assertInstanceOf(
			MultiHostToolResponse.class,
			InvokeHostTool.run(MAPPER.readTree(arguments), tools, agentContext)
		);
	}

	private String refusal(final String arguments) throws Exception {
		final MultiHostToolResponse<?> result = run(arguments);
		assertEquals(List.of(), result.getHosts(), "nothing ran");
		return result.getErrorMessage();
	}

	@Test
	void aToolRunsOnTheHostsItAppliesToWithItsArguments() throws Exception {
		final MultiHostToolResponse<?> result = run("{\"name\":\"IPMI_SEL\",\"hostname\":[\"host-01\"]}");

		assertNull(result.getErrorMessage());
		assertEquals(List.of("host-01"), result.getHosts().stream().map(HostToolResponse::getHostname).toList());
		// A single name is taken as a list of one, as the tools themselves take it
		assertEquals(1, run("{\"name\":\"ipmi_sel\",\"hostname\":\"host-01\"}").getHosts().size());
		// The hosts it was checked against win over any the tool's arguments name
		assertEquals(
			List.of("host-01"),
			run("{\"name\":\"ipmi_sel\",\"hostname\":[\"host-01\"],\"arguments\":{\"hostname\":[\"host-02\"]}}").getHosts()
				.stream()
				.map(HostToolResponse::getHostname)
				.toList()
		);
		// The tool's own arguments reach it: it checks their types
		assertEquals(
			"The argument timeout must be of type integer",
			run("{\"name\":\"ipmi_sel\",\"hostname\":[\"host-01\"],\"arguments\":{\"timeout\":\"soon\"}}").getErrorMessage()
		);
	}

	@Test
	void aToolIsHeldToEveryHostOfTheCall() throws Exception {
		assertEquals(
			"Tool ipmi_sel does not apply to host host-02.",
			refusal("{\"name\":\"ipmi_sel\",\"hostname\":[\"host-02\"]}")
		);
		assertEquals(
			"Tool ipmi_sel does not apply to host host-02.",
			refusal("{\"name\":\"ipmi_sel\",\"hostname\":[\"host-01\",\"host-02\"]}")
		);
		assertEquals("Host host-99 is not configured.", refusal("{\"name\":\"ipmi_sel\",\"hostname\":[\"host-99\"]}"));
	}

	@Test
	void onlyAnExposedHostToolRuns() throws Exception {
		// Destructive, so not exposed without the flag, though it applies to host-01
		assertEquals(
			"Tool ipmi_chassis is not available.",
			refusal("{\"name\":\"ipmi_chassis\",\"hostname\":[\"host-01\"]}")
		);
		// One of the agent's own tools is called directly
		assertEquals("Tool ListHosts is not available.", refusal("{\"name\":\"ListHosts\",\"hostname\":[\"host-01\"]}"));
	}

	@Test
	void aDestructiveToolIsNeverRunThroughIt() throws Exception {
		// Exposed under the destructive flag, and applying to host-01: the MCP server advertises it on its own
		tools = HostToolsFixture.hostTools(agentContext).toArray(ToolCallback[]::new);

		assertEquals(
			"Tool ipmi_chassis changes the state of the host: call it directly.",
			refusal("{\"name\":\"ipmi_chassis\",\"hostname\":[\"host-01\"]}")
		);
		assertEquals(
			"Tool TestConnectorWithTool_reboot changes the state of the host: call it directly.",
			refusal("{\"name\":\"TestConnectorWithTool_reboot\",\"hostname\":[\"host-01\"]}")
		);
		assertNull(run("{\"name\":\"ipmi_sel\",\"hostname\":[\"host-01\"]}").getErrorMessage(), "a read still runs");
	}

	@Test
	void malformedArgumentsAreRefused() throws Exception {
		assertEquals("The name argument is required.", refusal("{\"hostname\":[\"host-01\"]}"));
		assertEquals(
			"The hostname argument must list at least one host.",
			refusal("{\"name\":\"ipmi_sel\",\"hostname\":[]}")
		);
		assertEquals(
			"The hostname argument must list at least one host.",
			refusal("{\"name\":\"ipmi_sel\",\"hostname\":[\"host-01\",1]}")
		);
		assertEquals(
			"The arguments argument must be an object.",
			refusal("{\"name\":\"ipmi_sel\",\"hostname\":[\"host-01\"],\"arguments\":\"timeout=5\"}")
		);
	}

	@Test
	void theMcpServerRendersItsResultPerHost() {
		final ToolCallback invokeHostTool = InvokeHostTool.callback(() -> tools, () -> agentContext);

		final CallToolResult refused = McpToolRegistrySync.toSpecification(invokeHostTool)
			.callHandler()
			.apply(
				null,
				CallToolRequest.builder(InvokeHostTool.NAME)
					.arguments(Map.of("name", "ipmi_sel", "hostname", List.of("host-02")))
					.build()
			);

		assertTrue(refused.isError());
		assertEquals(
			List.of("Tool ipmi_sel does not apply to host host-02."),
			refused.content().stream().map(content -> ((TextContent) content).text()).toList()
		);
	}
}
