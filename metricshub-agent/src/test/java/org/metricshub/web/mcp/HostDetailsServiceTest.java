package org.metricshub.web.mcp;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.tunnel.HostToolsLookup;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.AbstractMetric;
import org.metricshub.engine.telemetry.metric.NumberMetric;
import org.metricshub.extension.oscommand.SshConfiguration;
import org.metricshub.extension.snmp.SnmpConfiguration;
import org.metricshub.web.AgentContextHolder;
import org.metricshub.web.mcp.tool.HostToolsFixture;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.ai.util.JacksonUtils;
import org.springframework.ai.util.JsonHelper;
import tools.jackson.databind.JsonNode;

class HostDetailsServiceTest {

	private static final JsonHelper JSON_HELPER = new JsonHelper();

	private HostDetailsService hostDetailsService;
	private AgentContextHolder agentContextHolder;
	private AgentContext agentContext;
	private static final String HOSTNAME = "Hostname";

	@BeforeEach
	void setUp() {
		agentContextHolder = mock(AgentContextHolder.class);
		agentContext = mock(AgentContext.class);
		when(agentContextHolder.getAgentContext()).thenReturn(agentContext);

		hostDetailsService = new HostDetailsService(agentContextHolder, () -> new ToolCallback[0]);
	}

	@Test
	void returnsErrorWhenHostnameNotFound() {
		// An empty telemetry managers list
		when(agentContext.getTelemetryManagers()).thenReturn(Map.of("Paris", Map.of()));

		HostDetails result = hostDetailsService.getHostDetails(List.of(HOSTNAME), null, null)
			.getHosts()
			.get(0)
			.getResponse();

		assertEquals("Hostname not found in the current configuration.", result.getErrorMessage());
		assertNull(result.getTools());
		assertNull(result.getConfiguredProtocols());
		assertNull(result.getWorkingConnectors());
	}

	@Test
	void returnsEmptySetsWhenNoMonitorsAndNoMetrics() {
		// Populating the telemetry manager
		SnmpConfiguration snmpConfiguration = SnmpConfiguration.builder().hostname(HOSTNAME).build();
		SshConfiguration sshConfiguration = SshConfiguration.sshConfigurationBuilder().hostname(HOSTNAME).build();

		HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname(HOSTNAME)
			.configurations(Map.of(SnmpConfiguration.class, snmpConfiguration, SshConfiguration.class, sshConfiguration))
			.build();

		// An telemetry manager without monitors nor metrics.
		TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();

		when(agentContext.getTelemetryManagers()).thenReturn(Map.of("Paris", Map.of(HOSTNAME, telemetryManager)));

		HostDetails result = hostDetailsService.getHostDetails(List.of(HOSTNAME), 3, null).getHosts().get(0).getResponse();

		// No error message is displayed as the hostname exists.
		assertTrue(result.getWorkingConnectors().isEmpty());
		assertTrue(result.getConfiguredProtocols().isEmpty());
		assertTrue(result.getTools().isEmpty());
		assertNull(result.getErrorMessage());
	}

