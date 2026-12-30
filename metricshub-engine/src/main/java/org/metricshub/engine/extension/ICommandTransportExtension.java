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

import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.common.exception.NoCredentialProvidedException;
import org.metricshub.engine.strategy.command.CommandTransport;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * An extension that runs commands on a host, for the <code>commandLine</code> sources and criteria. The engine prepares
 * the commands and processes their output itself (see {@link org.metricshub.engine.strategy.command.CommandRunner}). It
 * opens one transport per job of a connector, from its <code>beforeAll</code> to its <code>afterAll</code>.
 */
public interface ICommandTransportExtension {
	/**
	 * Opens the command transport of the host. Nothing is sent before the first command.
	 *
	 * @param telemetryManager The telemetry manager, which gives the host and its configurations
	 * @param executeLocally   Whether the commands run on the collector, whatever the host
	 * @return The transport, which the caller closes
	 * @throws NoCredentialProvidedException When the commands run remotely and no username is configured
	 * @throws ClientException               When the extension cannot run commands on this host, or on the collector
	 */
	CommandTransport openCommandTransport(TelemetryManager telemetryManager, boolean executeLocally)
		throws NoCredentialProvidedException, ClientException;
}
