package org.metricshub.engine.extension;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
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

import java.io.IOException;
import org.metricshub.engine.strategy.source.file.FileTransport;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * An extension that gives access to the files of a host, for the <code>listFiles</code> and <code>readFile</code>
 * sources. The engine opens one transport per source, shared by its <code>executeForEachEntryOf</code> entries, and
 * runs the sources itself.
 */
public interface IFileTransportExtension {
	/**
	 * Opens the file access of the host.
	 *
	 * @param telemetryManager The telemetry manager, which gives the host and its configuration
	 * @return The transport, which the caller closes
	 * @throws IOException When the host cannot be reached or refuses the credentials
	 */
	FileTransport openFileTransport(TelemetryManager telemetryManager) throws IOException;
}
