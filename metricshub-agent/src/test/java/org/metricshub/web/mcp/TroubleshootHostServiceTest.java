package org.metricshub.web.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.snmp.SnmpConfiguration;
import org.metricshub.extension.snmp.SnmpExtension;
import org.metricshub.web.AgentContextHolder;
import org.metricshub.web.dto.mcp.TelemetryResult;
import org.mockito.ArgumentMatchers;
import org.mockito.MockedStatic;

class TroubleshootHostServiceTest {

	private static final String HOSTNAME = "test.domain.net";

	private TroubleshootHostService service;
	private AgentContextHolder agentContextHolder;
	private TelemetryManager telemetryManager;

	@BeforeEach
	void setup() {
		agentContextHolder = mock(AgentContextHolder.class);
		final AgentContext agentContext = mock(AgentContext.class);
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(new SnmpExtension()))
			.build();

		when(agentContextHolder.getAgentContext()).thenReturn(agentContext);
		when(agentContext.getExtensionManager()).thenReturn(extensionManager);

		final ConnectorStore connectorStore = mock(ConnectorStore.class);

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname(HOSTNAME)
			.hostId(HOSTNAME)
			.hostType(DeviceKind.LINUX)
			.configurations(Map.of(SnmpConfiguration.class, SnmpConfiguration.builder().build()))
			.build();

		telemetryManager = TelemetryManager.builder()
			.connectorStore(connectorStore)
			.hostConfiguration(hostConfiguration)
			.build();

