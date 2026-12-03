package org.metricshub.agent.opentelemetry;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.metrics.v1.Gauge;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.opentelemetry.proto.metrics.v1.NumberDataPoint;
import io.opentelemetry.proto.metrics.v1.ResourceMetrics;
import io.opentelemetry.proto.metrics.v1.ScopeMetrics;
import io.opentelemetry.proto.metrics.v1.Sum;
import io.opentelemetry.proto.resource.v1.Resource;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.WriterAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.config.CentralAuthConfig;
import org.metricshub.agent.config.CentralConfig;
import org.metricshub.agent.config.CentralMetricsConfig;
import org.metricshub.agent.fleet.CentralTokenProvider;
import org.metricshub.agent.fleet.EnrollmentCoordinator;
import org.metricshub.agent.opentelemetry.client.GrpcClient;
import org.metricshub.agent.opentelemetry.client.HttpProtobufClient;
import org.metricshub.agent.opentelemetry.client.IOtelClient;
import org.metricshub.agent.opentelemetry.client.NoopClient;
import org.metricshub.agent.service.TestHelper;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class MetricsExporterTest {

	@Mock
	private IOtelClient mockClient;

	private MetricsExporter exporter;

	@BeforeEach
	void setUp() {
		TestHelper.configureGlobalLogger();
		exporter = MetricsExporter.builder().withClient(mockClient).build();
	}

	@Test
	void export_shouldCallClientSend() {
		final List<ResourceMetrics> metrics = List.of(ResourceMetrics.getDefaultInstance());

		exporter.export(metrics, List.of(), () -> {});

		verify(mockClient, times(1)).send(any(ExportMetricsServiceRequest.class), any());
	}

	@Test
	void export_shouldHandleExceptionGracefully() {
		doThrow(new RuntimeException("Test exception")).when(mockClient).send(any(), any());

		assertDoesNotThrow(
			() -> exporter.export(List.of(ResourceMetrics.getDefaultInstance()), List.of(), () -> {}),
			"Exporter should handle exceptions gracefully"
		);
	}

	@Test
	void withConfiguration_shouldCreateGrpcClient() throws InterruptedException {
		final Map<String, String> config = Map.of(
			OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL,
			OtelConfigConstants.GRPC,
			OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT,
			"http://localhost:4317"
		);

		final MetricsExporter exporter = MetricsExporter.builder().withConfiguration(config).build();
		assertTrue(exporter.getClients().get(0) instanceof GrpcClient, "Should use GrpcClient");
	}

	@Test
	void withConfiguration_shouldCreateHttpProtobufClient() {
		final Map<String, String> config = Map.of(
			OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL,
			OtelConfigConstants.HTTP_PROTOBUF,
			OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT,
			"http://localhost:4318"
		);

		final MetricsExporter exporter = MetricsExporter.builder().withConfiguration(config).build();
		assertTrue(exporter.getClients().get(0) instanceof HttpProtobufClient, "Should use HttpProtobufClient");
	}

	@Test
	void withConfiguration_shouldCreateNoopClientForInvalidProtocol() {
		final Map<String, String> config = Map.of(
			OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL,
			"invalid_protocol"
		);

		final MetricsExporter exporter = MetricsExporter.builder().withConfiguration(config).build();
		assertTrue(exporter.getClients().get(0) instanceof NoopClient, "Should fallback to NoopClient");
	}

	/** The fake vmauth: the status of each answer, 200 once the script is empty, and each Authorization received. */
	private HttpServer vmauth;

	private final Queue<Integer> answers = new ConcurrentLinkedQueue<>();

	private final List<String> received = new CopyOnWriteArrayList<>();

	/** The token the fake provider hands out; an invalidation moves to the next one. */
	private final AtomicInteger token = new AtomicInteger(1);

	private final List<String> invalidated = new CopyOnWriteArrayList<>();

	/** When set, vmauth holds its answer to the first batch sent with the renewed token until it counts down. */
	private volatile CountDownLatch holdRenewed;

	private final AtomicBoolean heldOnce = new AtomicBoolean();

	@AfterEach
	void stopVmauth() {
		if (vmauth != null) {
			vmauth.stop(0);
		}
	}

	private String vmauthEndpoint() throws IOException {
		if (vmauth == null) {
			vmauth = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			vmauth.createContext("/opentelemetry/v1/metrics", exchange -> {
				exchange.getRequestBody().readAllBytes();
				final String authorization = String.valueOf(exchange.getRequestHeaders().getFirst("Authorization"));
				received.add(authorization);
				final CountDownLatch hold = holdRenewed;
				if (hold != null && "Bearer token-2".equals(authorization) && heldOnce.compareAndSet(false, true)) {
					try {
						hold.await(10, TimeUnit.SECONDS);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					}
				}
				final Integer status = answers.poll();
				if (status == null || status / 100 == 2) {
					exchange.sendResponseHeaders(status == null ? 200 : status, -1);
				} else {
					// An error body that echoes the request's headers
					final byte[] body = ("echo Authorization: " + authorization).getBytes(StandardCharsets.UTF_8);
					exchange.sendResponseHeaders(status, body.length);
					exchange.getResponseBody().write(body);
				}
				exchange.close();
			});
			// Requests answered concurrently, as a real vmauth does
			vmauth.setExecutor(Executors.newCachedThreadPool());
			vmauth.start();
		}
		return "http://127.0.0.1:" + vmauth.getAddress().getPort() + "/opentelemetry/v1/metrics";
	}

	private HttpProtobufClient centralClient() throws IOException {
		return HttpProtobufClient.builder()
			.withEndpoint(vmauthEndpoint())
			.withHeaders(Map.of())
			.withTimeout(5)
			.withPoolSize(2)
			.withCredentialHeaders(() -> Map.of("Authorization", "Bearer token-" + token.get()))
			.withInvalidateCredential(authorization -> {
				invalidated.add(authorization);
				token.incrementAndGet();
			})
			.build();
	}

	/**
	 * Exports one batch and waits until the client has handled {@code responses} answers.
	 */
	private static void exportAndAwait(final HttpProtobufClient client, final int responses) throws InterruptedException {
		final CountDownLatch handled = new CountDownLatch(responses);
		MetricsExporter.builder()
			.withClient(client)
			.build()
			.export(List.of(ResourceMetrics.getDefaultInstance()), List.of(), handled::countDown);
		assertTrue(handled.await(10, TimeUnit.SECONDS), "The client should handle " + responses + " answer(s)");
	}

	/**
	 * Runs the action with the HttpProtobufClient logs captured, until they hold what the test waits for: an answer may
	 * be handled, and logged, on the HTTP client's own thread after the action ends.
	 */
	private static String logsOf(final Predicate<String> until, final ThrowingRunnable action) throws Exception {
		final StringWriter written = new StringWriter();
		final WriterAppender appender = WriterAppender.newBuilder()
			.setName("otlp-client")
			.setTarget(written)
			.setLayout(PatternLayout.newBuilder().withPattern("%m%n").build())
			.build();
		appender.start();
		final LoggerContext context = (LoggerContext) LogManager.getContext(false);
		final LoggerConfig logger = context.getConfiguration().getLoggerConfig(HttpProtobufClient.class.getName());
		final Level level = logger.getLevel();
		logger.addAppender(appender, Level.TRACE, null);
		logger.setLevel(Level.TRACE);
		context.updateLoggers();
		try {
			action.run();
			final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (!until.test(written.toString()) && System.nanoTime() < deadline) {
				Thread.sleep(20);
			}
		} finally {
			logger.removeAppender("otlp-client");
			logger.setLevel(level);
			context.updateLoggers();
			appender.stop();
		}
		return written.toString();
	}

	@FunctionalInterface
	private interface ThrowingRunnable {
		void run() throws Exception;
	}

	@Test
	void centralAuth_shouldSendTheTokenOfTheMomentAtEachExport() throws Exception {
		final HttpProtobufClient client = centralClient();
		exportAndAwait(client, 1);
		// A renewal between two exports
		token.set(2);
		exportAndAwait(client, 1);
		client.shutdown();

		assertEquals(List.of("Bearer token-1", "Bearer token-2"), received);
		assertTrue(invalidated.isEmpty(), "Nothing to invalidate");
	}

	@Test
	void centralAuth_shouldRenewOnceAndResendOnceAfter401() throws Exception {
		answers.add(401);
		final HttpProtobufClient client = centralClient();
		final String logged = logsOf(logs -> logs.contains("Metrics sent successfully"), () -> {
			exportAndAwait(client, 2);
			client.shutdown();
		});

		assertEquals(List.of("Bearer token-1", "Bearer token-2"), received);
		assertEquals(List.of("Bearer token-1"), invalidated);
		assertFalse(logged.contains("Failed to send metrics"), logged);
		assertFalse(logged.contains("token-"), logged);
	}

	@Test
	void centralAuth_shouldNeverLoopOn401() throws Exception {
		answers.addAll(List.of(401, 401, 401, 401));
		final HttpProtobufClient client = centralClient();
		final String logged = logsOf(logs -> logs.contains("HTTP Response Code: 401"), () -> {
			exportAndAwait(client, 2);
			client.shutdown();
		});

		assertEquals(List.of("Bearer token-1", "Bearer token-2"), received);
		assertEquals(List.of("Bearer token-1"), invalidated);
		assertTrue(logged.contains("HTTP Response Code: 401"), logged);
		assertFalse(logged.contains("token-"), logged);
	}

	@Test
	void anyTwoHundredShouldBeASuccess() throws Exception {
		answers.add(204);
		final HttpProtobufClient client = centralClient();
		final String logged = logsOf(logs -> logs.contains("Metrics sent successfully"), () -> {
			exportAndAwait(client, 1);
			client.shutdown();
		});

		assertEquals(List.of("Bearer token-1"), received);
		assertTrue(logged.contains("Metrics sent successfully"), logged);
		assertFalse(logged.contains("Failed to send metrics"), logged);
	}

	@Test
	void centralAuth_shouldSendNothingOnceTheAgentIsRevoked() throws Exception {
		final AtomicInteger asked = new AtomicInteger();
		final HttpProtobufClient revoked = HttpProtobufClient.builder()
			.withEndpoint(vmauthEndpoint())
			.withHeaders(Map.of())
			.withTimeout(5)
			.withPoolSize(2)
			.withCredentialHeaders(() -> {
				asked.incrementAndGet();
				throw new UncheckedIOException(new CentralTokenProvider.InvalidClientException("invalid_client"));
			})
			.withInvalidateCredential(invalidated::add)
			.build();
		final String logged = logsOf(logs -> logs.split("Metrics not sent", -1).length > 2, () -> {
			revoked.send(ExportMetricsServiceRequest.getDefaultInstance(), () -> {});
			revoked.send(ExportMetricsServiceRequest.getDefaultInstance(), () -> {});
			revoked.shutdown();
		});

		assertEquals(2, asked.get());
		assertTrue(received.isEmpty(), "Nothing reaches vmauth without a token");
		assertTrue(invalidated.isEmpty(), "Nothing to invalidate");
		assertTrue(logged.contains("Metrics not sent"), logged);
	}

	/** A configured central.auth: never enrolled in these tests, so nothing is sent with it. */
	private static final CentralConfig CENTRAL = central(CentralMetricsConfig.builder().build());

	/**
	 * @param metrics the {@code central.metrics} settings
	 * @return an enabled {@code central} with {@code central.auth}
	 */
	private static CentralConfig central(final CentralMetricsConfig metrics) {
		return CentralConfig.builder()
			.enabled(true)
			.auth(CentralAuthConfig.builder().issuerUrl("https://central.example.com").build())
			.metrics(metrics)
			.build();
	}

	@Test
	void withCentral_shouldBuildAnHttpProtobufClientToTheMetricsUrl() {
		final MetricsExporter exporter = MetricsExporter.builder()
			.withCentral(CENTRAL, "http://127.0.0.1:8427/opentelemetry/v1/metrics")
			.build();
		assertEquals(1, exporter.getClients().size());
		final HttpProtobufClient client = (HttpProtobufClient) exporter.getClients().get(0);
		assertEquals("http://127.0.0.1:8427/opentelemetry/v1/metrics", client.getUri().toString());
		assertNull(client.getCertificate(), "the system trust store, never security/otel.crt");
		assertEquals(CentralMetricsConfig.DEFAULT_TIMEOUT, client.getTimeout());
		assertEquals(
			CentralMetricsConfig.DEFAULT_POOL_SIZE,
			((ThreadPoolExecutor) client.getExecutorService()).getCorePoolSize()
		);
		exporter.shutdown();

		// central.metrics overrides the endpoint and tunes the client; the certificate is inherited from central
		final CentralConfig tuned = central(
			CentralMetricsConfig.builder()
				.endpoint("http://localhost:9427/v1")
				.timeout(3)
				.poolSize(4)
				.headers(Map.of("X-Site", "lab"))
				.build()
		);
		tuned.setCertificateFile("/opt/metricshub/security/central-ca.pem");
		final MetricsExporter overridden = MetricsExporter.builder()
			.withCentral(tuned, "http://127.0.0.1:8427/opentelemetry/v1/metrics")
			.build();
		final HttpProtobufClient tunedClient = (HttpProtobufClient) overridden.getClients().get(0);
		assertEquals("http://localhost:9427/v1", tunedClient.getUri().toString());
		assertEquals(3, tunedClient.getTimeout());
		assertEquals(Map.of("X-Site", "lab"), tunedClient.getHeaders());
		assertEquals("/opt/metricshub/security/central-ca.pem", tunedClient.getCertificate());
		overridden.shutdown();
	}

	@Test
	void withCentral_shouldAddNothingWithoutCentralWhenDisabledOrBeforeTheMetricsUrl() {
		final String url = "http://127.0.0.1:8427/opentelemetry/v1/metrics";
		assertTrue(
			MetricsExporter.builder().withCentral(CentralConfig.builder().build(), url).build().getClients().isEmpty()
		);
		assertTrue(
			MetricsExporter.builder()
				.withCentral(central(CentralMetricsConfig.builder().enabled(false).build()), url)
				.build()
				.getClients()
				.isEmpty()
		);
		assertTrue(MetricsExporter.builder().withCentral(CENTRAL, null).build().getClients().isEmpty());
	}

	@Test
	void withCentral_shouldRefuseACleartextEndpoint() {
		final IllegalStateException refused = assertThrows(
			IllegalStateException.class,
			() -> MetricsExporter.builder().withCentral(CENTRAL, "http://metrics.example.com/opentelemetry/v1/metrics")
		);
		assertTrue(refused.getMessage().contains("https://"), refused.getMessage());
		MetricsExporter.builder()
			.withCentral(CENTRAL, "https://metrics.example.com/opentelemetry/v1/metrics")
			.build()
			.shutdown();
	}

	@Test
	void checkConfiguration_shouldRefuseWhatCentralMetricsCannotRunWith() {
		final Map<String, CentralMetricsConfig> refusals = Map.of(
			"central.metrics.endpoint",
			CentralMetricsConfig.builder().endpoint("http://metrics.example.com/v1").build(),
			"central.metrics.timeout",
			CentralMetricsConfig.builder().timeout(0).build(),
			"central.metrics.poolSize",
			CentralMetricsConfig.builder().poolSize(0).build(),
			"central.metrics.headers",
			CentralMetricsConfig.builder().headers(Map.of("authorization", "Bearer x")).build()
		);
		refusals.forEach((named, metrics) -> {
			final IllegalStateException refused = assertThrows(
				IllegalStateException.class,
				() -> MetricsExporter.checkConfiguration(central(metrics)),
				named
			);
			assertTrue(refused.getMessage().contains(named), refused.getMessage());
		});
		// Accepted
		MetricsExporter.checkConfiguration(
			central(
				CentralMetricsConfig.builder()
					.endpoint("http://localhost:8427/opentelemetry/v1/metrics")
					.timeout(5)
					.poolSize(4)
					.headers(Map.of("X-Site", "lab"))
					.build()
			)
		);
		MetricsExporter.checkConfiguration(CENTRAL);
		MetricsExporter.checkConfiguration(CentralConfig.builder().build());
		MetricsExporter.checkConfiguration(null);
	}

	/**
	 * @return a batch of one resource {@code host.name=srv, site=paris}, with a gauge whose point overrides
	 *         {@code site}, and a sum
	 */
	private static ExportMetricsServiceRequest batch() {
		return ExportMetricsServiceRequest.newBuilder()
			.addResourceMetrics(
				ResourceMetrics.newBuilder()
					.setResource(
						Resource.newBuilder().addAttributes(attribute("host.name", "srv")).addAttributes(attribute("site", "paris"))
					)
					.addScopeMetrics(
						ScopeMetrics.newBuilder()
							.addMetrics(
								Metric.newBuilder()
									.setName("hw.status")
									.setGauge(
										Gauge.newBuilder()
											.addDataPoints(
												NumberDataPoint.newBuilder()
													.addAttributes(attribute("site", "lyon"))
													.addAttributes(attribute("state", "ok"))
											)
									)
							)
							.addMetrics(
								Metric.newBuilder()
									.setName("hw.energy")
									.setSum(Sum.newBuilder().addDataPoints(NumberDataPoint.newBuilder().setAsDouble(1)))
							)
					)
			)
			.build();
	}

	private static KeyValue attribute(final String key, final String value) {
		return KeyValue.newBuilder().setKey(key).setValue(AnyValue.newBuilder().setStringValue(value)).build();
	}

	private static Map<String, String> attributesOf(final NumberDataPoint point) {
		final Map<String, String> attributes = new HashMap<>();
		point.getAttributesList().forEach(kv -> attributes.put(kv.getKey(), kv.getValue().getStringValue()));
		return attributes;
	}

	@Test
	void appendResourceAttributes_shouldCopyThemToEachPointItsOwnWinning() {
		final ResourceMetrics appended = MetricsExporter.appendResourceAttributes(batch().getResourceMetrics(0));

		final ScopeMetrics scope = appended.getScopeMetrics(0);
		assertEquals(
			Map.of("host.name", "srv", "site", "lyon", "state", "ok"),
			attributesOf(scope.getMetrics(0).getGauge().getDataPoints(0))
		);
		assertEquals(
			Map.of("host.name", "srv", "site", "paris"),
			attributesOf(scope.getMetrics(1).getSum().getDataPoints(0))
		);
	}

	@Test
	void export_shouldAppendTheResourceAttributesForTheOtelDestinationOnlyNeverForCentral() {
		final IOtelClient otel = mock(IOtelClient.class);
		final IOtelClient central = mock(IOtelClient.class);
		final MetricsExporter exporter = MetricsExporter.builder().withAppendingClient(otel).withClient(central).build();
		final ExportMetricsServiceRequest batch = batch();

		exporter.export(
			batch.getResourceMetricsList(),
			batch.getResourceMetricsList().stream().map(MetricsExporter::appendResourceAttributes).toList(),
			() -> {}
		);

		final ArgumentCaptor<ExportMetricsServiceRequest> toOtel = ArgumentCaptor.forClass(
			ExportMetricsServiceRequest.class
		);
		verify(otel).send(toOtel.capture(), any());
		assertEquals(
			MetricsExporter.appendResourceAttributes(batch.getResourceMetrics(0)),
			toOtel.getValue().getResourceMetrics(0)
		);
		final ArgumentCaptor<ExportMetricsServiceRequest> toCentral = ArgumentCaptor.forClass(
			ExportMetricsServiceRequest.class
		);
		verify(central).send(toCentral.capture(), any());
		assertEquals(batch, toCentral.getValue(), "VictoriaMetrics promotes the resource attributes itself");
	}

	@Test
	void withConfiguration_shouldAppendOnlyWithTheSetting() {
		final Map<String, String> otel = new HashMap<>(
			Map.of(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL, "noop")
		);
		final MetricsExporter plain = MetricsExporter.builder().withConfiguration(otel).build();
		assertEquals(1, plain.getClients().size());
		assertTrue(plain.getAppendingClients().isEmpty());
		otel.put(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_APPEND_RESOURCE_ATTRIBUTES, "true");
		final MetricsExporter appending = MetricsExporter.builder().withConfiguration(otel).build();
		assertTrue(appending.getClients().isEmpty());
		assertTrue(appending.getAppendingClients().get(0) instanceof NoopClient);
	}

	@Test
	void isDestination_shouldNeedAProtocolOrAnEndpoint() {
		assertFalse(MetricsExporter.isDestination(null));
		assertFalse(MetricsExporter.isDestination(Map.of()));
		assertFalse(
			MetricsExporter.isDestination(
				Map.of(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_APPEND_RESOURCE_ATTRIBUTES, "true")
			)
		);
		// An empty value, as an unset environment variable leaves it
		assertFalse(MetricsExporter.isDestination(Map.of(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT, " ")));
		final Map<String, String> nullValue = new HashMap<>();
		nullValue.put(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL, null);
		assertFalse(MetricsExporter.isDestination(nullValue));
		assertTrue(MetricsExporter.isDestination(Map.of(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL, "grpc")));
		assertTrue(
			MetricsExporter.isDestination(
				Map.of(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT, "https://otlp.example.com")
			)
		);
	}

	@Test
	void export_shouldReachEveryDestinationWhenOneFails() {
		final IOtelClient failing = mock(IOtelClient.class);
		doThrow(new RuntimeException("down")).when(failing).send(any(), any());
		final MetricsExporter both = MetricsExporter.builder().withClient(failing).withClient(mockClient).build();

		both.export(List.of(ResourceMetrics.getDefaultInstance()), List.of(), () -> {});

		verify(mockClient, times(1)).send(any(ExportMetricsServiceRequest.class), any());
	}

	@Test
	void shutdown_shouldStopEveryDestinationWhenOneFails() {
		final IOtelClient failing = mock(IOtelClient.class);
		doThrow(new RuntimeException("down")).when(failing).shutdown();

		MetricsExporter.builder().withClient(failing).withClient(mockClient).build().shutdown();

		verify(mockClient, times(1)).shutdown();
	}

	@Test
	void export_shouldSendToBothDestinationsTheTokenToCentralOnlyAndNeverWaitForOne() throws Exception {
		final List<String> customerAuthorizations = new CopyOnWriteArrayList<>();
		final CountDownLatch customerAnswers = new CountDownLatch(1);
		final HttpServer customer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		customer.createContext("/v1/metrics", exchange -> {
			exchange.getRequestBody().readAllBytes();
			customerAuthorizations.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
			try {
				// Never answers while the test runs
				customerAnswers.await(10, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			exchange.sendResponseHeaders(200, -1);
			exchange.close();
		});
		customer.setExecutor(Executors.newCachedThreadPool());
		customer.start();
		// The customer destination first: a hanging one must not delay the next
		final MetricsExporter exporter = MetricsExporter.builder()
			.withConfiguration(
				Map.of(
					OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL,
					OtelConfigConstants.HTTP_PROTOBUF,
					OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT,
					"http://127.0.0.1:" + customer.getAddress().getPort() + "/v1/metrics"
				)
			)
			.withClient(centralClient())
			.build();
		try {
			assertTimeoutPreemptively(
				Duration.ofSeconds(2),
				() -> exporter.export(List.of(ResourceMetrics.getDefaultInstance()), List.of(), () -> {})
			);

			final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while ((received.isEmpty() || customerAuthorizations.isEmpty()) && System.nanoTime() < deadline) {
				Thread.sleep(20);
			}
			assertEquals(List.of("Bearer token-1"), received, "Central receives the batch while the other hangs");
			assertEquals(List.of("null"), customerAuthorizations, "the token never goes to the otel: destination");
		} finally {
			customerAnswers.countDown();
			exporter.shutdown();
			customer.stop(0);
		}
	}

	/**
	 * A receiver on {@code /v1/metrics} that records each batch's body and {@code Authorization} header, then answers
	 * {@code status}.
	 */
	private static HttpServer receiver(final List<String> bodies, final List<String> authorizations, final int status)
		throws IOException {
		final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/v1/metrics", exchange -> {
			bodies.add(HexFormat.of().formatHex(exchange.getRequestBody().readAllBytes()));
			authorizations.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
			exchange.sendResponseHeaders(status, -1);
			exchange.close();
		});
		server.start();
		return server;
	}

	private static String endpointOf(final HttpServer server) {
		return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/metrics";
	}

	private static Map<String, String> http(final String endpoint) {
		return Map.of(
			OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL,
			OtelConfigConstants.HTTP_PROTOBUF,
			OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT,
			endpoint
		);
	}

	@Test
	void withDestinations_shouldSendTheSameBatchToEachWithItsOwnHeadersNeverTheCentralToken() throws Exception {
		final List<String> bodiesA = new CopyOnWriteArrayList<>();
		final List<String> authorizationsA = new CopyOnWriteArrayList<>();
		final List<String> bodiesB = new CopyOnWriteArrayList<>();
		final List<String> authorizationsB = new CopyOnWriteArrayList<>();
		final HttpServer a = receiver(bodiesA, authorizationsA, 200);
		final HttpServer b = receiver(bodiesB, authorizationsB, 200);
		final Map<String, Map<String, String>> destinations = new LinkedHashMap<>();
		final Map<String, String> withHeader = new HashMap<>(http(endpointOf(a)));
		withHeader.put(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_HEADERS, "Authorization=Bearer customer");
		destinations.put("otel/a", withHeader);
		destinations.put("otel/b", http(endpointOf(b)));
		final MetricsExporter exporter = MetricsExporter.builder()
			.withClient(centralClient())
			.withDestinations(destinations)
			.build();
		try {
			exporter.export(
				List.of(ResourceMetrics.newBuilder().setSchemaUrl("https://opentelemetry.io/schemas/1.0").build()),
				List.of(),
				() -> {}
			);

			final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while ((received.isEmpty() || bodiesA.isEmpty() || bodiesB.isEmpty()) && System.nanoTime() < deadline) {
				Thread.sleep(20);
			}
			assertEquals(List.of("Bearer token-1"), received);
			assertEquals(List.of("Bearer customer"), authorizationsA, "the customer's own header only");
			assertEquals(List.of("null"), authorizationsB, "never the Central token");
			assertEquals(bodiesA, bodiesB);
			assertFalse(bodiesA.get(0).isEmpty());
		} finally {
			exporter.shutdown();
			a.stop(0);
			b.stop(0);
		}
	}

	@Test
	void withDestinations_shouldKeepTheFallbacksOfOtelOnly() {
		// The same unknown protocol: otel: falls back to a no-op client as before, an otel/<id> block refuses the startup
		final Map<String, String> unknownProtocol = Map.of(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL, "udp");
		final MetricsExporter exporter = MetricsExporter.builder()
			.withDestinations(Map.of(AgentConfig.OTEL, unknownProtocol))
			.build();
		assertTrue(exporter.getClients().get(0) instanceof NoopClient);
		assertThrows(
			IllegalStateException.class,
			() -> MetricsExporter.builder().withDestinations(Map.of("otel/lab", unknownProtocol))
		);
	}

	@Test
	void withDestinations_shouldNameTheDestinationInItsSendErrors() throws Exception {
		final HttpServer failing = receiver(new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>(), 503);
		final MetricsExporter exporter = MetricsExporter.builder()
			.withDestinations(Map.of("otel/lab", http(endpointOf(failing))))
			.build();
		try {
			final String logs = logsOf(
				written -> written.contains("503"),
				() -> exporter.export(List.of(ResourceMetrics.getDefaultInstance()), List.of(), () -> {})
			);
			assertTrue(
				logs.contains(
					"Failed to send metrics to otel/lab (http://127.0.0.1:" +
						failing.getAddress().getPort() +
						"). HTTP Response Code: 503"
				),
				logs
			);
		} finally {
			exporter.shutdown();
			failing.stop(0);
		}
	}

	/**
	 * A credential in the headers, the user information or the query: never in the logs.
	 */
	@ParameterizedTest
	@CsvSource(
		delimiter = '|',
		value = {
			"Authorization=Bearer secret-token | user:secret-password@ | ''",
			"'' | '' | ?api_key=secret-key",
			"'' | '' | /secret-key" }
	)
	void withDestinations_shouldNeverLogTheCredentialOfADestination(
		final String headers,
		final String userInfo,
		final String pathOrQuery
	) throws Exception {
		final HttpServer echoing = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		// A proxy echoing the request's headers and target in its error page
		echoing.createContext("/v1/metrics", exchange -> {
			final byte[] echo = (exchange.getRequestHeaders().getFirst("Authorization") + " " + exchange.getRequestURI())
				.getBytes();
			exchange.sendResponseHeaders(400, echo.length);
			exchange.getResponseBody().write(echo);
			exchange.close();
		});
		echoing.start();
		final String endpoint = "http://127.0.0.1:" + echoing.getAddress().getPort();
		final Map<String, String> settings = new HashMap<>(
			http(endpoint.replace("//", "//" + userInfo) + "/v1/metrics" + pathOrQuery)
		);
		if (!headers.isEmpty()) {
			settings.put(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_HEADERS, headers);
		}
		final MetricsExporter exporter = MetricsExporter.builder().withDestinations(Map.of("otel/lab", settings)).build();
		try {
			final String logs = logsOf(
				written -> written.contains("400"),
				() -> exporter.export(List.of(ResourceMetrics.getDefaultInstance()), List.of(), () -> {})
			);
			assertTrue(
				logs.contains("Failed to send metrics to otel/lab (" + endpoint + "). HTTP Response Code: 400."),
				logs
			);
			assertFalse(logs.contains("secret"), logs);
		} finally {
			exporter.shutdown();
			echoing.stop(0);
		}
	}

	@Test
	void withDestinations_shouldApplyEachBlockOwnSettings() {
		final Map<String, Map<String, String>> destinations = new LinkedHashMap<>();
		destinations.put("otel/off", Map.of(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL, "noop"));
		destinations.put("otel/tls", http("https://127.0.0.1:1/v1/metrics"));
		final Map<String, String> appending = new HashMap<>(http("http://127.0.0.1:1/v1/metrics"));
		appending.put(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_APPEND_RESOURCE_ATTRIBUTES, "true");
		appending.put(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_POOL_SIZE, "5");
		// Read only for TLS: a cleartext destination is built even when the file is missing
		appending.put(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_CERTIFICATE, "missing.crt");
		destinations.put("otel/appending", appending);

		final MetricsExporter exporter = MetricsExporter.builder().withDestinations(destinations).build();
		try {
			// noop builds nothing
			assertEquals(1, exporter.getClients().size());
			final HttpProtobufClient tls = (HttpProtobufClient) exporter.getClients().get(0);
			assertEquals("otel/tls", tls.getName());
			assertEquals(20, ((ThreadPoolExecutor) tls.getExecutorService()).getCorePoolSize(), "20 by default");
			assertNull(tls.getCertificate(), "the system trust store, never security/otel.crt");
			final HttpProtobufClient appended = (HttpProtobufClient) exporter.getAppendingClients().get(0);
			assertEquals("otel/appending", appended.getName());
			assertEquals(5, ((ThreadPoolExecutor) appended.getExecutorService()).getCorePoolSize());
		} finally {
			exporter.shutdown();
		}
	}

	@Test
	void withDestinations_shouldRefuseABlockItCannotBuildAndShutTheOthersDown() {
		final Map<String, Map<String, String>> destinations = new LinkedHashMap<>();
		destinations.put("otel/a", http("http://127.0.0.1:1/v1/metrics"));
		destinations.put("otel/b", Map.of(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL, "grpc"));
		final MetricsExporter.MetricsExporterBuilder builder = MetricsExporter.builder().withClient(mockClient);

		final IllegalStateException refused = assertThrows(
			IllegalStateException.class,
			() -> builder.withDestinations(destinations)
		);

		assertEquals(
			"otel/b: otel.exporter.otlp.metrics.endpoint is required unless the protocol is noop.",
			refused.getMessage()
		);
		verify(mockClient, times(1)).shutdown();
		// otel/a was built before the refusal: shut down too
		final HttpProtobufClient a = (HttpProtobufClient) builder.build().getClients().get(1);
		assertTrue(a.getExecutorService().isShutdown());
	}

	@Test
	void withDestinations_shouldPrependHttpsToAHostStartingWithHttp() {
		final MetricsExporter exporter = MetricsExporter.builder()
			.withDestinations(
				Map.of(
					"otel/lab",
					Map.of(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT, "httpcollector.example.com:4317")
				)
			)
			.build();
		try {
			assertEquals(
				"https://httpcollector.example.com:4317",
				((GrpcClient) exporter.getClients().get(0)).getUri().toString()
			);
		} finally {
			exporter.shutdown();
		}
	}

	@Test
	void withDestinations_shouldEndAGrpcExportNeverAnsweredAtItsTimeout() throws Exception {
		// Accepts the connection and never answers
		try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
			final Thread accepting = Thread.ofVirtual().start(() -> {
				try (Socket held = silent.accept()) {
					Thread.sleep(30_000);
				} catch (Exception e) {
					// The test is over
				}
			});
			final Map<String, String> grpc = new HashMap<>();
			grpc.put(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT, "http://127.0.0.1:" + silent.getLocalPort());
			grpc.put(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_TIMEOUT, "1");
			final MetricsExporter exporter = MetricsExporter.builder().withDestinations(Map.of("otel/lab", grpc)).build();
			try {
				// The client sets the log context when the RPC ends
				final CountDownLatch ended = new CountDownLatch(1);
				exporter.export(List.of(ResourceMetrics.getDefaultInstance()), List.of(), ended::countDown);
				assertTrue(ended.await(10, TimeUnit.SECONDS), "the export ends at its 1 s deadline");
			} finally {
				exporter.shutdown();
				accepting.interrupt();
			}
		}
	}

	@Test
	void centralCredential_shouldSendNothingBeforeTheReloadIsReconciled() {
		final EnrollmentCoordinator coordinator = mock(EnrollmentCoordinator.class);
		when(coordinator.tokenGeneration()).thenReturn(7L);
		when(coordinator.isReadyFor(CENTRAL)).thenReturn(false);
		final var credential = MetricsExporter.MetricsExporterBuilder.centralCredential(coordinator, CENTRAL, Map.of());

		assertThrows(UncheckedIOException.class, credential::get);
		// The former issuer's token is never asked for
		verify(coordinator, never()).headers(anyMap(), anyLong());

		when(coordinator.isReadyFor(CENTRAL)).thenReturn(true);
		when(coordinator.headers(Map.of(), 7L)).thenReturn(Map.of("Authorization", "Bearer new"));
		assertEquals(Map.of("Authorization", "Bearer new"), credential.get());
	}

	@Test
	void centralAuth_shouldNotRenewAtEachBatchOnceARenewedTokenIsRefused() throws Exception {
		answers.addAll(List.of(401, 401, 401, 401));
		final HttpProtobufClient client = centralClient();
		final String logged = logsOf(logs -> logs.split("HTTP Response Code: 401", -1).length > 2, () -> {
			exportAndAwait(client, 2);
			// The next batch, with the renewed token, refused again
			exportAndAwait(client, 1);
			client.shutdown();
		});

		assertEquals(List.of("Bearer token-1", "Bearer token-2", "Bearer token-2"), received);
		// The token shared with the Central channels is dropped once, not at each batch
		assertEquals(List.of("Bearer token-1"), invalidated);
		assertFalse(logged.contains("token-"), logged);
	}

	@Test
	void centralAuth_shouldNeverBlockTheCollectionWhileTheTokenIsAsked() throws Exception {
		final CountDownLatch centralAnswers = new CountDownLatch(1);
		final HttpProtobufClient slow = HttpProtobufClient.builder()
			.withEndpoint(vmauthEndpoint())
			.withHeaders(Map.of())
			.withTimeout(5)
			.withPoolSize(1)
			.withCredentialHeaders(() -> {
				try {
					// Central is slow to answer the token request
					centralAnswers.await(10, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				return Map.of("Authorization", "Bearer token-1");
			})
			.withInvalidateCredential(invalidated::add)
			.build();
		final CountDownLatch handled = new CountDownLatch(1);
		assertTimeoutPreemptively(
			Duration.ofSeconds(2),
			() -> slow.send(ExportMetricsServiceRequest.getDefaultInstance(), handled::countDown)
		);
		centralAnswers.countDown();
		assertTrue(handled.await(10, TimeUnit.SECONDS), "The batch should be sent once the token is there");
		slow.shutdown();

		assertEquals(List.of("Bearer token-1"), received);
	}

	@Test
	void centralAuth_shouldDropTheBatchesBeyondThePoolWhileTheTokenIsAsked() throws Exception {
		final CountDownLatch centralAnswers = new CountDownLatch(1);
		final AtomicInteger asked = new AtomicInteger();
		final HttpProtobufClient slow = HttpProtobufClient.builder()
			.withEndpoint(vmauthEndpoint())
			.withHeaders(Map.of())
			.withTimeout(5)
			.withPoolSize(1)
			.withCredentialHeaders(() -> {
				asked.incrementAndGet();
				try {
					// Central is slow to answer the token request
					centralAnswers.await(10, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				return Map.of("Authorization", "Bearer token-1");
			})
			.withInvalidateCredential(invalidated::add)
			.build();
		final CountDownLatch handled = new CountDownLatch(1);
		final String logged = logsOf(logs -> logs.contains("still wait for a token"), () -> {
			slow.send(ExportMetricsServiceRequest.getDefaultInstance(), handled::countDown);
			// Sent while the first one waits for its token: dropped, never queued and flushed late
			slow.send(ExportMetricsServiceRequest.getDefaultInstance(), () -> {});
			slow.send(ExportMetricsServiceRequest.getDefaultInstance(), () -> {});
			centralAnswers.countDown();
			assertTrue(handled.await(10, TimeUnit.SECONDS), "The first batch should be sent once the token is there");
			slow.shutdown();
		});

		assertEquals(List.of("Bearer token-1"), received);
		assertEquals(1, asked.get());
		assertTrue(logged.contains("still wait for a token"), logged);
	}

	private static void awaitUntil(final BooleanSupplier condition) throws InterruptedException {
		final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
			Thread.sleep(20);
		}
		assertTrue(condition.getAsBoolean(), "Condition not met in time");
	}

	@Test
	void centralAuth_shouldRenewOnceWhenAnotherBatchIsRefusedDuringTheRenewal() throws Exception {
		answers.addAll(List.of(401, 401, 401, 401));
		holdRenewed = new CountDownLatch(1);
		final HttpProtobufClient client = centralClient();
		final MetricsExporter exporter = MetricsExporter.builder().withClient(client).build();
		final String logged = logsOf(logs -> logs.contains("after a token renewal"), () -> {
			exporter.export(List.of(ResourceMetrics.getDefaultInstance()), List.of(), () -> {});
			// token-1 refused, the batch sent again with token-2, whose answer vmauth holds
			awaitUntil(() -> received.size() == 2);
			// Another batch, with token-2 too, refused before the renewal ends
			exporter.export(List.of(ResourceMetrics.getDefaultInstance()), List.of(), () -> {});
			awaitUntil(() -> received.size() == 3);
			Thread.sleep(300);
			holdRenewed.countDown();
		});
		client.shutdown();

		// One renewal: the renewed token, shared with the Central channels, is never dropped by the other batch
		assertEquals(List.of("Bearer token-1"), invalidated);
		assertTrue(logged.contains("while the token is being renewed"), logged);
		assertFalse(logged.contains("token-"), logged);
	}

	@Test
	void centralAuth_shouldDropNewBatchesWhileARenewalWaitsForTheToken() throws Exception {
		answers.add(401);
		final CountDownLatch centralAnswers = new CountDownLatch(1);
		final AtomicInteger asked = new AtomicInteger();
		final HttpProtobufClient client = HttpProtobufClient.builder()
			.withEndpoint(vmauthEndpoint())
			.withHeaders(Map.of())
			.withTimeout(5)
			.withPoolSize(1)
			.withCredentialHeaders(() -> {
				if (asked.incrementAndGet() > 1) {
					try {
						// Central is slow to renew the token
						centralAnswers.await(10, TimeUnit.SECONDS);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					}
				}
				return Map.of("Authorization", "Bearer token-" + token.get());
			})
			.withInvalidateCredential(authorization -> {
				invalidated.add(authorization);
				token.incrementAndGet();
			})
			.build();
		final String logged = logsOf(logs -> logs.contains("Metrics sent successfully"), () -> {
			client.send(ExportMetricsServiceRequest.getDefaultInstance(), () -> {});
			// The 401's renewal waits for the token
			awaitUntil(() -> asked.get() == 2);
			// Sent meanwhile: dropped, never queued behind the renewal and sent late
			client.send(ExportMetricsServiceRequest.getDefaultInstance(), () -> {});
			centralAnswers.countDown();
		});
		client.shutdown();

		assertEquals(List.of("Bearer token-1", "Bearer token-2"), received);
		assertEquals(2, asked.get());
		assertTrue(logged.contains("still wait for a token"), logged);
	}

	@Test
	void centralAuth_shouldRenewAgainAtTheNextExpiry() throws Exception {
		// The token expires, is renewed and the batch goes; later the renewed one expires too
		answers.addAll(List.of(401, 200, 401, 200));
		final HttpProtobufClient client = centralClient();
		final String logged = logsOf(logs -> logs.split("Metrics sent successfully", -1).length > 2, () -> {
			exportAndAwait(client, 2);
			exportAndAwait(client, 2);
			client.shutdown();
		});

		assertEquals(List.of("Bearer token-1", "Bearer token-2", "Bearer token-2", "Bearer token-3"), received);
		assertEquals(List.of("Bearer token-1", "Bearer token-2"), invalidated);
		assertFalse(logged.contains("Failed to send metrics"), logged);
	}
}
