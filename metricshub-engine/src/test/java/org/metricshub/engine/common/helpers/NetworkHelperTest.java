package org.metricshub.engine.common.helpers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.WHITE_SPACE;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;

import java.io.IOException;
import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.SocketException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

class NetworkHelperTest {

	@Test
	void testIsLocalhostWithoutResolution() throws Exception {
		final String host = UUID.randomUUID().toString();
		// Taken before the mock, which stubs every static method of InetAddress
		final InetAddress loopback = InetAddress.getLoopbackAddress();
		try (MockedStatic<InetAddress> inetAddressMock = mockStatic(InetAddress.class)) {
			// The name resolves to the loopback: local when resolved, remote when it is not
			inetAddressMock.when(() -> InetAddress.getByName(eq(host))).thenReturn(loopback);
			assertTrue(NetworkHelper.isLocalhost(host, true));
			assertFalse(NetworkHelper.isLocalhost(host, false));
			inetAddressMock.verify(() -> InetAddress.getByName(eq(host)), times(1));
		}
		// The obvious local names need no resolution
		assertTrue(NetworkHelper.isLocalhost("localhost", false));
		assertTrue(NetworkHelper.isLocalhost(null, false));
		// An IP literal is read without DNS
		assertTrue(NetworkHelper.isLocalhost("127.0.0.2", false));
		assertFalse(NetworkHelper.isLocalhost("192.0.2.1", false));
	}

	@Test
	void testGetLocalCanonicalHostnameResolvesOnce() throws Exception {
		final String hostname = NetworkHelper.getLocalCanonicalHostname();
		assertEquals(InetAddress.getLocalHost().getCanonicalHostName(), hostname);

		// No new lookup: the name was resolved by the first call
		try (MockedStatic<InetAddress> inetAddressMock = mockStatic(InetAddress.class)) {
			assertEquals(hostname, NetworkHelper.getLocalCanonicalHostname());
			inetAddressMock.verifyNoInteractions();
		}
	}

	@Test
	void testIsLocalhost() throws Exception {
		assertTrue(NetworkHelper.isLocalhost("localhost"));
		assertTrue(NetworkHelper.isLocalhost("127.0.0.1"));
		assertTrue(NetworkHelper.isLocalhost("0:0:0:0:0:0:0:1"));
		assertTrue(NetworkHelper.isLocalhost("::1"));
		assertTrue(NetworkHelper.isLocalhost("0000:0000:0000:0000:0000:0000:0000:0001"));
		assertTrue(NetworkHelper.isLocalhost(InetAddress.getLocalHost().getHostName()));
		assertFalse(NetworkHelper.isLocalhost(UUID.randomUUID().toString()));
		assertTrue(NetworkHelper.isLocalhost(WHITE_SPACE));
		assertTrue(NetworkHelper.isLocalhost(""));
		assertTrue(NetworkHelper.isLocalhost(null));
		try (MockedStatic<InetAddress> inetAddressMock = mockStatic(InetAddress.class)) {
			final String randomHost = UUID.randomUUID().toString();
			inetAddressMock.when(() -> InetAddress.getByName(eq(randomHost))).thenReturn(null);
			assertFalse(NetworkHelper.isLocalhost(randomHost));
		}

		try (MockedStatic<NetworkInterface> networkInterface = mockStatic(NetworkInterface.class)) {
			final String randomHost = UUID.randomUUID().toString();
			final InetAddress mockedInetAddress = Mockito.mock(InetAddress.class);
			try (MockedStatic<InetAddress> inetAddressMock = mockStatic(InetAddress.class)) {
				inetAddressMock.when(() -> InetAddress.getByName(eq(randomHost))).thenReturn(mockedInetAddress);
				networkInterface.when(() -> NetworkInterface.getByInetAddress(mockedInetAddress))
					.thenThrow(new SocketException());
				assertFalse(NetworkHelper.isLocalhost(randomHost));
			}
		}
	}

