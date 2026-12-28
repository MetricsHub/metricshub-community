package org.metricshub.agent.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.agent.helper.ConfigHelper.TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY;
import static org.metricshub.agent.opentelemetry.OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL;
import static org.metricshub.agent.service.scheduling.ResourceGroupScheduling.METRICSHUB_RESOURCE_GROUP_KEY_FORMAT;
import static org.metricshub.agent.service.scheduling.ResourceScheduling.METRICSHUB_RESOURCE_KEY_FORMAT;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.config.AlertingSystemConfig;
import org.metricshub.agent.config.CentralConfig;
import org.metricshub.agent.config.CentralMetricsConfig;
import org.metricshub.agent.config.OpAmpConfig;
import org.metricshub.agent.config.ResourceConfig;
import org.metricshub.agent.config.ResourceGroupConfig;
import org.metricshub.agent.config.TunnelConfig;
import org.metricshub.agent.config.UpgradeConfig;
import org.metricshub.agent.config.otel.OtelCollectorConfig;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.opentelemetry.MetricsExporter;
import org.metricshub.agent.opentelemetry.client.NoopClient;
import org.metricshub.configuration.YamlConfigurationProvider;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.strategy.source.file.FileCursor;
import org.metricshub.engine.telemetry.ConnectorNamespace;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.http.HttpConfiguration;
import org.metricshub.extension.http.HttpExtension;
import org.metricshub.extension.ipmi.IpmiConfiguration;
import org.metricshub.web.mcp.MCPConfigHelper;

class ReloadServiceTest {

	private static String RESOURCES_PATH = "src/test/resources/service/reload/%s";

	private ExtensionManager extensionManager = ExtensionManager.builder()
		.withConfigurationProviderExtensions(List.of(new YamlConfigurationProvider()))
		.build();

	private ReloadService createReloadServiceWithConfigs(AgentConfig oldConfig, AgentConfig newConfig)
		throws IOException {
		TestHelper.configureGlobalLogger();
		final AgentContext oldContext = new AgentContext(RESOURCES_PATH.formatted("default-config"), extensionManager);
		final AgentContext newContext = new AgentContext(RESOURCES_PATH.formatted("default-config"), extensionManager);

		oldContext.setAgentConfig(oldConfig);
		newContext.setAgentConfig(newConfig);
		return ReloadService.builder().withRunningAgentContext(oldContext).withReloadedAgentContext(newContext).build();
	}

	private void shutdownAgents(final ReloadService reloadService) throws InterruptedException {
		final TaskSchedulingService defaultTaskSchedulingService = reloadService.getRunningAgentContext()
			.getTaskSchedulingService();
		final TaskSchedulingService newTaskSchedulingService = reloadService.getReloadedAgentContext()
			.getTaskSchedulingService();

		defaultTaskSchedulingService.getMetricsExporter().shutdown();
		newTaskSchedulingService.getMetricsExporter().shutdown();
	}

	AgentContext loadAgentContext(final String fileName) throws IOException {
		final AgentContext agentContext = new AgentContext(
			RESOURCES_PATH.formatted(fileName),
			ExtensionManager.builder()
				.withConfigurationProviderExtensions(List.of(new YamlConfigurationProvider()))
				.withProtocolExtensions(List.of(new HttpExtension()))
				.build()
		);

		agentContext.setMetricsExporter(MetricsExporter.builder().withClient(new NoopClient()).build());

		return agentContext;
	}

	private String getScheduleResourceName(final String resourceGroupKey, final String resourceKey) {
		return String.format(METRICSHUB_RESOURCE_KEY_FORMAT, resourceGroupKey, resourceKey);
	}

	@Test
	void testCompareResources_sameResources() throws IOException, InterruptedException {
		TestHelper.configureGlobalLogger();
		final AgentContext context = loadAgentContext("default-config");
		final AgentConfig config = context.getAgentConfig();

		assertNotNull(context);
		assertNotNull(config);

		assertNotNull(context);
		assertNotNull(config);

		ReloadService reloadService = createReloadServiceWithConfigs(config, config);
		assertTrue(
			reloadService.compareResources(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY, config.getResources(), config.getResources())
				.isEmpty(),
			"No resources should be scheduled for update"
		);

		assertTrue(
			reloadService.compareResourceGroups(config.getResourceGroups(), config.getResourceGroups())
				.get("paris")
				.isEmpty(),
			"No resources should be scheduled for update"
		);

		shutdownAgents(reloadService);
	}

	@Test
	void testCompareResources_newResource_shouldScheduleCorrectly() throws IOException, InterruptedException {
		TestHelper.configureGlobalLogger();

		// Load initial context (2 top-level + 2 Paris servers)
		final AgentContext defaultContext = loadAgentContext("default-config");

		// Load new context (adds top-level-server-3 and paris-server-3)
		final AgentContext newContext = loadAgentContext("additional-host-config");

		defaultContext.getTaskSchedulingService().start();

		final AgentConfig defaultConfig = defaultContext.getAgentConfig();
		final Map<String, ResourceConfig> defaultTopLevelResources = defaultConfig.getResources();

		final Map<String, Map<String, TelemetryManager>> defaultTelemetryManagers = defaultContext
			.getTaskSchedulingService()
			.getTelemetryManagers();
		final Map<String, ScheduledFuture<?>> defaultSchedules = defaultContext.getTaskSchedulingService().getSchedules();

		newContext.getTaskSchedulingService().start();
		final AgentConfig newConfig = newContext.getAgentConfig();

		// Create the ReloadService
		final ReloadService reloadService = ReloadService.builder()
			.withRunningAgentContext(defaultContext)
			.withReloadedAgentContext(newContext)
			.build();

		// Perform comparisons
		final Map<String, ResourceConfig> scheduledTopLevelResources = reloadService.compareResources(
			TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY,
			defaultTopLevelResources,
			newConfig.getResources()
		);

		final Map<String, Map<String, ResourceConfig>> scheduledGroupResources = reloadService.compareResourceGroups(
			defaultConfig.getResourceGroups(),
			newConfig.getResourceGroups()
		);

		// Combine all into one map and schedule
		final Map<String, Map<String, ResourceConfig>> resourcesToSchedule = new HashMap<>();
		resourcesToSchedule.put(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY, scheduledTopLevelResources);
		resourcesToSchedule.putAll(scheduledGroupResources);

		reloadService.scheduleResources(resourcesToSchedule, Integer.MAX_VALUE);

		// 🔍 Check top-level-server-3 was added
		assertEquals(3, defaultTopLevelResources.size(), "Expected 3 top-level servers");
		assertTrue(defaultTopLevelResources.containsKey("top-level-server-3"));
		assertTrue(defaultTelemetryManagers.get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY).containsKey("top-level-server-3"));
		assertTrue(
			defaultSchedules.containsKey(getScheduleResourceName(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY, "top-level-server-3"))
		);

