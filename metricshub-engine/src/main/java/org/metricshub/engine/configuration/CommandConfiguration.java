package org.metricshub.engine.configuration;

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

import static com.fasterxml.jackson.annotation.Nulls.SKIP;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.util.HashSet;
import java.util.Set;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.metricshub.engine.deserialization.MultiValueDeserializer;
import org.metricshub.engine.deserialization.TimeDeserializer;

/**
 * What the configurations of the protocols that run command lines, <code>localCommand</code> and <code>ssh</code>, have in
 * common. The engine reads both to prepare a command: see
 * {@link org.metricshub.engine.strategy.command.CommandSettings}.
 */
@Data
@NoArgsConstructor
public abstract class CommandConfiguration implements IConfiguration {

	/**
	 * The default timeout of the commands, in seconds
	 */
	public static final Long DEFAULT_TIMEOUT = 30L;

	protected boolean useSudo;

	@JsonSetter(nulls = SKIP)
	protected Set<String> useSudoCommands = new HashSet<>();

	@JsonSetter(nulls = SKIP)
	protected String sudoCommand = "sudo";

	@JsonSetter(nulls = SKIP)
	@JsonDeserialize(using = TimeDeserializer.class)
	protected Long timeout = DEFAULT_TIMEOUT;

	@JsonSetter(nulls = SKIP)
	@JsonDeserialize(using = MultiValueDeserializer.class)
	protected String hostname;

	/**
	 * The value of <code>%{USERNAME}</code>
	 */
	protected String username;

	/**
	 * The value of <code>%{PASSWORD}</code>
	 */
	@ToString.Exclude
	protected char[] password;

	/**
	 * @param useSudo         Whether the <code>${sudo::command}</code> are elevated
	 * @param useSudoCommands The commands to elevate, empty for every one of them
	 * @param sudoCommand     The sudo command, <code>null</code> for the default one
	 * @param timeout         The timeout in seconds, <code>null</code> for the default one
	 * @param hostname        The hostname
	 * @param username        The username
	 * @param password        The password
	 */
	protected CommandConfiguration(
		final boolean useSudo,
		final Set<String> useSudoCommands,
		final String sudoCommand,
		final Long timeout,
		final String hostname,
		final String username,
		final char[] password
	) {
		this.useSudo = useSudo;
		this.useSudoCommands = useSudoCommands == null ? new HashSet<>() : useSudoCommands;
		this.sudoCommand = sudoCommand == null ? "sudo" : sudoCommand;
		this.timeout = timeout == null ? DEFAULT_TIMEOUT : timeout;
		this.hostname = hostname;
		this.username = username;
		this.password = password;
	}

	@Override
	public String getProperty(final String property) {
		if (property == null || property.isEmpty()) {
			return null;
		}
		return switch (property.toLowerCase()) {
			case "username" -> username;
			case "password" -> password == null ? null : String.valueOf(password);
			case "sudocommand" -> sudoCommand;
			case "timeout" -> timeout.toString();
			case "usesudo" -> String.valueOf(useSudo);
			case "hostname" -> hostname;
			default -> null;
		};
	}
}
