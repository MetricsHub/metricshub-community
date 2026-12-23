package org.metricshub.extension.winrm;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub WinRm Extension
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2025 MetricsHub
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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.ConnectException;
import java.nio.file.NoSuchFileException;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.helpers.FileHelper;
import org.metricshub.engine.common.helpers.FileHelper.PathPattern;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.strategy.source.file.FileEntry;
import org.metricshub.engine.strategy.source.file.FileQuery;
import org.metricshub.engine.strategy.source.file.FileSourceRunner;
import org.metricshub.engine.strategy.source.file.ReadResult;
import org.metricshub.engine.telemetry.ConnectorNamespace;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.RequestStats;
import org.metricshub.winrm.RemoteDirectoryListing;
import org.metricshub.winrm.RemoteFile;
import org.metricshub.winrm.RemoteFileInfo;
import org.metricshub.winrm.RemoteFileList;
import org.metricshub.winrm.WinRMClient;
import org.metricshub.winrm.exceptions.WinRMAuthenticationException;
import org.metricshub.winrm.exceptions.WinRMClientException;
import org.metricshub.winrm.exceptions.WinRMTimeoutException;

@SuppressWarnings("resource") // The transport wraps a mock: there is nothing to close
class WinRmFileTransportTest {

	private static boolean matches(final String pathPattern, final String path) {
		return matches(pathPattern, false, path);
	}

	private static boolean matches(final String pathPattern, final boolean recursive, final String path) {
		final PathPattern pattern = FileHelper.parsePathPattern(pathPattern, DeviceKind.WINDOWS);
		final List<Pattern> globs = pattern.segments().stream().map(WinRmFileTransport::globToRegex).toList();
		return WinRmFileTransport.matches(WinRmFileTransport.rootPrefix(pattern), globs, recursive, path);
	}

	private static FileQuery query(final String path, final boolean recursive, final int maxDepth, final Long since) {
		return new FileQuery(FileHelper.parsePathPattern(path, DeviceKind.WINDOWS), recursive, maxDepth, since);
	}

	private static RemoteFileInfo info(final String path, final long size) {
		final RemoteFileInfo info = mock(RemoteFileInfo.class);
		when(info.path()).thenReturn(path);
		when(info.name()).thenReturn(path.substring(path.lastIndexOf('\\') + 1));
		when(info.size()).thenReturn(size);
		when(info.lastModified()).thenReturn(Instant.ofEpochSecond(1_000, 900_000_000));
		when(info.lastAccessed()).thenReturn(Instant.ofEpochSecond(2_000));
		when(info.created()).thenReturn(Instant.ofEpochSecond(500));
		when(info.isReadOnly()).thenReturn(true);
		return info;
	}

	/**
	 * Makes the listing of a directory of the client return the given entries.
	 */
	private static RemoteDirectoryListing listing(
		final WinRMClient client,
		final String root,
		final RemoteFileInfo... entries
	) {
		final RemoteFile directory = mock(RemoteFile.class);
		final RemoteDirectoryListing listing = mock(RemoteDirectoryListing.class, RETURNS_SELF);
		final RemoteFileList list = mock(RemoteFileList.class);
		when(client.file(root)).thenReturn(directory);
		when(directory.list()).thenReturn(listing);
		doReturn(list).when(listing).execute();
		when(list.entries()).thenReturn(List.of(entries));
		return listing;
	}

	@Test
	void testListReportsTheMatchingFilesWithTheirProperties() throws IOException {
		final WinRMClient client = mock(WinRMClient.class);
		final RemoteDirectoryListing listing = listing(
			client,
			"D:\\apps",
			info("D:\\apps\\a1\\logs\\app.log", 42),
			info("D:\\apps\\a1\\other\\app.log", 1)
		);

		final List<FileEntry> files = new WinRmFileTransport(client, "host", null).list(
			query("D:\\apps\\a*\\logs\\*.log", false, 5, null)
		);

		assertEquals(
			List.of(new FileEntry("D:\\apps\\a1\\logs\\app.log", "app.log", 42, 1_000L, 2_000L, 500L, true)),
			files
		);
		verify(listing).filesOnly();
		verify(listing).glob("*.log");
		verify(listing).maxDepth(3);
		verify(listing, never()).modifiedAfter(any());
	}

