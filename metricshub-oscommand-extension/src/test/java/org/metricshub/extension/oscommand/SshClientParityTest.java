package org.metricshub.extension.oscommand;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.channels.Channel;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.apache.sshd.common.NamedFactory;
import org.apache.sshd.common.cipher.BaseCipher;
import org.apache.sshd.common.cipher.BuiltinCiphers;
import org.apache.sshd.common.cipher.Cipher;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.common.kex.BuiltinDHFactories;
import org.apache.sshd.common.kex.KexProposalOption;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.common.mac.BuiltinMacs;
import org.apache.sshd.common.session.Session;
import org.apache.sshd.common.session.SessionContext;
import org.apache.sshd.common.session.SessionListener;
import org.apache.sshd.common.signature.BuiltinSignatures;
import org.apache.sshd.common.signature.Signature;
import org.apache.sshd.common.signature.SignatureDSA;
import org.apache.sshd.scp.common.ScpTransferEventListener;
import org.apache.sshd.scp.server.ScpCommandFactory;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.ServerBuilder;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.auth.UserAuthNoneFactory;
import org.apache.sshd.server.auth.keyboard.InteractiveChallenge;
import org.apache.sshd.server.auth.keyboard.KeyboardInteractiveAuthenticator;
import org.apache.sshd.server.auth.keyboard.UserAuthKeyboardInteractiveFactory;
import org.apache.sshd.server.auth.password.UserAuthPasswordFactory;
import org.apache.sshd.server.auth.pubkey.RejectAllPublickeyAuthenticator;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.AbstractCommandSupport;
import org.apache.sshd.server.command.Command;
import org.apache.sshd.server.config.keys.AuthorizedKeysAuthenticator;
import org.apache.sshd.server.session.ServerSession;
import org.apache.sshd.sftp.server.DirectoryHandle;
import org.apache.sshd.sftp.server.FileHandle;
import org.apache.sshd.sftp.server.SftpFileSystemAccessor;
import org.apache.sshd.sftp.server.SftpSubsystem;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.apache.sshd.sftp.server.SftpSubsystemProxy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.common.helpers.FileHelper;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.strategy.source.file.FileQuery;
import org.metricshub.engine.strategy.source.file.ReadResult;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.RequestStats;
import org.metricshub.extension.oscommand.file.SftpFileTransport;

/**
 * What the monitored hosts get from {@link SshClient}, checked against a real SSH server: whatever the SSH library is,
 * these tests must pass unchanged. No test names a type of the library.
 */
class SshClientParityTest {

	private static final String LOCALHOST = "127.0.0.1";
	private static final String USERNAME = "user";
	private static final String PASSWORD = "test-password";
	private static final String PASSPHRASE = "test-passphrase";
	private static final int TIMEOUT = 10_000;

	/**
	 * The algorithms in the SSH_MSG_KEXINIT of org.connectbot:sshlib 2.2.46, in its order of preference, without the
	 * markers ext-info-c and kex-strict-c-v00@openssh.com. hmac-md5 is implemented by sshlib but never proposed.
	 */
	private static final List<String> KEY_EXCHANGES = List.of(
		"mlkem768x25519-sha256",
		"curve25519-sha256",
		"curve25519-sha256@libssh.org",
		"ecdh-sha2-nistp256",
		"ecdh-sha2-nistp384",
		"ecdh-sha2-nistp521",
		"diffie-hellman-group18-sha512",
		"diffie-hellman-group16-sha512",
		"diffie-hellman-group-exchange-sha256",
		"diffie-hellman-group14-sha256",
		"diffie-hellman-group-exchange-sha1",
		"diffie-hellman-group14-sha1",
		"diffie-hellman-group1-sha1"
	);

	private static final List<String> HOST_KEYS = List.of(
		"ssh-ed25519",
		"ecdsa-sha2-nistp256",
		"ecdsa-sha2-nistp384",
		"ecdsa-sha2-nistp521",
		"rsa-sha2-512",
		"rsa-sha2-256",
		"ssh-rsa",
		"ssh-dss"
	);

	private static final List<String> CIPHERS = List.of(
		"chacha20-poly1305@openssh.com",
		"aes256-gcm@openssh.com",
		"aes128-gcm@openssh.com",
		"aes256-ctr",
		"aes128-ctr",
		"blowfish-ctr",
		"aes256-cbc",
		"aes128-cbc",
		"blowfish-cbc",
		"3des-ctr",
		"3des-cbc"
	);

	private static final List<String> MACS = List.of(
		"hmac-sha2-256-etm@openssh.com",
		"hmac-sha2-512-etm@openssh.com",
		"hmac-sha1-etm@openssh.com",
		"hmac-sha2-256",
		"hmac-sha2-512",
		"hmac-sha1"
	);

