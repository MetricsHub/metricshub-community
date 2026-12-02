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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.metricshub.agent.config.CentralConfig;
import org.metricshub.engine.common.helpers.JsonHelper;

class CentralBootstrapTest {

	private static final String ISSUER = "https://central.example.com";
	private static final String KEY = "mh_enr_s3cr3tkey.s3cr3tvalue";
	private static final String BOOTSTRAP = """
		{"issuer_url": "https://central.example.com", "opamp_url": "https://central.example.com/v1/opamp",
		 "tunnel_url": "wss://central.example.com/ws/agent", "metrics_url": "https://central.example.com/v1/metrics"}""";
	private static final ObjectMapper YAML = JsonHelper.buildYamlMapper();

	@TempDir
	Path directory;

	/**
	 * Applies the security files to a configuration.
	 *
	 * @param yaml the merged configuration
	 * @return the effective {@code central} configuration
	 */
	private CentralConfig apply(final String yaml) throws IOException {
		final JsonNode configNode = yaml.isEmpty() ? YAML.createObjectNode() : YAML.readTree(yaml);
		final CentralConfig central = configNode.has("central")
			? YAML.treeToValue(configNode.get("central"), CentralConfig.class)
			: CentralConfig.builder().build();
		CentralBootstrap.apply(central, configNode, new AgentCredentialStore(directory));
		return central;
	}

	private void enrolled() throws IOException {
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		store.beginAttempt("a5ccfb10-f1fa-4ae9-803d-32bd1b74b49d", "proof".getBytes(StandardCharsets.US_ASCII));
		store.complete("0192a6f4-7c1e-7b3a-9f20-4d5e6a7b8c91", "secret".toCharArray());
	}

	private void enrollmentFile(final String content) throws IOException {
		Files.writeString(directory.resolve(AgentCredentialStore.ENROLLMENT_FILENAME), content);
	}

	private void files(final String files) throws IOException {
		switch (files) {
			case "enrollment" ->
				enrollmentFile("{\"issuer_url\": \"" + ISSUER + "/ \", \"enrollment_key\": \"" + KEY + "\"}");
			case "ready+bootstrap" -> {
				enrolled();
				Files.writeString(directory.resolve(AgentCredentialStore.BOOTSTRAP_FILENAME), BOOTSTRAP);
			}
			case "ready" -> enrolled();
			default -> {
				// No file
			}
		}
	}