	@Test
	void testListRecursiveGoesMaxDepthBelowTheLastDirectoryAndFiltersByTime() throws IOException {
		final WinRMClient client = mock(WinRMClient.class);
		final RemoteDirectoryListing listing = listing(
			client,
			"C:\\logs",
			info("C:\\logs\\app.log", 1),
			info("C:\\logs\\2026\\12\\app.log", 2),
			info("C:\\logs\\2026\\app.txt", 3)
		);

		final List<FileEntry> files = new WinRmFileTransport(client, "host", null).list(
			query("C:\\logs\\*.log", true, 3, 1_700_000_000L)
		);

		assertEquals(
			List.of("C:\\logs\\app.log", "C:\\logs\\2026\\12\\app.log"),
			files.stream().map(FileEntry::path).toList()
		);
		verify(listing).maxDepth(3);
		// One FileTime tick earlier: winrm-java's bound is exclusive, the files modified at that second are kept
		verify(listing).modifiedAfter(Instant.ofEpochSecond(1_700_000_000L).minusNanos(100));
	}

	@Test
	void testListFilesSinceLastPollKeepsTheFilesOfTheMarksSecondNotListedYet() {
		final ListFilesSource source = ListFilesSource.builder()
			.key("${source::changes}")
			.path(new LinkedHashSet<>(List.of("C:\\drop\\*")))
			.modifiedSince(ListFilesSource.LAST_POLL)
			.build();
		final ConnectorNamespace namespace = new ConnectorNamespace();
		final WinRMClient client = mock(WinRMClient.class);
		final WinRmFileTransport transport = new WinRmFileTransport(client, "host", null);

		// First poll: a.csv, modified at 1000.9 s (one-second resolution: 1000), sets the mark
		listing(client, "C:\\drop", info("C:\\drop\\a.csv", 1));
		assertEquals(
			List.of(),
			FileSourceRunner.listFilesSinceLastPoll(
				source,
				transport,
				DeviceKind.WINDOWS,
				namespace,
				6_000_000,
				6_000_000,
				"host"
			).getTable()
		);

		// Then the files modified since, except A.CSV (a.csv on Windows) already listed with the same time and size
		final RemoteDirectoryListing listing = listing(
			client,
			"C:\\drop",
			info("C:\\drop\\A.CSV", 1),
			info("C:\\drop\\b.csv", 2)
		);
		assertEquals(
			List.of("C:\\drop\\b.csv"),
			FileSourceRunner.listFilesSinceLastPoll(
				source,
				transport,
				DeviceKind.WINDOWS,
				namespace,
				6_060_000,
				6_060_000,
				"host"
			).getTable().stream().map(row -> row.get(0)).toList()
		);
		// The mark less the duration of the listing, at least one second
		verify(listing).modifiedAfter(Instant.ofEpochSecond(999L).minusNanos(100));
	}

	@Test
	void testListDepthDoesNotOverflow() throws IOException {
		final WinRMClient client = mock(WinRMClient.class);
		final RemoteDirectoryListing listing = listing(client, "C:\\logs");

		new WinRmFileTransport(client, "host", null).list(query("C:\\logs\\*\\*.log", true, Integer.MAX_VALUE, null));

		verify(listing).maxDepth(Integer.MAX_VALUE);
	}