	/**
	 * The key exchanges that the test server cannot run: only the proposal of the client is checked. Apache MINA SSHD
	 * needs Bouncy Castle for ML-KEM, which must stay out of the test classpath: an SSH library that finds it there would
	 * pass these tests with algorithms that it does not have in the extension.
	 */
	private static final Set<String> NOT_IN_THE_TEST_SERVER = Set.of("mlkem768x25519-sha256");

	/**
	 * The keys of the test server, by type: generating them is what takes time
	 */
	private static final Map<String, KeyPair> SERVER_KEYS = new ConcurrentHashMap<>();

	@TempDir
	private Path root;

	private final SshServer server = SshServer.setUpDefaultServer();

	private SshClient client;

	/**
	 * What the server saw: the passwords received, whatever the method, the commands, the sessions, the end of a session,
	 * the terminal types of the commands (one per PTY requested), the proposal of the client, the SFTP channels and the
	 * files that SFTP keeps open
	 */
	private final List<String> passwords = new CopyOnWriteArrayList<>();
	private final List<String> commands = new CopyOnWriteArrayList<>();
	private final List<ServerSession> sessions = new CopyOnWriteArrayList<>();
	private final CountDownLatch sessionClosed = new CountDownLatch(1);
	private final List<String> terminals = new CopyOnWriteArrayList<>();
	private final Map<KexProposalOption, String> proposal = new ConcurrentHashMap<>();
	private final Set<SftpSubsystemProxy> sftpChannels = ConcurrentHashMap.newKeySet();
	private final AtomicInteger openFiles = new AtomicInteger();

	/**
	 * What the server does for each command
	 */
	private Script script = _ -> 0;

	@FunctionalInterface
	private interface Script {
		int run(ServerCommand command) throws Exception;
	}

	/**
	 * A command executed by the server.
	 */
	private class ServerCommand extends AbstractCommandSupport {

		private ChannelSession channel;

		ServerCommand(final String command) {
			super(command, null);
		}

		@Override
		public void start(final ChannelSession channel, final Environment env) throws IOException {
			this.channel = channel;
			commands.add(getCommand());
			final String terminal = env.getEnv().get(Environment.ENV_TERM);
			if (terminal != null) {
				terminals.add(terminal);
			}
			super.start(channel, env);
		}

		@Override
		public void run() {
			try {
				onExit(script.run(this));
			} catch (Exception e) {
				onExit(255, e.toString());
			}
		}

		void out(final byte[] bytes) throws IOException {
			getOutputStream().write(bytes);
			getOutputStream().flush();
		}

		void err(final byte[] bytes) throws IOException {
			getErrorStream().write(bytes);
			getErrorStream().flush();
		}
	}

	@BeforeEach
	void configureServer() {
		server.setHost(LOCALHOST);
		server.setPort(0);
		server.setKeyPairProvider(serverKey("ecdsa-sha2-nistp256", 256));
		server.setPasswordAuthenticator((username, password, _) -> {
			passwords.add(password);
			return USERNAME.equals(username) && PASSWORD.equals(password);
		});
		server.setCommandFactory((_, command) -> new ServerCommand(command));
		server.setFileSystemFactory(new VirtualFileSystemFactory(root));
		server.addSessionListener(new SessionListener() {
			@Override
			public void sessionCreated(final Session session) {
				sessions.add((ServerSession) session);
			}

			@Override
			public void sessionClosed(final Session session) {
				sessionClosed.countDown();
			}

			@Override
			public void sessionNegotiationStart(
				final Session session,
				final Map<KexProposalOption, String> clientProposal,
				final Map<KexProposalOption, String> serverProposal
			) {
				proposal.putAll(clientProposal);
			}
		});
	}

	@AfterEach
	void stop() throws IOException {
		if (client != null) {
			client.close();
		}
		server.stop(true);
	}

	private static KeyPairProvider serverKey(final String type, final int size) {
		return KeyPairProvider.wrap(SERVER_KEYS.computeIfAbsent(type, _ -> {
			try {
				return KeyUtils.generateKeyPair(type, size);
			} catch (GeneralSecurityException e) {
				throw new IllegalStateException(e);
			}
		}));
	}

	/**
	 * Starts the server and connects to it.
	 */
	private SshClient connect() throws IOException {
		server.start();
		client = new SshClient(LOCALHOST, StandardCharsets.UTF_8);
		client.connect(TIMEOUT, server.getPort());
		return client;
	}

	/**
	 * Starts the server, connects to it and authenticates.
	 */
	private SshClient login() throws IOException {
		assertTrue(connect().authenticate(USERNAME, PASSWORD.toCharArray()));
		return client;
	}

	/**
	 * Logs in to the server, which accepts a single algorithm, and exchanges enough data to need several packets.
	 */
	private void assertCommandRuns() throws IOException {
		final String text = "0123456789".repeat(10_000);
		script = command -> {
			command.out(command.getCommand().getBytes(StandardCharsets.UTF_8));
			return 0;
		};
		assertEquals(text, login().executeCommand(text, TIMEOUT).result);
	}

