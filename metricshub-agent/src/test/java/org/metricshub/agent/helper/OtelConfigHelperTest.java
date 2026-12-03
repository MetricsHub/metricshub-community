package org.metricshub.agent.helper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.agent.helper.AgentConstants.DEFAULT_OTEL_CRT_FILENAME;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.metricshub.agent.opentelemetry.OtelConfigConstants;

class OtelConfigHelperTest {

	private static final String TEST_SECURITY_PATH = "src/test/resources/security";

	private static final String HTTP_GRPC_ENDPOINT = "http://localhost:4317";
	private static final String HTTPS_GRPC_ENDPOINT = "https://localhost:4317";

	@Test
	void testGetSecurityFilePath() {
		// Null certificate file configured, the default is loaded
		assertTrue(
			OtelConfigHelper.getSecurityFilePath(TEST_SECURITY_PATH, DEFAULT_OTEL_CRT_FILENAME, null, HTTPS_GRPC_ENDPOINT)
				.isPresent()
		);

		// Empty certificate file configured, the default is loaded
		assertTrue(
			OtelConfigHelper.getSecurityFilePath(TEST_SECURITY_PATH, DEFAULT_OTEL_CRT_FILENAME, "", HTTPS_GRPC_ENDPOINT)
				.isPresent()
		);

		// Blank certificate file, the default is loaded
		assertTrue(
			OtelConfigHelper.getSecurityFilePath(TEST_SECURITY_PATH, DEFAULT_OTEL_CRT_FILENAME, " ", HTTPS_GRPC_ENDPOINT)
				.isPresent()
		);

		// Certificate file not found, it cannot be loaded
		final String randomFilename = UUID.randomUUID().toString();
		assertFalse(
			OtelConfigHelper.getSecurityFilePath(
				TEST_SECURITY_PATH,
				DEFAULT_OTEL_CRT_FILENAME,
				randomFilename,
				HTTPS_GRPC_ENDPOINT
			).isPresent()
		);

		// HTTP instead of HTTPS, no certificate to load
		assertTrue(
			OtelConfigHelper.getSecurityFilePath(TEST_SECURITY_PATH, DEFAULT_OTEL_CRT_FILENAME, null, HTTP_GRPC_ENDPOINT)
				.isEmpty()
		);

		// The certificate file is found
		assertFalse(
			OtelConfigHelper.getSecurityFilePath(
				TEST_SECURITY_PATH,
				DEFAULT_OTEL_CRT_FILENAME,
				TEST_SECURITY_PATH + "/" + DEFAULT_OTEL_CRT_FILENAME,
				HTTPS_GRPC_ENDPOINT
			).isEmpty()
		);
	}

	@Test
	void testBuildOtelConfiguration() {
		// otel: not written: only the pool size, every other key falls back when the client is built
		assertEquals(
			Map.of(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_POOL_SIZE, "7"),
			OtelConfigHelper.buildOtelConfiguration(Map.of(), 7)
		);

		// The keys of otel:, its own pool size first
		final Map<String, String> otel = Map.of(
			OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT,
			HTTP_GRPC_ENDPOINT,
			OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_POOL_SIZE,
			"3"
		);
		assertEquals(otel, OtelConfigHelper.buildOtelConfiguration(otel, 7));
	}
}
