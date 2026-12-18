package org.metricshub.extension.oscommand;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.KnownMonitorType.HOST;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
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
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.exception.NoCredentialProvidedException;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.detection.HostTypeDetector;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.utils.OsCommandResult;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class OsCommandExtensionTest {

	private static final String SUCCESS_RESPONSE = "success";
	private static final String HOSTNAME = "hostname";
	public static final String LOCALHOST = "localhost";
	public static final String MY_CONNECTOR_1_NAME = "myConnector1";
	public static final String TEST_COMMAND_LINE = "echo test";

	private OsCommandExtension osCommandExtension;

	static Map<String, Map<String, Monitor>> monitors;

	@Test
	void testIsValidConfiguration() {
		assertTrue(osCommandExtension.isValidConfiguration(OsCommandConfiguration.builder().build()));
		assertTrue(osCommandExtension.isValidConfiguration(SshConfiguration.builder().build()));
		assertFalse(osCommandExtension.isValidConfiguration(new IConfiguration() {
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
		assertFalse(osCommandExtension.getSupportedSources().isEmpty());
		assertTrue(osCommandExtension.getSupportedSources().contains(CommandLineSource.class));
	}

	@Test
	void testGetSupportedCriteria() {
		assertFalse(osCommandExtension.getSupportedCriteria().isEmpty());
		assertTrue(osCommandExtension.getSupportedCriteria().contains(CommandLineCriterion.class));
	}

	@Test
	void testGetConfigurationToSourceMapping() {
		final var mapping = osCommandExtension.getConfigurationToSourceMapping();
		assertFalse(mapping.isEmpty());
		assertTrue(mapping.get(SshConfiguration.class).contains(CommandLineSource.class));
		assertTrue(mapping.get(OsCommandConfiguration.class).contains(CommandLineSource.class));
		// listFiles and readFile run over SFTP; localhost is served by the engine
		assertTrue(mapping.get(SshConfiguration.class).containsAll(Set.of(ListFilesSource.class, ReadFileSource.class)));
		assertFalse(mapping.get(OsCommandConfiguration.class).contains(ListFilesSource.class));
	}

	@Test
	void testIsSupportedConfigurationType() {
		assertTrue(osCommandExtension.isSupportedConfigurationType("ssh"));
		assertTrue(osCommandExtension.isSupportedConfigurationType("oscommand"));
		assertFalse(osCommandExtension.isSupportedConfigurationType("http"));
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
			osCommandExtension.buildConfiguration("oscommand", osCommandconfiguration, value -> value)
		);
		assertEquals(
			OsCommandConfiguration.builder()
				.sudoCommand("sudo")
				.useSudo(true)
				.useSudoCommands(Set.of("sudo"))
				.timeout(120L)
				.build(),
			osCommandExtension.buildConfiguration("oscommand", osCommandconfiguration, null)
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
			osCommandExtension.buildConfiguration("ssh", sshConfiguration, value -> value)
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
			osCommandExtension.buildConfiguration("ssh", sshConfiguration, null)
		);
	}

	@Test
	void testBuildConfigurationKO() {
		{
			final ObjectNode sshConfiguration = JsonNodeFactory.instance.objectNode();
			sshConfiguration.set("timeout", new TextNode("NaN"));
			assertThrows(
				InvalidConfigurationException.class,
				() -> osCommandExtension.buildConfiguration("ssh", sshConfiguration, null)
			);
		}
		{
			final ObjectNode osCommandconfiguration = JsonNodeFactory.instance.objectNode();
			osCommandconfiguration.set("timeout", new TextNode("NaN"));
			assertThrows(
				InvalidConfigurationException.class,
				() -> osCommandExtension.buildConfiguration("oscommand", osCommandconfiguration, null)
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
				() -> osCommandExtension.buildConfiguration("snmp", sshConfiguration, null)
			);
		}
	}

	@BeforeEach
	void init() {
		osCommandExtension = new OsCommandExtension(new OsCommandService());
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

	@Test
	void testCheckSshHealthLocally() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		final OsCommandExtension osCommandExtension = new OsCommandExtension(osCommandService);

		// Create a telemetry manager using an SSH HostConfiguration.
		final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();

		// Setting SSH host properties
		telemetryManager.getHostProperties().setMustCheckSshStatus(true);
		telemetryManager.getHostProperties().setOsCommandExecutesLocally(true);

		doReturn(SUCCESS_RESPONSE).when(osCommandService).runLocalCommand(anyString(), anyLong(), any());

		// Start the SSH Health Check strategy
		Optional<Boolean> result = osCommandExtension.checkProtocol(telemetryManager);

		// Assert the result
		assertTrue(result.get());

		doReturn(null).when(osCommandService).runLocalCommand(anyString(), anyLong(), any());

		// Start the SSH Health Check strategy
		result = osCommandExtension.checkProtocol(telemetryManager);

		// Assert the result
		assertFalse(result.get());
	}

	@Test
	void testInterruptedSshHealthCheckKeepsTheInterrupt() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		final OsCommandExtension osCommandExtension = new OsCommandExtension(osCommandService);
		final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();
		telemetryManager.getHostProperties().setMustCheckSshStatus(true);
		telemetryManager.getHostProperties().setOsCommandExecutesLocally(true);

		// The job deadline expires during the local test: throwing the InterruptedException cleared the interrupt
		doThrow(new InterruptedException()).when(osCommandService).runLocalCommand(anyString(), anyLong(), any());

		try {
			osCommandExtension.checkProtocol(telemetryManager);

			// Kept, so that the engine checks no other protocol and reports nothing
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
		}
	}

	@Test
	void testGetHostTime() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		final OsCommandExtension osCommandExtension = new OsCommandExtension(osCommandService);
		final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();

		doReturn("1765497600\n").when(osCommandService)
			.runSshCommand(
				eq(OsCommandExtension.UNIX_TIME_COMMAND),
				anyString(),
				any(SshConfiguration.class),
				anyLong(),
				any(),
				any(),
				any()
			);
		assertEquals(Optional.of(1765497600L), osCommandExtension.getHostTime(telemetryManager));

		// A Windows host runs PowerShell
		telemetryManager.getHostConfiguration().setHostType(DeviceKind.WINDOWS);
		doReturn("1765497601\r\n").when(osCommandService)
			.runSshCommand(
				eq(OsCommandExtension.WINDOWS_TIME_COMMAND),
				anyString(),
				any(SshConfiguration.class),
				anyLong(),
				any(),
				any(),
				any()
			);
		assertEquals(Optional.of(1765497601L), osCommandExtension.getHostTime(telemetryManager));

		// Commands executed locally only: the host is not contacted over SSH
		telemetryManager.getHostProperties().setOsCommandExecutesLocally(true);
		assertEquals(Optional.empty(), osCommandExtension.getHostTime(telemetryManager));
		telemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);
		assertEquals(Optional.of(1765497601L), osCommandExtension.getHostTime(telemetryManager));

		// Not a time, or localhost: none
		doReturn("'powershell' is not recognized").when(osCommandService)
			.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());
		assertEquals(Optional.empty(), osCommandExtension.getHostTime(telemetryManager));
		telemetryManager.getHostProperties().setLocalhost(true);
		assertEquals(Optional.empty(), osCommandExtension.getHostTime(telemetryManager));
	}

	@Test
	void testCheckSshUpHealthRemotely() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		final OsCommandExtension osCommandExtension = new OsCommandExtension(osCommandService);

		// Create a telemetry manager using an SSH HostConfiguration.
		final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();

		// Setting SSH host properties
		telemetryManager.getHostProperties().setMustCheckSshStatus(true);
		telemetryManager.getHostProperties().setOsCommandExecutesLocally(false);
		telemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);

		doReturn(SUCCESS_RESPONSE).when(osCommandService)
			.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());

		// Start the SSH Health Check strategy
		Optional<Boolean> result = osCommandExtension.checkProtocol(telemetryManager);

		// Assert the result
		assertTrue(result.get());

		doReturn((String) null).when(osCommandService)
			.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());

		// Start the SSH Health Check strategy
		result = osCommandExtension.checkProtocol(telemetryManager);

		// No result is not a refusal of the credentials: no verdict
		assertEquals(Optional.empty(), result);
	}

	@Test
	void testCheckSshConnectivity() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		final OsCommandExtension osCommandExtension = new OsCommandExtension(osCommandService);

		// No SSH configuration: local commands keep their single series
		assertEquals(Optional.empty(), osCommandExtension.checkConnectivity(createTelemetryManagerWithoutConfig()));

		final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();
		telemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);

		// The SSH status does not have to be checked
		telemetryManager.getHostProperties().setMustCheckSshStatus(false);
		assertEquals(Optional.empty(), osCommandExtension.checkConnectivity(telemetryManager));

		// Commands run locally only
		telemetryManager.getHostProperties().setMustCheckSshStatus(true);
		telemetryManager.getHostProperties().setOsCommandExecutesRemotely(false);
		telemetryManager.getHostProperties().setOsCommandExecutesLocally(true);
		assertEquals(Optional.empty(), osCommandExtension.checkConnectivity(telemetryManager));

		verify(osCommandService, never()).checkSshConnection(anyString(), any(SshConfiguration.class), anyLong());

		// Commands run remotely: the probe connects with the configured timeout
		telemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);
		assertEquals(Optional.of(true), osCommandExtension.checkConnectivity(telemetryManager));
		verify(osCommandService).checkSshConnection(eq(HOSTNAME), any(SshConfiguration.class), eq(60L));

		doThrow(new ClientException("Connection refused")).when(osCommandService)
			.checkSshConnection(anyString(), any(SshConfiguration.class), anyLong());
		assertEquals(Optional.of(false), osCommandExtension.checkConnectivity(telemetryManager));
	}

	@Test
	void testCheckSshUpHealthBothLocallyAndRemotely() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		final OsCommandExtension osCommandExtension = new OsCommandExtension(osCommandService);

		// Create a telemetry manager using an SSH HostConfiguration.
		final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();

		// Setting SSH host properties
		telemetryManager.getHostProperties().setMustCheckSshStatus(true);
		telemetryManager.getHostProperties().setOsCommandExecutesLocally(true);
		telemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);

		// Both local and remote commands working fine
		doReturn(SUCCESS_RESPONSE).when(osCommandService)
			.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());
		doReturn(SUCCESS_RESPONSE).when(osCommandService).runLocalCommand(anyString(), anyLong(), any());

		// Start the SSH Health Check strategy
		Optional<Boolean> result = osCommandExtension.checkProtocol(telemetryManager);

		// Assert the result
		assertTrue(result.get());

		// Local commands not working: only the remote authentication is reported
		doReturn(SUCCESS_RESPONSE).when(osCommandService)
			.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());
		doReturn(null).when(osCommandService).runLocalCommand(anyString(), anyLong(), any());

		// Start the SSH Health Check strategy
		result = osCommandExtension.checkProtocol(telemetryManager);

		// Assert the result
		assertTrue(result.get());

		// The credentials are refused
		doThrow(new SshAuthenticationException("refused")).when(osCommandService)
			.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());
		doReturn(SUCCESS_RESPONSE).when(osCommandService).runLocalCommand(anyString(), anyLong(), any());

		// Start the SSH Health Check strategy
		result = osCommandExtension.checkProtocol(telemetryManager);

		// Assert the result
		assertFalse(result.get());

		// Both local and remote commands not working, but not throwing exceptions: no verdict
		doReturn((String) null).when(osCommandService)
			.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());
		doReturn(null).when(osCommandService).runLocalCommand(anyString(), anyLong(), any());

		result = osCommandExtension.checkProtocol(telemetryManager);

		// Assert the result
		assertEquals(Optional.empty(), result);
	}

	@Test
	void testCheckSshHealthHonorsConfiguredTimeout() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		final OsCommandExtension osCommandExtension = new OsCommandExtension(osCommandService);

		// The SSH configuration sets a 60s timeout
		final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();
		telemetryManager.getHostProperties().setMustCheckSshStatus(true);
		telemetryManager.getHostProperties().setOsCommandExecutesLocally(true);
		telemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);

		doReturn(SUCCESS_RESPONSE).when(osCommandService)
			.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());
		doReturn(SUCCESS_RESPONSE).when(osCommandService).runLocalCommand(anyString(), anyLong(), any());

		assertTrue(osCommandExtension.checkProtocol(telemetryManager).get());

		// Both test commands get the configured timeout, not the default one
		verify(osCommandService).runLocalCommand(OsCommandExtension.SSH_TEST_COMMAND, 60L, null);
		verify(osCommandService).runSshCommand(
			eq(OsCommandExtension.SSH_TEST_COMMAND),
			anyString(),
			any(SshConfiguration.class),
			eq(60L),
			any(),
			any(),
			any()
		);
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
		Optional<Boolean> result = osCommandExtension.checkProtocol(telemetryManager);

		// Assert the result
		assertEquals(Optional.empty(), result);
	}

	@Test
	void testCheckOsCommandHealthLocally() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		final OsCommandExtension osCommandExtension = new OsCommandExtension(osCommandService);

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
		assertEquals(OsCommandExtension.OS_COMMAND_IDENTIFIER, osCommandExtension.getIdentifier(telemetryManager));

		doReturn(SUCCESS_RESPONSE).when(osCommandService).runLocalCommand(anyString(), anyLong(), any());

		assertTrue(osCommandExtension.checkProtocol(telemetryManager).get());

		// The configured timeout is granted to the test command, not the default one
		verify(osCommandService).runLocalCommand(OsCommandExtension.SSH_TEST_COMMAND, 5L, null);

		doReturn(null).when(osCommandService).runLocalCommand(anyString(), anyLong(), any());

		assertFalse(osCommandExtension.checkProtocol(telemetryManager).get());

		// OS Command alone never reaches a remote host: nothing to check.
		telemetryManager.getHostProperties().setLocalhost(false);

		assertEquals(Optional.empty(), osCommandExtension.checkProtocol(telemetryManager));
	}

	@Test
	void testGetIdentifierFollowsTheCheckedProtocol() {
		// An SSH configuration means checkProtocol runs the SSH check
		final TelemetryManager sshTelemetryManager = createTelemetryManagerWithSshConfig();
		assertEquals(OsCommandExtension.SSH_IDENTIFIER, osCommandExtension.getIdentifier(sshTelemetryManager));

		// A connector running its commands over SSH
		sshTelemetryManager.getHostProperties().setOsCommandExecutesRemotely(true);
		assertEquals(OsCommandExtension.SSH_IDENTIFIER, osCommandExtension.getIdentifier(sshTelemetryManager));

		// Commands both local and remote: checkProtocol reports the SSH test
		sshTelemetryManager.getHostProperties().setOsCommandExecutesLocally(true);
		assertEquals(OsCommandExtension.SSH_IDENTIFIER, osCommandExtension.getIdentifier(sshTelemetryManager));

		// Commands only local (EMCuemcli, or a local resource): checkProtocol runs the local shell test, the host is not
		// contacted over SSH
		sshTelemetryManager.getHostProperties().setOsCommandExecutesRemotely(false);
		assertEquals(OsCommandExtension.OS_COMMAND_IDENTIFIER, osCommandExtension.getIdentifier(sshTelemetryManager));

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

		assertEquals(OsCommandExtension.OS_COMMAND_IDENTIFIER, osCommandExtension.getIdentifier(telemetryManager));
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
		Optional<Boolean> result = osCommandExtension.checkProtocol(telemetryManager);

		// Assert the result
		assertEquals(Optional.empty(), result);
	}

	@Test
	void testProcessOsCommandSource() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		final OsCommandExtension osCommandExtension = new OsCommandExtension(osCommandService);

		final Connector connector = Connector.builder().build();

		final Map<String, Connector> store = Map.of(MY_CONNECTOR_1_NAME, connector);

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(store);

		final OsCommandConfiguration osCommandConfiguration = OsCommandConfiguration.builder().timeout(120L).build();

		final HostProperties hostProperties = HostProperties.builder().isLocalhost(true).build();

		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(LOCALHOST)
					.hostId(LOCALHOST)
					.hostType(DeviceKind.LINUX)
					.configurations(Map.of(OsCommandConfiguration.class, osCommandConfiguration))
					.build()
			)
			.connectorStore(connectorStore)
			.hostProperties(hostProperties)
			.build();

		assertThrows(
			IllegalArgumentException.class,
			() -> osCommandExtension.processSource((CommandLineSource) null, MY_CONNECTOR_1_NAME, telemetryManager)
		);
		assertTrue(
			(osCommandExtension.processSource(new CommandLineSource(), MY_CONNECTOR_1_NAME, telemetryManager)).isFailed()
		);
		assertTrue(
			(osCommandExtension.processSource(
				CommandLineSource.builder().commandLine("").build(),
				MY_CONNECTOR_1_NAME,
				telemetryManager
			)).isFailed()
		);

		final String commandLine = "/usr/sbin/ioscan -kFC ext_bus";
		final String keepOnlyRegExp = ":ext_bus:";
		final String separators = ":";
		final List<String> selectColumns = List.of("2-4", "5", "6");

		final CommandLineSource commandSource = new CommandLineSource();
		commandSource.setCommandLine(commandLine);
		commandSource.setKeep(keepOnlyRegExp);
		commandSource.setSeparators(separators);
		commandSource.setSelectColumns(selectColumns);
		commandSource.setExecuteLocally(true);

		doThrow(NoCredentialProvidedException.class).when(osCommandService)
			.runOsCommand(
				eq(commandLine),
				eq(telemetryManager),
				eq(commandSource.getTimeout()),
				eq(commandSource.getExecuteLocally()),
				eq(hostProperties.isLocalhost()),
				eq(Map.of())
			);

		assertTrue((osCommandExtension.processSource(commandSource, MY_CONNECTOR_1_NAME, telemetryManager)).isFailed());

		doThrow(IOException.class).when(osCommandService)
			.runOsCommand(
				eq(commandLine),
				eq(telemetryManager),
				eq(commandSource.getTimeout()),
				eq(commandSource.getExecuteLocally()),
				eq(hostProperties.isLocalhost()),
				eq(Map.of())
			);

		assertTrue((osCommandExtension.processSource(commandSource, MY_CONNECTOR_1_NAME, telemetryManager)).isFailed());

		final String result = "xxxxxx\n" + "xxxxxx\n" + "0:1:ext_bus:3:4:5:6:7:8\n" + "xxxxxx\n" + "xxxxxx\n";
		final OsCommandResult commandResult = new OsCommandResult(result, commandLine);

		doReturn(commandResult).when(osCommandService)
			.runOsCommand(
				eq(commandLine),
				eq(telemetryManager),
				eq(commandSource.getTimeout()),
				eq(commandSource.getExecuteLocally()),
				eq(hostProperties.isLocalhost()),
				eq(Map.of())
			);

		final SourceResult expected = SourceResult.ofText("1;ext_bus;3;4;5");
		assertEquals(expected, osCommandExtension.processSource(commandSource, MY_CONNECTOR_1_NAME, telemetryManager));
	}

	@Test
	void testProcessCommandLineExpectedResultEmpty() {
		final CommandLineCriterion commandLineCriterion = new CommandLineCriterion();
		commandLineCriterion.setCommandLine(
			"naviseccli -User %{USERNAME} -Password %{PASSWORD} -Address %{HOSTNAME} -Scope 1 getagent"
		);
		commandLineCriterion.setExpectedResult("");
		commandLineCriterion.setExecuteLocally(true);
		commandLineCriterion.setErrorMessage("Unable to connect using Navisphere");

		final TelemetryManager telemetryManager = TelemetryManager.builder().build();

		final CriterionTestResult criterionTestResult = osCommandExtension.processCriterion(
			commandLineCriterion,
			MY_CONNECTOR_1_NAME,
			telemetryManager,
			true
		);

		assertNotNull(criterionTestResult);
		assertTrue(criterionTestResult.isSuccess());
		assertEquals(
			"CommandLineCriterion test succeeded:\n" +
				commandLineCriterion.toString() +
				"\n\n" +
				"Result: CommandLine or ExpectedResult are empty. Skipping this test.",
			criterionTestResult.getMessage()
		);
		assertEquals("CommandLine or ExpectedResult are empty. Skipping this test.", criterionTestResult.getResult());
	}

	@Test
	void testProcessCommandLineNull() {
		final CommandLineCriterion commandLineCriterion = null;

		final HostConfiguration hostConfiguration = HostConfiguration.builder().hostname(HOSTNAME).build();
		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		assertThrows(
			IllegalArgumentException.class,
			() -> osCommandExtension.processCriterion(commandLineCriterion, MY_CONNECTOR_1_NAME, telemetryManager, true)
		);
	}

	@Test
	void testProcessCommandLineExpectedResultNull() {
		final CommandLineCriterion commandLineCriterion = new CommandLineCriterion();
		commandLineCriterion.setCommandLine(
			"naviseccli -User %{USERNAME} -Password %{PASSWORD} -Address %{HOSTNAME} -Scope 1 getagent"
		);
		commandLineCriterion.setExecuteLocally(true);
		commandLineCriterion.setErrorMessage("Unable to connect using Navisphere");

		final TelemetryManager telemetryManager = TelemetryManager.builder().build();

		final CriterionTestResult criterionTestResult = osCommandExtension.processCriterion(
			commandLineCriterion,
			MY_CONNECTOR_1_NAME,
			telemetryManager,
			true
		);

		assertNotNull(criterionTestResult);
		assertTrue(criterionTestResult.isSuccess());
		assertEquals(
			"CommandLineCriterion test succeeded:\n" +
				commandLineCriterion.toString() +
				"\n\n" +
				"Result: CommandLine or ExpectedResult are empty. Skipping this test.",
			criterionTestResult.getMessage()
		);
		assertEquals("CommandLine or ExpectedResult are empty. Skipping this test.", criterionTestResult.getResult());
	}

	@Test
	void testProcessCommandLineLineEmpty() {
		final CommandLineCriterion commandLineCriterion = new CommandLineCriterion();
		commandLineCriterion.setCommandLine("");
		commandLineCriterion.setExpectedResult("Agent Rev:");
		commandLineCriterion.setExecuteLocally(true);
		commandLineCriterion.setErrorMessage("Unable to connect using Navisphere");

		final TelemetryManager telemetryManager = TelemetryManager.builder().build();

		final CriterionTestResult criterionTestResult = osCommandExtension.processCriterion(
			commandLineCriterion,
			MY_CONNECTOR_1_NAME,
			telemetryManager,
			true
		);

		assertNotNull(criterionTestResult);
		assertTrue(criterionTestResult.isSuccess());
		assertEquals(
			"CommandLineCriterion test succeeded:\n" +
				commandLineCriterion.toString() +
				"\n\n" +
				"Result: CommandLine or ExpectedResult are empty. Skipping this test.",
			criterionTestResult.getMessage()
		);
		assertEquals("CommandLine or ExpectedResult are empty. Skipping this test.", criterionTestResult.getResult());
	}

	@Test
	void testProcessCommandLineRemoteNoUser() {
		final Connector connector = Connector.builder().build();

		final Map<String, Connector> store = Map.of(MY_CONNECTOR_1_NAME, connector);

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(store);

		final CommandLineCriterion commandLineCriterion = new CommandLineCriterion();
		commandLineCriterion.setCommandLine(
			"naviseccli -User %{USERNAME} -Password %{PASSWORD} -Address %{HOSTNAME} -Scope 1 getagent"
		);
		commandLineCriterion.setExpectedResult("Agent Rev:");
		commandLineCriterion.setExecuteLocally(false);
		commandLineCriterion.setErrorMessage("Unable to connect using Navisphere");

		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder()
			.username(" ")
			.password("pwd".toCharArray())
			.build();

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId("id")
			.hostname("host")
			.hostType(DeviceKind.LINUX)
			.configurations(Map.of(sshConfiguration.getClass(), sshConfiguration))
			.build();

		final HostProperties hostProperties = HostProperties.builder().isLocalhost(false).build();

		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(hostConfiguration)
			.hostProperties(hostProperties)
			.connectorStore(connectorStore)
			.build();

		final CriterionTestResult criterionTestResult = osCommandExtension.processCriterion(
			commandLineCriterion,
			MY_CONNECTOR_1_NAME,
			telemetryManager,
			true
		);

		assertNotNull(criterionTestResult);
		assertFalse(criterionTestResult.isSuccess());
		assertEquals(
			"Error in CommandLineCriterion test:\n" + commandLineCriterion.toString() + "\n\n" + "No credentials provided.",
			criterionTestResult.getMessage()
		);
		assertNull(criterionTestResult.getResult());
	}

	@Test
	@EnabledOnOs(OS.LINUX)
	void testProcessCommandLineLinuxError() {
		final Connector connector = Connector.builder().build();

		final Map<String, Connector> store = Map.of(MY_CONNECTOR_1_NAME, connector);

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(store);

		final CommandLineCriterion commandLineCriterion = new CommandLineCriterion();
		commandLineCriterion.setCommandLine("sleep 5");
		commandLineCriterion.setExpectedResult(" ");
		commandLineCriterion.setExecuteLocally(true);
		commandLineCriterion.setErrorMessage("No date.");
		commandLineCriterion.setTimeout(1L);

		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder()
			.username(" ")
			.password("pwd".toCharArray())
			.build();

		final OsCommandConfiguration osCommandConfiguration = new OsCommandConfiguration();
		osCommandConfiguration.setTimeout(1L);

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId("id")
			.hostname("localhost")
			.hostType(DeviceKind.WINDOWS)
			.configurations(
				Map.of(sshConfiguration.getClass(), sshConfiguration, osCommandConfiguration.getClass(), osCommandConfiguration)
			)
			.build();

		final HostProperties hostProperties = HostProperties.builder().isLocalhost(true).build();

		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(hostConfiguration)
			.hostProperties(hostProperties)
			.connectorStore(connectorStore)
			.build();

		final CriterionTestResult criterionTestResult = osCommandExtension.processCriterion(
			commandLineCriterion,
			MY_CONNECTOR_1_NAME,
			telemetryManager,
			true
		);

		assertNotNull(criterionTestResult);
		assertFalse(criterionTestResult.isSuccess());
		assertEquals(
			"Error in CommandLineCriterion test:\n" +
				commandLineCriterion.toString() +
				"\n\n" +
				"TimeoutException: Command \"sleep 5\" execution has timed out after 1 s",
			criterionTestResult.getMessage()
		);
		assertNull(criterionTestResult.getResult());
	}

	@Test
	@EnabledOnOs(OS.LINUX)
	void testProcessCommandLineLocalLinuxFailedToMatchCriteria() {
		final Connector connector = Connector.builder().build();

		final Map<String, Connector> store = Map.of(MY_CONNECTOR_1_NAME, connector);

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(store);

		final String result = "Test";

		final CommandLineCriterion commandLineCriterion = new CommandLineCriterion();
		commandLineCriterion.setCommandLine("echo Test");
		commandLineCriterion.setExpectedResult("Nothing");
		commandLineCriterion.setExecuteLocally(true);
		commandLineCriterion.setErrorMessage("No display.");

		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder()
			.username(" ")
			.password("pwd".toCharArray())
			.timeout(1L)
			.build();

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId("id")
			.hostname("localhost")
			.hostType(DeviceKind.LINUX)
			.configurations(Map.of(sshConfiguration.getClass(), sshConfiguration))
			.build();

		final HostProperties hostProperties = HostProperties.builder().isLocalhost(true).build();

		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(hostConfiguration)
			.hostProperties(hostProperties)
			.connectorStore(connectorStore)
			.build();

		final CriterionTestResult criterionTestResult = osCommandExtension.processCriterion(
			commandLineCriterion,
			MY_CONNECTOR_1_NAME,
			telemetryManager,
			true
		);

		assertNotNull(criterionTestResult);
		assertFalse(criterionTestResult.isSuccess());
		assertEquals(
			"CommandLineCriterion test ran but failed:\n" +
				commandLineCriterion.toString() +
				"\n\n" +
				"Actual result:\n" +
				result,
			criterionTestResult.getMessage()
		);
		assertEquals(result, criterionTestResult.getResult());
	}

	@Test
	@EnabledOnOs(OS.LINUX)
	void testProcessCommandLineLocalLinux() {
		final Connector connector = Connector.builder().build();

		final Map<String, Connector> store = Map.of(MY_CONNECTOR_1_NAME, connector);

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(store);

		final String result = "Test";

		final CommandLineCriterion commandLineCriterion = new CommandLineCriterion();
		commandLineCriterion.setCommandLine("echo Test");
		commandLineCriterion.setExpectedResult(result);
		commandLineCriterion.setExecuteLocally(true);
		commandLineCriterion.setErrorMessage("No display.");

		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder()
			.username(" ")
			.password("pwd".toCharArray())
			.timeout(1L)
			.build();

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId("id")
			.hostname("localhost")
			.hostType(DeviceKind.LINUX)
			.configurations(Map.of(sshConfiguration.getClass(), sshConfiguration))
			.build();

		final HostProperties hostProperties = HostProperties.builder().isLocalhost(true).build();

		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(hostConfiguration)
			.hostProperties(hostProperties)
			.connectorStore(connectorStore)
			.build();

		final CriterionTestResult criterionTestResult = osCommandExtension.processCriterion(
			commandLineCriterion,
			MY_CONNECTOR_1_NAME,
			telemetryManager,
			true
		);

		assertNotNull(criterionTestResult);
		assertTrue(criterionTestResult.isSuccess());
		assertEquals(
			"CommandLineCriterion test succeeded:\n" + commandLineCriterion.toString() + "\n\n" + "Result: " + result,
			criterionTestResult.getMessage()
		);
		assertEquals(result, criterionTestResult.getResult());
	}

	@Test
	void testExecuteQuery() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		final OsCommandExtension osCommandExtension = new OsCommandExtension(osCommandService);

		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder().hostname(HOSTNAME).build();

		final ObjectNode queryNode = JsonNodeFactory.instance.objectNode();
		queryNode.set("commandLine", new TextNode(TEST_COMMAND_LINE));
		queryNode.set("hostType", new TextNode(DeviceKind.LINUX.toString()));

		doReturn(SUCCESS_RESPONSE).when(osCommandService)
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
		final String result = osCommandExtension.executeQuery(sshConfiguration, queryNode);

		// Assert the result
		assertEquals(SUCCESS_RESPONSE, result);
	}

	@Test
	void testExecuteQueryThrowsException() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		final OsCommandExtension osCommandExtension = new OsCommandExtension(osCommandService);

		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder().hostname(HOSTNAME).build();

		final ObjectNode queryNode = JsonNodeFactory.instance.objectNode();
		queryNode.set("commandLine", new TextNode(TEST_COMMAND_LINE));
		queryNode.set("hostType", new TextNode(DeviceKind.LINUX.toString()));

		doThrow(ClientException.class).when(osCommandService)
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
		assertThrows(ClientException.class, () -> osCommandExtension.executeQuery(sshConfiguration, queryNode));
	}

	/**
	 * Stubs the answer of a command of the SSH probe of the host type.
	 */
	private static void stubSshProbe(final OsCommandService osCommandService, final String command, final String answer)
		throws Exception {
		doReturn(answer).when(osCommandService)
			.runSshCommand(eq(command), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());
	}

	@Test
	void testDetectHostTypesLinuxOverSsh() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		stubSshProbe(osCommandService, OsCommandExtension.UNIX_NAME_COMMAND, "Linux\n");

		final TelemetryManager telemetryManager = createTelemetryManagerWithSshConfig();
		final Set<DeviceKind> hostTypes = new OsCommandExtension(osCommandService).detectHostTypes(telemetryManager);

		// Appliances run Linux too
		assertTrue(hostTypes.contains(DeviceKind.LINUX));
		assertTrue(hostTypes.containsAll(HostTypeDetector.DEVICE_TYPES));
		verify(osCommandService, never()).runSshCommand(
			eq(OsCommandExtension.WINDOWS_VERSION_COMMAND),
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
			telemetryManager.getRequestStats().snapshot().get(OsCommandExtension.SSH_IDENTIFIER).get(RequestOutcome.COMPLETED)
		);
	}

	@Test
	void testDetectHostTypesSolarisOverSsh() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		stubSshProbe(osCommandService, OsCommandExtension.UNIX_NAME_COMMAND, "SunOS\n");

		assertEquals(
			Set.of(DeviceKind.SOLARIS),
			new OsCommandExtension(osCommandService).detectHostTypes(createTelemetryManagerWithSshConfig())
		);
	}

	@Test
	void testDetectHostTypesWindowsOverSshWhenUnameFails() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		stubSshProbe(
			osCommandService,
			OsCommandExtension.UNIX_NAME_COMMAND,
			"'uname' is not recognized as an internal or external command"
		);
		stubSshProbe(
			osCommandService,
			OsCommandExtension.WINDOWS_VERSION_COMMAND,
			"\r\nMicrosoft Windows [Version 10.0.20348.2340]\r\n"
		);

		assertEquals(
			Set.of(DeviceKind.WINDOWS),
			new OsCommandExtension(osCommandService).detectHostTypes(createTelemetryManagerWithSshConfig())
		);
	}

	@Test
	void testDetectHostTypesDeviceWhenNeitherCommandNamesAnOs() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		stubSshProbe(osCommandService, OsCommandExtension.UNIX_NAME_COMMAND, "Invalid command: uname");
		stubSshProbe(osCommandService, OsCommandExtension.WINDOWS_VERSION_COMMAND, "Invalid command: cmd");

		assertEquals(
			HostTypeDetector.DEVICE_TYPES,
			new OsCommandExtension(osCommandService).detectHostTypes(createTelemetryManagerWithSshConfig())
		);
	}

	@Test
	void testDetectHostTypesNullWhenBothCommandsAnswerNothing() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		stubSshProbe(osCommandService, OsCommandExtension.UNIX_NAME_COMMAND, null);
		stubSshProbe(osCommandService, OsCommandExtension.WINDOWS_VERSION_COMMAND, null);

		assertNull(new OsCommandExtension(osCommandService).detectHostTypes(createTelemetryManagerWithSshConfig()));
	}

	@Test
	void testDetectHostTypesNullWhenSshFails() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		doThrow(new ClientException("Connection refused")).when(osCommandService)
			.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());

		assertNull(new OsCommandExtension(osCommandService).detectHostTypes(createTelemetryManagerWithSshConfig()));
		assertFalse(Thread.currentThread().isInterrupted());
	}

	@Test
	void testDetectHostTypesRunsCmdExeVer() throws Exception {
		// Windows OpenSSH mangles "cmd /c ver" into ver"
		assertEquals("cmd.exe /c ver", OsCommandExtension.WINDOWS_VERSION_COMMAND);
		final OsCommandService osCommandService = mock(OsCommandService.class);
		stubSshProbe(osCommandService, OsCommandExtension.UNIX_NAME_COMMAND, null);
		stubSshProbe(osCommandService, OsCommandExtension.WINDOWS_VERSION_COMMAND, "Microsoft Windows [Version 10.0]");

		assertEquals(
			Set.of(DeviceKind.WINDOWS),
			new OsCommandExtension(osCommandService).detectHostTypes(createTelemetryManagerWithSshConfig())
		);
		verify(osCommandService).runSshCommand(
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
		final OsCommandService osCommandService = mock(OsCommandService.class);
		stubSshProbe(
			osCommandService,
			OsCommandExtension.UNIX_NAME_COMMAND,
			"stty: standard input: Inappropriate ioctl for device\nLinux\n"
		);

		assertTrue(
			new OsCommandExtension(osCommandService).detectHostTypes(createTelemetryManagerWithSshConfig())
				.contains(DeviceKind.LINUX)
		);
	}

	@Test
	void testDetectHostTypesWithoutSshConfigurationRunsNoCommand() {
		final OsCommandService osCommandService = mock(OsCommandService.class);

		assertTrue(
			new OsCommandExtension(osCommandService).detectHostTypes(createTelemetryManagerWithoutConfig()).isEmpty()
		);
		verifyNoInteractions(osCommandService);
	}

	@Test
	void testDetectHostTypesInterruptedKeepsTheInterrupt() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		doThrow(new InterruptedException()).when(osCommandService)
			.runSshCommand(anyString(), anyString(), any(SshConfiguration.class), anyLong(), any(), any(), any());

		try {
			assertNull(new OsCommandExtension(osCommandService).detectHostTypes(createTelemetryManagerWithSshConfig()));
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
		}
	}
}
