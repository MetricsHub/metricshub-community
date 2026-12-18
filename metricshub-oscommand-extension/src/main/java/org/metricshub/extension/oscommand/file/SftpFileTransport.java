package org.metricshub.extension.oscommand.file;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub OsCommand Extension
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

import com.trilead.ssh2.SFTPException;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.helpers.FileHelper;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.strategy.source.file.FileEntry;
import org.metricshub.engine.strategy.source.file.FileQuery;
import org.metricshub.engine.strategy.source.file.FileTransport;
import org.metricshub.engine.strategy.source.file.ReadResult;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.RequestStats;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.oscommand.OsCommandExtension;
import org.metricshub.extension.oscommand.OsCommandRequestExecutor;
import org.metricshub.extension.oscommand.OsCommandService;
import org.metricshub.extension.oscommand.SshConfiguration;
import org.metricshub.ssh.SshClient;

/**
 * The files of a host over the SFTP subsystem of an SSH connection: byte ranges are read through ssh-java, and path
 * patterns are resolved with SFTP directory listings, without running any command on the host.
 * Windows paths ({@code C:\logs\app.log}, {@code \\server\share\app.log}) are translated to the form of the OpenSSH
 * SFTP subsystem ({@code /C:/logs/app.log}, {@code //server/share/app.log}). One instance serves a whole poll, over one
 * SFTP channel; {@link #close()} releases the connection.
 */
@Slf4j
@RequiredArgsConstructor
public class SftpFileTransport implements FileTransport {

	// A UNC path in the form of the Windows OpenSSH SFTP subsystem: //server/share
	private static final String UNC_SFTP_PREFIX = "//";

	@NonNull
	private final SshClient sshClient;

	@NonNull
	private final SshConfiguration sshConfiguration;

	private final DeviceKind deviceKind;

	/**
	 * The request statistics of the monitored resource, where each SFTP request is recorded; {@code null} records
	 * nothing.
	 */
	private final RequestStats requestStats;