	@Test
	void testListOfAMissingDirectoryIsEmptyAndOtherFailuresThrow() throws IOException {
		final WinRMClient client = mock(WinRMClient.class);
		final RemoteDirectoryListing listing = listing(client, "C:\\logs");
		doThrow(new WinRMClientException("Remote path not found")).when(listing).execute();
		final RemoteFile directory = client.file("C:\\logs");
		final RequestStats stats = new RequestStats();
		final WinRmFileTransport transport = new WinRmFileTransport(client, "host", stats);
		final FileQuery query = query("C:\\logs\\*.log", false, 1, null);

		// A missing directory: the listing and the question that follows it both completed
		when(directory.info()).thenReturn(Optional.empty());
		assertEquals(List.of(), transport.list(query));
		assertEquals(2L, stats.snapshot().get(WinRmExtension.IDENTIFIER).get(RequestOutcome.COMPLETED));
		assertEquals(0L, stats.snapshot().get(WinRmExtension.IDENTIFIER).get(RequestOutcome.FAILED));

		final RemoteFileInfo info = mock(RemoteFileInfo.class);
		when(info.isDirectory()).thenReturn(true);
		when(directory.info()).thenReturn(Optional.of(info));
		final IOException e = assertThrows(IOException.class, () -> transport.list(query));
		assertEquals("Failed to list C:\\logs\\*.log on host", e.getMessage());
		verify(directory, times(2)).info();
		assertEquals(1L, stats.snapshot().get(WinRmExtension.IDENTIFIER).get(RequestOutcome.FAILED));

		// A directory that cannot be read has no file either
		doThrow(new WinRMClientException("Access denied to remote file C:\\logs on host")).when(listing).execute();
		assertEquals(List.of(), transport.list(query));
		verify(directory, times(2)).info();

		// A timeout, an authentication or a connection failure fails at once, without asking whether the directory exists
		doThrow(new WinRMTimeoutException("timed out", null)).when(listing).execute();
		assertThrows(IOException.class, () -> transport.list(query));
		doThrow(new WinRMAuthenticationException("denied")).when(listing).execute();
		assertThrows(IOException.class, () -> transport.list(query));
		doThrow(new WinRMClientException("unreachable", new ConnectException("refused"))).when(listing).execute();
		assertThrows(IOException.class, () -> transport.list(query));
		verify(directory, times(2)).info();
	}

	@Test
	void testARefusedLoginIsSentOncePerSourcePoll() throws Exception {
		final WinRMClient client = mock(WinRMClient.class);
		final RemoteDirectoryListing listing = listing(client, "C:\\logs");
		final RemoteFile directory = client.file("C:\\logs");
		listing(client, "C:\\data");
		listing(client, "C:\\temp");
		final RemoteFile file = mock(RemoteFile.class, RETURNS_SELF);
		when(client.file("C:\\logs\\app.log")).thenReturn(file);
		// A wrong Kerberos password: no HTTP 401, the KDC refuses the pre-authentication
		doThrow(new WinRMClientException("Kerberos login failed", WinRmRequestExecutorTest.kerberosLoginFailure(24))).when(
			listing
		).execute();
		final RequestStats stats = new RequestStats();
		final WinRmFileTransport transport = new WinRmFileTransport(client, "host", stats);
		final ListFilesSource source = ListFilesSource.builder()
			.key("files")
			.path(new LinkedHashSet<>(List.of("C:\\logs\\*.log", "C:\\data\\*.log", "C:\\temp\\*.log")))
			.build();

		// Three patterns, one refused login: no question whether the directory exists, no other pattern listed
		assertTrue(FileSourceRunner.listFiles(source, transport, DeviceKind.WINDOWS, 0, "host").isFailed());
		verify(directory, never()).info();
		verify(client, never()).file("C:\\data");
		verify(client, never()).file("C:\\temp");

		// A later request of the same poll fails at once, without sending the refused credentials again
		assertThrows(IOException.class, () -> transport.read("C:\\logs\\app.log", 0, 10));
		assertThrows(IOException.class, () -> transport.list(query("C:\\logs\\*.log", false, 1, null)));
		verify(file, never()).readRange();
		verify(listing, times(1)).execute();
		assertEquals(1L, stats.snapshot().get(WinRmExtension.IDENTIFIER).get(RequestOutcome.FAILED));
	}

