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

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.net.Authenticator;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.NetworkInterface;
import java.net.PasswordAuthentication;
import java.net.ProtocolException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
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

	/**
	 * Starts the given local server on {@code /cimom}: it answers every request with the given status, a 401 with a
	 * Basic challenge, and records the method and {@code Authorization} header of each request.
	 *
	 * @param server   The HTTP or HTTPS server to start
	 * @param status   The HTTP status to answer
	 * @param requests Receives "METHOD Authorization" for each request
	 * @return The started server
	 */
	private static HttpServer startServer(final HttpServer server, final int status, final List<String> requests) {
		server.createContext("/cimom", exchange -> {
			requests.add(exchange.getRequestMethod() + " " + exchange.getRequestHeaders().getFirst("Authorization"));
			if (status == 401) {
				exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"cimom\"");
			}
			exchange.sendResponseHeaders(status, -1);
			exchange.close();
		});
		server.start();
		return server;
	}

	private static URI cimomUri(final String scheme, final InetSocketAddress address) {
		return URI.create(scheme + "://127.0.0.1:" + address.getPort() + "/cimom");
	}

	@Test
	void testPostWithoutCredentialsGetsTheChallenge() throws Exception {
		final List<String> requests = new CopyOnWriteArrayList<>();
		final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		// Accepts any credentials, challenges a request without
		server.createContext("/cimom", exchange -> {
			final String authorization = exchange.getRequestHeaders().getFirst("Authorization");
			requests.add(exchange.getRequestMethod() + " " + authorization);
			if (authorization == null) {
				exchange.getResponseHeaders().add("WWW-Authenticate", "Basic realm=\"cimom\"");
			}
			exchange.sendResponseHeaders(authorization == null ? 401 : 200, -1);
			exchange.close();
		});
		server.start();
		final URI uri = cimomUri("http", server.getAddress());
		final Authenticator defaultAuthenticator = Authenticator.getDefault();
		// A library's default authenticator, whose credentials the JDK caches per server once they are accepted
		Authenticator.setDefault(new Authenticator() {
			@Override
			protected PasswordAuthentication getPasswordAuthentication() {
				return new PasswordAuthentication("user", "password".toCharArray());
			}
		});
		try {
			final HttpURLConnection authenticated = (HttpURLConnection) uri.toURL().openConnection();
			assertEquals(200, authenticated.getResponseCode());
			authenticated.disconnect();
			requests.clear();

			assertEquals(401, NetworkHelper.postWithoutCredentials(uri, 5000, false));
		} finally {
			Authenticator.setDefault(defaultAuthenticator);
			server.stop(0);
		}
		// One request, without the cached credentials
		assertEquals(List.of("POST null"), requests);
	}

	@Test
	void testPostWithoutCredentialsWithoutChallenge() throws Exception {
		final List<String> requests = new CopyOnWriteArrayList<>();
		final HttpServer server = startServer(HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0), 200, requests);
		try {
			assertEquals(200, NetworkHelper.postWithoutCredentials(cimomUri("http", server.getAddress()), 5000, false));
		} finally {
			server.stop(0);
		}
		assertEquals(List.of("POST null"), requests);
	}

	@Test
	void testPostWithoutCredentialsNotHttp() throws Exception {
		try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			// Reads the request, then answers something that is not HTTP
			final Thread answer = new Thread(() -> {
				try (Socket socket = server.accept()) {
					final BufferedReader reader = new BufferedReader(
						new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)
					);
					String line;
					do {
						line = reader.readLine();
					} while (line != null && !line.isEmpty());
					socket.getOutputStream().write("NOT HTTP\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
					socket.shutdownOutput();
				} catch (IOException e) {
					// The test fails on its assertion
				}
			});
			answer.start();
			final URI uri = cimomUri("http", (InetSocketAddress) server.getLocalSocketAddress());
			assertThrows(ProtocolException.class, () -> NetworkHelper.postWithoutCredentials(uri, 5000, false));
			answer.join(5000);
		}
	}

	@Test
	void testPostWithoutCredentialsInterrupted() throws Exception {
		// Accepts the connection (backlog) and never answers
		try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			final URI uri = cimomUri("http", (InetSocketAddress) silent.getLocalSocketAddress());
			final Thread caller = Thread.currentThread();
			final Thread interrupter = new Thread(() -> {
				try {
					Thread.sleep(500);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				caller.interrupt();
			});
			interrupter.start();
			try {
				// Not the read timeout (a SocketTimeoutException): the interruption
				final InterruptedIOException exception = assertThrows(
					InterruptedIOException.class,
					() -> NetworkHelper.postWithoutCredentials(uri, 5000, false)
				);
				assertEquals(InterruptedIOException.class, exception.getClass());
				assertTrue(Thread.currentThread().isInterrupted());
			} finally {
				// Cleared first: the interrupter may still be alive after its interrupt, and an interrupted join throws
				Thread.interrupted();
				interrupter.join();
			}
		}
	}

	@Test
	void testPostWithoutCredentialsClosedPort() throws Exception {
		final InetSocketAddress closed;
		try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			closed = (InetSocketAddress) socket.getLocalSocketAddress();
		}
		assertThrows(IOException.class, () -> NetworkHelper.postWithoutCredentials(cimomUri("http", closed), 5000, false));
	}

	@Test
	void testPostWithoutCredentialsSelfSignedCertificate() throws Exception {
		final HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		final KeyStore keyStore = KeyStore.getInstance("PKCS12");
		try (InputStream stream = getClass().getResourceAsStream("/network/self-signed.p12")) {
			keyStore.load(stream, "changeit".toCharArray());
		}
		final KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
		keyManagerFactory.init(keyStore, "changeit".toCharArray());
		final SSLContext sslContext = SSLContext.getInstance("TLS");
		sslContext.init(keyManagerFactory.getKeyManagers(), null, null);
		server.setHttpsConfigurator(new HttpsConfigurator(sslContext));
		startServer(server, 200, new CopyOnWriteArrayList<>());
		try {
			final URI uri = cimomUri("https", server.getAddress());
			assertEquals(200, NetworkHelper.postWithoutCredentials(uri, 5000, true));
			// The default trust store does not know the certificate
			assertThrows(IOException.class, () -> NetworkHelper.postWithoutCredentials(uri, 5000, false));
		} finally {
			server.stop(0);
		}
	}
}
