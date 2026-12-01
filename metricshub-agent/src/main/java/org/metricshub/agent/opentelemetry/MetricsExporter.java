package org.metricshub.agent.opentelemetry;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Agent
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

import com.fasterxml.jackson.databind.JsonNode;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.metrics.v1.ResourceMetrics;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import lombok.Builder;
import lombok.Getter;
import lombok.Singular;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.agent.config.CentralConfig;
import org.metricshub.agent.fleet.CentralTokenProvider;
import org.metricshub.agent.fleet.EnrollmentCoordinator;
import org.metricshub.agent.opentelemetry.client.GrpcClient;
import org.metricshub.agent.opentelemetry.client.HttpProtobufClient;
import org.metricshub.agent.opentelemetry.client.IOtelClient;
import org.metricshub.agent.opentelemetry.client.NoopClient;
import org.metricshub.engine.deserialization.TimeDeserializer;

/**
 * MetricsExporter is responsible for exporting metrics to their destinations: the {@code otel:} destination and, once
 * the agent is enrolled, its MetricsHub Central destination. Each destination is an {@link IOtelClient} that sends
 * through gRPC or HTTP/Protobuf with its own executor, so one never blocks another.
 */
@Slf4j
@Builder(setterPrefix = "with")
public class MetricsExporter {

	/**
	 * The keys {@code central.otel} accepts.
	 */
	private static final Set<String> CENTRAL_OTEL_KEYS = Set.of(
		OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL,
		OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT,
		OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_TIMEOUT
	);

	/**
	 * The key that authenticated the {@code otel:} destination with the Central token, removed.
	 */
	private static final String REMOVED_AUTH_KEY = "otel.exporter.otlp.metrics.auth";

	@Getter
	@Singular
	private List<IOtelClient> clients;

	@Getter
	private boolean appendResourceAttributes;

	/**
	 * Exports the metrics to every destination. A destination that fails never stops the others.
	 *
	 * @param resourceMetrics  A list of the ScopeMetrics collection from a Resource.
	 * @param logContextSetter The log context setter to use for asynchronous logging.
	 */
	public void export(final List<ResourceMetrics> resourceMetrics, final LogContextSetter logContextSetter) {
		final ExportMetricsServiceRequest request = ExportMetricsServiceRequest.newBuilder()
			.addAllResourceMetrics(resourceMetrics)
			.build();
		for (final IOtelClient client : clients) {
			try {
				client.send(request, logContextSetter);
			} catch (Exception e) {
				log.error("Failed to export metrics. Message: {}", e.getMessage());
				log.debug("Failed to export metrics", e);
			}
		}
	}

