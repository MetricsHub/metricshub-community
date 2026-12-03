package org.metricshub.agent.fleet;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Agent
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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.agent.config.CentralAuthConfig;
import org.metricshub.agent.config.CentralConfig;
import org.metricshub.agent.fleet.AgentCredentialStore.LocalIdentity;
import org.metricshub.agent.fleet.AgentCredentialStore.Status;
import org.metricshub.agent.tunnel.client.TunnelSettings;

/**
 * The two files the install command leaves in the {@code security} directory, turned into the effective
 * {@code central} configuration when the agent context is built:
 * <ul>
 * <li>{@value AgentCredentialStore#ENROLLMENT_FILENAME}, written by the installer, gives the issuer and the
 * enrollment key until the agent is enrolled;</li>
 * <li>{@value AgentCredentialStore#BOOTSTRAP_FILENAME}, written by the agent from Central's answer, gives the issuer
 * and the channels' endpoints once it is enrolled.</li>
 * </ul>
 * <p>
 * The YAML always wins: {@code central.enabled: false} turns Central off whatever these files say, a
 * {@code central.auth} wins as a whole, and {@code central.url} or a channel's {@code endpoint} wins over the
 * bootstrap. Without either file, nothing changes and nothing is created.
 * </p>
 */
@Slf4j
public final class CentralBootstrap {

	private static final ObjectMapper JSON = new ObjectMapper();
	private static final String ISSUER_URL = "issuer_url";
	private static final String ENROLLMENT_KEY = "enrollment_key";
	private static final String OPAMP_URL = "opamp_url";
	private static final String TUNNEL_URL = "tunnel_url";
	private static final String METRICS_URL = "metrics_url";

	/**
	 * The URLs Central answered at the enrollment.
	 *
	 * @param issuerUrl  Central's issuer, normalized
	 * @param opampUrl   the OpAMP endpoint
	 * @param tunnelUrl  the tunnel endpoint
	 * @param metricsUrl the metrics endpoint
	 */
	public record Bootstrap(String issuerUrl, String opampUrl, String tunnelUrl, String metricsUrl) {
		/**
		 * @return the content of the bootstrap file
		 * @throws IOException when it cannot be serialized
		 */
		byte[] toJson() throws IOException {
			final Map<String, String> content = new LinkedHashMap<>();
			content.put(ISSUER_URL, issuerUrl);
			content.put(OPAMP_URL, opampUrl);
			content.put(TUNNEL_URL, tunnelUrl);
			content.put(METRICS_URL, metricsUrl);
			return JSON.writeValueAsBytes(content);
		}
	}

	private CentralBootstrap() {}

	/**
	 * @param issuerUrl an issuer URL
	 * @return it trimmed and without a trailing {@code /}, the form Central answers
	 */
	public static String normalizeIssuer(final String issuerUrl) {
		return issuerUrl.trim().replaceAll("/+$", "");
	}

	/**
	 * Refuses an issuer URL that is not an origin, {@code https://host[:port]} ({@code http://} on a loopback
	 * address only).
	 *
	 * @param issuerUrl the issuer URL, not blank
	 * @param name      what holds it, named in the message
	 * @throws IllegalStateException when it is refused
	 */
	static void checkIssuer(final String issuerUrl, final String name) {
		final URI issuer;
		try {
			issuer = URI.create(issuerUrl.trim());
		} catch (IllegalArgumentException e) {
			throw new CentralConfigurationException(AgentStatus.INVALID_CONFIGURATION, name + " is not a valid URL.", e);
		}
		if (!CentralTokenProvider.isAcceptable(issuer)) {
			throw new CentralConfigurationException(
				AgentStatus.INVALID_CONFIGURATION,
				name + " must use https:// (http:// is accepted for a loopback address only)."
			);
		}
		final String path = issuer.getRawPath();
		if (
			issuer.getRawUserInfo() != null ||
				issuer.getPort() == 0 ||
				issuer.getPort() > 65535 ||
				issuer.getRawQuery() != null ||
				issuer.getRawFragment() != null ||
				(path != null && !path.isEmpty() && !"/".equals(path))
		) {
			throw new CentralConfigurationException(
				AgentStatus.INVALID_CONFIGURATION,
				name + " must be an origin, scheme://host[:port], without a path, a query or a fragment."
			);
		}
	}

	/**
	 * Reads the {@code bootstrap} object of an enroll or recover answer, or of the bootstrap file.
	 *
	 * @param node the object
	 * @return the bootstrap, its issuer normalized
	 * @throws IllegalStateException naming the field that is missing or refused, never quoting the answer
	 */
	static Bootstrap parse(final JsonNode node) {
		if (node == null || !node.isObject()) {
			throw new IllegalStateException("bootstrap is missing.");
		}
		final String issuerUrl = text(node, ISSUER_URL);
		checkIssuer(issuerUrl, "bootstrap." + ISSUER_URL);
		final String opampUrl = text(node, OPAMP_URL);
		final String tunnelUrl = text(node, TUNNEL_URL);
		final String metricsUrl = text(node, METRICS_URL);
		checkUrl(opampUrl, OPAMP_URL, "https", "http");
		checkUrl(tunnelUrl, TUNNEL_URL, "wss", "ws");
		checkUrl(metricsUrl, METRICS_URL, "https", "http");
		return new Bootstrap(normalizeIssuer(issuerUrl), opampUrl.trim(), tunnelUrl.trim(), metricsUrl.trim());
	}

