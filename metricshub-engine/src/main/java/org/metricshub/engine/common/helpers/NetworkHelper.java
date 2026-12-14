package org.metricshub.engine.common.helpers;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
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

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.Authenticator;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MalformedURLException;
import java.net.NetworkInterface;
import java.net.ProtocolException;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.cert.X509Certificate;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;

/**
 * Helper class to retrieve network information.
 */
@Slf4j
public class NetworkHelper {

	/**
	 * Pattern for IPv6 address enclosed in square brackets ('[' and ']') as specified by
	 * <a href="https://www.ietf.org/rfc/rfc2732.txt">RFC 2732</a>
	 */
	private static final Pattern IPV6_ENCLOSED_IN_SQUARE_BRACKETS_PATTERN = Pattern.compile("^\\[.*\\]$");

	/**
	 * Typical localhost names, which we should figure out immediately
	 */
	private static final Set<String> TYPICAL_LOCALHOST_HOSTNAMES = Set.of(
		"localhost",
		"127.0.0.1",
		"::1",
		"0:0:0:0:0:0:0:1",
		"0000:0000:0000:0000:0000:0000:0000:0001"
	);

	/**
	 * Linux kernel hostname, readable even when the HOSTNAME variable is not exported (services)
	 */
	private static final Path KERNEL_HOSTNAME_PATH = Path.of("/proc/sys/kernel/hostname");

	/**
	 * Authenticator that answers no challenge: set on a connection, it keeps any default {@link Authenticator}
	 * installed by a library from sending credentials.
	 */
	private static final Authenticator NO_CREDENTIALS = new Authenticator() {};

	/**
	 * Trust manager that accepts any certificate, for requests that send nothing secret.
	 */
	private static final X509TrustManager TRUST_ALL = new X509TrustManager() {
		@Override
		public void checkClientTrusted(final X509Certificate[] chain, final String authType) {
			// Trusts any client
		}

		@Override
		public void checkServerTrusted(final X509Certificate[] chain, final String authType) {
			// Trusts any server: nothing secret is sent
		}

		@Override
		public X509Certificate[] getAcceptedIssuers() {
			return new X509Certificate[0];
		}
	};

	private NetworkHelper() {}

	/**
	 * Holds the canonical name of the local host, resolved on first use only: the reverse lookup behind it can take
	 * seconds (several on Windows), and the name does not change while the agent runs.
	 */
	private static final class LocalCanonicalHostname {

		private static final String VALUE = StringHelper.getValue(
			() -> InetAddress.getLocalHost().getCanonicalHostName(),
			"unknown"
		);
	}

	/**
	 * Get the canonical (fully qualified) name of the local host, resolved once per JVM.
	 *
	 * @return The canonical name of the local host, or "unknown" if it cannot be resolved.
	 */
	public static String getLocalCanonicalHostname() {
		return LocalCanonicalHostname.VALUE;
	}

	/**
	 * Read the Linux kernel hostname.
	 *
	 * @return the kernel hostname, or an empty {@link Optional} when not on Linux or unreadable
	 */
	public static Optional<String> getKernelHostname() {
		if (LocalOsHandler.getOS().filter(LocalOsHandler.LINUX::equals).isEmpty()) {
			return Optional.empty();
		}
		try {
			final String hostname = Files.readString(KERNEL_HOSTNAME_PATH).trim();
			return hostname.isEmpty() ? Optional.empty() : Optional.of(hostname);
		} catch (IOException e) {
			log.debug("Could not read the kernel hostname from {}: ", KERNEL_HOSTNAME_PATH, e);
			return Optional.empty();
		}
	}

	/**
	 * Check whether the given hostname is this machine's own name ({@code COMPUTERNAME},
	 * {@code HOSTNAME} or the Linux kernel hostname), without any DNS lookup.
	 *
	 * @param hostname    The hostname to check.
	 * @param envResolver Resolves an environment variable name to its value, or {@code null} if unset.
	 * @return {@code true} if the hostname matches a name of this machine, ignoring case.
	 */
	static boolean isMachineHostname(final String hostname, final UnaryOperator<String> envResolver) {
		final String candidate = hostname.trim();
		return Stream.concat(
			Stream.of(envResolver.apply("COMPUTERNAME"), envResolver.apply("HOSTNAME")),
			getKernelHostname().stream()
		).filter(Objects::nonNull).map(String::trim).anyMatch(candidate::equalsIgnoreCase);
	}

	/**
	 * Check whether the given hostname is a localhost.
	 *
	 * @param hostname The hostname to check.
	 * @return {@code true} if the hostname is a localhost, {@code false} otherwise.
	 */
	public static boolean isLocalhost(final String hostname) {
		return isLocalhost(hostname, true);
	}

