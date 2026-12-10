package org.metricshub.extension.oscommand;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.strategy.source.file.FileTools;
import org.metricshub.engine.strategy.source.file.ReadResult;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolTable;
import org.metricshub.engine.tool.ToolText;
import org.metricshub.extension.oscommand.file.SftpFileTransport;
import org.metricshub.ssh.SshClient;
import org.mockito.MockedStatic;

class OsCommandExtensionToolsTest {

	@Test
	void testGetTools() {
		final List<ToolDefinition> tools = new OsCommandExtension(new OsCommandService()).getTools();
		assertEquals(List.of("runCommand", "readFile", "listFiles"), tools.stream().map(ToolDefinition::name).toList());
		assertEquals(
			List.of("runCommand"),
			tools.stream().filter(ToolDefinition::destructive).map(ToolDefinition::name).toList()
		);
		assertTrue(tools.get(0).parameters().get("commandLine").required());
	}

	@Test
	void testFileToolsRunOverSftp() throws Exception {
		final SshConfiguration configuration = SshConfiguration.sshConfigurationBuilder().timeout(30L).build();
		configuration.setHostname("host");
		final SshClient sshClient = mock(SshClient.class);
		final SftpFileTransport transport = mock(SftpFileTransport.class);
		final byte[] content = "Dec 11 boot\n".getBytes(StandardCharsets.UTF_8);
		when(transport.hostType()).thenReturn(DeviceKind.LINUX);
		when(transport.read(eq("/var/log/messages"), anyLong(), anyInt())).thenReturn(
			Optional.of(new ReadResult(content, content.length))
		);
		final OsCommandExtension extension = new OsCommandExtension(new OsCommandService());

		try (
			MockedStatic<OsCommandRequestExecutor> executor = mockStatic(OsCommandRequestExecutor.class);
			MockedStatic<SftpFileTransport> sftp = mockStatic(SftpFileTransport.class)
		) {
			executor.when(() -> OsCommandRequestExecutor.createSshClientInstance("host")).thenReturn(sshClient);
			sftp.when(() -> SftpFileTransport.open(sshClient, configuration, "host", DeviceKind.LINUX, null))
				.thenReturn(transport);
			assertEquals(
				new ToolText("Dec 11 boot\n"),
				extension.executeTool(
					"readFile",
					configuration,
					JsonNodeFactory.instance.objectNode().put("path", "/var/log/messages")
				)
			);

			// A Windows path is one of a Windows OpenSSH server
			sftp.when(() -> SftpFileTransport.open(sshClient, configuration, "host", DeviceKind.WINDOWS, null))
				.thenReturn(transport);
			when(transport.hostType()).thenReturn(DeviceKind.WINDOWS);
			when(transport.list(any())).thenReturn(List.of());
			assertEquals(
				new ToolTable(FileTools.LIST_FILES_COLUMNS, List.of()),
				extension.executeTool(
					"listFiles",
					configuration,
					JsonNodeFactory.instance.objectNode().put("path", "C:\\logs\\*.log")
				)
			);
			verify(transport, times(2)).close();
		}
	}

	@Test
	void testExecuteToolRunsTheCommandOverSsh() throws Exception {
		final OsCommandService osCommandService = mock(OsCommandService.class);
		final SshConfiguration configuration = SshConfiguration.sshConfigurationBuilder().timeout(30L).build();
		configuration.setHostname("host");
		when(osCommandService.runSshCommand("df -h", "host", configuration, 30L, null, "df -h", null)).thenReturn(
			"Filesystem Size"
		);

		assertEquals(
			new ToolText("Filesystem Size"),
			new OsCommandExtension(osCommandService).executeTool(
				"runCommand",
				configuration,
				JsonNodeFactory.instance.objectNode().put("commandLine", "df -h")
			)
		);
	}

	@Test
	void testToolsRunOverSshOnly() {
		final OsCommandExtension extension = new OsCommandExtension(new OsCommandService());
		assertTrue(extension.isToolConfiguration(SshConfiguration.sshConfigurationBuilder().build()));
		assertFalse(extension.isToolConfiguration(OsCommandConfiguration.builder().build()));
	}
}
