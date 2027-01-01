package org.metricshub.web.service;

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.collect.ProtocolHealthCheckStrategy;
import org.metricshub.engine.strategy.command.LocalCommandTransport;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.NumberMetric;
import org.metricshub.extension.http.HttpConfiguration;
import org.metricshub.extension.http.HttpExtension;
import org.metricshub.extension.localcommand.LocalCommandConfiguration;
import org.metricshub.extension.localcommand.LocalCommandExtension;
import org.metricshub.extension.ssh.SshClient;
import org.metricshub.extension.ssh.SshConfiguration;
import org.metricshub.extension.ssh.SshExtension;
import org.metricshub.web.AgentContextHolder;
import org.metricshub.web.mcp.MCPConfigHelper;
import org.metricshub.web.mcp.ProtocolCheckResponse;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

class ProtocolHealthCheckServiceTest {

	private static final String HOSTNAME = "example-host";

	private ProtocolHealthCheckService service;
	private HttpExtension httpExtension;
	private AgentContextHolder agentContextHolder;

	@BeforeEach
	void setUp() {
		httpExtension = mock(HttpExtension.class);
		doReturn("http").when(httpExtension).getIdentifier();
		doReturn(true).when(httpExtension).isSupportedConfigurationType(eq("http"));
		doReturn(false).when(httpExtension).isSupportedConfigurationType(eq("wmi"));
		doReturn(true).when(httpExtension).isValidConfiguration(any(HttpConfiguration.class));
		doReturn(Optional.of(Boolean.TRUE)).when(httpExtension).checkProtocol(any());

		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(httpExtension))
			.build();

		final AgentContext agentContext = mock(AgentContext.class);
		when(agentContext.getExtensionManager()).thenReturn(extensionManager);

		agentContextHolder = mock(AgentContextHolder.class);
		when(agentContextHolder.getAgentContext()).thenReturn(agentContext);

