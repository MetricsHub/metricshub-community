package org.metricshub.web.service;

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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.configuration.YamlConfigurationProvider;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.common.helpers.LocalOsHandler;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.web.AgentContextHolder;
import org.metricshub.web.dto.uiconfig.AddHostRequestDto;
import org.metricshub.web.dto.uiconfig.CreateResourceGroupRequestDto;
import org.metricshub.web.dto.uiconfig.UiAgentSettingsDto;
import org.metricshub.web.dto.uiconfig.UiAlertingSystemConfigDto;
import org.metricshub.web.dto.uiconfig.UiConfigSnapshotDto;
import org.metricshub.web.dto.uiconfig.UpdateResourceGroupRequestDto;
import org.mockito.Mockito;
import org.springframework.web.server.ResponseStatusException;

class UiConfigServiceTest {

	@TempDir
	Path tempDir;

	private UiConfigService service;

	@BeforeEach
	void setup() {
		final AgentContext agentContext = Mockito.mock(AgentContext.class, Mockito.RETURNS_DEEP_STUBS);
		when(agentContext.getConfigDirectory()).thenReturn(tempDir);
		when(agentContext.getExtensionManager()).thenReturn(ExtensionManager.builder().build());

		final AgentContextHolder agentContextHolder = mock(AgentContextHolder.class);
		when(agentContextHolder.getAgentContext()).thenReturn(agentContext);

		service = new UiConfigService(
			agentContextHolder,
			mock(UiConnectorCompatibilityService.class),
			new ConnectorStore()
		);
	}

	// -------------------------------------------------------------------------
	// getSnapshot
	// -------------------------------------------------------------------------

	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void testGetAgentHostnameSelectsAgentOperatingSystem(boolean windows) throws Exception {
		try (var os = Mockito.mockStatic(LocalOsHandler.class); var files = Mockito.mockStatic(Files.class)) {
			os.when(LocalOsHandler::isWindows).thenReturn(windows);
			os.when(LocalOsHandler::getOS).thenReturn(Optional.of(windows ? LocalOsHandler.WINDOWS : LocalOsHandler.LINUX));
			files.when(() -> Files.readString(Path.of("/proc/sys/kernel/hostname"))).thenReturn("agent-linux\n");
			final String value = System.getenv(windows ? "COMPUTERNAME" : "HOSTNAME");
			final String fallback = windows ? "localhost" : "agent-linux";
			assertEquals(
				value == null || value.isEmpty() ? fallback : value.isBlank() ? "localhost" : value.trim(),
				service.getAgentHostname()
			);
		}
	}

	@Test
	void testGetSnapshotWhenNoFileReturnsEmptyCollections() {
		final UiConfigSnapshotDto snapshot = service.getSnapshot();

		assertNotNull(snapshot, "Snapshot should never be null");
		assertTrue(snapshot.getResources().isEmpty(), "Resources should be empty when no config file exists");
		assertTrue(snapshot.getResourceGroups().isEmpty(), "Resource groups should be empty when no config file exists");
	}

