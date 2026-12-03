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

import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.metrics.v1.NumberDataPoint;
import io.opentelemetry.proto.metrics.v1.ResourceMetrics;
import io.opentelemetry.proto.metrics.v1.ScopeMetrics;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;
import lombok.Builder;
import lombok.Getter;
import lombok.Singular;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.config.CentralConfig;
import org.metricshub.agent.config.CentralMetricsConfig;
import org.metricshub.agent.fleet.CentralTokenProvider;
import org.metricshub.agent.fleet.EnrollmentCoordinator;
import org.metricshub.agent.fleet.FleetHeaders;
import org.metricshub.agent.opentelemetry.client.AbstractOtelClient;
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

	/** The header the HTTP client sets itself, in lower case: refused for an {@code otel/<id>} block, sent twice. */
	private static final Set<String> HTTP_REFUSED_HEADERS = Set.of("content-type");

	/**
	 * The headers gRPC drops before sending (grpc-core ClientCallImpl.prepareHeaders, grpc-netty
	 * Utils.convertClientHeaders), in lower case: refused for an {@code otel/<id>} block. Content-Length, a header of
	 * the transport, is refused for every protocol when the block is read.
	 */
	private static final Set<String> GRPC_REFUSED_HEADERS = Set.of(
		"accept-encoding",
		"content-encoding",
		"content-type",
		"grpc-accept-encoding",
		"grpc-encoding",
		"te",
		"user-agent"
	);

	@Getter
	@Singular
	private List<IOtelClient> clients;

	/**
	 * The destinations sent the metrics with the resource attributes appended to each data point as recorded
	 * ({@value OtelConfigConstants#OTEL_EXPORTER_OTLP_METRICS_APPEND_RESOURCE_ATTRIBUTES}); never the Central one.
	 */
	@Getter
	@Singular
	private List<IOtelClient> appendingClients;

	/**
	 * Exports the metrics to every destination. A destination that fails never stops the others.
	 *
	 * @param resourceMetrics  The metrics for the {@link #clients}.
	 * @param appendedMetrics  The metrics for the {@link #appendingClients}: the resource attributes appended to the
	 *                         data points as recorded, before any enrichment.
	 * @param logContextSetter The log context setter to use for asynchronous logging.
	 */
	public void export(
		final List<ResourceMetrics> resourceMetrics,
		final List<ResourceMetrics> appendedMetrics,
		final LogContextSetter logContextSetter
	) {
		send(clients, resourceMetrics, logContextSetter);
		send(appendingClients, appendedMetrics, logContextSetter);
	}

	private static void send(
		final List<IOtelClient> destinations,
		final List<ResourceMetrics> resourceMetrics,
		final LogContextSetter logContextSetter
	) {
		final ExportMetricsServiceRequest request = ExportMetricsServiceRequest.newBuilder()
			.addAllResourceMetrics(resourceMetrics)
			.build();
		for (final IOtelClient client : destinations) {
			try {
				client.send(request, logContextSetter);
			} catch (Exception e) {
				log.error("Failed to export metrics. Message: {}", e.getMessage());
				log.debug("Failed to export metrics", e);
			}
		}
	}

	/**
	 * Refuses a {@code central.metrics} the agent cannot run with, naming the key to fix. Called when the agent context
	 * is built.
	 *
	 * @param central the {@code central} configuration
	 * @throws IllegalStateException when the configuration is refused
	 */
	public static void checkConfiguration(final CentralConfig central) {
		final CentralMetricsConfig metrics = central == null ? null : central.getMetrics();
		if (metrics == null) {
			return;
		}
		if (metrics.getEndpoint() != null && !metrics.getEndpoint().isBlank() && !isAcceptable(metrics.getEndpoint())) {
			throw new IllegalStateException(
				"central.metrics.endpoint must use https:// (http:// is accepted for a loopback address only)."
			);
		}
		// The client counts its timeout in whole seconds, and refuses zero
		if (metrics.getTimeout() < 1) {
			throw new IllegalStateException("central.metrics.timeout must be a duration of at least one second.");
		}
		if (metrics.getPoolSize() != null && metrics.getPoolSize() < 1) {
			throw new IllegalStateException("central.metrics.poolSize must be at least 1.");
		}
		if (
			metrics.getHeaders() != null && metrics.getHeaders().keySet().stream().anyMatch("Authorization"::equalsIgnoreCase)
		) {
			throw new IllegalStateException(
				"central.metrics.headers cannot hold an Authorization header: the agent sends its own token."
			);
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
	 * @param otel the keys of {@code otel:}, or {@code null} when it is not written
	 * @return whether it sets a protocol or an endpoint
	 */
	public static boolean isDestination(final Map<String, String> otel) {
		return (otel != null &&
			(isSet(otel.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL)) ||
				isSet(otel.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT))));
	}

	/**
	 * Appends the attributes of the resource to each of its data points, a data point's own winning:
	 * {@value OtelConfigConstants#OTEL_EXPORTER_OTLP_METRICS_APPEND_RESOURCE_ATTRIBUTES} of {@code otel:}. Applied to
	 * the metrics as recorded, before any enrichment. The Central destination never gets it: VictoriaMetrics promotes
	 * the resource attributes to labels itself.
	 *
	 * @param recorded the metrics of one resource, as recorded
	 * @return a copy where each data point also carries the attributes of its resource
	 */
	static ResourceMetrics appendResourceAttributes(final ResourceMetrics recorded) {
		final ResourceMetrics.Builder resourceMetrics = recorded.toBuilder();
		final List<KeyValue> resourceAttributes = resourceMetrics.getResource().getAttributesList();
		for (final ScopeMetrics.Builder scopeMetrics : resourceMetrics.getScopeMetricsBuilderList()) {
			for (final Metric.Builder metric : scopeMetrics.getMetricsBuilderList()) {
				// The agent records gauges and sums only
				if (metric.hasGauge()) {
					metric.getGaugeBuilder().getDataPointsBuilderList().forEach(point -> append(point, resourceAttributes));
				} else if (metric.hasSum()) {
					metric.getSumBuilder().getDataPointsBuilderList().forEach(point -> append(point, resourceAttributes));
				}
			}
		}
		return resourceMetrics.build();
	}

	private static void append(final NumberDataPoint.Builder point, final List<KeyValue> resourceAttributes) {
		final Map<String, KeyValue> attributes = new LinkedHashMap<>();
		resourceAttributes.forEach(attribute -> attributes.put(attribute.getKey(), attribute));
		point.getAttributesList().forEach(attribute -> attributes.put(attribute.getKey(), attribute));
		point.clearAttributes().addAllAttributes(attributes.values());
	}

	private static boolean isSet(final String value) {
		return value != null && !value.isBlank();
	}

	/**
	 * Builder for the MetricsExporter: add the destinations with <code>withCentral</code> (MetricsHub Central) and
	 * <code>withConfiguration</code> ({@code otel:}), then build.
	 */
	public static class MetricsExporterBuilder {

		/**
		 * Adds the destination of the provided {@code otel:} configuration, which appends the resource attributes to each
		 * data point with {@value OtelConfigConstants#OTEL_EXPORTER_OTLP_METRICS_APPEND_RESOURCE_ATTRIBUTES}.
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
				default:
					log.debug("Creating no-op client. Protocol: {}", protocol);
					newNoopClient();
					break;
			}

			if (
				Boolean.parseBoolean(
					configuration.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_APPEND_RESOURCE_ATTRIBUTES)
				)
			) {
				// The client just added: only this destination gets the attributes
				withAppendingClient(clients.remove(clients.size() - 1));
			}
			return this;
		}

		/**
		 * Adds the customer's destinations, in their order: {@code otel:} under {@value AgentConfig#OTEL}, added by
		 * {@link #withConfiguration(Map)} as before, and the named destinations, the {@code otel/<id>:} blocks. Each block
		 * holds only its own settings, checked by {@link AgentConfig}: never the Central configuration nor its token.
		 * Unlike {@code otel:}, a block never falls back: without an endpoint (unless its protocol is
		 * {@value OtelConfigConstants#NOOP}), or with a client that cannot be built, it refuses the startup, and the
		 * destinations already added are shut down first. No {@code security/otel.crt} by default: a certificate replaces
		 * the system trust store, so only an explicit one is used.
		 *
		 * @param destinations {@code otel:}, as {@link #withConfiguration(Map)} takes it, and the {@code otel/<id>}
		 *                     blocks, by key, each as key-value pairs.
		 * @param jobPoolSize  The agent's {@code jobPoolSize}, the pool size of a block that does not set one.
		 * @return The builder itself.
		 * @throws IllegalStateException naming the block and the key when a destination cannot be built
		 */
		public MetricsExporterBuilder withDestinations(
			final Map<String, Map<String, String>> destinations,
			final int jobPoolSize
		) {
			try {
				destinations.forEach((name, settings) -> {
					if (AgentConfig.OTEL.equals(name)) {
						withConfiguration(settings);
					} else {
						withDestination(name, settings, jobPoolSize);
					}
				});
			} catch (RuntimeException e) {
				// The context is never returned, so never closed: its clients' threads would be left behind
				build().shutdown();
				throw e;
			}
			return this;
		}

		private void withDestination(final String name, final Map<String, String> settings, final int jobPoolSize) {
			final String protocol = settings.getOrDefault(
				OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL,
				OtelConfigConstants.GRPC
			);
			if (OtelConfigConstants.NOOP.equals(protocol)) {
				log.info("The metrics destination {} is turned off: its protocol is noop.", name);
				return;
			}
			final String endpoint = settings.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT);
			if (endpoint == null || endpoint.isBlank()) {
				throw new IllegalStateException(
					"%s: %s is required unless the protocol is noop.".formatted(
						name,
						OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT
					)
				);
			}
			final Map<String, String> headers = parseHeaders(
				settings.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_HEADERS)
			);
			final String certificate = settings.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_CERTIFICATE);
			final long timeout = parseTimeout(settings.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_TIMEOUT));
			final String poolSize = settings.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_POOL_SIZE);
			final int threads = poolSize == null ? jobPoolSize : Integer.parseInt(poolSize);
			// The clients read the certificate only for TLS: without a scheme, the endpoint gets https://
			if (certificate != null && !certificate.isBlank() && !endpoint.toLowerCase(Locale.ROOT).startsWith("http://")) {
				checkCertificate(name, certificate);
			}
			final AbstractOtelClient client;
			try {
				if (!OtelConfigConstants.HTTP_PROTOBUF.equals(protocol)) {
					final URL url = AbstractOtelClient.toUrl(endpoint);
					// gRPC targets a host and a port: the channel would drop the rest, a credential in it included. User
					// information, a fragment and a percent-encoded host are refused for every protocol when the block is read
					if (url.getQuery() != null || !(url.getPath().isEmpty() || "/".equals(url.getPath()))) {
						throw new IllegalArgumentException("a gRPC endpoint is a host and a port, without a path or a query");
					}
				}
				final Set<String> refused = OtelConfigConstants.HTTP_PROTOBUF.equals(protocol)
					? HTTP_REFUSED_HEADERS
					: GRPC_REFUSED_HEADERS;
				headers.keySet()
					.stream()
					.filter(header -> refused.contains(header.toLowerCase(Locale.ROOT)))
					.findFirst()
					.ifPresent(header -> {
						throw new IllegalArgumentException(
							"the %s client never sends the header %s as configured".formatted(protocol, header)
						);
					});
				client = OtelConfigConstants.HTTP_PROTOBUF.equals(protocol)
					? HttpProtobufClient.builder()
						.withName(name)
						.withEndpoint(endpoint)
						.withHeaders(headers)
						.withCertificate(certificate)
						.withTimeout(timeout)
						.withPoolSize(threads)
						.build()
					: GrpcClient.builder()
						.withName(name)
						.withEndpoint(endpoint)
						.withHeaders(headers)
						.withCertificate(certificate)
						.withTimeout(timeout)
						.withPoolSize(threads)
						.build();
			} catch (Exception e) {
				throw new IllegalStateException(
					"%s: the metrics destination cannot be built: %s".formatted(name, e.getMessage()),
					e
				);
			}
			// Never the headers, nor the endpoint's user information and query: they may hold the customer's credential
			log.info("Metrics destination {}: {}.", client.destination(), protocol);
			if (
				Boolean.parseBoolean(settings.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_APPEND_RESOURCE_ATTRIBUTES))
			) {
				withAppendingClient(client);
			} else {
				withClient(client);
			}
		}

		/**
		 * Reads the certificate of an {@code otel/<id>} block before its client does: a client's error quotes the path,
		 * which may come from an environment variable, and the startup error is shown by the restart status.
		 *
		 * @param name        the {@code otel/<id>} key
		 * @param certificate the path of the certificate file
		 * @throws IllegalStateException naming the block and the key, never the path, when it holds no X.509 certificate
		 */
		private static void checkCertificate(final String name, final String certificate) {
			try (InputStream input = Files.newInputStream(Path.of(certificate))) {
				if (CertificateFactory.getInstance("X.509").generateCertificates(input).isEmpty()) {
					throw new CertificateException("No certificate");
				}
			} catch (Exception e) {
				// Never the cause either: it quotes the path
				throw new IllegalStateException(
					"%s: %s cannot be read as PEM certificates.".formatted(
						name,
						OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_CERTIFICATE
					)
				);
			}
		}

		/**
		 * Adds the agent's MetricsHub Central destination when it is active
		 * ({@link EnrollmentCoordinator#exportsMetrics(CentralConfig)}): HTTP/Protobuf to the
		 * {@code central.metrics.endpoint}, else to the metrics URL Central answered at the enrollment, with the agent's
		 * current token at each send and never the resource attributes appended. Its certificate is
		 * {@code central.metrics.certificateFile}, else {@code central.certificateFile}, else the system trust store.
		 * Without a metrics URL yet (the agent is not enrolled), no destination is added: the context built after the
		 * enrollment adds it.
		 *
		 * @param central     The agent's effective {@code central} configuration, checked by
		 *                    {@link MetricsExporter#checkConfiguration(CentralConfig)}.
		 * @param metricsUrl  The metrics URL of {@code security/bootstrap.json}, or {@code null}.
		 * @param jobPoolSize The agent's {@code jobPoolSize}, the pool size unless {@code central.metrics.poolSize} is set.
		 * @return The builder itself.
		 */
		public MetricsExporterBuilder withCentral(
			final CentralConfig central,
			final String metricsUrl,
			final int jobPoolSize
		) {
			if (!EnrollmentCoordinator.isConfigured(central)) {
				return this;
			}
			if (!EnrollmentCoordinator.exportsMetrics(central)) {
				log.info("The MetricsHub Central metrics destination is turned off: central.metrics.enabled is false.");
				return this;
			}
			final CentralMetricsConfig metrics = central.metrics();
			final String endpoint = metrics.getEndpoint() != null ? metrics.getEndpoint() : metricsUrl;
			if (endpoint == null) {
				log.debug("No MetricsHub Central metrics destination yet: the agent has no metrics URL before it is enrolled.");
				return this;
			}
			final EnrollmentCoordinator coordinator = EnrollmentCoordinator.global();
			// Not built in a try: an endpoint it cannot use refuses the startup instead of a no-op client
			final Map<String, String> headers = FleetHeaders.decrypt(metrics.getHeaders(), "MetricsHub Central metrics");
			final HttpProtobufClient centralClient = HttpProtobufClient.builder()
				.withName("central.metrics")
				.withEndpoint(endpoint)
				.withHeaders(headers)
				.withCertificate(metrics.getCertificateFile())
				.withTimeout(metrics.getTimeout())
				.withPoolSize(metrics.getPoolSize() == null ? jobPoolSize : metrics.getPoolSize())
				.withCredentialHeaders(centralCredential(coordinator, central, headers))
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
						.withName(AgentConfig.OTEL)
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
						.withName(AgentConfig.OTEL)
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
		for (final IOtelClient client : Stream.concat(clients.stream(), appendingClients.stream()).toList()) {
			try {
				client.shutdown();
			} catch (Exception e) {
				log.error("Failed to shut a metrics destination down. Message: {}", e.getMessage());
				log.debug("Failed to shut a metrics destination down", e);
			}
		}
	}
}
