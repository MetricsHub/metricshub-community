package org.metricshub.web.service;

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.deserialization.DeserializationFailure;
import org.metricshub.agent.deserialization.TrackingDeserializationProblemHandler;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.web.AgentContextHolder;

/**
 * Unit tests for {@link ConfigurationFilesService#validate(String, String)} covering different
 * error paths.
 */
class ConfigurationFilesServiceValidateTest {

	/**
	 * Create a new {@link ConfigurationFilesService} instance backed by the provided context.
	 *
	 * @param agentContext context supplying configuration directories and extensions
	 * @return configured service instance
	 */
	private ConfigurationFilesService newService(AgentContext agentContext) {
		return new ConfigurationFilesService(new AgentContextHolder(agentContext));
	}

	/**
	 * Ensures that the {@link TrackingDeserializationProblemHandler} records non-fatal Jackson
	 * issues and that they are surfaced through the validation response.
	 */
	@Test
	void validateShouldCollectProblemHandlerErrors(@TempDir Path tempDir) throws Exception {
		AgentContext agentContext = new LightweightAgentContext(tempDir);
		ConfigurationFilesService service = newService(agentContext);

		String yaml = "jobPoolSize: invalid";
		ConfigurationFilesService.Validation validation = service.validate(yaml, "test.yaml");

		assertFalse(validation.isValid(), "Validation should fail for invalid numeric value");
		assertEquals("test.yaml", validation.getFileName());
		assertTrue(
			validation.getErrors()
				.stream()
				.anyMatch(error -> error.getMessage() != null && error.getMessage().contains("Weird string value for type")),
			"Tracking handler should record the weird string value"
		);
		assertTrue(
			validation.getErrors().stream().allMatch(error -> error.getLine() != null && error.getLine() >= 1),
			"All errors should provide a line number"
		);
	}

	/**
	 * Ensures that a {@link com.fasterxml.jackson.core.JsonProcessingException} enriches the
	 * {@link DeserializationFailure} with user-friendly error messages.
	 */
	@Test
	void validateShouldEnrichErrorsFromJsonProcessingException(@TempDir Path tempDir) throws Exception {
		AgentContext agentContext = new LightweightAgentContext(tempDir);
		ConfigurationFilesService service = newService(agentContext);

		String yaml = "jobPoolSize: [1, 2"; // missing closing bracket
		ConfigurationFilesService.Validation validation = service.validate(yaml, "broken.yaml");

		assertFalse(validation.isValid(), "Validation should fail for malformed YAML");
		assertEquals("broken.yaml", validation.getFileName());
		assertTrue(
			validation.getErrors().stream().anyMatch(error -> error.getMessage() != null && !error.getMessage().isBlank()),
			"JsonProcessingException should enrich the failure with at least one message"
		);
	}

	/**
	 * A file is checked alone: an {@code otel/<id>} block that cannot be right whatever the other files hold fails it, the
	 * message naming the block and the key.
	 */
	@ParameterizedTest
	@CsvSource(
		delimiter = '|',
		value = {
			"'otel/bad id:\n  otel.exporter.otlp.metrics.protocol: grpc' | otel/bad id",
			"'otel/lab: x'                                                  | otel/lab must hold",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpont: http://x'   | otel/lab.otel.exporter.otlp.metrics.endpont",
			"'otel/lab:\n  otel.exporter.otlp.metrics.protocol: http/json' | otel/lab.otel.exporter.otlp.metrics.protocol",
			"'otel/lab:\n  otel.exporter.otlp.metrics.endpoint: http://bad host:4317' | otel/lab.otel.exporter.otlp.metrics.endpoint",
			"'otel/lab:\n  otel.exporter.otlp.metrics.protocol: ${env::METRICSHUB_TEST_UNSET_PROTOCOL:-secret-value}' | otel/lab.otel.exporter.otlp.metrics.protocol" }
	)
	void validateShouldReportAnOtelDestinationThatCannotBeRight(
		final String yaml,
		final String named,
		@TempDir Path tempDir
	) throws Exception {
		final ConfigurationFilesService.Validation validation = newService(new LightweightAgentContext(tempDir)).validate(
			yaml.replace("\\n", "\n"),
			"otel.yaml"
		);

		assertFalse(validation.isValid());
		assertTrue(
			validation.getErrors().stream().anyMatch(error -> error.getMessage().contains(named)),
			validation.getErrors().toString()
		);
		// Never the value, which may come from an environment variable the file does not show
		assertFalse(validation.toString().contains("secret-value"), validation.toString());
	}