	@Test
	void returnsProtocolsAndConnectorsWhenPresent() {
		when(agentContextHolder.getAgentContext()).thenReturn(agentContext);

		// Populating the telemetry managers
		final HostConfiguration snmpHostConfiguration = HostConfiguration.builder()
			.hostname(HOSTNAME)
			.configurations(Map.of())
			.build();

		final HostConfiguration sshHostConfiguration = HostConfiguration.builder()
			.hostname(HOSTNAME)
			.configurations(Map.of())
			.build();

		// Create a telemetry Manager
		TelemetryManager snmpTelemetryManager = TelemetryManager.builder().hostConfiguration(snmpHostConfiguration).build();
		TelemetryManager sshTelemetryManager = TelemetryManager.builder().hostConfiguration(sshHostConfiguration).build();

		// Create host up metrics
		Map<String, AbstractMetric> snmpMetrics = Map.of(
			"metricshub.host.up{protocol=\"snmp\", check=\"connectivity\"}",
			NumberMetric.builder().attributes(Map.of("protocol", "snmp", "check", "connectivity")).build()
		);
		Map<String, AbstractMetric> sshMetrics = Map.of(
			"metricshub.host.up{protocol=\"ssh\", check=\"connectivity\"}",
			NumberMetric.builder().attributes(Map.of("protocol", "ssh", "check", "connectivity")).build()
		);

		// Create two connector monitors and an endpoint monitor
		Monitor monitor1 = Monitor.builder().attributes(Map.of("connector_id", "CiscoUCSBladeSNMP")).build();
		Monitor endpointHostMonitor = Monitor.builder().isEndpoint(true).metrics(snmpMetrics).build();

		Monitor monitor2 = Monitor.builder().attributes(Map.of("connector_id", "Linux")).build();
		Monitor endpointHostMonitor2 = Monitor.builder().isEndpoint(true).metrics(sshMetrics).build();
		// Inject the created monitors within the telemetry manager
		snmpTelemetryManager.setMonitors(
			Map.of("connector", Map.of("monitor1", monitor1), "host", Map.of("endpointMonitor", endpointHostMonitor))
		);
		sshTelemetryManager.setMonitors(
			Map.of("connector", Map.of("monitor2", monitor2), "host", Map.of("endpointMonitor", endpointHostMonitor2))
		);

		// Mock TelemetryManagers in the Agent Context
		when(agentContext.getTelemetryManagers()).thenReturn(
			Map.of("Paris", Map.of("HostId1", snmpTelemetryManager, "HostId2", sshTelemetryManager))
		);

		// call the getHostDetails() method to test
		List<HostToolResponse<HostDetails>> results = hostDetailsService.getHostDetails(List.of(HOSTNAME), null, null)
			.getHosts();

		assertEquals(2, results.size());

		// Pull out the payloads (you may have >2 if multiple managers; we only care about snmp/ssh)
		List<HostDetails> details = results.stream().map(HostToolResponse::getResponse).toList();

		HostDetails snmp = details.stream()
			.filter(h -> h.getConfiguredProtocols().contains("snmp"))
			.findFirst()
			.orElseThrow(() -> new AssertionError("No SNMP HostDetails found"));

		HostDetails ssh = details.stream()
			.filter(h -> h.getConfiguredProtocols().contains("ssh"))
			.findFirst()
			.orElseThrow(() -> new AssertionError("No SSH HostDetails found"));

		// Ensure they are distinct objects
		assertNotSame(snmp, ssh, "SNMP and SSH HostDetails should be different");

		// SNMP-side assertions
		assertAll(
			"SNMP host assertions",
			() -> assertEquals(
				Set.of("CiscoUCSBladeSNMP"),
				snmp.getWorkingConnectors(),
				() -> "SNMP host: expected workingConnectors=[CiscoUCSBladeSNMP] but was " + snmp.getWorkingConnectors()
			),
			() -> assertEquals(
				Set.of("snmp"),
				snmp.getConfiguredProtocols(),
				() -> "SNMP host: expected configuredProtocols=[snmp] but was " + snmp.getConfiguredProtocols()
			),
			() -> assertNull(
				snmp.getErrorMessage(),
				() -> "SNMP host: expected no errorMessage but was '" + snmp.getErrorMessage() + "'"
			)
		);

		// SSH-side assertions
		assertAll(
			"SSH host assertions",
			() -> assertEquals(
				Set.of("Linux"),
				ssh.getWorkingConnectors(),
				() -> "SSH host: expected workingConnectors=[Linux] but was " + ssh.getWorkingConnectors()
			),
			() -> assertEquals(
				Set.of("ssh"),
				ssh.getConfiguredProtocols(),
				() -> "SSH host: expected configuredProtocols=[ssh] but was " + ssh.getConfiguredProtocols()
			),
			() -> assertNull(
				ssh.getErrorMessage(),
				() -> "SSH host: expected no errorMessage but was '" + ssh.getErrorMessage() + "'"
			)
		);
	}

	private static List<String> toolsOf(final HostDetailsService service, final String hostname) {
		return service.getHostDetails(List.of(hostname), null, null).getHosts().get(0).getResponse().getTools();
	}

	@Test
	void namesTheToolsOfTheHostAmongThoseTheCallerMayRun() {
		final AgentContext context = HostToolsFixture.agentContext();
		when(agentContextHolder.getAgentContext()).thenReturn(context);
		final List<ToolCallback> all = HostToolsFixture.hostTools(context);
		final HostDetailsService service = new HostDetailsService(
			agentContextHolder,
			() -> HostToolsFixture.safeHostTools(context).toArray(ToolCallback[]::new)
		);

		// What the agent's own MCP server and chat expose: no destructive tool
		assertEquals(
			List.of("ipmi_sel", "TestConnectorWithTool_listThings", "TestConnectorWithTool_readNotes"),
			toolsOf(service, "host-01")
		);
		assertEquals(List.of(), toolsOf(service, "host-02"), "no protocol of its, no connector detected");

		// Through the tunnel: what Central is offered, the destructive tools included
		assertEquals(
			List.of(
				"ipmi_chassis",
				"ipmi_sel",
				"TestConnectorWithTool_listThings",
				"TestConnectorWithTool_readNotes",
				"TestConnectorWithTool_reboot"
			),
			ScopedValue.where(HostToolsLookup.CALLER_TOOLS, all).call(() -> toolsOf(service, "host-01"))
		);
	}