	@ParameterizedTest
	@CsvSource(
		{
			"metricshub.yaml, COMPUTERNAME, true",
			"metricshub.yaml, HOSTNAME, true",
			"metricshub.yaml, METRICSHUB_TEST_UNSET_HOST_41A793, true",
			"metricshub.yaml, METRICSHUB_TEST_UNSET_HOST_41A793, false",
			"metricshub-ui.yaml, COMPUTERNAME, true",
			"metricshub-ui.yaml, HOSTNAME, true",
			"metricshub-ui.yaml, METRICSHUB_TEST_UNSET_HOST_41A793, true",
			"metricshub-ui.yaml, METRICSHUB_TEST_UNSET_HOST_41A793, false" }
	)
	void testSnapshotResolvesHostnamesWithoutChangingFilesOrOtherFields(
		String filename,
		String variable,
		boolean withDefault
	) throws Exception {
		final String expression = "${env::" + variable + (withDefault ? ":-localhost}" : "}");
		final String yaml = """
			resources:
			  localhost:
			    attributes:
			      host.name: %s
			      custom.attribute: '${env::COMPUTERNAME:-unchanged}'
			      hostname: '${env::COMPUTERNAME:-unchanged}'
			    protocols:
			      winrm:
			        hostname: %s
			        password: '${env::COMPUTERNAME:-unchanged}'
			resourceGroups:
			  local:
			    resources:
			      localhost:
			        attributes:
			          host.name: ['%s', 'remote-host']
			        protocols:
			          winrm:
			            hostname: ['%s', 'remote-protocol']
			""".formatted(expression, expression, expression, expression);
		final Path configFile = tempDir.resolve(filename);
		Files.writeString(configFile, yaml);
		final AgentContext context = mock(AgentContext.class);
		when(context.getConfigDirectory()).thenReturn(tempDir);
		when(context.getExtensionManager()).thenReturn(
			ExtensionManager.builder().withConfigurationProviderExtensions(List.of(new YamlConfigurationProvider())).build()
		);
		final AgentContextHolder holder = mock(AgentContextHolder.class);
		when(holder.getAgentContext()).thenReturn(context);
		final UiConfigService svc = new UiConfigService(
			holder,
			mock(UiConnectorCompatibilityService.class),
			new ConnectorStore()
		);
		final JsonNode snapshot;
		try (
			var os = Mockito.mockStatic(LocalOsHandler.class);
			var files = Mockito.mockStatic(Files.class, Mockito.CALLS_REAL_METHODS)
		) {
			os.when(LocalOsHandler::getOS).thenReturn(Optional.of(LocalOsHandler.LINUX));
			files.when(() -> Files.readString(Path.of("/proc/sys/kernel/hostname"))).thenReturn("agent-linux\n");
			snapshot = JsonHelper.buildYamlMapper().valueToTree(svc.getSnapshot());
		}
		final boolean uiFile = filename.equals("metricshub-ui.yaml");
		final var resource = snapshot.path(uiFile ? "resources" : "externalResources").path("localhost");
		final var grouped = snapshot.path(uiFile ? "resourceGroups" : "externalResourceGroups")
			.path("local")
			.path("resources")
			.path("localhost");
		final String environmentValue = System.getenv(variable);
		final String fallback = variable.equals("HOSTNAME") ? "agent-linux" : withDefault ? "localhost" : expression;
		final String expected = environmentValue == null || environmentValue.isEmpty() ? fallback : environmentValue;
		assertEquals(expected, resource.path("attributes").path("host.name").asText());
		assertEquals(expected, resource.path("protocols").path("winrm").path("hostname").asText());
		assertEquals(expected, grouped.path("attributes").path("host.name").get(0).asText());
		assertEquals("remote-host", grouped.path("attributes").path("host.name").get(1).asText());
		assertEquals(expected, grouped.path("protocols").path("winrm").path("hostname").get(0).asText());
		assertEquals("remote-protocol", grouped.path("protocols").path("winrm").path("hostname").get(1).asText());
		assertEquals(expression, resource.path("originalHostnames").path("hostName").asText());
		assertEquals(expression, resource.path("originalHostnames").path("protocols").path("winrm").asText());
		assertEquals(
			List.of(expression, "remote-host"),
			JsonHelper.buildYamlMapper().convertValue(grouped.path("originalHostnames").path("hostName"), List.class)
		);
		assertEquals(
			List.of(expression, "remote-protocol"),
			JsonHelper.buildYamlMapper()
				.convertValue(grouped.path("originalHostnames").path("protocols").path("winrm"), List.class)
		);
		assertEquals("${env::COMPUTERNAME:-unchanged}", resource.path("attributes").path("custom.attribute").asText());
		assertEquals("${env::COMPUTERNAME:-unchanged}", resource.path("attributes").path("hostname").asText());
		assertEquals("${env::COMPUTERNAME:-unchanged}", resource.path("protocols").path("winrm").path("password").asText());
		assertEquals(yaml, Files.readString(configFile));
	}

	@Test
	void testSnapshotGivesTheHostTypeOfTheAgent() throws Exception {
		Files.writeString(tempDir.resolve("metricshub.yaml"), """
			attributes:
			  host.type: linux
			resources:
			  r1:
			    attributes:
			      host.name: r1
			""");
		final AgentContext agentContext = Mockito.mock(AgentContext.class, Mockito.RETURNS_DEEP_STUBS);
		when(agentContext.getConfigDirectory()).thenReturn(tempDir);
		when(agentContext.getExtensionManager()).thenReturn(
			ExtensionManager.builder().withConfigurationProviderExtensions(List.of(new YamlConfigurationProvider())).build()
		);
		final AgentContextHolder holder = mock(AgentContextHolder.class);
		when(holder.getAgentContext()).thenReturn(agentContext);

		final UiConfigSnapshotDto snapshot = new UiConfigService(
			holder,
			mock(UiConnectorCompatibilityService.class),
			new ConnectorStore()
		).getSnapshot();

		assertEquals("linux", snapshot.getAgentHostType());
		assertNull(service.getSnapshot().getAgentHostType());
	}