	private SshConfiguration configuration() {
		return SshConfiguration.sshConfigurationBuilder()
			.hostname(LOCALHOST)
			.port(server.getPort())
			.username(USERNAME)
			.password(PASSWORD.toCharArray())
			.timeout(10L)
			.build();
	}

	// ---------------------------------------------------------------------------------------------- Algorithms

	@Test
	void theClientProposesEveryAlgorithm() throws IOException {
		connect();

		assertProposed(KEY_EXCHANGES, KexProposalOption.ALGORITHMS);
		assertProposed(HOST_KEYS, KexProposalOption.SERVERKEYS);
		assertProposed(CIPHERS, KexProposalOption.C2SENC);
		assertProposed(CIPHERS, KexProposalOption.S2CENC);
		assertProposed(MACS, KexProposalOption.C2SMAC);
		assertProposed(MACS, KexProposalOption.S2CMAC);
	}

	private void assertProposed(final List<String> algorithms, final KexProposalOption option) {
		final Set<String> missing = new TreeSet<>(algorithms);
		missing.removeAll(Arrays.asList(proposal.get(option).split(",")));
		assertEquals(Set.of(), missing, () -> "Not proposed as " + option);
	}

	static Stream<String> keyExchanges() {
		return KEY_EXCHANGES.stream().filter(name -> !NOT_IN_THE_TEST_SERVER.contains(name));
	}

	@ParameterizedTest
	@MethodSource
	void keyExchanges(final String name) throws IOException {
		server.setKeyExchangeFactories(List.of(ServerBuilder.DH2KEX.apply(BuiltinDHFactories.resolveFactory(name))));

		assertCommandRuns();
	}

	@ParameterizedTest
	@CsvSource(
		{
			"ssh-ed25519, ssh-ed25519, 256",
			"ecdsa-sha2-nistp256, ecdsa-sha2-nistp256, 256",
			"ecdsa-sha2-nistp384, ecdsa-sha2-nistp384, 384",
			"ecdsa-sha2-nistp521, ecdsa-sha2-nistp521, 521",
			"rsa-sha2-512, ssh-rsa, 2048",
			"rsa-sha2-256, ssh-rsa, 2048",
			"ssh-rsa, ssh-rsa, 2048",
			"ssh-dss, ssh-dss, 1024" }
	)
	void hostKeys(final String name, final String keyType, final int keySize) throws IOException {
		server.setKeyPairProvider(serverKey(keyType, keySize));
		server.setSignatureFactories(
			List.of("ssh-dss".equals(name) ? new DsaFactory() : BuiltinSignatures.resolveFactory(name))
		);

		assertCommandRuns();
	}

	/**
	 * DSA signatures whose two numbers have no leading zero byte: sshlib rejects half of the others as badly
	 * encoded, which fails about 1 connection in 200. The server signs again until it has one that passes.
	 */
	private static class DsaFactory implements NamedFactory<Signature> {

		@Override
		public String getName() {
			return "ssh-dss";
		}

		@Override
		public Signature create() {
			return new SignatureDSA() {
				private final ByteArrayOutputStream data = new ByteArrayOutputStream();

				@Override
				public void update(final SessionContext session, final byte[] bytes, final int off, final int len)
					throws Exception {
					super.update(session, bytes, off, len);
					data.write(bytes, off, len);
				}

				@Override
				public byte[] sign(final SessionContext session) throws Exception {
					byte[] signature = super.sign(session);
					while (signature[0] == 0 || signature[20] == 0) {
						super.update(session, data.toByteArray(), 0, data.size());
						signature = super.sign(session);
					}
					return signature;
				}
			};
		}
	}

	static Stream<String> ciphers() {
		return CIPHERS.stream();
	}

	@ParameterizedTest
	@MethodSource
	void ciphers(final String name) throws IOException {
		server.setCipherFactories(List.of(switch (name) {
			// Not in Apache MINA SSHD, which has these ciphers in CBC mode only
			case "blowfish-ctr" -> cipher(name, 16, "Blowfish", 128, "Blowfish/CTR/NoPadding");
			case "3des-ctr" -> cipher(name, 24, "DESede", 192, "DESede/CTR/NoPadding");
			default -> BuiltinCiphers.resolveFactory(name);
		}));

		assertCommandRuns();
	}

	private static NamedFactory<Cipher> cipher(
		final String name,
		final int kdfSize,
		final String algorithm,
		final int keySize,
		final String transformation
	) {
		return new NamedFactory<>() {
			@Override
			public String getName() {
				return name;
			}

			@Override
			public Cipher create() {
				return new BaseCipher(8, 0, kdfSize, algorithm, keySize, transformation, 8);
			}
		};
	}

	static Stream<String> macs() {
		return MACS.stream();
	}

