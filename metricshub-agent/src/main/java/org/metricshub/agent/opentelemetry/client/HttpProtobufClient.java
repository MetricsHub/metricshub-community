package org.metricshub.agent.opentelemetry.client;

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
import java.io.FileInputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import lombok.Builder;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.agent.opentelemetry.LogContextSetter;

/**
 * OpenTelemetry client for sending metrics to an HTTP endpoint using Protobuf.
 * This client uses the Java HttpClient introduced since Java 11 to send metrics to the OpenTelemetry receiver.
 */
@Slf4j
public class HttpProtobufClient extends AbstractOtelClient {

	private static final String AUTHORIZATION = "Authorization";

	private HttpClient client;

	/** The headers of each send, the current token included, instead of the static ones; {@code null} without. */
	private final Supplier<Map<String, String>> credentialHeaders;

	/** Drops the token a {@code 401} refused, given the {@code Authorization} it was sent with. */
	private final Consumer<String> invalidateCredential;

	/** The {@code Authorization} refused again right after a renewal: a later {@code 401} with it renews nothing. */
	private volatile String refusedAfterRenewal;

	/** The size of the thread pool: how many batches may wait for a token at once. */
	private final int poolSize;

	/** The batches handed to the pool and not posted yet, their token being asked. */
	private final AtomicInteger waitingForToken = new AtomicInteger();

	/** Whether a {@code 401} is being answered by a renewal and a second post of its batch. */
	private final AtomicBoolean renewing = new AtomicBoolean();

	/**
	 * Constructor for an HTTP client using Protobuf.
	 *
	 * @param name                 The destination's name in the logs.
	 * @param endpoint            The URL of the OpenTelemetry receiver.
	 * @param headers              The headers to be sent on OpenTelemetry requests.
	 * @param certificate          The path to the file containing trusted certificates to use when verifying a server's TLS credentials.
	 * @param timeout              The timeout for the OpenTelemetry requests.
	 * @param poolSize             The size of the thread pool used by the client.
	 * @param credentialHeaders    The headers of each send, the current token included, read at each send instead of
	 *                             {@code headers}; throws when no token is available. {@code null} for the static headers.
	 * @param invalidateCredential Drops the token a {@code 401} refused, given the {@code Authorization} it was sent
	 *                             with. Required with {@code credentialHeaders}.
	 */
	@Builder(setterPrefix = "with")
	public HttpProtobufClient(
		final String name,
		final String endpoint,
		final Map<String, String> headers,
		final String certificate,
		final long timeout,
		final int poolSize,
		final Supplier<Map<String, String>> credentialHeaders,
		final Consumer<String> invalidateCredential
	) {
		super(name, endpoint, headers, certificate, timeout, poolSize);
		this.poolSize = poolSize;
		this.credentialHeaders = credentialHeaders;
		this.invalidateCredential = invalidateCredential;
		resolveEndpoint();
		// A header the HTTP client refuses (Host, Content-Length, ...) would fail each send: refused now instead
		final HttpRequest.Builder probe = HttpRequest.newBuilder(uri);
		headers.forEach((key, value) -> {
			try {
				probe.header(key, value);
			} catch (IllegalArgumentException e) {
				// Never the value, nor the cause that may quote it: it may hold a credential
				throw new IllegalStateException("The HTTP client cannot send the header %s.".formatted(key));
			}
		});
		this.client = createHttpClient();
	}

	/**
	 * Sends an ExportMetricsServiceRequest to the OpenTelemetry receiver.
	 * The request is serialized into a Protobuf byte array and sent as the request body.
	 * The response is logged to the console in case of an error.
	 * @param request          The {@link ExportMetricsServiceRequest} instance to send.
	 * @param logContextSetter The {@link LogContextSetter} to use for asynchronous logging.
	 */
	@Override
	public void send(final ExportMetricsServiceRequest request, final LogContextSetter logContextSetter) {
		// Serialize Protobuf request
		final byte[] requestBody = request.toByteArray();
		if (credentialHeaders == null) {
			post(requestBody, logContextSetter, true);
			return;
		}
		// No queue: while Central is slow to give a token, the batches beyond one per thread are dropped, never piled up
		// and flushed late
		if (waitingForToken.incrementAndGet() > poolSize) {
			waitingForToken.decrementAndGet();
			log.warn("Metrics not sent: the batches before it still wait for a token from MetricsHub Central.");
			return;
		}
		// The token may have to be asked from Central first: never on the collection's thread
		try {
			executorService.execute(() -> {
				try {
					post(requestBody, logContextSetter, true);
				} catch (RuntimeException e) {
					logContextSetter.setContext();
					log.error("Failed to send metrics to {}: {}", destination(), e.getMessage());
				} finally {
					waitingForToken.decrementAndGet();
				}
			});
		} catch (RejectedExecutionException e) {
			waitingForToken.decrementAndGet();
			log.debug("Metrics not sent: the exporter is shut down.");
		}
	}

