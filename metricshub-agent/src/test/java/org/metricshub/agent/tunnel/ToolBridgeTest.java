package org.metricshub.agent.tunnel;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.metricshub.agent.tunnel.protocol.ToolErrorCode;
import org.metricshub.agent.tunnel.protocol.TunnelJson;
import org.metricshub.agent.tunnel.protocol.TunnelMessage;
import org.metricshub.agent.tunnel.protocol.TunnelMessage.AgentRegistered;
import org.metricshub.agent.tunnel.protocol.TunnelMessage.ToolError;
import org.metricshub.agent.tunnel.protocol.TunnelMessage.ToolInvoke;
import org.metricshub.agent.tunnel.protocol.TunnelMessage.ToolResult;
import org.metricshub.web.mcp.ToolAccess;
import org.metricshub.web.mcp.tool.ProductToolCallback;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;

class ToolBridgeTest {

	private static final long TIMEOUT_MS = 5_000;
	private static final long GENERATION = 1;

	private final BlockingQueue<TunnelMessage> answers = new LinkedBlockingQueue<>();
	private final BlockingQueue<Long> answeredGenerations = new LinkedBlockingQueue<>();
	private ToolCallback listHosts;
	private ToolCallback slow;
	private ToolBridge bridge;
	private ExecutorService workers;

	private static ToolCallback callback(final String name) {
		final ToolDefinition definition = mock(ToolDefinition.class);
		when(definition.name()).thenReturn(name);
		when(definition.description()).thenReturn(name);
		when(definition.inputSchema()).thenReturn("{\"type\":\"object\",\"properties\":{}}");
		final ToolCallback callback = mock(ToolCallback.class);
		when(callback.getToolDefinition()).thenReturn(definition);
		return callback;
	}

	/** The agent's own tools, as the configuration classifies them: the bridge runs only a classified tool. */
	private static ToolCallbackProvider provider(final ToolCallback... callbacks) {
		final ToolCallback[] classified = new ToolCallback[callbacks.length];
		for (int index = 0; index < callbacks.length; index++) {
			classified[index] = new ProductToolCallback(callbacks[index], ToolAccess.Access.READ);
		}
		final ToolCallbackProvider provider = mock(ToolCallbackProvider.class);
		when(provider.getToolCallbacks()).thenReturn(classified);
		return provider;
	}

	@BeforeEach
	void setUp() {
		listHosts = callback("ListHosts");
		slow = callback("Slow");
		final ToolCallbackProvider provider = provider(listHosts, slow);
		workers = ToolBridge.newWorkerPool();
		bridge = new ToolBridge(ToolRegistrySnapshot.from(provider, Set.of(), null), (answer, generation) -> {
			answers.add(answer);
			answeredGenerations.add(generation);
		}, workers);
	}

	@AfterEach
	void tearDown() {
		bridge.shutdown();
		workers.shutdownNow();
	}

	private static ToolInvoke invoke(final String tool, final long timeoutMs) {
		return new ToolInvoke("req-" + tool, tool, TunnelJson.MAPPER.createObjectNode(), timeoutMs);
	}