	@Test
	void testExternalConfigIsFreshAndExcludesItemsDeletedFromUiYaml() throws Exception {
		// A resource group and a standalone resource defined in another YAML file (not metricshub-ui.yaml).
		Files.writeString(tempDir.resolve("metricshub-other.yaml"), """
			resourceGroups:
			  OtherFileGroup:
			    resources:
			      other-host:
			        attributes:
			          host.name: other-host
			resources:
			  external-host:
			    attributes:
			      host.name: external-host
			""");

		// Wire a context whose extension manager actually reads the YAML files on disk.
		final AgentContext agentContext = Mockito.mock(AgentContext.class, Mockito.RETURNS_DEEP_STUBS);
		when(agentContext.getConfigDirectory()).thenReturn(tempDir);
		when(agentContext.getExtensionManager()).thenReturn(
			ExtensionManager.builder().withConfigurationProviderExtensions(List.of(new YamlConfigurationProvider())).build()
		);
		final AgentContextHolder holder = mock(AgentContextHolder.class);
		when(holder.getAgentContext()).thenReturn(agentContext);
		final UiConfigService svc = new UiConfigService(
			holder,
			mock(UiConnectorCompatibilityService.class),
			new ConnectorStore()
		);

		// A group created through the UI lands in metricshub-ui.yaml and must NOT be flagged as external.
		final CreateResourceGroupRequestDto create = new CreateResourceGroupRequestDto();
		create.setName("UiGroup");
		svc.createResourceGroup(create);

		UiConfigSnapshotDto snapshot = svc.getSnapshot();
		assertTrue(snapshot.getResourceGroups().containsKey("UiGroup"), "UI group should be editable");
		assertFalse(
			snapshot.getExternalResourceGroups().containsKey("UiGroup"),
			"UI group must not be reported as external"
		);
		assertTrue(
			snapshot.getExternalResourceGroups().containsKey("OtherFileGroup"),
			"A group defined only in another YAML file should be external"
		);
		assertTrue(
			snapshot.getExternalResources().containsKey("external-host"),
			"A resource defined only in another YAML file should be external"
		);

		// Deleting the UI group must not resurrect it as an external (read-only) group,
		// even though the running merged config would still contain it until a restart.
		snapshot = svc.deleteResourceGroup("UiGroup");
		assertFalse(
			snapshot.getResourceGroups().containsKey("UiGroup"),
			"Deleted group should be gone from editable groups"
		);
		assertFalse(
			snapshot.getExternalResourceGroups().containsKey("UiGroup"),
			"Deleted UI group must not reappear as an external group"
		);
	}

	// -------------------------------------------------------------------------
	// createResourceGroup
	// -------------------------------------------------------------------------

	@Test
	@SuppressWarnings("unchecked")
	void testCreateResourceGroupPersistsAttributesAndMetrics() {
		final CreateResourceGroupRequestDto request = new CreateResourceGroupRequestDto();
		request.setName("Paris");
		request.setAttributes(Map.of("site", "Paris"));
		request.setMetrics(Map.of("hw.site.carbon_intensity", 230, "hw.site.electricity_cost", 0.12, "hw.site.pue", 1.8));

		final UiConfigSnapshotDto snapshot = service.createResourceGroup(request);

		assertTrue(snapshot.getResourceGroups().containsKey("Paris"), "Snapshot should contain the created group");
		final Map<String, Object> group = (Map<String, Object>) snapshot.getResourceGroups().get("Paris");

		final Map<String, Object> attributes = (Map<String, Object>) group.get("attributes");
		assertNotNull(attributes, "Attributes section should be present");
		assertEquals("Paris", attributes.get("site"), "Attribute 'site' should match");

		final Map<String, Object> metrics = (Map<String, Object>) group.get("metrics");
		assertNotNull(metrics, "Metrics section should be present");
		assertEquals(230, ((Number) metrics.get("hw.site.carbon_intensity")).intValue(), "Carbon intensity should be 230");
		assertEquals(
			0.12,
			((Number) metrics.get("hw.site.electricity_cost")).doubleValue(),
			0.001,
			"Electricity cost should be 0.12"
		);
		assertEquals(1.8, ((Number) metrics.get("hw.site.pue")).doubleValue(), 0.001, "PUE should be 1.8");
	}

	@Test
	@SuppressWarnings("unchecked")
	void testCreateResourceGroupWithDefaultEmptyMetrics() {
		final CreateResourceGroupRequestDto request = new CreateResourceGroupRequestDto();
		request.setName("London");
		request.setAttributes(Map.of("site", "London"));
		// metrics left as default empty map

		final UiConfigSnapshotDto snapshot = service.createResourceGroup(request);

		assertTrue(snapshot.getResourceGroups().containsKey("London"), "Snapshot should contain the created group");
		final Map<String, Object> group = (Map<String, Object>) snapshot.getResourceGroups().get("London");
		final Map<String, Object> metrics = (Map<String, Object>) group.get("metrics");
		assertTrue(metrics == null || metrics.isEmpty(), "Metrics should be absent or empty when none were provided");
	}

