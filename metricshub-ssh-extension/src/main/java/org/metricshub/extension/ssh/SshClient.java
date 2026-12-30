package org.metricshub.extension.ssh;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub SSH Extension
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2026 MetricsHub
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

import com.jcraft.jsch.Channel;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.ChannelSftp.LsEntry;
import com.jcraft.jsch.DeferredUserAuth;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Logger;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SftpATTRS;
import com.jcraft.jsch.SftpException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.strategy.source.file.ReadResult;

/**
 * One SSH connection to a host: {@link #connect(int, int)}, authenticate, then run commands and access files. The only
 * class of the extension that knows the SSH library, with {@link DeferredUserAuth}.
 * <p>
 * {@link #close()} is required, otherwise the threads of the connection run forever.
 */
@Slf4j
@RequiredArgsConstructor
public class SshClient implements AutoCloseable {

	/**
	 * What old SSH servers need and jsch does not propose by default. These names come after the defaults of jsch: a
	 * recent server still negotiates a recent algorithm.
	 */
	private static final List<String> LEGACY_KEY_EXCHANGES = List.of(
		"diffie-hellman-group-exchange-sha1",
		"diffie-hellman-group14-sha1",
		"diffie-hellman-group1-sha1"
	);
	private static final List<String> LEGACY_KEYS = List.of("ssh-rsa", "ssh-dss");
	private static final List<String> LEGACY_CIPHERS = List.of(
		"blowfish-ctr",
		"aes256-cbc",
		"aes128-cbc",
		"blowfish-cbc",
		"3des-ctr",
		"3des-cbc"
	);
	private static final List<String> LEGACY_MACS = List.of("hmac-md5");

	/**
	 * How long to wait for the exit status once the output of a command has ended, in milliseconds
	 */
	private static final int EXIT_STATUS_TIMEOUT = 5000;

	/**
	 * Hostname of the SSH server to connect to
	 */
	private final String hostname;

	/**
	 * Charset of the output of the commands
	 */
	private final Charset charset;

	private final JSch jsch = new JSch();

	private Session session;

	/**
	 * The progress of the connection and of the authentication
	 */
	private Login login;

	/**
	 * Timeout of the connection, in milliseconds, also used to open the channels of the file operations
	 */
	private int connectionTimeout;

	private boolean authenticated;

	/**
	 * SFTP client (one channel) shared by the file operations, opened on first use and closed by {@link #close()}
	 */
	private volatile ChannelSftp sftpClient;

	/**
	 * Runs {@link Session#connect(int)}, which exchanges the keys and authenticates in one call, on its own thread: it
	 * waits between the two for the credentials.
	 */
	private static class Login implements DeferredUserAuth.Credentials {

		private final CompletableFuture<Void> keysExchanged = new CompletableFuture<>();
		private final CompletableFuture<String> username = new CompletableFuture<>();
		private final CompletableFuture<Void> authenticated = new CompletableFuture<>();

		/**
		 * Set before the username
		 */
		private char[] password;
		private boolean passwordSent;

		void start(final Session session, final int timeout) {
			Thread.ofVirtual().name("ssh-login-" + session.getHost()).start(() -> {
				try {
					session.connect(timeout);
					authenticated.complete(null);
				} catch (Exception | LinkageError e) {
					authenticated.completeExceptionally(e);
				}
			});
		}

		@Override
		public String awaitUsername() {
			keysExchanged.complete(null);
			return username.join();
		}

		@Override
		public byte[] getPasswordBytes() {
			return toBytes(password);
		}

		@Override
		public String getPassword() {
			return null;
		}

		@Override
		public String[] promptKeyboardInteractive(
			final String destination,
			final String name,
			final String instruction,
			final String[] prompt,
			final boolean[] echo
		) {
			final String[] challengeResponse = new String[prompt.length];
			for (int i = 0; i < prompt.length; i++) {
				// An echoed prompt is assumed to ask for the username, a hidden one for the password
				if (echo[i]) {
					challengeResponse[i] = username.join();
				} else if (passwordSent) {
					throw new IllegalStateException("The server asked for the password a second time");
				} else {
					// jsch only takes a String here
					challengeResponse[i] = password != null ? String.valueOf(password) : null;
					passwordSent = true;
				}
			}
			return challengeResponse;
		}

		@Override
		public String getPassphrase() {
			return null;
		}

		@Override
		public boolean promptPassword(final String message) {
			return false;
		}

		@Override
		public boolean promptPassphrase(final String message) {
			return false;
		}

		@Override
		public boolean promptYesNo(final String message) {
			return false;
		}

		@Override
		public void showMessage(final String message) {
			// The banner of the server
		}
	}