	@ParameterizedTest
	@CsvSource(
		delimiter = '|',
		value = {
			"none             | ''                                 | false | -      | -",
			"none             | 'central:\n  attributes:\n    site: lab' | false | -      | -",
			"none             | 'central:\n  enabled: true'         | true  | -      | -",
			"none             | 'central:\n  enabled: false'        | false | -      | -",
			"enrollment       | ''                                 | true  | file   | -",
			"enrollment       | 'central:\n  attributes:\n    site: lab' | true  | file   | -",
			"enrollment       | 'central:\n  enabled: true'         | true  | file   | -",
			"enrollment       | 'central:\n  enabled: false'        | false | -      | -",
			"ready+bootstrap  | ''                                 | true  | issuer | bootstrap",
			"ready+bootstrap  | 'central:\n  attributes:\n    site: lab' | true  | issuer | bootstrap",
			"ready+bootstrap  | 'central:\n  enabled: true'         | true  | issuer | bootstrap",
			"ready+bootstrap  | 'central:\n  enabled: false'        | false | -      | -",
			"ready            | ''                                 | false | -      | -",
			"ready            | 'central:\n  enabled: true'         | true  | -      | -",
			"ready            | 'central:\n  enabled: false'        | false | -      | -",
			"none             | 'central:\n  otel:\n    otel.exporter.otlp.metrics.endpoint: https://metrics.example.com/v1' | false | -      | -",
			"enrollment       | 'central:\n  otel:\n    otel.exporter.otlp.metrics.endpoint: https://metrics.example.com/v1' | true  | file   | -",
			"ready+bootstrap  | 'central:\n  otel:\n    otel.exporter.otlp.metrics.endpoint: https://metrics.example.com/v1' | true  | issuer | bootstrap" }
	)
	void theActivationShouldFollowTheEnabledKeyThenTheFiles(
		final String files,
		final String yaml,
		final boolean enabled,
		final String auth,
		final String endpoints
	) throws IOException {
		files(files);

		final CentralConfig central = apply(yaml.replace("\\n", "\n"));

		assertEquals(enabled, central.isEnabled());
		switch (auth) {
			case "file" -> {
				assertEquals(ISSUER, central.getAuth().getIssuerUrl(), "trimmed, without its trailing /");
				assertEquals(KEY, central.getAuth().getEnrollmentKey());
			}
			case "issuer" -> {
				assertEquals(ISSUER, central.getAuth().getIssuerUrl());
				assertNull(central.getAuth().getEnrollmentKey());
			}
			default -> assertNull(central.getAuth());
		}
		if ("bootstrap".equals(endpoints)) {
			assertEquals(ISSUER + "/v1/opamp", central.opamp().getEndpoint());
			assertEquals("wss://central.example.com/ws/agent", central.tunnel().getEndpoint());
		} else {
			assertNull(central.opamp().getEndpoint());
			assertNull(central.tunnel().getEndpoint());
		}
		if (yaml.contains("false") && !"none".equals(files)) {
			assertEquals(
				!"ready".equals(files) && !"ready+bootstrap".equals(files),
				Files.exists(directory.resolve(AgentCredentialStore.ENROLLMENT_FILENAME)),
				"central.enabled: false touches no file"
			);
		}
	}

	@Test
	void theYamlShouldWinOverTheFiles() throws IOException {
		files("enrollment");
		final CentralConfig fromYaml = apply(
			"central:\n  auth:\n    issuerUrl: https://yaml.example.com\n    enrollmentKey: mh_enr_yaml"
		);
		assertEquals("https://yaml.example.com", fromYaml.getAuth().getIssuerUrl());
		assertEquals("mh_enr_yaml", fromYaml.getAuth().getEnrollmentKey());

		Files.delete(directory.resolve(AgentCredentialStore.ENROLLMENT_FILENAME));
		files("ready+bootstrap");
		final CentralConfig url = apply("central:\n  url: https://url.example.com");
		assertEquals("https://url.example.com/v1/opamp", url.opamp().getEndpoint());
		assertEquals("wss://url.example.com/ws/agent", url.tunnel().getEndpoint());
		final JsonNode withUrl = YAML.readTree("central:\n  url: https://url.example.com");
		assertEquals(
			ISSUER + "/v1/metrics",
			CentralBootstrap.apply(
				YAML.treeToValue(withUrl.get("central"), CentralConfig.class),
				withUrl,
				new AgentCredentialStore(directory)
			).metricsUrl(),
			"central.url says nothing of the metrics endpoint"
		);

		final CentralConfig endpoint = apply("central:\n  opamp:\n    endpoint: https://opamp.example.com/v1/opamp");
		assertEquals("https://opamp.example.com/v1/opamp", endpoint.opamp().getEndpoint());
		assertEquals("wss://central.example.com/ws/agent", endpoint.tunnel().getEndpoint(), "per channel");

		final CentralConfig otherIssuer = apply("central:\n  auth:\n    issuerUrl: https://other.example.com");
		assertNull(otherIssuer.opamp().getEndpoint(), "another issuer's identity never uses this bootstrap");
		for (final String yaml : List.of(
			"central:\n  auth:\n    issuerUrl: https://other.example.com",
			"central:\n  enabled: false"
		)) {
			final JsonNode node = YAML.readTree(yaml);
			assertNull(
				CentralBootstrap.apply(
					YAML.treeToValue(node.get("central"), CentralConfig.class),
					node,
					new AgentCredentialStore(directory)
				),
				yaml
			);
		}
	}

