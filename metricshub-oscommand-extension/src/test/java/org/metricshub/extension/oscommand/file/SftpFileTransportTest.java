package org.metricshub.extension.oscommand.file;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.trilead.ssh2.SFTPException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.NoSuchFileException;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.engine.common.helpers.FileHelper;
import org.metricshub.engine.common.helpers.FileHelper.PathPattern;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.strategy.source.file.FileEntry;
import org.metricshub.engine.strategy.source.file.FileQuery;
import org.metricshub.engine.strategy.source.file.FileSourceRunner;
import org.metricshub.engine.strategy.source.file.ReadResult;
import org.metricshub.engine.telemetry.ConnectorNamespace;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.RequestStats;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.oscommand.OsCommandExtension;
import org.metricshub.extension.oscommand.SshConfiguration;
import org.metricshub.ssh.SshClient;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * {@link SftpFileTransport} as the SFTP {@link org.metricshub.engine.strategy.source.file.FileTransport} of
 * the listFiles and readFile sources.
 */
@ExtendWith(MockitoExtension.class)
class SftpFileTransportTest {

	private static final String HOSTNAME = "host";

	private static final String LINUX_ABSOLUTE_PATH = "/opt/metricshub/logs/*.log";

	private static final String WINDOWS_ABSOLUTE_PATH = "C:\\Program Files\\MetricsHub\\logs\\*.log";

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