	/**
	 * jsch reports the proposals and the negotiated algorithms at the INFO level: too much for each connection.
	 */
	private class DebugLogger implements Logger {

		@Override
		public boolean isEnabled(final int level) {
			return log.isDebugEnabled();
		}

		@Override
		public void log(final int level, final String message) {
			log.debug("Hostname {} - {}", hostname, message);
		}
	}

	/**
	 * Configures a session: the algorithms, no verification of the key of the host, and a single authentication attempt.
	 * The lists start with the defaults of jsch, which the system properties <code>jsch.kex</code>,
	 * <code>jsch.server_host_key</code>, <code>jsch.cipher</code>, <code>jsch.mac</code> and
	 * <code>jsch.client_pubkey</code> replace.
	 *
	 * @param session The session, not connected yet
	 */
	static void configure(final Session session) {
		append(session, "kex", LEGACY_KEY_EXCHANGES);
		append(session, "server_host_key", LEGACY_KEYS);
		append(session, "PubkeyAcceptedAlgorithms", LEGACY_KEYS);
		append(session, "cipher.c2s", LEGACY_CIPHERS);
		append(session, "cipher.s2c", LEGACY_CIPHERS);
		append(session, "mac.c2s", LEGACY_MACS);
		append(session, "mac.s2c", LEGACY_MACS);
		if (System.getProperty("jsch.dhgex_min") == null) {
			// Old servers have no larger group. The preferred size stays the one of jsch
			session.setConfig("dhgex_min", "1024");
		}
		session.setDaemonThread(true);
		session.setConfig("StrictHostKeyChecking", "no");
		// Each refused password counts for the lockout of the account
		session.setConfig("MaxAuthTries", "1");
		session.setConfig("userauth.none", DeferredUserAuth.class.getName());
		session.setConfig("enable_auth_none", "yes");
	}

	/**
	 * Appends algorithms to a list of the configuration, without those it already has.
	 */
	private static void append(final Session session, final String key, final List<String> algorithms) {
		final Set<String> names = new LinkedHashSet<>(Arrays.asList(session.getConfig(key).split(",")));
		names.addAll(algorithms);
		session.setConfig(key, String.join(",", names));
	}

	/**
	 * Connects to the SSH server: exchanges the versions and the keys, without sending any credentials. The key of the
	 * host is not verified.
	 *
	 * @param timeout Timeout in milliseconds
	 * @param port    SSH server port
	 * @throws IOException When the connection fails or when the server does not respond (SocketTimeoutException)
	 */
	public void connect(final int timeout, final int port) throws IOException {
		connectionTimeout = timeout;
		jsch.setInstanceLogger(new DebugLogger());
		// Before the session: close() may run on another thread
		login = new Login();
		try {
			// The username is set by the authentication
			session = jsch.getSession("", hostname, port);
		} catch (JSchException e) {
			throw toIOException(e);
		}
		configure(session);
		session.setUserInfo(login);
		login.start(session, timeout);

		final CompletableFuture<Object> connected = CompletableFuture.anyOf(login.keysExchanged, login.authenticated);
		if (timeout > 0) {
			// The timeout of jsch is the one of each read
			connected.orTimeout(timeout, TimeUnit.MILLISECONDS);
		}
		try {
			connected.join();
		} catch (CompletionException e) {
			close();
			if (e.getCause() instanceof TimeoutException) {
				throw new SocketTimeoutException("The SSH server did not exchange the keys within " + timeout + " ms");
			}
			throw toIOException(e.getCause());
		}
	}

	/**
	 * Converts an exception of jsch: the message, and the root cause as the cause. When no algorithm suits both sides,
	 * the message has those that the server offers.
	 */
	private static IOException toIOException(final Throwable e) {
		return new IOException(e.getMessage(), e.getCause() != null ? e.getCause() : e);
	}

	/**
	 * Disconnects from the SSH server.
	 */
	@Override
	public void close() {
		// Not synchronized: closing the channel is how another thread aborts a pending file operation
		closeSftp();
		if (session != null) {
			session.disconnect();
			// Ends the thread that waits for the credentials
			login.username.completeExceptionally(new IOException("The connection is closed"));
		}
	}

	private void closeSftp() {
		final ChannelSftp sftp = sftpClient;
		sftpClient = null;
		if (sftp != null) {
			sftp.disconnect();
		}
	}

