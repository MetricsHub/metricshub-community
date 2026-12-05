package org.metricshub.extension.winrm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.KnownMonitorType.HOST;
import static org.metricshub.extension.winrm.WinRmExtension.WINRM_TEST_NAMESPACE;
import static org.metricshub.extension.winrm.WinRmExtension.WINRM_TEST_QUERY;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.Arrays;
import java.nio.file.NoSuchFileException;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.helpers.LocalOsHandler;
import org.metricshub.engine.common.helpers.MetricsHubConstants;
import org.metricshub.engine.common.helpers.StringHelper;
import org.metricshub.engine.common.helpers.TextTableHelper;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.configuration.TransportProtocols;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.identity.criterion.ServiceCriterion;
import org.metricshub.engine.connector.model.identity.criterion.WbemCriterion;
import org.metricshub.engine.connector.model.identity.criterion.WmiCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.EventLogSource;
import org.metricshub.engine.connector.model.monitor.task.source.FileSource;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.connector.model.monitor.task.source.WbemSource;
import org.metricshub.engine.connector.model.monitor.task.source.WmiSource;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.utils.OsCommandResult;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.tool.ToolTable;
import org.metricshub.extension.win.WinCommandService;
import org.metricshub.extension.win.detection.WmiDetectionService;
import org.metricshub.winrm.RemoteDirectoryListing;
import org.metricshub.winrm.RemoteFile;
import org.metricshub.winrm.RemoteFileInfo;
import org.metricshub.winrm.RemoteFileList;
import org.metricshub.winrm.WinRMClient;
import org.metricshub.winrm.exceptions.WqlQuerySyntaxException;
import org.metricshub.winrm.service.client.auth.AuthenticationEnum;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class WinRmExtensionTest {

	private static final String HOST_NAME = "test-host" + UUID.randomUUID().toString();
	public static final List<List<String>> WQL_SUCCESS_RESPONSE = Arrays.asList(
		Arrays.asList("value1a", "value2a", "value3a"),
		Arrays.asList("value1b", "value2b", "value3b")
	);
	private static final String CONNECTOR_ID = "connector_id";
	private static final char[] PASSWORD = "pwd".toCharArray();
	private static final String USERNAME = "user";
	private static final String WQL = "SELECT Name from Win32_Process WHERE Name = 'MetricsHub'";
	private static final String COMMAND_LINE = "naviseccli -User %{USERNAME} -Password %{PASSWORD} -Address %{HOSTNAME} -Scope 1 getagent";
	private static final String NAMESPACE = "namespace";

	@Mock
	private WinRmRequestExecutor winRmRequestExecutorMock;

	@Mock
	private WmiDetectionService wmiDetectionServiceMock;

	@Mock
	private WinCommandService winCommandServiceMock;

	@InjectMocks
	private WinRmExtension winRmExtension;

	private TelemetryManager telemetryManager;

	/**
	 * Creates and returns a TelemetryManager instance with a WinRm configuration.
	 *
	 * @return A TelemetryManager instance configured with a WinRm configuration.
	 */
	private void initWinRm() {
		final Monitor hostMonitor = Monitor.builder().type(HOST.getKey()).isEndpoint(true).build();
		final Map<String, Map<String, Monitor>> monitors = new HashMap<>(
			Map.of(HOST.getKey(), Map.of(HOST_NAME, hostMonitor))
		);

		final WinRmConfiguration winRmConfiguration = WinRmConfiguration.builder()
			.password(PASSWORD)
			.username(USERNAME)
			.namespace(NAMESPACE)
			.port(443)
			.protocol(TransportProtocols.HTTP)
			.timeout(120L)
			.build();

		final Connector connector = Connector.builder().build();

		final Map<String, Connector> store = Map.of(CONNECTOR_ID, connector);

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(store);

		telemetryManager = TelemetryManager.builder()
			.monitors(monitors)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOST_NAME)
					.hostId(HOST_NAME)
					.hostType(DeviceKind.WINDOWS)
					.configurations(Map.of(WinRmConfiguration.class, winRmConfiguration))
					.build()
			)
			.connectorStore(connectorStore)
			.strategyTime(System.currentTimeMillis())
			.build();
	}

	@Test
	void testCheckProtocolUp() throws ClientException {
		// Create a telemetry manager using a WinRm HostConfiguration
		initWinRm();

		{
			// Mock a positive WinRm protocol health check response
			doReturn(WQL_SUCCESS_RESPONSE).when(winRmRequestExecutorMock)
				.executeWmi(
					anyString(),
					any(WinRmConfiguration.class),
					eq(WINRM_TEST_QUERY),
					eq(WINRM_TEST_NAMESPACE),
					isNull(),
					any()
				);

			// Start the WinRm Health Check
			Optional<Boolean> result = winRmExtension.checkProtocol(telemetryManager);

			assertTrue(result.get());
		}

		{
			// Mock an acceptable WinRm protocol health check exception
			doThrow(new RuntimeException(new WqlQuerySyntaxException("WBEM_E_INVALID_NAMESPACE"))).when(
				winRmRequestExecutorMock
			)
				.executeWmi(
					anyString(),
					any(WinRmConfiguration.class),
					eq(WINRM_TEST_QUERY),
					eq(WINRM_TEST_NAMESPACE),
					isNull(),
					any()
				);

			doCallRealMethod().when(winRmRequestExecutorMock).isAcceptableException(any());

			// Start the WinRm Health Check
			Optional<Boolean> result = winRmExtension.checkProtocol(telemetryManager);

			assertTrue(result.get());
		}
	}

	@Test
	void testCheckProtocolDown() throws ClientException {
		// Create a telemetry manager using a WinRm HostConfiguration
		initWinRm();

		// Mock a null WinRm protocol health check response
		doReturn(null).when(winRmRequestExecutorMock)
			.executeWmi(
				anyString(),
				any(WinRmConfiguration.class),
				eq(WINRM_TEST_QUERY),
				eq(WINRM_TEST_NAMESPACE),
				isNull(),
				any()
			);

		// Start the WinRm Health Check
		Optional<Boolean> result = winRmExtension.checkProtocol(telemetryManager);

		assertFalse(result.get());
	}

	@Test
	void testIsValidConfiguration() {
		assertTrue(winRmExtension.isValidConfiguration(WinRmConfiguration.builder().build()));
		assertFalse(winRmExtension.isValidConfiguration(new IConfiguration() {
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
		assertEquals(
			Set.of(
				CommandLineSource.class,
				WmiSource.class,
				EventLogSource.class,
				FileSource.class,
				ListFilesSource.class,
				ReadFileSource.class
			),
			winRmExtension.getSupportedSources()
		);
	}

	@Test
	void testGetSupportedCriteria() {
		assertEquals(
			Set.of(CommandLineCriterion.class, WmiCriterion.class, ServiceCriterion.class),
			winRmExtension.getSupportedCriteria()
		);
	}

	@Test
	void testGetConfigurationToSourceMapping() {
		assertEquals(
			Map.of(
				WinRmConfiguration.class,
				Set.of(WmiSource.class, EventLogSource.class, FileSource.class, ListFilesSource.class, ReadFileSource.class)
			),
			winRmExtension.getConfigurationToSourceMapping()
		);
	}

	@Test
	void testProcessCriterion() throws Exception {
		final WinRmConfiguration winRmConfiguration = WinRmConfiguration.builder()
			.username(USERNAME)
			.password(PASSWORD)
			.namespace(NAMESPACE)
			.port(443)
			.timeout(15L)
			.build();

		final Connector connector = Connector.builder().build();

		final Map<String, Connector> store = Map.of(CONNECTOR_ID, connector);

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(store);

		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOST_NAME)
					.hostId(HOST_NAME)
					.hostType(DeviceKind.WINDOWS)
					.configurations(Map.of(WinRmConfiguration.class, winRmConfiguration))
					.build()
			)
			.connectorStore(connectorStore)
			.build();

		{
			final WbemCriterion wbemCriterion = WbemCriterion.builder().query("SELECT Name FROM CIM_StorageSystem").build();
			assertThrows(
				IllegalArgumentException.class,
				() -> winRmExtension.processCriterion(wbemCriterion, CONNECTOR_ID, telemetryManager, true)
			);
		}
		{
			final String namespace = "root/system";
			telemetryManager.getHostProperties().getConnectorNamespace(CONNECTOR_ID).setAutomaticWmiNamespace(namespace);

			final WmiCriterion wmiCriterion = WmiCriterion.builder().query(WQL).namespace(namespace).build();
			doReturn(CriterionTestResult.success(wmiCriterion, "metricshub")).when(wmiDetectionServiceMock)
				.performDetectionTest(
					any(),
					eq(winRmConfiguration),
					eq(wmiCriterion),
					anyString(),
					anyBoolean(),
					isNull(),
					any()
				);
			assertTrue(winRmExtension.processCriterion(wmiCriterion, CONNECTOR_ID, telemetryManager, true).isSuccess());
		}
		{
			final CommandLineCriterion commandLineCriterion = new CommandLineCriterion();
			commandLineCriterion.setCommandLine(COMMAND_LINE);
			commandLineCriterion.setExpectedResult("result");
			commandLineCriterion.setExecuteLocally(false);
			commandLineCriterion.setErrorMessage("Unable to connect using Navisphere");
			final HostConfiguration hostConfiguration = HostConfiguration.builder()
				.hostId(HOST_NAME)
				.hostname(HOST_NAME)
				.hostType(DeviceKind.WINDOWS)
				.configurations(Map.of(WinRmConfiguration.class, winRmConfiguration))
				.build();
			telemetryManager.setHostConfiguration(hostConfiguration);
			final HostProperties hostProperties = HostProperties.builder().isLocalhost(false).build();

			telemetryManager.setHostProperties(hostProperties);

			doReturn(new OsCommandResult("result", COMMAND_LINE)).when(winCommandServiceMock)
				.runOsCommand(
					commandLineCriterion.getCommandLine(),
					HOST_NAME,
					winRmConfiguration,
					Map.of(),
					telemetryManager.getRequestStats()
				);
			assertTrue(
				winRmExtension.processCriterion(commandLineCriterion, CONNECTOR_ID, telemetryManager, true).isSuccess()
			);
		}
		{
			try (final MockedStatic<LocalOsHandler> mockedLocalOSHandler = mockStatic(LocalOsHandler.class)) {
				mockedLocalOSHandler.when(LocalOsHandler::isWindows).thenReturn(true);

				final ServiceCriterion serviceCriterion = new ServiceCriterion();
				serviceCriterion.setName("metricshub");

				doReturn(CriterionTestResult.success(serviceCriterion, "metricshub;running")).when(wmiDetectionServiceMock)
					.performDetectionTest(any(), any(), any(), anyString(), anyBoolean(), any(), any());

				assertTrue(winRmExtension.processCriterion(serviceCriterion, CONNECTOR_ID, telemetryManager, true).isSuccess());
			}
		}
	}

	@Test
	void testIsSupportedConfigurationType() {
		assertTrue(winRmExtension.isSupportedConfigurationType("winrm"));
		assertFalse(winRmExtension.isSupportedConfigurationType("wbem"));
	}

	@Test
	void testProcessSource() throws Exception {
		final WinRmConfiguration winRmConfiguration = WinRmConfiguration.builder()
			.username(USERNAME)
			.password(PASSWORD)
			.timeout(15L)
			.build();

		final Connector connector = Connector.builder().build();

		final Map<String, Connector> store = Map.of(CONNECTOR_ID, connector);

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(store);

		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOST_NAME)
					.hostId(HOST_NAME)
					.hostType(DeviceKind.WINDOWS)
					.configurations(Map.of(WinRmConfiguration.class, winRmConfiguration))
					.build()
			)
			.connectorStore(connectorStore)
			.build();
		{
			final WbemSource wbemSource = WbemSource.builder().query("SELECT Name FROM CIM_StorageSystem").build();
			assertThrows(
				IllegalArgumentException.class,
				() -> winRmExtension.processSource(wbemSource, CONNECTOR_ID, telemetryManager)
			);
		}
		{
			final CommandLineSource commandLineSource = new CommandLineSource();
			commandLineSource.setCommandLine(COMMAND_LINE);
			commandLineSource.setKeep("Total\\|Available");
			commandLineSource.setSeparators(":");
			commandLineSource.setSelectColumns("2");
			commandLineSource.setExecuteLocally(false);

			final String expectedCommandLineResult = """
				Total Physical Memory:16384 MB
				Available Physical Memory:8192 MB
				""";
			doReturn(new OsCommandResult(expectedCommandLineResult, COMMAND_LINE)).when(winCommandServiceMock)
				.runOsCommand(COMMAND_LINE, HOST_NAME, winRmConfiguration, Map.of(), telemetryManager.getRequestStats());

			assertEquals(
				SourceResult.ofText("16384 MB\n8192 MB"),
				winRmExtension.processSource(commandLineSource, CONNECTOR_ID, telemetryManager)
			);
		}
		{
			final List<List<String>> expected = Arrays.asList(
				Arrays.asList("1.1", "0|4587"),
				Arrays.asList("1.2", "2|4587"),
				Arrays.asList("1.3", "1|4587")
			);
			doReturn(expected).when(winRmRequestExecutorMock)
				.executeWmi(
					HOST_NAME,
					winRmConfiguration,
					WQL,
					MetricsHubConstants.WMI_DEFAULT_NAMESPACE,
					null,
					telemetryManager.getRequestStats()
				);
			final WmiSource wmiSource = WmiSource.builder().query(WQL).build();
			assertEquals(
				SourceResult.ofTable(expected),
				winRmExtension.processSource(wmiSource, CONNECTOR_ID, telemetryManager)
			);
		}
	}

	@Test
	void testProcessFileSourcesOverOneTransportEach() throws Exception {
		initWinRm();
		final WinRMClient client = mock(WinRMClient.class);
		final RemoteFile directory = mock(RemoteFile.class);
		final RemoteDirectoryListing listing = mock(RemoteDirectoryListing.class, RETURNS_SELF);
		final RemoteFileList list = mock(RemoteFileList.class);
		final RemoteFileInfo info = mock(RemoteFileInfo.class);
		when(client.file("C:\\logs")).thenReturn(directory);
		when(directory.list()).thenReturn(listing);
		doReturn(list).when(listing).execute();
		when(list.entries()).thenReturn(List.of(info));
		when(info.path()).thenReturn("C:\\logs\\app.log");
		when(info.name()).thenReturn("app.log");
		when(info.size()).thenReturn(3L);
		doReturn(new WinRmFileTransport(client, HOST_NAME, null), new WinRmFileTransport(client, HOST_NAME, null)).when(
			winRmRequestExecutorMock
		).openFileTransport(eq(HOST_NAME), any(WinRmConfiguration.class), any());

		assertEquals(
			SourceResult.ofTable(List.of(Arrays.asList("C:\\logs\\app.log", "app.log", "3", "", "", "", "false"))),
			winRmExtension.processSource(
				ListFilesSource.builder().path(new LinkedHashSet<>(List.of("C:\\logs\\*.log"))).build(),
				CONNECTOR_ID,
				telemetryManager
			)
		);
		verify(client).close();

		// A missing file is an empty text
		final RemoteFile file = mock(RemoteFile.class, RETURNS_SELF);
		when(client.file("C:\\logs\\gone.log")).thenReturn(file);
		doThrow(new NoSuchFileException("C:\\logs\\gone.log")).when(file).readRange();
		assertEquals(
			SourceResult.ofText(""),
			winRmExtension.processSource(
				ReadFileSource.builder().path("C:\\logs\\gone.log").build(),
				CONNECTOR_ID,
				telemetryManager
			)
		);
		verify(client, times(2)).close();
	}

	@Test
	void testBuildConfiguration() throws InvalidConfigurationException {
		final ObjectNode configuration = JsonNodeFactory.instance.objectNode();
		ArrayNode authenticationsList = JsonNodeFactory.instance.arrayNode();
		authenticationsList.add("kerberos");
		authenticationsList.add("ntlm");
		configuration.set("username", new TextNode(USERNAME));
		configuration.set("password", new TextNode(new String(PASSWORD)));
		configuration.set("timeout", new TextNode("2m"));
		configuration.set("port", new IntNode(443));
		configuration.set("protocol", new TextNode("http"));
		configuration.set("authentications", authenticationsList);
		final String namespace = "root/system";
		configuration.set("namespace", new TextNode(namespace));

		assertEquals(
			WinRmConfiguration.builder()
				.username(USERNAME)
				.password(PASSWORD)
				.port(443)
				.protocol(TransportProtocols.HTTP)
				.authentications(List.of(AuthenticationEnum.KERBEROS, AuthenticationEnum.NTLM))
				.namespace(namespace)
				.timeout(120L)
				.build(),
			winRmExtension.buildConfiguration("winrm", configuration, value -> value)
		);
		assertEquals(
			WinRmConfiguration.builder()
				.username(USERNAME)
				.password(PASSWORD)
				.port(443)
				.protocol(TransportProtocols.HTTP)
				.authentications(List.of(AuthenticationEnum.KERBEROS, AuthenticationEnum.NTLM))
				.namespace(namespace)
				.timeout(120L)
				.build(),
			winRmExtension.buildConfiguration("winrm", configuration, null)
		);
		configuration.set("namespace", new TextNode(null));
		final WinRmConfiguration winRmConfiguration = (WinRmConfiguration) winRmExtension.buildConfiguration(
			"winrm",
			configuration,
			null
		);
		assertNull(winRmConfiguration.getNamespace());
	}

	@Test
	void testExecuteQuery() throws Exception {
		initWinRm();

		doReturn(WQL_SUCCESS_RESPONSE).when(winRmRequestExecutorMock)
			.executeWmi(anyString(), any(WinRmConfiguration.class), anyString(), anyString(), isNull(), any());

		final ObjectNode queryNode = JsonNodeFactory.instance.objectNode();
		queryNode.set("query", new TextNode(WQL));
		// The text rendering is the interface's default method: run it, the mock only serves the rows
		doCallRealMethod().when(winRmRequestExecutorMock)
			.executeWqlQuery(anyString(), any(WinRmConfiguration.class), anyString(), anyString());
		queryNode.set("queryType", new TextNode("wql"));
		WinRmConfiguration configuration = WinRmConfiguration.builder()
			.hostname(HOST_NAME)
			.username(USERNAME)
			.password(PASSWORD)
			.timeout(120L)
			.namespace(WINRM_TEST_NAMESPACE)
			.build();
		final String result = winRmExtension.executeQuery(configuration, queryNode);
		final String expectedResult = TextTableHelper.generateTextTable(
			StringHelper.extractColumns(WQL),
			WQL_SUCCESS_RESPONSE
		);
		assertEquals(expectedResult, result);

		// "wmi" is the deprecated synonym of "wql"
		queryNode.set("queryType", new TextNode("wmi"));
		assertEquals(expectedResult, winRmExtension.executeQuery(configuration, queryNode));

		// An unknown query type is rejected, never run as a command
		queryNode.set("queryType", new TextNode("powershell"));
		assertThrows(IllegalArgumentException.class, () -> winRmExtension.executeQuery(configuration, queryNode));
	}

	@Test
	void testExecuteQueryThrow() throws Exception {
		initWinRm();

		doThrow(ClientException.class).when(winRmRequestExecutorMock)
			.executeWmi(anyString(), any(WinRmConfiguration.class), anyString(), anyString(), isNull(), any());
		doCallRealMethod().when(winRmRequestExecutorMock)
			.executeWqlQuery(anyString(), any(WinRmConfiguration.class), anyString(), anyString());

		final ObjectNode queryNode = JsonNodeFactory.instance.objectNode();
		queryNode.set("query", new TextNode(WQL));
		queryNode.set("queryType", new TextNode("wmi"));
		WinRmConfiguration configuration = WinRmConfiguration.builder()
			.hostname(HOST_NAME)
			.username(USERNAME)
			.password(PASSWORD)
			.timeout(120L)
			.namespace(WINRM_TEST_NAMESPACE)
			.build();
		// The failure reaches the caller (CLI, MCP tool) instead of a null result
		assertThrows(ClientException.class, () -> winRmExtension.executeQuery(configuration, queryNode));
	}

	@Test
	void testExecuteQueryReadsAndListsFiles() throws Exception {
		initWinRm();
		final WinRmConfiguration configuration = WinRmConfiguration.builder()
			.hostname(HOST_NAME)
			.username(USERNAME)
			.password(PASSWORD)
			.timeout(120L)
			.build();

		doReturn("line 1\nline 2").when(winRmRequestExecutorMock)
			.readRemoteFile(eq(HOST_NAME), any(WinRmConfiguration.class), eq("C:\\logs\\app.log"));
		final ObjectNode fileNode = JsonNodeFactory.instance.objectNode();
		fileNode.set("query", new TextNode("C:\\logs\\app.log"));
		fileNode.set("queryType", new TextNode("file"));
		assertEquals("line 1\nline 2", winRmExtension.executeQuery(configuration, fileNode));

		final List<List<String>> files = List.of(List.of("C:\\logs\\app.log", "12", "2026-01-02T03:04:05Z"));
		doReturn(new ToolTable(List.of("Path", "Size", "LastModified"), files)).when(winRmRequestExecutorMock)
			.listRemoteFiles(eq(HOST_NAME), any(WinRmConfiguration.class), eq("C:\\logs\\*.log"));
		final ObjectNode listNode = JsonNodeFactory.instance.objectNode();
		listNode.set("query", new TextNode("C:\\logs\\*.log"));
		listNode.set("queryType", new TextNode("ls"));
		assertEquals(
			TextTableHelper.generateTextTable(new String[] { "Path", "Size", "LastModified" }, files),
			winRmExtension.executeQuery(configuration, listNode)
		);

		// "command", and its deprecated synonym "winremote", run a remote command
		doReturn("output").when(winRmRequestExecutorMock)
			.executeWinRemoteCommand(eq(HOST_NAME), any(WinRmConfiguration.class), eq("ipconfig"), isNull(), any());
		final ObjectNode commandNode = JsonNodeFactory.instance.objectNode();
		commandNode.set("query", new TextNode("ipconfig"));
		commandNode.set("queryType", new TextNode("command"));
		assertEquals("output", winRmExtension.executeQuery(configuration, commandNode));
		commandNode.set("queryType", new TextNode("winremote"));
		assertEquals("output", winRmExtension.executeQuery(configuration, commandNode));
	}
}