	/**
	 * The file is validated as written: its {@code ${env::...}} values are substituted as at startup, value by value,
	 * before they are checked; a value YAML would read as a list once substituted stays the value.
	 */
	@Test
	void validateShouldSubstituteTheEnvironmentInAnOtelDestination(@TempDir Path tempDir) throws Exception {
		final String yaml = """
			otel/lab:
			  otel.exporter.otlp.metrics.protocol: ${env::METRICSHUB_TEST_UNSET_PROTOCOL:-http/protobuf}
			  otel.exporter.otlp.metrics.endpoint: ${env::METRICSHUB_TEST_UNSET_ENDPOINT:-[::1]:4318}
			  otel.exporter.otlp.metrics.timeout: ${env::METRICSHUB_TEST_UNSET_TIMEOUT:-5s}
			""";

		final ConfigurationFilesService.Validation validation = newService(new LightweightAgentContext(tempDir)).validate(
			yaml,
			"otel.yaml"
		);

		assertTrue(validation.isValid(), String.valueOf(validation.getErrors()));
	}

	/**
	 * Outside an {@code otel/<id>} block, the file is read as written: an error never shows an environment variable's
	 * value to whoever validates a file.
	 */
	@Test
	void validateShouldNeverShowAnEnvironmentVariableValue(@TempDir Path tempDir) throws Exception {
		// Any variable of this environment short enough to be quoted by an error, and long enough not to be a coincidence
		final var variable = System.getenv()
			.entrySet()
			.stream()
			.filter(
				entry -> entry.getKey().matches("[A-Za-z0-9_]+") &&
					entry.getValue().trim().length() >= 6 &&
					entry.getValue().length() <= 100
			)
			.findFirst();
		assumeTrue(variable.isPresent());

		final ConfigurationFilesService.Validation validation = newService(new LightweightAgentContext(tempDir)).validate(
			"jobPoolSize: ${env::%s}".formatted(variable.get().getKey()),
			"pool.yaml"
		);

		assertFalse(validation.isValid());
		assertFalse(validation.toString().contains(variable.get().getValue()), validation.toString());
	}

	/**
	 * The validation stays strict (#1852): monitors of a resource that break the strict content types make the file
	 * invalid, the error naming the resource and the finding, while the agent would start without them.
	 */
	@Test
	void validateShouldRejectResourceMonitorsThatBreakTheContentTypes(@TempDir Path tempDir) throws Exception {
		final String yaml = """
			resources:
			  power-cooling:
			    attributes:
			      host.name: e01
			      host.type: other
			    monitors:
			      power_cooling:
			        simple:
			          sources:
			            PowerCooling:
			              type: snmpGet
			              oid: 1.3.6.1.4.1.534.6.6.7.6.5.1.4.0.9
			          mapping:
			            source: ${source::PowerCooling}
			            attributes:
			              id: power-cooling-prod
			            metrics:
			              cooling.power: $1
			""";

		final ConfigurationFilesService.Validation validation = newService(new LightweightAgentContext(tempDir)).validate(
			yaml,
			"probe.yaml"
		);

		assertFalse(validation.isValid());
		assertTrue(
			validation.getErrors()
				.stream()
				.anyMatch(
					error -> error.getMessage().contains("power-cooling") && error.getMessage().contains("TEXT_FEEDS_TABLE")
				),
			validation.getErrors().toString()
		);
	}