	/**
	 * Authenticates with a private key.
	 *
	 * @param username       The username
	 * @param privateKeyFile The private key file, in the PEM or the OpenSSH format
	 * @param password       The passphrase of the private key, {@code null} when it is not encrypted
	 * @return whether the server accepted the key
	 * @throws IOException When the authentication fails for another reason than a refusal
	 */
	public boolean authenticate(final String username, final File privateKeyFile, final char[] password)
		throws IOException {
		final byte[] passphrase = toBytes(password);
		try {
			jsch.addIdentity(privateKeyFile.getPath(), Files.readAllBytes(privateKeyFile.toPath()), null, passphrase);
			if (jsch.getIdentityRepository().getIdentities().get(0).isEncrypted()) {
				throw new IOException("The private key is encrypted and there is no passphrase: " + privateKeyFile);
			}
		} catch (JSchException e) {
			throw toIOException(e);
		} finally {
			if (passphrase != null) {
				Arrays.fill(passphrase, (byte) 0);
			}
		}
		return authenticate(username, null, "publickey");
	}

	/**
	 * Encodes a password without a String, which would stay in memory until the garbage collection. The caller erases the
	 * result once used.
	 *
	 * @param password The password, or null
	 * @return The password in UTF-8, or null
	 */
	private static byte[] toBytes(final char[] password) {
		if (password == null) {
			return null;
		}
		// At most 3 bytes per char: Charset.encode may need a larger buffer on the way, and leaves the first one in memory
		final ByteBuffer buffer = ByteBuffer.allocate(password.length * 3);
		StandardCharsets.UTF_8.newEncoder()
			.onMalformedInput(CodingErrorAction.REPLACE)
			.encode(CharBuffer.wrap(password), buffer, true);
		final byte[] bytes = Arrays.copyOf(buffer.array(), buffer.position());
		Arrays.fill(buffer.array(), (byte) 0);
		return bytes;
	}

	/**
	 * Authenticates with a password.
	 * <p>
	 * The password is sent at most once: when the server offers the <code>password</code> method, its answer is the
	 * result, and a refused password is never sent again through <code>keyboard-interactive</code>.
	 * <code>keyboard-interactive</code> is used only when the server does not offer <code>password</code>; its
	 * conversation gets the password once, and a second password prompt aborts it and closes the connection.
	 *
	 * @param username The username
	 * @param password The password
	 * @return whether the server accepted the password
	 * @throws IOException When the authentication fails for another reason than a refusal, or when a
	 *                     <code>keyboard-interactive</code> conversation asks for the password a second time (the
	 *                     connection is then closed)
	 */
	public boolean authenticate(final String username, final char[] password) throws IOException {
		return authenticate(username, password, "password,keyboard-interactive");
	}

	/**
	 * Authenticates with the username only.
	 *
	 * @param username The username
	 * @return whether the server accepted the username
	 * @throws IOException When the authentication fails for another reason than a refusal
	 */
	public boolean authenticate(final String username) throws IOException {
		return authenticate(username, null, "");
	}

	/**
	 * Gives the credentials to the session, which waits for them.
	 *
	 * @param username The username
	 * @param password The password, if any
	 * @param methods  The authentication methods, comma-separated: only the first one that the server offers is tried
	 * @return whether the server accepted the credentials
	 * @throws IOException When the authentication fails for another reason than a refusal
	 */
	private boolean authenticate(final String username, final char[] password, final String methods) throws IOException {
		session.setConfig("PreferredAuthentications", methods);
		login.password = password;
		login.username.complete(username);
		try {
			login.authenticated.join();
		} catch (CompletionException e) {
			if (e.getCause() instanceof DeferredUserAuth.RefusedException) {
				log.debug("Hostname {} - {}", hostname, e.getCause().getMessage());
				return false;
			}
			throw toIOException(e.getCause());
		}
		authenticated = true;
		return true;
	}

	/**
	 * Returns the SFTP client of this SSH client, opened on first use and reused until {@link #close()}.
	 * Callers hold the lock of this instance while they use it.
	 *
	 * @return The SFTP client
	 * @throws IOException When the SFTP channel cannot be opened
	 * @throws IllegalStateException When not connected and authenticated yet
	 */
	private ChannelSftp sftp() throws IOException {
		checkIfAuthenticated();
		// A local copy: close() may clear the field from another thread, without the lock
		ChannelSftp sftp = sftpClient;
		if (sftp == null) {
			try {
				sftp = (ChannelSftp) session.openChannel("sftp");
				// One read at a time: jsch would ask for up to 16 blocks, most of them not needed at the end of a log
				sftp.setBulkRequests(1);
				open(sftp, connectionTimeout);
			} catch (JSchException e) {
				throw toIOException(e);
			}
			sftpClient = sftp;
		}
		return sftp;
	}

	/**
	 * Escapes a path: jsch expands the wildcards of its paths.
	 */
	private static String quote(final String path) {
		return path.replaceAll("[\\\\*?]", "\\\\$0");
	}