	@ParameterizedTest
	@MethodSource
	void macs(final String name) throws IOException {
		// The ciphers preferred by the client authenticate the data themselves, without the MAC
		server.setCipherFactories(List.of(BuiltinCiphers.aes128ctr));
		server.setMacFactories(List.of(BuiltinMacs.resolveFactory(name)));

		assertCommandRuns();
	}

	// ------------------------------------------------------------------------------------------ Authentication

	/**
	 * Connects and authenticates like the commands and the file sources.
	 */
	private void authenticate(final String password, final String privateKey) throws IOException, ClientException {
		connect();
		OsCommandRequestExecutor.authenticateSsh(
			client,
			LOCALHOST,
			USERNAME,
			password == null ? null : password.toCharArray(),
			privateKey == null ? null : key(privateKey).toFile()
		);
	}

	private static Path key(final String name) {
		return Path.of("src", "test", "resources", "ssh-test-keys", name);
	}

	@Test
	void theConnectionCheckSendsNoAuthentication() throws Exception {
		server.start();

		OsCommandRequestExecutor.checkSshConnection(LOCALHOST, configuration(), 10);

		assertFalse(proposal.isEmpty(), "The keys are exchanged");
		assertEquals(1, sessions.size());
		// Set by the first authentication request, whatever its method
		assertNull(sessions.get(0).getUsername());
		// Otherwise its thread and its socket stay
		assertTrue(sessionClosed.await(TIMEOUT, TimeUnit.MILLISECONDS), "The connection is closed");
	}

	@Test
	void passwordOnly() throws Exception {
		server.setUserAuthFactories(List.of(UserAuthPasswordFactory.INSTANCE));

		authenticate(PASSWORD, null);

		assertEquals(List.of(PASSWORD), passwords);
	}

	@Test
	void aRefusedPasswordIsSentOnce() {
		// keyboard-interactive would accept a second attempt: each one counts for the lockout of the account
		server.setUserAuthFactories(List.of(UserAuthPasswordFactory.INSTANCE, UserAuthKeyboardInteractiveFactory.INSTANCE));

		assertThrows(SshAuthenticationException.class, () -> authenticate("wrong", null));

		assertEquals(List.of("wrong"), passwords);
	}

	/**
	 * Configures the server with <code>keyboard-interactive</code> only.
	 *
	 * @param responses Receives the responses of the client to each challenge
	 * @param prompts   The prompts of the challenge; only "login: " is echoed
	 */
	private void useKeyboardInteractive(final List<List<String>> responses, final String... prompts) {
		server.setUserAuthFactories(List.of(UserAuthKeyboardInteractiveFactory.INSTANCE));
		server.setKeyboardInteractiveAuthenticator(new KeyboardInteractiveAuthenticator() {
			@Override
			public InteractiveChallenge generateChallenge(
				final ServerSession session,
				final String username,
				final String lang,
				final String subMethods
			) {
				final InteractiveChallenge challenge = new InteractiveChallenge();
				for (final String prompt : prompts) {
					challenge.addPrompt(prompt, "login: ".equals(prompt));
				}
				return challenge;
			}

			@Override
			public boolean authenticate(
				final ServerSession session,
				final String username,
				final List<String> clientResponses
			) {
				responses.add(List.copyOf(clientResponses));
				return clientResponses.contains(PASSWORD);
			}
		});
	}

	@Test
	void keyboardInteractiveOnly() throws Exception {
		final List<List<String>> responses = new CopyOnWriteArrayList<>();
		useKeyboardInteractive(responses, "login: ", "Password: ");

		authenticate(PASSWORD, null);

		assertEquals(List.of(List.of(USERNAME, PASSWORD)), responses);
	}

	@Test
	void keyboardInteractiveSendsARefusedPasswordOnce() {
		final List<List<String>> responses = new CopyOnWriteArrayList<>();
		useKeyboardInteractive(responses, "Password: ");

		assertThrows(SshAuthenticationException.class, () -> authenticate("wrong", null));

		assertEquals(List.of(List.of("wrong")), responses);
	}

	@Test
	void keyboardInteractiveStopsWhenThePasswordIsAskedASecondTime() {
		final List<List<String>> responses = new CopyOnWriteArrayList<>();
		useKeyboardInteractive(responses, "Password: ", "One-time code: ");

		final ClientException e = assertThrows(ClientException.class, () -> authenticate(PASSWORD, null));

		// Not a refusal of the credentials, and nothing was sent
		assertFalse(e instanceof SshAuthenticationException);
		assertEquals(List.of(), responses);
	}

	@Test
	void none() throws Exception {
		server.setUserAuthFactories(List.of(UserAuthNoneFactory.INSTANCE));

		authenticate(null, null);
	}

	@Test
	void noneIsRefusedByAServerThatNeedsAPassword() {
		assertThrows(SshAuthenticationException.class, () -> authenticate(null, null));

		assertEquals(List.of(), passwords);
	}

