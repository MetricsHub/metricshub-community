package org.metricshub.extension.oscommand;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub OS Command Extension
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

import com.trilead.ssh2.ChannelCondition;
import com.trilead.ssh2.Connection;
import com.trilead.ssh2.InteractiveCallback;
import com.trilead.ssh2.SCPClient;
import com.trilead.ssh2.SFTPException;
import com.trilead.ssh2.SFTPv3Client;
import com.trilead.ssh2.SFTPv3DirectoryEntry;
import com.trilead.ssh2.SFTPv3FileAttributes;
import com.trilead.ssh2.SFTPv3FileHandle;
import com.trilead.ssh2.Session;
import com.trilead.ssh2.sftp.ErrorCodes;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.strategy.source.file.ReadResult;

/**
 * One SSH connection to a host: {@link #connect(int, int)}, authenticate, then run commands and access files. The only
 * class that knows the SSH library: none of its types is in a signature.
 * <p>
 * {@link #close()} is required, otherwise the listener thread of the connection runs forever.
 */
@Slf4j
@RequiredArgsConstructor
public class SshClient implements AutoCloseable {

	private static final int READ_BUFFER_SIZE = 8192;

	/**
	 * Size of the SFTP read requests: 32 KiB, the largest read sshlib accepts
	 */
	private static final int SFTP_READ_SIZE = 32768;

	/**
	 * Hostname of the SSH server to connect to
	 */
	private final String hostname;

	/**
	 * Charset of the output of the commands
	 */
	private final Charset charset;

	private Connection sshConnection;

	/**
	 * Session object that needs to be closed when we disconnect
	 */
	private Session sshSession;

	/**
	 * SFTP client (one channel) shared by the file operations, opened on first use and closed by {@link #close()}
	 */
	private volatile SFTPv3Client sftpClient;

	/**
	 * Connects to the SSH server: exchanges the versions and the keys, without sending any credentials. The key of the
	 * host is not verified.
	 *
	 * @param timeout Timeout in milliseconds
	 * @param port    SSH server port
	 * @throws IOException When the connection fails or when the server does not respond (SocketTimeoutException)
	 */
	public void connect(final int timeout, final int port) throws IOException {
		sshConnection = new Connection(hostname, port);
		sshConnection.connect(null, timeout, timeout);
	}