	/**
	 * Throws a failure of the communication, which has a cause, but not an error status of the server. The channel may
	 * still get the response of the request that failed: the next request opens another one.
	 *
	 * @param e The exception of an SFTP request
	 * @throws IOException When the communication with the remote host failed
	 */
	private void throwIfNotRefused(final SftpException e) throws IOException {
		if (e.getCause() != null) {
			closeSftp();
			throw toIOException(e);
		}
	}

	/**
	 * A regular file listed on the remote system.
	 *
	 * @param path        Path of the file: the listed directory, a slash and the file name
	 * @param size        Size of the file, in bytes
	 * @param mtime       Last modification time of the file, in seconds since the epoch
	 * @param atime       Last access time of the file, in seconds since the epoch
	 * @param permissions Full mode of the file (st_mode, type bits included)
	 */
	public record FileEntry(String path, long size, long mtime, long atime, int permissions) {}

	/**
	 * Removes the trailing slash of a directory path, so that a file name can be appended after a slash.
	 *
	 * @param remoteDirectoryPath The directory path
	 * @return The path without its trailing slash ("/" becomes an empty string)
	 */
	private static String stripTrailingSlash(final String remoteDirectoryPath) {
		return remoteDirectoryPath.endsWith("/")
			? remoteDirectoryPath.substring(0, remoteDirectoryPath.length() - 1)
			: remoteDirectoryPath;
	}

	/**
	 * Lists the entries of a directory. A directory that the host cannot list (missing, denied, removed meanwhile) has
	 * no entry: only a failure of the communication propagates.
	 *
	 * @param sftp                The SFTP client
	 * @param remoteDirectoryPath The path to the directory
	 * @return The entries, "." and ".." excluded
	 * @throws IOException When the communication with the remote host fails
	 */
	private List<LsEntry> ls(final ChannelSftp sftp, final String remoteDirectoryPath) throws IOException {
		try {
			final List<LsEntry> entries = sftp.ls(quote(remoteDirectoryPath))
				.stream()
				.filter(entry -> !entry.getFilename().equals(".") && !entry.getFilename().equals(".."))
				.toList();
			// jsch lists a file as a directory with a single entry: the file
			if (
				entries.size() == 1 &&
					remoteDirectoryPath.endsWith("/" + entries.get(0).getFilename()) &&
					!sftp.stat(quote(remoteDirectoryPath)).isDir()
			) {
				return List.of();
			}
			return entries;
		} catch (SftpException e) {
			throwIfNotRefused(e);
			log.debug("Hostname {} - Unable to list a directory: {}", hostname, e.getMessage());
			return List.of();
		}
	}

	/**
	 * Returns the attributes of a directory entry, those of its target when the entry is a symbolic link.
	 *
	 * @param sftp  The SFTP client
	 * @param path  The path of the entry
	 * @param entry The directory entry
	 * @return The attributes, or null when the entry is a dangling symbolic link or its target cannot be read
	 * @throws IOException When the communication with the remote host fails
	 */
	private SftpATTRS followSymlink(final ChannelSftp sftp, final String path, final LsEntry entry) throws IOException {
		if (!entry.getAttrs().isLink()) {
			return entry.getAttrs();
		}
		try {
			return sftp.stat(quote(path));
		} catch (SftpException e) {
			throwIfNotRefused(e);
			return null;
		}
	}

	/**
	 * Whether the server reported an attribute.
	 *
	 * @param attributes The attributes of a file
	 * @param flag       The flag of the attribute
	 * @return whether the attribute has a value
	 */
	private static boolean has(final SftpATTRS attributes, final int flag) {
		return (attributes.getFlags() & flag) != 0;
	}