	private TunnelMessage answer() throws InterruptedException {
		final TunnelMessage answer = answers.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS);
		assertNotNull(answer, "An answer is expected");
		return answer;
	}

	@Test
	void shouldReturnTheToolOutputAsJson() throws Exception {
		when(listHosts.call(anyString())).thenReturn("{\"server-01\":{\"resourceGroupKey\":\"paris\"}}");

		bridge.invoke(new ToolInvoke("req-1", "ListHosts", TunnelJson.MAPPER.readTree("{}"), 10_000), GENERATION);

		final ToolResult result = assertInstanceOf(ToolResult.class, answer());
		assertEquals("req-1", result.requestId());
		assertEquals("paris", result.result().at("/server-01/resourceGroupKey").asText());
		assertTrue(result.durationMs() >= 0);
		assertEquals(0, bridge.inFlight());
	}

	@Test
	void aToolRunsWithTheToolsCentralIsOffered() throws Exception {
		// GetHostDetails names a host's tools among those: read here, unbound it would throw
		when(listHosts.call(anyString())).thenAnswer(
			call -> TunnelJson.MAPPER.writeValueAsString(
				HostToolsLookup.CALLER_TOOLS.get().stream().map(tool -> tool.getToolDefinition().name()).sorted().toList()
			)
		);

		bridge.invoke(invoke("ListHosts", 10_000), GENERATION);

		final ToolResult result = assertInstanceOf(ToolResult.class, answer());
		assertEquals("[\"ListHostTools\",\"ListHosts\",\"Slow\"]", result.result().toString());
	}

	@Test
	void theQuiescentMarkShouldWaitUntilTheAnswerIsHandedOver() throws Exception {
		final CountDownLatch handing = new CountDownLatch(1);
		final CountDownLatch handed = new CountDownLatch(1);
		final ToolBridge holding = new ToolBridge(
			ToolRegistrySnapshot.from(provider(listHosts, slow), Set.of(), null),
			(answer, generation) -> {
				handing.countDown();
				blockIgnoringInterruption(handed);
				answers.add(answer);
			},
			workers
		);
		when(listHosts.call(anyString())).thenReturn("{}");
		try {
			assertEquals(0, holding.quiescentMark());

			holding.invoke(invoke("ListHosts", 10_000), GENERATION);
			assertTrue(handing.await(TIMEOUT_MS, TimeUnit.MILLISECONDS));

			assertEquals(0, holding.inFlight(), "the slot is free already");
			assertEquals(-1, holding.quiescentMark(), "but the answer is not handed over yet");
			handed.countDown();
			assertNotNull(answers.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS));
			await().atMost(TIMEOUT_MS, TimeUnit.MILLISECONDS).until(() -> holding.quiescentMark() == 1);
		} finally {
			holding.shutdown();
		}
	}

	@Test
	void shouldWrapANonJsonOutputAsText() throws Exception {
		when(listHosts.call(anyString())).thenReturn("No host configured");

		bridge.invoke(invoke("ListHosts", 10_000), GENERATION);

		final ToolResult result = assertInstanceOf(ToolResult.class, answer());
		final JsonNode node = result.result();
		assertTrue(node.isTextual());
		assertEquals("No host configured", node.asText());
	}

	@Test
	void shouldPassTheArgumentsAndDefaultThemToAnEmptyObject() throws Exception {
		when(listHosts.call("{\"hostname\":[\"a\"]}")).thenReturn("1");
		when(listHosts.call("{}")).thenReturn("2");

		bridge.invoke(
			new ToolInvoke("req-args", "ListHosts", TunnelJson.MAPPER.readTree("{\"hostname\":[\"a\"]}"), 10_000),
			GENERATION
		);
		assertEquals(1, assertInstanceOf(ToolResult.class, answer()).result().asInt());

		bridge.invoke(new ToolInvoke("req-null", "ListHosts", null, 10_000), GENERATION);
		assertEquals(2, assertInstanceOf(ToolResult.class, answer()).result().asInt());
	}

	@Test
	void shouldRefuseAToolThatIsNotAdvertised() throws Exception {
		bridge.invoke(invoke("ExecuteSshCommandline", 10_000), GENERATION);

		final ToolError error = assertInstanceOf(ToolError.class, answer());
		assertEquals(ToolErrorCode.TOOL_NOT_AVAILABLE, error.code());
		assertEquals("req-ExecuteSshCommandline", error.requestId());
	}

	@Test
	void shouldMapBadArgumentsAndFailures() throws Exception {
		when(listHosts.call(anyString())).thenThrow(new IllegalArgumentException("hostname is required"));
		bridge.invoke(invoke("ListHosts", 10_000), GENERATION);
		final ToolError invalid = assertInstanceOf(ToolError.class, answer());
		assertEquals(ToolErrorCode.INVALID_ARGUMENTS, invalid.code());
		assertEquals("hostname is required", invalid.message());

		doThrow(new IllegalStateException("boom")).when(listHosts).call(anyString());
		bridge.invoke(invoke("ListHosts", 10_000), GENERATION);
		final ToolError failed = assertInstanceOf(ToolError.class, answer());
		assertEquals(ToolErrorCode.EXECUTION_ERROR, failed.code());
		assertEquals("boom", failed.message());
	}

	@Test
	void shouldTimeOutALongInvocationExactlyOnce() throws Exception {
		final CountDownLatch release = new CountDownLatch(1);
		when(slow.call(anyString())).thenAnswer(invocation -> {
			release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS);
			return "late";
		});

		bridge.invoke(invoke("Slow", 200), GENERATION);

		final ToolError error = assertInstanceOf(ToolError.class, answer());
		assertEquals(ToolErrorCode.TIMEOUT, error.code());
		release.countDown();
		// The late result must not produce a second answer
		assertEquals(null, answers.poll(500, TimeUnit.MILLISECONDS));
	}

	@Test
	void shouldHonorTheConcurrencyCap() throws Exception {
		bridge.setLimits(new AgentRegistered(30, 1_048_576, 1));
		final CountDownLatch release = new CountDownLatch(1);
		when(slow.call(anyString())).thenAnswer(invocation -> {
			release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS);
			return "done";
		});
		when(listHosts.call(anyString())).thenReturn("{}");

		bridge.invoke(invoke("Slow", 10_000), GENERATION);
		bridge.invoke(invoke("ListHosts", 10_000), GENERATION);

		final ToolError refused = assertInstanceOf(ToolError.class, answer());
		assertEquals(ToolErrorCode.TOO_MANY_INFLIGHT, refused.code());
		assertEquals("req-ListHosts", refused.requestId());

		release.countDown();
		final ToolResult done = assertInstanceOf(ToolResult.class, answer());
		assertEquals("req-Slow", done.requestId());
		assertEquals(0, bridge.inFlight());
	}

	@Test
	void shouldDropTheDeadlineOnceTheToolAnswered() throws Exception {
		when(listHosts.call(anyString())).thenReturn("{}");

		// A long server timeout must not keep the request queued in the timer once it is answered
		bridge.invoke(invoke("ListHosts", 600_000), GENERATION);

		assertInstanceOf(ToolResult.class, answer());
		await().atMost(TIMEOUT_MS, TimeUnit.MILLISECONDS).until(() -> bridge.pendingDeadlines() == 0);
	}

	@Test
	void shouldAnswerOnTheConnectionThatAsked() throws Exception {
		final CountDownLatch release = new CountDownLatch(1);
		when(slow.call(anyString())).thenAnswer(invocation -> {
			release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS);
			return "{}";
		});

		bridge.invoke(invoke("Slow", 10_000), 7);
		release.countDown();
		assertInstanceOf(ToolResult.class, answer());

		// The answer carries the connection that asked for it, whatever happened in between. That
		// number is what the client compares before putting anything on a socket, on the very
		// thread that changes it -- so an answer outliving its session cannot reach the next one.
		assertEquals(7L, answeredGenerations.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS));
	}

	/**
	 * A callback that does not observe its interruption, the way a blocking socket read does not.
	 * Its thread cannot be taken back; what the bridge does about that is what these tests are for.
	 */
	@Test
	void shouldRunTheRebuiltCallbackAfterAnUpdate() throws Exception {
		final ToolCallback rebuilt = callback("ListHosts");
		when(rebuilt.call(anyString())).thenReturn("\"rebuilt\"");
		final ToolCallbackProvider provider = provider(rebuilt, slow);

		bridge.update(ToolRegistrySnapshot.from(provider, Set.of(), null));
		bridge.invoke(invoke("ListHosts", 10_000), GENERATION);

		final ToolResult result = assertInstanceOf(ToolResult.class, answer());
		assertEquals("rebuilt", result.result().asText());
		verify(listHosts, never()).call(anyString());
	}

	private static void blockIgnoringInterruption(final CountDownLatch until) {
		boolean released = false;
		while (!released) {
			try {
				released = until.await(1, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				// Deliberately swallowed: that is the case being reproduced
			}
		}
	}

	@Test
	void anInvocationPastItsDeadlineShouldNotHoldTheQuiescentMark() throws Exception {
		final CountDownLatch stuck = new CountDownLatch(1);
		when(slow.call(anyString())).thenAnswer(invocation -> {
			blockIgnoringInterruption(stuck);
			return "{}";
		});
		try {
			bridge.invoke(invoke("Slow", 200), GENERATION);
			assertInstanceOf(ToolError.class, answer(), "the timeout answer");

			// Still running, ignoring its interruption, but answered and its slot freed
			await().atMost(TIMEOUT_MS, TimeUnit.MILLISECONDS).until(() -> bridge.quiescentMark() == 1);
		} finally {
			stuck.countDown();
		}
	}

	@Test
	void shouldFreeTheSlotOfAnInvocationThatIgnoredItsDeadline() throws Exception {
		bridge.setLimits(new AgentRegistered(30, 8L * 1024 * 1024, 1));
		final CountDownLatch stuck = new CountDownLatch(1);
		when(slow.call(anyString())).thenAnswer(invocation -> {
			blockIgnoringInterruption(stuck);
			return "{}";
		});

		bridge.invoke(invoke("Slow", 100), GENERATION);

		// Central is told the invocation is over, and the slot goes back with the answer even
		// though the thread running it never will
		assertEquals(ToolErrorCode.TIMEOUT, assertInstanceOf(ToolError.class, answer()).code());
		await().atMost(TIMEOUT_MS, TimeUnit.MILLISECONDS)
			.untilAsserted(() -> assertEquals(0, bridge.inFlight(), "The deadline must release the slot"));

		// And the cap is genuinely free again: the next invocation runs rather than being refused
		when(listHosts.call(anyString())).thenReturn("{}");
		bridge.invoke(invoke("ListHosts", 10_000), GENERATION);
		assertInstanceOf(ToolResult.class, answer());
		stuck.countDown();
	}

	@Test
	void shouldRefuseWorkOnceEveryThreadIsHeldByAnAbandonedInvocation() throws Exception {
		// A concurrency cap high enough that it never fires: what must stop the pile-up here is the
		// thread ceiling, because a timed-out invocation gives back its slot and not its thread.
		bridge.setLimits(new AgentRegistered(30, 8L * 1024 * 1024, 10_000));
		final CountDownLatch stuck = new CountDownLatch(1);
		when(slow.call(anyString())).thenAnswer(invocation -> {
			blockIgnoringInterruption(stuck);
			return "{}";
		});

		final int attempts = ToolBridge.MAX_WORKER_THREADS + 8;
		try {
			for (int i = 0; i < attempts; i++) {
				bridge.invoke(new ToolInvoke("req-" + i, "Slow", TunnelJson.MAPPER.createObjectNode(), 50), GENERATION);
			}

			// Every attempt is answered: the ones that got a thread time out, the rest are refused
			await().atMost(TIMEOUT_MS, TimeUnit.MILLISECONDS).until(() -> answers.size() >= attempts);
			final long refused = answers.stream()
				.filter(ToolError.class::isInstance)
				.map(ToolError.class::cast)
				.filter(error -> error.message().startsWith("No worker available"))
				.count();
			assertTrue(refused > 0, "Past the thread ceiling an invocation must be refused, not queued forever");
		} finally {
			stuck.countDown();
		}
	}

	@Test
	void shutdownShouldInterruptWhatItCanRatherThanLeaveItOnASharedPool() throws Exception {
		final CountDownLatch started = new CountDownLatch(1);
		final CountDownLatch interrupted = new CountDownLatch(1);
		when(slow.call(anyString())).thenAnswer(invocation -> {
			started.countDown();
			try {
				// A callback that DOES observe its interruption. Its deadline was the only thing that
				// would ever deliver one, and shutting the timer down used to discard it -- leaving
				// this thread held on a pool the whole process shares.
				new CountDownLatch(1).await();
			} catch (InterruptedException e) {
				interrupted.countDown();
				Thread.currentThread().interrupt();
			}
			return "{}";
		});

		bridge.invoke(invoke("Slow", 600_000), GENERATION);
		assertTrue(started.await(TIMEOUT_MS, TimeUnit.MILLISECONDS), "The invocation must be running");

		bridge.shutdown();

		assertTrue(interrupted.await(TIMEOUT_MS, TimeUnit.MILLISECONDS), "Releasing the bridge releases its work");
	}

	@Test
	void aLostConnectionGivesBackTheSlotsItsWorkWasHolding() throws Exception {
		bridge.setLimits(new AgentRegistered(30, 8L * 1024 * 1024, 1));
		final CountDownLatch stuck = new CountDownLatch(1);
		when(slow.call(anyString())).thenAnswer(invocation -> {
			blockIgnoringInterruption(stuck);
			return "{}";
		});

		// A five-minute deadline: without the disconnect handling, the slot would be held for all of
		// it and the NEXT session's first invocation would be refused for work nobody awaits.
		bridge.invoke(invoke("Slow", 300_000), GENERATION);
		await().atMost(TIMEOUT_MS, TimeUnit.MILLISECONDS).until(() -> bridge.inFlight() == 1);

		bridge.cancelGeneration(GENERATION);

		await().atMost(TIMEOUT_MS, TimeUnit.MILLISECONDS)
			.untilAsserted(() -> assertEquals(0, bridge.inFlight(), "The lost connection's slot must come back"));
		assertEquals(null, answers.poll(200, TimeUnit.MILLISECONDS), "and nothing is answered to a session that is gone");

		// The next session can invoke immediately
		when(listHosts.call(anyString())).thenReturn("{}");
		bridge.invoke(invoke("ListHosts", 10_000), GENERATION + 1);
		assertInstanceOf(ToolResult.class, answer());
		stuck.countDown();
	}

	@Test
	void aLostConnectionTakesItsDeadlinesWithIt() throws Exception {
		// One worker, already occupied, so the second invocation is QUEUED rather than running.
		// Cancelling a queued worker means its body never runs -- and the body is the only thing
		// that drops its own deadline, so the timer went on holding the request and its arguments
		// for the whole timeout. Reconnect often enough and they pile up.
		final ToolCallbackProvider provider = provider(listHosts, slow);
		final ExecutorService single = Executors.newSingleThreadExecutor();
		final ToolBridge queueing = new ToolBridge(
			ToolRegistrySnapshot.from(provider, Set.of(), null),
			(answer, generation) -> answers.add(answer),
			single
		);
		queueing.setLimits(new AgentRegistered(30, 8L * 1024 * 1024, 2));
		final CountDownLatch occupied = new CountDownLatch(1);
		final CountDownLatch release = new CountDownLatch(1);
		when(slow.call(anyString())).thenAnswer(invocation -> {
			occupied.countDown();
			blockIgnoringInterruption(release);
			return "{}";
		});
		when(listHosts.call(anyString())).thenReturn("{}");

		try {
			queueing.invoke(invoke("Slow", 300_000), GENERATION);
			assertTrue(occupied.await(TIMEOUT_MS, TimeUnit.MILLISECONDS), "The only worker must be busy");
			queueing.invoke(invoke("ListHosts", 300_000), GENERATION);
			await().atMost(TIMEOUT_MS, TimeUnit.MILLISECONDS).until(() -> queueing.pendingDeadlines() == 2);

			queueing.cancelGeneration(GENERATION);

			await().atMost(TIMEOUT_MS, TimeUnit.MILLISECONDS)
				.untilAsserted(
					() -> assertEquals(
						0,
						queueing.pendingDeadlines(),
						"Work Central discarded must not keep its arguments in the timer queue"
					)
				);
		} finally {
			release.countDown();
			queueing.shutdown();
			single.shutdownNow();
		}
	}

	@Test
	void aMalformedInvocationIsAnsweredRatherThanSwallowed() throws Exception {
		// The advertised map is immutable, so asking it for a null key throws -- and the tunnel
		// callback would swallow that, leaving Central to wait out its whole deadline.
		bridge.invoke(new ToolInvoke("req-1", null, TunnelJson.MAPPER.createObjectNode(), 10_000), GENERATION);
		final ToolError missingTool = assertInstanceOf(ToolError.class, answer());
		assertEquals(ToolErrorCode.INVALID_ARGUMENTS, missingTool.code());
		assertEquals("req-1", missingTool.requestId(), "and it is correlated, or it helps nobody");

		// With no request id there is nothing to correlate: the server hears it as a protocol error
		bridge.invoke(new ToolInvoke(null, "ListHosts", TunnelJson.MAPPER.createObjectNode(), 10_000), GENERATION);
		assertInstanceOf(TunnelMessage.ProtocolError.class, answer());
	}

	@Test
	void shouldTrimAFailureDetailThatWouldNotFitAnErrorFrame() throws Exception {
		doThrow(new IllegalStateException("x".repeat(50_000))).when(slow).call(anyString());

		bridge.invoke(invoke("Slow", 10_000), GENERATION);

		final ToolError error = assertInstanceOf(ToolError.class, answer());
		assertEquals(ToolErrorCode.EXECUTION_ERROR, error.code());
		assertTrue(
			error.message().length() < ToolBridge.MAX_ERROR_DETAIL_CHARS + 100,
			"A failure must be reportable, so its detail is cut rather than the report refused"
		);
		assertTrue(error.message().endsWith("(truncated)"), "And the cut must be visible");
	}

	@Test
	void shouldNotSendAnErrorFrameThatWouldCostTheTunnel() throws Exception {
		// A small negotiated cap and a multibyte failure message: cut by characters, the detail still
		// encodes to four times its length, and a frame over the cap closes the tunnel (1009) --
		// losing the session, not just the answer.
		bridge.setLimits(new AgentRegistered(30, 512, 4));
		doThrow(new IllegalStateException("é".repeat(ToolBridge.MAX_ERROR_DETAIL_CHARS))).when(slow).call(anyString());

		bridge.invoke(invoke("Slow", 10_000), GENERATION);

		final ToolError error = assertInstanceOf(ToolError.class, answer());
		assertEquals(ToolErrorCode.EXECUTION_ERROR, error.code(), "Central still learns what happened");
		assertTrue(
			TunnelJson.write(error).getBytes(StandardCharsets.UTF_8).length <= 512,
			"and it learns it in a frame the server will accept"
		);
	}

	@Test
	void shouldCapTheRefusalsSentBeforeAWorkerEverRuns() throws Exception {
		// A tool this fleet does not advertise, and a cap too small for the complaint about it: the
		// refusal must still not be the frame that costs the tunnel.
		bridge.setLimits(new AgentRegistered(30, 200, 4));

		bridge.invoke(new ToolInvoke("req-1", "x".repeat(4_000), TunnelJson.MAPPER.createObjectNode(), 10_000), GENERATION);

		final ToolError error = assertInstanceOf(ToolError.class, answer());
		assertEquals(ToolErrorCode.TOOL_NOT_AVAILABLE, error.code());
		assertTrue(TunnelJson.write(error).getBytes(StandardCharsets.UTF_8).length <= 200, "and it fits");
	}

	@Test
	void shouldRefuseAResultAboveThePayloadCap() throws Exception {
		// Big enough for the refusal, far too small for the result it refuses
		bridge.setLimits(new AgentRegistered(30, 200, 4));
		when(listHosts.call(anyString())).thenReturn("{\"data\":\"" + "x".repeat(200) + "\"}");

		bridge.invoke(invoke("ListHosts", 10_000), GENERATION);

		final ToolError error = assertInstanceOf(ToolError.class, answer());
		assertEquals(ToolErrorCode.RESULT_TOO_LARGE, error.code());
	}
}