	private static String text(final JsonNode node, final String field) {
		final JsonNode value = node.get(field);
		if (value == null || !value.isTextual() || value.asText().isBlank()) {
			throw new IllegalStateException("bootstrap." + field + " is missing.");
		}
		return value.asText();
	}

	/**
	 * @param url       the URL
	 * @param field     its field, named in the message
	 * @param secure    the scheme accepted for any host
	 * @param cleartext the scheme accepted for a literal loopback host only
	 */
	private static void checkUrl(final String url, final String field, final String secure, final String cleartext) {
		final URI uri;
		try {
			uri = URI.create(url.trim());
		} catch (IllegalArgumentException e) {
			throw new IllegalStateException("bootstrap." + field + " is not a valid URL.", e);
		}
		final String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
		if (
			uri.getHost() == null ||
				!(secure.equals(scheme) || (cleartext.equals(scheme) && TunnelSettings.isLiteralLoopback(uri.getHost())))
		) {
			throw new IllegalStateException(
				"bootstrap." +
					field +
					" must use " +
					secure +
					":// (" +
					cleartext +
					":// is accepted for a loopback address only)."
			);
		}
	}

	/**
	 * Turns the files of the security directory into the effective {@code central} configuration. Called when the agent
	 * context is built, right after the configuration is read.
	 *
	 * @param central    the {@code central} configuration read from the YAML, changed in place
	 * @param configNode the merged configuration, which tells an unwritten {@code central.enabled} from a {@code false}
	 * @param store      the credential store of the security directory, opened only when one of the files exists
	 * @return the bootstrap of the enrolled identity, when it answers the effective issuer, else {@code null}: its
	 *         {@code metrics_url} is the default endpoint of the Central metrics destination
	 * @throws IOException           when the local identity cannot be read
	 * @throws IllegalStateException when a file is refused, naming it
	 */
	public static Bootstrap apply(
		final CentralConfig central,
		final JsonNode configNode,
		final AgentCredentialStore store
	) throws IOException {
		final JsonNode enabled = configNode.path("central").path("enabled");
		final boolean enabledWritten = !enabled.isMissingNode() && !enabled.isNull();
		if (enabledWritten && !central.isEnabled()) {
			// The only off switch: no file is read or touched
			return null;
		}
		final Path enrollmentFile = store.enrollmentFile();
		final Path bootstrapFile = store.bootstrapFile();
		final boolean hasEnrollment = Files.exists(enrollmentFile);
		final boolean hasBootstrap = Files.exists(bootstrapFile);
		// The store creates the directory and its lock: opened only when the install command left something there
		if (!hasEnrollment && !hasBootstrap && (enabledWritten || !Files.exists(store.stateFile()))) {
			return null;
		}
		final LocalIdentity identity = store.read();
		wipe(identity.secret());
		wipe(identity.recoverySecret());
		final boolean enrolled = identity.status() == Status.READY;
		final Bootstrap bootstrap = enrolled && hasBootstrap ? read(bootstrapFile) : null;
		if (enrolled && hasEnrollment) {
			final String issuer = bootstrap != null
				? bootstrap.issuerUrl()
				: central.getAuth() == null ? "an unknown issuer" : central.getAuth().getIssuerUrl();
			log.warn(
				"{} is ignored and deleted: the agent is already enrolled into {} as {}. To attach it to another " +
					"MetricsHub Central, follow the re-attach steps of the documentation, then run a new Install New Agent command.",
				enrollmentFile,
				issuer,
				identity.agentUid()
			);
			delete(enrollmentFile);
		}
		final boolean fromEnrollmentFile = !enrolled && hasEnrollment;
		if (!enabledWritten) {
			if (!fromEnrollmentFile && bootstrap == null) {
				if (enrolled) {
					log.warn(
						"The agent is enrolled as {} but {} is missing: MetricsHub Central stays off. Set central.url, or follow " +
							"the re-attach steps of the documentation.",
						identity.agentUid(),
						bootstrapFile
					);
				}
				return null;
			}
			central.setEnabled(true);
		}
		if (central.getAuth() == null) {
			if (fromEnrollmentFile) {
				central.setAuth(readEnrollment(enrollmentFile));
				log.info("Central settings read from {} (issuer {}).", enrollmentFile, central.getAuth().getIssuerUrl());
			} else if (bootstrap != null) {
				central.setAuth(CentralAuthConfig.builder().issuerUrl(bootstrap.issuerUrl()).build());
			}
		}
		final CentralAuthConfig auth = central.getAuth();
		if (
			bootstrap == null ||
				auth == null ||
				auth.getIssuerUrl() == null ||
				!bootstrap.issuerUrl().equals(normalizeIssuer(auth.getIssuerUrl()))
		) {
			// An identity of another issuer never uses this bootstrap
			return null;
		}
		// central.url wins for both channels; it says nothing of the metrics endpoint
		if (isBlank(central.getUrl())) {
			if (central.getOpamp() != null && isBlank(central.getOpamp().getEndpoint())) {
				central.getOpamp().setEndpoint(bootstrap.opampUrl());
			}
			if (central.getTunnel() != null && isBlank(central.getTunnel().getEndpoint())) {
				central.getTunnel().setEndpoint(bootstrap.tunnelUrl());
			}
		}
		return bootstrap;
	}

