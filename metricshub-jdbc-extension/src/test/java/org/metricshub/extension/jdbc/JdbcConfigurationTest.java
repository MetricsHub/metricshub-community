package org.metricshub.extension.jdbc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.identity.DriverInfo;

class JdbcConfigurationTest {

	@Test
	void testGenerateUrl() {
		final JdbcConfiguration jdbcConfiguration = JdbcConfiguration.builder()
			.type("mysql")
			.hostname("localhost")
			.port(3306)
			.build();

		final char[] expectedUrl = "jdbc:mysql://localhost:3306/".toCharArray();
		assertArrayEquals(expectedUrl, jdbcConfiguration.generateUrl());
	}

	@Test
	void testValidateConfigurationMissingUsername() {
		final JdbcConfiguration jdbcConfiguration = JdbcConfiguration.builder()
			.type("mysql")
			.database("testdb")
			.hostname("localhost")
			.username("")
			.build();

		final Exception exception = assertThrows(
			InvalidConfigurationException.class,
			() -> jdbcConfiguration.validateConfiguration("resourceKey")
		);

		assertEquals(
			"Resource resourceKey - Username value is invalid for JDBC. " +
				"This resource will not be monitored. Please verify the configured username value.",
			exception.getMessage()
		);
	}

	@Test
	void testValidateConfigurationInvalidTimeout() {
		final JdbcConfiguration jdbcConfiguration = JdbcConfiguration.builder()
			.username("testUser")
			.type("mysql")
			.database("testdb")
			.hostname("localhost")
			.timeout(-10L)
			.build();

		final Exception exception = assertThrows(
			InvalidConfigurationException.class,
			() -> jdbcConfiguration.validateConfiguration("resourceKey")
		);

		assertEquals(
			"Resource resourceKey - Timeout value is invalid for JDBC. " +
				"Timeout value returned: -10. This resource will not be monitored. " +
				"Please verify the configured timeout value.",
			exception.getMessage()
		);
	}

	@Test
	void testValidateConfigurationInvalidPort() {
		final JdbcConfiguration jdbcConfiguration = JdbcConfiguration.builder()
			.username("testUser")
			.type("mysql")
			.database("testdb")
			.hostname("localhost")
			.port(-1)
			.build();

		final Exception exception = assertThrows(
			InvalidConfigurationException.class,
			() -> jdbcConfiguration.validateConfiguration("resourceKey")
		);

		assertEquals(
			"Resource resourceKey - Invalid port configured for JDBC. " +
				"Port value returned: -1. This resource will not be monitored. " +
				"Please verify the configured port value.",
			exception.getMessage()
		);
	}

	@Test
	void testValidateConfigurationWithNullUrl() {
		final JdbcConfiguration jdbcConfiguration = JdbcConfiguration.builder()
			.username("testUser")
			.type("mysql")
			.database("testdb")
			.hostname("localhost")
			.port(3306)
			.url(null)
			.build();

		assertDoesNotThrow(() -> jdbcConfiguration.validateConfiguration("resourceKey"));
		assertNotNull(jdbcConfiguration.getUrl());
		assertEquals("jdbc:mysql://localhost:3306/testdb", new String(jdbcConfiguration.getUrl()));
	}

	@Test
	void testValidateConfigurationWithEmptyUrl() {
		final JdbcConfiguration jdbcConfiguration = JdbcConfiguration.builder()
			.username("testUser")
			.type("unsupported_db")
			.database("testdb")
			.hostname("localhost")
			.port(3306)
			.build();

		final Exception exception = assertThrows(
			InvalidConfigurationException.class,
			() -> jdbcConfiguration.validateConfiguration("resourceKey")
		);

		assertEquals(
			"Resource resourceKey - Invalid url configured for JDBC." +
				" This resource will not be monitored." +
				" Please verify the configured url value.",
			exception.getMessage()
		);
	}

	@Test
	void testValidateConfigurationWithPredefinedUrl() {
		final JdbcConfiguration jdbcConfiguration = JdbcConfiguration.builder()
			.username("testUser")
			.type("mysql")
			.database("testdb")
			.hostname("localhost")
			.port(3306)
			.url("jdbc:mysql://custom-host:3306/customdb".toCharArray())
			.build();

		assertDoesNotThrow(() -> jdbcConfiguration.validateConfiguration("resourceKey"));
		assertEquals("jdbc:mysql://custom-host:3306/customdb", new String(jdbcConfiguration.getUrl()));
	}

	@Test
	void testValidateConfigurationGeneratesUrlWhenUrlIsEmpty() {
		final JdbcConfiguration jdbcConfiguration = JdbcConfiguration.builder()
			.username("testUser")
			.type("mysql")
			.hostname("localhost")
			.port(3306)
			.url(new char[0]) // URL is empty
			.build();

		assertDoesNotThrow(() -> jdbcConfiguration.validateConfiguration("resourceKey"));
		assertNotNull(jdbcConfiguration.getUrl());
		assertEquals("jdbc:mysql://localhost:3306/", new String(jdbcConfiguration.getUrl()));
	}

