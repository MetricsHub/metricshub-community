package org.metricshub.extension.jdbc;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub JDBC Extension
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

import static com.fasterxml.jackson.annotation.Nulls.SKIP;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Builder.Default;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.helpers.StringHelper;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.identity.DriverInfo;
import org.metricshub.engine.deserialization.TimeDeserializer;

/**
 * Represents JDBC configuration in the MetricsHub extension system.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class JdbcConfiguration implements IConfiguration {

	private static final int DEFAULT_POSTGRESQL_PORT = 5432;
	private static final int DEFAULT_MYSQL_PORT = 3306;
	private static final int DEFAULT_ORACLE_PORT = 1521;
	private static final int DEFAULT_MSSQL_PORT = 1433;
	private static final int DEFAULT_INFORMIX_PORT = 9088;
	private static final int DEFAULT_H2_PORT = 9092;
	private static final int DEFAULT_CLICKHOUSE_PORT = 8123;
	private static final int INVALID_PORT = -1;

	/**
	 * The port of the address of a JDBC URL: after {@code //} (or {@code @} for Oracle thin), the host (a name or an
	 * IPv6 address in brackets), then the port, up to the end of the address
	 */
	private static final Pattern URL_PORT_PATTERN = Pattern.compile(
		"(?://|@)(?:\\[[^\\]]*\\]|[^/:;?@,\\[\\]]+):(\\d{1,5})(?=[/:;?,]|$)"
	);

	private String username;
	private char[] password;
	private char[] url;

	@Default
	@JsonSetter(nulls = SKIP)
	@JsonDeserialize(using = TimeDeserializer.class)
	private Long timeout = 120L;

	private String type;

	private Integer port;
	private String database;

	private String hostname;

	/**
	 * Optional JDBC driver requirement scoped to this resource configuration.
	 *
	 * <p>When present, takes priority over any connector-level {@code jdbc:} block and triggers
	 * pre-resolution of the declared driver class (and optional variant / jar hint) before the
	 * connection is opened. {@code null} means defer to the connector's declaration, if any.
	 */
	@JsonSetter(nulls = SKIP)
	private DriverInfo driver;

	@Override
	public String toString() {
		return username != null ? "JDBC as " + username : "JDBC";
	}

	@Override
	public void validateConfiguration(String resourceKey) throws InvalidConfigurationException {
		StringHelper.validateConfigurationAttribute(username, attr -> attr != null && attr.isBlank(), () -> """
			Resource %s - Username value is invalid for JDBC. \
			This resource will not be monitored. \
			Please verify the configured username value.\
			""".formatted(resourceKey));

		StringHelper.validateConfigurationAttribute(timeout, attr -> attr == null || attr < 0L, () -> """
			Resource %s - Timeout value is invalid for JDBC. \
			Timeout value returned: %s. This resource will not be monitored. \
			Please verify the configured timeout value.\
			""".formatted(resourceKey, timeout));

		// A blank database is no database, for the URL and for a connector that names its own database
		if (database != null && database.isBlank()) {
			database = null;
		}

		if (url == null || url.length == 0) {
			StringHelper.validateConfigurationAttribute(type, attr -> attr == null || attr.isBlank(), () -> """
				Resource %s - Invalid database type configured for JDBC. \
				Type value returned: %s. This resource will not be monitored. \
				Please verify the configured type value.\
				""".formatted(resourceKey, type));

			if (port == null) {
				port = getDefaultPort(type);
			}

			StringHelper.validateConfigurationAttribute(port, attr -> attr < 1 || attr > 65535, () -> """
				Resource %s - Invalid port configured for JDBC. \
				Port value returned: %s. This resource will not be monitored. \
				Please verify the configured port value.\
				""".formatted(resourceKey, port));
			url = generateUrl();
		} else if (port == null) {
			// The port the URL connects to, which server.port reports
			final Matcher matcher = URL_PORT_PATTERN.matcher(String.valueOf(url));
			if (matcher.find()) {
				port = Integer.valueOf(matcher.group(1));
			}
		}

		StringHelper.validateConfigurationAttribute(url, attr -> attr.length == 0, () -> """
			Resource %s - Invalid url configured for JDBC. This resource will not be monitored. \
			Please verify the configured url value.\
			""".formatted(resourceKey));
	}

	@Override
	public IConfiguration copy() {
		return JdbcConfiguration.builder()
			.database(database)
			.password(password)
			.port(port)
			.timeout(timeout)
			.type(type)
			.username(username)
			.url(url)
			.hostname(hostname)
			.driver(driver)
			.build();
	}

	/**
	 * Returns the default port based on the database type.
	 *
	 * @param databaseType The type of the database.
	 * @return The default port number for the given database type, or -1 if the type is not recognized.
	 */
	static Integer getDefaultPort(String databaseType) {
		return switch (databaseType.toLowerCase(Locale.ROOT)) {
			case "postgresql" -> DEFAULT_POSTGRESQL_PORT;
			case "mysql", "mariadb" -> DEFAULT_MYSQL_PORT;
			case "oracle" -> DEFAULT_ORACLE_PORT;
			case "mssql" -> DEFAULT_MSSQL_PORT;
			case "informix" -> DEFAULT_INFORMIX_PORT;
			case "h2" -> DEFAULT_H2_PORT;
			case "clickhouse" -> DEFAULT_CLICKHOUSE_PORT;
			default -> INVALID_PORT;
		};
	}

	/**
	 * Generates a JDBC URL based on the database type, hostname, database name, and port. Without a database name,
	 * the URL opens the default database of the server or of the login, or a database that every server has.
	 *
	 * @return The generated JDBC URL as a character array; an empty array when the {@code type}
	 *         is not recognized, or for H2 without a database name, which H2 requires.
	 */
	char[] generateUrl() {
		return switch (type.toLowerCase(Locale.ROOT)) {
			case "mysql" ->
				String.format("jdbc:mysql://%s:%d/%s", hostname, port, database != null ? database : "").toCharArray();
			case "mariadb" ->
				String.format("jdbc:mariadb://%s:%d/%s", hostname, port, database != null ? database : "").toCharArray();
			case "postgresql" ->
				String.format("jdbc:postgresql://%s:%d/%s", hostname, port, database != null ? database : "postgres")
					.toCharArray();
			case "mssql" ->
				String.format(
					"jdbc:sqlserver://%s:%d;encrypt=true;trustServerCertificate=true%s",
					hostname,
					port,
					database != null ? ";databaseName=" + database : ""
				).toCharArray();
			// The database is the name of an Oracle service. An empty name after a slash is a syntax error.
			case "oracle" ->
				String.format("jdbc:oracle:thin:@//%s:%d%s", hostname, port, database != null ? "/" + database : "")
					.toCharArray();
			case "informix" ->
				String.format("jdbc:informix-sqli://%s:%d/%s", hostname, port, database != null ? database : "sysmaster")
					.toCharArray();
			case "h2" ->
				(database != null ? String.format("jdbc:h2:tcp://%s:%d/%s", hostname, port, database) : "").toCharArray();
			case "clickhouse" ->
				String.format("jdbc:clickhouse://%s:%d/%s", hostname, port, database != null ? database : "default")
					.toCharArray();
			default -> new char[0];
		};
	}

	@Override
	public String getProperty(final String property) {
		if (property == null || property.isEmpty()) {
			return null;
		}
		switch (property.toLowerCase()) {
			case "database":
				return getDatabase();
			case "password":
				return getPassword() == null ? null : String.valueOf(getPassword());
			case "port":
				return Objects.toString(getPort(), null);
			case "timeout":
				return getTimeout().toString();
			case "type":
				return getType();
			case "username":
				return getUsername();
			case "url":
				return getUrl() == null ? null : String.valueOf(getUrl());
			case "hostname":
				return getHostname();
			default:
				return null;
		}
	}

	@Override
	public boolean isCorrespondingProtocol(final String protocol) {
		return JdbcExtension.IDENTIFIER.equalsIgnoreCase(protocol);
	}
}