	/**
	 * Deletes a file, logging a failure: it is deleted again at the next start.
	 *
	 * @param file the file
	 * @return whether it was there and is deleted
	 */
	static boolean delete(final Path file) {
		try {
			return Files.deleteIfExists(file);
		} catch (IOException e) {
			log.warn("Cannot delete {}: {}. Deleted at the next start.", file, e.getClass().getSimpleName());
			return false;
		}
	}

	/**
	 * @param file the bootstrap file
	 * @return its bootstrap
	 * @throws IOException           when it cannot be read
	 * @throws IllegalStateException when it is not valid
	 */
	private static Bootstrap read(final Path file) throws IOException {
		try {
			return parse(JSON.readTree(file.toFile()));
		} catch (IllegalStateException | com.fasterxml.jackson.core.JacksonException e) {
			throw new CentralConfigurationException(
				AgentStatus.INVALID_CONFIGURATION,
				file + " is not valid: delete it, then follow the re-attach steps of the documentation."
			);
		}
	}

	/**
	 * Reads the enrollment file: a JSON object with exactly {@code issuer_url} and {@code enrollment_key}. A UTF-8 BOM is
	 * accepted. The messages name the file and the JSON key, never a value.
	 *
	 * @param file the enrollment file
	 * @return the {@code central.auth} it gives, the issuer normalized
	 * @throws CentralConfigurationException when it cannot be read or is refused
	 */
	private static CentralAuthConfig readEnrollment(final Path file) {
		final byte[] bytes;
		try {
			bytes = Files.readAllBytes(file);
		} catch (IOException e) {
			throw new CentralConfigurationException(
				AgentStatus.INVALID_CONFIGURATION,
				file + " cannot be read (" + e.getClass().getSimpleName() + ").",
				e
			);
		}
		final JsonNode node;
		try {
			// Jackson skips a UTF-8 BOM, which Windows PowerShell 5.1 writes with Set-Content -Encoding utf8
			node = JSON.readTree(bytes);
		} catch (IOException e) {
			// Never the parser's message, which may quote the key
			throw new CentralConfigurationException(AgentStatus.INVALID_CONFIGURATION, file + " is not valid JSON.");
		} finally {
			Arrays.fill(bytes, (byte) 0);
		}
		if (node == null || !node.isObject()) {
			throw new CentralConfigurationException(
				AgentStatus.INVALID_CONFIGURATION,
				file + " must hold a JSON object with issuer_url and enrollment_key."
			);
		}
		node.fieldNames().forEachRemaining(name -> {
			if (!Set.of(ISSUER_URL, ENROLLMENT_KEY).contains(name)) {
				throw new CentralConfigurationException(
					AgentStatus.INVALID_CONFIGURATION,
					file + ": unknown key " + name + "."
				);
			}
		});
		final String issuerUrl = enrollmentText(node, ISSUER_URL, file);
		final String key = enrollmentText(node, ENROLLMENT_KEY, file).trim();
		checkIssuer(issuerUrl, file + ": " + ISSUER_URL);
		if (!key.matches("[!-~]+")) {
			throw new CentralConfigurationException(
				AgentStatus.INVALID_CONFIGURATION,
				file + ": " + ENROLLMENT_KEY + " is not a valid key: it may only hold printable characters, without spaces."
			);
		}
		return CentralAuthConfig.builder().issuerUrl(normalizeIssuer(issuerUrl)).enrollmentKey(key).build();
	}

	private static String enrollmentText(final JsonNode node, final String field, final Path file) {
		final JsonNode value = node.get(field);
		if (value == null || !value.isTextual() || value.asText().isBlank()) {
			throw new CentralConfigurationException(
				AgentStatus.INVALID_CONFIGURATION,
				file + ": " + field + " is required, a non-blank string."
			);
		}
		return value.asText();
	}

	private static boolean isBlank(final String value) {
		return value == null || value.isBlank();
	}

	private static void wipe(final byte[] secret) {
		if (secret != null) {
			Arrays.fill(secret, (byte) 0);
		}
	}

	private static void wipe(final char[] secret) {
		if (secret != null) {
			Arrays.fill(secret, '\0');
		}
	}
}
