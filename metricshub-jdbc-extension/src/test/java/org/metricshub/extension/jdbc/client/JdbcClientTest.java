package org.metricshub.extension.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.metricshub.extension.jdbc.driver.JdbcDriverRegistry;
import org.metricshub.extension.jdbc.driver.JdbcDriverRegistryHolder;
import org.metricshub.extension.jdbc.driver.JdbcDriverSelection;
import org.metricshub.extension.jdbc.driver.LoadedDriver;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

class JdbcClientTest {

	/**
	 * URL parameters that make a client fail instead of waiting forever for a server that stopped answering.
	 */
	private static final String TIMEOUTS = "connectTimeout=5000&socketTimeout=5000";

	private static final JdbcDriverSelection H2_SELECTION = new JdbcDriverSelection("org.h2.Driver", null);

	@Test
	void testExecuteSelectQuery() throws SQLException {
		Connection connection = null;
		try {
			// Setup in-memory H2 database and create table
			String url = "jdbc:h2:mem:testdb1";
			connection = DriverManager.getConnection(url, "sa", "");

			try (Statement statement = connection.createStatement()) {
				// Create a sample table
				String createTableSQL = "CREATE TABLE users (id INT PRIMARY KEY, name VARCHAR(255));";
				statement.execute(createTableSQL);

				// Insert sample data
				String insertDataSQL = "INSERT INTO users (id, name) VALUES (1, 'John Doe'), (2, 'Jane Doe');";
				statement.execute(insertDataSQL);
			}

			// Test JDBCClient with a SELECT query on the in-memory H2 database
			String username = "sa";
			char[] password = "".toCharArray();
			String sqlQuery = "SELECT * FROM users";
			boolean showWarnings = false;
			int timeout = 30;

			SqlResult sqlResult = JdbcClient.execute(url, username, password, sqlQuery, showWarnings, timeout, H2_SELECTION);

			assertEquals("1", sqlResult.getResults().get(0).get(0));
			assertEquals("John Doe", sqlResult.getResults().get(0).get(1));
			assertEquals("2", sqlResult.getResults().get(1).get(0));
			assertEquals("Jane Doe", sqlResult.getResults().get(1).get(1));
		} finally {
			if (connection != null) {
				connection.close();
			}
		}
	}

	@Test
	void testExecuteInsertQuery() throws SQLException {
		Connection connection = null;
		try {
			// Setup in-memory H2 database and create table
			// Use a new in-memory H2 database
			String url = "jdbc:h2:mem:testdb2";
			connection = DriverManager.getConnection(url, "sa", "");

			try (Statement statement = connection.createStatement()) {
				// Create a sample table
				String createTableSQL = "CREATE TABLE users (id INT PRIMARY KEY, name VARCHAR(255));";
				statement.execute(createTableSQL);

				// Insert sample data
				String insertDataSQL = "INSERT INTO users (id, name) VALUES (1, 'John Doe'), (2, 'Jane Doe');";
				statement.execute(insertDataSQL);
			}

			// Test JDBCClient with an INSERT query
			String username = "sa";
			char[] password = "".toCharArray();
			String sqlQuery = "INSERT INTO users (id, name) VALUES (3, 'Alice');";
			boolean showWarnings = false;
			int timeout = 30;

			// Execute the INSERT query
			JdbcClient.execute(url, username, password, sqlQuery, showWarnings, timeout, H2_SELECTION);

			String selectQuery = "SELECT * FROM users WHERE id = 3";
			SqlResult sqlResult = JdbcClient.execute(
				url,
				username,
				password,
				selectQuery,
				showWarnings,
				timeout,
				H2_SELECTION
			);

			assertEquals("3", sqlResult.getResults().get(0).get(0));
			assertEquals("Alice", sqlResult.getResults().get(0).get(1));
		} finally {
			if (connection != null) {
				connection.close();
			}
		}
	}

	@Test
	void testOpenConnectionDriverOptions() throws SQLException {
		final Properties credentials = new Properties();
		credentials.setProperty("user", "user");
		credentials.setProperty("password", "pw");
		final Properties mysql = new Properties();
		mysql.putAll(credentials);
		mysql.setProperty("autoReconnect", "false");
		mysql.setProperty("retriesAllDown", "1");

		assertEquals(mysql, propertiesSentTo("com.mysql.cj.jdbc.Driver"));
		assertEquals(mysql, propertiesSentTo("com.mysql.jdbc.Driver"));
		assertEquals(credentials, propertiesSentTo("org.mariadb.jdbc.Driver"));
		assertEquals(credentials, propertiesSentTo("org.postgresql.Driver"));
	}

	@Test
	void testRefusedLoginIsSentOnce() throws Exception {
		try (RefusingServer server = new RefusingServer()) {
			final String host = "127.0.0.1:" + server.port();
			// Without its options, the MySQL driver sends this refused login 3 times
			assertRefusedOnce(
				server,
				"jdbc:mysql://" + host + "/db?autoReconnect=true&" + TIMEOUTS,
				"com.mysql.cj.jdbc.Driver"
			);
			// MariaDB Connector/J never retries a refused login, even with failover hosts
			assertRefusedOnce(
				server,
				"jdbc:mariadb:sequential://" + host + "," + host + "/db?" + TIMEOUTS,
				"org.mariadb.jdbc.Driver"
			);
			assertRefusedOnce(
				server,
				"jdbc:mariadb:failover://" + host + "," + host + "/db?" + TIMEOUTS,
				"org.mariadb.jdbc.Driver"
			);
			assertRefusedOnce(
				server,
				"jdbc:mariadb:loadbalance://" + host + "," + host + "/db?" + TIMEOUTS,
				"org.mariadb.jdbc.Driver"
			);
		}
	}

