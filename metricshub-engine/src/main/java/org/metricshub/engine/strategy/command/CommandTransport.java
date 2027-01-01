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

/**
 * How the commands of one job reach the system that executes them: a process of the collector, SSH, WMI, WinRM or an
 * emulation. {@link CommandRunner} does the rest. The monitor jobs of a connector use it in parallel.
 */
public interface CommandTransport extends AutoCloseable {
	/**
	 * What the engine needs to prepare a command, asked for each command.
	 *
	 * @return The settings, <code>null</code> when the transport takes the command line as written in the connector (an
	 *         emulation)
	 */
	CommandSettings settings();

	/**
	 * Executes a command within its timeout, and counts it in the request statistics of the host. A remote transport
	 * copies the files of the command to the host first, replaces their paths in the command line, and removes them
	 * afterwards.
	 *
	 * @param command The command to execute
	 * @return The output of the command, whatever its exit code
	 * @throws Exception When the command cannot run, times out or is interrupted
	 */
	String execute(Command command) throws Exception; // NOSONAR each protocol has its own exceptions

	/**
	 * Releases the connection, once the job is over. A command that still runs, which nobody waits for, ends on its own.
	 */
	@Override
	default void close() {
		// Nothing to release by default
	}
}