	/**
	 * Adds the regular files of a directory to a list: see {@link #listFiles(String, String, int)}.
	 *
	 * @param sftp                The SFTP client
	 * @param remoteDirectoryPath The path to the directory
	 * @param fileMaskPattern     The mask of the file names
	 * @param maxDepth            Levels to list
	 * @param entries             The list to complete
	 * @throws IOException When the communication with the remote host fails
	 */
	private void listSubDirectory(
		final ChannelSftp sftp,
		final String remoteDirectoryPath,
		final Pattern fileMaskPattern,
		final int maxDepth,
		final List<FileEntry> entries
	) throws IOException {
		final String directoryPath = stripTrailingSlash(remoteDirectoryPath);
		for (final LsEntry entry : ls(sftp, remoteDirectoryPath)) {
			final String filePath = directoryPath + "/" + entry.getFilename();

			// READDIR reports lstat attributes: a directory here is never a symbolic link to one, which could loop
			if (entry.getAttrs().isDir()) {
				if (maxDepth > 1) {
					listSubDirectory(sftp, filePath, fileMaskPattern, maxDepth - 1, entries);
				}
				continue;
			}

			if (!fileMaskPattern.matcher(entry.getFilename()).find()) {
				continue;
			}

			final SftpATTRS attributes = followSymlink(sftp, filePath, entry);
			// The server may leave out the size or the times: such an entry is skipped
			if (
				attributes != null &&
					attributes.isReg() &&
					has(attributes, SftpATTRS.SSH_FILEXFER_ATTR_SIZE) &&
					has(attributes, SftpATTRS.SSH_FILEXFER_ATTR_ACMODTIME)
			) {
				entries.add(
					new FileEntry(
						filePath,
						attributes.getSize(),
						Integer.toUnsignedLong(attributes.getMTime()),
						Integer.toUnsignedLong(attributes.getATime()),
						attributes.getPermissions()
					)
				);
			}
		}
	}

	/**
	 * Lists the regular files of the specified directory through SFTP. Symbolic links to regular files are
	 * followed: the entry carries the attributes of the target. Dangling links are skipped. Subdirectories are
	 * found with lstat semantics, so symbolic links to directories are never descended into. Files whose size or
	 * modification time the server does not report are skipped. A directory that the host cannot list has no file.
	 *
	 * @param remoteDirectoryPath The path to the directory to list on the remote host
	 * @param fileMask            A regular expression that the names of the listed files must contain
	 *                            (case-insensitive, {@link java.util.regex.Matcher#find()})
	 * @param maxDepth            Levels to list: 1 lists only the entries of the specified directory, 2 adds those of its
	 *                            subdirectories, and so on (values below 1 behave as 1)
	 * @return The files of the specified directory
	 * @throws IOException When something bad happens while communicating with the remote host
	 * @throws IllegalStateException When not connected and authenticated yet
	 */
	public synchronized List<FileEntry> listFiles(
		final String remoteDirectoryPath,
		final String fileMask,
		final int maxDepth
	) throws IOException {
		final List<FileEntry> entries = new ArrayList<>();
		listSubDirectory(
			sftp(),
			remoteDirectoryPath,
			Pattern.compile(fileMask, Pattern.CASE_INSENSITIVE),
			maxDepth,
			entries
		);
		return entries;
	}

	/**
	 * Lists the subdirectories of the specified directory through SFTP, with lstat semantics: symbolic links to
	 * directories are not listed, so that a walk never descends into a link. A directory that the host cannot list has
	 * no subdirectory.
	 *
	 * @param remoteDirectoryPath The path to the directory to list on the remote host
	 * @param mask                A regular expression that the names of the listed subdirectories must contain
	 *                            (case-insensitive, {@link java.util.regex.Matcher#find()})
	 * @return The paths of the subdirectories: the specified directory, a slash and the subdirectory name
	 * @throws IOException When something bad happens while communicating with the remote host
	 * @throws IllegalStateException When not connected and authenticated yet
	 */
	public synchronized List<String> listSubdirectories(final String remoteDirectoryPath, final String mask)
		throws IOException {
		final Pattern maskPattern = Pattern.compile(mask, Pattern.CASE_INSENSITIVE);
		final String directoryPath = stripTrailingSlash(remoteDirectoryPath);
		// READDIR reports lstat attributes: a symbolic link to a directory is not a directory here
		return ls(sftp(), remoteDirectoryPath).stream()
			.filter(entry -> entry.getAttrs().isDir() && maskPattern.matcher(entry.getFilename()).find())
			.map(entry -> directoryPath + "/" + entry.getFilename())
			.toList();
	}

