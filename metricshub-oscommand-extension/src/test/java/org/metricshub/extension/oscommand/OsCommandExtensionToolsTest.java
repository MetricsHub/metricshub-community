package org.metricshub.extension.oscommand;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.strategy.source.file.FileTools;
import org.metricshub.engine.strategy.source.file.FileTransport;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolTable;
import org.metricshub.engine.tool.ToolText;

class OsCommandExtensionToolsTest {

	@Test
	void testGetTools() {
		final List<ToolDefinition> tools = new OsCommandExtension(new OsCommandService()).getTools();
		assertEquals(List.of("runCommand", "listFiles"), tools.stream().map(ToolDefinition::name).toList());
		assertEquals(
			List.of("runCommand"),
			tools.stream().filter(ToolDefinition::destructive).map(ToolDefinition::name).toList()
		);
		assertTrue(tools.get(0).parameters().get("commandLine").required());
	}

	/**
	 * An extension whose SFTP transport is the given one, recording the type of host it was opened for.
	 */
	private static OsCommandExtension withSftp(final FileTransport transport, final List<DeviceKind> hostTypes) {
		return new OsCommandExtension(mock(OsCommandService.class)) {
			@Override
			FileTransport openSftp(final String hostname, final SshConfiguration configuration, final DeviceKind hostType) {
				hostTypes.add(hostType);
				return transport;
			}
		};
	}

	@Test
	void testFileToolsRunOverSftp() throws Exception {
		final SshConfiguration configuration = SshConfiguration.sshConfigurationBuilder().timeout(30L).build();
		configuration.setHostname("host");
		final FileTransport transport = mock(FileTransport.class);
		when(transport.hostType()).thenReturn(DeviceKind.LINUX);
		when(transport.list(any())).thenReturn(List.of());
		final List<DeviceKind> hostTypes = new ArrayList<>();
		final OsCommandExtension extension = withSftp(transport, hostTypes);

		assertEquals(
			new ToolTable(FileTools.LIST_FILES_TOOL_COLUMNS, List.of()),
			extension.executeTool(
				"listFiles",
				configuration,
				JsonNodeFactory.instance.objectNode().put("path", "/var/log/*.log")
			)
		);

		// A Windows path is one of a Windows OpenSSH server
		when(transport.hostType()).thenReturn(DeviceKind.WINDOWS);
		assertEquals(
			new ToolTable(FileTools.LIST_FILES_TOOL_COLUMNS, List.of()),
			extension.executeTool(
				"listFiles",
				configuration,
				JsonNodeFactory.instance.objectNode().put("path", "C:/logs/*.log")
			)
		);
		assertEquals(List.of(DeviceKind.LINUX, DeviceKind.WINDOWS), hostTypes);
		verify(transport, times(2)).close();
	}

	@Test
	void testFileToolsTimeOut() throws Exception {
		final SshConfiguration configuration = SshConfiguration.sshConfigurationBuilder().timeout(1L).build();
		configuration.setHostname("host");
		final FileTransport transport = mock(FileTransport.class);
		when(transport.hostType()).thenReturn(DeviceKind.LINUX);
		final CountDownLatch interrupted = new CountDownLatch(1);
		// An SFTP request that never gets an answer, until it is interrupted
		when(transport.list(any())).thenAnswer(_ -> {
			try {
				new CountDownLatch(1).await();
			} catch (InterruptedException e) {
				interrupted.countDown();
				throw new InterruptedIOException();
			}
			return List.of();
		});

		final OsCommandExtension extension = withSftp(transport, new ArrayList<>());
		final TimeoutException exception = assertThrows(
			TimeoutException.class,
			() -> extension.executeTool(
				"listFiles",
				configuration,
				JsonNodeFactory.instance.objectNode().put("path", "/mnt/nfs/*.log")
			)
		);
		assertTrue(exception.getMessage().contains("1 seconds"));
		assertTrue(interrupted.await(10, TimeUnit.SECONDS));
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
