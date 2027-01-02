package org.metricshub.web.mcp;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.configuration.AdditionalConnector;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.strategy.detection.ConnectorStagingManager;
import org.metricshub.engine.strategy.detection.ConnectorStagingManager.StagedConnectorIdentifiers;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.http.HttpConfiguration;
import org.metricshub.extension.ssh.SshConfiguration;
import org.metricshub.extension.ssh.SshExtension;
import org.metricshub.extension.wmi.WmiConfiguration;
import org.metricshub.web.AgentContextHolder;

class MCPConfigHelperTest {

	@Test
	void testResolveAllHostConfigurationsFromContext_returnsMatchingConfigurations() {
		// Given
		String hostname = "my-host";

		HttpConfiguration httpConfig = HttpConfiguration.builder()
			.hostname(hostname)
			.username("username")
			.password("password".toCharArray())
			.build();

		HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname(hostname)
			.configurations(Map.of(HttpConfiguration.class, httpConfig))
			.build();

		TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		Map<String, Map<String, TelemetryManager>> telemetryManagers = Map.of("group", Map.of("host-id", telemetryManager));

		AgentContext agentContext = mock(AgentContext.class);
		when(agentContext.getTelemetryManagers()).thenReturn(telemetryManagers);

		AgentContextHolder contextHolder = mock(AgentContextHolder.class);
		when(contextHolder.getAgentContext()).thenReturn(agentContext);

		// When
		Set<IConfiguration> result = MCPConfigHelper.resolveAllHostConfigurationCopiesFromContext(hostname, contextHolder);

		// Then
		assertEquals(1, result.size());
		assertTrue(result.contains(httpConfig));
	}

	@Test
	void testResolveAllHostConfigurationsFromContext_returnsEmptyIfNoMatch() {
		// Given
		String hostname = "non-existent-host";

		HttpConfiguration httpConfig = HttpConfiguration.builder()
			.hostname("different-host")
			.username("user")
			.password("pass".toCharArray())
			.build();

		HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname("different-host")
			.configurations(Map.of(HttpConfiguration.class, httpConfig))
			.build();

		TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		Map<String, Map<String, TelemetryManager>> telemetryManagers = Map.of("group", Map.of("host-id", telemetryManager));

		AgentContext agentContext = mock(AgentContext.class);
		when(agentContext.getTelemetryManagers()).thenReturn(telemetryManagers);

		AgentContextHolder contextHolder = mock(AgentContextHolder.class);
		when(contextHolder.getAgentContext()).thenReturn(agentContext);

		// When
		Set<IConfiguration> result = MCPConfigHelper.resolveAllHostConfigurationCopiesFromContext(hostname, contextHolder);

		// Then
		assertTrue(result.isEmpty());
	}

	@Test
	void testConvertConfigurationForProtocol_realHttpExtension() throws InvalidConfigurationException {
		HttpConfiguration sourceConfig = HttpConfiguration.builder()
			.username("admin")
			.password("pass123".toCharArray())
			.timeout(10L)
			.build();

		SshExtension sshExtension = mock(SshExtension.class);

		doCallRealMethod().when(sshExtension).buildConfiguration(eq("ssh"), any(JsonNode.class), any());
		IConfiguration result = MCPConfigHelper.convertConfigurationForProtocol(sourceConfig, "ssh", sshExtension);

		assertNotNull(result);
		assertTrue(result instanceof SshConfiguration);
		SshConfiguration sshResult = (SshConfiguration) result;
		assertEquals("admin", sshResult.getUsername());
		assertArrayEquals("pass123".toCharArray(), sshResult.getPassword());
	}

	@Test
	void testConvertConfigurationForProtocol_returnsNullIfInvalidConfig() throws InvalidConfigurationException {
		HttpConfiguration sourceConfig = HttpConfiguration.builder().build();

		SshExtension sshExtension = mock(SshExtension.class);
		doThrow(InvalidConfigurationException.class).when(sshExtension)
			.buildConfiguration(eq("ssh"), any(JsonNode.class), any());

		IConfiguration result = MCPConfigHelper.convertConfigurationForProtocol(sourceConfig, "ssh", sshExtension);

		assertNull(result);
	}

	@Test
	void testNewFromKeepsTheClockOffset() {
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(HostConfiguration.builder().hostname("host").build())
			.build();
		telemetryManager.getHostProperties().setClockOffset(-120L);
		telemetryManager.getHostProperties().setClockOffsetMeasuredAt(1000L);

		final TelemetryManager copy = MCPConfigHelper.newFrom(telemetryManager, "Connector");

		assertEquals(-120L, copy.getHostProperties().getClockOffset());
		assertEquals(1000L, copy.getHostProperties().getClockOffsetMeasuredAt());
	}

	@Test
	void testNewFromTellsLocalhostBeforeTheFirstDetection() {
		final WmiConfiguration wmi = WmiConfiguration.builder().hostname("localhost").build();
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder().hostname("host").configurations(Map.of(WmiConfiguration.class, wmi)).build()
			)
			.build();

		assertTrue(MCPConfigHelper.newFrom(telemetryManager, "Connector").getHostProperties().isLocalhost());

		wmi.setHostname("192.0.2.1");
		assertFalse(MCPConfigHelper.newFrom(telemetryManager, "Connector").getHostProperties().isLocalhost());
	}

	@Test
	void testNewFromStagesTheConnectorOnly() {
		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(Map.of("Connector", new Connector(), "lfTest", new Connector(), "Other", new Connector()));
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname("host")
			.connectors(Set.of())
			.build();
		hostConfiguration.getAdditionalConnectors().put("lfTest", AdditionalConnector.builder().uses("LogFiles").build());
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.connectorStore(connectorStore)
			.hostConfiguration(hostConfiguration)
			.build();

		final HostConfiguration copy = MCPConfigHelper.newFrom(telemetryManager, "Connector").getHostConfiguration();
		final StagedConnectorIdentifiers staged = new ConnectorStagingManager().stage(
			connectorStore,
			copy.getConnectors(),
			copy.getAdditionalConnectors()
		);

		assertEquals(Set.of("Connector"), staged.getForcedConnectorIds());
		assertEquals(Set.of(), staged.getAutoDetectionConnectorIds());
		// The host keeps its additional connectors
		assertEquals(Set.of("lfTest"), hostConfiguration.getAdditionalConnectors().keySet());
	}
}
