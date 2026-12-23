package org.metricshub.engine.connector.deserializer.custom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.connector.model.identity.ConnectorIdentity;

class ConnectorInformationDeserializerTest {

	private static String information(final String yaml) throws Exception {
		return JsonHelper.buildYamlMapper().readValue(yaml, ConnectorIdentity.class).getInformation();
	}

	@Test
	void testShortDescriptionFromFrontMatter() throws Exception {
		assertEquals("Monitor X: disks and fans.", information("""
			information: |
			  ---
			  description: "Monitor X: disks and fans."
			  ---

			  The full document.

			  ---

			  After a horizontal rule.
			"""));
	}

	@Test
	void testTextWithoutFrontMatter() throws Exception {
		assertEquals("Monitors X.", information("information: Monitors X."));
		assertEquals("---\nno: end", ConnectorInformationDeserializer.getShortDescription("---\nno: end"));
		assertEquals("---\na: [\n---\ntext", ConnectorInformationDeserializer.getShortDescription("---\na: [\n---\ntext"));
		assertNull(information("displayName: X"));
	}
}
