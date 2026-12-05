package org.metricshub.extension.oscommand.file;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.trilead.ssh2.SFTPException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.engine.common.helpers.FileHelper;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.source.file.FileEntry;
import org.metricshub.engine.strategy.source.file.FileQuery;
import org.metricshub.engine.strategy.source.file.ReadResult;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.RequestStats;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.oscommand.OsCommandExtension;
import org.metricshub.extension.oscommand.SshConfiguration;
import org.metricshub.ssh.SshClient;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * {@link RemoteFilesRequestExecutor} as the SFTP {@link org.metricshub.engine.strategy.source.file.FileTransport} of
 * the listFiles and readFile sources.
 */
@ExtendWith(MockitoExtension.class)
class SftpFileTransportTest {

	private static final String HOSTNAME = "host";

	// Lenient: directories that are not stubbed must simply list nothing
	@Mock(strictness = Mock.Strictness.LENIENT)
	private SshClient sshClient;

	private final RequestStats requestStats = new RequestStats();

	private static SshConfiguration sshConfiguration() {
		return SshConfiguration.sshConfigurationBuilder()
			.hostname(HOSTNAME)
			.username("user")
			.password("pwd".toCharArray())
			.build();
	}

	private RemoteFilesRequestExecutor transport(final DeviceKind deviceKind) {
		return new RemoteFilesRequestExecutor(sshClient, sshConfiguration(), deviceKind, requestStats);
	}

	private List<FileEntry> list(
		final DeviceKind deviceKind,
		final String path,
		final boolean recursive,
		final Long modifiedSince
	) throws IOException {
		return transport(deviceKind).list(
			new FileQuery(FileHelper.parsePathPattern(path, deviceKind), recursive, 3, modifiedSince)
		);
	}

	private static SshClient.FileEntry entry(final String path, final long mtime, final long atime, final int mode) {
		return new SshClient.FileEntry(path, 10, mtime, atime, mode);
	}

	private long completedRequests() {
		return requestStats.snapshot().get(OsCommandExtension.SSH_IDENTIFIER).get(RequestOutcome.COMPLETED);
	}

	@Test
	void listResolvesWildcardDirectoriesWithTheColumnsOfEachFile() throws IOException {
		when(sshClient.listSubdirectories(eq("/opt/app"), anyString())).thenReturn(List.of("/opt/app/n1", "/opt/app/n2"));
		when(sshClient.listFiles(eq("/opt/app/n1/logs"), anyString(), eq(1))).thenReturn(
			List.of(entry("/opt/app/n1/logs/a.log", 100, 50, 0100644))
		);
		when(sshClient.listFiles(eq("/opt/app/n2/logs"), anyString(), eq(1))).thenReturn(
			List.of(entry("/opt/app/n2/logs/b.log", 200, 0, 0100444), new SshClient.FileEntry("/opt/app/n2/logs/c.log", 1, 2))
		);

		assertEquals(
			List.of(
				new FileEntry("/opt/app/n1/logs/a.log", "a.log", 10, 100L, 50L, null, false),
				// No atime: unknown; read-only: no write bit
				new FileEntry("/opt/app/n2/logs/b.log", "b.log", 10, 200L, null, null, true),
				// No mode: read-only unknown
				new FileEntry("/opt/app/n2/logs/c.log", "c.log", 1, 2L, null, null, null)
			),
			list(DeviceKind.LINUX, "/opt/app/n*/logs/*.log", false, null)
		);
	}

	@Test
	void listRecursiveListsTheLastSegmentDownToMaxDepth() throws IOException {
		when(sshClient.listFiles(eq("/var/log"), anyString(), eq(3))).thenReturn(
			List.of(entry("/var/log/app/x.log", 1, 1, 0100644))
		);

		assertEquals(
			List.of("/var/log/app/x.log"),
			list(DeviceKind.LINUX, "/var/log/*.log", true, null).stream().map(FileEntry::path).toList()
		);
		verify(sshClient, never()).listFiles(anyString(), anyString(), eq(1));
	}

	@Test
	void listKeepsTheFilesModifiedSinceTheQueryTime() throws IOException {
		when(sshClient.listFiles(eq("/logs"), anyString(), eq(1))).thenReturn(
			List.of(entry("/logs/old.log", 99, 1, 0100644), entry("/logs/new.log", 100, 1, 0100644))
		);

		assertEquals(
			List.of("/logs/new.log"),
			list(DeviceKind.LINUX, "/logs/*.log", false, 100L).stream().map(FileEntry::path).toList()
		);
	}

