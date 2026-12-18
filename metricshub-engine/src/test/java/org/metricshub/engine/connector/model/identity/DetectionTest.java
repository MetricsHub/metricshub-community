package org.metricshub.engine.connector.model.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.connector.model.common.DeviceKind;

class DetectionTest {

	@Test
	void testConstructorDefaults() {
		final Detection detection = new Detection(
			false,
			Set.of("onLastResort"),
			Collections.singleton(DeviceKind.WINDOWS),
			null,
			null,
			null
		);

		assertEquals(Set.of(), detection.getSupersedes());
		assertEquals(List.of(), detection.getCriteria());
		assertEquals(Set.of(), detection.getTags());
	}
}