	/**
	 * Check whether the given hostname is a localhost.
	 *
	 * @param hostname The hostname to check.
	 * @param resolve  Whether a hostname that is not obviously local is resolved through DNS; without it, only an IP
	 *                 literal can be local, any other name is remote.
	 * @return {@code true} if the hostname is a localhost, {@code false} otherwise.
	 */
	public static boolean isLocalhost(final String hostname, final boolean resolve) {
		// Empty or null hostname is assumed local
		if (hostname == null || hostname.isBlank()) {
			return true;
		}

		// Obvious case
		if (TYPICAL_LOCALHOST_HOSTNAMES.contains(hostname.toLowerCase())) {
			return true;
		}

		// This machine's own name (e.g. the default ${env::HOSTNAME:-localhost} host.name) is local
		// even when DNS cannot resolve it.
		if (isMachineHostname(hostname, System::getenv)) {
			return true;
		}

		// Try to resolve the provided hostname. Without resolution, only an IP literal is read, which needs no DNS
		InetAddress inetAddress = null;
		try {
			inetAddress = resolve ? InetAddress.getByName(hostname) : InetAddress.ofLiteral(hostname);
		} catch (IllegalArgumentException e) {
			// Not an IP literal, and not resolved: a remote host
			return false;
		} catch (UnknownHostException e) {
			log.warn(
				"Hostname {} - Could not resolve the hostname to a valid IP address. The host is considered remote.",
				hostname
			);
			return false;
		}

		if (inetAddress == null) {
			log.warn(
				"Hostname {} - Could not resolve the hostname to a valid IP address. The host is considered remote.",
				hostname
			);
			return false;
		}

		// Check if the address is a valid local or loop back
		if (inetAddress.isAnyLocalAddress() || inetAddress.isLoopbackAddress()) {
			return true;
		}

		// Check if the address is defined on any interface
		try {
			return NetworkInterface.getByInetAddress(inetAddress) != null;
		} catch (SocketException e) {
			log.warn(
				"Hostname {} - Could not find a network interface associated to this IP address. The network interface is considered remote.",
				hostname
			);
			log.debug("Hostname {} - Exception while checking network interfaces: ", hostname, e);
			return false;
		}
	}

	/**
	 * Resolve the IP address of the given hostname.
	 *
	 * @param hostname The hostname.
	 * @return The IP address of the hostname, or {@code null} if not resolved.
	 */
	public static String resolveDns(final String hostname) {
		String ipAddress = null;
		InetAddress inetAddress = null;

		if (hostname != null && !hostname.isBlank()) {
			try {
				inetAddress = InetAddress.getByName(hostname);

				if (inetAddress != null) {
					ipAddress = inetAddress.getHostAddress();
				}
			} catch (UnknownHostException e) {
				log.warn("Could not resolve {} into an IP address.", hostname);
				log.debug("UnknownHostException: ", e);
			}
		}

		return ipAddress;
	}

	/**
	 * Get the fully qualified domain name (FQDN) of the given hostname.
	 *
	 * @param hostname The hostname.
	 * @return The FQDN of the hostname, or the original hostname if not resolved.
	 */
	public static String getFqdn(final String hostname) {
		if (hostname != null && !hostname.isBlank()) {
			try {
				final InetAddress inetAddress = InetAddress.getByName(hostname);
				if (inetAddress != null) {
					return inetAddress.getCanonicalHostName();
				}
			} catch (UnknownHostException e) {
				log.error(
					"Hostname {} - Could not resolve the hostname to a valid IP address. Cannot retrieve FQDN. Using hostname as FQDN.",
					hostname
				);
				return hostname;
			}
		}

		return hostname;
	}

	/**
	 * Constructs a URL from the specified protocol, hostname or IP address, and port.
	 * It properly formats the URL for both IPv4 and IPv6 addresses.
	 *
	 * @param protocol     The communication protocol (e.g., "http", "https")
	 * @param hostnameOrIp The host name or IP address, IPv4 or IPv6
	 * @param portNumber   The port number
	 * @return a URL object constructed from the provided parameters
	 * @throws MalformedURLException if no protocol is specified, or an unknown protocol is found
	 * @throws UnknownHostException  if the IP address or hostname cannot be resolved
	 * @throws URISyntaxException    if the URI string constructed from the input parameters is syntactically incorrect
	 */
	public static URL createUrl(@NonNull String protocol, @NonNull String hostnameOrIp, @NonNull Integer portNumber)
		throws MalformedURLException, UnknownHostException, URISyntaxException {
		// Detect if the host is an IPv6 address
		final InetAddress address = InetAddress.getByName(hostnameOrIp);

		final String uriHost;
		if (
			address instanceof java.net.Inet6Address &&
				!IPV6_ENCLOSED_IN_SQUARE_BRACKETS_PATTERN.matcher(hostnameOrIp).matches()
		) {
			uriHost = "[" + hostnameOrIp + "]";
		} else {
			uriHost = hostnameOrIp;
		}

		// Format the URI and convert to URL
		return new URI(String.format("%s://%s:%d", protocol, uriHost, portNumber)).toURL();
	}