	/**
	 * Disconnects from the SSH server.
	 */
	@Override
	public void close() {
		// Not synchronized: closing the channel is how another thread aborts a pending file operation
		final SFTPv3Client sftp = sftpClient;
		sftpClient = null;
		if (sftp != null) {
			sftp.close();
		}
		if (sshSession != null) {
			sshSession.close();
		}
		if (sshConnection != null) {
			sshConnection.close();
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
		return (sshConnection.isAuthMethodAvailable(username, "publickey") &&
			sshConnection.authenticateWithPublicKey(
				username,
				privateKeyFile,
				password != null ? String.valueOf(password) : null
			));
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
		final String passwordString = password != null ? String.valueOf(password) : null;

		if (sshConnection.isAuthMethodAvailable(username, "password")) {
			return sshConnection.authenticateWithPassword(username, passwordString);
		}

		if (sshConnection.isAuthMethodAvailable(username, "keyboard-interactive")) {
			return sshConnection.authenticateWithKeyboardInteractive(username, new InteractiveCallback() {
				private boolean passwordSent;

				@Override
				public String[] replyToChallenge(
					final String name,
					final String instruction,
					final int numPrompts,
					final String[] prompt,
					final boolean[] echo
				) {
					final String[] challengeResponse = new String[numPrompts];
					for (int i = 0; i < numPrompts; i++) {
						// An echoed prompt is assumed to ask for the username, a hidden one for the password
						if (echo[i]) {
							challengeResponse[i] = username;
						} else if (passwordSent) {
							throw new IllegalStateException("The server asked for the password a second time");
						} else {
							challengeResponse[i] = passwordString;
							passwordSent = true;
						}
					}
					return challengeResponse;
				}
			});
		}

		// If none of the above methods are available, just quit
		return false;
	}

	/**
	 * Authenticates with the username only.
	 *
	 * @param username The username
	 * @return whether the server accepted the username
	 * @throws IOException When the authentication fails for another reason than a refusal
	 */
	public boolean authenticate(final String username) throws IOException {
		return sshConnection.authenticateWithNone(username);
	}

	/**
	 * Returns the SFTP client of this SSH client, opened on first use and reused until {@link #close()}.
	 * Callers hold the lock of this instance while they use it.
	 *
	 * @return The SFTP client
	 * @throws IOException When the SFTP channel cannot be opened
	 * @throws IllegalStateException When not connected and authenticated yet
	 */
	private SFTPv3Client sftp() throws IOException {
		checkIfAuthenticated();
		// A local copy: close() may clear the field from another thread, without the lock
		SFTPv3Client sftp = sftpClient;
		if (sftp == null) {
			sftp = new SFTPv3Client(sshConnection);
			sftpClient = sftp;
		}
		return sftp;
	}

	/**
	 * A regular file listed on the remote system.
	 *
	 * @param path        Path of the file: the listed directory, a slash and the file name
	 * @param size        Size of the file, in bytes
	 * @param mtime       Last modification time of the file, in seconds since the epoch
	 * @param atime       Last access time of the file, in seconds since the epoch, or 0 when the server did not report it
	 * @param permissions Full mode of the file (st_mode, type bits included), or -1 when the server did not report it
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
	private List<SFTPv3DirectoryEntry> ls(final SFTPv3Client sftp, final String remoteDirectoryPath) throws IOException {
		try {
			return sftp.ls(remoteDirectoryPath)
				.stream()
				.filter(entry -> !entry.filename.equals(".") && !entry.filename.equals(".."))
				.toList();
		} catch (SFTPException e) {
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
	private static SFTPv3FileAttributes followSymlink(
		final SFTPv3Client sftp,
		final String path,
		final SFTPv3DirectoryEntry entry
	) throws IOException {
		if (!entry.attributes.isSymlink()) {
			return entry.attributes;
		}
		try {
			return sftp.stat(path);
		} catch (SFTPException e) {
			return null;
		}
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
		final SFTPv3Client sftp,
		final String remoteDirectoryPath,
		final Pattern fileMaskPattern,
		final int maxDepth,
		final List<FileEntry> entries
	) throws IOException {
		final String directoryPath = stripTrailingSlash(remoteDirectoryPath);
		for (final SFTPv3DirectoryEntry entry : ls(sftp, remoteDirectoryPath)) {
			final String filePath = directoryPath + "/" + entry.filename;

			// READDIR reports lstat attributes: a directory here is never a symbolic link to one, which could loop
			if (entry.attributes.isDirectory()) {
				if (maxDepth > 1) {
					listSubDirectory(sftp, filePath, fileMaskPattern, maxDepth - 1, entries);
				}
				continue;
			}

			if (!fileMaskPattern.matcher(entry.filename).find()) {
				continue;
			}

			final SFTPv3FileAttributes attributes = followSymlink(sftp, filePath, entry);
			// The server may leave out the size or the times: an entry without size or mtime is skipped, a missing
			// atime is 0
			if (attributes != null && attributes.isRegularFile() && attributes.size != null && attributes.mtime != null) {
				entries.add(
					new FileEntry(
						filePath,
						attributes.size,
						attributes.mtime,
						attributes.atime != null ? attributes.atime : 0,
						attributes.permissions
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
			.filter(entry -> entry.attributes.isDirectory() && maskPattern.matcher(entry.filename).find())
			.map(entry -> directoryPath + "/" + entry.filename)
			.toList();
	}

	/**
	 * Reads up to length bytes of the specified file from offset through SFTP, without going past the size of the file
	 * when it was opened.
	 *
	 * @param remoteFilePath Path to the file to be read on the remote host
	 * @param offset         Offset to read from
	 * @param length         Maximum number of bytes to read
	 * @return The bytes read (fewer than length at the end of the file, none when offset is beyond the size)
	 * and the size of the file when it was opened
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
		final SFTPv3Client sftp = sftp();
		final SFTPv3FileHandle handle;
		try {
			handle = sftp.openFileRO(remoteFilePath);
		} catch (SFTPException e) {
			if (e.getServerErrorCode() == ErrorCodes.SSH_FX_NO_SUCH_FILE) {
				final NoSuchFileException notFound = new NoSuchFileException(remoteFilePath, null, e.getMessage());
				notFound.initCause(e);
				throw notFound;
			}
			throw e;
		}

		try {
			final SFTPv3FileAttributes attributes = sftp.fstat(handle);
			// Some servers open a directory and read its raw entries
			if (attributes.isDirectory()) {
				throw new IOException(remoteFilePath + " is a directory");
			}
			final Long size = attributes.size;
			if (size == null) {
				throw new IOException("Couldn't get the size of " + remoteFilePath);
			}

			if (size == 0 && attributes.isRegularFile()) {
				// procfs reports 0 for files that have data: read what is there, up to the requested length
				return new ReadResult(readToEnd(sftp, handle, offset, length), 0);
			}

			final byte[] bytes = new byte[(int) Math.max(0, Math.min(length, size - offset))];
			int total = 0;
			while (total < bytes.length) {
				final int bytesRead = sftp.read(
					handle,
					offset + total,
					bytes,
					total,
					Math.min(bytes.length - total, SFTP_READ_SIZE)
				);
				if (bytesRead <= 0) {
					// The file shrank since it was opened
					break;
				}
				total += bytesRead;
			}
			return new ReadResult(total == bytes.length ? bytes : Arrays.copyOf(bytes, total), size);
		} finally {
			sftp.closeFile(handle);
		}
	}

	/**
	 * Reads an open file from offset until its end or length bytes, whichever comes first.
	 *
	 * @param sftp   The SFTP client
	 * @param handle Handle of the open file
	 * @param offset Offset to read from
	 * @param length Maximum number of bytes to read
	 * @return The bytes read
	 * @throws IOException When the file cannot be read
	 */
	private static byte[] readToEnd(
		final SFTPv3Client sftp,
		final SFTPv3FileHandle handle,
		final long offset,
		final int length
	) throws IOException {
		final ByteArrayOutputStream output = new ByteArrayOutputStream();
		final byte[] buffer = new byte[SFTP_READ_SIZE];
		int total = 0;
		while (total < length) {
			final int bytesRead = sftp.read(handle, offset + total, buffer, 0, Math.min(length - total, SFTP_READ_SIZE));
			if (bytesRead <= 0) {
				break;
			}
			total += bytesRead;
			output.write(buffer, 0, bytesRead);
		}
		return output.toByteArray();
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

		try {
			// Remove the files
			final SFTPv3Client sftp = sftp();
			for (final String remoteFilePath : remoteFilePaths) {
				sftp.rm(remoteFilePath);
			}
		} catch (IOException e) {
			// Okay, we got an issue here with the SFTP client
			// We're going to try again but with a good old "rm" (or "del") command...

			Session rmSession = null;
			try {
				for (final String remoteFilePath : remoteFilePaths) {
					rmSession = sshConnection.openSession();
					rmSession.execCommand(removeCommand(remoteFilePath));
					rmSession.waitForCondition(ChannelCondition.CLOSED | ChannelCondition.EOF, 5000);
				}
			} finally {
				if (rmSession != null) {
					rmSession.close();
				}
			}
		}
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
	 * Executes a command through the SSH connection
	 *
	 * @param command The command to be executed
	 * @param timeout Milliseconds after which the command is considered failed
	 * @return a CommandResult object with the result of the execution
	 * @throws IllegalStateException when the connection is not established first
	 * @throws IOException when there is a problem while communicating with the remote system
	 */
	public CommandResult executeCommand(final String command, final int timeout) throws IOException {
		checkIfAuthenticated();
		sshSession = sshConnection.openSession();

		final InputStream stdout = sshSession.getStdout();
		final InputStream stderr = sshSession.getStderr();
		// DO NOT request for a PTY, as Trilead SSH's execCommand() would get stuck on AIX...

		final CommandResult commandResult = new CommandResult();
		final ByteArrayOutputStream output = new ByteArrayOutputStream();

		// If no timeout, we use the max long value for the time when we're supposed to stop
		final long timeoutTime = timeout > 0 ? System.currentTimeMillis() + timeout : Long.MAX_VALUE;

		// Run the command
		sshSession.execCommand(command);

		int condition = 0;
		long currentTime;
		while (
			(condition & (ChannelCondition.CLOSED | ChannelCondition.EOF)) == 0 &&
				(currentTime = System.currentTimeMillis()) < timeoutTime
		) {
			// Wait for new data (timeout = 5 seconds)
			condition = sshSession.waitForCondition(
				ChannelCondition.STDOUT_DATA | ChannelCondition.STDERR_DATA | ChannelCondition.EOF | ChannelCondition.CLOSED,
				Math.min(timeoutTime - currentTime, 5000)
			);

			// Get the available data (if any)
			if ((condition & ChannelCondition.STDOUT_DATA) != 0) {
				transferAvailableBytes(stdout, output);
			}
			if ((condition & ChannelCondition.STDERR_DATA) != 0) {
				transferAvailableBytes(stderr, output);
			}
		}

		if (System.currentTimeMillis() >= timeoutTime) {
			// If we exceeded the timeout, we're not successful
			commandResult.success = false;
			commandResult.result = "Timeout (" + timeout / 1000 + " seconds)";
		} else {
			// Read exit status, when available
			condition = sshSession.waitForCondition(ChannelCondition.EXIT_STATUS, 5000);
			if ((condition & ChannelCondition.EXIT_STATUS) != 0) {
				commandResult.exitStatus = sshSession.getExitStatus();
			}
			commandResult.result = output.toString(charset);
		}

		return commandResult;
	}

	/**
	 * Copies a file to the remote host through SCP: some hosts have no SFTP subsystem.
	 *
	 * @param localFilePath   Path to the local file
	 * @param remoteFilename  Name of the file on the remote host
	 * @param remoteDirectory Directory of the file on the remote host
	 * @param fileMode        Mode of the file on the remote host, in octal on 4 digits
	 * @throws IOException When the copy fails
	 * @throws IllegalStateException When not connected and authenticated yet
	 */
	public void scp(
		final String localFilePath,
		final String remoteFilename,
		final String remoteDirectory,
		final String fileMode
	) throws IOException {
		checkIfAuthenticated();
		new SCPClient(sshConnection).put(localFilePath, remoteFilename, remoteDirectory, fileMode);
	}

	/**
	 * Checks that the connection is established and authenticated.
	 */
	private void checkIfAuthenticated() {
		if (sshConnection == null || !sshConnection.isAuthenticationComplete()) {
			throw new IllegalStateException("Authentication is required first");
		}
	}

	/**
	 * Copies the bytes available in the input stream to the output stream.
	 *
	 * @param inputStream  The input stream
	 * @param outputStream The output stream
	 * @throws IOException When an I/O error occurred
	 */
	private static void transferAvailableBytes(final InputStream inputStream, final OutputStream outputStream)
		throws IOException {
		final byte[] buffer = new byte[READ_BUFFER_SIZE];
		int bytesRead;
		while (inputStream.available() > 0 && (bytesRead = inputStream.read(buffer)) > 0) {
			outputStream.write(buffer, 0, bytesRead);
		}
	}
}