	/**
	 * Refuses an OpenTelemetry configuration the agent cannot run with, naming the key to fix: the removed
	 * {@value #REMOVED_AUTH_KEY} in {@code otel:}, and in {@code central.otel} any key other than the protocol
	 * ({@value OtelConfigConstants#HTTP_PROTOBUF} or {@value OtelConfigConstants#NOOP}), the endpoint ({@code https://},
	 * or {@code http://} on a loopback address) and the timeout. Called when the agent context is built.
	 *
	 * @param otel    the {@code otel:} configuration
	 * @param central the {@code central} configuration
	 * @throws IllegalStateException when the configuration is refused
	 */
	public static void checkConfiguration(final Map<String, String> otel, final CentralConfig central) {
		if (otel != null && otel.containsKey(REMOVED_AUTH_KEY)) {
			throw new IllegalStateException(
				"otel." +
					REMOVED_AUTH_KEY +
					" is no longer supported: once enrolled, the agent sends its metrics to MetricsHub Central itself. " +
					"Remove it, and set central.otel to change the Central destination."
			);
		}
		final Map<String, String> centralOtel = central == null ? null : central.getOtel();
		if (centralOtel == null) {
			return;
		}
		for (final String key : centralOtel.keySet()) {
			if (!CENTRAL_OTEL_KEYS.contains(key)) {
				throw new IllegalStateException(
					"central.otel." +
						key +
						" is not supported: central.otel accepts " +
						OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL +
						", " +
						OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT +
						" and " +
						OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_TIMEOUT +
						" only."
				);
			}
		}
		final String protocol = centralOtel.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL);
		if (
			protocol != null &&
				!OtelConfigConstants.HTTP_PROTOBUF.equalsIgnoreCase(protocol.trim()) &&
				!OtelConfigConstants.NOOP.equalsIgnoreCase(protocol.trim())
		) {
			throw new IllegalStateException(
				"central.otel." +
					OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL +
					" accepts http/protobuf or noop only."
			);
		}
		final String endpoint = centralOtel.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT);
		if (endpoint != null && !isAcceptable(endpoint)) {
			throw new IllegalStateException(
				"central.otel." +
					OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT +
					" must use https:// (http:// is accepted for a loopback address only)."
			);
		}
		final String timeout = centralOtel.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_TIMEOUT);
		if (timeout != null) {
			long seconds;
			try {
				seconds = TimeDeserializer.interpretValueOf(timeout);
			} catch (RuntimeException e) {
				seconds = 0;
			}
			// The client counts its timeout in whole seconds, and refuses zero
			if (seconds <= 0) {
				throw new IllegalStateException(
					"central.otel." +
						OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_TIMEOUT +
						" must be a duration of at least one second."
				);
			}
		}
	}

	/**
	 * @param endpoint an endpoint
	 * @return whether the token may travel to it: {@code https://}, or {@code http://} on a loopback address
	 */
	private static boolean isAcceptable(final String endpoint) {
		try {
			return CentralTokenProvider.isAcceptable(URI.create(endpoint.trim()));
		} catch (IllegalArgumentException e) {
			return false;
		}
	}

	/**
	 * Says whether the {@code otel:} block is a metrics destination when MetricsHub Central receives the metrics too:
	 * only when it sets a protocol or an endpoint. An absent, empty or comment-only {@code otel:}, or one holding only
	 * other keys such as {@value OtelConfigConstants#OTEL_EXPORTER_OTLP_METRICS_APPEND_RESOURCE_ATTRIBUTES}, is not.
	 *
	 * @param otelNode the {@code otel} node of the merged configuration, or {@code null}
	 * @return whether it sets a protocol or an endpoint
	 */
	public static boolean isDestination(final JsonNode otelNode) {
		return (otelNode != null &&
			otelNode.isObject() &&
			(isSet(otelNode.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL)) ||
				isSet(otelNode.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT))));
	}

	/**
	 * @param configuration the {@code otel:} configuration
	 * @return whether resource attributes are appended to each metric, an agent-wide setting of {@code otel:}
	 */
	public static boolean appendsResourceAttributes(final Map<String, String> configuration) {
		return Boolean.parseBoolean(
			configuration.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_APPEND_RESOURCE_ATTRIBUTES)
		);
	}

	private static boolean isSet(final JsonNode value) {
		return value != null && !value.isNull() && !value.asText().isBlank();
	}

	/**
	 * Builder for the MetricsExporter. It is encouraged to call <code>withConfiguration</code> to configure the
	 * exporter and then build the MetricsExporter.
	 */
	public static class MetricsExporterBuilder {

		/**
		 * Adds the destination of the provided {@code otel:} configuration and reads whether resource attributes are
		 * appended to each metric.
		 *
		 * @param configuration The configuration as key-value pairs.
		 * @return The builder itself.
		 */
		public MetricsExporterBuilder withConfiguration(final Map<String, String> configuration) {
			String protocol = configuration.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL);

			// If the protocol is not defined, fallback to gRPC
			if (protocol == null) {
				log.debug("The protocol is not defined. Fallback to gRPC protocol");
				protocol = OtelConfigConstants.GRPC;
			}

			final String endpoint = configuration.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT);
			final String headers = configuration.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_HEADERS);
			final String certificate = configuration.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_CERTIFICATE);
			final long timeout = parseTimeout(configuration.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_TIMEOUT));
			final int poolSize = parsePoolSize(configuration.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_POOL_SIZE));

			switch (protocol.toLowerCase().trim()) {
				case OtelConfigConstants.GRPC:
					newGrpcClient(endpoint, headers, certificate, timeout, poolSize);
					break;
				case OtelConfigConstants.HTTP_PROTOBUF:
					newHttpProtobufClient(endpoint, headers, certificate, timeout, poolSize);
					break;
				case OtelConfigConstants.NOOP:
					log.info("The otel: metrics destination is turned off: its protocol is noop.");
					newNoopClient();
					break;
				default:
					log.debug("Creating no-op client. Protocol: {}", protocol);
					newNoopClient();
					break;
			}

			appendResourceAttributes = appendsResourceAttributes(configuration);
			return this;
		}

		/**
		 * Adds the agent's MetricsHub Central destination when it is active
		 * ({@link EnrollmentCoordinator#exportsMetrics(CentralConfig)}): HTTP/Protobuf to the {@code central.otel}
		 * endpoint, else to the metrics URL Central answered at the enrollment, with the agent's current token at each
		 * send. Its certificate is {@code central.certificateFile}, else the system trust store. Without a metrics URL
		 * yet (the agent is not enrolled), no destination is added: the context built after the enrollment adds it.
		 *
		 * @param central    The agent's effective {@code central} configuration, checked by
		 *                   {@link MetricsExporter#checkConfiguration(Map, CentralConfig)}.
		 * @param metricsUrl The metrics URL of {@code security/bootstrap.json}, or {@code null}.
		 * @param poolSize   The pool size of the client.
		 * @return The builder itself.
		 */
		public MetricsExporterBuilder withCentral(
			final CentralConfig central,
			final String metricsUrl,
			final int poolSize
		) {
			if (!EnrollmentCoordinator.isConfigured(central)) {
				return this;
			}
			if (!EnrollmentCoordinator.exportsMetrics(central)) {
				log.info("The MetricsHub Central metrics destination is turned off: central.otel sets the protocol noop.");
				return this;
			}
			final Map<String, String> overrides = central.getOtel() == null ? Map.of() : central.getOtel();
			final String override = overrides.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT);
			final String endpoint = override != null ? override.trim() : metricsUrl;
			if (endpoint == null) {
				log.debug("No MetricsHub Central metrics destination yet: the agent has no metrics URL before it is enrolled.");
				return this;
			}
			final EnrollmentCoordinator coordinator = EnrollmentCoordinator.global();
			// Not built in a try: an endpoint it cannot use refuses the startup instead of a no-op client
			final HttpProtobufClient centralClient = HttpProtobufClient.builder()
				.withEndpoint(endpoint)
				.withHeaders(new HashMap<>())
				.withCertificate(central.getCertificateFile())
				.withTimeout(parseTimeout(overrides.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_TIMEOUT)))
				.withPoolSize(poolSize)
				.withCredentialHeaders(centralCredential(coordinator, central, Map.of()))
				.withInvalidateCredential(coordinator::invalidateToken)
				.build();
			// The token never travels in cleartext, except to this host
			if (!CentralTokenProvider.isAcceptable(centralClient.getUri())) {
				centralClient.shutdown();
				throw new IllegalStateException(
					"The MetricsHub Central metrics endpoint must use https:// (http:// is accepted for a loopback address only)."
				);
			}
			return withClient(centralClient);
		}

		/**
		 * Parses the timeout from the configuration. If the timeout is not defined or cannot be parsed, it falls back to
		 * the default timeout value {@value OtelConfigConstants#DEFAULT_OTLP_TIMEOUT} seconds.
		 *
		 * @param timeout The timeout as a string.
		 * @return The timeout in seconds.
		 */
		private long parseTimeout(final String timeout) {
			if (timeout != null) {
				try {
					return TimeDeserializer.interpretValueOf(timeout);
				} catch (Exception e) {
					log.error(
						"Failed to parse timeout. Error Message: {}. Fall back to default. Value {}",
						e.getMessage(),
						OtelConfigConstants.DEFAULT_OTLP_TIMEOUT
					);
					log.debug("Failed to parse timeout. Exception:", e);
				}
			}

			return Integer.parseInt(OtelConfigConstants.DEFAULT_OTLP_TIMEOUT);
		}

		/**
		 * Parses the pool size from the configuration. If the pool size is not defined or cannot be parsed, it falls back
		 * to the default pool size value {@value OtelConfigConstants#DEFAULT_OTLP_POOL_SIZE}.
		 * @param poolSize The pool size as a string.
		 * @return The pool size that represents the number of threads in parallel.
		 */
		private int parsePoolSize(final String poolSize) {
			if (poolSize != null) {
				try {
					return Integer.parseInt(poolSize);
				} catch (Exception e) {
					log.error(
						"Failed to parse pool size. Error Message: {}. Fall back to default. Value {}",
						e.getMessage(),
						OtelConfigConstants.DEFAULT_OTLP_POOL_SIZE
					);
					log.debug("Failed to parse pool size. Exception:", e);
				}
			}

			return Integer.parseInt(OtelConfigConstants.DEFAULT_OTLP_POOL_SIZE);
		}

		/**
		 * The headers of each send: the current token, never a copy, once the coordinator has applied this
		 * configuration's {@code central} settings. Until a reload is reconciled, the token is the former issuer's and
		 * nothing is sent with it.
		 *
		 * @param coordinator   the process's enrollment coordinator
		 * @param central       the {@code central} configuration the exporter was built with
		 * @param staticHeaders the static headers
		 * @return the headers supplier, which throws when no token of this configuration is available
		 */
		static Supplier<Map<String, String>> centralCredential(
			final EnrollmentCoordinator coordinator,
			final CentralConfig central,
			final Map<String, String> staticHeaders
		) {
			return () -> {
				// Read first: a reconciliation after the check moves it, and headers() then refuses
				final long generation = coordinator.tokenGeneration();
				if (!coordinator.isReadyFor(central)) {
					throw new UncheckedIOException(
						new IOException("The MetricsHub Central settings of this configuration are not applied yet.")
					);
				}
				return coordinator.headers(staticHeaders, generation);
			};
		}

		/**
		 * Creates a new NoopClient.
		 */
		void newNoopClient() {
			withClient(new NoopClient());
		}

		/**
		 * Creates a new HTTP client. If the client cannot be created, it falls back to a NoopClient.
		 *
		 * @param endpoint    The endpoint to connect to.
		 *                    If the endpoint is not defined, it falls back to the default: {@value OtelConfigConstants#DEFAULT_OTLP_HTTP_ENDPOINT}
		 * @param headers     The headers to send.
		 * @param certificate The certificate use by the client.
		 * @param timeout     The timeout in seconds.
		 * @param poolSize    The pool size of the client.
		 */
		void newHttpProtobufClient(
			String endpoint,
			final String headers,
			final String certificate,
			final long timeout,
			final int poolSize
		) {
			if (endpoint == null) {
				log.debug(
					"The endpoint is not defined. Fallback to default HTTP endpoint {}",
					OtelConfigConstants.DEFAULT_OTLP_HTTP_ENDPOINT
				);
				endpoint = OtelConfigConstants.DEFAULT_OTLP_HTTP_ENDPOINT;
			}

			try {
				withClient(
					HttpProtobufClient.builder()
						.withEndpoint(endpoint)
						.withHeaders(parseHeaders(headers))
						.withCertificate(certificate)
						.withTimeout(timeout)
						.withPoolSize(poolSize)
						.build()
				);
			} catch (Exception e) {
				log.error("Failed to create HTTP client. Error Message: {}. Fall back to no-op client", e.getMessage());
				log.debug("Failed to create HTTP client. Exception:", e);
				newNoopClient();
			}
		}

		/**
		 * Creates a new gRPC client. If the client cannot be created, it falls back to a NoopClient.
		 *
		 * @param endpoint    The endpoint to connect to.
		 *                    If the endpoint is not defined, it falls back to the default: {@value OtelConfigConstants#DEFAULT_OTLP_GRPC_ENDPOINT}
		 * @param headers     The headers to send.
		 * @param certificate The certificate use by the client.
		 * @param timeout     The timeout in seconds.
		 * @param poolSize    The pool size of the client.
		 */
		void newGrpcClient(
			String endpoint,
			final String headers,
			final String certificate,
			final long timeout,
			final int poolSize
		) {
			if (endpoint == null) {
				log.debug(
					"The endpoint is not defined. Fallback to default gRPC endpoint {}",
					OtelConfigConstants.DEFAULT_OTLP_GRPC_ENDPOINT
				);
				endpoint = OtelConfigConstants.DEFAULT_OTLP_GRPC_ENDPOINT;
			}

			try {
				withClient(
					GrpcClient.builder()
						.withEndpoint(endpoint)
						.withHeaders(parseHeaders(headers))
						.withCertificate(certificate)
						.withTimeout(timeout)
						.withPoolSize(poolSize)
						.build()
				);
			} catch (Exception e) {
				log.error("Failed to create gRPC client. Error Message: {}. Fall back to no-op client", e.getMessage());
				log.debug("Failed to create gRPC client. Exception:", e);
				newNoopClient();
			}
		}

		/**
		 * Parses the headers from the configuration.
		 *
		 * @param headers The headers as a string.
		 * @return The headers as key-value pairs.
		 */
		private Map<String, String> parseHeaders(String headers) {
			if (headers == null || headers.trim().isEmpty()) {
				return new HashMap<>();
			}

			final Map<String, String> headerMap = new HashMap<>();

			String[] pairs = headers.split("\\s*,\\s*");
			for (String pair : pairs) {
				// Trim any extraneous whitespace
				pair = pair.trim();
				if (pair.isEmpty()) {
					// skip empty
					continue;
				}

				// Split on the first '='
				int idx = pair.indexOf('=');
				if (idx == -1) {
					continue;
				}

				final String key = pair.substring(0, idx).trim();
				final String value = pair.substring(idx + 1).trim();

				if (!key.isEmpty()) {
					headerMap.put(key, value);
				}
			}

			return headerMap;
		}
	}

	/**
	 * Shuts every destination down. One that fails never stops the others.
	 */
	public void shutdown() {
		for (final IOtelClient client : clients) {
			try {
				client.shutdown();
			} catch (Exception e) {
				log.error("Failed to shut a metrics destination down. Message: {}", e.getMessage());
				log.debug("Failed to shut a metrics destination down", e);
			}
		}
	}
}