	/**
	 * Posts a serialized batch. With a credential, a {@code 401} drops the token it was sent with and posts the batch
	 * once more with a new one, never more, one batch at a time: a {@code 401} received while that renewal runs drops
	 * its batch and leaves the token alone.
	 *
	 * @param requestBody      the serialized batch
	 * @param logContextSetter the log context setter
	 * @param mayRenew         whether a {@code 401} may renew the token and post again; {@code false} for the batch
	 *                         posted again after a renewal, which ends the renewal
	 */
	private void post(final byte[] requestBody, final LogContextSetter logContextSetter, final boolean mayRenew) {
		final Map<String, String> sentHeaders;
		if (credentialHeaders == null) {
			sentHeaders = headers;
		} else {
			try {
				// Read at each send: a renewed token is used by the next batch
				sentHeaders = credentialHeaders.get();
			} catch (RuntimeException e) {
				endRenewal(mayRenew);
				// Never the token: the token provider's messages name the failure only
				logContextSetter.setContext();
				log.warn("Metrics not sent: no token from MetricsHub Central: {}", e.getMessage());
				return;
			}
		}
		try {
			final HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
				.uri(url.toURI())
				.timeout(Duration.ofSeconds(timeout))
				.header("Content-Type", "application/x-protobuf");

			// Inject headers
			sentHeaders.forEach(requestBuilder::header);

			// Build the request with the Protobuf payload
			final HttpRequest httpRequest = requestBuilder.POST(HttpRequest.BodyPublishers.ofByteArray(requestBody)).build();

			// Send request and handle response
			final long startTime = System.currentTimeMillis();

			final Consumer<HttpResponse<String>> handler = response -> {
				try {
					handle(response, sentHeaders, requestBody, logContextSetter, mayRenew, startTime);
				} finally {
					endRenewal(mayRenew);
				}
			};
			final CompletableFuture<HttpResponse<String>> sent = client.sendAsync(
				httpRequest,
				HttpResponse.BodyHandlers.ofString()
			);
			// With a credential, a 401 may wait for a new token: on the exporter's pool, never on the HTTP client's thread
			(credentialHeaders == null ? sent.thenAccept(handler) : sent.thenAcceptAsync(handler, executorService))
				.exceptionally(e -> {
					endRenewal(mayRenew);
					// Set the log context
					logContextSetter.setContext();

					log.error("Failed to send metrics to {}: {}", destination(), e.getMessage());
					log.debug("Failed to send metrics:", e);
					return null;
				});
		} catch (Exception e) {
			endRenewal(mayRenew);
			throw new IllegalStateException("Failed to send metrics: " + e.getMessage(), e);
		}
	}

	/**
	 * Handles the answer to a batch.
	 *
	 * @param response         the answer
	 * @param sentHeaders      the headers the batch was sent with
	 * @param requestBody      the serialized batch
	 * @param logContextSetter the log context setter
	 * @param mayRenew         whether a {@code 401} may renew the token and post again
	 * @param startTime        when the batch was sent
	 */
	private void handle(
		final HttpResponse<String> response,
		final Map<String, String> sentHeaders,
		final byte[] requestBody,
		final LogContextSetter logContextSetter,
		final boolean mayRenew,
		final long startTime
	) {
		// Set the log context
		logContextSetter.setContext();

		// Any 2xx: VictoriaMetrics answers 200 or 204
		if (response.statusCode() / 100 == 2) {
			log.debug("Metrics sent successfully. Duration: {} ms", System.currentTimeMillis() - startTime);
		} else if (response.statusCode() == 401 && credentialHeaders != null) {
			final String authorization = sentHeaders.get(AUTHORIZATION);
			if (mayRenew && !authorization.equals(refusedAfterRenewal)) {
				// One renewal at a time: another batch's 401 would drop the token being renewed, or the renewed one
				if (!renewing.compareAndSet(false, true)) {
					log.error(
						"Failed to send metrics to {}. HTTP Response Code: 401, while the token is being renewed.",
						destination()
					);
					return;
				}
				log.debug("Metrics refused with 401: the token is renewed and the batch sent once more.");
				// The very token refused: a newer one, renewed meanwhile, is kept
				invalidateCredential.accept(authorization);
				// Counted with the batches waiting for a token: the new ones are dropped while it waits, never queued
				waitingForToken.incrementAndGet();
				try {
					post(requestBody, logContextSetter, false);
				} finally {
					waitingForToken.decrementAndGet();
				}
				return;
			}
			// A renewed token refused too: renewing cannot fix it, so the token shared with the Central channels is no
			// longer dropped at each batch, until the agent renews it on its own
			refusedAfterRenewal = authorization;
			// Never the body: a proxy may echo the request's headers, the token included
			log.error("Failed to send metrics to {}. HTTP Response Code: 401, after a token renewal.", destination());
		} else if (credentialHeaders != null || (headers != null && !headers.isEmpty()) || url.getQuery() != null) {
			// Never the body: a proxy may echo the request's headers or its query, the token or the customer's credential
			// included
			log.error("Failed to send metrics to {}. HTTP Response Code: {}.", destination(), response.statusCode());
		} else {
			log.error(
				"Failed to send metrics to {}. HTTP Response Code: {}. Server response: {}",
				destination(),
				response.statusCode(),
				response.body()
			);
		}
	}