	@Test
	void testGetFqdn() throws Exception {
		// hostname is null
		assertNull(NetworkHelper.getFqdn(null));

		// hostname is blank
		String hostname = "   ";
		assertEquals(hostname, NetworkHelper.getFqdn(hostname));

		// hostname cannot be resolved
		hostname = UUID.randomUUID().toString();
		assertEquals(hostname, NetworkHelper.getFqdn(hostname));

		// hostname can be resolved
		assertNotNull(NetworkHelper.getFqdn("localhost"));
	}

	@Test
	void testResolveDns() throws Exception {
		// hostname is null
		assertNull(NetworkHelper.resolveDns(null));

		// hostname is blank
		String hostname = "   ";
		assertNull(NetworkHelper.resolveDns(hostname));

		// hostname is empty
		hostname = "";
		assertNull(NetworkHelper.resolveDns(hostname));

		// hostname is an illegal hostname
		hostname = "-host";
		assertNull(NetworkHelper.resolveDns(hostname));

		// hostname can be resolved
		hostname = "localhost";
		assertNotNull(NetworkHelper.resolveDns(hostname));
	}

	@Test
	void testCreateUrlWithLocalhostIPv4() throws Exception {
		final URL url = NetworkHelper.createUrl("http", "127.0.0.1", 8080);
		assertEquals("http://127.0.0.1:8080", url.toString());
	}

	@Test
	void testCreateUrlWithLocalhostIPv6() throws Exception {
		{
			final URL url = NetworkHelper.createUrl("https", "::1", 443);
			assertEquals("https://[::1]:443", url.toString());
		}
		{
			final URL url = NetworkHelper.createUrl("https", "0:0:0:0:0:0:0:1", 443);
			assertEquals("https://[0:0:0:0:0:0:0:1]:443", url.toString());
		}
		{
			final URL url = NetworkHelper.createUrl("https", "0000:0000:0000:0000:0000:0000:0000:0001", 443);
			assertEquals("https://[0000:0000:0000:0000:0000:0000:0000:0001]:443", url.toString());
		}
	}

	@Test
	void testCreateUrlWithIPv6() throws Exception {
		final URL url = NetworkHelper.createUrl("https", "2001:db8::ff00:42:8329", 443);
		assertEquals("https://[2001:db8::ff00:42:8329]:443", url.toString());
		assertEquals("[2001:db8::ff00:42:8329]", url.getHost());
	}

	@Test
	void testCreateUrlWithIPv6AlreadyWrapped() throws Exception {
		final URL url = NetworkHelper.createUrl("https", "[2001:db8::ff00:42:8329]", 443);
		assertEquals("https://[2001:db8::ff00:42:8329]:443", url.toString());
		assertEquals("[2001:db8::ff00:42:8329]", url.getHost());
	}

	@Test
	void testCreateUrlWithIPv4() throws Exception {
		final URL url = NetworkHelper.createUrl("http", "192.168.1.1", 80);
		assertEquals("http://192.168.1.1:80", url.toString());
	}

	@Test
	void testCreateUrlWithNonStandardPort() throws Exception {
		final URL url = NetworkHelper.createUrl("ftp", "192.168.1.1", 2121);
		assertEquals("ftp://192.168.1.1:2121", url.toString());
	}

	@Test
	void testCreateUrlWithDefaultHttpPort() throws Exception {
		final URL url = NetworkHelper.createUrl("http", "example.com", 80);
		assertEquals("http://example.com:80", url.toString());
	}

	@Test
	void testCreateUrlWithDefaultHttpsPort() throws Exception {
		final URL url = NetworkHelper.createUrl("https", "example.com", 443);
		assertEquals("https://example.com:443", url.toString());
	}

	@Test
	void testCreateUrlWithoutPort() throws Exception {
		assertThrows(IllegalArgumentException.class, () -> NetworkHelper.createUrl("http", "example.com", null));
	}

	@Test
	void testCreateUrlWithoutHostnameOrIp() throws Exception {
		assertThrows(IllegalArgumentException.class, () -> NetworkHelper.createUrl("http", null, 80));
	}

	@Test
	void testCreateUrlWithoutProtocol() throws Exception {
		assertThrows(IllegalArgumentException.class, () -> NetworkHelper.createUrl(null, "example.com", 80));
	}

	@Test
	void testCreateUrlWithInvalidProtocol() throws Exception {
		assertThrows(MalformedURLException.class, () -> NetworkHelper.createUrl("htp", "example.com", 80));
	}

