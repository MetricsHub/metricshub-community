package org.metricshub.extension.oscommand;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Session;
import java.io.File;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.sshd.common.cipher.BuiltinCiphers;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.common.kex.BuiltinDHFactories;
import org.apache.sshd.common.kex.DHGroupData;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.core.CoreModuleProperties;
import org.apache.sshd.scp.server.ScpCommandFactory;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.ServerBuilder;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.auth.password.PasswordChangeRequiredException;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.command.AbstractCommandSupport;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.metricshub.engine.connector.model.common.DeviceKind;

/**
 * What {@link SshClient} does about jsch: its configuration, and where jsch differs from what the callers need. The rest
 * is in {@link SshClientParityTest}.
 */
class SshClientTest {

	private static final String LOCALHOST = "127.0.0.1";
	private static final String USERNAME = "user";
	private static final String PASSWORD = "test-password";
	private static final int TIMEOUT = 10_000;

	@TempDir
	private Path root;

	private final SshServer server = SshServer.setUpDefaultServer();
	private final SshClient client = new SshClient(LOCALHOST, StandardCharsets.UTF_8);
	private final List<String> passwords = new CopyOnWriteArrayList<>();

	@BeforeEach
	void configureServer() throws Exception {
		server.setHost(LOCALHOST);
		server.setPort(0);
		server.setKeyPairProvider(KeyPairProvider.wrap(KeyUtils.generateKeyPair("ecdsa-sha2-nistp256", 256)));
		server.setPasswordAuthenticator((_, password, _) -> {
			passwords.add(password);
			return PASSWORD.equals(password);
		});
		server.setSubsystemFactories(List.of(new SftpSubsystemFactory()));
		server.setFileSystemFactory(new VirtualFileSystemFactory(root));
	}

	@AfterEach
	void stop() throws IOException {
		client.close();
		server.stop(true);
	}

	private void login() throws IOException {
		server.start();
		client.connect(TIMEOUT, server.getPort());
		assertTrue(client.authenticate(USERNAME, PASSWORD.toCharArray()));
	}

	/**
	 * The algorithms that org.connectbot:sshlib 2.2.46, the previous SSH library, proposed to the hosts: each one is
	 * configured, or is a decided exception. jsch needs Bouncy Castle for ChaCha20-Poly1305: the hosts that have it also
	 * have AES in GCM or CTR mode, unless they are configured without.
	 */
	@ParameterizedTest
	@CsvSource(
		delimiter = '|',
		textBlock = """
			kex | mlkem768x25519-sha256,curve25519-sha256,curve25519-sha256@libssh.org,ecdh-sha2-nistp256,ecdh-sha2-nistp384,ecdh-sha2-nistp521,diffie-hellman-group18-sha512,diffie-hellman-group16-sha512,diffie-hellman-group-exchange-sha256,diffie-hellman-group14-sha256,diffie-hellman-group-exchange-sha1,diffie-hellman-group14-sha1,diffie-hellman-group1-sha1 | ''
			server_host_key | ssh-ed25519,ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521,rsa-sha2-512,rsa-sha2-256,ssh-rsa,ssh-dss | ''
			PubkeyAcceptedAlgorithms | ssh-ed25519,ecdsa-sha2-nistp256,ecdsa-sha2-nistp384,ecdsa-sha2-nistp521,rsa-sha2-512,rsa-sha2-256,ssh-rsa,ssh-dss | ''
			cipher.c2s | chacha20-poly1305@openssh.com,aes256-gcm@openssh.com,aes128-gcm@openssh.com,aes256-ctr,aes128-ctr,blowfish-ctr,aes256-cbc,aes128-cbc,blowfish-cbc,3des-ctr,3des-cbc | chacha20-poly1305@openssh.com
			cipher.s2c | chacha20-poly1305@openssh.com,aes256-gcm@openssh.com,aes128-gcm@openssh.com,aes256-ctr,aes128-ctr,blowfish-ctr,aes256-cbc,aes128-cbc,blowfish-cbc,3des-ctr,3des-cbc | chacha20-poly1305@openssh.com
			mac.c2s | hmac-sha2-256-etm@openssh.com,hmac-sha2-512-etm@openssh.com,hmac-sha1-etm@openssh.com,hmac-sha2-256,hmac-sha2-512,hmac-sha1 | ''
			mac.s2c | hmac-sha2-256-etm@openssh.com,hmac-sha2-512-etm@openssh.com,hmac-sha1-etm@openssh.com,hmac-sha2-256,hmac-sha2-512,hmac-sha1 | ''
			"""
	)
	void everyAlgorithmOfSshlibIsConfiguredOrADecidedException(
		final String key,
		final String sshlib,
		final String exceptions
	) throws Exception {
		final Session session = new JSch().getSession(USERNAME, LOCALHOST);
		SshClient.configure(session);

		final String configured = session.getConfig(key);
		final TreeSet<String> missing = new TreeSet<>(Arrays.asList(sshlib.split(",")));
		missing.removeAll(Arrays.asList(configured.split(",")));
		assertEquals(exceptions, String.join(",", missing));
		// The old algorithms come last. The defaults are what the jsch.* system properties replace
		assertTrue(configured.startsWith(JSch.getConfig(key) + ","), configured);
	}