	@Test
	void testAFailureThatIsNoRefusalDoesNotStopTheNextRequest() throws Exception {
		final WinRMClient client = mock(WinRMClient.class);
		final RemoteDirectoryListing listing = listing(client, "C:\\logs");
		final RemoteFile file = mock(RemoteFile.class, RETURNS_SELF);
		final RemoteFile.Range range = mock(RemoteFile.Range.class);
		when(client.file("C:\\logs\\app.log")).thenReturn(file);
		doReturn(range).when(file).readRange();
		when(range.bytes()).thenReturn(new byte[0]);
		doThrow(new WinRMTimeoutException("timed out", null)).when(listing).execute();
		final WinRmFileTransport transport = new WinRmFileTransport(client, "host", null);

		assertThrows(IOException.class, () -> transport.list(query("C:\\logs\\*.log", false, 1, null)));
		assertTrue(transport.read("C:\\logs\\app.log", 0, 10).isPresent());
	}

	@Test
	void testReadReturnsTheBytesAndTheSize() throws Exception {
		final WinRMClient client = mock(WinRMClient.class);
		final RemoteFile file = mock(RemoteFile.class, RETURNS_SELF);
		final RemoteFile.Range range = mock(RemoteFile.Range.class);
		when(client.file("C:\\logs\\app.log")).thenReturn(file);
		doReturn(range).when(file).readRange();
		when(range.bytes()).thenReturn(new byte[] { 'a', '\n' });
		when(range.size()).thenReturn(100L);

		final ReadResult result = new WinRmFileTransport(client, "host", null).read("C:\\logs\\app.log", 10, 2)
			.orElseThrow();

		assertArrayEquals(new byte[] { 'a', '\n' }, result.bytes());
		assertEquals(100L, result.size());
		verify(file).offset(10);
		verify(file).length(2);
	}

	@Test
	void testReadOfAMissingFileIsEmptyAndOtherFailuresThrow() throws Exception {
		final WinRMClient client = mock(WinRMClient.class);
		final RemoteFile file = mock(RemoteFile.class, RETURNS_SELF);
		when(client.file("C:\\app.log")).thenReturn(file);
		final WinRmFileTransport transport = new WinRmFileTransport(client, "host", null);

		doThrow(new NoSuchFileException("C:\\app.log")).when(file).readRange();
		assertEquals(Optional.empty(), transport.read("C:\\app.log", 0, 0));

		doThrow(new WinRMClientException("Access denied")).when(file).readRange();
		assertThrows(IOException.class, () -> transport.read("C:\\app.log", 0, 10));
	}

	@Test
	void testRootPrefix() {
		// A drive root already ends with a backslash, a directory root does not
		assertEquals("C:\\", WinRmFileTransport.rootPrefix(FileHelper.parsePathPattern("C:\\*.log", DeviceKind.WINDOWS)));
		assertEquals(
			"C:\\Program Files\\MetricsHub\\logs\\",
			WinRmFileTransport.rootPrefix(
				FileHelper.parsePathPattern("C:\\Program Files\\MetricsHub\\logs\\*.log", DeviceKind.WINDOWS)
			)
		);

		// Resolved as the host resolves the paths it reports
		assertEquals(
			"C:\\app\\logs\\",
			WinRmFileTransport.rootPrefix(FileHelper.parsePathPattern("C:\\app\\bin\\..\\.\\logs\\*.log", DeviceKind.WINDOWS))
		);
		assertEquals(
			"C:\\app\\logs\\",
			WinRmFileTransport.rootPrefix(FileHelper.parsePathPattern("C:\\app/logs\\*.log", DeviceKind.WINDOWS))
		);
		assertEquals(
			"C:\\",
			WinRmFileTransport.rootPrefix(FileHelper.parsePathPattern("C:\\..\\*.log", DeviceKind.WINDOWS))
		);
		assertEquals(
			"\\\\server\\share\\",
			WinRmFileTransport.rootPrefix(
				FileHelper.parsePathPattern("\\\\server\\share\\a\\..\\..\\*.log", DeviceKind.WINDOWS)
			)
		);
		// The . of a device path is its server, which the host keeps
		assertEquals(
			"\\\\.\\C:\\logs\\",
			WinRmFileTransport.rootPrefix(FileHelper.parsePathPattern("\\\\.\\C:\\logs\\.\\*.log", DeviceKind.WINDOWS))
		);
		assertTrue(matches("C:\\app\\bin\\..\\logs\\*.log", false, "C:\\app\\logs\\app.log"));
	}

