package org.metricshub.engine.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class HostConfigurationTest {

	@Test
	void testCopyKeepsTheClockOffsetPeriod() {
		assertEquals(0, HostConfiguration.builder().clockOffsetPeriod(0).build().copy().getClockOffsetPeriod());
	}
}
