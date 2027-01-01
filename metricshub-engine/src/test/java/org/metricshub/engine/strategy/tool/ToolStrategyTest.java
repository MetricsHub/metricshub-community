package org.metricshub.engine.strategy.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.spy;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.helpers.MetricsHubConstants;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.tool.ConnectorTool;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.strategy.command.CommandRunner;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.ConnectorNamespace;
import org.metricshub.engine.telemetry.MonitorFactory;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.mockito.InOrder;

class ToolStrategyTest {

	private static final Path YAML_TEST_PATH = Paths.get("src", "test", "resources", "test-files", "strategy", "tool");
	private static final String CONNECTOR_ID = "TestConnectorWithTool";
	private static final String TOOL = "listThings";

	private ToolStrategy newStrategy(final String toolName, final Map<String, String> arguments) {
		return newStrategy(toolName, arguments, false);
	}

	private ToolStrategy newStrategy(final String toolName, final Map<String, String> arguments, final boolean spied) {
		final ConnectorStore connectorStore = new ConnectorStore(YAML_TEST_PATH);
		final Connector connector = connectorStore.getStore().get(CONNECTOR_ID);
		final TelemetryManager built = TelemetryManager.builder()
			.connectorStore(connectorStore)
			.hostConfiguration(
				HostConfiguration.builder().hostId("host-01").hostname("host-01").hostType(DeviceKind.LINUX).build()
			)
			.build();
		final TelemetryManager telemetryManager = spied ? spy(built) : built;
		// The agent creates the endpoint host monitor the surrounding jobs record their duration on
		MonitorFactory.builder()
			.telemetryManager(telemetryManager)
			.discoveryTime(System.currentTimeMillis())
			.keys(new HashSet<>(Set.of(MetricsHubConstants.HOST_NAME)))
			.build()
			.createEndpointHostMonitor();
		return ToolStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(System.currentTimeMillis())
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.empty())
			.connector(connector)
			.toolName(toolName)
			.arguments(arguments)
			.build();
	}

	@Test
	void testRunUsesBeforeAllAndClosesWithAfterAll() {
		final ToolStrategy strategy = newStrategy("withSession", Map.of());
		final TelemetryManager telemetryManager = strategy.getTelemetryManager();
		final ConnectorNamespace namespace = spy(ConnectorNamespace.builder().build());
		telemetryManager.getHostProperties().getConnectorNamespaces().put(CONNECTOR_ID, namespace);
		final AtomicReference<CommandRunner> runnerAtLogout = new AtomicReference<>();
		doAnswer(invocation -> {
			runnerAtLogout.set(namespace.getCommandRunner().get());
			return invocation.callRealMethod();
		}).when(namespace).addSourceResult(eq("${source::afterAll.logout}"), any());

		strategy.run();

		// The commands of the tool share a connection, closed after the afterAll
		assertNotNull(runnerAtLogout.get());
		assertNull(namespace.getCommandRunner().get());
		// The session token fetched in beforeAll reached the tool's source
		assertEquals(List.of(List.of("token-123-used")), strategy.getResult().getTable());
		// And afterAll ran once the tool was done
		final SourceResult logout = telemetryManager.getHostProperties()
			.getConnectorNamespace(CONNECTOR_ID)
			.getSourceResult("${source::afterAll.logout}");
		assertEquals(List.of(List.of("bye")), logout.getTable());
	}

	@Test
	void testCancelledToolLogsOutAndReturnsNothing() {
		final ToolStrategy strategy = newStrategy("withSession", Map.of());
		final TelemetryManager telemetryManager = strategy.getTelemetryManager();
		final ConnectorNamespace namespace = spy(ConnectorNamespace.builder().build());
		telemetryManager.getHostProperties().getConnectorNamespaces().put(CONNECTOR_ID, namespace);
		// The tool is cancelled while its source table is stored
		doAnswer(invocation -> {
			Thread.currentThread().interrupt();
			return invocation.callRealMethod();
		}).when(namespace).addSourceResult(eq("${source::tools.withSession.sources.authenticated}"), any());

		try {
			strategy.run();
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
		}

		// No table of a cut-short run, and the session opened in beforeAll is closed
		assertTrue(strategy.getResult().isEmpty());
		assertEquals(List.of(List.of("bye")), namespace.getSourceResult("${source::afterAll.logout}").getTable());
	}

	@Test
	void testRunSubstitutesArgumentsInSourcesAndComputes() {
		final ToolStrategy strategy = newStrategy(TOOL, Map.of("pattern", "^b", "owner", "me"));

		strategy.run();

		// The filter ran on the first source, the append on the second: both read ${param::...}
		assertEquals(List.of(List.of("beta", "2-me")), strategy.getResult().getTable());
	}

	@Test
	void testTheCallDecidesWhetherTheToolElevates() {
		// A tool without sudo commands, and one called without useSudo, elevate nothing: useSudoCommands is ignored
		for (final ToolStrategy plain : List.of(
			newStrategy(TOOL, Map.of("owner", "me"), true),
			newStrategy("sudoNotes", Map.of(), true)
		)) {
			plain.run();
			final InOrder inOrder = inOrder(plain.getTelemetryManager());
			inOrder.verify(plain.getTelemetryManager()).setToolSudo(false);
			inOrder.verify(plain.getTelemetryManager()).setToolSudo(null);
		}

		// With useSudo, for the tool's own sources only: beforeAll and afterAll keep the rules of the monitoring
		final ToolStrategy withSudo = newStrategy("sudoNotes", Map.of(ConnectorTool.USE_SUDO, "true"), true);
		withSudo.run();
		final InOrder inOrder = inOrder(withSudo.getTelemetryManager());
		inOrder.verify(withSudo.getTelemetryManager()).setToolSudo(true);
		inOrder.verify(withSudo.getTelemetryManager()).setToolSudo(null);
		assertNull(withSudo.getTelemetryManager().getToolSudo());
	}

	@Test
	void testRunAppliesParameterDefaults() {
		final ToolStrategy strategy = newStrategy(TOOL, Map.of("owner", "me"));

		strategy.run();

		assertEquals(
			List.of(List.of("alpha", "1-me"), List.of("beta", "2-me"), List.of("gamma", "3-me")),
			strategy.getResult().getTable()
		);
	}

	@Test
	void testRunRejectsMissingRequiredArgument() {
		final ToolStrategy strategy = newStrategy(TOOL, Map.of("pattern", ".*"));

		final IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, strategy::run);

		assertTrue(exception.getMessage().contains("owner"), exception.getMessage());
		assertTrue(strategy.getResult().isEmpty());
	}

	@Test
	void testFailedSourceStopsTheToolWithItsError() {
		final ToolStrategy strategy = newStrategy("failing", Map.of());

		strategy.run();

		// The copy is not run: the result is the error of the command, for the assistant
		assertEquals(
			"Not executed: no extension for the CommandLineSource source, or no configuration for its protocol on the host.",
			strategy.getResult().getError()
		);
		// The copy is stored as failed too
		assertEquals(
			"Not executed: source ${source::tools.failing.sources.command} failed: Not executed: no extension for the CommandLineSource source, or no configuration for its protocol on the host.",
			strategy.getTelemetryManager()
				.getHostProperties()
				.getConnectorNamespace(CONNECTOR_ID)
				.getSourceResult("${source::tools.failing.sources.output}")
				.getError()
		);
	}

	@Test
	void testRunRejectsUnknownTool() {
		final ToolStrategy strategy = newStrategy("nope", Map.of());

		assertThrows(IllegalArgumentException.class, strategy::run);
	}
}
