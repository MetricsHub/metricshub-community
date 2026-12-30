package org.metricshub.extension.win;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Win Extension Common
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

import java.io.File;
import java.util.List;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.common.exception.NoCredentialProvidedException;
import org.metricshub.engine.strategy.command.Command;
import org.metricshub.engine.strategy.command.CommandSettings;
import org.metricshub.engine.strategy.command.CommandTransport;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * Runs commands on a Windows host through WMI or WinRM.
 *
 * @param executor         Sends the commands
 * @param hostname         The host
 * @param configuration    The WMI or WinRM configuration of the host
 * @param telemetryManager The telemetry manager of the host, where the commands are counted
 */
public record WinCommandTransport(
	IWinRequestExecutor executor,
	String hostname,
	IWinConfiguration configuration,
	TelemetryManager telemetryManager
) implements CommandTransport {
	/**
	 * Opens the transport: nothing is sent.
	 *
	 * @param executor         Sends the commands
	 * @param type             The class of the WMI or WinRM configuration
	 * @param telemetryManager The telemetry manager, which gives the host and its configuration
	 * @param executeLocally   Whether the commands run on the collector, which these protocols cannot do
	 * @return The transport
	 * @throws NoCredentialProvidedException When no username is configured
	 * @throws ClientException               When the commands run locally
	 */
	public static WinCommandTransport open(
		final IWinRequestExecutor executor,
		final Class<? extends IWinConfiguration> type,
		final TelemetryManager telemetryManager,
		final boolean executeLocally
	) throws NoCredentialProvidedException, ClientException {
		if (executeLocally) {
			throw new ClientException("A command cannot be executed locally through WMI or WinRM.");
		}
		final IWinConfiguration configuration = type.cast(
			telemetryManager.getHostConfiguration().getConfigurations().get(type)
		);
		if (configuration == null || configuration.getUsername() == null || configuration.getUsername().isBlank()) {
			throw new NoCredentialProvidedException();
		}
		return new WinCommandTransport(
			executor,
			telemetryManager.getHostname(List.of(type)),
			configuration,
			telemetryManager
		);
	}

	@Override
	public CommandSettings settings() {
		return new CommandSettings(
			hostname,
			configuration.getUsername(),
			configuration.getPassword(),
			null,
			configuration.getTimeout(),
			true
		);
	}

	@Override
	public String execute(final Command command) throws ClientException {
		return executor.executeWinRemoteCommand(
			hostname,
			configuration,
			command.line(),
			command.timeout(),
			command.files().stream().map(File::getAbsolutePath).toList(),
			telemetryManager.getRequestStats()
		);
	}
}
