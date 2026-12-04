package org.metricshub.web.controller;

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
 * ╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱
 */

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.openai.client.OpenAIClient;
import com.openai.core.http.StreamResponse;
import com.openai.models.responses.ResponseCreateParams;
import com.openai.models.responses.ResponseCreatedEvent;
import com.openai.models.responses.ResponseFunctionToolCall;
import com.openai.models.responses.ResponseInputItem;
import com.openai.models.responses.ResponseOutputItem;
import com.openai.models.responses.ResponseOutputItemDoneEvent;
import com.openai.models.responses.ResponseStreamEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.web.AgentContextHolder;
import org.metricshub.web.config.ChatOpenAiConfigurationProperties;
import org.metricshub.web.config.ToolCallbackConfiguration;
import org.metricshub.web.dto.chat.ChatRequest;
import org.metricshub.web.mcp.HostDetails;
import org.metricshub.web.mcp.HostDetailsService;
import org.metricshub.web.mcp.HostToolResponse;
import org.metricshub.web.mcp.MultiHostToolResponse;
import org.metricshub.web.mcp.PingToolService;
import org.metricshub.web.mcp.tool.DynamicToolCallback;
import org.metricshub.web.service.openai.ToolResponseManagerService;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.util.json.JsonParser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tests for ChatController.
 */
@SpringJUnitConfig(classes = { ToolCallbackConfiguration.class, ChatControllerTest.TestConfig.class })
class ChatControllerTest {

	@Autowired
	private ToolCallbackProvider toolCallbackProvider;

	@Test
	void testShouldReturnSseEmitterWhenApiKeyMissing() {
		// Setup
		final ChatOpenAiConfigurationProperties chatConfig = new ChatOpenAiConfigurationProperties();
		chatConfig.setApiKey(""); // Empty API key
		final OpenAIClient client = mock(OpenAIClient.class);
		final ToolResponseManagerService toolResponseManagerService = mock(ToolResponseManagerService.class);
		final JsonMapper objectMapper = new JsonMapper();
		final ChatController controller = new ChatController(
			Optional.of(client),
			chatConfig,
			toolCallbackProvider,
			toolResponseManagerService,
			objectMapper
		);

		final ChatRequest request = new ChatRequest("Hello", new ArrayList<>());

		// Execute
		final SseEmitter emitter = controller.stream(request);

		// Verify
		assertNotNull(emitter, "SseEmitter should not be null");
	}

	@Test
	void testShouldReturnSseEmitterWhenApiKeyConfigured() {
		// Setup config
		final ChatOpenAiConfigurationProperties chatConfig = new ChatOpenAiConfigurationProperties();
		chatConfig.setApiKey("sk-test-key");
		chatConfig.setModel("gpt-5"); // or whatever default your props require

		// OpenAI client deep stubs
		final OpenAIClient client = mock(OpenAIClient.class, Mockito.RETURNS_DEEP_STUBS);

		// Mock StreamResponse + its stream() method
		@SuppressWarnings("unchecked")
		final StreamResponse<ResponseStreamEvent> streamResponse = mock(StreamResponse.class);

		// empty stream -> controller ends and sends "done"
		when(streamResponse.stream()).thenReturn(java.util.stream.Stream.empty());

		// Return our mocked stream response
		when(client.responses().createStreaming(any(ResponseCreateParams.class))).thenReturn(streamResponse);

		// Controller under test
		final ToolResponseManagerService toolResponseManagerService = mock(ToolResponseManagerService.class);
		final JsonMapper objectMapper = new JsonMapper();
		when(toolResponseManagerService.adaptToolOutput(any(), any())).thenAnswer(inv -> inv.getArgument(1));
		final ChatController controller = new ChatController(
			Optional.of(client),
			chatConfig,
			toolCallbackProvider,
			toolResponseManagerService,
			objectMapper
		);

		final ChatRequest request = new ChatRequest("Hello", new ArrayList<>());

		// Execute
		final SseEmitter emitter = controller.stream(request);

		// Verify immediate return value
		assertNotNull(emitter, "SseEmitter should not be null");

		// Verify async call happened
		verify(client.responses(), timeout(1000)).createStreaming(any(ResponseCreateParams.class));

		// Verify the response stream was consumed and then closed by try-with-resources
		verify(streamResponse, timeout(1000)).stream();
		verify(streamResponse, timeout(1000)).close();
	}

	@Test
	void testTheAgentToolsIncludeGetHostDetails() {
		// Built with the provider it names a host's tools from, which is built from it: no cycle between the two
		assertTrue(
			Stream.of(toolCallbackProvider.getToolCallbacks())
				.anyMatch(tool -> HostDetailsService.TOOL_NAME.equals(tool.getToolDefinition().name()))
		);
	}

	private static ToolDefinition definition(final String name) {
		return ToolDefinition.builder()
			.name(name)
			.description(name)
			.inputSchema("{\"type\":\"object\",\"properties\":{}}")
			.build();
	}

