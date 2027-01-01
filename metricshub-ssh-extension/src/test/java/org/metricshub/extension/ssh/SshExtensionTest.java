package org.metricshub.extension.ssh;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.KnownMonitorType.HOST;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.exception.NoCredentialProvidedException;
import org.metricshub.engine.common.helpers.LocalOsHandler;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.strategy.command.CommandSettings;
import org.metricshub.engine.strategy.command.LocalCommandTransport;
import org.metricshub.engine.strategy.detection.HostTypeDetector;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.mockito.MockedConstruction;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SshExtensionTest {

	private static final String SUCCESS_RESPONSE = "success";
	private static final String HOSTNAME = "hostname";
	public static final String LOCALHOST = "localhost";
	public static final String MY_CONNECTOR_1_NAME = "myConnector1";
	public static final String TEST_COMMAND_LINE = "echo test";

	private SshExtension sshExtension;

	static Map<String, Map<String, Monitor>> monitors;

	@Test
	void testIsValidConfiguration() {
		assertTrue(sshExtension.isValidConfiguration(OsCommandConfiguration.builder().build()));
		assertTrue(sshExtension.isValidConfiguration(SshConfiguration.builder().build()));
		assertFalse(sshExtension.isValidConfiguration(new IConfiguration() {
			@Override
			public void validateConfiguration(String resourceKey) throws InvalidConfigurationException {}

			@Override
			public String getHostname() {
				return null;
			}

			@Override
			public void setHostname(String hostname) {}

			@Override
			public IConfiguration copy() {
				return null;
			}

			@Override
			public void setTimeout(Long timeout) {}

			@Override
			public String getProperty(String property) {
				return null;
			}

			@Override
			public boolean isCorrespondingProtocol(String protocol) {
				return false;
			}
		}));
	}

	@Test
	void testGetSupportedSources() {
		assertFalse(sshExtension.getSupportedSources().isEmpty());
		assertTrue(sshExtension.getSupportedSources().contains(CommandLineSource.class));
	}

	@Test
	void testGetSupportedCriteria() {
		assertFalse(sshExtension.getSupportedCriteria().isEmpty());
		assertTrue(sshExtension.getSupportedCriteria().contains(CommandLineCriterion.class));
	}

	@Test
	void testGetConfigurationToSourceMapping() {
		final var mapping = sshExtension.getConfigurationToSourceMapping();
		assertFalse(mapping.isEmpty());
		assertTrue(mapping.get(SshConfiguration.class).contains(CommandLineSource.class));
		assertTrue(mapping.get(OsCommandConfiguration.class).contains(CommandLineSource.class));
		// listFiles and readFile run over SFTP; localhost is served by the engine
		assertTrue(mapping.get(SshConfiguration.class).containsAll(Set.of(ListFilesSource.class, ReadFileSource.class)));
		assertFalse(mapping.get(OsCommandConfiguration.class).contains(ListFilesSource.class));
	}

	@Test
	void testIsSupportedConfigurationType() {
		assertTrue(sshExtension.isSupportedConfigurationType("ssh"));
		assertTrue(sshExtension.isSupportedConfigurationType("oscommand"));
		assertFalse(sshExtension.isSupportedConfigurationType("http"));
	}

	@Test
	void testBuildConfiguration() throws InvalidConfigurationException {
		final ObjectNode osCommandconfiguration = JsonNodeFactory.instance.objectNode();
		osCommandconfiguration.set("useSudoCommands", JsonNodeFactory.instance.arrayNode().add("sudo"));
		osCommandconfiguration.set("useSudo", BooleanNode.TRUE);
		osCommandconfiguration.set("sudoCommand", new TextNode("sudo"));
		osCommandconfiguration.set("timeout", new TextNode("120"));

		assertEquals(
			OsCommandConfiguration.builder()
				.sudoCommand("sudo")
				.useSudo(true)
				.useSudoCommands(Set.of("sudo"))
				.timeout(120L)
				.build(),
			sshExtension.buildConfiguration("oscommand", osCommandconfiguration, value -> value)
		);
		assertEquals(
			OsCommandConfiguration.builder()
				.sudoCommand("sudo")
				.useSudo(true)
				.useSudoCommands(Set.of("sudo"))
				.timeout(120L)
				.build(),
			sshExtension.buildConfiguration("oscommand", osCommandconfiguration, null)
		);

		final ObjectNode sshConfiguration = JsonNodeFactory.instance.objectNode();
		sshConfiguration.set("username", new TextNode("username"));
		sshConfiguration.set("password", new TextNode("password"));
		sshConfiguration.set("timeout", new TextNode("120"));
		sshConfiguration.set("port", new IntNode(2222));
		sshConfiguration.set("privateKey", new TextNode("privateKey"));
		sshConfiguration.set("useSudoCommands", JsonNodeFactory.instance.arrayNode().add("sudo"));
		sshConfiguration.set("useSudo", BooleanNode.TRUE);
		sshConfiguration.set("sudoCommand", new TextNode("sudo"));
		sshConfiguration.set("timeout", new TextNode("120"));

		assertEquals(
			SshConfiguration.sshConfigurationBuilder()
				.username("username")
				.password("password".toCharArray())
				.timeout(120L)
				.port(2222)
				.privateKey("privateKey")
				.useSudoCommands(Set.of("sudo"))
				.useSudo(true)
				.sudoCommand("sudo")
				.timeout(120L)
				.build(),
			sshExtension.buildConfiguration("ssh", sshConfiguration, value -> value)
		);
		assertEquals(
			SshConfiguration.sshConfigurationBuilder()
				.username("username")
				.password("password".toCharArray())
				.timeout(120L)
				.port(2222)
				.privateKey("privateKey")
				.useSudoCommands(Set.of("sudo"))
				.useSudo(true)
				.sudoCommand("sudo")
				.timeout(120L)
				.build(),
			sshExtension.buildConfiguration("ssh", sshConfiguration, null)
		);
	}

	@Test
	void testBuildConfigurationKO() {
		{
			final ObjectNode sshConfiguration = JsonNodeFactory.instance.objectNode();
			sshConfiguration.set("timeout", new TextNode("NaN"));
			assertThrows(
				InvalidConfigurationException.class,
				() -> sshExtension.buildConfiguration("ssh", sshConfiguration, null)
			);
		}
		{
			final ObjectNode osCommandconfiguration = JsonNodeFactory.instance.objectNode();
			osCommandconfiguration.set("timeout", new TextNode("NaN"));
			assertThrows(
				InvalidConfigurationException.class,
				() -> sshExtension.buildConfiguration("oscommand", osCommandconfiguration, null)
			);
		}
		{
			final ObjectNode sshConfiguration = JsonNodeFactory.instance.objectNode();
			sshConfiguration.set("username", new TextNode("username"));
			sshConfiguration.set("password", new TextNode("password"));
			sshConfiguration.set("timeout", new TextNode("120"));
			sshConfiguration.set("privateKey", new TextNode("privateKey"));
			sshConfiguration.set("useSudoCommands", JsonNodeFactory.instance.arrayNode().add("sudo"));
			sshConfiguration.set("useSudo", BooleanNode.TRUE);
			sshConfiguration.set("sudoCommand", new TextNode("sudo"));
			sshConfiguration.set("timeout", new TextNode("120"));
			assertThrows(
				InvalidConfigurationException.class,
				() -> sshExtension.buildConfiguration("snmp", sshConfiguration, null)
			);
		}
	}

	@BeforeEach
	void init() {
		sshExtension = new SshExtension(new SshService());
	}

	void setup() {
		Monitor hostMonitor = Monitor.builder().type(HOST.getKey()).isEndpoint(true).build();
		monitors = new HashMap<>(Map.of(HOST.getKey(), Map.of(HOSTNAME, hostMonitor)));
	}

	/**
	 * Creates and returns a TelemetryManager instance with an SSH configuration.
	 *
	 * @return A TelemetryManager instance configured with an SSH configuration.
	 */
	private TelemetryManager createTelemetryManagerWithSshConfig() {
		// Create monitors
		setup();
		// Create a telemetry manager
		return TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(HOSTNAME)
					.hostname(HOSTNAME)
					.configurations(
						Map.of(
							SshConfiguration.class,
							SshConfiguration.sshConfigurationBuilder()
								.username("username")
								.password("password".toCharArray())
								.timeout(60L)
								.build()
						)
					)
					.build()
			)
			.build();
	}

	/**
	 * Creates and returns a TelemetryManager instance without any configuration.
	 *
	 * @return A TelemetryManager instance.
	 */
	private TelemetryManager createTelemetryManagerWithoutConfig() {
		// Create monitors
		setup();
		// Create a telemetry manager
		return TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(HostConfiguration.builder().hostId(HOSTNAME).hostname(HOSTNAME).build())
			.build();
	}

	/**
	 * Replaces the local commands: each one gives the current output, or throws the current exception.
	 */
	private static MockedConstruction<LocalCommandTransport> localCommands(final AtomicReference<Object> outcome) {
		return mockConstruction(
			LocalCommandTransport.class,
			(transport, _) -> when(transport.run(anyString(), anyLong(), any())).thenAnswer(_ -> {
				if (outcome.get() instanceof Exception exception) {
					throw exception;
				}
				return outcome.get();
			})
		);
	}

	@Test
	void testCheckSshHealthLocally() throws Exception {
		final AtomicReference<Object> local = new AtomicReference<>();
		try (MockedConstruction<LocalCommandTransport> _ = localCommands(local)) {
			final SshService sshService = mock(SshService.class);
			final SshExtension sshExtension = new SshExtension(sshService);

			// Create a telemetry manager using an SSH HostConfiguration.
			final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();

			// Setting SSH host properties
			telemetryManager.getHostProperties().setMustCheckSshStatus(true);
			telemetryManager.getHostProperties().setOsCommandExecutesLocally(true);

			local.set(SUCCESS_RESPONSE);

			// Start the SSH Health Check strategy
			Optional<Boolean> result = sshExtension.checkProtocol(telemetryManager);

			// Assert the result
			assertTrue(result.get());

			local.set(null);

			// Start the SSH Health Check strategy
			result = sshExtension.checkProtocol(telemetryManager);

			// Assert the result
			assertFalse(result.get());
		}
	}

	@Test
	void testInterruptedSshHealthCheckKeepsTheInterrupt() throws Exception {
		final AtomicReference<Object> local = new AtomicReference<>();
		try (MockedConstruction<LocalCommandTransport> _ = localCommands(local)) {
			final SshService sshService = mock(SshService.class);
			final SshExtension sshExtension = new SshExtension(sshService);
			final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();
			telemetryManager.getHostProperties().setMustCheckSshStatus(true);
			telemetryManager.getHostProperties().setOsCommandExecutesLocally(true);

			// The job deadline expires during the local test: throwing the InterruptedException cleared the interrupt
			local.set(new InterruptedException());

			try {
				sshExtension.checkProtocol(telemetryManager);

				// Kept, so that the engine checks no other protocol and reports nothing
				assertTrue(Thread.currentThread().isInterrupted());
			} finally {
				Thread.interrupted();
			}
		}
	}

	@Test
	void testGetHostTime() throws Exception {
		final SshService sshService = mock(SshService.class);
		final SshExtension sshExtension = new SshExtension(sshService);
		final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();

		doReturn("1765497600\n").when(sshService)
			.runSshCommand(
				eq(SshExtension.UNIX_TIME_COMMAND),
				anyString(),
				any(SshConfiguration.class),
				anyLong(),
				any(),
				any(),
				any()
			);
		assertEquals(Optional.of(1765497600L), sshExtension.getHostTime(telemetryManager));

		// A Windows host runs PowerShell
		telemetryManager.getHostConfiguration().setHostType(DeviceKind.WINDOWS);
		doReturn("1765497601\r\n").when(sshService)
			.runSshCommand(
				eq(SshExtension.WINDOWS_TIME_COMMAND),
				anyString(),
				any(SshConfiguration.class),
				anyLong(),
				any(),
				any(),
				any()
			);
		assertEquals(Optional.of(1765497601L), sshExtension.getHostTime(telemetryManager));

		// Commands executed locally only: the host is not contacted over SSH
		telemetryManager.getHostProperties().setOsCommandExecutesLocally(true);
		assertEquals(Optional.empty(), sshExtension.getHostTime(telemetryManager));
		telemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);
		assertEquals(Optional.of(1765497601L), sshExtension.getHostTime(telemetryManager));

		// Not a time, or localhost: none
		doReturn("'powershell' is not recognized").when(sshService)
			.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());
		assertEquals(Optional.empty(), sshExtension.getHostTime(telemetryManager));
		telemetryManager.getHostProperties().setLocalhost(true);
		assertEquals(Optional.empty(), sshExtension.getHostTime(telemetryManager));
	}

	@Test
	void testCheckSshUpHealthRemotely() throws Exception {
		final SshService sshService = mock(SshService.class);
		final SshExtension sshExtension = new SshExtension(sshService);

		// Create a telemetry manager using an SSH HostConfiguration.
		final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();

		// Setting SSH host properties
		telemetryManager.getHostProperties().setMustCheckSshStatus(true);
		telemetryManager.getHostProperties().setOsCommandExecutesLocally(false);
		telemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);

		doReturn(SUCCESS_RESPONSE).when(sshService)
			.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());

		// Start the SSH Health Check strategy
		Optional<Boolean> result = sshExtension.checkProtocol(telemetryManager);

		// Assert the result
		assertTrue(result.get());

		doReturn((String) null).when(sshService)
			.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());

		// Start the SSH Health Check strategy
		result = sshExtension.checkProtocol(telemetryManager);

		// No result is not a refusal of the credentials: no verdict
		assertEquals(Optional.empty(), result);
	}

	@Test
	void testCheckSshConnectivity() throws Exception {
		final SshService sshService = mock(SshService.class);
		final SshExtension sshExtension = new SshExtension(sshService);

		// No SSH configuration: local commands keep their single series
		assertEquals(Optional.empty(), sshExtension.checkConnectivity(createTelemetryManagerWithoutConfig()));

		final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();
		telemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);

		// The SSH status does not have to be checked
		telemetryManager.getHostProperties().setMustCheckSshStatus(false);
		assertEquals(Optional.empty(), sshExtension.checkConnectivity(telemetryManager));

		// Commands run locally only
		telemetryManager.getHostProperties().setMustCheckSshStatus(true);
		telemetryManager.getHostProperties().setOsCommandExecutesRemotely(false);
		telemetryManager.getHostProperties().setOsCommandExecutesLocally(true);
		assertEquals(Optional.empty(), sshExtension.checkConnectivity(telemetryManager));

		verify(sshService, never()).checkSshConnection(anyString(), any(SshConfiguration.class), anyLong());

		// Commands run remotely: the probe connects with the configured timeout
		telemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);
		assertEquals(Optional.of(true), sshExtension.checkConnectivity(telemetryManager));
		verify(sshService).checkSshConnection(eq(HOSTNAME), any(SshConfiguration.class), eq(60L));

		doThrow(new ClientException("Connection refused")).when(sshService)
			.checkSshConnection(anyString(), any(SshConfiguration.class), anyLong());
		assertEquals(Optional.of(false), sshExtension.checkConnectivity(telemetryManager));
	}

	@Test
	void testCheckSshUpHealthBothLocallyAndRemotely() throws Exception {
		final AtomicReference<Object> local = new AtomicReference<>();
		try (MockedConstruction<LocalCommandTransport> _ = localCommands(local)) {
			final SshService sshService = mock(SshService.class);
			final SshExtension sshExtension = new SshExtension(sshService);

			// Create a telemetry manager using an SSH HostConfiguration.
			final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();

			// Setting SSH host properties
			telemetryManager.getHostProperties().setMustCheckSshStatus(true);
			telemetryManager.getHostProperties().setOsCommandExecutesLocally(true);
			telemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);

			// Both local and remote commands working fine
			doReturn(SUCCESS_RESPONSE).when(sshService)
				.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());
			local.set(SUCCESS_RESPONSE);

			// Start the SSH Health Check strategy
			Optional<Boolean> result = sshExtension.checkProtocol(telemetryManager);

			// Assert the result
			assertTrue(result.get());

			// Local commands not working: only the remote authentication is reported
			doReturn(SUCCESS_RESPONSE).when(sshService)
				.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());
			local.set(null);

			// Start the SSH Health Check strategy
			result = sshExtension.checkProtocol(telemetryManager);

			// Assert the result
			assertTrue(result.get());

			// The credentials are refused
			doThrow(new SshAuthenticationException("refused")).when(sshService)
				.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());
			local.set(SUCCESS_RESPONSE);

			// Start the SSH Health Check strategy
			result = sshExtension.checkProtocol(telemetryManager);

			// Assert the result
			assertFalse(result.get());

			// Both local and remote commands not working, but not throwing exceptions: no verdict
			doReturn((String) null).when(sshService)
				.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());
			local.set(null);

			result = sshExtension.checkProtocol(telemetryManager);

			// Assert the result
			assertEquals(Optional.empty(), result);
		}
	}

	@Test
	void testCheckSshHealthHonorsConfiguredTimeout() throws Exception {
		final AtomicReference<Object> local = new AtomicReference<>();
		try (MockedConstruction<LocalCommandTransport> commands = localCommands(local)) {
			final SshService sshService = mock(SshService.class);
			final SshExtension sshExtension = new SshExtension(sshService);

			// The SSH configuration sets a 60s timeout
			final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();
			telemetryManager.getHostProperties().setMustCheckSshStatus(true);
			telemetryManager.getHostProperties().setOsCommandExecutesLocally(true);
			telemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);

			doReturn(SUCCESS_RESPONSE).when(sshService)
				.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());
			local.set(SUCCESS_RESPONSE);

			assertTrue(sshExtension.checkProtocol(telemetryManager).get());

			// Both test commands get the configured timeout, not the default one
			verify(commands.constructed().getFirst()).run(SshExtension.SSH_TEST_COMMAND, 60L, SshExtension.SSH_TEST_COMMAND);
			verify(sshService).runSshCommand(
				eq(SshExtension.SSH_TEST_COMMAND),
				anyString(),
				any(SshConfiguration.class),
				eq(60L),
				any(),
				any(),
				any()
			);
		}
	}

	@Test
	void testCheckSshNoHealthWhenMustCheckFalse() {
		// Create a telemetry manager using an SSH HostConfiguration.
		final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();

		// Setting SSH host properties
		telemetryManager.getHostProperties().setMustCheckSshStatus(false);
		telemetryManager.getHostProperties().setOsCommandExecutesLocally(true);
		telemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);

		// Start the SSH Health Check strategy
		Optional<Boolean> result = sshExtension.checkProtocol(telemetryManager);

		// Assert the result
		assertEquals(Optional.empty(), result);
	}

	@Test
	void testCheckOsCommandHealthLocally() throws Exception {
		final AtomicReference<Object> local = new AtomicReference<>();
		try (MockedConstruction<LocalCommandTransport> commands = localCommands(local)) {
			final SshService sshService = mock(SshService.class);
			final SshExtension sshExtension = new SshExtension(sshService);

			// Create a telemetry manager holding an OS Command configuration only, no SSH.
			setup();
			final TelemetryManager telemetryManager = TelemetryManager.builder()
				.monitors(monitors)
				.hostConfiguration(
					HostConfiguration.builder()
						.hostId(LOCALHOST)
						.hostname(LOCALHOST)
						.configurations(Map.of(OsCommandConfiguration.class, OsCommandConfiguration.builder().timeout(5L).build()))
						.build()
				)
				.build();
			telemetryManager.getHostProperties().setLocalhost(true);

			// The check is reported as OS Command, never as SSH
			assertEquals(SshExtension.OS_COMMAND_IDENTIFIER, sshExtension.getIdentifier(telemetryManager));

			local.set(SUCCESS_RESPONSE);

			assertTrue(sshExtension.checkProtocol(telemetryManager).get());

			// The configured timeout is granted to the test command, not the default one
			verify(commands.constructed().getFirst()).run(SshExtension.SSH_TEST_COMMAND, 5L, SshExtension.SSH_TEST_COMMAND);

			local.set(null);

			assertFalse(sshExtension.checkProtocol(telemetryManager).get());

			// OS Command alone never reaches a remote host: nothing to check.
			telemetryManager.getHostProperties().setLocalhost(false);

			assertEquals(Optional.empty(), sshExtension.checkProtocol(telemetryManager));
		}
	}

	@Test
	void testGetIdentifierFollowsTheCheckedProtocol() {
		// An SSH configuration means checkProtocol runs the SSH check
		final TelemetryManager sshTelemetryManager = createTelemetryManagerWithSshConfig();
		assertEquals(SshExtension.SSH_IDENTIFIER, sshExtension.getIdentifier(sshTelemetryManager));

		// A connector running its commands over SSH
		sshTelemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);
		assertEquals(SshExtension.SSH_IDENTIFIER, sshExtension.getIdentifier(sshTelemetryManager));

		// Commands both local and remote: checkProtocol reports the SSH test
		sshTelemetryManager.getHostProperties().setOsCommandExecutesLocally(true);
		assertEquals(SshExtension.SSH_IDENTIFIER, sshExtension.getIdentifier(sshTelemetryManager));

		// Commands only local (EMCuemcli, or a local resource): checkProtocol runs the local shell test, the host is not
		// contacted over SSH
		sshTelemetryManager.getHostProperties().setOsCommandExecutesRemotely(false);
		assertEquals(SshExtension.OS_COMMAND_IDENTIFIER, sshExtension.getIdentifier(sshTelemetryManager));

		// Without it, checkProtocol runs the local OS command check
		setup();
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(LOCALHOST)
					.hostname(LOCALHOST)
					.configurations(Map.of(OsCommandConfiguration.class, OsCommandConfiguration.builder().build()))
					.build()
			)
			.build();

		assertEquals(SshExtension.OS_COMMAND_IDENTIFIER, sshExtension.getIdentifier(telemetryManager));
	}

	@Test
	void testCheckSshNoHealthWhenNoConfiguration() {
		// Create a telemetry manager without configuration.
		final TelemetryManager telemetryManager = createTelemetryManagerWithoutConfig();

		// Setting SSH host properties
		telemetryManager.getHostProperties().setMustCheckSshStatus(false);
		telemetryManager.getHostProperties().setOsCommandExecutesLocally(true);
		telemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);

		// Start the SSH Health Check strategy
		Optional<Boolean> result = sshExtension.checkProtocol(telemetryManager);

		// Assert the result
		assertEquals(Optional.empty(), result);
	}

	private static TelemetryManager telemetryManager(final boolean localhost, final IConfiguration... configurations) {
		return TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId(HOSTNAME)
					.hostname(HOSTNAME)
					.hostType(DeviceKind.LINUX)
					.configurations(
						Arrays.stream(configurations).collect(Collectors.toMap(IConfiguration::getClass, Function.identity()))
					)
					.build()
			)
			.hostProperties(HostProperties.builder().isLocalhost(localhost).build())
			.build();
	}

	@Test
	void testOpenCommandTransport() throws Exception {
		final SshConfiguration ssh = SshConfiguration.sshConfigurationBuilder().username("user").build();
		final SshConfiguration noUser = SshConfiguration.sshConfigurationBuilder().username(" ").build();
		assertInstanceOf(SshCommandTransport.class, sshExtension.openCommandTransport(telemetryManager(false, ssh), false));
		// Locally, without any credentials
		assertInstanceOf(
			LocalCommandTransport.class,
			sshExtension.openCommandTransport(telemetryManager(false, noUser), true)
		);
		assertInstanceOf(LocalCommandTransport.class, sshExtension.openCommandTransport(telemetryManager(true), false));
		for (final TelemetryManager withoutUser : List.of(telemetryManager(false, noUser), telemetryManager(false))) {
			assertThrows(NoCredentialProvidedException.class, () -> sshExtension.openCommandTransport(withoutUser, false));
		}
	}

	@Test
	void testCommandSettings() {
		final SshConfiguration ssh = SshConfiguration.sshConfigurationBuilder()
			.username("user")
			.password("password".toCharArray())
			.timeout(4L)
			.useSudo(true)
			.useSudoCommands(Set.of("ssh"))
			.build();
		final OsCommandConfiguration osCommand = OsCommandConfiguration.builder()
			.timeout(2L)
			.useSudo(true)
			.useSudoCommands(Set.of("os"))
			.build();
		final TelemetryManager both = telemetryManager(false, ssh, osCommand);

		final CommandSettings remote = SshExtension.commandSettings(both, false);
		assertEquals(HOSTNAME, remote.hostname());
		assertEquals("user", remote.username());
		assertArrayEquals("password".toCharArray(), remote.password());
		assertFalse(remote.windows());
		// The timeout of osCommand first, the sudo of ssh first
		assertEquals(2L, remote.timeout());
		assertEquals(Set.of("ssh"), remote.sudo().useSudoCommands());

		// The sudo of ssh is for the commands run over SSH only
		assertEquals(Set.of("os"), SshExtension.commandSettings(both, true).sudo().useSudoCommands());
		assertEquals(LocalOsHandler.isWindows(), SshExtension.commandSettings(both, true).windows());
		assertNull(SshExtension.commandSettings(telemetryManager(false, ssh), true).sudo());
		assertEquals(4L, SshExtension.commandSettings(telemetryManager(false, ssh), false).timeout());

		// ssh does not enable sudo: osCommand
		ssh.setUseSudo(false);
		assertEquals(Set.of("os"), SshExtension.commandSettings(both, false).sudo().useSudoCommands());

		// The call of a tool decides, for each command
		both.setToolSudo(false);
		assertFalse(SshExtension.commandSettings(both, false).sudo().isUseSudo());

		final CommandSettings none = SshExtension.commandSettings(telemetryManager(true), true);
		assertNull(none.username());
		assertNull(none.sudo());
		assertNull(none.timeout());
	}

	@Test
	void testExecuteQuery() throws Exception {
		final SshService sshService = mock(SshService.class);
		final SshExtension sshExtension = new SshExtension(sshService);

		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder().hostname(HOSTNAME).build();

		final ObjectNode queryNode = JsonNodeFactory.instance.objectNode();
		queryNode.set("commandLine", new TextNode(TEST_COMMAND_LINE));
		queryNode.set("hostType", new TextNode(DeviceKind.LINUX.toString()));

		doReturn(SUCCESS_RESPONSE).when(sshService)
			.runSshCommand(
				anyString(), // commandLine
				anyString(), // hostname
				any(SshConfiguration.class), // sshConfiguration
				anyLong(), // timeout
				any(), // local files
				anyString(), // no password command
				any() // host type
			);

		// Start the SSH Health Check strategy
		final String result = sshExtension.executeQuery(sshConfiguration, queryNode);

		// Assert the result
		assertEquals(SUCCESS_RESPONSE, result);
	}

	@Test
	void testExecuteQueryThrowsException() throws Exception {
		final SshService sshService = mock(SshService.class);
		final SshExtension sshExtension = new SshExtension(sshService);

		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder().hostname(HOSTNAME).build();

		final ObjectNode queryNode = JsonNodeFactory.instance.objectNode();
		queryNode.set("commandLine", new TextNode(TEST_COMMAND_LINE));
		queryNode.set("hostType", new TextNode(DeviceKind.LINUX.toString()));

		doThrow(ClientException.class).when(sshService)
			.runSshCommand(
				anyString(), // commandLine
				anyString(), // hostname
				any(SshConfiguration.class), // sshConfiguration
				anyLong(), // timeout
				any(), // local files
				anyString(), // no password command
				any() // host type
			);

		// Assert the result
		assertThrows(ClientException.class, () -> sshExtension.executeQuery(sshConfiguration, queryNode));
	}

	/**
	 * Stubs the answer of a command of the SSH probe of the host type.
	 */
	private static void stubSshProbe(final SshService sshService, final String command, final String answer)
		throws Exception {
		doReturn(answer).when(sshService)
			.runSshCommand(eq(command), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());
	}

	@Test
	void testDetectHostTypesLinuxOverSsh() throws Exception {
		final SshService sshService = mock(SshService.class);
		stubSshProbe(sshService, SshExtension.UNIX_NAME_COMMAND, "Linux\n");

		final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();
		final Set<DeviceKind> hostTypes = new SshExtension(sshService).detectHostTypes(telemetryManager);

		// Appliances run Linux too
		assertTrue(hostTypes.contains(DeviceKind.LINUX));
		assertTrue(hostTypes.containsAll(HostTypeDetector.DEVICE_TYPES));
		verify(sshService, never()).runSshCommand(
			eq(SshExtension.WINDOWS_VERSION_COMMAND),
			anyString(),
			any(SshConfiguration.class),
			anyLong(),
			any(),
			any(),
			any()
		);
		// The probe is counted in the SSH requests of the host
		assertEquals(
			1L,
			telemetryManager.getRequestStats().snapshot().get(SshExtension.SSH_IDENTIFIER).get(RequestOutcome.COMPLETED)
		);
	}

	@Test
	void testDetectHostTypesSolarisOverSsh() throws Exception {
		final SshService sshService = mock(SshService.class);
		stubSshProbe(sshService, SshExtension.UNIX_NAME_COMMAND, "SunOS\n");

		assertEquals(
			Set.of(DeviceKind.SOLARIS),
			new SshExtension(sshService).detectHostTypes(createTelemetryManagerWithSshConfig())
		);
	}

	@Test
	void testDetectHostTypesWindowsOverSshWhenUnameFails() throws Exception {
		final SshService sshService = mock(SshService.class);
		stubSshProbe(
			sshService,
			SshExtension.UNIX_NAME_COMMAND,
			"'uname' is not recognized as an internal or external command"
		);
		stubSshProbe(
			sshService,
			SshExtension.WINDOWS_VERSION_COMMAND,
			"\r\nMicrosoft Windows [Version 10.0.20348.2340]\r\n"
		);

		assertEquals(
			Set.of(DeviceKind.WINDOWS),
			new SshExtension(sshService).detectHostTypes(createTelemetryManagerWithSshConfig())
		);
	}

	@Test
	void testDetectHostTypesDeviceWhenNeitherCommandNamesAnOs() throws Exception {
		final SshService sshService = mock(SshService.class);
		stubSshProbe(sshService, SshExtension.UNIX_NAME_COMMAND, "Invalid command: uname");
		stubSshProbe(sshService, SshExtension.WINDOWS_VERSION_COMMAND, "Invalid command: cmd");

		assertEquals(
			HostTypeDetector.DEVICE_TYPES,
			new SshExtension(sshService).detectHostTypes(createTelemetryManagerWithSshConfig())
		);
	}

	@Test
	void testDetectHostTypesNullWhenBothCommandsAnswerNothing() throws Exception {
		final SshService sshService = mock(SshService.class);
		stubSshProbe(sshService, SshExtension.UNIX_NAME_COMMAND, null);
		stubSshProbe(sshService, SshExtension.WINDOWS_VERSION_COMMAND, null);

		assertNull(new SshExtension(sshService).detectHostTypes(createTelemetryManagerWithSshConfig()));
	}

	@Test
	void testDetectHostTypesNullWhenSshFails() throws Exception {
		final SshService sshService = mock(SshService.class);
		doThrow(new ClientException("Connection refused")).when(sshService)
			.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());

		assertNull(new SshExtension(sshService).detectHostTypes(createTelemetryManagerWithSshConfig()));
		assertFalse(Thread.currentThread().isInterrupted());
	}

	@Test
	void testDetectHostTypesRunsCmdExeVer() throws Exception {
		// Windows OpenSSH mangles "cmd /c ver" into ver"
		assertEquals("cmd.exe /c ver", SshExtension.WINDOWS_VERSION_COMMAND);
		final SshService sshService = mock(SshService.class);
		stubSshProbe(sshService, SshExtension.UNIX_NAME_COMMAND, null);
		stubSshProbe(sshService, SshExtension.WINDOWS_VERSION_COMMAND, "Microsoft Windows [Version 10.0]");

		assertEquals(
			Set.of(DeviceKind.WINDOWS),
			new SshExtension(sshService).detectHostTypes(createTelemetryManagerWithSshConfig())
		);
		verify(sshService).runSshCommand(
			eq("cmd.exe /c ver"),
			anyString(),
			any(SshConfiguration.class),
			anyLong(),
			any(),
			eq("cmd.exe /c ver"),
			any()
		);
	}

	@Test
	void testDetectHostTypesLinuxAfterShellStartupLines() throws Exception {
		final SshService sshService = mock(SshService.class);
		stubSshProbe(
			sshService,
			SshExtension.UNIX_NAME_COMMAND,
			"stty: standard input: Inappropriate ioctl for device\nLinux\n"
		);

		assertTrue(
			new SshExtension(sshService).detectHostTypes(createTelemetryManagerWithSshConfig()).contains(DeviceKind.LINUX)
		);
	}

	@Test
	void testDetectHostTypesWithoutSshConfigurationRunsNoCommand() {
		final SshService sshService = mock(SshService.class);

		assertTrue(new SshExtension(sshService).detectHostTypes(createTelemetryManagerWithoutConfig()).isEmpty());
		verifyNoInteractions(sshService);
	}

	@Test
	void testDetectHostTypesInterruptedKeepsTheInterrupt() throws Exception {
		final SshService sshService = mock(SshService.class);
		doThrow(new InterruptedException()).when(sshService)
			.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());

		try {
			assertNull(new SshExtension(sshService).detectHostTypes(createTelemetryManagerWithSshConfig()));
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
		}
	}
}