		service = new ProtocolHealthCheckService(agentContextHolder);
	}

	@Test
	void testCheckWithInlineConfigurationRequiresHostname() {
		final ProtocolCheckResponse response = service.checkWithInlineConfiguration(
			"  ",
			"http",
			Map.of("http", HttpConfiguration.builder().build())
		);

		assertEquals("Hostname must be provided.", response.getErrorMessage());
	}

	@Test
	void testCheckWithInlineConfigurationPrefersProtocolHostname() {
		final ProtocolCheckResponse response = service.checkWithInlineConfiguration(
			"resource-host",
			"http",
			Map.of("http", HttpConfiguration.builder().hostname(HOSTNAME).username("user").build())
		);

		assertTrue(response.isReachable());
		assertEquals(HOSTNAME, response.getHostname());
	}

	@Test
	void testCheckWithInlineConfigurationFallsBackToProtocolHostnameWhenResourceHostnameIsBlank() {
		final ProtocolCheckResponse response = service.checkWithInlineConfiguration(
			"  ",
			"http",
			Map.of("http", HttpConfiguration.builder().hostname(HOSTNAME).username("user").build())
		);

		assertTrue(response.isReachable());
		assertEquals(HOSTNAME, response.getHostname());
	}

	@Test
	void testCheckWithInlineConfigurationRejectsInvalidConfiguration() {
		final ProtocolCheckResponse response = service.checkWithInlineConfiguration(HOSTNAME, "http", Map.of());

		assertEquals(HOSTNAME, response.getHostname());
		assertEquals("Invalid protocol configuration", response.getErrorMessage());
	}

	@Test
	void testCheckWithInlineConfigurationRejectsUnavailableExtension() {
		final ProtocolCheckResponse response = service.checkWithInlineConfiguration(
			HOSTNAME,
			"wmi",
			Map.of("wmi", SshConfiguration.sshConfigurationBuilder().username("admin").build())
		);

		assertEquals(HOSTNAME, response.getHostname());
		assertEquals("wmi extension is not available", response.getErrorMessage());
	}

	@Test
	void testCheckWithInlineConfigurationRejectsInvalidTypedConfiguration() {
		doReturn(false).when(httpExtension).isValidConfiguration(any(HttpConfiguration.class));

		final ProtocolCheckResponse response = service.checkWithInlineConfiguration(
			HOSTNAME,
			"http",
			Map.of("http", HttpConfiguration.builder().hostname(HOSTNAME).build())
		);

		assertEquals(HOSTNAME, response.getHostname());
		assertEquals("Invalid protocol configuration", response.getErrorMessage());
	}

	@Test
	void testCheckWithInlineConfigurationReturnsReachableResult() {
		final ProtocolCheckResponse response = service.checkWithInlineConfiguration(
			HOSTNAME,
			"http",
			Map.of(
				"http",
				HttpConfiguration.builder().hostname(HOSTNAME).username("user").password("pass".toCharArray()).build()
			)
		);

		assertNotNull(response);
		assertTrue(response.isReachable());
		assertEquals(HOSTNAME, response.getHostname());
		assertTrue(response.getResponseTime() >= 0);
		assertNull(response.getAuthentication());
	}

	@Test
	void testCheckWithInlineConfigurationReportsRefusedCredentials() {
		doReturn(Optional.of(Boolean.TRUE)).when(httpExtension).checkConnectivity(any());
		doReturn(Optional.of(Boolean.FALSE)).when(httpExtension).checkProtocol(any());

		final ProtocolCheckResponse response = checkInlineHttp();

		assertTrue(response.isReachable());
		assertEquals(Boolean.FALSE, response.getAuthentication());
		assertNull(response.getErrorMessage());
	}

	@Test
	void testCheckWithInlineConfigurationReportsNoAuthenticationVerdict() {
		doReturn(Optional.of(Boolean.TRUE)).when(httpExtension).checkConnectivity(any());
		doReturn(Optional.empty()).when(httpExtension).checkProtocol(any());

		final ProtocolCheckResponse response = checkInlineHttp();

		assertTrue(response.isReachable());
		assertNull(response.getAuthentication());
	}

	@Test
	void testCheckWithInlineConfigurationSendsNoCredentialsWhenTheServiceIsDown() {
		doReturn(Optional.of(Boolean.FALSE)).when(httpExtension).checkConnectivity(any());

		final ProtocolCheckResponse response = checkInlineHttp();

		assertFalse(response.isReachable());
		assertNull(response.getAuthentication());
		verify(httpExtension, never()).checkProtocol(any());
	}

	@Test
	void testCheckFromAgentContextPrefersTheConfigurationWhoseCredentialsAreAccepted() {
		final ProtocolCheckResponse response = checkTwoHttpConfigurations(Boolean.TRUE);

		assertTrue(response.isReachable());
		assertEquals(Boolean.TRUE, response.getAuthentication());
	}

	@Test
	void testCheckFromAgentContextReportsRefusedCredentialsWhenNoConfigurationIsAccepted() {
		final ProtocolCheckResponse response = checkTwoHttpConfigurations(Boolean.FALSE);

		assertTrue(response.isReachable());
		assertEquals(Boolean.FALSE, response.getAuthentication());
	}

	/**
	 * Checks two HTTP configurations of the host, in order: the first one's credentials are refused,
	 * the second one's get the given verdict.
	 */
	private ProtocolCheckResponse checkTwoHttpConfigurations(final Boolean secondVerdict) {
		final HttpConfiguration refused = HttpConfiguration.builder().username("refused").build();
		final HttpConfiguration second = HttpConfiguration.builder().username("second").build();
		doReturn(Optional.of(Boolean.TRUE)).when(httpExtension).checkConnectivity(any());
		doReturn(Optional.of(Boolean.FALSE)).when(httpExtension).checkProtocol(argThat(tm -> usesUsername(tm, "refused")));
		doReturn(Optional.of(secondVerdict)).when(httpExtension).checkProtocol(argThat(tm -> usesUsername(tm, "second")));

		try (MockedStatic<MCPConfigHelper> helper = mockStatic(MCPConfigHelper.class, CALLS_REAL_METHODS)) {
			helper.when(() -> MCPConfigHelper.resolveAllHostConfigurationCopiesFromContext(HOSTNAME, agentContextHolder))
				.thenReturn(new LinkedHashSet<>(List.<IConfiguration>of(refused, second)));
			return service.checkFromAgentContext(HOSTNAME, "http", 5L, httpExtension);
		}
	}

	private static boolean usesUsername(final TelemetryManager telemetryManager, final String username) {
		return telemetryManager != null &&
			telemetryManager.getHostConfiguration()
				.getConfigurations()
				.values()
				.stream()
				.anyMatch(
					configuration -> configuration instanceof HttpConfiguration http && username.equals(http.getUsername())
				);
	}

	private ProtocolCheckResponse checkInlineHttp() {
		return service.checkWithInlineConfiguration(
			HOSTNAME,
			"http",
			Map.of(
				"http",
				HttpConfiguration.builder().hostname(HOSTNAME).username("user").password("pass".toCharArray()).build()
			)
		);
	}

	@Test
	void testCheckWithInlineConfigurationReturnsUnreachableWhenExtensionReportsFalse() {
		doReturn(Optional.of(Boolean.FALSE)).when(httpExtension).checkProtocol(any());

		final ProtocolCheckResponse response = service.checkWithInlineConfiguration(
			HOSTNAME,
			"http",
			Map.of(
				"http",
				HttpConfiguration.builder().hostname(HOSTNAME).username("user").password("pass".toCharArray()).build()
			)
		);

		assertFalse(response.isReachable());
		assertEquals(HOSTNAME, response.getHostname());
		assertNull(response.getErrorMessage());
	}

	@Test
	void testCheckFromAgentContextReturnsUnreachableWhenNoConfigurations() {
		final ProtocolCheckResponse response = service.checkFromAgentContext(HOSTNAME, "http", 5L, httpExtension);

		assertEquals(HOSTNAME, response.getHostname());
		assertFalse(response.isReachable());
	}

	@ParameterizedTest
	@ValueSource(strings = { "ssh", "localcommand" })
	void testCheckFromAgentContextRejectsSiblingProtocolConfiguration(final String protocol) throws Exception {
		final IConfiguration configuration = "ssh".equals(protocol)
			? LocalCommandConfiguration.builder().build()
			: SshConfiguration.sshConfigurationBuilder().build();
		final IProtocolExtension extension = configureLocalCommandChecks(
			protocol,
			Map.of(configuration.getClass(), configuration)
		);

		final ProtocolCheckResponse response = service.checkFromAgentContext("localhost", protocol, 5L, extension);

		assertFalse(response.isReachable());
		assertEquals(protocol + " is not configured for this host.", response.getErrorMessage());
		verify(extension, never()).checkProtocol(any());
		verify(extension, never()).buildConfiguration(anyString(), any(), any());
	}

	@ParameterizedTest
	@ValueSource(strings = { "ssh", "localcommand" })
	void testCheckWithInlineConfigurationRejectsSiblingProtocolConfiguration(final String protocol) {
		final String siblingProtocol = "ssh".equals(protocol) ? "localcommand" : "ssh";
		final IConfiguration configuration = "ssh".equals(protocol)
			? LocalCommandConfiguration.builder().build()
			: SshConfiguration.sshConfigurationBuilder().build();
		final IProtocolExtension extension = configureLocalCommandChecks(protocol, Map.of());

		final ProtocolCheckResponse response = service.checkWithInlineConfiguration(
			"localhost",
			protocol,
			Map.of(siblingProtocol, configuration)
		);

		assertEquals("Invalid protocol configuration", response.getErrorMessage());
		assertFalse(response.isReachable());
		verify(extension, never()).checkProtocol(any());
	}

	@ParameterizedTest
	@ValueSource(strings = { "SSH", "localcommand" })
	void testLocalChecksUseTheRequestedConfigurationAndKeepLocalExecution(final String protocol) throws Exception {
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations = Map.of(
			SshConfiguration.class,
			SshConfiguration.sshConfigurationBuilder().build(),
			LocalCommandConfiguration.class,
			LocalCommandConfiguration.builder().timeout(5L).build()
		);
		try (
			MockedConstruction<LocalCommandTransport> construction = mockConstruction(
				LocalCommandTransport.class,
				(transport, _) -> when(transport.run(anyString(), anyLong(), any())).thenReturn("test")
			)
		) {
			final IProtocolExtension extension = configureLocalCommandChecks(protocol, configurations);

			assertTrue(service.checkFromAgentContext("localhost", protocol, 5L, extension).isReachable());
			verify(extension).checkProtocol(
				argThat(
					telemetryManager -> telemetryManager.getHostConfiguration()
						.getConfigurations()
						.values()
						.stream()
						.allMatch(configuration -> configuration.isCorrespondingProtocol(protocol))
				)
			);

			verify(construction.constructed().getFirst()).run(eq("echo test"), anyLong(), any());
		}
		try (
			MockedConstruction<LocalCommandTransport> construction = mockConstruction(LocalCommandTransport.class);
			MockedConstruction<SshClient> ssh = mockConstruction(SshClient.class)
		) {
			// No output
			assertFalse(
				service.checkFromAgentContext("localhost", protocol, 5L, configureLocalCommandChecks(protocol, configurations))
					.isReachable()
			);
			assertEquals(1, construction.constructed().size());
			assertTrue(ssh.constructed().isEmpty());
		}
	}

	@Test
	void testLocalCommandCollectionReportsObservedWithLocalCommandLabel() throws Exception {
		try (
			MockedConstruction<LocalCommandTransport> construction = mockConstruction(
				LocalCommandTransport.class,
				(transport, _) -> when(transport.run(anyString(), anyLong(), any())).thenReturn("test")
			)
		) {
			final Monitor monitor = Monitor.builder().type("host").isEndpoint(true).build();
			final TelemetryManager telemetryManager = TelemetryManager.builder()
				.hostConfiguration(
					HostConfiguration.builder()
						.hostname("localhost")
						.configurations(
							Map.of(LocalCommandConfiguration.class, LocalCommandConfiguration.builder().timeout(5L).build())
						)
						.build()
				)
				.hostProperties(HostProperties.builder().isLocalhost(true).mustCheckSshStatus(true).build())
				.monitors(new HashMap<>(Map.of("host", new HashMap<>(Map.of("localhost", monitor)))))
				.strategyTime(1L)
				.build();
			final ExtensionManager extensionManager = ExtensionManager.builder()
				.withProtocolExtensions(List.of(new LocalCommandExtension()))
				.build();

			new ProtocolHealthCheckStrategy(telemetryManager, 1L, mock(ClientsExecutor.class), extensionManager).run();

			assertEquals(
				1.0,
				monitor.getMetric("metricshub.host.up{protocol=\"localcommand\", check=\"connectivity\"}", NumberMetric.class)
					.getValue()
			);
			assertEquals(1.0, monitor.getMetric("metricshub.host.observed", NumberMetric.class).getValue());
			assertNull(monitor.getMetric("metricshub.host.up{protocol=\"ssh\", check=\"connectivity\"}", NumberMetric.class));
			verify(construction.constructed().getFirst()).run("echo test", 5L, "echo test");
		}
	}

	@Test
	void testSshHostWithLocalCommandsOnlyReportsLocalCommandLabel() throws Exception {
		// EMCuemcli: an SSH configuration, but the detected connector runs its commands on the collector
		try (
			MockedConstruction<LocalCommandTransport> construction = mockConstruction(
				LocalCommandTransport.class,
				(transport, _) -> when(transport.run(anyString(), anyLong(), any())).thenReturn("test")
			)
		) {
			final Monitor monitor = Monitor.builder().type("host").isEndpoint(true).build();
			final TelemetryManager telemetryManager = TelemetryManager.builder()
				.hostConfiguration(
					HostConfiguration.builder()
						.hostname("vnxe")
						.configurations(
							Map.of(
								SshConfiguration.class,
								SshConfiguration.sshConfigurationBuilder()
									.username("admin")
									.password("secret".toCharArray())
									.timeout(5L)
									.build()
							)
						)
						.build()
				)
				.hostProperties(HostProperties.builder().mustCheckSshStatus(true).commandExecutesLocally(true).build())
				.monitors(new HashMap<>(Map.of("host", new HashMap<>(Map.of("vnxe", monitor)))))
				.strategyTime(1L)
				.build();
			final ExtensionManager extensionManager = ExtensionManager.builder()
				.withProtocolExtensions(List.of(new SshExtension()))
				.build();

			new ProtocolHealthCheckStrategy(telemetryManager, 1L, mock(ClientsExecutor.class), extensionManager).run();

			// The local shell test, not the SSH server of the host
			assertEquals(
				1.0,
				monitor.getMetric("metricshub.host.up{protocol=\"localcommand\", check=\"connectivity\"}", NumberMetric.class)
					.getValue()
			);
			assertNull(monitor.getMetric("metricshub.host.up{protocol=\"ssh\", check=\"connectivity\"}", NumberMetric.class));
			assertNull(
				monitor.getMetric("metricshub.host.up{protocol=\"ssh\", check=\"authentication\"}", NumberMetric.class)
			);
			verify(construction.constructed().getFirst()).run("echo test", 5L, "echo test");
		}
	}

	private IProtocolExtension configureLocalCommandChecks(
		final String protocol,
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations
	) {
		final IProtocolExtension extension = spy(
			"ssh".equalsIgnoreCase(protocol) ? new SshExtension() : new LocalCommandExtension()
		);
		when(agentContextHolder.getAgentContext().getExtensionManager()).thenReturn(
			ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build()
		);
		when(agentContextHolder.getAgentContext().getTelemetryManagers()).thenReturn(
			Map.of(
				"resourceGroup",
				Map.of(
					"localhost",
					TelemetryManager.builder()
						.hostConfiguration(HostConfiguration.builder().hostname("localhost").configurations(configurations).build())
						.build()
				)
			)
		);
		return extension;
	}

	@Test
	void testDetectHostTypes() throws InvalidConfigurationException {
		final ArgumentCaptor<TelemetryManager> captor = ArgumentCaptor.forClass(TelemetryManager.class);
		doReturn(Set.of(DeviceKind.OOB)).when(httpExtension).detectHostTypes(captor.capture());

		final HttpConfiguration configuration = HttpConfiguration.builder().username("user").build();
		final Set<DeviceKind> result = service.detectHostTypes(" " + HOSTNAME + " ", Map.of("http", configuration));

		assertEquals(Set.of(DeviceKind.OOB), result);
		final TelemetryManager telemetryManager = captor.getValue();
		assertEquals(HOSTNAME, telemetryManager.getHostname());
		assertFalse(telemetryManager.getHostProperties().isLocalhost());
		// The resource hostname back-fills the protocol, which keeps its own timeout
		assertEquals(HOSTNAME, configuration.getHostname());
		assertEquals(120L, configuration.getTimeout());
		// Nothing is stored
		assertNull(telemetryManager.getHostConfiguration().getDetectedHostTypes());
	}

	@Test
	void testDetectHostTypesWithInvalidConfiguration() {
		// No credentials: the agent would not monitor this resource, and the probe would fail without telling why
		final InvalidConfigurationException exception = assertThrows(
			InvalidConfigurationException.class,
			() -> service.detectHostTypes(
				HOSTNAME,
				Map.of("http", HttpConfiguration.builder().build(), "ssh", SshConfiguration.sshConfigurationBuilder().build())
			)
		);
		assertTrue(exception.getMessage().contains("No username configured for protocol SSH"));
		verify(httpExtension, never()).detectHostTypes(any());
	}
}