	/**
	 * Reads up to length bytes of the specified file from offset through SFTP, without going past the size of the
	 * file.
	 *
	 * @param remoteFilePath Path to the file to be read on the remote host
	 * @param offset         Offset to read from
	 * @param length         Maximum number of bytes to read
	 * @return The bytes read (fewer than length at the end of the file, none when offset is beyond the size)
	 * and the size of the file, taken just after it was opened
	 * @throws NoSuchFileException When the file does not exist
	 * @throws IOException When something bad happens while reading the file, or when the path is a directory
	 * @throws IllegalArgumentException When offset or length is negative
	 * @throws IllegalStateException When not connected and authenticated yet
	 */
	public synchronized ReadResult readBytes(final String remoteFilePath, final long offset, final int length)
		throws IOException {
		if (offset < 0 || length < 0) {
			throw new IllegalArgumentException("Negative offset or length: " + offset + ", " + length);
		}
		final ChannelSftp sftp = sftp();
		final String path = quote(remoteFilePath);
		// The size comes after the opening: a file replaced in between by a log rotation keeps its cursor
		try (InputStream input = sftp.get(path, null, offset)) {
			final SftpATTRS attributes = sftp.stat(path);
			// Some servers open a directory and read its raw entries
			if (attributes.isDir()) {
				throw new IOException(remoteFilePath + " is a directory");
			}
			if (!has(attributes, SftpATTRS.SSH_FILEXFER_ATTR_SIZE)) {
				throw new IOException("Couldn't get the size of " + remoteFilePath);
			}
			final long size = attributes.getSize();

			// procfs reports 0 for files that have data: read what is there, up to the requested length
			final long available = size == 0 && attributes.isReg() ? length : Math.max(0, size - offset);
			final byte[] bytes = new byte[(int) Math.min(length, available)];
			int total = 0;
			int count;
			// Fewer bytes when the file shrank. Some servers end a file with an empty answer: readNBytes would never stop
			while (total < bytes.length && (count = input.read(bytes, total, bytes.length - total)) > 0) {
				total += count;
			}
			return new ReadResult(Arrays.copyOf(bytes, total), size);
		} catch (SftpException e) {
			throwIfNotRefused(e);
			// The server refused, but closing the file may have failed after that
			if (e.getSuppressed().length > 0) {
				closeSftp();
			}
			if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) {
				final NoSuchFileException notFound = new NoSuchFileException(remoteFilePath, null, e.getMessage());
				notFound.initCause(e);
				throw notFound;
			}
			throw toIOException(e);
		} catch (IOException e) {
			// A refusal or a failure of the communication, see throwIfNotRefused
			closeSftp();
			throw e;
		}
	}

	/**
	 * Removes files on the remote system, through SFTP or, when it fails, with a command of the system.
	 *
	 * @param remoteFilePaths Paths to the files to be deleted on the remote host
	 * @throws IOException When something bad happens while deleting the files
	 * @throws IllegalStateException When not connected and authenticated yet
	 */
	public synchronized void removeFile(final String[] remoteFilePaths) throws IOException {
		checkIfAuthenticated();
		// A pending interrupt is dropped, see CommandOutput: jsch would fail to open a channel
		Thread.interrupted();

		try {
			// Remove the files
			final ChannelSftp sftp = sftp();
			for (final String remoteFilePath : remoteFilePaths) {
				sftp.rm(quote(toSftpPath(remoteFilePath)));
			}
		} catch (IOException | SftpException e) {
			// Okay, we got an issue here with the SFTP client
			// We're going to try again but with a good old "rm" (or "del") command...
			// The channel may still get a response, see throwIfNotRefused
			closeSftp();
			for (final String remoteFilePath : remoteFilePaths) {
				executeCommand(removeCommand(remoteFilePath), 5000);
			}
		}
	}

	/**
	 * Converts the path of a file to remove: jsch takes a Windows path for a relative one.
	 *
	 * @param path The path of a file on the remote host
	 * @return The path for the SFTP subsystem
	 */
	static String toSftpPath(final String path) {
		return path.matches("[A-Za-z]:\\\\.*") ? "/" + path.replace('\\', '/') : path;
	}

	/**
	 * The command that removes a file of the remote system. The path is quoted: a UNIX shell expands nothing between
	 * single quotes, and a Windows path cannot contain the double quote that would close the string.
	 *
	 * @param path The path of the file: a Windows one starts with the letter of its drive
	 * @return The command
	 */
	static String removeCommand(final String path) {
		return path.matches("[A-Za-z]:.*")
			? "cmd.exe /c del /f /q \"" + path + "\""
			: "/usr/bin/rm -f '" + path.replace("'", "'\\''") + "'";
	}

	/**
	 * Represents the result of a command execution
	 */
	public static class CommandResult {

		/**
		 * Whether the command completed: false when it timed out
		 */
		public boolean success = true;

		/**
		 * The exit code (status) returned by the command (process return code).
		 * <code>null</code> if unsupported by the remote platform.
		 */
		public Integer exitStatus = null;

		/**
		 * The result of the command (stdout and stderr is merged into result)
		 */
		public String result = "";
	}

	/**
	 * The output of a command: jsch writes stdout and stderr to it in the order it receives them, and closes it when the
	 * output or the channel ends.
	 */
	private static class CommandOutput extends ByteArrayOutputStream {

		private final CountDownLatch end = new CountDownLatch(1);

		@Override
		public void close() {
			end.countDown();
		}

		/**
		 * Waits for the end of the output. An interrupt is dropped: the command ends on its own, then the files copied to
		 * the host still have to be removed.
		 *
		 * @param deadline When to give up, in milliseconds since the epoch
		 * @return whether the output ended before the deadline
		 */
		boolean awaitEnd(final long deadline) {
			while (true) {
				try {
					return end.await(deadline - System.currentTimeMillis(), TimeUnit.MILLISECONDS);
				} catch (InterruptedException e) {
					// Dropped
				}
			}
		}
	}

	/**
	 * What jsch says when a channel does not open, without telling a refusal from the lack of an answer
	 */
	private static final String NOT_OPENED = "channel is not opened.";

	/**
	 * What jsch says when the connection is lost before the channel opens, or when the server refuses the channel or its
	 * command
	 */
	private static final Set<String> NOT_SENT = Set.of("session is down", NOT_OPENED, "failed to send channel request");

	/**
	 * The host did not get the command: it can be sent again, on another connection.
	 */
	public static class CommandNotSentException extends IOException {

		private static final long serialVersionUID = 1L;

		CommandNotSentException(final String message, final Throwable cause) {
			super(message, cause);
		}
	}

	/**
	 * @return whether the connection is up, as far as the client knows
	 */
	public boolean isConnected() {
		return session != null && session.isConnected();
	}

	/**
	 * Creates the channel of a command, not connected yet. DO NOT request a PTY: the commands would hang on AIX. The
	 * command is sent in ISO-8859-1, like the names of the files copied by {@link #scp}, which it refers to.
	 */
	private ChannelExec openExecChannel(final String command) throws IOException {
		checkIfAuthenticated();
		try {
			final ChannelExec channel = (ChannelExec) session.openChannel("exec");
			if (channel == null) {
				// The connection is being closed
				throw new CommandNotSentException("session is down", null);
			}
			channel.setCommand(command.getBytes(StandardCharsets.ISO_8859_1));
			return channel;
		} catch (JSchException e) {
			throw new CommandNotSentException(e.getMessage(), e);
		}
	}

	/**
	 * Opens a channel and starts its command or its subsystem. When the connection is lost, jsch would still wait for the
	 * answer of the server until the timeout: it is woken up.
	 *
	 * @param channel The channel
	 * @param timeout Timeout in milliseconds
	 * @throws CommandNotSentException When the server refuses, or when the connection is lost before the channel opens
	 * @throws InterruptedIOException  When the thread is interrupted: the caller gave up
	 * @throws JSchException           When the server does not answer, or for any other failure
	 */
	private void open(final Channel channel, final int timeout) throws IOException, JSchException {
		final long start = System.nanoTime();
		final Thread watcher = Thread.startVirtualThread(() -> {
			try {
				while (session.isConnected()) {
					Thread.sleep(50);
				}
				synchronized (channel) {
					channel.notifyAll();
				}
			} catch (InterruptedException e) {
				// The channel is open, or not: nothing waits anymore
			}
		});
		try {
			channel.connect(timeout);
			if (!session.isConnected()) {
				// jsch does not close a channel that opens while the session disconnects: its output would never end
				channel.disconnect();
			}
		} catch (JSchException e) {
			// jsch closes the channel that the server refuses
			if (NOT_OPENED.equals(e.getMessage()) && !channel.isClosed()) {
				// A wait may end a bit early
				if (System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(timeout - 100L)) {
					throw new InterruptedIOException("Interrupted while opening a channel");
				}
				throw e;
			}
			// The connection may also be lost while the request is being written
			if (NOT_SENT.contains(e.getMessage()) || e.getCause() instanceof IOException) {
				throw new CommandNotSentException(e.getMessage(), e.getCause() != null ? e.getCause() : e);
			}
			throw e;
		} finally {
			watcher.interrupt();
		}
	}

	/**
	 * Executes a command through the SSH connection
	 *
	 * @param command The command to be executed
	 * @param timeout Milliseconds after which the command is considered failed
	 * @return a CommandResult object with the result of the execution
	 * @throws IllegalStateException when the connection is not established first
	 * @throws CommandNotSentException when the server does not open a channel for the command, or refuses the command
	 * @throws IOException when there is a problem while communicating with the remote system
	 */
	public CommandResult executeCommand(final String command, final int timeout) throws IOException {
		final ChannelExec channel = openExecChannel(command);
		final CommandOutput output = new CommandOutput();
		channel.setOutputStream(output);
		channel.setErrStream(output);

		final CommandResult commandResult = new CommandResult();
		// If no timeout, we use the max long value for the time when we're supposed to stop
		final long timeoutTime = timeout > 0 ? System.currentTimeMillis() + timeout : Long.MAX_VALUE;
		try {
			// Run the command
			open(channel, timeout);
			commandResult.success = output.awaitEnd(timeoutTime);
			if (commandResult.success) {
				commandResult.exitStatus = awaitExitStatus(channel);
				commandResult.result = output.toString(charset);
			}
		} catch (JSchException e) {
			if (System.currentTimeMillis() < timeoutTime) {
				throw toIOException(e);
			}
			commandResult.success = false;
		} finally {
			channel.disconnect();
		}
		if (!commandResult.success) {
			commandResult.result = "Timeout (" + timeout / 1000 + " seconds)";
		}
		return commandResult;
	}

	/**
	 * Waits for the exit status of a command, which may come after the end of its output.
	 *
	 * @param channel The channel of the command
	 * @return The exit status, or null when the server closed the channel without it
	 */
	private static Integer awaitExitStatus(final ChannelExec channel) {
		final long deadline = System.currentTimeMillis() + EXIT_STATUS_TIMEOUT;
		while (channel.getExitStatus() == -1 && !channel.isClosed() && System.currentTimeMillis() < deadline) {
			try {
				Thread.sleep(10);
			} catch (InterruptedException e) {
				// Dropped, see CommandOutput
			}
		}
		return channel.getExitStatus() == -1 ? null : channel.getExitStatus();
	}

	/**
	 * Copies a file to the remote host through SCP: some hosts have no SFTP subsystem.
	 *
	 * @param localFilePath   Path to the local file
	 * @param remoteFilename  Name of the file on the remote host
	 * @param remoteDirectory Directory of the file on the remote host
	 * @param fileMode        Mode of the file on the remote host, in octal on 4 digits
	 * @param timeout         Timeout of the answer to the scp command, in milliseconds
	 * @throws SocketTimeoutException When the host does not answer
	 * @throws IOException When the copy fails
	 * @throws IllegalStateException When not connected and authenticated yet
	 */
	public void scp(
		final String localFilePath,
		final String remoteFilename,
		final String remoteDirectory,
		final String fileMode,
		final int timeout
	) throws IOException {
		final byte[] content = Files.readAllBytes(Path.of(localFilePath));
		final ChannelExec channel = openExecChannel("scp -t -d " + remoteDirectory);
		try {
			final InputStream input = channel.getInputStream();
			final OutputStream output = channel.getOutputStream();
			open(channel, timeout);
			checkScpResponse(input);
			output.write(
				("C" + fileMode + " " + content.length + " " + remoteFilename + "\n").getBytes(StandardCharsets.ISO_8859_1)
			);
			output.flush();
			checkScpResponse(input);
			output.write(content);
			output.write(0);
			output.flush();
			checkScpResponse(input);
			output.write("E\n".getBytes(StandardCharsets.ISO_8859_1));
			output.flush();
		} catch (InterruptedIOException e) {
			throw e;
		} catch (JSchException e) {
			// Neither a refusal nor a lost connection, see open()
			throw (IOException) new SocketTimeoutException("Error during SCP transfer: " + e.getMessage()).initCause(e);
		} catch (IOException e) {
			throw new IOException("Error during SCP transfer: " + e.getMessage(), e);
		} finally {
			channel.disconnect();
		}
	}

	/**
	 * Reads a response of the remote scp command: 0, or 1 (error) followed by a line of text.
	 *
	 * @param input The output of the remote scp command
	 * @throws IOException When the response is an error, or when the command ended
	 */
	private static void checkScpResponse(final InputStream input) throws IOException {
		final int code = readScpByte(input);
		if (code == 0) {
			return;
		}
		if (code == -1) {
			throw new IOException("Remote scp terminated unexpectedly.");
		}
		if (code != 1) {
			// For example the text of a login script. No line to wait for: it may never end
			throw new IOException("Remote scp sent an unexpected response (" + code + ").");
		}
		final ByteArrayOutputStream message = new ByteArrayOutputStream();
		for (int c = readScpByte(input); c != -1 && c != '\n'; c = readScpByte(input)) {
			message.write(c);
		}
		throw new IOException(
			"Remote scp terminated with error (" + message.toString(StandardCharsets.UTF_8).trim() + ")."
		);
	}

	/**
	 * Reads a byte. An interrupt is dropped: the caller does not remove a file whose copy is cut short.
	 */
	private static int readScpByte(final InputStream input) throws IOException {
		while (true) {
			try {
				return input.read();
			} catch (InterruptedIOException e) {
				// Dropped
			}
		}
	}

	/**
	 * Checks that the connection is established and authenticated.
	 */
	private void checkIfAuthenticated() {
		if (!authenticated) {
			throw new IllegalStateException("Authentication is required first");
		}
	}
}