		service = new TroubleshootHostService(agentContextHolder);
	}

	@Test
	void testCollectMetricsForHostNoTelemetryManager() {
		try (MockedStatic<MCPConfigHelper> mockedMCPConfigHelper = mockStatic(MCPConfigHelper.class)) {
			mockedMCPConfigHelper.when(() -> MCPConfigHelper.findTelemetryManagerByHostname(HOSTNAME, agentContextHolder))
				.thenReturn(List.of());
			mockedMCPConfigHelper.when(
				() -> MCPConfigHelper.<HostDetails>flattenHostsResult(
					ArgumentMatchers.<MultiHostToolResponse<List<HostDetails>>>any()
				)
			).thenCallRealMethod();
			final var result = collectMetrics(null);

			assertEquals(
				new TelemetryResult(TroubleshootHostService.HOSTNAME_NOT_CONFIGURED_MSG.formatted(HOSTNAME)),
				result,
				"Unexpected result when no telemetry manager is found for the hostname."
			);
		}
	}

	@Test
	void testCollectMetricsForHost() {
		try (MockedStatic<MCPConfigHelper> mockedMCPConfigHelper = mockStatic(MCPConfigHelper.class)) {
			mockedMCPConfigHelper.when(() -> MCPConfigHelper.findTelemetryManagerByHostname(HOSTNAME, agentContextHolder))
				.thenReturn(List.of(telemetryManager));
			final TelemetryManager telemetryManagerMock = mock(TelemetryManager.class);
			mockedMCPConfigHelper.when(() -> MCPConfigHelper.newFrom(telemetryManager, null))
				.thenReturn(telemetryManagerMock);
			mockedMCPConfigHelper.when(
				() -> MCPConfigHelper.<HostDetails>flattenHostsResult(
					ArgumentMatchers.<MultiHostToolResponse<List<HostDetails>>>any()
				)
			).thenCallRealMethod();

			// Mock returns empty monitors map so the converter produces null telemetry
			when(telemetryManagerMock.getMonitors()).thenReturn(new HashMap<>());

			final var result = collectMetrics(null);

			assertNotNull(result, "Result should not be null when triggering resource collection.");

			verify(telemetryManagerMock, times(1)).run(any(), any(), any(), any(), any());

			verify(telemetryManagerMock, times(1)).run(any(), any(), any(), any(), any(), any());
		}
	}

	@Test
	void testTestAvailableConnectorsForHostNoTelemetryManager() {
		try (MockedStatic<MCPConfigHelper> mockedMCPConfigHelper = mockStatic(MCPConfigHelper.class)) {
			mockedMCPConfigHelper.when(() -> MCPConfigHelper.findTelemetryManagerByHostname(HOSTNAME, agentContextHolder))
				.thenReturn(List.of());
			mockedMCPConfigHelper.when(
				() -> MCPConfigHelper.<HostDetails>flattenHostsResult(
					ArgumentMatchers.<MultiHostToolResponse<List<HostDetails>>>any()
				)
			).thenCallRealMethod();
			final var result = testAvailableConnectors(null);

			assertEquals(
				new TelemetryResult(TroubleshootHostService.HOSTNAME_NOT_CONFIGURED_MSG.formatted(HOSTNAME)),
				result,
				"Unexpected result when no telemetry manager is found for the hostname."
			);
		}
	}

	@Test
	void testGetMetricsFromCacheForHostNoTelemetryManager() {
		try (MockedStatic<MCPConfigHelper> mockedMCPConfigHelper = mockStatic(MCPConfigHelper.class)) {
			mockedMCPConfigHelper.when(() -> MCPConfigHelper.findTelemetryManagerByHostname(HOSTNAME, agentContextHolder))
				.thenReturn(List.of());
			mockedMCPConfigHelper.when(
				() -> MCPConfigHelper.<HostDetails>flattenHostsResult(
					ArgumentMatchers.<MultiHostToolResponse<List<HostDetails>>>any()
				)
			).thenCallRealMethod();
			final var result = getMetricsFromCache();

			assertEquals(
				new TelemetryResult(TroubleshootHostService.HOSTNAME_NOT_CONFIGURED_MSG.formatted(HOSTNAME)),
				result,
				"Unexpected result when no telemetry manager is found for the hostname."
			);
		}
	}

	@Test
	void testGetMetricsFromCacheForHost() {
		try (MockedStatic<MCPConfigHelper> mockedMCPConfigHelper = mockStatic(MCPConfigHelper.class)) {
			mockedMCPConfigHelper.when(() -> MCPConfigHelper.findTelemetryManagerByHostname(HOSTNAME, agentContextHolder))
				.thenReturn(List.of(telemetryManager));
			mockedMCPConfigHelper.when(
				() -> MCPConfigHelper.<HostDetails>flattenHostsResult(
					ArgumentMatchers.<MultiHostToolResponse<List<HostDetails>>>any()
				)
			).thenCallRealMethod();
			final var result = getMetricsFromCache();

			assertNotNull(result, "Result should not be null when telemetry manager is found.");
		}
	}

	@Test
	void testGetMetricsFromCacheForHostKeepsTheMonitorTypesAsked() {
		telemetryManager.getMonitors().put("fan", Map.of("fan-1", Monitor.builder().type("fan").build()));
		telemetryManager.getMonitors().put("cpu", Map.of("cpu-1", Monitor.builder().type("cpu").build()));
		try (MockedStatic<MCPConfigHelper> mockedMCPConfigHelper = mockStatic(MCPConfigHelper.class)) {
			mockedMCPConfigHelper.when(() -> MCPConfigHelper.findTelemetryManagerByHostname(HOSTNAME, agentContextHolder))
				.thenReturn(List.of(telemetryManager));
			mockedMCPConfigHelper.when(
				() -> MCPConfigHelper.<HostDetails>flattenHostsResult(
					ArgumentMatchers.<MultiHostToolResponse<List<HostDetails>>>any()
				)
			).thenCallRealMethod();

			final TelemetryResult all = getMetricsFromCache(null);
			final TelemetryResult fans = getMetricsFromCache(List.of("fan"));
			final TelemetryResult unknown = getMetricsFromCache(List.of("volume"));

			assertEquals(Set.of("fan", "cpu"), all.getTelemetry().getMonitors().keySet(), "absent, every type");
			assertEquals(Set.of("fan"), fans.getTelemetry().getMonitors().keySet(), "only the type asked for");
			assertNull(unknown.getTelemetry());
			assertEquals(
				TroubleshootHostService.NO_MONITOR_OF_TYPES_MSG.formatted(List.of("volume"), "cpu, fan"),
				unknown.getErrorMessage(),
				"a type the host does not have names the types it has"
			);
		}
	}

	@Test
	void testTestAvailableConnectorsForHost() {
		try (MockedStatic<MCPConfigHelper> mockedMCPConfigHelper = mockStatic(MCPConfigHelper.class)) {
			mockedMCPConfigHelper.when(() -> MCPConfigHelper.findTelemetryManagerByHostname(HOSTNAME, agentContextHolder))
				.thenReturn(List.of(telemetryManager));
			final TelemetryManager telemetryManagerMock = mock(TelemetryManager.class);
			mockedMCPConfigHelper.when(() -> MCPConfigHelper.newFrom(telemetryManager, null))
				.thenReturn(telemetryManagerMock);
			mockedMCPConfigHelper.when(
				() -> MCPConfigHelper.<HostDetails>flattenHostsResult(
					ArgumentMatchers.<MultiHostToolResponse<List<HostDetails>>>any()
				)
			).thenCallRealMethod();

			// Mock returns empty monitors map so the converter produces null telemetry
			when(telemetryManagerMock.getMonitors()).thenReturn(new HashMap<>());

			final var result = testAvailableConnectors(null);

			assertNotNull(result, "Result should not be null when triggering connector test.");
			verify(telemetryManagerMock, times(1)).run(any(), any(), any(), any(), any());
		}
	}

	private TelemetryResult collectMetrics(final String connectorId) {
		return service.collectMetricsForHost(List.of(HOSTNAME), connectorId, null, 1).getHosts().get(0).getResponse();
	}

	private TelemetryResult getMetricsFromCache() {
		return getMetricsFromCache(null);
	}

	private TelemetryResult getMetricsFromCache(final List<String> monitorTypes) {
		return service.getMetricsFromCacheForHost(List.of(HOSTNAME), monitorTypes, 1).getHosts().get(0).getResponse();
	}

	private TelemetryResult testAvailableConnectors(final String connectorId) {
		return service.testAvailableConnectorsForHost(List.of(HOSTNAME), connectorId, 1).getHosts().get(0).getResponse();
	}
}
