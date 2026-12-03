package org.metricshub.agent.helper;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.agent.helper.AgentConstants.DEFAULT_OTEL_CRT_FILENAME;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.opentelemetry.OtelConfigConstants;
import org.metricshub.agent.service.TestHelper;

class OtelConfigHelperTest {

	private static final String OTEL_EXPORTER_OTLP_HEADERS_PROPERTY = "otel.exporter.otlp.headers";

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
	void testGetSecurityFilePathWarnsOnlyWhenTheCertificateIsImplicit() throws IOException {
		final List<String> warnings = new CopyOnWriteArrayList<>();
		final AbstractAppender appender = new AbstractAppender(
			"implicit-certificate",
			null,
			null,
			true,
			Property.EMPTY_ARRAY
		) {
			@Override
			public void append(final LogEvent event) {
				if (event.getLevel() == Level.WARN) {
					warnings.add(event.getMessage().getFormattedMessage());
				}
			}
		};
		appender.start();
		final LoggerContext context = (LoggerContext) LogManager.getContext(false);
		final LoggerConfig loggerConfig = new LoggerConfig(OtelConfigHelper.class.getName(), Level.WARN, false);
		loggerConfig.addAppender(appender, null, null);
		context.getConfiguration().addLogger(OtelConfigHelper.class.getName(), loggerConfig);
		context.updateLoggers();
		try {
			final String implicit = OtelConfigHelper.getSecurityFilePath(
				TEST_SECURITY_PATH,
				DEFAULT_OTEL_CRT_FILENAME,
				null,
				HTTPS_GRPC_ENDPOINT
			).orElseThrow();
			// The path to copy, without ".."
			final String realPath = Path.of(implicit).toRealPath().toString();
			assertFalse(realPath.contains(".."), realPath);
			assertEquals(
				List.of(
					"otel: trusts %s because it sets no certificate. This implicit certificate is deprecated and will be removed: add 'otel.exporter.otlp.metrics.certificate: %s' under otel: in metricshub.yaml."
						.formatted(realPath, realPath)
				),
				warnings
			);

			// Explicit, over http:// or without the file: nothing to migrate
			warnings.clear();
			OtelConfigHelper.getSecurityFilePath(
				TEST_SECURITY_PATH,
				DEFAULT_OTEL_CRT_FILENAME,
				implicit,
				HTTPS_GRPC_ENDPOINT
			);
			OtelConfigHelper.getSecurityFilePath(TEST_SECURITY_PATH, DEFAULT_OTEL_CRT_FILENAME, null, HTTP_GRPC_ENDPOINT);
			OtelConfigHelper.getSecurityFilePath(TEST_SECURITY_PATH, UUID.randomUUID().toString(), null, HTTPS_GRPC_ENDPOINT);
			assertEquals(List.of(), warnings);
		} finally {
			context.getConfiguration().removeLogger(OtelConfigHelper.class.getName());
			context.updateLoggers();
			appender.stop();
		}
	}

	@Test
	void testBuildOtelConfiguration() {
		assertDoesNotThrow(() -> OtelConfigHelper.buildOtelConfiguration(new AgentConfig()));
	}

	@Test
	void testBuildOtelConfigurationHeaders() {
		TestHelper.configureGlobalLogger();
		{
			final Map<String, String> otelConfig = OtelConfigHelper.buildOtelConfiguration(AgentConfig.empty());
			assertFalse(otelConfig.containsKey(OTEL_EXPORTER_OTLP_HEADERS_PROPERTY));
		}

		{
			final AgentConfig agentConfig = AgentConfig.builder()
				.otelConfig(OtelConfigConstants.DEFAULT_CONFIGURATION)
				.build();
			final Map<String, String> otelConfig = OtelConfigHelper.buildOtelConfiguration(agentConfig);
			final Map<String, String> expectedConfig = new HashMap<>();
			expectedConfig.putAll(OtelConfigConstants.DEFAULT_CONFIGURATION);
			expectedConfig.put(
				OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_POOL_SIZE,
				String.valueOf(agentConfig.getJobPoolSize())
			);

			assertEquals(expectedConfig, otelConfig);
		}
	}
}