	@Test
	@SuppressWarnings("unchecked")
	void testCreateMultipleResourceGroupsAreAllPresent() {
		final CreateResourceGroupRequestDto paris = new CreateResourceGroupRequestDto();
		paris.setName("Paris");
		paris.setMetrics(Map.of("hw.site.carbon_intensity", 230));
		service.createResourceGroup(paris);

		final CreateResourceGroupRequestDto london = new CreateResourceGroupRequestDto();
		london.setName("London");
		london.setMetrics(Map.of("hw.site.carbon_intensity", 215));
		final UiConfigSnapshotDto snapshot = service.createResourceGroup(london);

		assertEquals(2, snapshot.getResourceGroups().size(), "Both groups should be in the snapshot");
		assertTrue(snapshot.getResourceGroups().containsKey("Paris"));
		assertTrue(snapshot.getResourceGroups().containsKey("London"));

		final Map<String, Object> londonGroup = (Map<String, Object>) snapshot.getResourceGroups().get("London");
		final Map<String, Object> londonMetrics = (Map<String, Object>) londonGroup.get("metrics");
		assertEquals(215, ((Number) londonMetrics.get("hw.site.carbon_intensity")).intValue());
	}

	// -------------------------------------------------------------------------
	// updateResourceGroup
	// -------------------------------------------------------------------------

	@Test
	@SuppressWarnings("unchecked")
	void testUpdateResourceGroupReplacesMetrics() {
		final CreateResourceGroupRequestDto create = new CreateResourceGroupRequestDto();
		create.setName("Berlin");
		create.setAttributes(Map.of("site", "Berlin"));
		create.setMetrics(Map.of("hw.site.carbon_intensity", 400));
		service.createResourceGroup(create);

		final UpdateResourceGroupRequestDto update = new UpdateResourceGroupRequestDto();
		update.setName("Berlin");
		update.setAttributes(Map.of("site", "Berlin-Updated"));
		update.setMetrics(Map.of("hw.site.carbon_intensity", 350, "hw.site.pue", 1.5));

		final UiConfigSnapshotDto snapshot = service.updateResourceGroup("Berlin", update);

		final Map<String, Object> group = (Map<String, Object>) snapshot.getResourceGroups().get("Berlin");
		final Map<String, Object> attributes = (Map<String, Object>) group.get("attributes");
		assertEquals("Berlin-Updated", attributes.get("site"), "Updated attribute should be persisted");

		final Map<String, Object> metrics = (Map<String, Object>) group.get("metrics");
		assertNotNull(metrics, "Metrics should be present after update");
		assertEquals(
			350,
			((Number) metrics.get("hw.site.carbon_intensity")).intValue(),
			"Carbon intensity should be updated to 350"
		);
		assertEquals(1.5, ((Number) metrics.get("hw.site.pue")).doubleValue(), 0.001, "PUE should be added by the update");
	}

	@Test
	@SuppressWarnings("unchecked")
	void testUpdateResourceGroupRenamePreservesMetrics() {
		final CreateResourceGroupRequestDto create = new CreateResourceGroupRequestDto();
		create.setName("OldName");
		create.setMetrics(Map.of("hw.site.pue", 2.0));
		service.createResourceGroup(create);

		final UpdateResourceGroupRequestDto update = new UpdateResourceGroupRequestDto();
		update.setName("NewName");
		update.setMetrics(Map.of("hw.site.pue", 2.0));

		final UiConfigSnapshotDto snapshot = service.updateResourceGroup("OldName", update);

		assertFalse(snapshot.getResourceGroups().containsKey("OldName"), "Old name should be gone after rename");
		assertTrue(snapshot.getResourceGroups().containsKey("NewName"), "New name should appear after rename");

		final Map<String, Object> group = (Map<String, Object>) snapshot.getResourceGroups().get("NewName");
		final Map<String, Object> metrics = (Map<String, Object>) group.get("metrics");
		assertEquals(
			2.0,
			((Number) metrics.get("hw.site.pue")).doubleValue(),
			0.001,
			"PUE should be preserved after rename"
		);
	}

	@Test
	void testUpdateResourceGroupNotFoundThrows404() {
		final UpdateResourceGroupRequestDto update = new UpdateResourceGroupRequestDto();
		update.setName("DoesNotExist");

		final ResponseStatusException ex = assertThrows(
			ResponseStatusException.class,
			() -> service.updateResourceGroup("DoesNotExist", update),
			"Updating a missing group should throw ResponseStatusException"
		);
		assertEquals(404, ex.getStatusCode().value(), "HTTP status should be 404 Not Found");
	}

