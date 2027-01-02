package org.metricshub.extension.localcommand;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.exception.InvalidConfigurationException;

/**
 * Test of {@link LocalCommandConfiguration}
 */
class LocalCommandConfigurationTest {

	public static final String LOCAL_COMMAND_CONFIGURATION_TO_STRING = "Local Commands";

	@Test
	void testToString() {
		final LocalCommandConfiguration localCommandConfiguration = new LocalCommandConfiguration();
		assertEquals(LOCAL_COMMAND_CONFIGURATION_TO_STRING, localCommandConfiguration.toString());
	}

	@Test
	void testValidateConfiguration() {
		final String resourceKey = "resource";
		final LocalCommandConfiguration osConfiguration = LocalCommandConfiguration.builder().timeout(120L).build();

		assertDoesNotThrow(() -> osConfiguration.validateConfiguration(resourceKey));

		osConfiguration.setTimeout(null);
		assertThrows(InvalidConfigurationException.class, () -> osConfiguration.validateConfiguration(resourceKey));

		osConfiguration.setTimeout(-1L);
		assertThrows(InvalidConfigurationException.class, () -> osConfiguration.validateConfiguration(resourceKey));
	}

	@Test
	void testCopy() {
		final LocalCommandConfiguration localCommandConfiguration = LocalCommandConfiguration.builder()
			.sudoCommand("sudoCommand")
			.timeout(100L)
			.useSudoCommands(Set.of("sudo"))
			.useSudo(true)
			.build();

		final LocalCommandConfiguration localCommandConfigurationCopy = (LocalCommandConfiguration) localCommandConfiguration
			.copy();

		// Verify that the copied configuration has the same values as the original configuration
		assertEquals(localCommandConfiguration, localCommandConfigurationCopy);

		// Ensure that the copied configuration is a distinct object
		assert (localCommandConfiguration != localCommandConfigurationCopy);
		assert (localCommandConfiguration.getUseSudoCommands() != localCommandConfigurationCopy.getUseSudoCommands());
	}

	@Test
	void testGetProperty() {
		final LocalCommandConfiguration localCommandConfiguration = LocalCommandConfiguration.builder()
			.sudoCommand("mySudocommand")
			.useSudo(true)
			.timeout(100L)
			.hostname("myHostname")
			.build();

		assertNull(localCommandConfiguration.getProperty(null));
		assertNull(localCommandConfiguration.getProperty(""));
		assertNull(localCommandConfiguration.getProperty("badProperty"));

		assertEquals("mySudocommand", localCommandConfiguration.getProperty("sudocommand"));
		assertEquals("true", localCommandConfiguration.getProperty("usesudo"));
		assertEquals("100", localCommandConfiguration.getProperty("timeout"));
		assertEquals("myHostname", localCommandConfiguration.getProperty("hostname"));
	}

	@Test
	void testIsCorrespondingProtocol() {
		final LocalCommandConfiguration localCommandConfiguration = new LocalCommandConfiguration();
		assertFalse(localCommandConfiguration.isCorrespondingProtocol(null));
		assertFalse(localCommandConfiguration.isCorrespondingProtocol(""));
		assertFalse(localCommandConfiguration.isCorrespondingProtocol("snmp"));
		assertTrue(localCommandConfiguration.isCorrespondingProtocol("LOCALCOMMAND"));
		assertTrue(localCommandConfiguration.isCorrespondingProtocol("localcommand"));
		assertTrue(localCommandConfiguration.isCorrespondingProtocol("LocalcoMMand"));
	}
}
