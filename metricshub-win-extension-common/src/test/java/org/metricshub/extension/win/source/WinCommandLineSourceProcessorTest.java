package org.metricshub.extension.win.source;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.utils.OsCommandResult;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.win.IWinConfiguration;
import org.metricshub.extension.win.WinCommandService;
import org.metricshub.extension.win.WmiTestConfiguration;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class WinCommandLineSourceProcessorTest {

	private static final String COMMAND_LINE = "systeminfo | findstr /C:\"Total Physical Memory\" /C:\"Available Physical Memory\"";
	private static final String CONNECTOR_ID = "connector_id";
	private static final String HOST_NAME = "test-host" + UUID.randomUUID().toString();
	private static final char[] PASSWORD = "pwd".toCharArray();
	private static final String USERNAME = "user";

	@Mock
	WinCommandService winCommandServiceMock;

	@Mock
	Function<TelemetryManager, IWinConfiguration> configurationRetrieverMock;

	WinCommandLineSourceProcessor winCommandLineSourceProcessor;

	@BeforeEach
	void setup() {
		winCommandLineSourceProcessor = new WinCommandLineSourceProcessor(
			winCommandServiceMock,
			configurationRetrieverMock,
			CONNECTOR_ID
		);
	}

	@Test
	void testProcessCommandLineMalformed() throws Exception {
		final WmiTestConfiguration wmiConfiguration = WmiTestConfiguration.builder()
			.username(HOST_NAME + "\\" + USERNAME)
			.password(PASSWORD)
			.build();
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOST_NAME)
					.hostId(HOST_NAME)
					.hostType(DeviceKind.WINDOWS)
					.configurations(Map.of(WmiTestConfiguration.class, wmiConfiguration))
					.build()
			)
			.build();

		// Command line null
		assertTrue((winCommandLineSourceProcessor.process(null, telemetryManager)).isFailed());

		// Command line empty
		final String commandLine = "";
		final String keepOnlyRegExp = "";
		final String separators = ":";
		final List<String> selectColumns = List.of("2");

		final CommandLineSource commandLineSource = new CommandLineSource();
		commandLineSource.setCommandLine(commandLine);
		commandLineSource.setKeep(keepOnlyRegExp);
		commandLineSource.setSeparators(separators);
		commandLineSource.setSelectColumns(selectColumns);
		commandLineSource.setExecuteLocally(false);

		assertTrue((winCommandLineSourceProcessor.process(commandLineSource, telemetryManager)).isFailed());
	}

	@Test
	void testProcessCommandLineSourceOk() throws Exception {
		final Connector connector = Connector.builder().build();

		final Map<String, Connector> store = Map.of(CONNECTOR_ID, connector);

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(store);

		final CommandLineSource commandLineSource = new CommandLineSource();
		commandLineSource.setCommandLine(COMMAND_LINE);
		commandLineSource.setTimeout(300L);
		commandLineSource.setKeep("Total|Available");
		commandLineSource.setSeparators(":");
		commandLineSource.setSelectColumns(List.of("2"));
		commandLineSource.setExecuteLocally(false);

		final WmiTestConfiguration wmiConfiguration = WmiTestConfiguration.builder()
			.username(HOST_NAME + "\\" + USERNAME)
			.password(PASSWORD)
			.build();
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOST_NAME)
					.hostId(HOST_NAME)
					.hostType(DeviceKind.WINDOWS)
					.configurations(Map.of(WmiTestConfiguration.class, wmiConfiguration))
					.build()
			)
			.connectorStore(connectorStore)
			.build();
		doReturn(wmiConfiguration).when(configurationRetrieverMock).apply(telemetryManager);

		final String expectedCommandLineResult = """
			Total Physical Memory:16384 MB
			Available Physical Memory:8192 MB
			""";
		doReturn(new OsCommandResult(expectedCommandLineResult, COMMAND_LINE)).when(winCommandServiceMock)
			.runOsCommand(COMMAND_LINE, HOST_NAME, wmiConfiguration, 300L, Map.of(), telemetryManager.getRequestStats());

		assertEquals(
			SourceResult.ofText("16384 MB\n8192 MB"),
			winCommandLineSourceProcessor.process(commandLineSource, telemetryManager)
		);

		// A Windows host answers with CRLF: the lines are filtered and their columns selected without the carriage
		// return, which a column selection would otherwise move inside the line
		commandLineSource.setSelectColumns(List.of("2", "1"));
		doReturn(
			new OsCommandResult(
				"Total Physical Memory:16384 MB\r\nOther:1\r\nAvailable Physical Memory:8192 MB\r\n",
				COMMAND_LINE
			)
		).when(winCommandServiceMock)
			.runOsCommand(COMMAND_LINE, HOST_NAME, wmiConfiguration, 300L, Map.of(), telemetryManager.getRequestStats());

		assertEquals(
			"16384 MB;Total Physical Memory\n8192 MB;Available Physical Memory",
			winCommandLineSourceProcessor.process(commandLineSource, telemetryManager).getText()
		);
	}

	@Test
	void testProcessCommandLineSourceThrowsException() throws Exception {
		final Connector connector = Connector.builder().build();

		final Map<String, Connector> store = Map.of(CONNECTOR_ID, connector);

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(store);

		final CommandLineSource commandLineSource = new CommandLineSource();
		commandLineSource.setCommandLine(COMMAND_LINE);
		commandLineSource.setTimeout(300L);
		commandLineSource.setKeep("Total|Available");
		commandLineSource.setSeparators(":");
		commandLineSource.setSelectColumns(List.of("2"));
		commandLineSource.setExecuteLocally(false);

		final WmiTestConfiguration wmiConfiguration = WmiTestConfiguration.builder()
			.username(HOST_NAME + "\\" + USERNAME)
			.password(PASSWORD)
			.build();
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOST_NAME)
					.hostId(HOST_NAME)
					.hostType(DeviceKind.WINDOWS)
					.configurations(Map.of(WmiTestConfiguration.class, wmiConfiguration))
					.build()
			)
			.connectorStore(connectorStore)
			.build();
		doReturn(wmiConfiguration).when(configurationRetrieverMock).apply(telemetryManager);

		doThrow(new ClientException()).when(winCommandServiceMock)
			.runOsCommand(COMMAND_LINE, HOST_NAME, wmiConfiguration, 300L, Map.of(), telemetryManager.getRequestStats());

		assertTrue((winCommandLineSourceProcessor.process(commandLineSource, telemetryManager)).isFailed());
	}
}
