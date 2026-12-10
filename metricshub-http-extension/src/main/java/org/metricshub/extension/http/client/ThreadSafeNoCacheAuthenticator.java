package org.metricshub.extension.http.client;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub HTTP Extension
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2026 MetricsHub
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

import java.net.Authenticator;
import java.net.HttpURLConnection;
import java.net.PasswordAuthentication;
import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Provides the credentials of a request to HttpUrlConnection, for the Web server and for the proxy.
 * <p>
 * Java 21+ variant, loaded from META-INF/versions/21 of the multi-release jar. The authenticator is set on each
 * connection with {@link HttpURLConnection#setAuthenticator(Authenticator)} rather than as the default one of the
 * JVM, and the JDK keeps one authentication cache per authenticator. There is one authenticator per host, port,
 * username and proxy username, replaced when one of the passwords changes: the requests made with the same
 * credentials reuse the cache, as with the default authenticator, but a request never uses the credentials that
 * another request was given, and a former password is dropped as soon as it changes.
 * </p>
 * <p>
 * HttpUrlConnection asks again for credentials each time the server refuses them, and resends the request until its
 * retry limit (the http.maxRedirects system property, 20 by default): a refused password would be sent 20 times.
 * The credentials are therefore handed out once per request for a given requestor type, requesting URL, scheme and
 * realm: a second ask means that the server refused them. A redirect back to a URL that the request already
 * authenticated, on the same host, is therefore refused too, as the JDK does not resend the credentials to it.
 * </p>
 * <p>
 * The connection asks for credentials in the thread of the request, as HttpUrlConnection is synchronous.
 * </p>
 */
final class ThreadSafeNoCacheAuthenticator extends Authenticator {

	/**
	 * The authenticators, by host, port, username and proxy username.
	 * ponytail: one entry per host, port and username ever used, never evicted, bound the map if a caller ever
	 * walks through an unbounded set of hosts or users.
	 */
	private static final Map<List<Object>, ThreadSafeNoCacheAuthenticator> AUTHENTICATORS = new ConcurrentHashMap<>();

	/**
	 * The credential asks already answered for the current request of this Thread, as requestor type, URL, scheme
	 * and realm
	 */
	private static final ThreadLocal<Set<String>> SERVED = ThreadLocal.withInitial(HashSet::new);

	private final String username;
	private final char[] password;
	private final String proxyUsername;
	private final char[] proxyPassword;

	private ThreadSafeNoCacheAuthenticator(String username, char[] password, String proxyUsername, char[] proxyPassword) {
		this.username = username;
		this.password = password == null ? null : password.clone();
		this.proxyUsername = proxyUsername;
		this.proxyPassword = proxyPassword == null ? null : proxyPassword.clone();
	}

	/**
	 * Provides the credentials of one request to its connection.
	 *
	 * @param connection The connection of the request, not connected yet
	 * @param username The username to be used to authenticate with the HTTP server
	 * @param password The associated password
	 * @param proxyUsername The user name to be used to authenticate with the proxy server
	 * @param proxyPassword The associated password
	 */
	static void install(
		HttpURLConnection connection,
		String username,
		char[] password,
		String proxyUsername,
		char[] proxyPassword
	) {
		final URL url = connection.getURL();
		final int port = url.getPort() == -1 ? url.getDefaultPort() : url.getPort();
		final List<Object> key = Arrays.asList(url.getHost(), port, username, proxyUsername);
		final ThreadSafeNoCacheAuthenticator authenticator = AUTHENTICATORS.compute(
			key,
			(k, current) -> current != null &&
				Arrays.equals(current.password, password) &&
				Arrays.equals(current.proxyPassword, proxyPassword)
					? current
					: new ThreadSafeNoCacheAuthenticator(username, password, proxyUsername, proxyPassword)
		);
		SERVED.get().clear();
		connection.setAuthenticator(authenticator);
	}

	/**
	 * Forgets the credential asks answered for the request of this Thread, once it is finished.
	 */
	static void clearCredentials() {
		SERVED.remove();
	}

	@Override
	protected PasswordAuthentication getPasswordAuthentication() {
		// The username and password for the server, if it's the server requesting it,
		// or for the proxy if it's the proxy requesting it
		final boolean proxy = getRequestorType() == RequestorType.PROXY;
		final String user = proxy ? proxyUsername : username;
		final char[] pass = proxy ? proxyPassword : password;

		// Return null if we don't have the necessary credentials (which is the default implementation),
		// or if they were already handed out for this ask during the request: the server refused them
		final String ask = getRequestorType() +
			" " +
			getRequestingURL() +
			" " +
			getRequestingScheme() +
			" " +
			getRequestingPrompt();
		if (user == null || pass == null || !SERVED.get().add(ask)) {
			return null;
		}
		return new PasswordAuthentication(user, pass);
	}
}