	@Test
	void testValidateConfigurationAssignsDefaultPort() {
		final JdbcConfiguration jdbcConfiguration = JdbcConfiguration.builder()
			.username("testUser")
			.type("mysql")
			.database("testdb")
			.hostname("localhost")
			.port(null)
			.build();

		assertDoesNotThrow(() -> jdbcConfiguration.validateConfiguration("resourceKey"));
		assertEquals(3306, jdbcConfiguration.getPort());
	}

	@Test
	void testCopyConfigurationWithAllFields() {
		final JdbcConfiguration jdbcConfiguration = JdbcConfiguration.builder()
			.username("testUser")
			.password("password".toCharArray())
			.type("mysql")
			.database("testdb")
			.port(3306)
			.url("jdbc:mysql://localhost:3306/testdb".toCharArray())
			.timeout(200L)
			.driver(
				DriverInfo.builder()
					.className("org.mariadb.jdbc.Driver")
					.jarPath("$APP_DIR/extensions/jdbc/mariadb-3.x.jar")
					.build()
			)
			.build();
		final IConfiguration jdbcConfigurationCopy = jdbcConfiguration.copy();

		// Verify that the copied configuration has the same values as the original configuration
		assertEquals(jdbcConfiguration, jdbcConfigurationCopy);
		assertEquals(jdbcConfiguration.getDriver(), ((JdbcConfiguration) jdbcConfigurationCopy).getDriver());

		// Ensure that the copied configuration is a distinct object
		assert (jdbcConfiguration != jdbcConfigurationCopy);
	}

	@Test
	void testGenerateUrlPostgreSql() {
		JdbcConfiguration cfg = JdbcConfiguration.builder()
			.type("postgresql")
			.hostname("localhost")
			.port(5432)
			.database("mydb")
			.build();
		String url = String.valueOf(cfg.generateUrl());
		assertEquals("jdbc:postgresql://localhost:5432/mydb", url);
	}

	@Test
	void testGenerateUrlClickHouse() {
		final JdbcConfiguration jdbcConfiguration = JdbcConfiguration.builder()
			.type("clickhouse")
			.hostname("localhost")
			.port(8123)
			.database("metrics")
			.build();

		assertEquals("jdbc:clickhouse://localhost:8123/metrics", String.valueOf(jdbcConfiguration.generateUrl()));
	}

	@Test
	void testValidateConfigurationAssignsClickHouseDefaults() {
		final JdbcConfiguration jdbcConfiguration = JdbcConfiguration.builder()
			.username("default")
			.type("clickhouse")
			.hostname("localhost")
			.build();

		assertDoesNotThrow(() -> jdbcConfiguration.validateConfiguration("resourceKey"));
		assertEquals(8123, jdbcConfiguration.getPort());
		assertEquals("jdbc:clickhouse://localhost:8123/default", String.valueOf(jdbcConfiguration.getUrl()));
	}

	@Test
	void testGetProperty() {
		final JdbcConfiguration jdbcConfiguration = JdbcConfiguration.builder()
			.username("myUsername")
			.password("myPassword".toCharArray())
			.database("myDatabase")
			.port(443)
			.type("myType")
			.url("myUrl".toCharArray())
			.timeout(100L)
			.hostname("myHostname")
			.build();

		assertNull(jdbcConfiguration.getProperty(null));
		assertNull(jdbcConfiguration.getProperty(""));
		assertNull(jdbcConfiguration.getProperty("badProperty"));
		assertNull(JdbcConfiguration.builder().build().getProperty("password"));
		assertNull(JdbcConfiguration.builder().build().getProperty("url"));
		assertNull(JdbcConfiguration.builder().build().getProperty("port"));

		assertEquals("myUrl", jdbcConfiguration.getProperty("url"));
		assertEquals("myPassword", jdbcConfiguration.getProperty("password"));
		assertEquals("myUsername", jdbcConfiguration.getProperty("username"));
		assertEquals("myDatabase", jdbcConfiguration.getProperty("database"));
		assertEquals("443", jdbcConfiguration.getProperty("port"));
		assertEquals("myType", jdbcConfiguration.getProperty("type"));
		assertEquals("100", jdbcConfiguration.getProperty("timeout"));
		assertEquals("myHostname", jdbcConfiguration.getProperty("hostname"));
	}

	@Test
	void testIsCorrespondingProtocol() {
		final JdbcConfiguration jdbcConfiguration = new JdbcConfiguration();
		assertFalse(jdbcConfiguration.isCorrespondingProtocol(null));
		assertFalse(jdbcConfiguration.isCorrespondingProtocol(""));
		assertFalse(jdbcConfiguration.isCorrespondingProtocol("snmp"));
		assertTrue(jdbcConfiguration.isCorrespondingProtocol("JDBC"));
		assertTrue(jdbcConfiguration.isCorrespondingProtocol("jdbc"));
		assertTrue(jdbcConfiguration.isCorrespondingProtocol("JdBc"));
	}

	@Test
	void testGetPort() throws InvalidConfigurationException {
		// The port of server.port: the default of the database type, none for a URL alone
		final IConfiguration typed = JdbcConfiguration.builder().type("postgresql").hostname("host").build();
		typed.validateConfiguration("resource");
		assertEquals(5432, typed.getPort());
		final IConfiguration url = JdbcConfiguration.builder().url("jdbc:postgresql://host:5433/db".toCharArray()).build();
		url.validateConfiguration("resource");
		assertNull(url.getPort());
	}
}
