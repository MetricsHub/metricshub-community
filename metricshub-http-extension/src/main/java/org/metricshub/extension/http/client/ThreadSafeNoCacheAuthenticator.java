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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Provides the credentials of a request to HttpUrlConnection, for the Web server.
 * <p>
 * The authenticator is set on each connection with {@link HttpURLConnection#setAuthenticator(Authenticator)} rather than as the default one of the
 * JVM, and the JDK keeps one authentication cache per authenticator. There is one authenticator per host, port and
 * username, replaced when the password changes: the requests made with the same
 * credentials reuse the cache, as with the default authenticator, but a request never uses the credentials that
 * another request was given, and a former password is dropped as soon as it changes. The requests without
 * credentials share one authenticator, which hands nothing out, and the least recently used authenticators are
 * dropped beyond {@link #MAX_AUTHENTICATORS}.
 * </p>
 * <p>
 * HttpUrlConnection asks again for credentials each time the server refuses them, and resends the request until its
 * retry limit (the http.maxRedirects system property, 20 by default): a refused password would be sent 20 times.
 * The credentials are therefore handed out once per request for a given requesting URL, scheme and realm: a second ask means that the server refused them. A redirect back to a URL that the request already
 * authenticated, on the same host, is therefore refused too, as the JDK does not resend the credentials to it.
 * </p>
 * <p>
 * The connection asks for credentials in the thread of the request, as HttpUrlConnection is synchronous.
 * </p>
 */
final class ThreadSafeNoCacheAuthenticator extends Authenticator {

	/**
	 * The most authenticators kept: the least recently used one is dropped beyond, and its credentials are then
	 * no longer sent upfront to the next requests (they get the server's challenge first)
	 */
	static final int MAX_AUTHENTICATORS = 1000;

	/**
	 * The authenticators, by host, port and username, the least recently used first
	 */
	private static final Map<List<Object>, ThreadSafeNoCacheAuthenticator> AUTHENTICATORS = new LinkedHashMap<>(
		16,
		0.75f,
		true
	) {
		private static final long serialVersionUID = 1L;

		@Override
		protected boolean removeEldestEntry(final Map.Entry<List<Object>, ThreadSafeNoCacheAuthenticator> eldest) {
			return size() > MAX_AUTHENTICATORS;
		}
	};

	/**
	 * The authenticator of the requests without credentials, which hands nothing out
	 */
	private static final ThreadSafeNoCacheAuthenticator NO_CREDENTIALS = new ThreadSafeNoCacheAuthenticator(null, null);

	/**
	 * The credential asks already answered for the current request of this Thread, as URL, scheme and realm
	 */
	private static final ThreadLocal<Set<String>> SERVED = ThreadLocal.withInitial(HashSet::new);

	private final String username;
	private final char[] password;

	private ThreadSafeNoCacheAuthenticator(String username, char[] password) {
		this.username = username;
		this.password = password == null ? null : password.clone();
	}

	/**
	 * Provides the credentials of one request to its connection.
	 *
	 * @param connection The connection of the request, not connected yet
	 * @param username The username to be used to authenticate with the HTTP server
	 * @param password The associated password
	 */
	static void install(HttpURLConnection connection, String username, char[] password) {
		SERVED.get().clear();
		if (username == null || password == null) {
			connection.setAuthenticator(NO_CREDENTIALS);
			return;
		}

		final URL url = connection.getURL();
		final int port = url.getPort() == -1 ? url.getDefaultPort() : url.getPort();
		final List<Object> key = Arrays.asList(url.getHost(), port, username);
		final ThreadSafeNoCacheAuthenticator authenticator;
		synchronized (AUTHENTICATORS) {
			authenticator = AUTHENTICATORS.compute(
				key,
				(k, current) -> current != null && Arrays.equals(current.password, password)
					? current
					: new ThreadSafeNoCacheAuthenticator(username, password)
			);
		}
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
		// Return null if we don't have the necessary credentials (which is the default implementation),
		// if the asker is not the Web server (the credentials are the server's),
		// or if they were already handed out for this ask during the request: the server refused them
		final boolean server = getRequestorType() == RequestorType.SERVER;
		final String ask = getRequestingURL() + " " + getRequestingScheme() + " " + getRequestingPrompt();
		if (username == null || password == null || !server || !SERVED.get().add(ask)) {
			return null;
		}
		return new PasswordAuthentication(username, password);
	}
}
