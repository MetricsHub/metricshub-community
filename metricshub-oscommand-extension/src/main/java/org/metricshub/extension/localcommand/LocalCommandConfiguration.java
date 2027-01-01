package org.metricshub.extension.localcommand;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Local Command Extension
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

import java.util.HashSet;
import java.util.Set;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.helpers.StringHelper;
import org.metricshub.engine.configuration.CommandConfiguration;
import org.metricshub.engine.configuration.IConfiguration;

/**
 * Configuration of the commands that run on the collector. Its username and password are those a command sends to the
 * monitored device (<code>%{USERNAME}</code> and <code>%{PASSWORD}</code>): the command itself runs as the user of the
 * collector.
 */
@Data
@EqualsAndHashCode(callSuper = true)
@NoArgsConstructor
public class LocalCommandConfiguration extends CommandConfiguration {

	/**
	 * Creates a new instance of LocalCommandConfiguration using the provided parameters.
	 *
	 * @param useSudo          Indicates whether to use sudo for executing commands.
	 * @param useSudoCommands  The set of commands for which sudo will be used.
	 * @param sudoCommand      The sudo command to use.
	 * @param timeout          The timeout for executing commands.
	 * @param hostname         The hostname.
	 * @param username         The username the commands send to the device.
	 * @param password         The password the commands send to the device.
	 */
	@Builder
	public LocalCommandConfiguration(
		final boolean useSudo,
		final Set<String> useSudoCommands,
		final String sudoCommand,
		final Long timeout,
		final String hostname,
		final String username,
		final char[] password
	) {
		super(useSudo, useSudoCommands, sudoCommand, timeout, hostname, username, password);
	}

	@Override
	public void validateConfiguration(String resourceKey) throws InvalidConfigurationException {
		StringHelper.validateConfigurationAttribute(
			timeout,
			attr -> attr == null || attr < 0L,
			() -> String.format(
				"Resource %s - Timeout value is invalid for protocol %s." +
					" Timeout value returned: %s. This resource will not be monitored. Please verify the configured timeout value.",
				resourceKey,
				"LocalCommand",
				timeout
			)
		);
	}

	@Override
	public String toString() {
		return "Local Commands";
	}

	@Override
	public IConfiguration copy() {
		return LocalCommandConfiguration.builder()
			.sudoCommand(sudoCommand)
			.timeout(timeout)
			.useSudo(useSudo)
			.useSudoCommands(new HashSet<>(useSudoCommands))
			.hostname(hostname)
			.username(username)
			.password(password)
			.build();
	}

	@Override
	public boolean isCorrespondingProtocol(final String protocol) {
		return LocalCommandExtension.IDENTIFIER.equalsIgnoreCase(protocol);
	}
}
