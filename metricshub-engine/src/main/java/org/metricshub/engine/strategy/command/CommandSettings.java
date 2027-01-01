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

import org.metricshub.engine.strategy.utils.SudoInformation;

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
) {}