	@Test
	void testCreateUrlWithInvalidIp() throws Exception {
		assertThrows(UnknownHostException.class, () -> NetworkHelper.createUrl("http", "999.999.999.999", 80));
	}

	@Test
	void testIsLocalhostMatchesKernelHostnameWithoutDns() {
		try (
			MockedStatic<LocalOsHandler> os = mockStatic(LocalOsHandler.class);
			MockedStatic<Files> files = mockStatic(Files.class, Mockito.CALLS_REAL_METHODS);
			MockedStatic<InetAddress> inetAddress = mockStatic(InetAddress.class)
		) {
			os.when(LocalOsHandler::getOS).thenReturn(Optional.of(LocalOsHandler.LINUX));
			files.when(() -> Files.readString(Path.of("/proc/sys/kernel/hostname"))).thenReturn("agent-linux\n");
			// The machine's own name may not resolve in DNS (e.g. no /etc/hosts entry)
			inetAddress.when(() -> InetAddress.getByName(anyString())).thenThrow(new UnknownHostException());
			assertTrue(NetworkHelper.isLocalhost("agent-linux"));
			assertTrue(NetworkHelper.isLocalhost(" AGENT-LINUX "));
			assertFalse(NetworkHelper.isLocalhost("remote-" + UUID.randomUUID()));
		}
	}

	@Test
	void testIsMachineHostnameFromEnvironment() {
		try (MockedStatic<LocalOsHandler> os = mockStatic(LocalOsHandler.class)) {
			os.when(LocalOsHandler::getOS).thenReturn(Optional.of(LocalOsHandler.WINDOWS));
			assertTrue(NetworkHelper.isMachineHostname("ec-win", name -> "COMPUTERNAME".equals(name) ? "EC-WIN" : null));
			assertTrue(NetworkHelper.isMachineHostname("ec-linux", name -> "HOSTNAME".equals(name) ? "ec-linux" : null));
			assertFalse(NetworkHelper.isMachineHostname("other-host", name -> "ec-win"));
			assertFalse(NetworkHelper.isMachineHostname("ec-win", name -> null));
		}
	}

	@Test
	void testGetKernelHostname() {
		try (
			MockedStatic<LocalOsHandler> os = mockStatic(LocalOsHandler.class);
			MockedStatic<Files> files = mockStatic(Files.class, Mockito.CALLS_REAL_METHODS)
		) {
			os.when(LocalOsHandler::getOS).thenReturn(Optional.of(LocalOsHandler.LINUX));
			files.when(() -> Files.readString(Path.of("/proc/sys/kernel/hostname"))).thenReturn("agent-linux\n");
			assertEquals(Optional.of("agent-linux"), NetworkHelper.getKernelHostname());
			files.when(() -> Files.readString(Path.of("/proc/sys/kernel/hostname"))).thenReturn(" \n");
			assertEquals(Optional.empty(), NetworkHelper.getKernelHostname());
			files.when(() -> Files.readString(Path.of("/proc/sys/kernel/hostname")))
				.thenThrow(new IOException("Unavailable"));
			assertEquals(Optional.empty(), NetworkHelper.getKernelHostname());
			os.when(LocalOsHandler::getOS).thenReturn(Optional.of(LocalOsHandler.WINDOWS));
			assertEquals(Optional.empty(), NetworkHelper.getKernelHostname());
		}
	}

	@Test
	void testConnectTcpAccepted() throws IOException {
		try (ServerSocket server = new ServerSocket(0)) {
			assertTrue(NetworkHelper.connectTcp("127.0.0.1", server.getLocalPort(), 2000));
		}
	}

	@Test
	void testConnectTcpRefused() throws IOException {
		final int port;
		try (ServerSocket server = new ServerSocket(0)) {
			port = server.getLocalPort();
		}
		assertFalse(NetworkHelper.connectTcp("127.0.0.1", port, 2000));
	}

	@Test
	void testConnectTcpUnknownHost() {
		assertFalse(NetworkHelper.connectTcp("unknown-host-" + UUID.randomUUID() + ".invalid", 135, 2000));
	}
}
