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

import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.source.file.FileSourceRunner;
import org.metricshub.engine.telemetry.RequestStats;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.oscommand.OsCommandRequestExecutor;
import org.metricshub.extension.oscommand.SshConfiguration;

/**
 * Runs the <code>listFiles</code> and <code>readFile</code> sources of an SSH host over SFTP.
 */
@Slf4j
public class FileSourceProcessor {

	/**
	 * Runs a <code>listFiles</code> or <code>readFile</code> source over one SSH connection (SFTP), closed at the end.
	 *
	 * @param source           The {@link ListFilesSource} or {@link ReadFileSource}
	 * @param connectorId      The connector identifier, whose namespace keeps the <code>readFile</code> cursors
	 * @param telemetryManager The telemetry manager of the host
	 * @return the result of the source, a failure when the SSH connection cannot be established
	 */
	public SourceResult process(final Source source, final String connectorId, final TelemetryManager telemetryManager) {
		final String hostname = telemetryManager.getHostname(List.of(SshConfiguration.class));
		final DeviceKind hostType = telemetryManager.getHostConfiguration().getHostType();
		final Long strategyTime = telemetryManager.getStrategyTime();
		final long time = strategyTime != null ? strategyTime : System.currentTimeMillis();
		try (SftpFileTransport transport = createTransport(hostname, telemetryManager)) {
			if (transport == null) {
				return SourceResult.failed("Source %s: no SSH connection to %s.".formatted(source.getKey(), hostname));
			}
			return source instanceof ReadFileSource readFileSource
				? FileSourceRunner.readFile(
					readFileSource,
					transport,
					hostType,
					telemetryManager.getHostProperties().getConnectorNamespace(connectorId),
					time,
					hostname
				)
				: FileSourceRunner.listFiles((ListFilesSource) source, transport, hostType, time, hostname);
		}
	}

	/**
	 * Opens the SFTP transport of the host: connects and authenticates.
	 *
	 * @param hostname The hostname for SSH connection
	 * @param telemetryManager The telemetry manager providing SSH configuration and host type
	 * @return the transport, or null if the SSH setup fails
	 */
	private SftpFileTransport createTransport(final String hostname, final TelemetryManager telemetryManager) {
		final SshConfiguration sshConfiguration = (SshConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(SshConfiguration.class);

		if (sshConfiguration == null) {
			log.warn("Hostname {} - No SSH configuration found. Cannot access the files.", hostname);
			return null;
		}

		final SftpFileTransport transport = createSftpFileTransport(
			hostname,
			sshConfiguration,
			telemetryManager.getHostConfiguration().getHostType(),
			telemetryManager.getRequestStats()
		);

		// Attempt to connect to the remote host
		if (!transport.connectSshClient()) {
			log.warn("Hostname {} - Failed to connect SSH client. Cannot access the files.", hostname);
			transport.close();
			return null;
		}

		// Attempt to authenticate with the remote host
		if (!transport.authenticateSshClient()) {
			log.warn("Hostname {} - Failed to authenticate SSH client. Cannot access the files.", hostname);
			transport.close();
			return null;
		}

		return transport;
	}

	/**
	 * Creates the SFTP transport of a host, not connected yet.
	 * This method is protected to allow test subclasses to override it for mocking purposes.
	 *
	 * @param hostname The hostname for SSH connection
	 * @param sshConfiguration The SSH configuration containing connection parameters
	 * @param deviceKind The device kind of the remote host, which determines the form of its paths
	 * @param requestStats The request statistics of the monitored resource, where the SFTP requests are recorded
	 * @return the transport
	 */
	protected SftpFileTransport createSftpFileTransport(
		final String hostname,
		final SshConfiguration sshConfiguration,
		final DeviceKind deviceKind,
		final RequestStats requestStats
	) {
		return new SftpFileTransport(
			OsCommandRequestExecutor.createSshClientInstance(hostname),
			sshConfiguration,
			deviceKind,
			requestStats
		);
	}
}
