package org.metricshub.web.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.metricshub.web.mcp.HostDetails;
import org.metricshub.web.mcp.HostDetailsService;
import org.metricshub.web.mcp.HostToolResponse;
import org.metricshub.web.mcp.MultiHostToolResponse;
import org.metricshub.web.mcp.tool.DynamicToolCallback;
import org.metricshub.web.mcp.tool.HostToolsFixture;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.util.json.JsonParser;
import tools.jackson.databind.json.JsonMapper;

/**
 * The tools a chat turn offers: the agent's own from the start, a host's once the model asked for the host.
 */
class ChatTurnToolsTest {

	private static final ToolCallback GET_HOST_DETAILS = HostToolsFixture.productTool(HostDetailsService.TOOL_NAME);
	private static final ToolCallback LIST_HOSTS = HostToolsFixture.productTool("ListHosts");
	private static final ToolCallback SSH = hostTool("ssh_runCommand");
	private static final ToolCallback SEL = hostTool("ipmi_sel");

	private static ToolCallback hostTool(final String name) {
		return new DynamicToolCallback(
			ToolDefinition.builder()
				.name(name)
				.description(name)
				.inputSchema("{\"type\":\"object\",\"properties\":{}}")
				.build(),
			arguments -> Map.of()
		);
	}

	/**
	 * @param tools the tools named for one host
	 * @return the JSON GetHostDetails answers with, as Spring AI serializes it for the chat
	 */
	private static String hostDetails(final String... tools) {
		return JsonParser.toJson(
			MultiHostToolResponse.<HostDetails>builder()
				.hosts(
					List.of(
						HostToolResponse.<HostDetails>builder()
							.hostname("host-01")
							.response(HostDetails.builder().tools(List.of(tools)).build())
							.build()
					)
				)
				.build()
		);
	}

	private static List<String> offered(final ChatTurnTools turn) {
		return turn.tools().stream().map(tool -> tool.function().orElseThrow().name()).toList();
	}

	@Test
	void aHostsToolsAreOfferedOnceTheModelAskedForTheHost() {
		final ChatTurnTools turn = new ChatTurnTools(
			new ToolCallback[] { GET_HOST_DETAILS, SSH, LIST_HOSTS, SEL },
			JsonMapper.builder().build()
		);

		assertEquals(List.of(HostDetailsService.TOOL_NAME, "ListHosts"), offered(turn));
		assertNull(turn.find("ssh_runCommand"));

		// Another tool naming tools offers nothing, nor does an answer that is not JSON
		turn.offerToolsOf("ListHosts", hostDetails("ssh_runCommand"));
		turn.offerToolsOf(HostDetailsService.TOOL_NAME, "Host not found");
		assertEquals(List.of(HostDetailsService.TOOL_NAME, "ListHosts"), offered(turn));

		// Matched ignoring case, a tool the turn's snapshot does not have left out
		turn.offerToolsOf("getHostDetails", hostDetails("SSH_RUNCOMMAND", "unknown_tool"));
		assertEquals(List.of(HostDetailsService.TOOL_NAME, "ListHosts", "ssh_runCommand"), offered(turn));
		assertSame(SSH, turn.find("ssh_runcommand"));

		// Added, never removed: a call the model already emitted still resolves
		turn.offerToolsOf(HostDetailsService.TOOL_NAME, hostDetails("ipmi_sel"));
		assertEquals(List.of(HostDetailsService.TOOL_NAME, "ListHosts", "ssh_runCommand", "ipmi_sel"), offered(turn));
		assertSame(SSH, turn.find("ssh_runCommand"));
	}
}