	private SftpFileTransport transport(final DeviceKind deviceKind) {
		return new SftpFileTransport(sshClient, sshConfiguration(), deviceKind, requestStats);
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

	/**
	 * @return the expected snapshot of the request statistics of SSH
	 */
	private static Map<String, Map<RequestOutcome, Long>> sshCounts(
		final long completed,
		final long timeout,
		final long failed
	) {
		return Map.of(
			OsCommandExtension.SSH_IDENTIFIER,
			Map.of(RequestOutcome.COMPLETED, completed, RequestOutcome.TIMEOUT, timeout, RequestOutcome.FAILED, failed)
		);
	}

	/**
	 * Lists the files of each pattern, in the given order, with one transport: an invalid pattern, or one whose listing
	 * fails, lists nothing, and the others are still listed.
	 *
	 * @return the paths of the files listed
	 */
	private Set<String> resolve(final DeviceKind deviceKind, final String... paths) {
		final SftpFileTransport transport = transport(deviceKind);
		final Set<String> resolved = new HashSet<>();
		for (final String path : paths) {
			final PathPattern pattern = FileHelper.parsePathPattern(path, deviceKind);
			if (pattern == null) {
				continue;
			}
			try {
				transport.list(new FileQuery(pattern, false, 1, null)).forEach(file -> resolved.add(file.path()));
			} catch (IOException e) {
				// The pattern lists nothing
			}
		}
		return resolved;
	}

	private static SshClient.FileEntry entry(final String path) {
		return new SshClient.FileEntry(path, 1, 1);
	}

	/**
	 * @return the mask the files of {@code directory} were listed with
	 */
	private String fileMask(final String directory) throws IOException {
		final ArgumentCaptor<String> mask = ArgumentCaptor.forClass(String.class);
		verify(sshClient).listFiles(eq(directory), mask.capture(), eq(1));
		return mask.getValue();
	}

	/**
	 * @return the mask the subdirectories of {@code directory} were listed with
	 */
	private String directoryMask(final String directory) throws IOException {
		final ArgumentCaptor<String> mask = ArgumentCaptor.forClass(String.class);
		verify(sshClient).listSubdirectories(eq(directory), mask.capture());
		return mask.getValue();
	}

	/**
	 * Whether ssh-java lists a name with a mask: it matches names case-insensitively with {@code Matcher.find()}.
	 */
	private static boolean listed(final String mask, final String name) {
		return Pattern.compile(mask, Pattern.CASE_INSENSITIVE).matcher(name).find();
	}

	private static void assertListed(final String mask, final String... names) {
		for (final String name : names) {
			assertTrue(listed(mask, name), () -> mask + " should match " + name);
		}
	}

	private static void assertNotListed(final String mask, final String... names) {
		for (final String name : names) {
			assertFalse(listed(mask, name), () -> mask + " should not match " + name);
		}
	}

	private void verifyNoCommandRun() throws IOException {
		verify(sshClient, never()).executeCommand(anyString());
		verify(sshClient, never()).executeCommand(anyString(), anyInt());
	}

	@Test
	void list_listsTheRootWithAnAnchoredCaseSensitiveFileNameMask() throws Exception {
		when(sshClient.listFiles(eq("/opt/metricshub/logs"), anyString(), eq(1))).thenReturn(
			List.of(entry("/opt/metricshub/logs/a.log"), entry("/opt/metricshub/logs/my app;1.log"))
		);

		assertEquals(
			Set.of("/opt/metricshub/logs/a.log", "/opt/metricshub/logs/my app;1.log"),
			resolve(DeviceKind.LINUX, LINUX_ABSOLUTE_PATH)
		);

		// Like find -name: case-sensitive, and a wildcard matches dot-prefixed names
		final String mask = fileMask("/opt/metricshub/logs");
		assertListed(mask, "a.log", ".hidden.log", "my app;1.log", ".log", "multi\nline.log");
		assertNotListed(mask, "a.LOG", "a.log.1", "a.txt", "log", "a.log\n");
		verify(sshClient, never()).listSubdirectories(anyString(), anyString());
		verifyNoCommandRun();
	}

	@Test
	void list_literalFileNameAndWholeDirectory() throws Exception {
		resolve(DeviceKind.LINUX, "/opt/metricshub/logs/app.log", "/var/log/", "/var/tmp/*");

		final String literal = fileMask("/opt/metricshub/logs");
		assertListed(literal, "app.log");
		assertNotListed(literal, "APP.LOG", "xapp.log", "app.logx", "app_log");
		assertListed(fileMask("/var/log"), "messages", ".hidden", "a;b");
		assertListed(fileMask("/var/tmp"), "x");
		verify(sshClient, never()).listSubdirectories(anyString(), anyString());
	}

	@Test
	void list_walksWildcardDirectorySegments() throws Exception {
		// The directory that cannot be listed comes first: its siblings must still be scanned
		when(sshClient.listSubdirectories(eq("/opt/autosys"), anyString())).thenReturn(
			List.of("/opt/autosys/autouser03", "/opt/autosys/autouser01", "/opt/autosys/autouser02")
		);
		when(sshClient.listFiles(eq("/opt/autosys/autouser01/out"), anyString(), eq(1))).thenReturn(
			List.of(entry("/opt/autosys/autouser01/out/event_demon.PE2"))
		);
		when(sshClient.listFiles(eq("/opt/autosys/autouser02/out"), anyString(), eq(1))).thenReturn(
			List.of(entry("/opt/autosys/autouser02/out/event_demon_XPE2"))
		);
		// A matched directory without "out", or one that cannot be read, is skipped
		when(sshClient.listFiles(eq("/opt/autosys/autouser03/out"), anyString(), eq(1))).thenThrow(
			mock(SFTPException.class)
		);

		assertEquals(
			Set.of("/opt/autosys/autouser01/out/event_demon.PE2", "/opt/autosys/autouser02/out/event_demon_XPE2"),
			resolve(DeviceKind.LINUX, "/opt/autosys/autouser*/out/event_demon*PE2")
		);

		final String directories = directoryMask("/opt/autosys");
		assertListed(directories, "autouser01", "autouser");
		assertNotListed(directories, "Autouser01", "xautouser01", ".autouser01");
		final String files = fileMask("/opt/autosys/autouser01/out");
		assertListed(files, "event_demon.PE2", "event_demonPE2");
		assertNotListed(files, "event_demon.pe2", "event_demon.PE2.old");
		verifyNoCommandRun();
	}

	@Test
	void list_walksTheRootAndConsecutiveWildcardSegments() throws Exception {
		when(sshClient.listSubdirectories(eq("/"), anyString())).thenReturn(List.of("/opt", "/opt2"));
		when(sshClient.listSubdirectories(eq("/opt"), anyString())).thenReturn(List.of("/opt/node1"));
		when(sshClient.listSubdirectories(eq("/opt2"), anyString())).thenReturn(List.of());
		when(sshClient.listFiles(eq("/opt/node1"), anyString(), eq(1))).thenReturn(List.of(entry("/opt/node1/x.log")));

		assertEquals(Set.of("/opt/node1/x.log"), resolve(DeviceKind.LINUX, "/opt*/node?/"));

		assertListed(directoryMask("/"), "opt", "opt2");
		final String node = directoryMask("/opt");
		assertListed(node, "node1");
		assertNotListed(node, "node12", "node");
		assertListed(fileMask("/opt/node1"), "x.log", ".x");
	}

	@Test
	void list_wildcardDirectorySegmentsSkipHiddenDirectoriesLikeAShellGlob() throws Exception {
		resolve(DeviceKind.LINUX, "/opt/*/app.log", "/srv/.node*/app.log", "/data/?ode/app.log");

		final String any = directoryMask("/opt");
		assertListed(any, "node", "a.b");
		assertNotListed(any, ".git", ".", "..");
		final String dotted = directoryMask("/srv");
		assertListed(dotted, ".node1", ".node");
		assertNotListed(dotted, "node1");
		final String question = directoryMask("/data");
		assertListed(question, "node");
		assertNotListed(question, ".ode");
	}

	@Test
	void list_takesSpecialCharactersLiterally() throws Exception {
		when(sshClient.listSubdirectories(eq("/opt/my app/it's/$x/\"q\""), anyString())).thenReturn(
			List.of("/opt/my app/it's/$x/\"q\"/node1")
		);
		when(sshClient.listSubdirectories(eq("/apps"), anyString())).thenReturn(List.of("/apps/node1"));
		when(sshClient.listFiles(eq("/apps/node1/[prod]"), anyString(), eq(1))).thenReturn(
			List.of(entry("/apps/node1/[prod]/app.log"))
		);

		assertEquals(
			Set.of("/apps/node1/[prod]/app.log"),
			resolve(
				DeviceKind.LINUX,
				"/opt/my app/it's/$x/\"q\"/node*/app?.log",
				"/apps/node*/[prod]/app.log",
				"/opt/logs/app[1].log",
				"/opt/logs2/a\\b*.log",
				"/opt/$x/`q`/$(touch pwned)*.log"
			)
		);

		final String question = fileMask("/opt/my app/it's/$x/\"q\"/node1");
		assertListed(question, "app1.log", "app$.log");
		assertNotListed(question, "app12.log", "app.log");
		assertListed(fileMask("/apps/node1/[prod]"), "app.log");
		final String brackets = fileMask("/opt/logs");
		assertListed(brackets, "app[1].log");
		assertNotListed(brackets, "app1.log");
		final String backslash = fileMask("/opt/logs2");
		assertListed(backslash, "a\\b.log", "a\\bc.log");
		assertNotListed(backslash, "ab.log");
		final String substitution = fileMask("/opt/$x/`q`");
		assertListed(substitution, "$(touch pwned).log", "$(touch pwned)1.log");
		assertNotListed(substitution, "pwned.log");
		verifyNoCommandRun();
	}

	@Test
	void list_windowsPathsGoToTheSftpSubsystemAsSlashDrivePaths() throws Exception {
		when(sshClient.listFiles(eq("/C:/Program Files/MetricsHub/logs"), anyString(), eq(1))).thenReturn(
			List.of(entry("/C:/Program Files/MetricsHub/logs/test.log"))
		);
		when(sshClient.listSubdirectories(eq("/D:/Autosys_waae"), anyString())).thenReturn(
			List.of("/D:/Autosys_waae/AutoUser1")
		);
		when(sshClient.listFiles(eq("/D:/Autosys_waae/AutoUser1/out"), anyString(), eq(1))).thenReturn(
			List.of(entry("/D:/Autosys_waae/AutoUser1/out/event_demon_PE2"))
		);
		// A UNC path keeps its double slash: ///server/share is rejected by the Windows OpenSSH SFTP subsystem
		when(sshClient.listFiles(eq("//server/share/logs"), anyString(), eq(1))).thenReturn(
			List.of(entry("//server/share/logs/unc.log"))
		);

		assertEquals(
			Set.of(
				"C:\\Program Files\\MetricsHub\\logs\\test.log",
				"D:\\Autosys_waae\\AutoUser1\\out\\event_demon_PE2",
				"\\\\server\\share\\logs\\unc.log"
			),
			resolve(
				DeviceKind.WINDOWS,
				WINDOWS_ABSOLUTE_PATH,
				"D:\\Autosys_waae\\autouser*\\out\\event_demon*PE2",
				"C:\\*.log",
				"E:\\data\\*\\x.log",
				"\\\\server\\share\\logs\\*.log"
			)
		);

		// Windows names ignore case, and a wildcard matches dot-prefixed names
		assertListed(fileMask("/C:/Program Files/MetricsHub/logs"), "test.log", "TEST.LOG", ".hidden.log");
		assertListed(directoryMask("/D:/Autosys_waae"), "AutoUser1", "autouser");
		assertListed(directoryMask("/E:/data"), ".git", "node");
		assertListed(fileMask("/C:/"), "setup.log");
		verifyNoCommandRun();
	}

	@Test
	void list_skipsInvalidPatternsAndRootsThatCannotBeListed() throws Exception {
		when(sshClient.listFiles(eq("/missing"), anyString(), eq(1))).thenThrow(new IOException("No such file"));
		when(sshClient.listFiles(eq("/opt"), anyString(), eq(1))).thenReturn(List.of(entry("/opt/a.log")));

		assertEquals(Set.of("/opt/a.log"), resolve(DeviceKind.LINUX, "/missing/*.log", "relative/path.log", "/opt/*.log"));
		verify(sshClient, times(2)).listFiles(anyString(), anyString(), eq(1));
		// The invalid pattern sends nothing; the root that cannot be listed is a failed request
		assertEquals(sshCounts(1, 0, 1), requestStats.snapshot());
	}

	@Test
	void list_recordsTheSubdirectoriesThatCannotBeListed() throws Exception {
		when(sshClient.listSubdirectories(eq("/data"), anyString())).thenReturn(List.of("/data/a", "/data/b"));
		when(sshClient.listFiles(eq("/data/a"), anyString(), eq(1))).thenThrow(mock(SFTPException.class));
		when(sshClient.listFiles(eq("/data/b"), anyString(), eq(1))).thenReturn(List.of(entry("/data/b/x.log")));

		// The directory the host refuses to list is skipped, and its request completed
		assertEquals(Set.of("/data/b/x.log"), resolve(DeviceKind.LINUX, "/data/*/*.log"));
		assertEquals(sshCounts(3, 0, 0), requestStats.snapshot());
	}

	@Test
	void list_windowsLiteralFileNameKeepsItsConfiguredCase() throws Exception {
		// The host reports the name as stored on disk
		when(sshClient.listFiles(eq("/C:/Logs"), anyString(), eq(1))).thenReturn(
			List.of(new SshClient.FileEntry("/C:/Logs/app.log", 42, 1))
		);

		// Like Get-Item and the local resolver: the configured path is kept, so the single path output and the
		// cursor key do not depend on the case on disk
		assertEquals(Set.of("C:\\Logs\\App.LOG"), resolve(DeviceKind.WINDOWS, "C:\\Logs\\App.LOG"));
		assertListed(fileMask("/C:/Logs"), "app.log");
	}

	@Test
	void list_matchesCharactersOutsideTheBmpAndFoldsUnicodeCaseOnWindows() throws Exception {
		resolve(DeviceKind.LINUX, "/data/x😀.log", "/data2/?.log", "/data3/𠀀*/a.log");

		assertListed(fileMask("/data"), "x😀.log");
		assertNotListed(fileMask("/data"), "x.log", "x😁.log");
		// '?' is one character, even outside the BMP
		assertListed(fileMask("/data2"), "😀.log", "a.log");
		assertNotListed(fileMask("/data2"), "😀😀.log");
		assertListed(directoryMask("/data3"), "𠀀1");

		resolve(DeviceKind.WINDOWS, "C:\\journaux\\été*.log");
		assertListed(fileMask("/C:/journaux"), "été1.log", "ÉTÉ1.LOG");
	}

	@Test
	void readRecordsTimeoutsAndKeepsThrowing() throws IOException {
		when(sshClient.readBytes("/a.log", 0, 5)).thenThrow(new SocketTimeoutException("Read timed out"));

		assertThrows(SocketTimeoutException.class, () -> transport(DeviceKind.LINUX).read("/a.log", 0, 5));
		assertEquals(sshCounts(0, 1, 0), requestStats.snapshot());
	}

	@Test
	@SuppressWarnings("resource") // The transport wraps a mock: there is nothing to close
	void withoutRequestStatsNothingIsRecorded() throws IOException {
		final SftpFileTransport transport = new SftpFileTransport(sshClient, sshConfiguration(), DeviceKind.LINUX, null);
		when(sshClient.readBytes("/a.log", 0, 5)).thenReturn(new SshClient.ReadResult(new byte[0], 0));
		doThrow(new IOException("refused")).when(sshClient).connect(anyInt(), anyInt());

		assertTrue(transport.read("/a.log", 0, 5).isPresent());
		assertFalse(transport.connectSshClient());
	}

	@Test
	void connectOnAnInterruptedThreadConnectsNothing() throws IOException {
		final SftpFileTransport transport = transport(DeviceKind.LINUX);

		// An earlier deadline of the job interrupted the thread
		Thread.currentThread().interrupt();
		try {
			assertFalse(transport.connectSshClient());
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
		}

		verify(sshClient, never()).connect(anyInt(), anyInt());
		assertTrue(requestStats.snapshot().isEmpty());
	}

	@Test
	void requestOnAnInterruptedThreadSendsNothing() throws IOException {
		final SftpFileTransport transport = transport(DeviceKind.LINUX);

		// An earlier deadline of the job interrupted the thread
		Thread.currentThread().interrupt();
		try {
			assertThrows(InterruptedIOException.class, () -> transport.read("/a.log", 0, 5));
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
		}

		verify(sshClient, never()).readBytes(anyString(), anyLong(), anyInt());
		assertTrue(requestStats.snapshot().isEmpty());
	}

	/**
	 * Waits for the latch and swallows the interrupts, like sshlib.
	 */
	private static void awaitUninterruptibly(final CountDownLatch latch) {
		while (latch.getCount() > 0) {
			try {
				latch.await();
			} catch (InterruptedException e) {
				// Swallowed
			}
		}
	}

	@Test
	void interruptedReadReturnsAtOnce() throws Exception {
		final SftpFileTransport transport = transport(DeviceKind.LINUX);
		final CountDownLatch reading = new CountDownLatch(1);
		final CountDownLatch end = new CountDownLatch(1);
		when(sshClient.readBytes("/a.log", 10L, 10)).thenAnswer(_ -> {
			reading.countDown();
			awaitUninterruptibly(end);
			return new SshClient.ReadResult(new byte[0], 20);
		});
		doAnswer(_ -> {
			awaitUninterruptibly(end);
			return null;
		}).when(sshClient).close();

		// The engine interrupts the job when its deadline expires, while the file is read
		final Thread caller = Thread.currentThread();
		final Thread deadline = new Thread(() -> {
			try {
				reading.await();
				Thread.sleep(100);
				caller.interrupt();
				// A caller that stays blocked in the read must fail the test, not hang it
				end.await(5, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				// Not reached
			}
			end.countDown();
		});
		deadline.start();
		final long start = System.nanoTime();
		try {
			assertThrows(InterruptedIOException.class, () -> transport.read("/a.log", 10, 10));
			final long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
			assertTrue(elapsedMillis < 1000, () -> "Returned after " + elapsedMillis + " ms");
			assertTrue(Thread.currentThread().isInterrupted());

			// Any later request of the interrupted caller is refused
			assertThrows(InterruptedIOException.class, () -> transport.read("/b.log", 0, 10));

			// The close waits behind the read: the interrupted caller does not
			final long closing = System.nanoTime();
			transport.close();
			final long closeMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - closing);
			assertTrue(closeMillis < 1000, () -> "Closed after " + closeMillis + " ms");
		} finally {
			Thread.interrupted();
			end.countDown();
			deadline.join(TimeUnit.SECONDS.toMillis(10));
		}

		verify(sshClient, never()).readBytes(eq("/b.log"), anyLong(), anyInt());
		verify(sshClient, timeout(5000)).close();
		// The read cut short is one timeout, nothing was sent afterwards
		assertEquals(sshCounts(0, 1, 0), requestStats.snapshot());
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
	void listFilesSinceLastPollKeepsTheFilesOfTheMarksSecondNotListedYet() throws IOException {
		final ListFilesSource source = ListFilesSource.builder()
			.key("${source::changes}")
			.path(new LinkedHashSet<>(List.of("/drop/*")))
			.modifiedSince(ListFilesSource.LAST_POLL)
			.build();
		final ConnectorNamespace namespace = new ConnectorNamespace();
		final SftpFileTransport transport = transport(DeviceKind.LINUX);
		when(sshClient.listFiles(eq("/drop"), anyString(), eq(1))).thenReturn(
			List.of(entry("/drop/a.csv", 100, 1, 0100644))
		)
			.thenReturn(
				List.of(
					entry("/drop/old.csv", 98, 1, 0100644),
					entry("/drop/a.csv", 100, 1, 0100644),
					entry("/drop/b.csv", 100, 1, 0100644)
				)
			);

		// First poll: the mark; then the files at or after it less the duration of the listing (at least one second, the
		// resolution of mtime), except a.csv already seen with the same mtime and size
		assertEquals(
			List.of(),
			FileSourceRunner.listFilesSinceLastPoll(
				source,
				transport,
				DeviceKind.LINUX,
				namespace,
				6_000_000,
				6_000_000,
				HOSTNAME
			).getTable()
		);
		assertEquals(
			List.of("/drop/b.csv"),
			FileSourceRunner.listFilesSinceLastPoll(
				source,
				transport,
				DeviceKind.LINUX,
				namespace,
				6_060_000,
				6_060_000,
				HOSTNAME
			).getTable().stream().map(row -> row.get(0)).toList()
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

		final SftpFileTransport transport = transport(DeviceKind.WINDOWS);
		final ReadResult read = transport.read("C:\\logs\\a.log", 10, 5).orElseThrow();
		assertArrayEquals(bytes, read.bytes());
		assertEquals(100, read.size());
		assertEquals(Optional.empty(), transport.read("C:\\logs\\gone.log", 0, 5));
		assertEquals(2, completedRequests());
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
	void openConnectsAndAuthenticates() throws IOException {
		when(sshClient.authenticate(eq("user"), any(char[].class))).thenReturn(true);
		when(sshClient.listFiles(eq("/logs"), anyString(), eq(1))).thenReturn(List.of(entry("/logs/a.log", 1, 2, 0100444)));

		try (SftpFileTransport transport = SftpFileTransport.open(sshClient, telemetryManager())) {
			assertEquals(DeviceKind.LINUX, transport.hostType());
			assertEquals(
				List.of(new FileEntry("/logs/a.log", "a.log", 10, 1L, 2L, null, true)),
				transport.list(new FileQuery(FileHelper.parsePathPattern("/logs/*.log", DeviceKind.LINUX), false, 1, null))
			);
			verify(sshClient, never()).close();
		}
		verify(sshClient).close();
	}

	@Test
	void openFailsWhenTheConnectionFails() throws IOException {
		final TelemetryManager telemetryManager = telemetryManager();

		// The authentication fails
		assertEquals(
			"No SSH connection to " + HOSTNAME + ".",
			assertThrows(IOException.class, () -> SftpFileTransport.open(sshClient, telemetryManager)).getMessage()
		);
		verify(sshClient).close();

		doThrow(new SocketTimeoutException("The connect() operation on the socket timed out.")).when(sshClient)
			.connect(anyInt(), anyInt());
		assertThrows(IOException.class, () -> SftpFileTransport.open(sshClient, telemetryManager));
		doThrow(new IOException("There was a problem while connecting to hostname:22")).when(sshClient)
			.connect(anyInt(), anyInt());
		assertThrows(IOException.class, () -> SftpFileTransport.open(sshClient, telemetryManager));

		// No authentication follows a connection that failed
		verify(sshClient).authenticate(anyString(), any(char[].class));
		verify(sshClient, times(3)).close();
		assertEquals(sshCounts(0, 1, 2), telemetryManager.getRequestStats().snapshot());

		// No SSH configuration
		telemetryManager.getHostConfiguration().setConfigurations(Map.of());
		assertThrows(IOException.class, () -> SftpFileTransport.open(sshClient, telemetryManager));
		verify(sshClient, times(4)).close();
	}
}
