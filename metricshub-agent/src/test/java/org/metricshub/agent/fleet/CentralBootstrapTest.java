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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.metricshub.agent.config.CentralConfig;
import org.metricshub.engine.common.helpers.JsonHelper;

class CentralBootstrapTest {

	private static final String ISSUER = "https://central.example.com";
	private static final String BOOTSTRAP = """
		{"issuer_url": "https://central.example.com", "opamp_url": "https://central.example.com/v1/opamp",
		 "tunnel_url": "wss://central.example.com/ws/agent", "metrics_url": "https://central.example.com/v1/metrics"}""";
	private static final ObjectMapper YAML = JsonHelper.buildYamlMapper();

	@TempDir
	Path directory;

	/**
	 * Applies the security directory to a configuration.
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

	private void files(final String files) throws IOException {
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		if (!files.equals("none") && !files.equals("bootstrap")) {
			store.beginAttempt("a5ccfb10-f1fa-4ae9-803d-32bd1b74b49d", "proof".getBytes(StandardCharsets.US_ASCII));
		}
		if (files.startsWith("ready")) {
			store.complete("0192a6f4-7c1e-7b3a-9f20-4d5e6a7b8c91", "secret".toCharArray());
		}
		if (files.endsWith("bootstrap")) {
			Files.writeString(directory.resolve(AgentCredentialStore.BOOTSTRAP_FILENAME), BOOTSTRAP);
		}
	}

	@ParameterizedTest
	@CsvSource(
		delimiter = '|',
		value = {
			"none             | ''                                 | false | false",
			"none             | 'central:\n  attributes:\n    site: lab' | false | false",
			"none             | 'central:\n  enabled: true'         | true  | false",
			"none             | 'central:\n  enabled: false'        | false | false",
			"ready+bootstrap  | ''                                 | true  | true",
			"ready+bootstrap  | 'central:\n  attributes:\n    site: lab' | true  | true",
			"ready+bootstrap  | 'central:\n  enabled: true'         | true  | true",
			"ready+bootstrap  | 'central:\n  enabled: false'        | false | false",
			"ready            | ''                                 | false | false",
			"ready            | 'central:\n  enabled: true'         | true  | false",
			"ready            | 'central:\n  enabled: false'        | false | false",
			"pending          | ''                                 | false | false",
			"pending          | 'central:\n  enabled: true'         | true  | false",
			"bootstrap        | ''                                 | false | false",
			"bootstrap        | 'central:\n  enabled: true'         | true  | false",
			"ready+bootstrap  | 'central:\n  issuerUrl: https://yaml.example.com' | true  | true",
			"none             | 'central:\n  enabled: true\n  issuerUrl: https://yaml.example.com' | true  | false" }
	)
	void theActivationShouldFollowTheEnabledKeyThenTheEnrolledIdentity(
		final String files,
		final String yaml,
		final boolean enabled,
		final boolean enrolled
	) throws IOException {
		files(files);

		final CentralConfig central = apply(yaml.replace("\\n", "\n"));

		assertEquals(enabled, central.isEnabled());
		if (enrolled) {
			assertEquals(ISSUER, central.getIssuerUrl(), "the bootstrap's, never the YAML's");
			assertEquals(ISSUER + "/v1/opamp", central.opamp().getEndpoint());
			assertEquals("wss://central.example.com/ws/agent", central.tunnel().getEndpoint());
		} else {
			assertNull(central.getIssuerUrl());
			assertNull(central.opamp().getEndpoint());
			assertNull(central.tunnel().getEndpoint());
		}
	}

	@Test
	void theYamlShouldWinOverTheBootstrap() throws IOException {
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

		final JsonNode off = YAML.readTree("central:\n  enabled: false");
		assertNull(
			CentralBootstrap.apply(
				YAML.treeToValue(off.get("central"), CentralConfig.class),
				off,
				new AgentCredentialStore(directory)
			)
		);
	}

	@Test
	void anInvalidBootstrapShouldRefuseTheStartupNamingTheFile() throws IOException {
		files("ready");
		Files.writeString(
			directory.resolve(AgentCredentialStore.BOOTSTRAP_FILENAME),
			"{\"issuer_url\": \"" + ISSUER + "\"}"
		);

		final CentralConfigurationException refused = assertThrows(CentralConfigurationException.class, () -> apply(""));

		assertTrue(refused.getMessage().contains(AgentCredentialStore.BOOTSTRAP_FILENAME), refused.getMessage());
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
