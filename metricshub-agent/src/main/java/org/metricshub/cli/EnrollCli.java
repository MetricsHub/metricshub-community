package org.metricshub.cli;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Agent
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2026 MetricsHub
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

import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.Callable;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.config.Configurator;
import org.metricshub.agent.context.AgentInfo;
import org.metricshub.agent.fleet.AgentEnrollment;
import org.metricshub.agent.security.PasswordEncrypt;
import org.metricshub.cli.util.WindowsCommandLine;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * The {@code enroll} command: enrolls this agent into MetricsHub Central once, with the enrollment key of the
 * environment variable {@value #KEY_VARIABLE}, never an argument. It prints one line and says the outcome with its
 * exit code ({@link AgentEnrollment}).
 */
@Command(
	name = "enroll",
	mixinStandardHelpOptions = true,
	// 2 means a refusal of Central: a wrong argument is a local error
	exitCodeOnInvalidInput = AgentEnrollment.LOCAL_ERROR,
	description = "Enrolls this agent into MetricsHub Central with the enrollment key of the environment variable " +
		EnrollCli.KEY_VARIABLE +
		", then verifies its credential with one token.%n" +
		"Exit codes: 0 enrolled or already enrolled, 1 local error, 2 refused by Central, 3 Central unreachable, " +
		"4 agent revoked."
)
public class EnrollCli implements Callable<Integer> {

	/**
	 * The environment variable that holds the enrollment key.
	 */
	static final String KEY_VARIABLE = "METRICSHUB_ENROLLMENT_KEY";

	private static final Duration BUDGET = Duration.ofMinutes(2);

	static {
		Locale.setDefault(Locale.US);
	}

	@Option(
		names = "--issuer-url",
		defaultValue = "${env:METRICSHUB_ISSUER_URL}",
		description = "MetricsHub Central's issuer URL (default: the environment variable METRICSHUB_ISSUER_URL)"
	)
	String issuerUrl;

	@Override
	public Integer call() {
		final AgentEnrollment.Outcome outcome = AgentEnrollment.run(
			issuerUrl,
			System.getenv(KEY_VARIABLE),
			PasswordEncrypt.getKeyStoreFile(false).toPath().toAbsolutePath().getParent(),
			AgentEnrollment.description(new AgentInfo()),
			BUDGET
		);
		System.out.println(outcome.line()); // NOSONAR
		return outcome.exitCode();
	}

	/**
	 * Entry point of the {@code enroll} launcher.
	 *
	 * @param args the command line arguments
	 */
	public static void main(String[] args) {
		System.setProperty("log4j2.configurationFile", "log4j2-cli.xml");
		// The outcome is the one line printed: no log line around it
		Configurator.setLevel("org.metricshub", Level.OFF);
		System.exit(new CommandLine(new EnrollCli()).execute(WindowsCommandLine.args(args)));
	}
}
