package org.metricshub.extension.winrm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.strategy.source.file.FileEntry;
import org.metricshub.engine.strategy.source.file.FileTools;
import org.metricshub.engine.strategy.source.file.ReadResult;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolTable;
import org.metricshub.engine.tool.ToolText;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class WinRmExtensionToolsTest {

	@Mock
	private WinRmRequestExecutor winRmRequestExecutorMock;

	@InjectMocks
	private WinRmExtension winRmExtension;

	private static WinRmConfiguration configuration() {
		final WinRmConfiguration configuration = WinRmConfiguration.builder().build();
		configuration.setHostname("host");
		configuration.setNamespace("root\\cimv2");
		return configuration;
	}

	@Test
	void testGetTools() {
		final List<ToolDefinition> tools = winRmExtension.getTools();
		assertEquals(
			List.of("wql", "runCommand", "readFile", "listFiles"),
			tools.stream().map(ToolDefinition::name).toList()
		);
		assertEquals(
			List.of("runCommand"),
			tools.stream().filter(ToolDefinition::destructive).map(ToolDefinition::name).toList()
		);
	}

	@Test
	void testExecuteToolWqlUsesTheGivenNamespace() throws Exception {
		final WinRmConfiguration configuration = configuration();
		final String query = "SELECT Name, State FROM Win32_Service";
		// The names of the columns come from the interface's default method: run it, the mock only serves the rows
		when(winRmRequestExecutorMock.executeWqlQuery("host", configuration, query, "root\\default")).thenCallRealMethod();
		when(winRmRequestExecutorMock.executeWmi("host", configuration, query, "root\\default", null, null)).thenReturn(
			List.of(List.of("Spooler", "Running"))
		);

		assertEquals(
			new ToolTable(List.of("Name", "State"), List.of(List.of("Spooler", "Running"))),
			winRmExtension.executeTool(
				"wql",
				configuration,
				JsonNodeFactory.instance.objectNode().put("query", query).put("namespace", "root\\default")
			)
		);
		assertEquals("root\\default", configuration.getNamespace());
	}

	@Test
	void testExecuteToolReadFileAndListFiles() throws Exception {
		final WinRmConfiguration configuration = configuration();
		final WinRmFileTransport transport = mock(WinRmFileTransport.class);
		when(winRmRequestExecutorMock.openFileTransport("host", configuration, null)).thenReturn(transport);
		when(transport.hostType()).thenReturn(DeviceKind.WINDOWS);
		final byte[] content = "127.0.0.1 localhost".getBytes(StandardCharsets.UTF_8);
		when(transport.read(eq("C:\\hosts"), anyLong(), anyInt())).thenReturn(
			Optional.of(new ReadResult(content, content.length))
		);
		when(transport.list(any())).thenReturn(
			List.of(new FileEntry("C:\\logs\\a.log", "a.log", 0, 1000L, null, null, null))
		);
		// The age of a file is on the current time of the host
		when(winRmRequestExecutorMock.readHostTime("host", configuration, null)).thenReturn(Optional.of(1600L));
		final ToolTable files = new ToolTable(
			FileTools.LIST_FILES_TOOL_COLUMNS,
			List.of(List.of("C:\\logs\\a.log", "a.log", "0", "1970-01-01T00:16:40Z", "", "", "", "600"))
		);

		assertEquals(
			new ToolText("127.0.0.1 localhost"),
			winRmExtension.executeTool(
				"readFile",
				configuration,
				JsonNodeFactory.instance.objectNode().put("path", "C:\\hosts")
			)
		);
		assertEquals(
			files,
			winRmExtension.executeTool(
				"listFiles",
				configuration,
				JsonNodeFactory.instance.objectNode().put("path", "C:\\logs\\*.log")
			)
		);
	}

	@Test
	void testExecuteToolRunCommand() throws Exception {
		final WinRmConfiguration configuration = configuration();
		when(winRmRequestExecutorMock.executeWinRemoteCommand("host", configuration, "hostname", null, null, null))
			.thenReturn("WIN01");

		assertEquals(
			new ToolText("WIN01"),
			winRmExtension.executeTool(
				"runCommand",
				configuration,
				JsonNodeFactory.instance.objectNode().put("commandLine", "hostname")
			)
		);
		assertTrue(winRmExtension.getTools().get(1).destructive());
	}

	@Test
	void testExecuteToolRejectsUnknownTool() {
		assertThrows(
			IllegalArgumentException.class,
			() -> winRmExtension.executeTool("nope", configuration(), JsonNodeFactory.instance.objectNode())
		);
	}
}