	/**
	 * @param service     the service
	 * @param toolSchemas the argument
	 * @return the answer for host-01 and host-02, as the tool's callers receive it
	 */
	private static JsonNode answer(final HostDetailsService service, final Boolean toolSchemas) {
		return JacksonUtils.getDefaultJsonMapper()
			.readTree(JSON_HELPER.toJson(service.getHostDetails(List.of("host-01", "host-02"), null, toolSchemas)));
	}

	@Test
	void describesTheToolsOfTheHostsOnlyWhenAskedFor() {
		final AgentContext context = HostToolsFixture.agentContext();
		when(agentContextHolder.getAgentContext()).thenReturn(context);
		final List<ToolCallback> safe = HostToolsFixture.safeHostTools(context);
		final HostDetailsService service = new HostDetailsService(
			agentContextHolder,
			() -> safe.toArray(ToolCallback[]::new)
		);

		// Not asked for: the answer the chat and Central have always had, nothing more
		for (final Boolean notAsked : new Boolean[] { null, false }) {
			final HostDetailsResponse response = service.getHostDetails(List.of("host-01", "host-02"), null, notAsked);
			assertNull(response.getToolSchemas());
			assertEquals(
				JacksonUtils.getDefaultJsonMapper()
					.readTree(
						JSON_HELPER.toJson(
							MultiHostToolResponse.<HostDetails>builder()
								.hosts(response.getHosts())
								.errorMessage(response.getErrorMessage())
								.build()
						)
					),
				JacksonUtils.getDefaultJsonMapper().readTree(JSON_HELPER.toJson(response))
			);
		}

		// Asked for: each tool the hosts name, once, with its arguments as InvokeHostTool takes them
		final JsonNode schemas = answer(service, true).get("toolSchemas");
		assertEquals(
			List.of("ipmi_sel", "TestConnectorWithTool_listThings", "TestConnectorWithTool_readNotes"),
			schemas.propertyNames().stream().toList()
		);
		final JsonNode listThings = schemas.get("TestConnectorWithTool_listThings");
		assertEquals("Lists the things whose name matches a pattern.", listThings.get("description").asString());
		assertEquals("read", listThings.get("access").asString());
		assertEquals(
			List.of("owner", "pattern", "poolSize"),
			listThings.get("inputSchema").get("properties").propertyNames().stream().sorted().toList()
		);
		assertEquals("[\"owner\"]", listThings.get("inputSchema").get("required").toString());
		assertEquals("[]", schemas.get("ipmi_sel").get("inputSchema").get("required").toString());
	}

	@Test
	void aDestructiveToolIsDescribedByItsAccessOnly() {
		final AgentContext context = HostToolsFixture.agentContext();
		when(agentContextHolder.getAgentContext()).thenReturn(context);
		final List<ToolCallback> all = HostToolsFixture.hostTools(context);
		final HostDetailsService service = new HostDetailsService(
			agentContextHolder,
			() -> all.toArray(ToolCallback[]::new)
		);

		// Under the destructive flag, or through the tunnel: the MCP server advertises it on its own, with its schema
		final JsonNode schemas = answer(service, true).get("toolSchemas");
		assertEquals("{\"access\":\"write\"}", schemas.get("ipmi_chassis").toString());
		assertEquals("{\"access\":\"write\"}", schemas.get("TestConnectorWithTool_reboot").toString());
		assertEquals("read", schemas.get("ipmi_sel").get("access").asString());
		assertEquals(
			schemas,
			ScopedValue.where(HostToolsLookup.CALLER_TOOLS, all).call(() -> answer(service, true).get("toolSchemas")),
			"through the tunnel, among what Central is offered"
		);
	}

	@Test
	void advertisesParametersByTheirNames() {
		final JsonNode properties = JSON_HELPER.fromJson(
			MethodToolCallbackProvider.builder().toolObjects(hostDetailsService).build().getToolCallbacks()[0]
				.getToolDefinition()
				.inputSchema(),
			JsonNode.class
		).get("properties");

		assertEquals(Set.of("hostname", "poolSize", "toolSchemas"), Set.copyOf(properties.propertyNames()));
	}
}