	/**
	 * The formats of ssh-keygen: a PEM file (<code>-m PEM</code>) or an OpenSSH one, which is the only format of Ed25519.
	 */
	@ParameterizedTest
	@ValueSource(
		strings = {
			"test-key-rsa-pem",
			"test-key-rsa-pem-encrypted",
			"test-key-rsa-openssh",
			"test-key-rsa-openssh-encrypted",
			"test-key-dsa-pem",
			"test-key-dsa-pem-encrypted",
			"test-key-dsa-openssh",
			"test-key-dsa-openssh-encrypted",
			"test-key-ecdsa-pem",
			"test-key-ecdsa-pem-encrypted",
			"test-key-ecdsa-openssh",
			"test-key-ecdsa-openssh-encrypted",
			"test-key-ed25519-openssh",
			"test-key-ed25519-openssh-encrypted" }
	)
	void privateKeys(final String name) throws Exception {
		// The server refuses the DSA keys by default
		server.setSignatureFactories(new ArrayList<>(NamedFactory.setUpBuiltinFactories(true, BuiltinSignatures.VALUES)));
		server.setPublickeyAuthenticator(new AuthorizedKeysAuthenticator(key("authorized_keys")));

		authenticate(name.endsWith("-encrypted") ? PASSPHRASE : null, name);
	}