	/**
	 * Opens a connection with a mocked driver of the given class.
	 *
	 * @param driverClass The class name of the driver.
	 * @return The properties the driver received.
	 * @throws SQLException never (mock stubbing)
	 */
	private static Properties propertiesSentTo(final String driverClass) throws SQLException {
		final Connection connection = mock(Connection.class);
		final Driver driver = mock(Driver.class);
		final ArgumentCaptor<Properties> properties = ArgumentCaptor.forClass(Properties.class);
		when(driver.connect(eq("jdbc:x://db"), properties.capture())).thenReturn(connection);
		final JdbcDriverRegistry registry = mock(JdbcDriverRegistry.class);
		when(registry.resolve(driverClass, null)).thenReturn(new LoadedDriver(driver, null, null));
		try (MockedStatic<JdbcDriverRegistryHolder> holder = mockStatic(JdbcDriverRegistryHolder.class)) {
			holder.when(JdbcDriverRegistryHolder::get).thenReturn(registry);
			assertSame(
				connection,
				JdbcClient.openConnection("jdbc:x://db", "user", "pw".toCharArray(), new JdbcDriverSelection(driverClass, null))
			);
		}
		return properties.getValue();
	}

	/**
	 * Asserts that a connection to the refusing server fails with SQLState 28000 after one login.
	 *
	 * @param server      The server.
	 * @param url         The JDBC URL.
	 * @param driverClass The class name of the built-in driver.
	 */
	private static void assertRefusedOnce(final RefusingServer server, final String url, final String driverClass) {
		server.logins.set(0);
		final SQLException exception = assertThrows(
			SQLException.class,
			() -> JdbcClient.openConnection(url, "user", "pw".toCharArray(), new JdbcDriverSelection(driverClass, null))
		);
		assertEquals("28000", exception.getSQLState(), url);
		assertEquals(1, server.logins.get(), url);
	}

	/**
	 * A MySQL protocol server that refuses every login (error 1045, SQLState 28000) and counts them.
	 */
	private static class RefusingServer implements AutoCloseable {

		private final ServerSocket serverSocket;
		private final AtomicInteger logins = new AtomicInteger();

		RefusingServer() throws IOException {
			serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
			final Thread thread = new Thread(this::serve, "refusing-mysql-server");
			thread.setDaemon(true);
			thread.start();
		}

		int port() {
			return serverSocket.getLocalPort();
		}

		private void serve() {
			while (!serverSocket.isClosed()) {
				try (Socket socket = serverSocket.accept()) {
					// Handshake v10: mysql_native_password, protocol 4.1, no TLS
					final int capabilities = 0x1 | 0x8 | 0x200 | 0x8000 | 0x80000;
					final ByteArrayOutputStream handshake = new ByteArrayOutputStream();
					handshake.write(10);
					handshake.writeBytes("8.0.36\0".getBytes(StandardCharsets.US_ASCII));
					handshake.writeBytes(new byte[] { 1, 0, 0, 0 });
					handshake.writeBytes("abcdefgh\0".getBytes(StandardCharsets.US_ASCII));
					handshake.write(capabilities);
					handshake.write(capabilities >> 8);
					handshake.write(33);
					handshake.writeBytes(new byte[] { 2, 0 });
					handshake.write(capabilities >> 16);
					handshake.write(capabilities >> 24);
					handshake.write(21);
					handshake.writeBytes(new byte[10]);
					handshake.writeBytes("ijklmnopqrst\0mysql_native_password\0".getBytes(StandardCharsets.US_ASCII));
					writePacket(socket.getOutputStream(), 0, handshake.toByteArray());

					// The login of the client
					final InputStream input = socket.getInputStream();
					final byte[] header = input.readNBytes(4);
					if (header.length < 4) {
						// The client gave up before logging in
						continue;
					}
					input.readNBytes((header[0] & 0xff) | (header[1] & 0xff) << 8 | (header[2] & 0xff) << 16);
					logins.incrementAndGet();

					// ERR packet: 1045, SQLState 28000
					final ByteArrayOutputStream error = new ByteArrayOutputStream();
					error.writeBytes(new byte[] { (byte) 0xff, 0x15, 0x04 });
					error.writeBytes("#28000Access denied".getBytes(StandardCharsets.US_ASCII));
					writePacket(socket.getOutputStream(), header[3] + 1, error.toByteArray());
				} catch (IOException e) {
					// Closed, or the client gave up: next connection
				}
			}
		}

		private static void writePacket(final OutputStream output, final int sequence, final byte[] payload)
			throws IOException {
			output.write(new byte[] { (byte) payload.length, (byte) (payload.length >> 8), 0, (byte) sequence });
			output.write(payload);
			output.flush();
		}

		@Override
		public void close() throws IOException {
			serverSocket.close();
		}
	}
}