		// 🔍 Check paris-server-3 was added
		final Map<String, ResourceConfig> parisResources = defaultConfig.getResourceGroups().get("paris").getResources();
		assertEquals(3, parisResources.size(), "Expected 3 Paris servers");
		assertTrue(parisResources.containsKey("paris-server-3"));
		assertTrue(defaultTelemetryManagers.get("paris").containsKey("paris-server-3"));
		assertTrue(defaultSchedules.containsKey(getScheduleResourceName("paris", "paris-server-3")));

		// Stop the services and the exporters
		shutdownAgents(reloadService);
	}

	@Test
	void testReload_newResource_shouldKeepTheJobOfItsGroup() throws IOException {
		TestHelper.configureGlobalLogger();
		try (
			AgentContext runningContext = loadAgentContext("default-config");
			AgentContext newContext = loadAgentContext("additional-host-config")
		) {
			final TaskSchedulingService runningService = runningContext.getTaskSchedulingService();
			runningService.start();
			final String groupJob = METRICSHUB_RESOURCE_GROUP_KEY_FORMAT.formatted("paris");
			final ScheduledFuture<?> before = runningService.getSchedules().get(groupJob);
			assertNotNull(before);

			// Adds paris-server-3 to the group, whose own settings do not change
			assertEquals(
				ReloadService.ReloadResult.LOCAL_ONLY,
				ReloadService.builder()
					.withRunningAgentContext(runningContext)
					.withReloadedAgentContext(newContext)
					.build()
					.reload()
			);

			assertTrue(runningService.getSchedules().containsKey(getScheduleResourceName("paris", "paris-server-3")));
			// Another job here would leave the first one running, with nothing left to cancel it
			assertSame(before, runningService.getSchedules().get(groupJob));
			assertFalse(before.isCancelled());
		}
	}

	@Test
	void testReload_modifiedGroupWithoutResources_shouldScheduleItsJob() throws IOException {
		TestHelper.configureGlobalLogger();
		try (
			AgentContext runningContext = loadAgentContext("default-config");
			AgentContext newContext = loadAgentContext("default-config")
		) {
			// A group may only report its own metrics
			runningContext.getAgentConfig().getResourceGroups().get("paris").setResources(new HashMap<>());
			final ResourceGroupConfig newGroup = newContext.getAgentConfig().getResourceGroups().get("paris");
			newGroup.setResources(new HashMap<>());
			newGroup.setMetrics(Map.of("hw.site.pue", 1.2));

			final TaskSchedulingService runningService = runningContext.getTaskSchedulingService();
			runningService.start();
			final String groupJob = METRICSHUB_RESOURCE_GROUP_KEY_FORMAT.formatted("paris");
			final ScheduledFuture<?> before = runningService.getSchedules().get(groupJob);
			assertNotNull(before);

			assertEquals(
				ReloadService.ReloadResult.LOCAL_ONLY,
				ReloadService.builder()
					.withRunningAgentContext(runningContext)
					.withReloadedAgentContext(newContext)
					.build()
					.reload()
			);

			assertTrue(before.isCancelled());
			final ScheduledFuture<?> after = runningService.getSchedules().get(groupJob);
			assertNotNull(after, "As at startup, a group has a job whatever its resources");
			assertFalse(after.isCancelled());
		}
	}

	@Test
	void testTheJobOfAGroupIsNeverTakenForTheJobOfAResource() {
		assertNotEquals(
			METRICSHUB_RESOURCE_GROUP_KEY_FORMAT.formatted("paris"),
			METRICSHUB_RESOURCE_KEY_FORMAT.formatted("group", "paris")
		);
	}

	@Test
	void testCompareResources_removedResource_shouldCleanupCorrectly() throws IOException, InterruptedException {
		TestHelper.configureGlobalLogger();

		// Load initial context (contains top-level-server-1,2 and paris-server-1,2)
		final AgentContext defaultContext = loadAgentContext("default-config");
		defaultContext.getTaskSchedulingService().start();
		final AgentConfig defaultConfig = defaultContext.getAgentConfig();
		final Map<String, ResourceConfig> defaultTopLevelResources = defaultConfig.getResources();
		final Map<String, Map<String, TelemetryManager>> defaultTelemetryManagers = defaultContext
			.getTaskSchedulingService()
			.getTelemetryManagers();
		final Map<String, ScheduledFuture<?>> defaultSchedules = defaultContext.getTaskSchedulingService().getSchedules();

		// Load new context (with top-level-server-2 and paris-server-2 removed)
		final AgentContext newContext = loadAgentContext("removed-host-config");
		newContext.getTaskSchedulingService().start();
		final AgentConfig newConfig = newContext.getAgentConfig();

		// Prepare ReloadService
		final ReloadService reloadService = ReloadService.builder()
			.withRunningAgentContext(defaultContext)
			.withReloadedAgentContext(newContext)
			.build();

		// Run comparisons
		final Map<String, ResourceConfig> topLevelToSchedule = reloadService.compareResources(
			TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY,
			defaultTopLevelResources,
			newConfig.getResources()
		);
		final Map<String, Map<String, ResourceConfig>> groupToSchedule = reloadService.compareResourceGroups(
			defaultConfig.getResourceGroups(),
			newConfig.getResourceGroups()
		);

		// Schedule remaining resources (this also triggers cleanup of removed resources)
		final Map<String, Map<String, ResourceConfig>> allToSchedule = new HashMap<>();
		allToSchedule.put(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY, topLevelToSchedule);
		allToSchedule.putAll(groupToSchedule);
		reloadService.scheduleResources(allToSchedule, Integer.MAX_VALUE);

		// 🔍 Verify top-level-server-2 was removed
		assertEquals(1, defaultTopLevelResources.size());
		assertFalse(defaultTopLevelResources.containsKey("top-level-server-2"));
		assertFalse(defaultTelemetryManagers.get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY).containsKey("top-level-server-2"));
		assertFalse(
			defaultSchedules.containsKey(getScheduleResourceName(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY, "top-level-server-2"))
		);

		// 🔍 Verify paris-server-2 was removed
		final Map<String, ResourceConfig> parisResources = defaultConfig.getResourceGroups().get("paris").getResources();
		assertEquals(1, parisResources.size());
		assertFalse(parisResources.containsKey("paris-server-2"));
		assertFalse(defaultTelemetryManagers.get("paris").containsKey("paris-server-2"));
		assertFalse(defaultSchedules.containsKey(getScheduleResourceName("paris", "paris-server-2")));

		shutdownAgents(reloadService);
	}

	@Test
	void testCompareResources_updatedResource_shouldRescheduleAndUpdateConfigs() throws IOException,
		InterruptedException {
		TestHelper.configureGlobalLogger();

		// Load default context (with original values for resources)
		final AgentContext defaultContext = loadAgentContext("default-config");
		defaultContext.getTaskSchedulingService().start();
		final AgentConfig defaultConfig = defaultContext.getAgentConfig();
		final Map<String, ResourceConfig> defaultTopLevelResources = defaultConfig.getResources();
		final Map<String, ResourceConfig> defaultParisResources = defaultConfig.getResourceGroups()
			.get("paris")
			.getResources();
		final Map<String, Map<String, TelemetryManager>> defaultTelemetryManagers = defaultContext
			.getTaskSchedulingService()
			.getTelemetryManagers();
		final Map<String, ScheduledFuture<?>> defaultSchedules = defaultContext.getTaskSchedulingService().getSchedules();

		// Load new context with updated resource configs
		final AgentContext newContext = loadAgentContext("updated-host-config");
		newContext.getTaskSchedulingService().start();
		final AgentConfig newConfig = newContext.getAgentConfig();
		final Map<String, ResourceConfig> newTopLevelResources = newConfig.getResources();

		// Get configuration before update
		final HttpConfiguration parisServer2HttpConfigBefore = (HttpConfiguration) defaultParisResources.get(
			"paris-server-2"
		).getProtocols().get("http");

		assertEquals(
			"password",
			String.valueOf(parisServer2HttpConfigBefore.getPassword()),
			"Initial password should match"
		);

		final String hostTypeBefore = defaultTopLevelResources.get("top-level-server-2").getAttributes().get("host.type");

		assertEquals("storage", hostTypeBefore, "Initial host type should be 'storage'");

		// A readFile cursor of the modified resource, to carry over
		final FileCursor cursor = new FileCursor(10, "", "UTF-8", 1, 10, null);
		final ConnectorNamespace previousNamespace = defaultTelemetryManagers.get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY)
			.get("top-level-server-2")
			.getHostProperties()
			.getConnectorNamespace("connector");
		previousNamespace.updateLogFiles("source", files -> files.withCursor("/var/log/app.log", cursor));
		final TelemetryManager reloadedTelemetryManager = newContext.getTaskSchedulingService()
			.getTelemetryManagers()
			.get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY)
			.get("top-level-server-2");

		// Prepare ReloadService
		final ReloadService reloadService = ReloadService.builder()
			.withRunningAgentContext(defaultContext)
			.withReloadedAgentContext(newContext)
			.build();

		// Perform comparison
		final Map<String, ResourceConfig> topLevelToSchedule = reloadService.compareResources(
			TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY,
			defaultTopLevelResources,
			newTopLevelResources
		);
		assertEquals(
			cursor,
			reloadedTelemetryManager.getHostProperties()
				.getConnectorNamespace("connector")
				.getFileCursors("source")
				.get("/var/log/app.log")
		);
		// Shared: a poll of the previous manager still running moves the cursors the new one reads
		final FileCursor moved = new FileCursor(20, "", "UTF-8", 2, 20, null);
		previousNamespace.updateLogFiles("source", files -> files.withCursor("/var/log/app.log", moved));
		assertEquals(
			moved,
			reloadedTelemetryManager.getHostProperties()
				.getConnectorNamespace("connector")
				.getFileCursors("source")
				.get("/var/log/app.log")
		);

		final Map<String, Map<String, ResourceConfig>> groupToSchedule = reloadService.compareResourceGroups(
			defaultConfig.getResourceGroups(),
			newConfig.getResourceGroups()
		);

		// Schedule updates (includes replacing the old configs)
		final Map<String, Map<String, ResourceConfig>> allToSchedule = new HashMap<>();
		allToSchedule.put(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY, topLevelToSchedule);
		allToSchedule.putAll(groupToSchedule);

		reloadService.scheduleResources(allToSchedule, Integer.MAX_VALUE);

		// Verify top-level-server-2 was updated
		assertEquals(2, defaultTopLevelResources.size());
		assertTrue(defaultTopLevelResources.containsKey("top-level-server-2"));

		final String updatedHostType = defaultTopLevelResources.get("top-level-server-2").getAttributes().get("host.type");

		assertEquals("windows", updatedHostType, "host.type should be updated to 'windows'");
		assertTrue(defaultTelemetryManagers.get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY).containsKey("top-level-server-2"));
		assertTrue(
			defaultSchedules.containsKey(getScheduleResourceName(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY, "top-level-server-2"))
		);

		// Verify paris-server-2 was updated
		final Map<String, ResourceConfig> parisResources = defaultConfig.getResourceGroups().get("paris").getResources();
		assertEquals(2, parisResources.size());
		assertTrue(parisResources.containsKey("paris-server-2"));

		final HttpConfiguration parisServer2HttpConfigAfter = (HttpConfiguration) parisResources.get("paris-server-2")
			.getProtocols()
			.get("http");

		assertEquals("password-updated", String.valueOf(parisServer2HttpConfigAfter.getPassword()));
		assertTrue(defaultTelemetryManagers.get("paris").containsKey("paris-server-2"));
		assertTrue(defaultSchedules.containsKey(getScheduleResourceName("paris", "paris-server-2")));

		shutdownAgents(reloadService);
	}

	@Test
	void testCarryOverSourceCursors_protocolHostnameChanged_shouldNotCarryOver() throws IOException {
		TestHelper.configureGlobalLogger();
		final AgentContext defaultContext = loadAgentContext("default-config");
		final AgentContext newContext = loadAgentContext("updated-host-config");
		final TelemetryManager previous = defaultContext.getTaskSchedulingService()
			.getTelemetryManagers()
			.get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY)
			.get("top-level-server-2");
		final TelemetryManager next = newContext.getTaskSchedulingService()
			.getTelemetryManagers()
			.get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY)
			.get("top-level-server-2");
		previous.getHostProperties().getConnectorNamespace("connector").setSourceCursor("source", "sel-10");

		// The resource keeps its hostname, but its HTTP protocol now reaches another host
		((HttpConfiguration) next.getHostConfiguration().getConfigurations().get(HttpConfiguration.class)).setHostname(
			"other-host"
		);

		final ReloadService reloadService = ReloadService.builder()
			.withRunningAgentContext(defaultContext)
			.withReloadedAgentContext(newContext)
			.build();
		reloadService.carryOverSourceCursors(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY, "top-level-server-2");
		assertNull(next.getHostProperties().getConnectorNamespace("connector").getSourceCursor("source"));

		// The same hostnames, but a protocol added: a source may now use it, and reach another host
		((HttpConfiguration) next.getHostConfiguration().getConfigurations().get(HttpConfiguration.class)).setHostname(
			null
		);
		next.getHostConfiguration().getConfigurations().put(IpmiConfiguration.class, new IpmiConfiguration());
		reloadService.carryOverSourceCursors(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY, "top-level-server-2");
		assertNull(next.getHostProperties().getConnectorNamespace("connector").getSourceCursor("source"));

		// The same hosts and protocols: the cursor is carried over
		next.getHostConfiguration().getConfigurations().remove(IpmiConfiguration.class);
		reloadService.carryOverSourceCursors(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY, "top-level-server-2");
		assertEquals("sel-10", next.getHostProperties().getConnectorNamespace("connector").getSourceCursor("source"));
	}

	@Test
	void testCompareResourceGroups_newGroupAdded_shouldScheduleAndRegister() throws IOException, InterruptedException {
		TestHelper.configureGlobalLogger();

		// Load initial context without the 'lyon' group
		final AgentContext defaultContext = loadAgentContext("default-config");
		defaultContext.getTaskSchedulingService().start();
		final AgentConfig defaultConfig = defaultContext.getAgentConfig();
		final Map<String, Map<String, TelemetryManager>> defaultTelemetryManagers = defaultContext
			.getTaskSchedulingService()
			.getTelemetryManagers();
		final Map<String, ScheduledFuture<?>> defaultSchedules = defaultContext.getTaskSchedulingService().getSchedules();

		assertFalse(
			defaultConfig.getResourceGroups().containsKey("lyon"),
			"Initial config should not contain 'lyon' group"
		);

		// Load new context that includes 'lyon' group with lyon-server-1
		final AgentContext newContext = loadAgentContext("additional-group");
		newContext.getTaskSchedulingService().start();
		final AgentConfig newConfig = newContext.getAgentConfig();
		final ResourceGroupConfig newLyonGroup = newConfig.getResourceGroups().get("lyon");

		assertNotNull(newLyonGroup);
		assertTrue(newLyonGroup.getResources().containsKey("lyon-server-1"), "Expected 'lyon-server-1' to exist");

		// Create ReloadService and compare groups
		final ReloadService reloadService = ReloadService.builder()
			.withRunningAgentContext(defaultContext)
			.withReloadedAgentContext(newContext)
			.build();

		final Map<String, Map<String, ResourceConfig>> groupToSchedule = reloadService.compareResourceGroups(
			defaultConfig.getResourceGroups(),
			newConfig.getResourceGroups()
		);

		// Schedule the new group's resources
		reloadService.scheduleResources(groupToSchedule, Integer.MAX_VALUE);

		// Assert group was added to running config
		assertTrue(defaultConfig.getResourceGroups().containsKey("lyon"), "Lyon group should be added");

		// Assert telemetry for lyon group was created
		assertTrue(defaultTelemetryManagers.containsKey("lyon"), "TelemetryManager for 'lyon' group should be present");

		// Assert lyon-server-1 and the group itself are scheduled
		assertTrue(defaultSchedules.containsKey(getScheduleResourceName("lyon", "lyon-server-1")));
		assertTrue(defaultSchedules.containsKey(METRICSHUB_RESOURCE_GROUP_KEY_FORMAT.formatted("lyon")));

		shutdownAgents(reloadService);
	}

	@Test
	void testCompareResourceGroups_existingGroupRemoved_shouldCleanupCorrectly() throws IOException,
		InterruptedException {
		TestHelper.configureGlobalLogger();

		// Load full config with group 'paris'
		final AgentContext defaultContext = loadAgentContext("default-config");
		defaultContext.getTaskSchedulingService().start();
		final AgentConfig defaultConfig = defaultContext.getAgentConfig();
		final Map<String, ResourceConfig> parisResources = defaultConfig.getResourceGroups().get("paris").getResources();
		final Map<String, ScheduledFuture<?>> defaultSchedules = defaultContext.getTaskSchedulingService().getSchedules();
		final Map<String, Map<String, TelemetryManager>> defaultTelemetryManagers = defaultContext
			.getTaskSchedulingService()
			.getTelemetryManagers();

		assertTrue(defaultConfig.getResourceGroups().containsKey("paris"));

		// Load new config with 'paris' group removed
		final AgentContext newContext = loadAgentContext("removed-group");
		newContext.getTaskSchedulingService().start();
		final AgentConfig newConfig = newContext.getAgentConfig();

		assertFalse(newConfig.getResourceGroups().containsKey("paris"));

		// Prepare ReloadService
		final ReloadService reloadService = ReloadService.builder()
			.withRunningAgentContext(defaultContext)
			.withReloadedAgentContext(newContext)
			.build();

		// Compare groups and collect updates
		final Map<String, Map<String, ResourceConfig>> groupToSchedule = reloadService.compareResourceGroups(
			defaultConfig.getResourceGroups(),
			newConfig.getResourceGroups()
		);

		// Apply changes (this triggers resource + telemetry + schedule cleanup)
		reloadService.scheduleResources(groupToSchedule, Integer.MAX_VALUE);

		// Assert group is removed
		assertFalse(
			defaultContext.getAgentConfig().getResourceGroups().containsKey("paris"),
			"Group 'paris' should be removed"
		);
		assertFalse(defaultTelemetryManagers.containsKey("paris"), "Telemetry manager for 'paris' should be removed");
		assertNull(
			defaultSchedules.get(METRICSHUB_RESOURCE_GROUP_KEY_FORMAT.formatted("paris")),
			"Group schedule should be removed"
		);

		parisResources.keySet()
			.forEach(
				id -> assertNull(
					defaultContext.getTaskSchedulingService().getSchedules().get(getScheduleResourceName("paris", id)),
					"Schedule for 'paris' resource %s should be removed".formatted(id)
				)
			);

		shutdownAgents(reloadService);
	}

	@Test
	void testResourceGroupGlobalConfigHasChanged_when_loggerLevel_differs() throws IOException, InterruptedException {
		TestHelper.configureGlobalLogger();

		ResourceGroupConfig oldGroup = ResourceGroupConfig.builder().loggerLevel("INFO").build();

		ResourceGroupConfig newGroup = ResourceGroupConfig.builder().loggerLevel("DEBUG").build();

		ReloadService reloadService = createReloadServiceWithConfigs(
			AgentConfig.builder().otelDestinations(noopOtel()).build(),
			AgentConfig.builder().otelDestinations(noopOtel()).build()
		);

		assertTrue(
			reloadService.resourceGroupGlobalConfigHasChanged(oldGroup, newGroup),
			"Expected change in loggerLevel to be detected"
		);

		shutdownAgents(reloadService);
	}

	@ParameterizedTest(name = "{index} ⇒ field {0} should trigger config change")
	@MethodSource("provideChangedConfigs")
	void testGlobalConfigChangedParameterized(String fieldName, AgentConfig oldConfig, AgentConfig newConfig)
		throws IOException, InterruptedException {
		ReloadService reloadService = createReloadServiceWithConfigs(oldConfig, newConfig);

		assertTrue(
			reloadService.globalConfigurationHasChanged(oldConfig, newConfig),
			"Expected change in field '%s' to be detected".formatted(fieldName)
		);

		shutdownAgents(reloadService);
	}

	private static Stream<Arguments> provideChangedConfigs() {
		return Stream.of(
			Arguments.of(
				"enrichments",
				AgentConfig.builder().otelDestinations(noopOtel()).build(),
				AgentConfig.builder().otelDestinations(noopOtel()).enrichments(List.of("bmchelix")).build()
			),
			Arguments.of(
				"jobPoolSize",
				AgentConfig.builder().otelDestinations(noopOtel()).jobPoolSize(10).build(),
				AgentConfig.builder().otelDestinations(noopOtel()).jobPoolSize(11).build()
			),
			Arguments.of(
				"loggerLevel",
				AgentConfig.builder().otelDestinations(noopOtel()).loggerLevel("INFO").build(),
				AgentConfig.builder().otelDestinations(noopOtel()).loggerLevel("DEBUG").build()
			),
			Arguments.of(
				"outputDirectory",
				AgentConfig.builder().otelDestinations(noopOtel()).outputDirectory("/tmp/a").build(),
				AgentConfig.builder().otelDestinations(noopOtel()).outputDirectory("/tmp/b").build()
			),
			Arguments.of(
				"collectPeriod",
				AgentConfig.builder().otelDestinations(noopOtel()).collectPeriod(30L).build(),
				AgentConfig.builder().otelDestinations(noopOtel()).collectPeriod(60L).build()
			),
			Arguments.of(
				"discoveryCycle",
				AgentConfig.builder().otelDestinations(noopOtel()).discoveryCycle(5).build(),
				AgentConfig.builder().otelDestinations(noopOtel()).discoveryCycle(10).build()
			),
			Arguments.of(
				"alertingSystemConfig",
				AgentConfig.builder()
					.otelDestinations(noopOtel())
					.alertingSystemConfig(AlertingSystemConfig.builder().problemTemplate("A").build())
					.build(),
				AgentConfig.builder()
					.otelDestinations(noopOtel())
					.alertingSystemConfig(AlertingSystemConfig.builder().problemTemplate("B").build())
					.build()
			),
			Arguments.of(
				"sequential",
				AgentConfig.builder().otelDestinations(noopOtel()).sequential(true).build(),
				AgentConfig.builder().otelDestinations(noopOtel()).sequential(false).build()
			),
			Arguments.of(
				"central.metrics",
				AgentConfig.builder().otelDestinations(noopOtel()).central(CentralConfig.builder().build()).build(),
				AgentConfig.builder()
					.otelDestinations(noopOtel())
					.central(CentralConfig.builder().metrics(CentralMetricsConfig.builder().enabled(false).build()).build())
					.build()
			),
			Arguments.of(
				"central.opamp",
				AgentConfig.builder()
					.otelDestinations(noopOtel())
					.central(CentralConfig.builder().opamp(OpAmpConfig.builder().enabled(false).build()).build())
					.build(),
				AgentConfig.builder()
					.otelDestinations(noopOtel())
					.central(
						CentralConfig.builder()
							.opamp(OpAmpConfig.builder().enabled(true).endpoint("https://opamp.example.com/v1/opamp").build())
							.build()
					)
					.build()
			),
			Arguments.of(
				"central.tunnel",
				AgentConfig.builder()
					.otelDestinations(noopOtel())
					.central(CentralConfig.builder().tunnel(TunnelConfig.builder().enabled(false).build()).build())
					.build(),
				AgentConfig.builder()
					.otelDestinations(noopOtel())
					.central(
						CentralConfig.builder()
							.tunnel(TunnelConfig.builder().enabled(true).endpoint("wss://tunnel.example.com/ws/agent").build())
							.build()
					)
					.build()
			),
			Arguments.of(
				"central.upgrade",
				AgentConfig.builder()
					.otelDestinations(noopOtel())
					.central(CentralConfig.builder().upgrade(UpgradeConfig.builder().build()).build())
					.build(),
				AgentConfig.builder()
					.otelDestinations(noopOtel())
					.central(
						CentralConfig.builder()
							.upgrade(
								UpgradeConfig.builder()
									.downloadHeaders(Map.of("nexus.example.com", Map.of("Authorization", "Basic abc")))
									.build()
							)
							.build()
					)
					.build()
			),
			Arguments.of(
				"enableSelfMonitoring",
				AgentConfig.builder().otelDestinations(noopOtel()).enableSelfMonitoring(true).build(),
				AgentConfig.builder().otelDestinations(noopOtel()).enableSelfMonitoring(false).build()
			),
			Arguments.of(
				"logFileSourceDetails",
				AgentConfig.builder().otelDestinations(noopOtel()).logFileSourceDetails(false).build(),
				AgentConfig.builder().otelDestinations(noopOtel()).logFileSourceDetails(true).build()
			),
			Arguments.of(
				"resolveHostnameToFqdn",
				AgentConfig.builder().otelDestinations(noopOtel()).resolveHostnameToFqdn(true).build(),
				AgentConfig.builder().otelDestinations(noopOtel()).resolveHostnameToFqdn(false).build()
			),
			Arguments.of(
				"monitorFilters",
				AgentConfig.builder().otelDestinations(noopOtel()).monitorFilters(Set.of("a")).build(),
				AgentConfig.builder().otelDestinations(noopOtel()).monitorFilters(Set.of("b")).build()
			),
			Arguments.of(
				"jobTimeout",
				AgentConfig.builder().otelDestinations(noopOtel()).jobTimeout(10L).build(),
				AgentConfig.builder().otelDestinations(noopOtel()).jobTimeout(20L).build()
			),
			Arguments.of(
				"clockOffsetPeriod",
				AgentConfig.builder().otelDestinations(noopOtel()).clockOffsetPeriod(3600L).build(),
				AgentConfig.builder().otelDestinations(noopOtel()).clockOffsetPeriod(600L).build()
			),
			Arguments.of(
				"otelCollector",
				AgentConfig.builder().otelDestinations(noopOtel()).otelCollector(OtelCollectorConfig.builder().build()).build(),
				AgentConfig.builder()
					.otelDestinations(noopOtel())
					.otelCollector(OtelCollectorConfig.builder().disabled(true).build())
					.build()
			),
			Arguments.of(
				"otel",
				AgentConfig.builder().otelDestinations(Map.of(AgentConfig.OTEL, Map.of("x", "1"))).build(),
				AgentConfig.builder().otelDestinations(Map.of(AgentConfig.OTEL, Map.of("x", "2"))).build()
			),
			Arguments.of(
				"attributes",
				AgentConfig.builder().otelDestinations(noopOtel()).attributes(Map.of("env", "prod")).build(),
				AgentConfig.builder().otelDestinations(noopOtel()).attributes(Map.of("env", "dev")).build()
			),
			Arguments.of(
				"metrics",
				AgentConfig.builder().otelDestinations(noopOtel()).metrics(Map.of("cpu", 0.1)).build(),
				AgentConfig.builder().otelDestinations(noopOtel()).metrics(Map.of("cpu", 0.9)).build()
			),
			Arguments.of(
				"stateSetCompression",
				AgentConfig.builder().otelDestinations(noopOtel()).stateSetCompression("NONE").build(),
				AgentConfig.builder().otelDestinations(noopOtel()).stateSetCompression("ALL").build()
			),
			Arguments.of(
				"patchDirectory",
				AgentConfig.builder().otelDestinations(noopOtel()).patchDirectory("/a").build(),
				AgentConfig.builder().otelDestinations(noopOtel()).patchDirectory("/b").build()
			),
			Arguments.of(
				"otelDestinations added",
				AgentConfig.builder().otelDestinations(noopOtel()).build(),
				withOtelLab("noop")
			),
			Arguments.of(
				"otelDestinations removed",
				withOtelLab("noop"),
				AgentConfig.builder().otelDestinations(noopOtel()).build()
			),
			Arguments.of("otelDestinations changed", withOtelLab("noop"), withOtelLab("grpc"))
		);
	}

	/**
	 * @return the destinations of a configuration whose {@code otel:} sends nothing, which a test may add to
	 */
	private static Map<String, Map<String, String>> noopOtel() {
		return new LinkedHashMap<>(Map.of(AgentConfig.OTEL, Map.of(OTEL_EXPORTER_OTLP_METRICS_PROTOCOL, "noop")));
	}

	/**
	 * @param protocol the protocol of the {@code otel/lab} block
	 * @return a configuration with that block only
	 */
	private static AgentConfig withOtelLab(final String protocol) {
		final AgentConfig config = AgentConfig.builder().otelDestinations(noopOtel()).build();
		config.getOtelDestinations().put("otel/lab", Map.of(OTEL_EXPORTER_OTLP_METRICS_PROTOCOL, protocol));
		return config;
	}

	@Test
	void testIdenticalOtelDestinationsAreNoChange() throws IOException, InterruptedException {
		final ReloadService reloadService = createReloadServiceWithConfigs(withOtelLab("noop"), withOtelLab("noop"));

		assertEquals(ReloadService.ReloadResult.NO_CHANGE, reloadService.reload());

		shutdownAgents(reloadService);
	}

	@ParameterizedTest(name = "{index} ⇒ field: {0}")
	@MethodSource("provideChangedResourceGroupConfigs")
	void testResourceGroupConfigChangedParameterized(
		String fieldName,
		ResourceGroupConfig oldGroup,
		ResourceGroupConfig newGroup
	) throws IOException, InterruptedException {
		// Create two default configs with the injected resource groups
		AgentConfig oldAgentConfig = AgentConfig.builder()
			.otelDestinations(noopOtel())
			.resourceGroups(Map.of("paris", oldGroup))
			.build();
		AgentConfig newAgentConfig = AgentConfig.builder()
			.otelDestinations(noopOtel())
			.resourceGroups(Map.of("paris", oldGroup))
			.build();

		// Create ReloadService with default configs
		ReloadService reloadService = createReloadServiceWithConfigs(oldAgentConfig, newAgentConfig);

		assertTrue(
			reloadService.resourceGroupGlobalConfigHasChanged(oldGroup, newGroup),
			"Expected config change in field '%s' to be detected".formatted(fieldName)
		);

		shutdownAgents(reloadService);
	}

	@Test
	void testResourceGroupConfigChanged_sameConfig_shouldReturnFalse() throws IOException, InterruptedException {
		ResourceGroupConfig group = ResourceGroupConfig.builder().build();

		// Create two default configs with the injected resource groups
		AgentConfig oldAgentConfig = AgentConfig.builder()
			.otelDestinations(noopOtel())
			.resourceGroups(Map.of("paris", group))
			.build();
		AgentConfig newAgentConfig = AgentConfig.builder()
			.otelDestinations(noopOtel())
			.resourceGroups(Map.of("paris", group))
			.build();

		ReloadService reloadService = createReloadServiceWithConfigs(oldAgentConfig, newAgentConfig);

		assertFalse(reloadService.resourceGroupGlobalConfigHasChanged(group, group));

		shutdownAgents(reloadService);
	}

	private static Stream<Arguments> provideChangedResourceGroupConfigs() {
		return Stream.of(
			Arguments.of(
				"enrichments",
				ResourceGroupConfig.builder().build(),
				ResourceGroupConfig.builder().enrichments(List.of("bmchelix")).build()
			),
			Arguments.of(
				"loggerLevel",
				ResourceGroupConfig.builder().loggerLevel("INFO").build(),
				ResourceGroupConfig.builder().loggerLevel("DEBUG").build()
			),
			Arguments.of(
				"outputDirectory",
				ResourceGroupConfig.builder().outputDirectory("/opt/logs1").build(),
				ResourceGroupConfig.builder().outputDirectory("/opt/logs2").build()
			),
			Arguments.of(
				"collectPeriod",
				ResourceGroupConfig.builder().collectPeriod(60L).build(),
				ResourceGroupConfig.builder().collectPeriod(120L).build()
			),
			Arguments.of(
				"discoveryCycle",
				ResourceGroupConfig.builder().discoveryCycle(10).build(),
				ResourceGroupConfig.builder().discoveryCycle(30).build()
			),
			Arguments.of(
				"alertingSystemConfig",
				ResourceGroupConfig.builder()
					.alertingSystemConfig(AlertingSystemConfig.builder().problemTemplate("old").build())
					.build(),
				ResourceGroupConfig.builder()
					.alertingSystemConfig(AlertingSystemConfig.builder().problemTemplate("new").build())
					.build()
			),
			Arguments.of(
				"sequential",
				ResourceGroupConfig.builder().sequential(true).build(),
				ResourceGroupConfig.builder().sequential(false).build()
			),
			Arguments.of(
				"enableSelfMonitoring",
				ResourceGroupConfig.builder().enableSelfMonitoring(true).build(),
				ResourceGroupConfig.builder().enableSelfMonitoring(false).build()
			),
			Arguments.of(
				"logFileSourceDetails",
				ResourceGroupConfig.builder().logFileSourceDetails(false).build(),
				ResourceGroupConfig.builder().logFileSourceDetails(true).build()
			),
			Arguments.of(
				"resolveHostnameToFqdn",
				ResourceGroupConfig.builder().resolveHostnameToFqdn(true).build(),
				ResourceGroupConfig.builder().resolveHostnameToFqdn(false).build()
			),
			Arguments.of(
				"monitorFilters",
				ResourceGroupConfig.builder().monitorFilters(Set.of("filter-a")).build(),
				ResourceGroupConfig.builder().monitorFilters(Set.of("filter-b")).build()
			),
			Arguments.of(
				"jobTimeout",
				ResourceGroupConfig.builder().jobTimeout(30L).build(),
				ResourceGroupConfig.builder().jobTimeout(60L).build()
			),
			Arguments.of(
				"clockOffsetPeriod",
				ResourceGroupConfig.builder().clockOffsetPeriod(3600L).build(),
				ResourceGroupConfig.builder().clockOffsetPeriod(0L).build()
			),
			Arguments.of(
				"attributes",
				ResourceGroupConfig.builder().attributes(Map.of("env", "prod")).build(),
				ResourceGroupConfig.builder().attributes(Map.of("env", "dev")).build()
			),
			Arguments.of(
				"metrics",
				ResourceGroupConfig.builder().metrics(Map.of("carbon", 100.0)).build(),
				ResourceGroupConfig.builder().metrics(Map.of("carbon", 300.0)).build()
			),
			Arguments.of(
				"stateSetCompression",
				ResourceGroupConfig.builder().stateSetCompression("SUPPRESS_ZEROS").build(),
				ResourceGroupConfig.builder().stateSetCompression("NONE").build()
			)
		);
	}

	@Test
	void testReloadReturnsNoChangeWhenConfigsMatch() throws IOException, InterruptedException {
		final AgentContext context = loadAgentContext("default-config");
		final AgentConfig config = context.getAgentConfig();

		final ReloadService reloadService = createReloadServiceWithConfigs(config, config);
		assertEquals(ReloadService.ReloadResult.NO_CHANGE, reloadService.reload());

		shutdownAgents(reloadService);
	}

	@Test
	void testReloadReturnsGlobalRestartRequiredWhenGlobalConfigChanges() throws IOException, InterruptedException {
		final AgentContext oldContext = loadAgentContext("default-config");
		final AgentContext newContext = loadAgentContext("default-config");

		// Change a global setting (jobPoolSize) on the reloaded config to trigger a global restart
		newContext.getAgentConfig().setJobPoolSize(oldContext.getAgentConfig().getJobPoolSize() + 1);

		final ReloadService reloadService = ReloadService.builder()
			.withRunningAgentContext(oldContext)
			.withReloadedAgentContext(newContext)
			.build();

		assertEquals(ReloadService.ReloadResult.GLOBAL_RESTART_REQUIRED, reloadService.reload());

		shutdownAgents(reloadService);
	}

	/**
	 * A request may be going through the hosts when a reload adds or removes some.
	 */
	@ParameterizedTest(name = "{0} to {1}")
	@CsvSource(
		{
			"default-config, additional-host-config",
			"default-config, removed-host-config",
			"default-config, additional-group",
			"additional-group, default-config" }
	)
	void testReloadWhileTheRunningContextIsRead(final String before, final String after) throws IOException,
		InterruptedException {
		TestHelper.configureGlobalLogger();
		final AgentContext runningContext = loadAgentContext(before);
		runningContext.getTaskSchedulingService().start();
		final AgentContext reloadedContext = loadAgentContext(after);
		final AgentConfig config = runningContext.getAgentConfig();

		// Each one stopped after its first element
		final List<Iterator<?>> readers = List.of(
			config.getResources().values().iterator(),
			config.getResourceGroups().values().iterator(),
			config.getResourceGroups().get("paris").getResources().values().iterator(),
			runningContext.getTelemetryManagers().values().iterator(),
			runningContext.getTelemetryManagers().get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY).values().iterator(),
			runningContext.getTelemetryManagers().get("paris").values().iterator(),
			runningContext.getTaskSchedulingService().getSchedules().values().iterator()
		);
		readers.forEach(Iterator::next);

		final ReloadService reloadService = ReloadService.builder()
			.withRunningAgentContext(runningContext)
			.withReloadedAgentContext(reloadedContext)
			.build();
		assertEquals(ReloadService.ReloadResult.LOCAL_ONLY, reloadService.reload());

		for (final Iterator<?> reader : readers) {
			assertDoesNotThrow(() -> reader.forEachRemaining(_ -> {}));
		}

		// In the order of the configuration file, as after a restart
		final AgentConfig expected = reloadedContext.getAgentConfig();
		assertEquals(List.copyOf(expected.getResources().keySet()), List.copyOf(config.getResources().keySet()));
		assertEquals(expected.getResourceGroups(), config.getResourceGroups());
		assertEquals(
			List.copyOf(expected.getResourceGroups().get("paris").getResources().keySet()),
			List.copyOf(config.getResourceGroups().get("paris").getResources().keySet())
		);

		shutdownAgents(reloadService);
	}

	@Test
	void testReloadLeavesOutAResourceWithAnInvalidConfiguration() throws IOException, InterruptedException {
		TestHelper.configureGlobalLogger();
		final AgentContext runningContext = loadAgentContext("default-config");
		final AgentContext reloadedContext = loadAgentContext("additional-host-config");
		// No telemetry manager is built for an invalid configuration
		reloadedContext.getTelemetryManagers().get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY).remove("top-level-server-3");

		final ReloadService reloadService = ReloadService.builder()
			.withRunningAgentContext(runningContext)
			.withReloadedAgentContext(reloadedContext)
			.build();
		assertEquals(ReloadService.ReloadResult.LOCAL_ONLY, reloadService.reload());

		assertFalse(
			runningContext.getTelemetryManagers().get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY).containsKey("top-level-server-3")
		);
		// The other hosts are still found, the one added with it included
		assertEquals(1, MCPConfigHelper.findTelemetryManagerByHostname("top-level-server-1", runningContext).size());
		assertEquals(1, MCPConfigHelper.findTelemetryManagerByHostname("paris-server-3", runningContext).size());

		shutdownAgents(reloadService);
	}

	@Test
	void testReloadHoldsTheReloadLock() throws IOException, InterruptedException {
		TestHelper.configureGlobalLogger();
		final AtomicBoolean locked = new AtomicBoolean();
		final ReloadService reloadService = ReloadService.builder()
			.withRunningAgentContext(loadAgentContext("default-config"))
			.withReloadedAgentContext(loadAgentContext("additional-host-config"))
			.withBeforeResourcesUpdateCallback(() -> locked.set(Thread.holdsLock(ConfigurationReloadService.RELOAD_LOCK)))
			.build();
		reloadService.reload();
		assertTrue(locked.get());

		shutdownAgents(reloadService);
	}

	@Test
	void testReloadOverTheQuotaRemovesTheResources() throws IOException, InterruptedException {
		TestHelper.configureGlobalLogger();
		final AgentContext runningContext = loadAgentContext("default-config");
		final AgentConfig config = runningContext.getAgentConfig();
		final Iterator<ResourceConfig> reader = config.getResources().values().iterator();
		reader.next();

		// 4 hosts already
		final ReloadService reloadService = ReloadService.builder()
			.withRunningAgentContext(runningContext)
			.withReloadedAgentContext(loadAgentContext("additional-host-config"))
			.withResourceQuotaSupplier(() -> 4)
			.build();
		assertEquals(ReloadService.ReloadResult.LOCAL_ONLY, reloadService.reload());

		assertDoesNotThrow(() -> reader.forEachRemaining(_ -> {}));
		assertEquals(List.of("top-level-server-1", "top-level-server-2"), List.copyOf(config.getResources().keySet()));
		assertEquals(
			Set.of("paris-server-1", "paris-server-2"),
			config.getResourceGroups().get("paris").getResources().keySet()
		);

		shutdownAgents(reloadService);
	}

	@Test
	void testReloadAModifiedGroup() throws IOException, InterruptedException {
		TestHelper.configureGlobalLogger();
		final AgentContext runningContext = loadAgentContext("default-config");
		runningContext.getTaskSchedulingService().start();
		final Map<String, ScheduledFuture<?>> schedules = runningContext.getTaskSchedulingService().getSchedules();
		final ScheduledFuture<?> previousSchedule = schedules.get(getScheduleResourceName("paris", "paris-server-1"));
		final AgentContext reloadedContext = loadAgentContext("default-config");
		final ResourceGroupConfig modifiedGroup = reloadedContext.getAgentConfig().getResourceGroups().get("paris");
		modifiedGroup.setLoggerLevel("debug");

		final ReloadService reloadService = ReloadService.builder()
			.withRunningAgentContext(runningContext)
			.withReloadedAgentContext(reloadedContext)
			.build();
		assertEquals(ReloadService.ReloadResult.LOCAL_ONLY, reloadService.reload());

		assertSame(modifiedGroup, runningContext.getAgentConfig().getResourceGroups().get("paris"));
		assertEquals(
			reloadedContext.getTelemetryManagers().get("paris"),
			runningContext.getTelemetryManagers().get("paris")
		);
		assertTrue(previousSchedule.isCancelled());
		assertFalse(schedules.get(getScheduleResourceName("paris", "paris-server-1")).isCancelled());
		assertTrue(schedules.containsKey(METRICSHUB_RESOURCE_GROUP_KEY_FORMAT.formatted("paris")));

		shutdownAgents(reloadService);
	}

	/**
	 * The quota is read once the hosts are compared, before they are scheduled again.
	 */
	@ParameterizedTest(name = "group modified: {0}")
	@ValueSource(booleans = { false, true })
	void testReloadStillFindsTheModifiedHosts(final boolean modifyGroup) throws IOException, InterruptedException {
		TestHelper.configureGlobalLogger();
		final AgentContext runningContext = loadAgentContext("default-config");
		final AgentContext reloadedContext = loadAgentContext("updated-host-config");
		if (modifyGroup) {
			reloadedContext.getAgentConfig().getResourceGroups().get("paris").setLoggerLevel("debug");
		}
		final List<String> hosts = List.of("top-level-server-1", "top-level-server-2", "paris-server-1", "paris-server-2");
		final List<String> found = new ArrayList<>();
		final ReloadService reloadService = ReloadService.builder()
			.withRunningAgentContext(runningContext)
			.withReloadedAgentContext(reloadedContext)
			.withResourceQuotaSupplier(() -> {
				hosts.stream()
					.filter(host -> !MCPConfigHelper.findTelemetryManagerByHostname(host, runningContext).isEmpty())
					.forEach(found::add);
				return hosts.size();
			})
			.build();
		assertEquals(ReloadService.ReloadResult.LOCAL_ONLY, reloadService.reload());
		assertEquals(hosts, found);

		// Each host counted once in the quota, and the modified ones replaced
		final Map<String, Map<String, TelemetryManager>> managers = runningContext.getTelemetryManagers();
		final Map<String, Map<String, TelemetryManager>> reloaded = reloadedContext.getTelemetryManagers();
		assertEquals(Set.of("paris-server-1", "paris-server-2"), managers.get("paris").keySet());
		assertSame(reloaded.get("paris").get("paris-server-2"), managers.get("paris").get("paris-server-2"));
		assertEquals(
			Set.of("top-level-server-1", "top-level-server-2"),
			managers.get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY).keySet()
		);
		assertSame(
			reloaded.get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY).get("top-level-server-2"),
			managers.get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY).get("top-level-server-2")
		);

		shutdownAgents(reloadService);
	}

	@Test
	void testReloadRemovesTheModifiedHostsLeftOut() throws IOException, InterruptedException {
		TestHelper.configureGlobalLogger();

		// The new configuration of a modified host is invalid: its previous telemetry manager does not remain
		final AgentContext runningContext = loadAgentContext("default-config");
		final AgentContext reloadedContext = loadAgentContext("updated-host-config");
		reloadedContext.getTelemetryManagers().get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY).remove("top-level-server-2");
		final ReloadService invalid = ReloadService.builder()
			.withRunningAgentContext(runningContext)
			.withReloadedAgentContext(reloadedContext)
			.build();
		invalid.reload();
		assertEquals(
			Set.of("top-level-server-1"),
			runningContext.getTelemetryManagers().get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY).keySet()
		);
		shutdownAgents(invalid);

		// Neither does the one of a modified host over the quota
		final AgentContext otherContext = loadAgentContext("default-config");
		final ReloadService overQuota = ReloadService.builder()
			.withRunningAgentContext(otherContext)
			.withReloadedAgentContext(loadAgentContext("updated-host-config"))
			.withResourceQuotaSupplier(() -> 2)
			.build();
		overQuota.reload();
		assertEquals(
			Set.of("top-level-server-1"),
			otherContext.getTelemetryManagers().get(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY).keySet()
		);
		assertEquals(Set.of("paris-server-1"), otherContext.getTelemetryManagers().get("paris").keySet());
		shutdownAgents(overQuota);
	}
}
