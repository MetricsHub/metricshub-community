package org.metricshub.extension.jmx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.ServerSocket;
import java.rmi.registry.LocateRegistry;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.management.ObjectName;
import javax.management.remote.JMXAuthenticator;
import javax.management.remote.JMXConnectorServer;
import javax.management.remote.JMXConnectorServerFactory;
import javax.management.remote.JMXServiceURL;
import javax.security.auth.Subject;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.telemetry.TelemetryManager;

class JmxRequestExecutorIT {

	private static JMXConnectorServer connectorServer;
	private static int jmxPort;
	private static JMXConnectorServer securedConnectorServer;
	private static int securedJmxPort;

	public interface TestJmxMBean {
		String getName();
	}

	public static class TestJmx implements TestJmxMBean {

		@Override
		public String getName() {
			return "test-name";
		}
	}

	@BeforeAll
	static void startJmxServer() throws Exception {
		final var mbeanServer = ManagementFactory.getPlatformMBeanServer();

		// Register a simple MBean
		final var name = new ObjectName("org.metricshub.extension.jmx:type=TestJmx");
		mbeanServer.registerMBean(new TestJmx(), name);

		// Dynamically allocate a free port
		jmxPort = findFreePort();
		LocateRegistry.createRegistry(jmxPort);

		final var url = new JMXServiceURL(String.format("service:jmx:rmi:///jndi/rmi://localhost:%d/jmxrmi", jmxPort));

		connectorServer = JMXConnectorServerFactory.newJMXConnectorServer(url, null, mbeanServer);
		connectorServer.start();

		// A second server that accepts only admin/secret
		securedJmxPort = findFreePort();
		LocateRegistry.createRegistry(securedJmxPort);
		final JMXAuthenticator authenticator = credentials -> {
			if (
				credentials instanceof String[] pair && pair.length == 2 && "admin".equals(pair[0]) && "secret".equals(pair[1])
			) {
				return new Subject();
			}
			throw new SecurityException("Invalid credentials");
		};
		securedConnectorServer = JMXConnectorServerFactory.newJMXConnectorServer(
			new JMXServiceURL(String.format("service:jmx:rmi:///jndi/rmi://localhost:%d/jmxrmi", securedJmxPort)),
			Map.of(JMXConnectorServer.AUTHENTICATOR, authenticator),
			mbeanServer
		);
		securedConnectorServer.start();
	}

	@AfterAll
	static void stopJmxServer() throws Exception {
		if (connectorServer != null) {
			connectorServer.stop();
		}
		if (securedConnectorServer != null) {
			securedConnectorServer.stop();
		}
	}

	@Test
	void testShouldFetchAttributeFromLiveJmxServer() throws Exception {
		final JmxConfiguration config = JmxConfiguration.builder().hostname("localhost").port(jmxPort).build();

		final List<List<String>> result = new JmxRequestExecutor().fetchMBean(
			config,
			"org.metricshub.extension.jmx:type=TestJmx",
			List.of("Name"),
			List.of(),
			null,
			null
		);

		assertNotNull(result, "Result should not be null");
		assertEquals(1, result.size(), "Should return one row");
		assertEquals("test-name", result.get(0).get(0), "Attribute value should match");
	}

	@Test
	void testShouldSucceedHealthCheck() throws Exception {
		final JmxConfiguration config = JmxConfiguration.builder().hostname("localhost").port(jmxPort).build();

		final boolean isAlive = new JmxRequestExecutor().checkConnection(config, null);
		assertTrue(isAlive, "checkConnection should return true");
	}

	@Test
	void testConnectivityAndAuthenticationAgainstAPasswordProtectedServer() throws Exception {
		final JmxExtension extension = new JmxExtension();

		// Connectivity sends no credentials: the server refuses them, so it answers
		final TelemetryManager wrongPassword = telemetryManager(securedJmxPort, "admin", "wrong");
		assertEquals(Optional.of(true), extension.checkConnectivity(wrongPassword));
		assertEquals(Optional.of(false), extension.checkProtocol(wrongPassword));

		final TelemetryManager rightPassword = telemetryManager(securedJmxPort, "admin", "secret");
		assertEquals(Optional.of(true), extension.checkConnectivity(rightPassword));
		assertEquals(Optional.of(true), extension.checkProtocol(rightPassword));

		// No username, nothing to authenticate
		assertEquals(Optional.empty(), extension.checkProtocol(telemetryManager(securedJmxPort, null, null)));

		// Nothing listens on a fresh free port
		assertEquals(Optional.of(false), extension.checkConnectivity(telemetryManager(findFreePort(), null, null)));
	}

	/**
	 * Builds the telemetry manager of localhost with a JMX configuration.
	 *
	 * @param port     the JMX port
	 * @param username the username, or {@code null}
	 * @param password the password, or {@code null}
	 * @return the telemetry manager
	 */
	private static TelemetryManager telemetryManager(final int port, final String username, final String password) {
		final JmxConfiguration configuration = JmxConfiguration.builder()
			.hostname("localhost")
			.port(port)
			.username(username)
			.password(password == null ? null : password.toCharArray())
			.timeout(30L)
			.build();
		return TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname("localhost")
					.configurations(Map.of(JmxConfiguration.class, configuration))
					.build()
			)
			.build();
	}

	/**
	 * Find a free port number by creating a temporary server socket.
	 *
	 * @return return an int value representing a free port
	 * @throws IOException if an I/O error occurs when creating the socket
	 */
	private static int findFreePort() throws IOException {
		try (var socket = new ServerSocket(0)) {
			socket.setReuseAddress(true);
			return socket.getLocalPort();
		}
	}
}