	@Test
	void testUpdateResourceGroupNameConflictThrows409() {
		final CreateResourceGroupRequestDto alpha = new CreateResourceGroupRequestDto();
		alpha.setName("Alpha");
		service.createResourceGroup(alpha);

		final CreateResourceGroupRequestDto beta = new CreateResourceGroupRequestDto();
		beta.setName("Beta");
		service.createResourceGroup(beta);

		// Try to rename Beta → Alpha (conflict)
		final UpdateResourceGroupRequestDto update = new UpdateResourceGroupRequestDto();
		update.setName("Alpha");

		final ResponseStatusException ex = assertThrows(
			ResponseStatusException.class,
			() -> service.updateResourceGroup("Beta", update),
			"Renaming to an existing group name should throw ResponseStatusException"
		);
		assertEquals(409, ex.getStatusCode().value(), "HTTP status should be 409 Conflict");
	}

	// -------------------------------------------------------------------------
	// getResourceDefaults
	// -------------------------------------------------------------------------

	@Test
	void testGetResourceDefaultsHostTypeFromAgentAttributesOverriddenByGroup() throws IOException {
		final AgentContext agentContext = Mockito.mock(AgentContext.class, Mockito.RETURNS_DEEP_STUBS);
		when(agentContext.getConfigDirectory()).thenReturn(tempDir);
		when(agentContext.getExtensionManager()).thenReturn(ExtensionManager.builder().build());
		when(agentContext.getAgentConfig()).thenReturn(
			AgentConfig.builder().attributes(new HashMap<>(Map.of("host.type", "Linux"))).build()
		);
		final AgentContextHolder agentContextHolder = mock(AgentContextHolder.class);
		when(agentContextHolder.getAgentContext()).thenReturn(agentContext);
		final UiConfigService defaultsService = new UiConfigService(
			agentContextHolder,
			mock(UiConnectorCompatibilityService.class),
			new ConnectorStore()
		);
		Files.writeString(tempDir.resolve("metricshub-ui.yaml"), """
			resourceGroups:
			  windows-group:
			    attributes:
			      host.type: win
			  other-group:
			    attributes:
			      site: paris
			  unknown-group:
			    attributes:
			      host.type: toaster
			""");

		assertEquals("linux", defaultsService.getResourceDefaults(null).getHostType());
		assertEquals("windows", defaultsService.getResourceDefaults("windows-group").getHostType());
		assertEquals("linux", defaultsService.getResourceDefaults("other-group").getHostType());
		assertNull(defaultsService.getResourceDefaults("unknown-group").getHostType());
	}

	@Test
	void testGetResourceDefaultsNoHostType() {
		assertNull(service.getResourceDefaults(null).getHostType());
	}

	// -------------------------------------------------------------------------
	// deleteResourceGroup
	// -------------------------------------------------------------------------

	@Test
	void testAnEditKeepsANamedDestinationThatReadsTheEnvironment() throws Exception {
		// Valid once substituted, as at startup: the literal ${env::...} is no protocol
		Files.writeString(tempDir.resolve("metricshub-ui.yaml"), """
			otel/lab:
			  otel.exporter.otlp.metrics.protocol: ${env::METRICSHUB_TEST_UNSET_PROTOCOL:-noop}
			""");
		final CreateResourceGroupRequestDto create = new CreateResourceGroupRequestDto();
		create.setName("Paris");

		assertTrue(service.createResourceGroup(create).getResourceGroups().containsKey("Paris"));
		// Written as it was: substituted for the validation only
		assertTrue(
			Files.readString(tempDir.resolve("metricshub-ui.yaml")).contains("${env::METRICSHUB_TEST_UNSET_PROTOCOL:-noop}")
		);
	}

	@Test
	void testDeleteResourceGroupRemovesItFromSnapshot() {
		final CreateResourceGroupRequestDto create = new CreateResourceGroupRequestDto();
		create.setName("ToDelete");
		create.setMetrics(Map.of("hw.site.pue", 1.8));
		service.createResourceGroup(create);

		final UiConfigSnapshotDto snapshot = service.deleteResourceGroup("ToDelete");

		assertFalse(
			snapshot.getResourceGroups().containsKey("ToDelete"),
			"Deleted group should not appear in the snapshot"
		);
	}

