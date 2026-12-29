package com.jcraft.jsch;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub OS Command Extension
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

import java.util.Arrays;
import java.util.List;

/**
 * The authentication of a {@link Session} whose credentials are known only once the keys are exchanged.
 * <p>
 * {@link Session#connect(int)} exchanges the keys and authenticates in one call. This class replaces its first
 * authentication step, the <code>none</code> method, and waits there for the username: the client can also check a
 * connection without sending any authentication request. It then tries a single method, the first one of
 * <code>PreferredAuthentications</code> that the server offers: a password refused by a method is never sent again by
 * another one.
 * <p>
 * It is in the package of jsch because neither {@link Session#setUserName(String)} nor the authentication methods are
 * public.
 */
public class DeferredUserAuth extends UserAuthNone {

	/**
	 * The {@link UserInfo} of the session.
	 */
	public interface Credentials extends UserInfo, UIKeyboardInteractive {
		/**
		 * Called once the keys are exchanged: waits for the username. The password and
		 * <code>PreferredAuthentications</code> are read after it.
		 *
		 * @return The username
		 */
		String awaitUsername();

		/**
		 * @return The password in UTF-8, erased once used, or null
		 */
		byte[] getPasswordBytes();
	}

	/**
	 * The server refused the credentials, or offers no method for them.
	 */
	public static class RefusedException extends JSchException {

		private static final long serialVersionUID = 1L;

		RefusedException(final String offered) {
			super("Authentication refused. Methods offered by the server: " + offered);
		}
	}

	@Override
	public boolean start(final Session session) throws Exception {
		final Credentials credentials = (Credentials) session.getUserInfo();
		session.setUserName(credentials.awaitUsername());
		if (super.start(session)) {
			return true;
		}
		if (getMethods() == null) {
			throw new JSchException("The server did not accept the authentication service");
		}
		final List<String> offered = Arrays.asList(Util.split(getMethods(), ","));
		final String method = Arrays.stream(Util.split(session.getConfig("PreferredAuthentications"), ","))
			.filter(offered::contains)
			.findFirst()
			.orElse("");
		try {
			final boolean authenticated = switch (method) {
				case "publickey" -> {
					if (session.getServerSigAlgs() == null) {
						// A server that does not announce its signatures is an old one, with only ssh-rsa for an RSA key: each other
						// signature counts as a failed attempt, and the server may allow very few of them
						final String algorithms = session.getConfig("PubkeyAcceptedAlgorithms");
						session.setConfig("PubkeyAcceptedAlgorithms", "ssh-rsa," + algorithms.replace(",ssh-rsa,", ","));
					}
					yield new UserAuthPublicKey().start(session);
				}
				case "password" -> {
					// Without UserInfo, a server that asks for a new password gets no answer
					session.setUserInfo(null);
					final byte[] password = credentials.getPasswordBytes();
					session.setPassword(password);
					// Both setPassword and UserAuthPassword leave no copy
					if (password != null) {
						Util.bzero(password);
					}
					yield new UserAuthPassword().start(session);
				}
				case "keyboard-interactive" -> new UserAuthKeyboardInteractive().start(session);
				default -> false;
			};
			if (authenticated) {
				return true;
			}
		} catch (JSchPartialAuthException e) {
			// The server wants another method after this one, which is not supported
		}
		throw new RefusedException(getMethods());
	}
}
