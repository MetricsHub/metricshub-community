package org.metricshub.extension.emulation.snmp;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Emulation Extension
 * ჻჻჻჻჻჻
 * Copyright (C) 2023 - 2026 MetricsHub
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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import lombok.RequiredArgsConstructor;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.RequestStats;
import org.metricshub.extension.snmp.AbstractSnmpRequestExecutor;
import org.metricshub.extension.snmp.ISnmpConfiguration;
import org.metricshub.snmp.client.ISnmpClient;

/**
 * An SNMP request executor that answers from the {@code .walk} files located directly in the configured emulation
 * input directory, through an {@link EmulationSnmpClient}. This enables file-based SNMP emulation without making real
 * network calls.
 *
 * <p>The walk files are the standard SNMP walk dump format produced by
 * {@code snmpcli} and {@code snmpv3cli}, where each line contains:
 * <pre>
 * OID	TYPE	VALUE
 * </pre>
 *
 * <p>The directory is read at the first request, and its client serves all the requests of the executor. The provided
 * {@link ISnmpConfiguration} is ignored, since the responses are read from the walk files.
 */
@RequiredArgsConstructor
public class EmulationSnmpRequestExecutor extends AbstractSnmpRequestExecutor {

	private final String emulationInputDirectory;

	/**
	 * The client of the walk files, read at the first request.
	 */
	private volatile EmulationSnmpClient snmpClient;

	@Override
	protected ISnmpClient createSnmpClient(final ISnmpConfiguration configuration, final String hostname)
		throws IOException {
		EmulationSnmpClient client = snmpClient;
		if (client == null) {
			synchronized (this) {
				client = snmpClient;
				if (client == null) {
					client = readWalkDirectory();
					snmpClient = client;
				}
			}
		}
		return client;
	}

	/**
	 * Reads the walk files of the emulation input directory.
	 *
	 * @return The client of the walk files.
	 * @throws IOException If the directory is not configured, does not exist or cannot be read.
	 */
	private EmulationSnmpClient readWalkDirectory() throws IOException {
		if (emulationInputDirectory == null || emulationInputDirectory.isBlank()) {
			throw new IOException("Emulation input directory is not configured.");
		}

		final Path snmpDir = Path.of(emulationInputDirectory);

		if (!Files.isDirectory(snmpDir)) {
			throw new IOException("SNMP emulation directory not found: " + snmpDir);
		}

		return new EmulationSnmpClient(snmpDir);
	}

	/**
	 * Records nothing: an emulated request is read from files and sends no request.
	 *
	 * @param requestStats Ignored.
	 * @param outcome      Ignored.
	 */
	@Override
	protected void recordRequest(final RequestStats requestStats, final RequestOutcome outcome) {
		// No request is sent in emulation
	}
}