	@Test
	void testDeleteResourceGroupDoesNotAffectOtherGroups() {
		final CreateResourceGroupRequestDto keep = new CreateResourceGroupRequestDto();
		keep.setName("Keep");
		service.createResourceGroup(keep);

		final CreateResourceGroupRequestDto remove = new CreateResourceGroupRequestDto();
		remove.setName("Remove");
		service.createResourceGroup(remove);

		final UiConfigSnapshotDto snapshot = service.deleteResourceGroup("Remove");

		assertTrue(snapshot.getResourceGroups().containsKey("Keep"), "Unrelated group should survive deletion");
		assertFalse(snapshot.getResourceGroups().containsKey("Remove"), "Deleted group should be gone");
	}

	@ParameterizedTest
	@ValueSource(strings = { "ec-win", "localhost", "${env::METRICSHUB_TEST_UNSET_HOST_41A793:-localhost}" })
	void testAddHostPersistsResourceAdvancedFields(String hostname) throws Exception {
		final AddHostRequestDto request = new AddHostRequestDto();
		request.setHostId("server-advanced");
		request.setAttributes(Map.of("host.name", hostname, "host.type", "linux", "site", "Paris"));
		request.setProtocols(Map.of("ping", Map.of("timeout", 5)));
		request.setLoggerLevel("debug");
		request.setCollectPeriod("3m");
		request.setClockOffsetPeriod("0s");
		request.setDiscoveryCycle(15);
		request.setMetrics(Map.of("hw.host.configured", 1.0));
		request.setEnrichments(List.of("site"));
		final UiAlertingSystemConfigDto alerting = new UiAlertingSystemConfigDto();
		alerting.setDisable(true);
		request.setAlertingSystem(alerting);

		final UiConfigSnapshotDto snapshot = service.addHost(request);
		@SuppressWarnings("unchecked")
		final Map<String, Object> host = (Map<String, Object>) snapshot.getResources().get("server-advanced");

		assertNotNull(host, "Host should be present in snapshot");
		assertEquals("debug", host.get("loggerLevel"));
		assertEquals("3m", host.get("collectPeriod"));
		assertEquals("0s", host.get("clockOffsetPeriod"));
		assertEquals(15, host.get("discoveryCycle"));
		assertEquals(1.0, ((Map<?, ?>) host.get("metrics")).get("hw.host.configured"));
		assertEquals(List.of("site"), host.get("enrichments"));
		assertEquals("Paris", ((Map<?, ?>) host.get("attributes")).get("site"));
		assertEquals(true, ((Map<?, ?>) host.get("alertingSystem")).get("disable"));
		final String savedYaml = Files.readString(tempDir.resolve("metricshub-ui.yaml"));
		assertEquals(
			hostname,
			JsonHelper.buildYamlMapper()
				.readTree(savedYaml)
				.path("resources")
				.path("server-advanced")
				.path("attributes")
				.path("host.name")
				.asText()
		);
		assertFalse(savedYaml.contains("originalHostnames"));
		if (!hostname.contains("${env::")) {
			assertFalse(host.containsKey("originalHostnames"));
		}
	}

	/** A blank period is not written: the resource or the group then inherits it (#2001). */
	@ParameterizedTest
	@ValueSource(strings = { "-5", "0", "0s", "500ms" })
	void testCollectPeriodBelowOneSecondIsRefused(final String period) {
		final AddHostRequestDto host = new AddHostRequestDto();
		host.setHostId("server");
		host.setCollectPeriod(period);
		assertRefused("resources.server.collectPeriod", () -> service.addHost(host));

		host.setResourceGroup("Paris");
		assertRefused("resourceGroups.Paris.resources.server.collectPeriod", () -> service.addHost(host));

		final CreateResourceGroupRequestDto group = new CreateResourceGroupRequestDto();
		group.setName("Paris");
		group.setCollectPeriod(period);
		assertRefused("resourceGroups.Paris.collectPeriod", () -> service.createResourceGroup(group));

		assertFalse(Files.exists(tempDir.resolve("metricshub-ui.yaml")), "Nothing written");
	}

	/** Periods saved before they were refused can be corrected one by one, and do not prevent another edit (#2001). */
	@Test
	void testCollectPeriodsAlreadyBelowOneSecondCanBeCorrected() throws Exception {
		Files.writeString(tempDir.resolve("metricshub-ui.yaml"), """
			resources:
			  first:
			    collectPeriod: 0s
			  second:
			    collectPeriod: 0s
			""");
		final AddHostRequestDto host = new AddHostRequestDto();
		host.setHostId("first");
		host.setCollectPeriod("500ms");
		assertRefused("resources.first.collectPeriod", () -> service.addHost(host));
		host.setCollectPeriod("2m");
		service.addHost(host);
		service.deleteTopLevelHost("second");
		assertEquals(Set.of("first"), service.getSnapshot().getResources().keySet());

		host.setCollectPeriod("0s");
		assertRefused("resources.first.collectPeriod", () -> service.addHost(host));
	}

