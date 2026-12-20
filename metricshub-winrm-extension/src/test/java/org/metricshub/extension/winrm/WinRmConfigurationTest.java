package org.metricshub.extension.winrm;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.configuration.TransportProtocols;
import org.metricshub.winrm.service.client.auth.AuthenticationEnum;

class WinRmConfigurationTest {

	@Test
	void testValidateConfiguration() throws InvalidConfigurationException {
		assertDoesNotThrow(
			() -> WinRmConfiguration.builder()
				.username("user")
				.password("pass".toCharArray())
				.namespace("namespace")
				.port(443)
				.timeout(15L)
				.build()
				.validateConfiguration("resourceKey")
		);
		assertThrows(
			InvalidConfigurationException.class,
			() -> WinRmConfiguration.builder()
				.username("user")
				.password("pass".toCharArray())
				.timeout(-15L) // Bad timeout
				.build()
				.validateConfiguration("resourceKey")
		);
	}

	@Test
	void testToString() {
		assertEquals(
			"WinRm as Administrator",
			WinRmConfiguration.builder()
				.username("Administrator")
				.password("passwd".toCharArray())
				.timeout(15L)
				.build()
				.toString()
		);
	}

	@Test
	void testTrustAllCertificatesDefaultsToTrue() {
		assertTrue(new WinRmConfiguration().isTrustAllCertificates());
		assertTrue(WinRmConfiguration.builder().build().isTrustAllCertificates());
		assertFalse(WinRmConfiguration.builder().trustAllCertificates(false).build().isTrustAllCertificates());
	}

	@Test
	void testCopy() {
		final WinRmConfiguration winRmConfiguration = WinRmConfiguration.builder()
			.authentications(List.of(AuthenticationEnum.KERBEROS))
			.namespace("namespace")
			.password("password".toCharArray())
			.port(100)
			.protocol(TransportProtocols.HTTPS)
			.timeout(100L)
			.trustAllCertificates(false)
			.username("username")
			.build();

		final WinRmConfiguration winRmConfigurationCopy = (WinRmConfiguration) winRmConfiguration.copy();

		// Verify that the copied configuration has the same values as the original configuration
		assertEquals(winRmConfiguration, winRmConfigurationCopy);

		// Ensure that the copied configuration is a distinct object
		assert (winRmConfiguration != winRmConfigurationCopy);
		assert (winRmConfiguration.getAuthentications() != winRmConfigurationCopy.getAuthentications());
	}

	@Test
	void testGetProperty() {
		final WinRmConfiguration winRmConfiguration = WinRmConfiguration.builder()
			.namespace("myNamespace")
			.password("myPassword".toCharArray())
			.port(443)
			.protocol(TransportProtocols.HTTPS)
			.username("myUsername")
			.timeout(100L)
			.hostname("myHostname")
			.build();

		assertNull(winRmConfiguration.getProperty(null));
		assertNull(winRmConfiguration.getProperty(""));
		assertNull(winRmConfiguration.getProperty("badProperty"));
		assertNull(WinRmConfiguration.builder().build().getProperty("password"));

		assertEquals("myPassword", winRmConfiguration.getProperty("password"));
		assertEquals("myNamespace", winRmConfiguration.getProperty("namespace"));
		assertEquals("443", winRmConfiguration.getProperty("port"));
		assertEquals("https".toString(), winRmConfiguration.getProperty("protocol"));
		assertEquals("myUsername", winRmConfiguration.getProperty("username"));
		assertEquals("100", winRmConfiguration.getProperty("timeout"));
		assertEquals("myHostname", winRmConfiguration.getProperty("hostname"));
		assertEquals("true", winRmConfiguration.getProperty("trustAllCertificates"));
	}

	@Test
	void testIsCorrespondingProtocol() {
		final WinRmConfiguration winRmConfiguration = new WinRmConfiguration();
		assertFalse(winRmConfiguration.isCorrespondingProtocol(null));
		assertFalse(winRmConfiguration.isCorrespondingProtocol(""));
		assertFalse(winRmConfiguration.isCorrespondingProtocol("SNMP"));

		assertTrue(winRmConfiguration.isCorrespondingProtocol("winrm"));
		assertTrue(winRmConfiguration.isCorrespondingProtocol("WINRM"));
		assertTrue(winRmConfiguration.isCorrespondingProtocol("WinRm"));
	}

	@Test
	void testValidateConfigurationRejectsBasicOverHttp() {
		// Basic over plain HTTP would send the credentials in clear text
		final WinRmConfiguration overHttp = WinRmConfiguration.builder()
			.username("user")
			.password("pass".toCharArray())
			.protocol(TransportProtocols.HTTP)
			.authentications(List.of(AuthenticationEnum.NTLM, AuthenticationEnum.BASIC))
			.build();
		final InvalidConfigurationException exception = assertThrows(
			InvalidConfigurationException.class,
			() -> overHttp.validateConfiguration("resourceKey")
		);
		assertTrue(exception.getMessage().contains("Basic authentication"));

		// The same list over HTTPS is accepted
		assertDoesNotThrow(
			() -> WinRmConfiguration.builder()
				.username("user")
				.password("pass".toCharArray())
				.protocol(TransportProtocols.HTTPS)
				.authentications(List.of(AuthenticationEnum.NTLM, AuthenticationEnum.BASIC))
				.build()
				.validateConfiguration("resourceKey")
		);
	}

	@Test
	void testGetPort() {
		// The port of server.port, read through the configuration of the protocol
		final IConfiguration defaultPort = WinRmConfiguration.builder().build();
		assertEquals(5985, defaultPort.getPort());
		final IConfiguration configuredPort = WinRmConfiguration.builder().port(5986).build();
		assertEquals(5986, configuredPort.getPort());
	}
}
