package org.metricshub.extension.ssh;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub SSH Extension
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

import static org.metricshub.engine.common.helpers.StringHelper.protectCaseInsensitiveRegex;
import static org.springframework.util.Assert.isTrue;

import io.opentelemetry.instrumentation.annotations.SpanAttribute;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.common.helpers.LoggingHelper;
import org.metricshub.engine.connector.model.common.DeviceKind;

/**
 * Provides functionality to execute remote SSH commands, manage SSH authentication, and transfer files to remote hosts.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class SshRequestExecutor {

	private static final String SSH_FILE_MODE = "0700";
	private static final String SSH_REMOTE_DIRECTORY = "/var/tmp/";
	private static final String WINDOWS_SSH_REMOTE_DIRECTORY = "C:\\Windows\\Temp\\";

	/**
	 * Use ssh-client in order to run ssh command.
	 *
	 * @param hostname         The hostname or IP address to connect to.
	 * @param username         The SSH username.
	 * @param password         The SSH password as a character array.
	 * @param keyFilePath      The path to the SSH key file.
	 * @param command          The SSH command to execute.
	 * @param timeout          The timeout for the command execution in seconds.
	 * @param port             The SSH port number.
	 * @param localFiles       List of local files to be transferred to the remote host.
	 * @param noPasswordCommand The command to execute without password.
	 * @return The result of the SSH command.
	 * @throws ClientException If an error occurs during the SSH command execution.
	 */
	@WithSpan("SSH")
	public static String runRemoteSshCommand(
		@NonNull @SpanAttribute("host.hostname") final String hostname,
		@NonNull @SpanAttribute("ssh.username") final String username,
		final char[] password,
		@SpanAttribute("ssh.key_file_path") final File keyFilePath,
		final String command,
		@SpanAttribute("ssh.timeout") final long timeout,
		@SpanAttribute("ssh.port") final Integer port,
		@SpanAttribute("ssh.local_files") final List<File> localFiles,
		@SpanAttribute("ssh.command") final String noPasswordCommand,
		@SpanAttribute("ssh.host_type") final DeviceKind hostType
	) throws ClientException {
		LoggingHelper.trace(
			() -> log.trace(
				"Executing Remote SSH command:\n- hostname: {}\n- username: {}\n- key-file-path: {}\n" + // NOSONAR
					"- command: {}\n- timeout: {} s\n- local-files: {}\n",
				hostname,
				username,
				keyFilePath,
				command,
				timeout,
				port,
				localFiles
			)
		);

		isTrue(command != null && !command.trim().isEmpty(), "Command cannot be null nor empty.");
		isTrue(timeout > 0, "Timeout cannot be negative nor zero.");

		try (SshClient sshClient = connect(hostname, username, password, keyFilePath, timeout, port)) {
			return runCommand(
				sshClient,
				hostname,
				username,
				command,
				timeout,
				localFiles,
				noPasswordCommand,
				hostType
			).result;
		} catch (final IOException e) {
			throw failure(e, noPasswordCommand == null ? command : noPasswordCommand, username, hostname);
		}
	}

	/**
	 * Connects to an SSH server and authenticates.
	 *
	 * @param hostname    The hostname or IP address to connect to.
	 * @param username    The SSH username.
	 * @param password    The SSH password as a character array.
	 * @param keyFilePath The path to the SSH key file.
	 * @param timeout     The timeout of the connection in seconds.
	 * @param port        The SSH port number.
	 * @return The connection, which the caller closes.
	 * @throws IOException     When the server cannot be reached.
	 * @throws ClientException When the authentication fails.
	 */
	static SshClient connect(
		final String hostname,
		final String username,
		final char[] password,
		final File keyFilePath,
		final long timeout,
		final int port
	) throws IOException, ClientException {
		final SshClient sshClient = createSshClientInstance(hostname);
		boolean authenticated = false;
		try {
			sshClient.connect((int) (timeout * 1000), port);

			if (password == null) {
				log.warn("Hostname {} - Password could not be read. Using an empty password instead.", hostname);
			}
			authenticateSsh(sshClient, hostname, username, password, keyFilePath);
			authenticated = true;
			return sshClient;
		} finally {
			if (!authenticated) {
				sshClient.close();
			}
		}
	}

	/**
	 * Runs a command on an open connection: copies its files to the host, executes it, and removes the files.
	 *
	 * @param sshClient         The connection, authenticated.
	 * @param hostname          The hostname, for the messages.
	 * @param username          The username, for the messages.
	 * @param command           The command to execute.
	 * @param timeout           The timeout of the command in seconds.
	 * @param localFiles        The local files that the command refers to.
	 * @param noPasswordCommand The command with the password masked.
	 * @param hostType          The type of the host, which gives its temporary directory.
	 * @return The result of the command.
	 * @throws IOException     When the communication with the host fails.
	 * @throws ClientException When the command times out.
	 */
	static SshClient.CommandResult runCommand(
		final SshClient sshClient,
		final String hostname,
		final String username,
		final String command,
		final long timeout,
		final List<File> localFiles,
		final String noPasswordCommand,
		final DeviceKind hostType
	) throws IOException, ClientException {
		// Choose the temporary directory according to the OS (Windows Temp or Unix temp)
		final String remoteDirectory = hostType == DeviceKind.WINDOWS ? WINDOWS_SSH_REMOTE_DIRECTORY : SSH_REMOTE_DIRECTORY;
		final String updatedCommand = updateCommandWithLocalList(command, localFiles, remoteDirectory);

		// The paths of the remote files to remove
		final List<String> remoteFilePaths = new ArrayList<>();
		try {
			if (localFiles != null) {
				for (final File file : localFiles) {
					final String filename = file.getName();
					try {
						sshClient.scp(file.getAbsolutePath(), filename, remoteDirectory, SSH_FILE_MODE, (int) (timeout * 1000));
					} catch (SocketTimeoutException e) {
						throw new ClientException(e.getMessage(), e);
					} catch (InterruptedIOException e) {
						throw e;
					} catch (IOException e) {
						throw new SshClient.CommandNotSentException(e.getMessage(), e.getCause());
					}
					remoteFilePaths.add(remoteDirectory + filename);
				}
			}

			final long startTime = System.currentTimeMillis();
			final SshClient.CommandResult commandResult = sshClient.executeCommand(updatedCommand, (int) (timeout * 1000));
			final long responseTime = System.currentTimeMillis() - startTime;

			if (!commandResult.success) {
				final String message = String.format(
					"Hostname %s - Command \"%s\" failed with result %s.",
					hostname,
					noPasswordCommand == null
						? updatedCommand
						: updateCommandWithLocalList(noPasswordCommand, localFiles, remoteDirectory),
					commandResult.result
				);
				log.error(message);
				// SshClient reports a timeout of the execution, its only failure, with success = false
				throw new ClientException(message, new TimeoutException(commandResult.result));
			}

			LoggingHelper.trace(
				() -> log.trace(
					"Executed Remote SSH command:\n- Hostname: {}\n- Username: {}\n" + // NOSONAR
						"- Command: {}\n- Timeout: {} s\n- Local-files: {}\n- Result:\n{}\n- response-time: {}\n",
					hostname,
					username,
					command,
					timeout,
					localFiles,
					commandResult.result,
					responseTime
				)
			);
			return commandResult;
		} finally {
			removeCopiedRemoteFiles(sshClient, remoteFilePaths, hostname, username);
		}
	}

	/**
	 * Logs the failure of a command and names the command in the exception.
	 *
	 * @param e                 What failed.
	 * @param noPasswordCommand The command with the password masked.
	 * @param username          The SSH username.
	 * @param hostname          The hostname.
	 * @return The exception to throw.
	 */
	static ClientException failure(
		final IOException e,
		final String noPasswordCommand,
		final String username,
		final String hostname
	) {
		final String message = String.format(
			"Failed to run SSH command '%s' as %s on %s.",
			noPasswordCommand,
			username,
			hostname
		);
		log.error("Hostname {} - {}. Exception message: {}.", hostname, message, e.getMessage());
		// The cause of the SSH library wrapper is the root cause; the exception itself when it has none
		return new ClientException(message, e.getCause() instanceof Exception cause ? cause : e);
	}

	/**
	 * Removes all remote files that were copied to the remote host.
	 *
	 * @param sshClient       The connection to the host.
	 * @param remoteFilePaths The paths of remote files to be removed.
	 * @param hostname        The hostname or IP address used for logging.
	 * @param username        The username used for logging.
	 */
	private static void removeCopiedRemoteFiles(
		final SshClient sshClient,
		final List<String> remoteFilePaths,
		final String hostname,
		final String username
	) {
		if (remoteFilePaths.isEmpty()) {
			return;
		}

		// Removes all remote files
		log.debug("Hostname {} - Removing remote files {}.", hostname, remoteFilePaths);
		try {
			// Removes the specified files on the remote system
			sshClient.removeFile(remoteFilePaths.toArray(new String[remoteFilePaths.size()]));
		} catch (Exception e) {
			log.error(
				"Hostname {} - Failed to remove remote files {} as {} on {}. Exception message: {}.",
				hostname,
				remoteFilePaths,
				username,
				hostname,
				e.getMessage()
			);
			log.debug("Hostname {} - Exception: ", hostname, e);
		}
	}

	/**
	 * Authenticate SSH with:
	 * <ul>
	 * 	<li>username, privateKey and password first</li>
	 * 	<li>username and password</li>
	 * 	<li>username only</li>
	 * </ul>
	 *
	 * @param sshClient  The SSH client
	 * @param hostname   The hostname
	 * @param username   The username
	 * @param password   The password
	 * @param privateKey The private key file
	 * @throws SshAuthenticationException If the server refused the credentials.
	 * @throws ClientException If an error occurred.
	 */
	public static void authenticateSsh(
		final SshClient sshClient,
		final String hostname,
		final String username,
		final char[] password,
		final File privateKey
	) throws ClientException {
		final String message = String.format(
			"Hostname %s - Authentication as %s has failed with %s.",
			hostname,
			username,
			privateKey != null ? privateKey.getAbsolutePath() : null
		);
		final boolean authenticated;
		try {
			if (privateKey != null) {
				authenticated = sshClient.authenticate(username, privateKey, password);
			} else if (password != null && password.length > 0) {
				authenticated = sshClient.authenticate(username, password);
			} else {
				authenticated = sshClient.authenticate(username);
			}
		} catch (final Exception e) {
			log.error("Hostname {} - {}. Exception : {}.", hostname, message, e.getMessage());
			throw new ClientException(message, e);
		}

		if (!authenticated) {
			log.error(message);
			throw new SshAuthenticationException(message);
		}
	}

	/**
	 * Checks that the SSH server of the host answers: connects to it, which exchanges the versions and the keys
	 * without sending any credentials, then disconnects.
	 *
	 * @param hostname         The hostname or IP address to connect to.
	 * @param sshConfiguration The SSH configuration, for its port.
	 * @param timeout          The timeout of the connection in seconds.
	 * @throws ClientException When the SSH server does not answer.
	 */
	public static void checkSshConnection(
		final String hostname,
		final SshConfiguration sshConfiguration,
		final long timeout
	) throws ClientException {
		try (SshClient sshClient = createSshClientInstance(hostname)) {
			sshClient.connect((int) (timeout * 1000), sshConfiguration.getPort());
		} catch (final IOException e) {
			throw new ClientException(String.format("Hostname %s - SSH connection has failed.", hostname), e);
		}
	}

	/**
	 * Replace in the SSH command all the local files path with their remote path.
	 *
	 * @param command    The SSH command.
	 * @param localFiles The local files list.
	 * @return The updated command.
	 */
	static String updateCommandWithLocalList(
		final String command,
		final List<File> localFiles,
		final String remoteDirectory
	) {
		return localFiles == null || localFiles.isEmpty()
			? command
			: localFiles.stream()
				.reduce(
					command,
					(updatedCommand, file) -> updatedCommand.replaceAll(
						protectCaseInsensitiveRegex(file.getAbsolutePath()),
						Matcher.quoteReplacement(remoteDirectory + file.getName())
					),
					(_, s2) -> s2
				);
	}

	/**
	 * Creates a new instance of the {@link SshClient}.
	 *
	 * @param hostname The hostname.
	 * @return A {@link SshClient} instance.
	 */
	public static SshClient createSshClientInstance(final String hostname) {
		return new SshClient(hostname, StandardCharsets.UTF_8);
	}
}