	/** A collect period below one second is reported wherever it is, each one named (#2001). */
	@ParameterizedTest
	@ValueSource(strings = { "-5", "0", "0s", "500ms", "''" })
	void validateShouldReportTheCollectPeriodsBelowOneSecond(final String period, @TempDir Path tempDir)
		throws Exception {
		final String yaml = """
			collectPeriod: %1$s
			resources:
			  refused:
			    collectPeriod: %1$s
			    attributes:
			      host.name: [ server-1, server-2 ]
			  valid:
			    collectPeriod: 1s
			    clockOffsetPeriod: 0
			  empty:
			resourceGroups:
			  group:
			    collectPeriod: %1$s
			    resources:
			      refused:
			        collectPeriod: %1$s
			      inherits: {}
			  empty:
			""".formatted(period);

		final ConfigurationFilesService.Validation validation = newService(new LightweightAgentContext(tempDir)).validate(
			yaml,
			"periods.yaml"
		);

		assertFalse(validation.isValid());
		final String value = "'" + period.replace("'", "") + "'.";
		assertEquals(
			Set.of(
				"collectPeriod must be a duration of at least one second, not " + value,
				"resources.refused.collectPeriod must be a duration of at least one second, not " + value,
				"resourceGroups.group.collectPeriod must be a duration of at least one second, not " + value,
				"resourceGroups.group.resources.refused.collectPeriod must be a duration of at least one second, not " + value
			),
			validation.getErrors().stream().map(DeserializationFailure.Error::getMessage).collect(Collectors.toSet())
		);
	}

	/** A file without a bad period stays valid, whatever it leaves out. */
	@ParameterizedTest
	@ValueSource(
		strings = { "null", "---", "resources:", "resourceGroups:", "resources:\n  empty:", "resourceGroups:\n  empty:" }
	)
	void validateShouldAcceptAFileWithoutCollectPeriod(final String yaml, @TempDir Path tempDir) throws Exception {
		final ConfigurationFilesService.Validation validation = newService(new LightweightAgentContext(tempDir)).validate(
			yaml,
			"empty.yaml"
		);

		assertTrue(validation.isValid(), String.valueOf(validation.getErrors()));
	}

	/**
	 * Ensures that generic exceptions are captured and converted into validation errors instead
	 * of bubbling up to the caller.
	 */
	@Test
	void validateShouldHandleGenericExceptions(@TempDir Path tempDir) throws Exception {
		AgentContext agentContext = new ThrowingAgentContext(tempDir);
		ConfigurationFilesService service = newService(agentContext);

		ConfigurationFilesService.Validation validation = service.validate("jobPoolSize: 5", "boom.yaml");

		assertFalse(validation.isValid(), "Validation should fail when a runtime exception is raised");
		assertEquals("boom.yaml", validation.getFileName());
		assertTrue(
			validation.getErrors()
				.stream()
				.anyMatch(error -> error.getMessage() != null && error.getMessage().contains("boom")),
			"Failure should contain the propagated exception message"
		);
	}

	/**
	 * Lightweight {@link AgentContext} implementation exposing the temporary directory for
	 * configuration access.
	 */
	private static class LightweightAgentContext extends AgentContext {

		LightweightAgentContext(Path configDir) throws IOException {
			super(configDir.toString(), ExtensionManager.empty());
		}

		@Override
		public void build(String alternateConfigDirectory, boolean createConnectorStore) throws IOException {
			setConfigDirectory(Path.of(alternateConfigDirectory));
		}
	}

	/**
	 * {@link AgentContext} variant that throws an {@link IllegalStateException} when the
	 * extension manager is accessed to simulate unexpected runtime issues.
	 */
	private static class ThrowingAgentContext extends AgentContext {

		ThrowingAgentContext(Path configDir) throws IOException {
			super(configDir.toString(), ExtensionManager.empty());
		}

		@Override
		public void build(String alternateConfigDirectory, boolean createConnectorStore) throws IOException {
			setConfigDirectory(Path.of(alternateConfigDirectory));
		}

		@Override
		public ExtensionManager getExtensionManager() {
			throw new IllegalStateException("boom");
		}
	}
}