	/**
	 * @param calls the tools the model calls, by call id
	 * @return a stream in which the model calls them
	 */
	private static StreamResponse<ResponseStreamEvent> modelCalls(final Map<String, String> calls) {
		final List<ResponseStreamEvent> events = new ArrayList<>();
		final ResponseCreatedEvent created = mock(ResponseCreatedEvent.class, Mockito.RETURNS_DEEP_STUBS);
		when(created.response().id()).thenReturn("response-1");
		final ResponseStreamEvent createdEvent = mock(ResponseStreamEvent.class);
		when(createdEvent.created()).thenReturn(Optional.of(created));
		events.add(createdEvent);
		long index = 0;
		for (final Map.Entry<String, String> call : calls.entrySet()) {
			final ResponseFunctionToolCall functionCall = mock(ResponseFunctionToolCall.class);
			when(functionCall.callId()).thenReturn(call.getKey());
			when(functionCall.name()).thenReturn(call.getValue());
			final ResponseOutputItem item = mock(ResponseOutputItem.class);
			when(item.isFunctionCall()).thenReturn(true);
			when(item.functionCall()).thenReturn(Optional.of(functionCall));
			final ResponseOutputItemDoneEvent done = mock(ResponseOutputItemDoneEvent.class);
			when(done.item()).thenReturn(item);
			when(done.outputIndex()).thenReturn(index++);
			final ResponseStreamEvent event = mock(ResponseStreamEvent.class);
			when(event.outputItemDone()).thenReturn(Optional.of(done));
			events.add(event);
		}
		@SuppressWarnings("unchecked")
		final StreamResponse<ResponseStreamEvent> stream = mock(StreamResponse.class);
		when(stream.stream()).thenReturn(events.stream());
		return stream;
	}

	private static List<String> toolsOf(final ResponseCreateParams params) {
		return params.tools().orElseThrow().stream().flatMap(tool -> tool.function().stream()).map(f -> f.name()).toList();
	}

	@Test
	void testAHostsToolsAreOfferedInTheFollowUpOnceTheModelAskedForTheHost() {
		final ChatOpenAiConfigurationProperties chatConfig = new ChatOpenAiConfigurationProperties();
		chatConfig.setApiKey("sk-test-key");
		chatConfig.setModel("gpt-5");

		// GetHostDetails names ssh_runCommand for host-01; ipmi_sel is never named
		final String hostDetails = JsonParser.toJson(
			MultiHostToolResponse.<HostDetails>builder()
				.hosts(
					List.of(
						HostToolResponse.<HostDetails>builder()
							.hostname("host-01")
							.response(HostDetails.builder().tools(List.of("ssh_runCommand")).build())
							.build()
					)
				)
				.build()
		);
		final ToolCallback getHostDetails = new ToolCallback() {
			@Override
			public ToolDefinition getToolDefinition() {
				return definition(HostDetailsService.TOOL_NAME);
			}

			@Override
			public String call(final String toolInput) {
				return hostDetails;
			}
		};
		final ToolCallbackProvider tools = ToolCallbackProvider.from(
			List.of(
				getHostDetails,
				new DynamicToolCallback(definition("ssh_runCommand"), arguments -> Map.of()),
				new DynamicToolCallback(definition("ipmi_sel"), arguments -> Map.of())
			)
		);

		final OpenAIClient client = mock(OpenAIClient.class, Mockito.RETURNS_DEEP_STUBS);
		final StreamResponse<ResponseStreamEvent> first = modelCalls(Map.of("call-1", HostDetailsService.TOOL_NAME));
		// The model calls a tool of the host, and one not offered: the turn goes on
		final StreamResponse<ResponseStreamEvent> second = modelCalls(Map.of("call-2", "ssh_runCommand"));
		final StreamResponse<ResponseStreamEvent> third = modelCalls(Map.of("call-3", "ipmi_sel"));
		final StreamResponse<ResponseStreamEvent> last = modelCalls(Map.of());
		when(client.responses().createStreaming(any(ResponseCreateParams.class))).thenReturn(first, second, third, last);

		// The output the model reads may be cut to a manifest: the tools are taken from the whole result
		final ToolResponseManagerService toolResponseManagerService = mock(ToolResponseManagerService.class);
		when(toolResponseManagerService.adaptToolOutput(any(), any())).thenReturn("{\"type\":\"tool_output_manifest\"}");

		new ChatController(Optional.of(client), chatConfig, tools, toolResponseManagerService, new JsonMapper()).stream(
			new ChatRequest("Is host-01 alive?", new ArrayList<>())
		);

		final ArgumentCaptor<ResponseCreateParams> requests = ArgumentCaptor.forClass(ResponseCreateParams.class);
		verify(client.responses(), timeout(5000).times(4)).createStreaming(requests.capture());
		final List<ResponseCreateParams> sent = requests.getAllValues();
		assertEquals(List.of(HostDetailsService.TOOL_NAME), toolsOf(sent.get(0)));
		assertEquals(List.of(HostDetailsService.TOOL_NAME, "ssh_runCommand"), toolsOf(sent.get(1)));
		assertEquals(List.of(HostDetailsService.TOOL_NAME, "ssh_runCommand"), toolsOf(sent.get(3)));
		final ResponseInputItem.FunctionCallOutput refused = sent.get(3)
			.input()
			.orElseThrow()
			.asResponse()
			.get(0)
			.asFunctionCallOutput();
		assertEquals("call-3", refused.callId());
		assertTrue(refused.toString().contains("Tool ipmi_sel is not available"), refused.toString());
	}

	@Configuration
	@Import(HostDetailsService.class)
	static class TestConfig {

		@Bean
		public PingToolService pingToolService() {
			return mock(PingToolService.class);
		}

		@Bean
		public AgentContextHolder agentContextHolder() {
			final AgentContext agentContext = mock(AgentContext.class);
			when(agentContext.getExtensionManager()).thenReturn(ExtensionManager.empty());
			return new AgentContextHolder(agentContext);
		}
	}
}