	@Test
	void anEnrollmentFileNextToAnEnrolledAgentShouldBeDeletedAndNeverUsed() throws IOException {
		files("ready+bootstrap");
		enrollmentFile("{\"issuer_url\": \"https://other.example.com\", \"enrollment_key\": \"" + KEY + "\"}");

		final CentralConfig central = apply("");

		assertFalse(Files.exists(directory.resolve(AgentCredentialStore.ENROLLMENT_FILENAME)));
		assertEquals(ISSUER, central.getAuth().getIssuerUrl());
		assertNull(central.getAuth().getEnrollmentKey());
		assertEquals(
			"0192a6f4-7c1e-7b3a-9f20-4d5e6a7b8c91",
			new AgentCredentialStore(directory).read().agentUid(),
			"the uid is unchanged"
		);
	}

	@Test
	void aByteOrderMarkShouldBeAccepted() throws IOException {
		Files.write(
			directory.resolve(AgentCredentialStore.ENROLLMENT_FILENAME),
			("\uFEFF{\"issuer_url\": \"" + ISSUER + "\", \"enrollment_key\": \"" + KEY + "\"}").getBytes(
				StandardCharsets.UTF_8
			)
		);

		assertEquals(KEY, apply("").getAuth().getEnrollmentKey());
	}

	@ParameterizedTest
	@ValueSource(
		strings = {
			"{\"issuer_url\": \"https://central.example.com\", \"enrollment_key\": \"KEY\", \"site\": \"lab\"}|site",
			"{\"issuer_url\": \"https://central.example.com\"}|enrollment_key",
			"{\"issuer_url\": \"https://central.example.com\", \"enrollment_key\": \" \"}|enrollment_key",
			"{\"issuer_url\": \"https://central.example.com\", \"enrollment_key\": \"KEY\\u0007x\"}|enrollment_key",
			"{\"issuer_url\": \"http://central.example.com\", \"enrollment_key\": \"KEY\"}|issuer_url",
			"{\"issuer_url\": \"https://central.example.com/api\", \"enrollment_key\": \"KEY\"}|issuer_url",
			"{\"enrollment_key\": \"KEY\"|not valid JSON",
			"[\"KEY\"]|JSON object" }
	)
	void anInvalidEnrollmentFileShouldRefuseTheStartupWithoutTheKey(final String testCase) throws IOException {
		final String[] parts = testCase.split("\\|");
		enrollmentFile(parts[0].replace("KEY", KEY));

		final IllegalStateException refused = assertThrows(IllegalStateException.class, () -> apply(""));

		assertTrue(refused.getMessage().contains(AgentCredentialStore.ENROLLMENT_FILENAME), refused.getMessage());
		assertTrue(refused.getMessage().contains(parts[1]), refused.getMessage());
		assertFalse(refused.getMessage().contains("s3cr3t"), refused.getMessage());
	}

	@Test
	void anUnreadableEnrollmentFileShouldRefuseTheStartupWithItsReason() throws IOException {
		// A directory: it exists, and cannot be read
		Files.createDirectory(directory.resolve(AgentCredentialStore.ENROLLMENT_FILENAME));

		final CentralConfigurationException refused = assertThrows(CentralConfigurationException.class, () -> apply(""));

		assertEquals(AgentStatus.INVALID_CONFIGURATION, refused.getReason());
		assertTrue(refused.getMessage().contains(AgentCredentialStore.ENROLLMENT_FILENAME), refused.getMessage());
	}

	@Test
	void noFileShouldCreateNothing() throws IOException {
		final Path security = directory.resolve("security");
		final JsonNode configNode = YAML.createObjectNode();
		final CentralConfig central = CentralConfig.builder().build();

		CentralBootstrap.apply(central, configNode, new AgentCredentialStore(security));

		assertFalse(Files.exists(security));
		assertEquals(CentralConfig.builder().build(), central);
	}
}