	/**
	 * Opens a TCP connection to the given port and closes it at once, without sending any data.
	 *
	 * @param hostname      The host to connect to.
	 * @param port          The TCP port.
	 * @param timeoutMillis The connection timeout, in milliseconds.
	 * @return {@code true} when the connection is accepted, {@code false} when it is refused, times out or the host
	 *         cannot be resolved.
	 */
	public static boolean connectTcp(@NonNull final String hostname, final int port, final int timeoutMillis) {
		try (Socket socket = new Socket()) {
			socket.connect(new InetSocketAddress(hostname, port), timeoutMillis);
			return true;
		} catch (IOException e) {
			log.debug("Hostname {} - TCP connection to port {} failed: {}", hostname, port, e.getMessage());
			return false;
		}
	}

	/**
	 * Sends a {@code POST} with an empty body and without credentials, and returns the HTTP status of the answer. A
	 * challenge (401) is returned as is: no authenticator answers it, and no redirect is followed. The request runs on
	 * a thread of its own, so an interrupted caller does not wait for it (see {@link ThreadHelper#executeInterruptibly}).
	 * Nothing is counted: the caller records the request.
	 *
	 * @param uri                  The HTTP or HTTPS URI to post to
	 * @param timeoutMs            The connect and read timeout, in milliseconds
	 * @param trustAllCertificates Whether an HTTPS server is accepted whatever its certificate and hostname (for
	 *                             this connection only)
	 * @return The HTTP status code
	 * @throws IOException when no HTTP answer was read: connection refused, timeout, failed TLS handshake, an answer
	 *                     that is not HTTP ({@link ProtocolException}), or an {@link InterruptedIOException} when the
	 *                     caller is interrupted (its interrupt status is kept)
	 */
	public static int postWithoutCredentials(final URI uri, final long timeoutMs, final boolean trustAllCertificates)
		throws IOException {
		try {
			return ThreadHelper.executeInterruptibly(() -> post(uri, timeoutMs, trustAllCertificates));
		} catch (InterruptedException e) {
			final InterruptedIOException interrupted = new InterruptedIOException("POST " + uri + " interrupted");
			interrupted.initCause(e);
			throw interrupted;
		} catch (ExecutionException e) {
			final Throwable cause = e.getCause();
			if (cause instanceof IOException ioException) {
				throw ioException;
			}
			if (cause instanceof RuntimeException runtimeException) {
				throw runtimeException;
			}
			if (cause instanceof Error error) {
				throw error;
			}
			throw new IOException(cause);
		}
	}

	/**
	 * Sends the request of {@link #postWithoutCredentials(URI, long, boolean)} on the current thread.
	 *
	 * @param uri                  The HTTP or HTTPS URI to post to
	 * @param timeoutMs            The connect and read timeout, in milliseconds
	 * @param trustAllCertificates Whether an HTTPS server is accepted whatever its certificate and hostname
	 * @return The HTTP status code
	 * @throws IOException when no HTTP answer was read
	 */
	private static int post(final URI uri, final long timeoutMs, final boolean trustAllCertificates) throws IOException {
		final HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
		try {
			connection.setRequestMethod("POST");
			connection.setDoOutput(true);
			connection.setFixedLengthStreamingMode(0);
			connection.setInstanceFollowRedirects(false);
			connection.setAuthenticator(NO_CREDENTIALS);
			final int timeout = (int) Math.min(timeoutMs, Integer.MAX_VALUE);
			connection.setConnectTimeout(timeout);
			connection.setReadTimeout(timeout);
			if (trustAllCertificates && connection instanceof HttpsURLConnection httpsConnection) {
				httpsConnection.setSSLSocketFactory(trustAllSocketFactory());
				httpsConnection.setHostnameVerifier((hostname, session) -> true); // NOSONAR nothing secret is sent
			}
			connection.getOutputStream().close();
			final int status = connection.getResponseCode();
			// -1: something answered, but not HTTP
			if (status == -1) {
				throw new ProtocolException("Not an HTTP response from " + uri);
			}
			return status;
		} finally {
			connection.disconnect();
		}
	}

	/**
	 * Creates a socket factory that accepts any server certificate.
	 *
	 * @return A new {@link SSLSocketFactory}
	 */
	private static SSLSocketFactory trustAllSocketFactory() {
		try {
			final SSLContext sslContext = SSLContext.getInstance("TLS");
			sslContext.init(null, new TrustManager[] { TRUST_ALL }, null);
			return sslContext.getSocketFactory();
		} catch (GeneralSecurityException e) {
			// The JDK always provides TLS
			throw new IllegalStateException("Cannot create a TLS context", e);
		}
	}
}