	@Test
	void listMapsWindowsAndUncPaths() throws IOException {
		when(sshClient.listSubdirectories(eq("/C:/apps"), anyString())).thenReturn(List.of("/C:/apps/Node1"));
		when(sshClient.listFiles(eq("/C:/apps/Node1"), anyString(), eq(1))).thenReturn(
			List.of(entry("/C:/apps/Node1/app.log", 1, 1, 0100666))
		);
		// The host reports the name as stored on disk; a literal name keeps its configured case
		when(sshClient.listFiles(eq("//server/share/logs"), anyString(), eq(1))).thenReturn(
			List.of(entry("//server/share/logs/APP.LOG", 1, 1, 0100444))
		);

		assertEquals(
			List.of(new FileEntry("C:\\apps\\Node1\\app.log", "app.log", 10, 1L, 1L, null, false)),
			list(DeviceKind.WINDOWS, "C:\\apps\\*\\*.log", false, null)
		);
		assertEquals(
			List.of(new FileEntry("\\\\server\\share\\logs\\app.log", "app.log", 10, 1L, 1L, null, true)),
			list(DeviceKind.WINDOWS, "\\\\server\\share\\logs\\app.log", false, null)
		);
	}

	@Test
	void listSkipsADirectoryTheHostCannotListButFailsWhenTheConnectionFails() throws IOException {
		when(sshClient.listFiles(eq("/missing"), anyString(), eq(1))).thenThrow(mock(SFTPException.class));

		assertEquals(List.of(), list(DeviceKind.LINUX, "/missing/*.log", false, null));
		// The host answered: the request completed
		assertEquals(1, completedRequests());

		when(sshClient.listFiles(eq("/logs"), anyString(), eq(1))).thenThrow(new IOException("Connection lost"));
		assertThrows(IOException.class, () -> list(DeviceKind.LINUX, "/logs/*.log", false, null));
	}

	@Test
	void readReturnsTheRangeAndTheSizeOrNothingForAMissingFile() throws IOException {
		final byte[] bytes = "hello".getBytes(StandardCharsets.UTF_8);
		when(sshClient.readBytes("/C:/logs/a.log", 10, 5)).thenReturn(new SshClient.ReadResult(bytes, 100));
		when(sshClient.readBytes("/C:/logs/gone.log", 0, 5)).thenThrow(new NoSuchFileException("/C:/logs/gone.log"));

		final RemoteFilesRequestExecutor transport = transport(DeviceKind.WINDOWS);
		final ReadResult read = transport.read("C:\\logs\\a.log", 10, 5).orElseThrow();
		assertArrayEquals(bytes, read.bytes());
		assertEquals(100, read.size());
		assertEquals(Optional.empty(), transport.read("C:\\logs\\gone.log", 0, 5));
		assertEquals(2, completedRequests());
	}

	/**
	 * A processor whose SSH client is the mock.
	 */
	private FileSourceProcessor processor() {
		return new FileSourceProcessor() {
			@Override
			protected RemoteFilesRequestExecutor createRemoteFilesRequestExecutor(
				final String hostname,
				final SshConfiguration sshConfiguration,
				final DeviceKind deviceKind,
				final RequestStats stats
			) {
				return new RemoteFilesRequestExecutor(sshClient, sshConfiguration, deviceKind, stats);
			}
		};
	}

	private static TelemetryManager telemetryManager() {
		return TelemetryManager.builder()
			.hostProperties(HostProperties.builder().isLocalhost(false).build())
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOSTNAME)
					.configurations(Map.of(SshConfiguration.class, sshConfiguration()))
					.hostType(DeviceKind.LINUX)
					.build()
			)
			.build();
	}

	@Test
	void processOverSftpRunsTheSourcesOverOneConnectionThenClosesIt() throws IOException {
		when(sshClient.authenticate(eq("user"), any(char[].class))).thenReturn(true);
		when(sshClient.listFiles(eq("/logs"), anyString(), eq(1))).thenReturn(List.of(entry("/logs/a.log", 1, 2, 0100444)));
		final byte[] content = "line1\nline2\n".getBytes(StandardCharsets.UTF_8);
		when(sshClient.readBytes(eq("/logs/a.log"), anyLong(), anyInt())).thenAnswer(invocation -> {
			final int offset = (int) (long) invocation.getArgument(1);
			final int end = Math.min(content.length, offset + (int) invocation.getArgument(2));
			return new SshClient.ReadResult(Arrays.copyOfRange(content, Math.min(offset, end), end), content.length);
		});

		final SourceResult listed = processor().processOverSftp(
			ListFilesSource.builder().key("list").path(Set.of("/logs/*.log")).build(),
			"c",
			telemetryManager()
		);
		assertEquals(List.of(List.of("/logs/a.log", "a.log", "10", "1", "2", "", "true")), listed.getTable());

		final SourceResult read = processor().processOverSftp(
			ReadFileSource.builder().key("read").path("/logs/a.log").build(),
			"c",
			telemetryManager()
		);
		assertEquals("line1\nline2\n", read.getText());

		verify(sshClient, times(2)).close();
	}

	@Test
	void processOverSftpFailsWhenTheConnectionFails() throws IOException {
		final SourceResult result = processor().processOverSftp(
			ListFilesSource.builder().key("list").path(Set.of("/logs/*.log")).build(),
			"c",
			telemetryManager()
		);

		assertTrue(result.isFailed());
		verify(sshClient).close();
		verify(sshClient, never()).listFiles(anyString(), any(), anyInt());
	}
}