	@Test
	void aFailedNegotiationNamesTheAlgorithmsOfTheServer() throws Exception {
		server.setCipherFactories(List.of(BuiltinCiphers.cc20p1305_openssh));
		server.start();

		final IOException e = assertThrows(IOException.class, () -> client.connect(TIMEOUT, server.getPort()));

		assertTrue(e.getMessage().contains("serverProposal=\"chacha20-poly1305@openssh.com\""), e.getMessage());
	}

	@ParameterizedTest
	@CsvSource(
		{ "test-key-rsa-pem-encrypted, ", "test-key-rsa-openssh-encrypted, ", "test-key-rsa-openssh-encrypted, no" }
	)
	void aKeyThatCannotBeDecryptedIsNotARefusal(final String key, final String passphrase) throws Exception {
		server.start();
		client.connect(TIMEOUT, server.getPort());
		final File file = new File("src/test/resources/ssh-test-keys", key);

		assertThrows(
			IOException.class,
			() -> client.authenticate(USERNAME, file, passphrase == null ? null : passphrase.toCharArray())
		);
	}

	@Test
	void aConnectionLostDuringTheAuthenticationIsNotARefusal() throws Exception {
		server.setPasswordAuthenticator((_, _, session) -> {
			session.close(true);
			return false;
		});

		assertThrows(IOException.class, this::login);
	}

	@Test
	void theNewPasswordThatAServerAsksForIsNotSent() throws Exception {
		server.setPasswordAuthenticator((_, password, _) -> {
			passwords.add(password);
			throw new PasswordChangeRequiredException("Expired", "New password: ", "en");
		});
		server.start();
		client.connect(TIMEOUT, server.getPort());

		assertFalse(client.authenticate(USERNAME, PASSWORD.toCharArray()));

		assertEquals(List.of(PASSWORD), passwords);
	}

	@Test
	void theWildcardsOfAPathAreNotExpanded() throws Exception {
		Files.writeString(Files.createDirectory(root.resolve("logs")).resolve("app.log"), "12345");
		login();

		assertEquals(1, client.listFiles("/logs", "", 1).size());
		assertEquals(List.of(), client.listFiles("/lo*", "", 1));
		assertThrows(IOException.class, () -> client.readBytes("/logs/ap?.log", 0, 5));
	}

	@Test
	void aFileIsNotListedAsADirectory() throws Exception {
		Files.writeString(Files.createDirectory(root.resolve("logs")).resolve("app.log"), "12345");
		// A directory whose only entry has its name
		Files.createDirectories(root.resolve("same/same"));
		login();

		assertEquals(List.of(), client.listFiles("/logs/app.log", "", 1));
		assertEquals(List.of("/same/same"), client.listSubdirectories("/same", ""));
	}

	@Test
	void windowsPathsAreAbsoluteForSftp() {
		assertEquals("/C:/Windows/Temp/script.bat", SshClient.toSftpPath("C:\\Windows\\Temp\\script.bat"));
		assertEquals("/var/tmp/a\\b.sh", SshClient.toSftpPath("/var/tmp/a\\b.sh"));
	}

	/**
	 * A server whose groups are not larger than 1024 bits.
	 */
	@Test
	void groupExchangeWithASmallGroup() throws Exception {
		// Time, type (safe prime), tests, trials, size - 1, generator, prime: the one of diffie-hellman-group1-sha1
		final String prime = new BigInteger(1, DHGroupData.getP1()).toString(16);
		final Path moduli = Files.writeString(root.resolve("moduli"), "20261226000000 2 6 100 1023 2 " + prime + "\n");
		server.setKeyExchangeFactories(List.of(ServerBuilder.DH2KEX.apply(BuiltinDHFactories.dhgex)));
		// Apache MINA SSHD ignores such a small group, and then sends this same one with this setting
		CoreModuleProperties.ALLOW_DHG1_KEX_FALLBACK.set(server, true);
		CoreModuleProperties.MODULI_URL.set(server, moduli.toUri().toString());

		login();
	}

	@Test
	void anInterruptDoesNotLeaveTheCopiedFiles(@TempDir final Path localDirectory) throws Exception {
		final Path remoteFile = Files.createDirectories(root.resolve("var/tmp")).resolve("script.sh");
		final Thread caller = Thread.currentThread();
		server.setCommandFactory(
			new ScpCommandFactory.Builder().withDelegate((_, command) -> new AbstractCommandSupport(command, null) {
				@Override
				public void start(final ChannelSession channel, final Environment env) throws IOException {
					assertTrue(Files.exists(remoteFile));
					caller.interrupt();
					super.start(channel, env);
				}

				@Override
				public void run() {
					try {
						Thread.sleep(200);
					} catch (InterruptedException e) {
						// Not reached
					}
					onExit(0);
				}
			}).build()
		);
		server.start();
		final File localFile = Files.writeString(localDirectory.resolve("script.sh"), "echo").toFile();

		OsCommandRequestExecutor.runRemoteSshCommand(
			LOCALHOST,
			USERNAME,
			PASSWORD.toCharArray(),
			null,
			"sh " + localFile.getAbsolutePath(),
			10,
			server.getPort(),
			List.of(localFile),
			null,
			DeviceKind.LINUX
		);

		assertFalse(Files.exists(remoteFile));
	}
}