	/**
	 * Opens the files of an SSH host: connects and authenticates.
	 *
	 * @param sshClient        The SSH client of the host, not connected yet: the transport owns it, closed on failure
	 * @param telemetryManager The telemetry manager of the host, which gives its SSH configuration and its type
	 * @return the transport, to close
	 * @throws IOException When the host has no SSH configuration, cannot be reached or refuses the credentials
	 */
	public static SftpFileTransport open(final SshClient sshClient, final TelemetryManager telemetryManager)
		throws IOException {
		final String hostname = telemetryManager.getHostname(List.of(SshConfiguration.class));
		final SshConfiguration sshConfiguration = (SshConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(SshConfiguration.class);
		if (sshConfiguration == null) {
			sshClient.close();
			throw new IOException("No SSH configuration for %s.".formatted(hostname));
		}
		return open(
			sshClient,
			sshConfiguration,
			hostname,
			telemetryManager.getHostConfiguration().getEffectiveHostType(),
			telemetryManager.getRequestStats()
		);
	}

	/**
	 * Opens the files of an SSH host: connects and authenticates.
	 *
	 * @param sshClient        The SSH client of the host, not connected yet: the transport owns it, closed on failure
	 * @param sshConfiguration The SSH configuration of the host
	 * @param hostname         The hostname, for the error message
	 * @param deviceKind       The type of the host, which gives the syntax of its paths
	 * @param requestStats     The request statistics of the monitored resource, {@code null} to record nothing
	 * @return the transport, to close
	 * @throws IOException When the host cannot be reached or refuses the credentials
	 */
	public static SftpFileTransport open(
		final SshClient sshClient,
		final SshConfiguration sshConfiguration,
		final String hostname,
		final DeviceKind deviceKind,
		final RequestStats requestStats
	) throws IOException {
		final SftpFileTransport transport = new SftpFileTransport(sshClient, sshConfiguration, deviceKind, requestStats);
		if (!transport.connectSshClient() || !transport.authenticateSshClient()) {
			transport.close();
			throw new IOException("No SSH connection to %s.".formatted(hostname));
		}
		return transport;
	}

	@Override
	public DeviceKind hostType() {
		return deviceKind;
	}

	/**
	 * A request sent through the SFTP subsystem.
	 *
	 * @param <T> The type of the result.
	 */
	@FunctionalInterface
	private interface SftpRequest<T> {
		/**
		 * Sends the request.
		 *
		 * @return The result of the request.
		 * @throws IOException When the request fails.
		 */
		T send() throws IOException;
	}

	/**
	 * Sends one SFTP request and records it as an {@value OsCommandExtension#SSH_IDENTIFIER} request: completed when it
	 * returns, timeout or failed for an {@link IOException} (an SFTP error status included), according to its causes.
	 *
	 * @param <T>     The type of the result.
	 * @param request The request.
	 * @return The result of the request.
	 * @throws IOException When the request fails.
	 */
	private <T> T send(final SftpRequest<T> request) throws IOException {
		// A thread already interrupted (an expired deadline of its job) sends nothing and counts nothing
		if (Thread.currentThread().isInterrupted()) {
			throw new InterruptedIOException("Interrupted before the SFTP request was sent");
		}
		final T result;
		try {
			result = io(request::send);
		} catch (IOException e) {
			// An interrupt that came before the request started sent nothing
			if (!ThreadHelper.neverStarted(e)) {
				record(RequestOutcome.of(e));
			}
			throw e;
		}
		record(RequestOutcome.COMPLETED);
		return result;
	}

	/**
	 * Runs a call of ssh-java, which keeps waiting on an interrupt, on its own thread: an interrupted caller returns at
	 * once and the call ends on its own, its result dropped. A caller already interrupted calls nothing.
	 *
	 * @param <T>  The type of the result.
	 * @param call The call.
	 * @return The result of the call.
	 * @throws IOException When the call fails, or an {@link InterruptedIOException} when the caller is interrupted, its
	 *                     interrupt status kept.
	 */
	private static <T> T io(final Callable<T> call) throws IOException {
		try {
			return ThreadHelper.executeInterruptibly(call);
		} catch (InterruptedException e) {
			final InterruptedIOException interrupted = new InterruptedIOException(e.getMessage());
			interrupted.initCause(e);
			throw interrupted;
		} catch (ExecutionException e) {
			final Throwable cause = e.getCause();
			if (cause instanceof IOException ioException) {
				throw ioException;
			}
			if (cause instanceof RuntimeException runtimeException) {
				throw runtimeException;
			}
			if (cause instanceof Error error) {
				throw error;
			}
			throw new IOException(cause.getMessage(), cause);
		}
	}

	/**
	 * Records the outcome of one SSH request attempt.
	 *
	 * @param outcome The terminal state of the attempt.
	 */
	private void record(final RequestOutcome outcome) {
		OsCommandService.recordRequest(requestStats, OsCommandExtension.SSH_IDENTIFIER, outcome);
	}

	/**
	 * Establishes SSH connection to the remote host. The connection and the authentication that follows it are one
	 * request: a failed connection is recorded here, a connection that succeeds is recorded by
	 * {@link #authenticateSshClient()}.
	 *
	 * @return true if connection succeeds, false otherwise
	 */
	public boolean connectSshClient() {
		// A thread already interrupted (an expired deadline of its job) connects to nothing and counts nothing
		if (Thread.currentThread().isInterrupted()) {
			return false;
		}
		try {
			io(() -> {
				sshClient.connect(sshConfiguration.getTimeout().intValue() * 1000, sshConfiguration.getPort());
				return null;
			});
			return true;
		} catch (IOException e) {
			// An interrupt that came before the connection started sent nothing
			if (!ThreadHelper.neverStarted(e)) {
				record(RequestOutcome.of(e));
			}
			final String hostname = sshConfiguration.getHostname();
			log.info("Hostname {} - An error has occurred when connecting SSH client: {}", hostname, e.getMessage());
			log.debug("Hostname {} - An error has occurred when connecting SSH client: {}", hostname, e);
			return false;
		}
	}

	/**
	 * Authenticates the SSH client with the remote host using configured credentials.
	 * Supports both password and private key authentication. Records the outcome of the connection request, which
	 * {@link #connectSshClient()} established.
	 *
	 * @return true if authentication succeeds, false otherwise
	 */
	public boolean authenticateSshClient() {
		final String privateKey = sshConfiguration.getPrivateKey();
		final String hostname = sshConfiguration.getHostname();
		final String username = sshConfiguration.getUsername();
		try {
			io(() -> {
				OsCommandRequestExecutor.authenticateSsh(
					sshClient,
					sshConfiguration.getHostname(),
					username,
					sshConfiguration.getPassword(),
					privateKey == null ? null : new File(privateKey)
				);
				return null;
			});
			record(RequestOutcome.COMPLETED);
			return true;
		} catch (Exception e) {
			record(RequestOutcome.of(e));
			log.info("Hostname {} - Authentication as {} has failed. Message: {}", hostname, username, e.getMessage());
			log.debug("Hostname {} - Authentication as {} has failed. Exception: {}", hostname, username, e);
			return false;
		}
	}

	/**
	 * Lists the regular files matching a query, with SFTP listings: each wildcard directory segment lists the
	 * subdirectories of the directories matched so far, and the last segment lists their files. {@code *} and {@code ?}
	 * match within a single segment; on a Unix host, names are case-sensitive and a wildcard directory segment does not
	 * match dot-prefixed directories, like a shell glob. A directory that cannot be listed has no file. With
	 * {@link FileQuery#recursive()}, the last segment matches files down to {@link FileQuery#maxDepth()} levels below its
	 * directory. A wildcard directory segment and a recursion never go through a link to a directory. SFTP has no
	 * creation time.
	 */
	@Override
	public List<FileEntry> list(final FileQuery query) throws IOException {
		final List<FileEntry> files = new ArrayList<>();
		final Long since = query.modifiedSince();
		collect(
			toSftpPath(query.pattern().root()),
			query.pattern().segments(),
			0,
			query.recursive() ? query.maxDepth() : 1,
			(path, entry) -> {
				if (since == null || entry.mtime >= since) {
					files.add(
						new FileEntry(
							path,
							path.substring(path.lastIndexOf(isWindows() ? FileHelper.BACKSLASH : FileHelper.SLASH) + 1),
							entry.size,
							entry.mtime,
							entry.atime > 0 ? entry.atime : null,
							null,
							entry.permissions >= 0 ? (entry.permissions & 0222) == 0 : null
						)
					);
				}
			}
		);
		return files;
	}

	/**
	 * Reads a byte range of a file through SFTP.
	 */
	@Override
	public Optional<ReadResult> read(final String path, final long offset, final int length) throws IOException {
		final String sftpPath = toSftpPath(path);
		// A missing file is an answer of the host: the request completed
		final SshClient.ReadResult result = send(() -> {
			try {
				return sshClient.readBytes(sftpPath, offset, length);
			} catch (NoSuchFileException e) {
				return null;
			}
		});
		return Optional.ofNullable(result).map(read -> new ReadResult(read.bytes, read.size));
	}

	/**
	 * Lists a directory through SFTP: a directory the host cannot list (missing, denied) has no entry.
	 *
	 * @param <T>     The type of the entries.
	 * @param listing The SFTP listing request.
	 * @return The entries.
	 * @throws IOException When the SFTP subsystem cannot be reached.
	 */
	private <T> List<T> listing(final SftpRequest<List<T>> listing) throws IOException {
		return send(() -> {
			try {
				return listing.send();
			} catch (SFTPException e) {
				log.debug("Hostname {} - Unable to list a directory: {}", sshConfiguration.getHostname(), e.getMessage());
				return List.of();
			}
		});
	}

	/**
	 * Matches one segment of a path pattern in {@code directory}, recursing into the matching directories and
	 * collecting the matching files on the last segment.
	 *
	 * @param directory the SFTP path of the directory to list
	 * @param segments  all pattern segments
	 * @param index     index of the segment to match in {@code directory}
	 * @param maxDepth  levels the last segment is matched in: 1 for the files of its directory only
	 * @param sink      receives the absolute path of the host and the SFTP entry of each matching file
	 * @throws IOException when the SFTP subsystem cannot be reached
	 */
	private void collect(
		final String directory,
		final List<String> segments,
		final int index,
		final int maxDepth,
		final BiConsumer<String, SshClient.FileEntry> sink
	) throws IOException {
		final String segment = segments.get(index);

		if (index == segments.size() - 1) {
			// A literal file name keeps its configured case, which a Windows listing may not report
			final String literal = FileHelper.containsWildcard(segment) || maxDepth > 1 ? null : join(directory, segment);
			final String fileRegex = nameRegex(segment, false);
			for (final SshClient.FileEntry entry : listing(() -> sshClient.listFiles(directory, fileRegex, maxDepth))) {
				sink.accept(fromSftpPath(literal != null ? literal : entry.path), entry);
			}
			return;
		}

		// A literal segment needs no listing: a missing directory has no entry when it is listed itself
		final List<String> subdirectories = FileHelper.containsWildcard(segment)
			? listing(() -> sshClient.listSubdirectories(directory, nameRegex(segment, true)))
			: List.of(join(directory, segment));

		for (final String subdirectory : subdirectories) {
			collect(subdirectory, segments, index + 1, maxDepth, sink);
		}
	}

	/**
	 * Converts a path segment, where only {@code *} and {@code ?} are wildcards, into the regular expression ssh-java
	 * matches entry names with ({@code Matcher.find()}, case-insensitive): anchored to the whole name, and
	 * case-sensitive on a Unix host. On a Unix host, a directory segment that does not start with a dot does not match
	 * dot-prefixed names, like a shell glob; a file name segment does, like {@code find -name}.
	 *
	 * @param segment   the path segment
	 * @param directory whether the segment designates directories (any segment but the last)
	 * @return the regular expression
	 */
	String nameRegex(final String segment, final boolean directory) {
		final boolean windows = isWindows();
		final StringBuilder regex = new StringBuilder(windows ? "(?siu)\\A" : "(?s-i)\\A");
		if (directory && !windows && !segment.startsWith(".")) {
			regex.append("(?!\\.)");
		}
		// Code points, not chars: a character outside the BMP must be quoted whole
		segment.codePoints().forEach(c -> {
			switch (c) {
				case '*' -> regex.append(".*");
				case '?' -> regex.append('.');
				default -> regex.append(Pattern.quote(Character.toString(c)));
			}
		});
		return regex.append("\\z").toString();
	}

	/**
	 * Appends a name to an SFTP directory path.
	 *
	 * @param directory the SFTP directory path
	 * @param name      the name of an entry of the directory
	 * @return the SFTP path of the entry
	 */
	private static String join(final String directory, final String name) {
		return directory.endsWith(FileHelper.SLASH) ? directory + name : directory + FileHelper.SLASH + name;
	}

	/**
	 * @return whether the remote host runs Windows, whose OpenSSH SFTP subsystem designates {@code C:\logs} as
	 * {@code /C:/logs}
	 */
	private boolean isWindows() {
		return DeviceKind.WINDOWS.equals(deviceKind);
	}

	/**
	 * Converts an absolute path of the remote host into the form of its SFTP subsystem.
	 *
	 * @param path the absolute path, {@code C:\logs\app.log} or {@code \\server\share\app.log} on Windows
	 * @return the SFTP path, {@code /C:/logs/app.log} or {@code //server/share/app.log} on Windows; the path itself
	 * otherwise
	 */
	String toSftpPath(final String path) {
		if (!isWindows()) {
			return path;
		}
		final String sftpPath = path.replace(FileHelper.BACKSLASH, FileHelper.SLASH);
		return sftpPath.startsWith(UNC_SFTP_PREFIX) ? sftpPath : FileHelper.SLASH + sftpPath;
	}

	/**
	 * Converts a path of the SFTP subsystem into the absolute path of the remote host, the reverse of
	 * {@link #toSftpPath(String)}.
	 *
	 * @param sftpPath the SFTP path
	 * @return the absolute path of the remote host
	 */
	String fromSftpPath(final String sftpPath) {
		if (!isWindows()) {
			return sftpPath;
		}
		final String path = sftpPath.startsWith(UNC_SFTP_PREFIX) ? sftpPath : sftpPath.substring(1);
		return path.replace(FileHelper.SLASH, FileHelper.BACKSLASH);
	}

	/**
	 * Closes the connection off the caller: ssh-java closes it under the monitor that a call cut short may still
	 * hold, so an interrupted caller returns at once and the close completes in the background.
	 */
	@Override
	public void close() {
		ThreadHelper.closeInterruptibly(sshClient::close);
	}
}