	/**
	 * @param named what the message names
	 * @param edit  an edit refused as the user's error
	 */
	private static void assertRefused(final String named, final Executable edit) {
		final ResponseStatusException refused = assertThrows(ResponseStatusException.class, edit);
		assertEquals(400, refused.getStatusCode().value());
		assertTrue(refused.getReason().contains(" " + named + " "), refused.getReason());
	}

	@Test
	void testAddHostPersistsExplicitFalseAndOmitsUnspecifiedBooleans() {
		final AddHostRequestDto request = new AddHostRequestDto();
		request.setHostId("server-booleans");
		request.setAttributes(Map.of("host.name", "server-booleans", "host.type", "linux"));
		request.setProtocols(Map.of("ping", Map.of("timeout", 5)));
		request.setSequential(false);
		request.setEnableSelfMonitoring(false);

		final UiConfigSnapshotDto snapshot = service.addHost(request);
		@SuppressWarnings("unchecked")
		final Map<String, Object> host = (Map<String, Object>) snapshot.getResources().get("server-booleans");

		assertNotNull(host, "Host should be present in snapshot");
		assertEquals(false, host.get("sequential"), "Explicit sequential=false should be persisted");
		assertEquals(false, host.get("enableSelfMonitoring"), "Explicit enableSelfMonitoring=false should be persisted");
		assertFalse(host.containsKey("logFileSourceDetails"), "Unspecified boolean should stay absent");
		assertFalse(host.containsKey("resolveHostnameToFqdn"), "Unspecified boolean should stay absent");
	}

	@Test
	void testAddHostSucceedsWhileConfigFileIsHeldOpenByAReader() throws Exception {
		// Seed the configuration file so the save below must replace an existing target.
		final AddHostRequestDto first = new AddHostRequestDto();
		first.setHostId("server-1");
		first.setAttributes(Map.of("host.name", "server-1", "host.type", "linux"));
		first.setProtocols(Map.of("ping", Map.of("timeout", 5)));
		service.addHost(first);

		// Simulate the configuration watcher re-reading the file during the save: on
		// Windows an open read handle blocks the file replacement until it is closed.
		final Path uiConfig = tempDir.resolve("metricshub-ui.yaml");
		final FileChannel reader = FileChannel.open(uiConfig, StandardOpenOption.READ);
		final Thread releaser = new Thread(() -> {
			try {
				Thread.sleep(400L);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} finally {
				try {
					reader.close();
				} catch (IOException ignored) {
					// nothing to release
				}
			}
		});
		releaser.start();

		try {
			final AddHostRequestDto second = new AddHostRequestDto();
			second.setHostId("server-2");
			second.setAttributes(Map.of("host.name", "server-2", "host.type", "linux"));
			second.setProtocols(Map.of("ping", Map.of("timeout", 5)));

			final UiConfigSnapshotDto snapshot = service.addHost(second);

			assertTrue(snapshot.getResources().containsKey("server-1"), "Existing host should survive the save");
			assertTrue(snapshot.getResources().containsKey("server-2"), "New host should be persisted");
		} finally {
			releaser.join();
		}

		try (Stream<Path> files = Files.list(tempDir)) {
			assertTrue(
				files.noneMatch(path -> path.getFileName().toString().endsWith(".tmp")),
				"No orphaned temporary file should remain after the save"
			);
		}
	}

	// -------------------------------------------------------------------------
	// agent settings
	// -------------------------------------------------------------------------

