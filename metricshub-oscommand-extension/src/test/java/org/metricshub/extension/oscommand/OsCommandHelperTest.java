package org.metricshub.extension.oscommand;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.WINDOWS_NEW_LINE;
import static org.metricshub.engine.strategy.utils.OsCommandHelper.TEMP_FILE_CREATOR;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.FilenameFilter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.common.exception.ClientRuntimeException;
import org.metricshub.engine.common.exception.ControlledSshException;
import org.metricshub.engine.common.exception.NoCredentialProvidedException;
import org.metricshub.engine.common.helpers.StringHelper;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.common.EmbeddedFile;
import org.metricshub.engine.strategy.utils.EmbeddedFileHelper;
import org.metricshub.engine.strategy.utils.OsCommandHelper;
import org.metricshub.engine.strategy.utils.OsCommandResult;
import org.metricshub.engine.strategy.utils.SudoInformation;
import org.metricshub.engine.telemetry.SshSemaphoreFactory;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class OsCommandHelperTest {

	private static final Map<Integer, EmbeddedFile> EMPTY_EMBEDDED_FILE_MAP = Collections.emptyMap();
	private static Map<Integer, EmbeddedFile> commandLineEmbeddedFiles;

	/****************************************/

	public static final String USERNAME = "testUser";
	public static final String PASSWORD = "testPassword";
	public static final String EMPTY = "";
	public static final String SINGLE_SPACE = " ";
	public static final String CMD = "cmd";
	public static final String ID = "id";
	public static final String BAT = "bat";
	public static final String ECHO_OS = "ECHO %OS%";
	public static final String ARCCONF_PATH = "/[opt|usr]/StorMan/arcconf";
	public static final String PWD_COMMAND = "pwd";
	public static final String AGENT_REV_RESULT = "Agent Rev:";
	public static final String NAVISECCLI_COMMAND = "${sudo::naviseccli} -User %{USERNAME} -Password %{PASSWORD} -Address %{HOSTNAME} -Scope 1 getagent";
	public static final String ECHO_HELLO_WORLD = "echo Hello World";
	public static final String WINDOWS_NT_HELLO_WORLD = "Windows_NT\nHello World";
	public static final String END_OF_LINE = "\n";
	public static final String TEXT = "text";
	public static final String KEY = "key";
	public static final String PAUSE = "PAUSE";
	public static final String NAVISECCLI_CAMEL_CASE = "NaviSecCli";
	public static final String SLEEP_5 = "sleep 5";
	public static final String ECHO_TEST_UPPER_CASE = "ECHO Test";
	public static final String ECHO_TEST_LOWER_CASE = "echo Test";
	public static final String TEST_RESULT = "Test";
	public static final String HARD_DRIVE = "Hard drive";

	// Embedded files
	public static final String AWK_EMBEDDED_CONTENT_SUDO_MACROS = "# Awk (or nawk)\n" +
		"if [ -f /usr/xpg4/bin/awk ]; then\n" +
		"	AWK=\"/usr/xpg4/bin/awk\";\n" +
		"elif [ -f /usr/bin/nawk ]; then\n" +
		"	AWK=\"/usr/bin/nawk\";\n" +
		"else\n" +
		"	AWK=\"awk\";\n" +
		"fi\n" +
		"if [ -f /opt/StorMan/arcconf ]; then\n" +
		"       STORMAN=\"/opt/StorMan\";\n" +
		"elif [ -f /usr/StorMan/arcconf ]; then\n" +
		"       STORMAN=\"/usr/StorMan\";\n" +
		"else\n" +
		"	echo No Storman Installed; exit;\n" +
		"fi\n" +
		"DEVICES=`${sudo::$STORMAN/arcconf} getversion | $AWK '($1 ~ /Controller/ && $2 ~ /#[0-9]/) {controller=$2;gsub(/#/,\"\",controller);print(controller)}'`\n" +
		"for CTRL in $DEVICES\n" +
		"                do\n" +
		"                echo MSHWController $CTRL\n" +
		"                ${sudo::$STORMAN/arcconf} getconfig $CTRL PD\n" +
		"                done";
	public static final String AWK_EMBEDDED_CONTENT_SUDO = "# Awk (or nawk)\n" +
		"if [ -f /usr/xpg4/bin/awk ]; then\n" +
		"	AWK=\"/usr/xpg4/bin/awk\";\n" +
		"elif [ -f /usr/bin/nawk ]; then\n" +
		"	AWK=\"/usr/bin/nawk\";\n" +
		"else\n" +
		"	AWK=\"awk\";\n" +
		"fi\n" +
		"if [ -f /opt/StorMan/arcconf ]; then\n" +
		"       STORMAN=\"/opt/StorMan\";\n" +
		"elif [ -f /usr/StorMan/arcconf ]; then\n" +
		"       STORMAN=\"/usr/StorMan\";\n" +
		"else\n" +
		"	echo No Storman Installed; exit;\n" +
		"fi\n" +
		"DEVICES=`sudo $STORMAN/arcconf getversion | $AWK '($1 ~ /Controller/ && $2 ~ /#[0-9]/) {controller=$2;gsub(/#/,\"\",controller);print(controller)}'`\n" +
		"for CTRL in $DEVICES\n" +
		"                do\n" +
		"                echo MSHWController $CTRL\n" +
		"                sudo $STORMAN/arcconf getconfig $CTRL PD\n" +
		"                done";
	public static final String SH_EMBEDDED_FILE_1 = "/bin/sh ${file::1}";
	public static final Integer EMBEDDED_FILE_1_REF = 1;
	public static final Integer EMBEDDED_FILE_2_REF = 2;
	public static final String EMBEDDED_FILE_1_COPY_COMMAND_LINE = "copy ${file::1} ${file::1}.bat > NUL & ${file::1}.bat %{USERNAME} %{PASSWORD} %{HOSTNAME} & del /F /Q ${file::1}.bat & del /F /Q ${file::2}.bat ";
	public static final String NO_PASSWORD_COMMAND = "naviseccli -User testUser -Password ******** -Address host -Scope 1 getagent";
	public static final String CLEAR_PASSWORD_COMMAND = "naviseccli -User testUser -Password pwd -Address host -Scope 1 getagent";
	public static final String COMMAND_TO_UPDATE = "copy ${file::2} ${file::2}.bat > NUL" +
		" & ${file::1}" +
		" & ${file::2}.bat" +
		" & del /F /Q ${file::1}" +
		" & del /F /Q ${file::2}.bat";
	public static final String SEN_EMBEDDED_0001_PATH = "/tmp/metricshub_embedded_0001";
	public static final String SH_SEN_EMBEDDED_0001_PATH = "/bin/sh /tmp/metricshub_embedded_0001";
	public static final String EMBEDDED_TEMP_FILE_PREFIX = "metricshub_embedded_";
	public static final String AWK_FILE_EXTENSION = "\\w+\\.awk";
	public static final String AWK_FILE_NAME = "script.awk";
	public static final String AWK_SCRIPT_BASE_NAME = "script";

	// Host information
	public static final String HOST = "host";
	public static final String HOSTNAME = "hostname";

	public static final String SUDO_KEYWORD = "sudo";

	public static final String ERROR_IN_FILE1 = "error in file1";
	public static final String WMI_EXCEPTION_OTHER_MESSAGE = "other";

	public static final String RESULT = "result";

	public static final int PORT = 2222;

	/****************************************/

	@TempDir
	static File tempDir;

	static BiFunction<String, String, File> jUnitTempFileCreator;

	/**
	 * Setup unit tests.
	 */
	@BeforeAll
	static void setup() {
		// Initialize temporary file creator for JUnit tests.
		jUnitTempFileCreator = (name, extension) -> {
			try {
				return File.createTempFile(EMBEDDED_TEMP_FILE_PREFIX + name, extension, tempDir);
			} catch (IOException e) {
				throw new OsCommandService.TempFileCreationException(e);
			}
		};
		commandLineEmbeddedFiles = new HashMap<>();
	}

	@BeforeEach
	void clearEmbeddedFiles() {
		commandLineEmbeddedFiles.clear();
	}

	/**
	 * Retrieve temporary embedded files using the {@link FilenameFilter}.
	 *
	 * @return Array of {@link File} instances
	 */
	private static File[] getTempEmbeddedFiles() {
		return tempDir.listFiles((_, fileName) -> fileName.startsWith(EMBEDDED_TEMP_FILE_PREFIX));
	}

	/**
	 * Assert that temporary embedded files are removed correctly.
	 */
	private static void checkNoTempEmbeddedFileExist() {
		assertEquals(0, getTempEmbeddedFiles().length);
	}

	@Test
	void testCreateOsCommandEmbeddedFiles() throws Exception {
		checkNoTempEmbeddedFileExist();

		assertThrows(
			IllegalArgumentException.class,
			() -> OsCommandHelper.createOsCommandEmbeddedFiles(
				null,
				null,
				EMPTY_EMBEDDED_FILE_MAP,
				jUnitTempFileCreator,
				NEW_LINE
			)
		);

		// Embedded files are referenced in the command line but cannot be found
		assertThrows(
			IllegalStateException.class,
			() -> OsCommandHelper.createOsCommandEmbeddedFiles(
				EMBEDDED_FILE_1_COPY_COMMAND_LINE,
				null,
				EMPTY_EMBEDDED_FILE_MAP,
				jUnitTempFileCreator,
				NEW_LINE
			)
		);

		assertEquals(
			Collections.emptyMap(),
			OsCommandHelper.createOsCommandEmbeddedFiles(CMD, null, EMPTY_EMBEDDED_FILE_MAP, jUnitTempFileCreator, NEW_LINE)
		);

		// case embeddedFile not found
		commandLineEmbeddedFiles.put(EMBEDDED_FILE_1_REF, new EmbeddedFile());
		assertThrows(
			IllegalStateException.class,
			() -> OsCommandHelper.createOsCommandEmbeddedFiles(
				EMBEDDED_FILE_1_COPY_COMMAND_LINE,
				null,
				commandLineEmbeddedFiles,
				jUnitTempFileCreator,
				NEW_LINE
			)
		);

		// case embeddedFile content null
		assertThrows(
			IllegalStateException.class,
			() -> OsCommandHelper.createOsCommandEmbeddedFiles(
				EMBEDDED_FILE_1_COPY_COMMAND_LINE,
				null,
				commandLineEmbeddedFiles,
				jUnitTempFileCreator,
				NEW_LINE
			)
		);

		checkNoTempEmbeddedFileExist();

		// case IOException in temp file creation
		try (final MockedStatic<OsCommandHelper> mockedOsCommandHelper = mockStatic(OsCommandHelper.class)) {
			commandLineEmbeddedFiles.put(EMBEDDED_FILE_1_REF, new EmbeddedFile(ECHO_OS.getBytes(), BAT, EMBEDDED_FILE_1_REF));
			commandLineEmbeddedFiles.put(
				EMBEDDED_FILE_2_REF,
				new EmbeddedFile(ECHO_HELLO_WORLD.getBytes(), null, EMBEDDED_FILE_2_REF)
			);

			mockedOsCommandHelper.when(
				() -> OsCommandHelper.createTempFileWithEmbeddedFileContent(any(EmbeddedFile.class), isNull(), any(), any())
			).thenThrow(IOException.class);

			mockedOsCommandHelper.when(
				() -> OsCommandHelper.createOsCommandEmbeddedFiles(
					EMBEDDED_FILE_1_COPY_COMMAND_LINE,
					null,
					commandLineEmbeddedFiles,
					jUnitTempFileCreator,
					NEW_LINE
				)
			).thenCallRealMethod();

			assertThrows(
				IOException.class,
				() -> OsCommandHelper.createOsCommandEmbeddedFiles(
					EMBEDDED_FILE_1_COPY_COMMAND_LINE,
					null,
					commandLineEmbeddedFiles,
					jUnitTempFileCreator,
					NEW_LINE
				)
			);
		}

		// case OK
		{
			checkNoTempEmbeddedFileExist();

			commandLineEmbeddedFiles.put(
				EMBEDDED_FILE_2_REF,
				new EmbeddedFile(AWK_EMBEDDED_CONTENT_SUDO_MACROS.getBytes(), AWK_FILE_NAME, EMBEDDED_FILE_2_REF)
			);

			final Map<String, File> embeddedTempFiles = OsCommandHelper.createOsCommandEmbeddedFiles(
				EMBEDDED_FILE_1_COPY_COMMAND_LINE,
				new SudoInformation(true, Set.of(ARCCONF_PATH), SudoInformation.SUDO),
				commandLineEmbeddedFiles,
				jUnitTempFileCreator,
				NEW_LINE
			);

			assertEquals(2, embeddedTempFiles.size());

			{
				final File file = embeddedTempFiles.get(String.format("${file::%d}", EMBEDDED_FILE_1_REF));
				assertNotNull(file);
				assertTrue(file.exists());
				assertTrue(file.getName().matches(EMBEDDED_TEMP_FILE_PREFIX + BAT + "\\w+"));
				assertEquals(
					ECHO_OS,
					Files.readAllLines(Paths.get(file.getAbsolutePath())).stream().collect(Collectors.joining())
				);
				file.delete();
			}
			{
				final File file = embeddedTempFiles.get(String.format("${file::%d}", EMBEDDED_FILE_2_REF));
				assertNotNull(file);
				assertTrue(file.exists());
				assertTrue(file.getName().matches(EMBEDDED_TEMP_FILE_PREFIX + AWK_SCRIPT_BASE_NAME + AWK_FILE_EXTENSION));
				assertEquals(
					AWK_EMBEDDED_CONTENT_SUDO.replace(END_OF_LINE, EMPTY),
					Files.readAllLines(Paths.get(file.getAbsolutePath())).stream().collect(Collectors.joining())
				);
				file.delete();
			}
		}
	}

	@Test
	void testReplaceSudo() {
		assertNull(OsCommandHelper.replaceSudo(null, null));
		final SudoInformation defaultSudoInformation = new SudoInformation(false, Set.of(), SudoInformation.SUDO);
		assertNull(OsCommandHelper.replaceSudo(null, defaultSudoInformation));

		assertEquals(EMPTY, OsCommandHelper.replaceSudo(EMPTY, null));
		assertEquals(EMPTY, OsCommandHelper.replaceSudo(EMPTY, defaultSudoInformation));
		assertEquals(SINGLE_SPACE, OsCommandHelper.replaceSudo(SINGLE_SPACE, null));
		assertEquals(SINGLE_SPACE, OsCommandHelper.replaceSudo(SINGLE_SPACE, defaultSudoInformation));

		assertEquals(TEXT, OsCommandHelper.replaceSudo(TEXT, null));
		assertEquals(TEXT, OsCommandHelper.replaceSudo(TEXT, defaultSudoInformation));

		final SudoInformation useSudoInformation = new SudoInformation(true, Set.of(), SudoInformation.SUDO);
		final SudoInformation useSudoKeyInformation = new SudoInformation(true, Set.of(KEY), SudoInformation.SUDO);

		// ${sudo::command} is the command, elevated when useSudoCommands lists it or a command with the same file name,
		// whatever the case of the macro. Other macros stay, and so does the former %{SUDO:command}, no longer replaced
		final String dollarForm = "${sudo::key} -u %{USERNAME}; ${SUDO::other} ${file::1}; ${sudo::/usr/bin/key}; ${sudo::/bin/other}; %{SUDO:key} key";
		assertEquals(
			"sudo key -u %{USERNAME}; other ${file::1}; sudo /usr/bin/key; /bin/other; %{SUDO:key} key",
			OsCommandHelper.replaceSudo(dollarForm, useSudoKeyInformation)
		);
		assertEquals(
			"pfexec key -u %{USERNAME}; other ${file::1}; pfexec /usr/bin/key; /bin/other; %{SUDO:key} key",
			OsCommandHelper.replaceSudo(dollarForm, new SudoInformation(true, Set.of("/usr/sbin/key"), "pfexec"))
		);

		// Without sudo, or without sudo for it, or on Windows: the command alone
		final String commandsAlone = "key -u %{USERNAME}; other ${file::1}; /usr/bin/key; /bin/other; %{SUDO:key} key";
		assertEquals(commandsAlone, OsCommandHelper.replaceSudo(dollarForm, useSudoInformation));
		assertEquals(commandsAlone, OsCommandHelper.replaceSudo(dollarForm, defaultSudoInformation));
		assertEquals(commandsAlone, OsCommandHelper.replaceSudo(dollarForm, null));

		// A null entry in useSudoCommands (an empty YAML list item) is ignored
		final Set<String> withNull = new HashSet<>(Arrays.asList(null, KEY));
		assertEquals(
			"sudo key -u; other",
			OsCommandHelper.replaceSudo(
				"${sudo::key} -u; ${sudo::other}",
				new SudoInformation(true, withNull, SudoInformation.SUDO)
			)
		);
	}

	@Test
	void testSudoInformation() {
		final String commands = "${sudo::ethtool} -i eth0; ${sudo::/usr/sbin/du} -s; ${sudo::ls}";
		final Set<String> connectorSudoCommands = Set.of("ethtool", "du");
		final OsCommandConfiguration useSudo = OsCommandConfiguration.builder().useSudo(true).sudoCommand("sudo").build();

		// Monitoring: useSudo alone elevates the commands the connector declares
		assertEquals(
			"sudo ethtool -i eth0; sudo /usr/sbin/du -s; ls",
			OsCommandHelper.replaceSudo(commands, OsCommandService.sudoInformation(useSudo, null, connectorSudoCommands))
		);
		// useSudoCommands overrides them
		final OsCommandConfiguration listed = OsCommandConfiguration.builder()
			.useSudo(true)
			.useSudoCommands(Set.of("ls"))
			.sudoCommand("sudo")
			.build();
		assertEquals(
			"ethtool -i eth0; /usr/sbin/du -s; sudo ls",
			OsCommandHelper.replaceSudo(commands, OsCommandService.sudoInformation(listed, null, connectorSudoCommands))
		);
		// Nothing without useSudo
		final OsCommandConfiguration noSudo = OsCommandConfiguration.builder().sudoCommand("sudo").build();
		final String plain = "ethtool -i eth0; /usr/sbin/du -s; ls";
		assertEquals(
			plain,
			OsCommandHelper.replaceSudo(commands, OsCommandService.sudoInformation(noSudo, null, connectorSudoCommands))
		);

		// A tool: neither list applies, the call elevates every command or none, and only on a host that enables sudo
		assertEquals(
			"sudo ethtool -i eth0; sudo /usr/sbin/du -s; sudo ls",
			OsCommandHelper.replaceSudo(commands, OsCommandService.sudoInformation(listed, true, connectorSudoCommands))
		);
		assertEquals(
			plain,
			OsCommandHelper.replaceSudo(commands, OsCommandService.sudoInformation(listed, false, connectorSudoCommands))
		);
		assertEquals(
			plain,
			OsCommandHelper.replaceSudo(commands, OsCommandService.sudoInformation(noSudo, true, connectorSudoCommands))
		);
	}

	@Test
	void testRunLocalCommandKO() throws Exception {
		final OsCommandService osCommandService = new OsCommandService();
		assertThrows(IllegalArgumentException.class, () -> osCommandService.runLocalCommand(null, 1, null));
		assertThrows(IllegalArgumentException.class, () -> osCommandService.runLocalCommand(CMD, -1, null));
		assertThrows(IllegalArgumentException.class, () -> osCommandService.runLocalCommand(CMD, 0, null));

		// Case IllegalStateException when the process cannot be created
		final ProcessBuilder processBuilderMock = mock(ProcessBuilder.class);
		final OsCommandService spyService = spy(new OsCommandService());
		doReturn(processBuilderMock).when(spyService).createProcessBuilder(CMD);
		when(processBuilderMock.start()).thenReturn(null);
		assertThrows(IllegalStateException.class, () -> spyService.runLocalCommand(CMD, 1, null));
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void testCreateProcessBuilderWindows() {
		final ProcessBuilder processBuilder = new OsCommandService().createProcessBuilder(CMD);
		assertNotNull(processBuilder);
		final List<String> command = processBuilder.command();
		assertNotNull(command.get(0));
		assertEquals("/C", command.get(1));
		assertEquals(CMD, command.get(2));
	}

	@Test
	@EnabledOnOs(OS.LINUX)
	void testCreateProcessBuilderLinux() {
		final ProcessBuilder processBuilder = new OsCommandService().createProcessBuilder(CMD);
		assertNotNull(processBuilder);
		final List<String> command = processBuilder.command();
		assertNotNull(command.get(0));
		assertEquals("-c", command.get(1));
		assertEquals(CMD, command.get(2));
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void testRunLocalCommandWindowsTimeout() throws Exception {
		assertThrows(TimeoutException.class, () -> new OsCommandService().runLocalCommand(PAUSE, 1, null));
	}

	@Test
	@EnabledOnOs(OS.LINUX)
	void testRunLocalCommandLinuxTimeout() throws Exception {
		assertThrows(TimeoutException.class, () -> new OsCommandService().runLocalCommand(SLEEP_5, 1, null));
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void testRunLocalCommandWindows() throws Exception {
		assertEquals(TEST_RESULT, new OsCommandService().runLocalCommand(ECHO_TEST_UPPER_CASE, 1, null));
	}

	@Test
	@EnabledOnOs(OS.LINUX)
	void testRunLocalCommandLinux() throws Exception {
		assertEquals(TEST_RESULT, new OsCommandService().runLocalCommand(ECHO_TEST_LOWER_CASE, 1, null));
	}

	@Test
	void testRunSshCommand() throws Exception {
		final SshConfiguration sshConfiguration = mock(SshConfiguration.class);
		final int timeout = 1000;
		final OsCommandService osCommandService = spy(new OsCommandService());
		// The static stub below is thread-local: run the command on this thread, not on the thread of the SSH I/O
		doAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get()).when(osCommandService)
			.runControlledSshCommand(any(), anyString(), anyInt());

		assertThrows(
			IllegalArgumentException.class,
			() -> osCommandService.runSshCommand(null, HOST, sshConfiguration, timeout, null, null, DeviceKind.LINUX)
		);
		assertThrows(
			IllegalArgumentException.class,
			() -> osCommandService.runSshCommand(CMD, null, sshConfiguration, timeout, null, null, DeviceKind.LINUX)
		);
		assertThrows(
			IllegalArgumentException.class,
			() -> osCommandService.runSshCommand(CMD, HOST, null, timeout, null, null, DeviceKind.LINUX)
		);
		assertThrows(
			IllegalArgumentException.class,
			() -> osCommandService.runSshCommand(CMD, HOST, sshConfiguration, -1, null, null, DeviceKind.LINUX)
		);
		assertThrows(
			IllegalArgumentException.class,
			() -> osCommandService.runSshCommand(CMD, HOST, sshConfiguration, 0, null, null, DeviceKind.LINUX)
		);

		try (
			final MockedStatic<OsCommandRequestExecutor> mockedClientsExecutor = mockStatic(OsCommandRequestExecutor.class)
		) {
			when(sshConfiguration.getUsername()).thenReturn(USERNAME);
			when(sshConfiguration.getPassword()).thenReturn(PASSWORD.toCharArray());
			when(sshConfiguration.getPort()).thenReturn(PORT);

			mockedClientsExecutor.when(
				() -> OsCommandRequestExecutor.runRemoteSshCommand(
					HOST,
					USERNAME,
					PASSWORD.toCharArray(),
					null,
					CMD,
					timeout,
					PORT,
					null,
					null,
					DeviceKind.LINUX
				)
			).thenReturn(RESULT);

			assertEquals(
				RESULT,
				osCommandService.runSshCommand(CMD, HOST, sshConfiguration, timeout, null, null, DeviceKind.LINUX)
			);
		}
	}

	@Test
	void testRunSshCommandPermitObtainedAfterTheInterruptSendsNothing() throws Exception {
		final SshConfiguration sshConfiguration = mock(SshConfiguration.class);
		final OsCommandService osCommandService = spy(new OsCommandService());
		// The caller is interrupted, then the worker obtains its permit: the race lost by the worker
		final AtomicReference<Supplier<?>> worker = new AtomicReference<>();
		doAnswer(invocation -> {
			worker.set(invocation.getArgument(0));
			throw new InterruptedException();
		}).when(osCommandService).runControlledSshCommand(any(), anyString(), anyInt());

		try (final MockedStatic<OsCommandRequestExecutor> requestExecutor = mockStatic(OsCommandRequestExecutor.class)) {
			// A bare InterruptedException: nothing was sent, so nothing is counted
			assertThrows(
				InterruptedException.class,
				() -> osCommandService.runSshCommand(CMD, HOST, sshConfiguration, 1000, null, null, DeviceKind.LINUX)
			);
			assertThrows(CancellationException.class, () -> worker.get().get());
			requestExecutor.verifyNoInteractions();
		}
	}

	@Test
	void testRunSshCommandInterruptedOnceSentIsCutShort() throws Exception {
		final SshConfiguration sshConfiguration = mock(SshConfiguration.class);
		final OsCommandService osCommandService = spy(new OsCommandService());
		// The worker sends the command, then the caller is interrupted: a request cut short
		doAnswer(invocation -> {
			((Supplier<?>) invocation.getArgument(0)).get();
			throw new InterruptedException();
		}).when(osCommandService).runControlledSshCommand(any(), anyString(), anyInt());

		try (final MockedStatic<OsCommandRequestExecutor> requestExecutor = mockStatic(OsCommandRequestExecutor.class)) {
			final ClientException exception = assertThrows(
				ClientException.class,
				() -> osCommandService.runSshCommand(CMD, HOST, sshConfiguration, 1000, null, null, DeviceKind.LINUX)
			);
			assertInstanceOf(InterruptedException.class, exception.getCause());
		}
	}

	@Test
	void testGetTimeout() {
		final OsCommandConfiguration osCommandConfig = new OsCommandConfiguration();
		osCommandConfig.setTimeout(2L);

		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder()
			.username(USERNAME)
			.password(PASSWORD.toCharArray())
			.build();
		sshConfiguration.setTimeout(4L);

		final OsCommandService osCommandService = new OsCommandService();
		assertEquals(1, osCommandService.getTimeout(1L, osCommandConfig, sshConfiguration, 5));
		assertEquals(2, osCommandService.getTimeout(null, osCommandConfig, sshConfiguration, 5));
		assertEquals(4, osCommandService.getTimeout(null, null, sshConfiguration, 5));
		assertEquals(5, osCommandService.getTimeout(null, null, null, 5));
		assertEquals(30, osCommandService.getTimeout(null, new OsCommandConfiguration(), sshConfiguration, 5));
		assertEquals(
			30,
			osCommandService.getTimeout(
				null,
				null,
				SshConfiguration.sshConfigurationBuilder().username(USERNAME).password(PASSWORD.toCharArray()).build(),
				5
			)
		);
	}

	@Test
	void testGetUsername() {
		final OsCommandService osCommandService = new OsCommandService();
		assertEquals(Optional.empty(), osCommandService.getUsername(null));
		assertEquals(Optional.empty(), osCommandService.getUsername(new OsCommandConfiguration()));
		assertEquals(
			Optional.empty(),
			osCommandService.getUsername(SshConfiguration.sshConfigurationBuilder().password(PASSWORD.toCharArray()).build())
		);

		assertEquals(
			Optional.of(USERNAME),
			osCommandService.getUsername(
				SshConfiguration.sshConfigurationBuilder().username(USERNAME).password(PASSWORD.toCharArray()).build()
			)
		);
	}

	@Test
	void testGetPassword() {
		final OsCommandService osCommandService = new OsCommandService();
		assertEquals(Optional.empty(), osCommandService.getPassword(null));
		assertEquals(Optional.empty(), osCommandService.getPassword(new OsCommandConfiguration()));
		assertEquals(
			Optional.empty(),
			osCommandService.getPassword(SshConfiguration.sshConfigurationBuilder().username(USERNAME).build())
		);

		char[] charArrayPassword = PASSWORD.toCharArray();

		assertEquals(
			Optional.of(charArrayPassword),
			osCommandService.getPassword(
				SshConfiguration.sshConfigurationBuilder().username(USERNAME).password(charArrayPassword).build()
			)
		);
	}

	@Test
	void testRunOsCommandCommandLineNull() {
		final TelemetryManager telemetryManager = TelemetryManager.builder().build();
		final Map<Integer, EmbeddedFile> connectorEmbeddedFiles = Map.of();
		assertThrows(
			IllegalArgumentException.class,
			() -> new OsCommandService().runOsCommand(
				null,
				telemetryManager,
				120L,
				false,
				false,
				connectorEmbeddedFiles,
				null
			)
		);
	}

	@Test
	void testRunOsCommandTelemetryManagerNull() {
		final Map<Integer, EmbeddedFile> connectorEmbeddedFiles = Map.of();
		assertThrows(
			IllegalArgumentException.class,
			() -> new OsCommandService().runOsCommand(CMD, null, 120L, false, false, connectorEmbeddedFiles, null)
		);
	}

	@Test
	void testRunOsCommandRemoteNoUser() {
		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder()
			.username(SINGLE_SPACE)
			.password(PWD_COMMAND.toCharArray())
			.build();

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId(ID)
			.hostname(HOST)
			.hostType(DeviceKind.WINDOWS)
			.configurations(Map.of(sshConfiguration.getClass(), sshConfiguration))
			.build();

		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		assertThrows(
			NoCredentialProvidedException.class,
			() -> new OsCommandService().runOsCommand(
				NAVISECCLI_COMMAND,
				telemetryManager,
				120L,
				false,
				false,
				Map.of(),
				null
			)
		);
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void testRunOsCommandWindowsError() {
		final Map<Integer, EmbeddedFile> connectorEmbeddedFiles = Map.of();
		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder()
			.username(USERNAME)
			.password(PWD_COMMAND.toCharArray())
			.build();

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId(ID)
			.hostname(HOST)
			.hostType(DeviceKind.WINDOWS)
			.configurations(Map.of(sshConfiguration.getClass(), sshConfiguration))
			.build();

		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		assertThrows(
			TimeoutException.class,
			() -> new OsCommandService().runOsCommand(PAUSE, telemetryManager, 1L, false, true, connectorEmbeddedFiles, null)
		);
	}

	@Test
	void testRunOsCommandRemoteWindowsEmbeddedFilesError() {
		final Map<Integer, EmbeddedFile> embeddedFiles = new HashMap<>();
		embeddedFiles.put(EMBEDDED_FILE_1_REF, new EmbeddedFile(ECHO_OS.getBytes(), BAT, EMBEDDED_FILE_1_REF));
		embeddedFiles.put(EMBEDDED_FILE_2_REF, new EmbeddedFile(ECHO_HELLO_WORLD.getBytes(), null, EMBEDDED_FILE_2_REF));

		final SshConfiguration osCommandConfiguration = new SshConfiguration();
		osCommandConfiguration.setUsername(USERNAME);
		osCommandConfiguration.setPassword(PWD_COMMAND.toCharArray());

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId(ID)
			.hostname(HOST)
			.hostType(DeviceKind.WINDOWS)
			.configurations(Map.of(osCommandConfiguration.getClass(), osCommandConfiguration))
			.build();

		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		try (
			final MockedStatic<OsCommandHelper> mockedOsCommandHelper = mockStatic(OsCommandHelper.class);
			final MockedStatic<EmbeddedFileHelper> mockedEmbeddedFileHelper = mockStatic(EmbeddedFileHelper.class)
		) {
			mockedEmbeddedFileHelper.when(() -> EmbeddedFileHelper.findEmbeddedFiles(anyString(), anyMap()))
				.thenReturn(commandLineEmbeddedFiles);

			mockedOsCommandHelper.when(
				() -> OsCommandHelper.createOsCommandEmbeddedFiles(
					COMMAND_TO_UPDATE,
					null,
					commandLineEmbeddedFiles,
					TEMP_FILE_CREATOR,
					WINDOWS_NEW_LINE
				)
			).thenThrow(new IOException(ERROR_IN_FILE1));

			assertThrows(
				IOException.class,
				() -> new OsCommandService().runOsCommand(
					COMMAND_TO_UPDATE,
					telemetryManager,
					120L,
					false,
					false,
					embeddedFiles,
					null
				)
			);
		}
	}

	@Test
	@EnabledOnOs(OS.LINUX)
	void testRunOsCommandLinuxError() {
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId(ID)
			.hostname(HOST)
			.hostType(DeviceKind.LINUX)
			.build();

		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		assertThrows(
			TimeoutException.class,
			() -> new OsCommandService().runOsCommand(SLEEP_5, telemetryManager, 1L, false, true, Map.of(), null)
		);
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void testRunOsCommandLocalWindows() throws Exception {
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId(ID)
			.hostname(HOST)
			.hostType(DeviceKind.WINDOWS)
			.build();

		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		final OsCommandResult expect = new OsCommandResult(TEST_RESULT, ECHO_TEST_UPPER_CASE);

		assertEquals(
			expect,
			new OsCommandService().runOsCommand(ECHO_TEST_UPPER_CASE, telemetryManager, 120L, false, true, Map.of(), null)
		);
	}

	@Test
	@EnabledOnOs(OS.LINUX)
	void testRunOsCommandLocalLinux() throws Exception {
		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder()
			.username(USERNAME)
			.password(PWD_COMMAND.toCharArray())
			.build();

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId(ID)
			.hostname(HOST)
			.hostType(DeviceKind.LINUX)
			.configurations(Map.of(sshConfiguration.getClass(), sshConfiguration))
			.build();

		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		final OsCommandResult expect = new OsCommandResult(TEST_RESULT, ECHO_TEST_LOWER_CASE);

		assertEquals(
			expect,
			new OsCommandService().runOsCommand(ECHO_TEST_LOWER_CASE, telemetryManager, 120L, false, true, Map.of(), null)
		);
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void testRunOsCommandRemoteExecutedLocallyWindows() throws Exception {
		final OsCommandResult expect = new OsCommandResult(TEST_RESULT, ECHO_TEST_UPPER_CASE);

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId(ID)
			.hostname(HOST)
			.hostType(DeviceKind.WINDOWS)
			.build();

		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		assertEquals(
			expect,
			new OsCommandService().runOsCommand(ECHO_TEST_UPPER_CASE, telemetryManager, 120L, true, false, Map.of(), null)
		);
	}

	@Test
	@EnabledOnOs(OS.LINUX)
	void testRunOsCommandRemoteExecutedLocallyLinux() throws Exception {
		final OsCommandResult expect = new OsCommandResult(TEST_RESULT, ECHO_TEST_LOWER_CASE);

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId(ID)
			.hostname(HOST)
			.hostType(DeviceKind.LINUX)
			.build();

		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		assertEquals(
			expect,
			new OsCommandService().runOsCommand(ECHO_TEST_LOWER_CASE, telemetryManager, 120L, true, false, Map.of(), null)
		);
	}

	@Test
	void testRunOsCommandRemoteLinuxOSCommandConfigNull() throws Exception {
		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder()
			.username(USERNAME)
			.password(PWD_COMMAND.toCharArray())
			.build();

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId(ID)
			.hostname(HOST)
			.hostType(DeviceKind.LINUX)
			.configurations(Map.of(sshConfiguration.getClass(), sshConfiguration))
			.build();

		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		final OsCommandService spyService = spy(new OsCommandService());
		doReturn(AGENT_REV_RESULT).when(spyService)
			.runSshCommand(
				CLEAR_PASSWORD_COMMAND,
				HOST,
				sshConfiguration,
				120,
				Collections.emptyList(),
				NO_PASSWORD_COMMAND,
				DeviceKind.LINUX
			);

		try (
			final MockedStatic<OsCommandHelper> mockedOsCommandHelper = mockStatic(OsCommandHelper.class);
			final MockedStatic<StringHelper> mockedStringHelper = mockStatic(StringHelper.class)
		) {
			mockedOsCommandHelper.when(() -> OsCommandHelper.replaceSudo(anyString(), isNull())).thenCallRealMethod();
			mockedStringHelper.when(() -> StringHelper.protectCaseInsensitiveRegex(anyString())).thenCallRealMethod();
			mockedOsCommandHelper.when(
				() -> OsCommandHelper.createOsCommandEmbeddedFiles(
					NAVISECCLI_COMMAND,
					null,
					commandLineEmbeddedFiles,
					TEMP_FILE_CREATOR,
					NEW_LINE
				)
			).thenCallRealMethod();

			final OsCommandResult expect = new OsCommandResult(AGENT_REV_RESULT, NO_PASSWORD_COMMAND);

			assertEquals(
				expect,
				spyService.runOsCommand(NAVISECCLI_COMMAND, telemetryManager, 120L, false, false, Map.of(), null)
			);
		}
	}

	@Test
	void testRunOsCommandRemoteLinuxNoSudo() throws Exception {
		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder()
			.username(USERNAME)
			.password(PWD_COMMAND.toCharArray())
			.build();

		final OsCommandConfiguration osCommandConfiguration = new OsCommandConfiguration();
		osCommandConfiguration.setUseSudoCommands(Collections.singleton(NAVISECCLI_CAMEL_CASE.toLowerCase()));

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId(ID)
			.hostname(HOST)
			.hostType(DeviceKind.LINUX)
			.configurations(
				Map.of(sshConfiguration.getClass(), sshConfiguration, osCommandConfiguration.getClass(), osCommandConfiguration)
			)
			.build();

		final SudoInformation sudoInformation = new SudoInformation(
			osCommandConfiguration.isUseSudo(),
			osCommandConfiguration.getUseSudoCommands(),
			osCommandConfiguration.getSudoCommand()
		);
		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		final OsCommandService spyService = spy(new OsCommandService());
		doReturn(AGENT_REV_RESULT).when(spyService)
			.runSshCommand(
				CLEAR_PASSWORD_COMMAND,
				HOST,
				sshConfiguration,
				120L,
				Collections.emptyList(),
				NO_PASSWORD_COMMAND,
				DeviceKind.LINUX
			);

		try (
			final MockedStatic<OsCommandHelper> mockedOsCommandHelper = mockStatic(OsCommandHelper.class);
			final MockedStatic<StringHelper> mockedStringHelper = mockStatic(StringHelper.class)
		) {
			mockedOsCommandHelper.when(() -> OsCommandHelper.replaceSudo(anyString(), eq(sudoInformation)))
				.thenCallRealMethod();
			mockedStringHelper.when(() -> StringHelper.protectCaseInsensitiveRegex(anyString())).thenCallRealMethod();
			mockedOsCommandHelper.when(
				() -> OsCommandHelper.createOsCommandEmbeddedFiles(
					NAVISECCLI_COMMAND,
					sudoInformation,
					commandLineEmbeddedFiles,
					TEMP_FILE_CREATOR,
					NEW_LINE
				)
			).thenCallRealMethod();

			final OsCommandResult expect = new OsCommandResult(AGENT_REV_RESULT, NO_PASSWORD_COMMAND);

			assertEquals(
				expect,
				spyService.runOsCommand(NAVISECCLI_COMMAND, telemetryManager, 120L, false, false, Map.of(), null)
			);
		}
	}

	@Test
	void testRunOsCommandRemoteLinuxNotInUseSudoCommands() throws Exception {
		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder()
			.username(USERNAME)
			.password(PWD_COMMAND.toCharArray())
			.build();

		final OsCommandConfiguration osCommandConfiguration = new OsCommandConfiguration();
		osCommandConfiguration.setUseSudo(true);
		osCommandConfiguration.setUseSudoCommands(Collections.singleton(WMI_EXCEPTION_OTHER_MESSAGE));

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId(ID)
			.hostname(HOST)
			.hostType(DeviceKind.LINUX)
			.configurations(
				Map.of(sshConfiguration.getClass(), sshConfiguration, osCommandConfiguration.getClass(), osCommandConfiguration)
			)
			.build();

		final SudoInformation sudoInformation = new SudoInformation(
			osCommandConfiguration.isUseSudo(),
			osCommandConfiguration.getUseSudoCommands(),
			osCommandConfiguration.getSudoCommand()
		);
		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		final OsCommandService spyService = spy(new OsCommandService());
		doReturn(AGENT_REV_RESULT).when(spyService)
			.runSshCommand(
				CLEAR_PASSWORD_COMMAND,
				HOST,
				sshConfiguration,
				120,
				Collections.emptyList(),
				NO_PASSWORD_COMMAND,
				DeviceKind.LINUX
			);

		try (
			final MockedStatic<OsCommandHelper> mockedOsCommandHelper = mockStatic(OsCommandHelper.class);
			final MockedStatic<StringHelper> mockedStringHelper = mockStatic(StringHelper.class)
		) {
			mockedOsCommandHelper.when(() -> OsCommandHelper.replaceSudo(anyString(), eq(sudoInformation)))
				.thenCallRealMethod();
			mockedStringHelper.when(() -> StringHelper.protectCaseInsensitiveRegex(anyString())).thenCallRealMethod();
			mockedOsCommandHelper.when(
				() -> OsCommandHelper.createOsCommandEmbeddedFiles(
					NAVISECCLI_COMMAND,
					sudoInformation,
					commandLineEmbeddedFiles,
					TEMP_FILE_CREATOR,
					NEW_LINE
				)
			).thenCallRealMethod();

			final OsCommandResult expect = new OsCommandResult(AGENT_REV_RESULT, NO_PASSWORD_COMMAND);

			assertEquals(
				expect,
				spyService.runOsCommand(NAVISECCLI_COMMAND, telemetryManager, 120L, false, false, Map.of(), null)
			);
		}
	}

	@Test
	void testRunOsCommandRemoteLinuxWithSudoReplaced() throws Exception {
		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder()
			.username(USERNAME)
			.password(PWD_COMMAND.toCharArray())
			.build();

		final OsCommandConfiguration osCommandConfiguration = new OsCommandConfiguration();
		osCommandConfiguration.setUseSudo(true);
		osCommandConfiguration.setUseSudoCommands(Collections.singleton(NAVISECCLI_CAMEL_CASE.toLowerCase()));

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId(ID)
			.hostname(HOST)
			.hostType(DeviceKind.LINUX)
			.configurations(
				Map.of(sshConfiguration.getClass(), sshConfiguration, osCommandConfiguration.getClass(), osCommandConfiguration)
			)
			.build();

		final SudoInformation sudoInformation = new SudoInformation(
			osCommandConfiguration.isUseSudo(),
			osCommandConfiguration.getUseSudoCommands(),
			osCommandConfiguration.getSudoCommand()
		);
		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		final OsCommandService spyService = spy(new OsCommandService());
		doReturn(AGENT_REV_RESULT).when(spyService)
			.runSshCommand(
				SUDO_KEYWORD + SINGLE_SPACE + CLEAR_PASSWORD_COMMAND,
				HOST,
				sshConfiguration,
				120,
				Collections.emptyList(),
				SUDO_KEYWORD + SINGLE_SPACE + NO_PASSWORD_COMMAND,
				DeviceKind.LINUX
			);

		try (
			final MockedStatic<OsCommandHelper> mockedOsCommandHelper = mockStatic(OsCommandHelper.class);
			final MockedStatic<StringHelper> mockedStringHelper = mockStatic(StringHelper.class)
		) {
			mockedOsCommandHelper.when(() -> OsCommandHelper.replaceSudo(anyString(), eq(sudoInformation)))
				.thenCallRealMethod();
			mockedStringHelper.when(() -> StringHelper.protectCaseInsensitiveRegex(anyString())).thenCallRealMethod();
			mockedOsCommandHelper.when(
				() -> OsCommandHelper.createOsCommandEmbeddedFiles(
					NAVISECCLI_COMMAND,
					sudoInformation,
					commandLineEmbeddedFiles,
					TEMP_FILE_CREATOR,
					NEW_LINE
				)
			).thenCallRealMethod();

			final OsCommandResult expect = new OsCommandResult(
				AGENT_REV_RESULT,
				SUDO_KEYWORD + SINGLE_SPACE + NO_PASSWORD_COMMAND
			);

			assertEquals(
				expect,
				spyService.runOsCommand(NAVISECCLI_COMMAND, telemetryManager, 120L, false, false, Map.of(), null)
			);
		}
	}

	@Test
	void testRunOsCommandRemoteLinuxWithSshSudoReplaced() throws Exception {
		// The sudo settings under ssh only, without osCommand
		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder()
			.username(USERNAME)
			.password(PWD_COMMAND.toCharArray())
			.useSudo(true)
			.useSudoCommands(Set.of(NAVISECCLI_CAMEL_CASE.toLowerCase()))
			.build();

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId(ID)
			.hostname(HOST)
			.hostType(DeviceKind.LINUX)
			.configurations(Map.of(sshConfiguration.getClass(), sshConfiguration))
			.build();
		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		final OsCommandService spyService = spy(new OsCommandService());
		doReturn(AGENT_REV_RESULT).when(spyService)
			.runSshCommand(
				SUDO_KEYWORD + SINGLE_SPACE + CLEAR_PASSWORD_COMMAND,
				HOST,
				sshConfiguration,
				120,
				Collections.emptyList(),
				SUDO_KEYWORD + SINGLE_SPACE + NO_PASSWORD_COMMAND,
				DeviceKind.LINUX
			);

		assertEquals(
			new OsCommandResult(AGENT_REV_RESULT, SUDO_KEYWORD + SINGLE_SPACE + NO_PASSWORD_COMMAND),
			spyService.runOsCommand(NAVISECCLI_COMMAND, telemetryManager, 120L, false, false, Map.of(), null)
		);
	}

	@Test
	void testRunOsCommandRemoteLinuxWithEmbeddedFilesReplaced() throws Exception {
		commandLineEmbeddedFiles.put(
			EMBEDDED_FILE_1_REF,
			new EmbeddedFile(AWK_EMBEDDED_CONTENT_SUDO_MACROS.getBytes(), null, EMBEDDED_FILE_1_REF)
		);

		final File localFile = mock(File.class);
		final Map<String, File> embeddedTempFiles = new HashMap<>();
		embeddedTempFiles.put(String.format("${file::%d}", EMBEDDED_FILE_1_REF), localFile);

		final OsCommandConfiguration osCommandConfiguration = OsCommandConfiguration.builder()
			.useSudo(true)
			.useSudoCommands(Collections.singleton(ARCCONF_PATH))
			.build();

		final SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder()
			.username(USERNAME)
			.password(PWD_COMMAND.toCharArray())
			.build();

		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostId(ID)
			.hostname(HOST)
			.hostType(DeviceKind.LINUX)
			.configurations(
				Map.of(sshConfiguration.getClass(), sshConfiguration, osCommandConfiguration.getClass(), osCommandConfiguration)
			)
			.build();

		final SudoInformation sudoInformation = new SudoInformation(
			osCommandConfiguration.isUseSudo(),
			osCommandConfiguration.getUseSudoCommands(),
			osCommandConfiguration.getSudoCommand()
		);
		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		final OsCommandService spyService = spy(new OsCommandService());
		doReturn(SEN_EMBEDDED_0001_PATH).when(localFile).getAbsolutePath();
		doReturn(HARD_DRIVE).when(spyService)
			.runSshCommand(
				SH_SEN_EMBEDDED_0001_PATH,
				HOST,
				sshConfiguration,
				120,
				List.of(localFile),
				SH_SEN_EMBEDDED_0001_PATH,
				DeviceKind.LINUX
			);

		try (
			final MockedStatic<OsCommandHelper> mockedOsCommandHelper = mockStatic(OsCommandHelper.class);
			final MockedStatic<EmbeddedFileHelper> mockedEmbeddedFileHelper = mockStatic(EmbeddedFileHelper.class);
			final MockedStatic<StringHelper> mockedStringHelper = mockStatic(StringHelper.class)
		) {
			mockedStringHelper.when(() -> StringHelper.protectCaseInsensitiveRegex(anyString())).thenCallRealMethod();
			mockedOsCommandHelper.when(() -> OsCommandHelper.replaceSudo(anyString(), eq(sudoInformation)))
				.thenCallRealMethod();

			mockedOsCommandHelper.when(
				() -> OsCommandHelper.createOsCommandEmbeddedFiles(
					SH_EMBEDDED_FILE_1,
					sudoInformation,
					commandLineEmbeddedFiles,
					TEMP_FILE_CREATOR,
					NEW_LINE
				)
			).thenReturn(embeddedTempFiles);

			mockedEmbeddedFileHelper.when(() -> EmbeddedFileHelper.findEmbeddedFiles(anyString(), anyMap()))
				.thenReturn(commandLineEmbeddedFiles);

			final OsCommandResult expect = new OsCommandResult(HARD_DRIVE, SH_SEN_EMBEDDED_0001_PATH);
			final OsCommandResult actual = spyService.runOsCommand(
				SH_EMBEDDED_FILE_1,
				telemetryManager,
				120L,
				false,
				false,
				commandLineEmbeddedFiles,
				null
			);
			assertEquals(expect, actual);
		}
	}

	@Test
	void testRunControlledSshCommand() throws InterruptedException, ControlledSshException {
		Semaphore semaphore = SshSemaphoreFactory.getInstance().createOrGetSempahore(HOSTNAME);

		final OsCommandService osCommandService = new OsCommandService();
		assertEquals(7, osCommandService.runControlledSshCommand(semaphore::availablePermits, HOSTNAME, 30));

		assertDoesNotThrow(() -> osCommandService.runControlledSshCommand(LocalDate.MIN::toString, HOSTNAME, 30));

		semaphore.acquire(8);
		assertThrows(
			ControlledSshException.class,
			() -> osCommandService.runControlledSshCommand(LocalDate.MIN::toString, HOSTNAME, 1)
		);
	}

	@Test
	void testRunControlledSshCommandKeepsInterruptFlag() {
		final AtomicBoolean ran = new AtomicBoolean();
		// The job deadline expired: the engine stops the job only if the thread is still interrupted
		Thread.currentThread().interrupt();
		try {
			assertThrows(
				InterruptedException.class,
				() -> new OsCommandService().runControlledSshCommand(() -> ran.getAndSet(true), HOSTNAME, 30)
			);

			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
		}
		// Nothing starts on an interrupted thread
		assertFalse(ran.get());
	}

	/**
	 * Interrupts the given thread once {@code ready} is counted down and {@code delayMillis} more have passed.
	 */
	private static Thread interruptLater(final Thread thread, final CountDownLatch ready, final long delayMillis) {
		final Thread interrupter = new Thread(() -> {
			try {
				ready.await();
				Thread.sleep(delayMillis);
				thread.interrupt();
			} catch (InterruptedException e) {
				// Not reached
			}
		});
		interrupter.start();
		return interrupter;
	}

	@Test
	void testRunControlledSshCommandInterruptedWhileTheCommandRunsReturnsAtOnce() throws Exception {
		final String hostname = "interrupted-while-the-command-runs";
		final Semaphore semaphore = SshSemaphoreFactory.getInstance().createOrGetSempahore(hostname);
		final CountDownLatch started = new CountDownLatch(1);
		final CountDownLatch end = new CountDownLatch(1);
		// Like sshlib: the command swallows the interrupt and runs to its end, at most 5 seconds so that a caller that
		// stays blocked in it fails the test instead of hanging it
		final Supplier<String> command = () -> {
			started.countDown();
			final long giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (end.getCount() > 0 && System.nanoTime() < giveUp) {
				try {
					end.await(10, TimeUnit.MILLISECONDS);
				} catch (InterruptedException e) {
					// Swallowed
				}
			}
			return "late";
		};

		final Thread interrupter = interruptLater(Thread.currentThread(), started, 100);
		final long start = System.nanoTime();
		try {
			assertThrows(
				InterruptedException.class,
				() -> new OsCommandService().runControlledSshCommand(command, hostname, 30)
			);
			final long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
			assertTrue(elapsedMillis < 1000, () -> "Returned after " + elapsedMillis + " ms");
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
			interrupter.join(TimeUnit.SECONDS.toMillis(10));
		}

		try {
			// The command still runs on its own thread and holds its permit
			assertEquals(7, semaphore.availablePermits());
		} finally {
			end.countDown();
		}

		// The permit is released once, when the command ends
		final long giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (semaphore.availablePermits() == 7 && System.nanoTime() < giveUp) {
			Thread.sleep(10);
		}
		Thread.sleep(100);
		assertEquals(8, semaphore.availablePermits());
	}

	@Test
	void testRunControlledSshCommandInterruptedWaitingForAPermitConsumesNone() throws Exception {
		final String hostname = "interrupted-waiting-for-a-permit";
		final Semaphore semaphore = SshSemaphoreFactory.getInstance().createOrGetSempahore(hostname);
		semaphore.acquire(8);
		final AtomicBoolean ran = new AtomicBoolean();

		final Thread interrupter = interruptLater(Thread.currentThread(), new CountDownLatch(0), 200);
		try {
			assertThrows(
				InterruptedException.class,
				() -> new OsCommandService().runControlledSshCommand(() -> ran.getAndSet(true), hostname, 30)
			);
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
			interrupter.join(TimeUnit.SECONDS.toMillis(10));
			semaphore.release(8);
		}

		// The wait was cancelled: a freed permit is not taken, the command never runs
		Thread.sleep(200);
		assertEquals(8, semaphore.availablePermits());
		assertFalse(ran.get());
	}

	@Test
	void testRunControlledSshCommandRethrowsTheExceptionsOfTheCommand() {
		final String hostname = "rethrows-the-exceptions-of-the-command";
		final OsCommandService osCommandService = new OsCommandService();

		final ClientRuntimeException clientRuntimeException = new ClientRuntimeException(new ClientException("failed"));
		assertSame(
			clientRuntimeException,
			assertThrows(ClientRuntimeException.class, () -> osCommandService.runControlledSshCommand(() -> {
				throw clientRuntimeException;
			}, hostname, 30))
		);

		final StackOverflowError error = new StackOverflowError();
		assertSame(error, assertThrows(StackOverflowError.class, () -> osCommandService.runControlledSshCommand(() -> {
			throw error;
		}, hostname, 30)));

		// The permit is released after a failure too
		assertEquals(8, SshSemaphoreFactory.getInstance().createOrGetSempahore(hostname).availablePermits());
	}
}