	/**
	 * Ends the renewal once the batch posted again after it is answered, or not sent.
	 *
	 * @param mayRenew {@code false} for the batch posted again after a renewal
	 */
	private void endRenewal(final boolean mayRenew) {
		if (!mayRenew) {
			renewing.set(false);
		}
	}

	/**
	 * Get the default port for HTTP/Protobuf.
	 * @return the default port number. (4318)
	 */
	@Override
	protected int defaultPort() {
		return 4318;
	}

	/**
	 * Creates an HttpClient instance with proper SSL/TLS handling.
	 * - Uses custom certificate if provided.
	 * - Falls back to system CA trust store if no certificate.
	 * - Uses plaintext if the connection is HTTP.
	 * @return the {@link HttpClient} instance.
	 */
	private HttpClient createHttpClient() {
		try {
			if (!isSecure()) {
				// Use plain HTTP (no TLS)
				return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(timeout)).executor(executorService).build();
			}

			final SSLContext sslContext = certificate != null && !certificate.isBlank()
				? createSslContext(certificate) // Load custom certificate
				: SSLContext.getDefault(); // Use system CA trust store

			return HttpClient.newBuilder()
				.sslContext(sslContext)
				.connectTimeout(Duration.ofSeconds(timeout))
				.executor(executorService)
				.build();
		} catch (Exception e) {
			throw new IllegalStateException("Failed to initialize HttpClient: " + e.getMessage(), e);
		}
	}

	/**
	 * Loads the certificates of a PEM file into an SSLContext.
	 * @param certPath the path to the certificate file
	 *
	 * @return the {@link SSLContext} instance.
	 */
	private SSLContext createSslContext(final String certPath) throws Exception {
		// Create TrustManagerFactory using the KeyStore
		final TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		tmf.init(trustStore(certPath));

		// Initialize SSLContext
		final SSLContext sslContext = SSLContext.getInstance("TLS");
		sslContext.init(null, tmf.getTrustManagers(), new java.security.SecureRandom());

		return sslContext;
	}

	/**
	 * Loads every certificate of a PEM file into a KeyStore: a bundle may hold several CAs.
	 *
	 * @param certPath the path to the certificate file
	 * @return the {@link KeyStore} holding each certificate of the file
	 * @throws Exception when the file cannot be read or holds no valid certificate
	 */
	static KeyStore trustStore(final String certPath) throws Exception {
		try (FileInputStream certInputStream = new FileInputStream(certPath)) {
			final KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
			keyStore.load(null, null);
			int index = 0;
			for (final Certificate caCert : CertificateFactory.getInstance("X.509").generateCertificates(certInputStream)) {
				keyStore.setCertificateEntry("otel_cert_" + index++, caCert);
			}
			// An empty file would trust no server: every export would fail
			if (index == 0) {
				throw new CertificateException("The certificate file holds no certificate.");
			}
			return keyStore;
		}
	}

	@Override
	public void shutdown() {
		try {
			super.shutdownExecutor();
		} catch (Exception e) {
			log.error("Failed to shutdown the HTTP client of {}. Error message: {}", destination(), e.getMessage());
			log.debug("Failed to shutdown the HTTP client:", e);
		}
	}
}
