package org.metricshub.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.metricshub.agent.fleet.AgentEnrollment;
import picocli.CommandLine;

class EnrollCliTest {

	@Test
	void testWrongArgumentIsALocalError() {
		// Never 2, which means that Central refused the enrollment
		assertEquals(AgentEnrollment.LOCAL_ERROR, new CommandLine(new EnrollCli()).execute("--unknown"));
	}
}
