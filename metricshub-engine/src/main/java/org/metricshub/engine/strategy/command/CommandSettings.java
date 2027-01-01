package org.metricshub.engine.strategy.command;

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

import java.util.Comparator;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.metricshub.engine.common.helpers.LocalOsHandler;
import org.metricshub.engine.common.helpers.ProtocolPropertyReferenceHelper;
import org.metricshub.engine.configuration.CommandConfiguration;
import org.metricshub.engine.strategy.utils.SudoInformation;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * What the engine needs to prepare a command for the system that executes it.
 *
 * @param hostname The value of <code>%{HOSTNAME}</code>
 * @param username The value of <code>%{USERNAME}</code>, <code>null</code> when there is none
 * @param password The value of <code>%{PASSWORD}</code>, <code>null</code> when there is none
 * @param sudo     The commands to elevate, <code>null</code> for none
 * @param timeout  The timeout of the commands that have none, in seconds, <code>null</code> for the one of the strategy
 * @param windows  Whether Windows executes the commands, which gives the line endings of the embedded files
 */
public record CommandSettings(
	String hostname,
	String username,
	char[] password,
	SudoInformation sudo,
	Long timeout,
	boolean windows
) {
	/**
	 * The settings of a command that runs on the collector: those of <code>localCommand</code>. Without a username there, the
	 * hostname, the username and the password are those of <code>ssh</code>. On a localhost without
	 * <code>localCommand</code>, the timeout is the one of the protocol that stands for it, and nothing is elevated.
	 *
	 * @param telemetryManager The telemetry manager, which gives the host and its configurations
	 * @return the settings
	 */
	public static CommandSettings local(final TelemetryManager telemetryManager) {
		final CommandConfiguration localCommand = commandConfiguration(telemetryManager, "localcommand");
		final CommandConfiguration ssh = commandConfiguration(telemetryManager, "ssh");
		// All three from the same entry: a username is never sent with the password of another one
		final CommandConfiguration account = ssh == null || localCommand != null && hasUsername(localCommand)
			? localCommand
			: ssh;
		return new CommandSettings(
			hostname(account, telemetryManager),
			account == null ? null : account.getUsername(),
			account == null ? null : account.getPassword(),
			localCommand == null ? null : sudoInformation(localCommand, telemetryManager.getToolSudo()),
			timeouts(telemetryManager, "localcommand", "ssh", "wmi", "winrm").findFirst().orElse(null),
			LocalOsHandler.isWindows()
		);
	}

	/**
	 * The settings of a command that runs over SSH: those of <code>ssh</code>. When the host has <code>localCommand</code>, which
	 * used to apply to every command, the longer timeout of both, and its sudo settings when <code>ssh</code> does not
	 * enable sudo.
	 *
	 * @param telemetryManager The telemetry manager, which gives the host and its configurations
	 * @return the settings
	 */
	public static CommandSettings ssh(final TelemetryManager telemetryManager) {
		final CommandConfiguration localCommand = commandConfiguration(telemetryManager, "localcommand");
		final CommandConfiguration ssh = commandConfiguration(telemetryManager, "ssh");
		final CommandConfiguration sudo = ssh != null && ssh.isUseSudo() ? ssh : localCommand;
		return new CommandSettings(
			hostname(ssh, telemetryManager),
			ssh == null ? null : ssh.getUsername(),
			ssh == null ? null : ssh.getPassword(),
			sudo == null ? null : sudoInformation(sudo, telemetryManager.getToolSudo()),
			timeouts(telemetryManager, "localcommand", "ssh").max(Comparator.naturalOrder()).orElse(null),
			telemetryManager.getHostConfiguration().isWindows()
		);
	}

	private static CommandConfiguration commandConfiguration(
		final TelemetryManager telemetryManager,
		final String protocol
	) {
		return telemetryManager.getHostConfiguration()
			.findConfiguration(protocol) instanceof CommandConfiguration configuration ? configuration : null;
	}

	private static boolean hasUsername(final CommandConfiguration configuration) {
		return configuration.getUsername() != null && !configuration.getUsername().isBlank();
	}

	private static String hostname(final CommandConfiguration configuration, final TelemetryManager telemetryManager) {
		return configuration == null || configuration.getHostname() == null
			? telemetryManager.getHostname()
			: configuration.getHostname();
	}

	/**
	 * @param telemetryManager The telemetry manager, which gives the configurations of the host
	 * @param protocols        Protocols, by preference
	 * @return the timeouts of those the host has, in the same order
	 */
	private static Stream<Long> timeouts(final TelemetryManager telemetryManager, final String... protocols) {
		return Stream.of(protocols)
			// Read by protocol: an emulation configuration answers only that way
			.map(protocol -> ProtocolPropertyReferenceHelper.getProtocolProperty(protocol + ".timeout", telemetryManager))
			.filter(Objects::nonNull)
			.map(Long::valueOf);
	}

	/**
	 * Tells which <code>${sudo::command}</code> are elevated.
	 *
	 * @param configuration The configuration that gives the sudo settings
	 * @param toolSudo      Whether the call of the connector tool being run elevates its commands, every one of them;
	 *                      <code>null</code> outside a tool
	 * @return the sudo information
	 */
	static SudoInformation sudoInformation(final CommandConfiguration configuration, final Boolean toolSudo) {
		if (toolSudo != null) {
			// A tool: the call decides, and a host that does not enable sudo never elevates
			return new SudoInformation(toolSudo && configuration.isUseSudo(), null, configuration.getSudoCommand());
		}
		// useSudo alone elevates every ${sudo::command}: the macro is the connector's declaration
		final Set<String> useSudoCommands = configuration.getUseSudoCommands();
		return new SudoInformation(
			configuration.isUseSudo(),
			useSudoCommands == null || useSudoCommands.isEmpty() ? null : useSudoCommands,
			configuration.getSudoCommand()
		);
	}
}
