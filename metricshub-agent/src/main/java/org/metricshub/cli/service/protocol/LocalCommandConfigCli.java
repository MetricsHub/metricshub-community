package org.metricshub.cli.service.protocol;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Agent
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

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.Set;
import lombok.Data;
import org.metricshub.cli.service.CliExtensionManager;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.configuration.IConfiguration;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * This class is used by MetricsHubCliService to configure the local commands when using the MetricsHub CLI.
 * It create the engine's {@link IConfiguration} object that is used to monitor a specific resource.
 */
@Data
public class LocalCommandConfigCli implements IProtocolConfigCli {

	/**
	 * Default timeout in seconds to execute a local command
	 */
	public static final int DEFAULT_TIMEOUT = 30;

	@Spec
	CommandSpec spec;

	@Option(
		names = "--localcommand",
		order = 1,
		description = "Enables the commands that the connectors run on this system"
	)
	private boolean useLocalCommand;

	@Option(
		names = "--localcommand-username",
		order = 2,
		paramLabel = "USER",
		description = "Username that the commands send to the monitored device"
	)
	private String username;

	@Option(
		names = "--localcommand-password",
		order = 3,
		paramLabel = "P4SSW0RD",
		description = "Password that the commands send to the monitored device",
		interactive = true,
		arity = "0..1"
	)
	private char[] password;

	@Option(
		names = "--localcommand-timeout",
		order = 4,
		paramLabel = "TIMEOUT",
		description = "Timeout in seconds for the commands (default: ${DEFAULT-VALUE} s)",
		defaultValue = "" + DEFAULT_TIMEOUT
	)
	private String timeout;

	@Option(
		names = "--localcommand-usesudo-commands",
		order = 5,
		paramLabel = "COMMAND",
		description = "List of commands that requires @|italic sudo|@",
		split = ","
	)
	private Set<String> useSudoCommands;

	@Option(
		names = "--localcommand-sudo-command",
		order = 6,
		paramLabel = "SUDO",
		description = "@|italic sudo|@ command (default: ${DEFAULT-VALUE})",
		defaultValue = "sudo"
	)
	private String sudoCommand;

	@Option(
		names = "--localcommand-hostname",
		order = 7,
		paramLabel = "HOSTNAME",
		description = "Hostname that the commands connect to"
	)
	private String hostname;

	/**
	 * This method creates an {@link IConfiguration} for a given username and a given password
	 *
	 * @param defaultUsername Username specified at the top level of the CLI (with the --username option)
	 * @param defaultPassword Password specified at the top level of the CLI (with the --password option)
	 * @return an {@link IConfiguration} instance corresponding to the options specified by the user in the CLI
	 * @throws InvalidConfigurationException
	 */
	@Override
	public IConfiguration toConfiguration(final String defaultUsername, final char[] defaultPassword)
		throws InvalidConfigurationException {
		final ObjectNode configuration = JsonNodeFactory.instance.objectNode();
		// Create an arrayNode that will contain all the sudo commands that the user introduced
		final ArrayNode sudoCommands = JsonNodeFactory.instance.arrayNode();
		// Add all the introduced sudo commands
		if (useSudoCommands != null) {
			useSudoCommands.stream().forEach(sudoCommands::add);
		}
		IProtocolConfigCli.setIfNotNull(configuration, "username", username == null ? defaultUsername : username);

		final char[] finalPassword = username == null ? defaultPassword : password;
		if (finalPassword != null) {
			configuration.set("password", new TextNode(String.valueOf(finalPassword)));
		}

		configuration.set("useSudoCommands", sudoCommands);
		// Only for the commands listed: useSudo alone would elevate every ${sudo::command} of the connectors
		configuration.set("useSudo", BooleanNode.valueOf(!sudoCommands.isEmpty()));
		configuration.set("sudoCommand", new TextNode(sudoCommand));
		configuration.set("timeout", new TextNode(timeout));
		IProtocolConfigCli.setIfNotNull(configuration, "hostname", hostname);

		return CliExtensionManager.getExtensionManagerSingleton()
			.buildConfigurationFromJsonNode("localcommand", configuration, value -> value)
			.orElseThrow();
	}
}