	@Test
	void testUpdateAgentSettingsWritesUiYamlAndReportsInheritedValues() throws Exception {
		Files.writeString(tempDir.resolve("metricshub.yaml"), """
			loggerLevel: info
			collectPeriod: 1m
			jobTimeout: ${env::MH_UI_CONFIG_TEST_UNSET_VARIABLE:-90}
			enrichments: [bmchelix]
			""");
		final AgentContext agentContext = Mockito.mock(AgentContext.class, Mockito.RETURNS_DEEP_STUBS);
		when(agentContext.getConfigDirectory()).thenReturn(tempDir);
		when(agentContext.getExtensionManager()).thenReturn(
			ExtensionManager.builder().withConfigurationProviderExtensions(List.of(new YamlConfigurationProvider())).build()
		);
		final AgentContextHolder holder = mock(AgentContextHolder.class);
		when(holder.getAgentContext()).thenReturn(agentContext);
		final UiConfigService svc = new UiConfigService(
			holder,
			mock(UiConnectorCompatibilityService.class),
			new ConnectorStore()
		);
		final CreateResourceGroupRequestDto group = new CreateResourceGroupRequestDto();
		group.setName("Paris");
		svc.createResourceGroup(group);

		// Nothing in metricshub-ui.yaml yet: the other file and the defaults apply.
		UiAgentSettingsDto result = svc.getAgentSettings();
		assertTrue(result.getSettings().isEmpty());
		assertEquals("info", result.getInherited().get("loggerLevel"));
		assertEquals(60, ((Number) result.getInherited().get("collectPeriod")).intValue());
		assertEquals(90, ((Number) result.getInherited().get("jobTimeout")).intValue(), "Environment variables resolved");
		assertEquals(List.of("bmchelix"), result.getInherited().get("enrichments"));
		assertEquals("suppressZeros", result.getInherited().get("stateSetCompression"));
		assertEquals(20, ((Number) result.getInherited().get("jobPoolSize")).intValue());
		assertEquals(false, result.getInherited().get("logFileSourceDetails"));
		assertFalse(result.getInherited().containsKey("patchDirectory"), "No patch directory by default");

		result = svc.updateAgentSettings(
			Map.of(
				"loggerLevel",
				"debug",
				"attributes",
				Map.of("site", "Paris"),
				"alertingSystemConfig",
				Map.of("disable", true),
				"outputDirectory",
				"  ",
				"patchDirectory",
				"/opt/patches",
				"enrichments",
				List.of(),
				"monitorFilters",
				List.of(),
				"jobPoolSize",
				8
			)
		);
		assertEquals(List.of(), result.getSettings().get("monitorFilters"), "An empty list clears the inherited filters");
		assertEquals(8, ((Number) result.getSettings().get("jobPoolSize")).intValue());
		assertEquals("debug", result.getSettings().get("loggerLevel"));
		assertEquals(Map.of("site", "Paris"), result.getSettings().get("attributes"));
		assertFalse(result.getSettings().containsKey("outputDirectory"), "Blank values are not written");
		assertEquals(List.of(), result.getSettings().get("enrichments"), "An empty list clears the inherited enrichments");
		assertFalse(result.getInherited().containsKey("patchDirectory"), "Set in metricshub-ui.yaml only");
		assertEquals("info", result.getInherited().get("loggerLevel"), "Inherited values ignore metricshub-ui.yaml");
		assertTrue(svc.getSnapshot().getResourceGroups().containsKey("Paris"), "Resource groups are kept");

		// Clearing a setting removes it, so the other file applies again.
		result = svc.updateAgentSettings(Map.of());
		assertTrue(result.getSettings().isEmpty());
		assertEquals("info", result.getInherited().get("loggerLevel"));
		assertTrue(svc.getSnapshot().getResourceGroups().containsKey("Paris"));

		final ResponseStatusException e = assertThrows(
			ResponseStatusException.class,
			() -> svc.updateAgentSettings(Map.of("resources", Map.of()))
		);
		assertEquals(400, e.getStatusCode().value());

		// The scheduler refuses a pool size below 1: nothing is written.
		final ResponseStatusException poolSize = assertThrows(
			ResponseStatusException.class,
			() -> svc.updateAgentSettings(Map.of("jobPoolSize", 0))
		);
		assertEquals(400, poolSize.getStatusCode().value());
		for (final String key : List.of("collectPeriod", "jobTimeout", "discoveryCycle")) {
			final ResponseStatusException invalid = assertThrows(
				ResponseStatusException.class,
				() -> svc.updateAgentSettings(Map.of(key, 0))
			);
			assertEquals(400, invalid.getStatusCode().value(), key);
		}
		assertTrue(svc.getAgentSettings().getSettings().isEmpty());

		// An environment-backed value is validated resolved, and written as is.
		result = svc.updateAgentSettings(Map.of("enableSelfMonitoring", "${env::MH_UI_CONFIG_TEST_UNSET_VARIABLE:-true}"));
		assertEquals("${env::MH_UI_CONFIG_TEST_UNSET_VARIABLE:-true}", result.getSettings().get("enableSelfMonitoring"));

		// A typo in a duration is refused as the user's error, not reported as a failure to write the file.
		final ResponseStatusException duration = assertThrows(
			ResponseStatusException.class,
			() -> svc.updateAgentSettings(Map.of("collectPeriod", "abc"))
		);
		assertEquals(400, duration.getStatusCode().value());
		assertTrue(duration.getReason().contains("Not valid duration: abc"), duration.getReason());
		assertEquals(
			"${env::MH_UI_CONFIG_TEST_UNSET_VARIABLE:-true}",
			svc.getAgentSettings().getSettings().get("enableSelfMonitoring"),
			"Nothing written"
		);
	}
}