	@Test
	void testMatchesCharactersOutsideTheBasicPlane() {
		assertTrue(matches("C:\\logs\\\uD83D\uDE00*.log", false, "C:\\logs\\\uD83D\uDE00app.log"));
	}

	@Test
	void testMatchesFilenameGlob() {
		assertTrue(matches("C:\\logs\\*.log", "C:\\logs\\app.log"));
		assertTrue(matches("C:\\logs\\app?.log", "C:\\logs\\app1.log"));
		assertFalse(matches("C:\\logs\\app?.log", "C:\\logs\\app12.log"));
		// Whole-name match: *.log does not match app.log.1
		assertFalse(matches("C:\\logs\\*.log", "C:\\logs\\app.log.1"));
		// Not deeper than the pattern
		assertFalse(matches("C:\\logs\\*.log", "C:\\logs\\archive\\app.log"));
		// Not outside the root
		assertFalse(matches("C:\\logs\\*.log", "C:\\logs2\\app.log"));
		// A trailing backslash lists all the files of the directory
		assertTrue(matches("C:\\logs\\", "C:\\logs\\anything"));
	}

	@Test
	void testMatchesDirectoryWildcards() {
		final String pattern = "D:\\Autosys_waae\\autouser*\\out\\event_demon*PE2";
		assertTrue(matches(pattern, "D:\\Autosys_waae\\autouser01\\out\\event_demon.PE2"));
		assertTrue(matches(pattern, "D:\\Autosys_waae\\autouser02\\out\\event_demon_XPE2"));
		assertFalse(matches(pattern, "D:\\Autosys_waae\\other\\out\\event_demon.PE2"));
		assertFalse(matches(pattern, "D:\\Autosys_waae\\autouser01\\err\\event_demon.PE2"));
		assertTrue(matches("C:\\*\\*.log", "C:\\logs\\app.log"));
		assertFalse(matches("C:\\*\\*.log", "C:\\app.log"));
	}

	@Test
	void testMatchesIgnoresCaseAndTreatsOtherCharactersLiterally() {
		assertTrue(matches("C:\\Logs\\*.LOG", "c:\\logs\\App.log"));
		assertTrue(matches("C:\\logs\\app[1].log", "C:\\logs\\app[1].log"));
		assertFalse(matches("C:\\logs\\app[1].log", "C:\\logs\\app1.log"));
		assertTrue(matches("C:\\data\\$logs\\a.b", "C:\\data\\$logs\\a.b"));
		assertFalse(matches("C:\\data\\$logs\\a.b", "C:\\data\\$logs\\aXb"));
		assertTrue(matches("C:\\journaux\\*.log", "C:\\journaux\\été.log"));
	}

	@Test
	void testMatchesRecursive() {
		assertTrue(matches("C:\\logs\\*.log", true, "C:\\logs\\app.log"));
		assertTrue(matches("C:\\logs\\*.log", true, "C:\\logs\\a\\b\\app.log"));
		assertFalse(matches("C:\\logs\\*.log", true, "C:\\logs\\a.log\\app.txt"));
		assertTrue(matches("C:\\*\\out\\*.log", true, "C:\\x\\out\\deep\\app.log"));
		assertFalse(matches("C:\\*\\out\\*.log", true, "C:\\x\\err\\out\\app.log"));
		assertFalse(matches("C:\\*\\out\\*.log", true, "C:\\x\\app.log"));
	}

	@Test
	void testCloseClosesTheClient() {
		final WinRMClient client = mock(WinRMClient.class);
		new WinRmFileTransport(client, "host", null).close();
		verify(client).close();
	}
}