	/**
	 * The signature of an RSA user key: <code>ssh-rsa</code> (SHA-1) is the only one of the servers older than
	 * OpenSSH 7.2, which do not announce the signatures they accept.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "ssh-rsa", "rsa-sha2-256", "rsa-sha2-512" })
	void rsaKeySignatures(final String name) throws Exception {
		// The server announces these signatures to the client, except for ssh-rsa. The first one is for its own key
		server.setSignatureFactories(List.of(BuiltinSignatures.nistp256, BuiltinSignatures.resolveFactory(name)));
		if ("ssh-rsa".equals(name)) {
			server.setKexExtensionHandler(null);
		}
		server.setPublickeyAuthenticator(new AuthorizedKeysAuthenticator(key("authorized_keys")));

		authenticate(null, "test-key-rsa-openssh");
	}

	@Test
	void aRefusedKeyDoesNotFallBackToThePassword() {
		server.setPublickeyAuthenticator(RejectAllPublickeyAuthenticator.INSTANCE);

		assertThrows(SshAuthenticationException.class, () -> authenticate(PASSWORD, "test-key-rsa-openssh"));

		assertEquals(List.of(), passwords);
	}

	// ----------------------------------------------------------------------------------------------- Execution

	@Test
	void commandOutputAndExitStatus() throws Exception {
		script = command -> {
			// A multibyte character split between two packets
			final byte[] text = "stdout: é漢😀\n".getBytes(StandardCharsets.UTF_8);
			command.out(Arrays.copyOf(text, 9));
			command.out(Arrays.copyOfRange(text, 9, text.length));
			// The streams are merged in the order the client receives them
			Thread.sleep(100);
			command.err("stderr: ü\n".getBytes(StandardCharsets.UTF_8));
			Thread.sleep(100);
			command.out("stdout again\n".getBytes(StandardCharsets.UTF_8));
			// The exit status may come after the end of the output
			command.getOutputStream().close();
			Thread.sleep(100);
			return 3;
		};

		final SshClient.CommandResult result = login().executeCommand("ls", TIMEOUT);

		assertTrue(result.success);
		assertEquals("stdout: é漢😀\nstderr: ü\nstdout again\n", result.result);
		assertEquals(3, result.exitStatus);
		assertEquals(List.of("ls"), commands);
		// A PTY makes the commands hang on AIX
		assertEquals(List.of(), terminals);
	}

	@Test
	void commandWithoutExitStatus() throws Exception {
		script = command -> {
			command.out("text".getBytes(StandardCharsets.UTF_8));
			command.channel.close(false);
			return 0;
		};

		final SshClient.CommandResult result = login().executeCommand("ls", TIMEOUT);

		assertTrue(result.success);
		assertEquals("text", result.result);
		assertNull(result.exitStatus);
	}

	@Test
	void commandTimeout() throws Exception {
		script = _ -> {
			Thread.sleep(TIMEOUT);
			return 0;
		};
		server.start();

		final ClientException e = assertThrows(ClientException.class, () -> run("sleep", 1, List.of()));

		assertInstanceOf(TimeoutException.class, e.getCause());
		assertEquals("Timeout (1 seconds)", e.getCause().getMessage());
	}

	@Test
	void connectionTimeout() throws Exception {
		// A server that never sends its identification
		try (
			ServerSocket silent = new ServerSocket(0, 1, InetAddress.getByName(LOCALHOST));
			SshClient sshClient = new SshClient(LOCALHOST, StandardCharsets.UTF_8)
		) {
			final IOException e = assertThrows(IOException.class, () -> sshClient.connect(300, silent.getLocalPort()));
			assertEquals(RequestOutcome.TIMEOUT, RequestOutcome.of(e));
		}
	}

	private String run(final String command, final long timeout, final List<File> localFiles) throws ClientException {
		return OsCommandRequestExecutor.runRemoteSshCommand(
			LOCALHOST,
			USERNAME,
			PASSWORD.toCharArray(),
			null,
			command,
			timeout,
			server.getPort(),
			localFiles,
			null,
			DeviceKind.LINUX
		);
	}

	// --------------------------------------------------------------------------------------------------- Files

	/**
	 * Runs a command with an embedded file on the server: the file is copied, used by the command, then removed.
	 *
	 * @param localDirectory The directory of the local file
	 * @return The path of the file on the disk of the server
	 */
	private Path runEmbeddedFile(final Path localDirectory) throws Exception {
		final Set<PosixFilePermission> mode = EnumSet.noneOf(PosixFilePermission.class);
		server.setCommandFactory(
			new ScpCommandFactory.Builder().withDelegate(server.getCommandFactory())
				.addEventListener(new ScpTransferEventListener() {
					@Override
					public void startFileEvent(
						final Session session,
						final FileOperation op,
						final Path file,
						final long length,
						final Set<PosixFilePermission> perms
					) {
						mode.addAll(perms);
					}
				})
				.build()
		);
		final Path remoteFile = Files.createDirectories(root.resolve("var/tmp")).resolve("script.sh");
		script = command -> {
			if (command.getCommand().startsWith("sh ")) {
				command.out(Files.readAllBytes(remoteFile));
			}
			return 0;
		};
		final byte[] content = "echo é\n".repeat(10_000).getBytes(StandardCharsets.UTF_8);
		final File localFile = Files.write(localDirectory.resolve("script.sh"), content).toFile();
		server.start();

		final String output = run("sh " + localFile.getAbsolutePath(), 10, List.of(localFile));

		assertEquals("sh /var/tmp/script.sh", commands.get(0));
		assertArrayEquals(content, output.getBytes(StandardCharsets.UTF_8));
		// 0700
		assertEquals(
			Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE),
			mode
		);
		return remoteFile;
	}

	@Test
	void embeddedFileIsCopiedThroughScpAndRemovedThroughSftp(@TempDir final Path localDirectory) throws Exception {
		server.setSubsystemFactories(List.of(new SftpSubsystemFactory()));

		final Path remoteFile = runEmbeddedFile(localDirectory);

		assertFalse(Files.exists(remoteFile));
		assertEquals(1, commands.size());
	}

	@Test
	void embeddedFileIsRemovedWithACommandWithoutSftp(@TempDir final Path localDirectory) throws Exception {
		runEmbeddedFile(localDirectory);

		assertEquals(List.of("sh /var/tmp/script.sh", "/usr/bin/rm -f '/var/tmp/script.sh'"), commands);
		assertEquals(
			"cmd.exe /c del /f /q \"C:\\Windows\\Temp\\script.bat\"",
			SshClient.removeCommand("C:\\Windows\\Temp\\script.bat")
		);
		assertEquals("/usr/bin/rm -f '/var/tmp/a $(id) '\\''b.sh'", SshClient.removeCommand("/var/tmp/a $(id) 'b.sh"));
	}

	/**
	 * Configures the SFTP subsystem of the server: the host refuses to list the directories named "denied", opens a
	 * directory like a file, as some servers do, and reports a size of 0 for the files named "proc", like procfs, 10
	 * more bytes than there are for "shrunk", no size for "nosize" and no times for "notimes".
	 */
	private void useSftp() {
		server.setSubsystemFactories(
			List.of(new SftpSubsystemFactory.Builder().withFileSystemAccessor(new SftpFileSystemAccessor() {
				@Override
				public DirectoryStream<Path> openDirectory(
					final SftpSubsystemProxy subsystem,
					final DirectoryHandle dirHandle,
					final Path dir,
					final String handle,
					final LinkOption... linkOptions
				) throws IOException {
					sftpChannels.add(subsystem);
					if (dir.endsWith("denied")) {
						throw new AccessDeniedException(dir.toString());
					}
					return SftpFileSystemAccessor.super.openDirectory(subsystem, dirHandle, dir, handle, linkOptions);
				}

				@Override
				public SeekableByteChannel openFile(
					final SftpSubsystemProxy subsystem,
					final FileHandle fileHandle,
					final Path file,
					final String handle,
					final Set<? extends OpenOption> options,
					final FileAttribute<?>... attrs
				) throws IOException {
					sftpChannels.add(subsystem);
					final SeekableByteChannel channel = SftpFileSystemAccessor.super.openFile(
						subsystem,
						fileHandle,
						Files.isDirectory(file) ? file.resolve("app.log") : file,
						handle,
						options,
						attrs
					);
					openFiles.incrementAndGet();
					return channel;
				}

				@Override
				public void closeFile(
					final SftpSubsystemProxy subsystem,
					final FileHandle fileHandle,
					final Path file,
					final String handle,
					final Channel channel,
					final Set<? extends OpenOption> options
				) throws IOException {
					openFiles.decrementAndGet();
					SftpFileSystemAccessor.super.closeFile(subsystem, fileHandle, file, handle, channel, options);
				}

				@Override
				public NavigableMap<String, Object> resolveReportedFileAttributes(
					final SftpSubsystemProxy subsystem,
					final Path file,
					final int flags,
					final NavigableMap<String, Object> attrs,
					final LinkOption... options
				) {
					switch (file.getFileName() == null ? "" : file.getFileName().toString()) {
						case "proc" -> attrs.put("size", 0L);
						case "shrunk" -> attrs.computeIfPresent("size", (_, size) -> (Long) size + 10);
						case "nosize" -> attrs.remove("size");
						case "notimes" -> attrs.keySet().removeAll(Set.of("lastModifiedTime", "lastAccessTime"));
						default -> {
							// Reported as is
						}
					}
					return attrs;
				}
			}).build())
		);
	}

	/**
	 * Creates a file of the server.
	 */
	private Path file(final String path, final String content, final long mtime) throws IOException {
		final Path file = root.resolve(path);
		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
		return Files.setLastModifiedTime(file, FileTime.fromMillis(mtime * 1000));
	}

	private static List<String> paths(final List<SshClient.FileEntry> entries) {
		return entries.stream().map(SshClient.FileEntry::path).sorted().toList();
	}

	@Test
	void listFiles() throws Exception {
		useSftp();
		file("logs/app.log", "12345", 1_700_000_000);
		file("logs/APP2.LOG", "", 1);
		file("logs/other.txt", "", 1);
		file("logs/2026/app.log", "", 1);
		file("logs/2026/01/app.log", "", 1);
		file("logs/denied/app.log", "", 1);
		login();

		final List<SshClient.FileEntry> entries = client.listFiles("/logs", "\\Aapp\\.log\\z", 1);
		assertEquals(List.of("/logs/app.log"), paths(entries));
		final SshClient.FileEntry entry = entries.get(0);
		assertEquals(5, entry.size());
		assertEquals(1_700_000_000, entry.mtime());
		assertTrue(entry.atime() > 0);
		// The type bits of a regular file, readable and writable by its owner
		assertEquals(0100600, entry.permissions() & 0170600);

		// The mask is searched in the name, and ignores the case
		assertEquals(List.of("/logs/APP2.LOG", "/logs/app.log"), paths(client.listFiles("/logs/", "app", 1)));
		// The directory that the host refuses to list is skipped
		assertEquals(List.of("/logs/2026/app.log", "/logs/app.log"), paths(client.listFiles("/logs", "\\Aapp\\.", 2)));
		assertEquals(
			List.of("/logs/2026/01/app.log", "/logs/2026/app.log", "/logs/app.log"),
			paths(client.listFiles("/logs", "\\Aapp\\.", 3))
		);

		assertEquals(Set.of("/logs/2026", "/logs/denied"), Set.copyOf(client.listSubdirectories("/logs", "")));
		assertEquals(List.of("/logs/2026"), client.listSubdirectories("/logs/", "\\A20"));
		assertEquals(List.of("/logs"), client.listSubdirectories("/", ""));

		// The files that the host does not describe are skipped
		file("partial/nosize", "", 1);
		file("partial/notimes", "", 1);
		file("partial/app.log", "", 1);
		assertEquals(List.of("/partial/app.log"), paths(client.listFiles("/partial", "", 1)));

		// The servers limit the channels of a connection
		assertEquals(1, sftpChannels.size());
	}

	@Test
	void listSymbolicLinks() throws Exception {
		useSftp();
		final Path target = file("data/target.log", "12345", 1_700_000_000);
		file("data/directory/app.log", "", 1);
		final Path logs = Files.createDirectory(root.resolve("logs"));
		try {
			Files.createSymbolicLink(logs.resolve("link.log"), logs.relativize(target));
			Files.createSymbolicLink(logs.resolve("dangling.log"), Path.of("missing.log"));
			Files.createSymbolicLink(logs.resolve("directory"), logs.relativize(target.resolveSibling("directory")));
		} catch (IOException e) {
			assumeTrue(false, "This Windows account cannot create symbolic links: " + e.getMessage());
		}
		login();

		// The attributes of the target, no dangling link, and no recursion into the link to a directory
		final List<SshClient.FileEntry> entries = client.listFiles("/logs", "", 3);
		assertEquals(List.of("/logs/link.log"), paths(entries));
		assertEquals(5, entries.get(0).size());
		assertEquals(1_700_000_000, entries.get(0).mtime());
		assertEquals(0100000, entries.get(0).permissions() & 0170000);
		assertEquals(List.of(), client.listSubdirectories("/logs", ""));
	}

	@Test
	void aDirectoryThatCannotBeListedHasNoFileButNoSftpIsAnError() throws Exception {
		useSftp();
		file("logs/denied/app.log", "", 1);
		file("logs/2026/app.log", "", 1);
		server.start();
		final RequestStats requestStats = new RequestStats();

		try (
			SftpFileTransport transport = SftpFileTransport.open(
				new SshClient(LOCALHOST, StandardCharsets.UTF_8),
				configuration(),
				LOCALHOST,
				DeviceKind.LINUX,
				requestStats
			)
		) {
			assertEquals(List.of(), list(transport, "/missing/*.log"));
			assertEquals(List.of(), list(transport, "/missing/*/*.log"));
			assertEquals(List.of(), list(transport, "/logs/denied/*.log"));
			assertEquals(List.of("/logs/2026/app.log"), list(transport, "/logs/*/*.log"));
		}
		// The host answered: the connection and the 6 listings completed
		assertEquals(
			Map.of(RequestOutcome.COMPLETED, 7L, RequestOutcome.TIMEOUT, 0L, RequestOutcome.FAILED, 0L),
			requestStats.snapshot().get(OsCommandExtension.SSH_IDENTIFIER)
		);

		server.setSubsystemFactories(List.of());
		login();
		assertThrows(IOException.class, () -> client.listFiles("/logs", "", 1));
	}

	private static List<String> list(final SftpFileTransport transport, final String path) throws IOException {
		return transport.list(new FileQuery(FileHelper.parsePathPattern(path, DeviceKind.LINUX), false, 1, null))
			.stream()
			.map(org.metricshub.engine.strategy.source.file.FileEntry::path)
			.toList();
	}

	/**
	 * A log may be rotated once it is open: its size must be the one of the open file. The server of this test has no file
	 * at that path anymore when it is asked for the attributes of the path instead.
	 */
	@Test
	void theSizeIsTheOneOfTheOpenFileNotOfItsPath() throws Exception {
		server.setSubsystemFactories(List.of(new SftpSubsystemFactory() {
			@Override
			public Command createSubsystem(final ChannelSession channel) {
				return new SftpSubsystem(channel, this) {
					@Override
					protected Map<String, Object> doStat(final int id, final String path, final int flags) throws IOException {
						throw new NoSuchFileException(path);
					}

					@Override
					protected Map<String, Object> doLStat(final int id, final String path, final int flags) throws IOException {
						throw new NoSuchFileException(path);
					}
				};
			}
		}));
		file("logs/app.log", "12345", 1);
		login();

		assertRead("2345", 5, "/logs/app.log", 1, 10);
	}

	@Test
	void readBytes() throws Exception {
		useSftp();
		// More than one SFTP read request
		final String content = "0123456789".repeat(10_000);
		file("logs/app.log", content, 1);
		file("logs/proc", content, 1);
		file("logs/empty.log", "", 1);
		login();

		assertRead(content, 100_000, "/logs/app.log", 0, 1_000_000);
		assertRead("56789012", 100_000, "/logs/app.log", 50_005, 8);
		assertRead("89", 100_000, "/logs/app.log", 99_998, 10);
		assertRead("", 100_000, "/logs/app.log", 100_001, 10);
		assertRead("", 100_000, "/logs/app.log", 0, 0);
		assertRead("", 0, "/logs/empty.log", 0, 10);
		// procfs reports a size of 0 for files that have data
		assertRead(content, 0, "/logs/proc", 0, 1_000_000);
		assertRead(content.substring(5, 50_005), 0, "/logs/proc", 5, 50_000);
		// The file shrank since it was opened
		file("logs/shrunk", "12345", 1);
		assertRead("12345", 15, "/logs/shrunk", 0, 10);

		assertThrows(NoSuchFileException.class, () -> client.readBytes("/logs/missing.log", 0, 10));
		final IOException directory = assertThrows(IOException.class, () -> client.readBytes("/logs", 0, 10));
		assertFalse(directory instanceof NoSuchFileException);
		assertThrows(IllegalArgumentException.class, () -> client.readBytes("/logs/app.log", -1, 10));

		// The servers limit the open files and the channels of a connection
		assertEquals(0, openFiles.get());
		assertEquals(1, sftpChannels.size());
	}

	private void assertRead(
		final String expected,
		final long expectedSize,
		final String path,
		final long offset,
		final int length
	) throws IOException {
		final ReadResult read = client.readBytes(path, offset, length);
		assertEquals(expected, new String(read.bytes(), StandardCharsets.UTF_8));
		assertEquals(expectedSize, read.size());
	}
}
