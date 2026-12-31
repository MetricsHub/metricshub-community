package org.metricshub.agent.opamp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.config.ResourceConfig;
import org.metricshub.agent.config.ResourceGroupConfig;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.telemetry.MetricFactory;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.opamp.proto.AnyValue;
import org.metricshub.opamp.proto.ComponentHealth;
import org.metricshub.opamp.proto.KeyValue;

class OpAmpResourcesMapperTest {

	private static final String GROUP = "paris";
	private static final String RESOURCE = "server-1";
	private static final String KEY = GROUP + "/" + RESOURCE;
	private static final long NOW = TimeUnit.SECONDS.toNanos(1_800_000_000L);
	private static final long COLLECT_PERIOD_SECONDS = 60;
	private static final String[] CONNECTOR_STATES = { "ok", "failed" };
	private static final String[] HW_STATES = { "ok", "degraded", "failed" };

	private final MetricFactory metricFactory = new MetricFactory(RESOURCE, null);
	private TelemetryManager telemetryManager;
	private Monitor host;

	@BeforeEach
	void setUp() {
		telemetryManager = TelemetryManager.builder()
			.hostConfiguration(HostConfiguration.builder().hostname(RESOURCE).build())
			.build();
		host = addMonitor(
			"host",
			"endpoint_host_server-1",
			Map.of("host.name", "server-1.example.com", "host.type", "linux", "os.type", "linux")
		);
		host.setAsEndpoint();
	}

	private Monitor addMonitor(final String type, final String id, final Map<String, String> attributes) {
		final Monitor monitor = Monitor.builder().type(type).id(id).attributes(new HashMap<>(attributes)).build();
		telemetryManager.getMonitors().computeIfAbsent(type, _ -> new HashMap<>()).put(id, monitor);
		return monitor;
	}

	private void number(final Monitor monitor, final String name, final double value) {
		metricFactory.collectNumberMetric(monitor, name, value, 1L, "Gauge");
	}

	private void state(final Monitor monitor, final String name, final String value, final String[] states) {
		metricFactory.collectStateSetMetric(monitor, name, value, states, 1L, "UpDownCounter");
	}

	private Monitor connector(final String connectorId, final boolean ok, final String statusInformation) {
		final Monitor connector = addMonitor("connector", "connector_" + connectorId, Map.of("connector_id", connectorId));
		state(connector, "metricshub.connector.status", ok ? "ok" : "failed", CONNECTOR_STATES);
		connector.addLegacyParameters(Map.of("StatusInformation", statusInformation));
		return connector;
	}

	/**
	 * A reachable host over SSH, with one working connector and one healthy physical disk.
	 */
	private void healthyHost() {
		number(host, "metricshub.host.observed", 1);
		number(host, "metricshub.host.up{protocol=\"ssh\", check=\"connectivity\"}", 1);
		number(host, "metricshub.host.up{protocol=\"ssh\", check=\"authentication\"}", 1);
		connector("Linux", true, "Conclusion:\nTest on server-1 SUCCEEDED");
		final Monitor disk = addMonitor("physical_disk", "disk-1", Map.of("connector_id", "Linux"));
		state(disk, "hw.status{hw.type=\"physical_disk\"}", "ok", HW_STATES);
		number(disk, "hw.status{hw.type=\"physical_disk\", state=\"present\"}", 1);
	}

	private static AgentConfig agentConfig() {
		final ResourceConfig resourceConfig = ResourceConfig.builder()
			.collectPeriod(COLLECT_PERIOD_SECONDS)
			.attributes(Map.of("os.type", "linux"))
			.build();
		return AgentConfig.builder()
			.resourceGroups(Map.of(GROUP, ResourceGroupConfig.builder().resources(Map.of(RESOURCE, resourceConfig)).build()))
			.build();
	}

	private ComponentHealth map(final ComponentHealth previous, final long now, final long monotonic) {
		return OpAmpResourcesMapper.map(
			Map.of(GROUP, Map.of(RESOURCE, telemetryManager)),
			agentConfig(),
			previous,
			now,
			monotonic
		);
	}

	private ComponentHealth resource() {
		return map(null, NOW, System.nanoTime()).getComponentHealthMapOrThrow(KEY);
	}

	private static AnyValue attribute(final ComponentHealth component, final String key) {
		return component.getAttributesList()
			.stream()
			.filter(keyValue -> keyValue.getKey().equals(key))
			.map(KeyValue::getValue)
			.findFirst()
			.orElseThrow();
	}

	@Test
	void aHealthyResourceShouldBeOk() {
		healthyHost();

		final ComponentHealth resources = map(null, NOW, System.nanoTime());
		assertTrue(resources.getHealthy());
		assertEquals("1 resources", resources.getStatus());

		final ComponentHealth resource = resources.getComponentHealthMapOrThrow(KEY);
		assertTrue(resource.getHealthy());
		assertEquals("ok", resource.getStatus());
		assertEquals("", resource.getLastError());
		assertEquals(NOW, resource.getStatusTimeUnixNano());
		assertEquals(NOW, resource.getStartTimeUnixNano());
		assertEquals("server-1.example.com", attribute(resource, "host.name").getStringValue());
		assertEquals("linux", attribute(resource, "host.type").getStringValue());
		assertEquals("linux", attribute(resource, "os.type").getStringValue());
		// The host, the connector and the disk
		assertEquals(3, attribute(resource, "metricshub.monitors.total").getIntValue());
		assertEquals(0, attribute(resource, "metricshub.monitors.failed").getIntValue());
		assertEquals(0, attribute(resource, "metricshub.monitors.degraded").getIntValue());
		assertEquals(0, attribute(resource, "metricshub.monitors.missing").getIntValue());
		assertFalse(attribute(resource, "metricshub.collect.late").getBoolValue());

		final ComponentHealth connector = resource.getComponentHealthMapOrThrow("connector:Linux");
		assertTrue(connector.getHealthy());
		assertEquals("ok", connector.getStatus());
		final ComponentHealth ssh = resource.getComponentHealthMapOrThrow("protocol:ssh");
		assertTrue(ssh.getHealthy());
		assertEquals("up", ssh.getStatus());
	}

	@Test
	void aFailedConnectorShouldReportTheStartOfItsStatusInformation() {
		healthyHost();
		final String statusInformation = "Criterion: WMI query failed\n" + "x".repeat(1000);
		connector("Windows", false, statusInformation);

		final ComponentHealth resource = resource();
		assertEquals("warning", resource.getStatus());
		assertEquals("1 connector failed", resource.getLastError());

		final ComponentHealth connector = resource.getComponentHealthMapOrThrow("connector:Windows");
		assertFalse(connector.getHealthy());
		assertEquals("failed", connector.getStatus());
		assertEquals(statusInformation.substring(0, OpAmpResourcesMapper.MAX_ERROR_LENGTH), connector.getLastError());
	}

	@Test
	void aResourceWithoutAWorkingConnectorShouldSaySo() {
		healthyHost();
		telemetryManager.getMonitors().get("connector").clear();
		connector("Windows", false, "Criterion: WMI query failed");

		final ComponentHealth resource = resource();
		assertEquals("no_connector", resource.getStatus());
		assertEquals("Windows: Criterion: WMI query failed", resource.getLastError());

		telemetryManager.getMonitors().get("connector").clear();
		assertEquals("No connector matches the host", resource().getLastError());
	}

	@Test
	void anUnreachableHostShouldNameItsProtocols() {
		connector("Linux", true, "");
		number(host, "metricshub.host.observed", 0);
		number(host, "metricshub.host.up{protocol=\"ssh\", check=\"connectivity\"}", 0);
		number(host, "metricshub.host.up{protocol=\"http\", check=\"connectivity\"}", 1);
		number(host, "metricshub.host.up{protocol=\"http\", check=\"authentication\"}", 0);
		// A connector's own authentication check is the connector's
		number(host, "metricshub.host.up{protocol=\"wmi\", check=\"authentication\", connector_id=\"Windows\"}", 0);

		final ComponentHealth resource = resource();
		assertFalse(resource.getHealthy());
		assertEquals("unreachable", resource.getStatus());
		assertEquals("http credentials refused, ssh not answering", resource.getLastError());
		assertEquals("down", resource.getComponentHealthMapOrThrow("protocol:ssh").getStatus());
		assertEquals("not answering", resource.getComponentHealthMapOrThrow("protocol:ssh").getLastError());
		assertEquals("down", resource.getComponentHealthMapOrThrow("protocol:http").getStatus());
		assertFalse(resource.containsComponentHealthMap("protocol:wmi"));
	}

	@Test
	void aDegradedComponentShouldGiveAWarningAndAFailedOneACriticalState() {
		healthyHost();
		final Monitor disk = addMonitor("physical_disk", "disk-2", Map.of());
		state(disk, "hw.status{hw.type=\"physical_disk\"}", "degraded", HW_STATES);

		ComponentHealth resource = resource();
		assertEquals("warning", resource.getStatus());
		assertEquals("1 physical disk degraded", resource.getLastError());
		assertEquals(1, attribute(resource, "metricshub.monitors.degraded").getIntValue());

		final Monitor fan = addMonitor("fan", "fan-1", Map.of());
		state(fan, "hw.status{hw.type=\"fan\"}", "failed", HW_STATES);
		final Monitor psu = addMonitor("power_supply", "psu-1", Map.of());
		state(psu, "hw.status{hw.type=\"power_supply\"}", "ok", HW_STATES);
		number(psu, "hw.status{hw.type=\"power_supply\", state=\"present\"}", 0);

		resource = resource();
		assertEquals("critical", resource.getStatus());
		assertEquals("1 fan failed, 1 physical disk degraded, 1 power supply missing", resource.getLastError());
		assertEquals(1, attribute(resource, "metricshub.monitors.failed").getIntValue());
		assertEquals(1, attribute(resource, "metricshub.monitors.missing").getIntValue());
		assertEquals(6, attribute(resource, "metricshub.monitors.total").getIntValue());
	}

	@Test
	void aResourceNotCollectedYetShouldBeDiscovering() {
		final ComponentHealth resource = resource();
		assertFalse(resource.getHealthy());
		assertEquals("discovering", resource.getStatus());

		// Not even its host monitor yet
		telemetryManager.getMonitors().clear();
		assertEquals("discovering", resource().getStatus());
	}

	@Test
	void aCollectThatEndedTwoPeriodsAgoShouldBeLate() {
		healthyHost();
		final long lastCollectEnd = 1_000L;
		telemetryManager.getLastCollectEnd().set(lastCollectEnd);

		final long onePeriod = TimeUnit.SECONDS.toNanos(COLLECT_PERIOD_SECONDS);
		assertFalse(
			attribute(map(null, NOW, lastCollectEnd + onePeriod).getComponentHealthMapOrThrow(KEY), "metricshub.collect.late")
				.getBoolValue()
		);
		assertTrue(
			attribute(
				map(null, NOW, lastCollectEnd + 3 * onePeriod).getComponentHealthMapOrThrow(KEY),
				"metricshub.collect.late"
			).getBoolValue()
		);

		// Never before the first collect
		telemetryManager.getLastCollectEnd().set(0);
		assertFalse(
			attribute(map(null, NOW, 10 * onePeriod).getComponentHealthMapOrThrow(KEY), "metricshub.collect.late")
				.getBoolValue()
		);
	}

	@Test
	void twoResourcesShouldNeverShareAKey() {
		assertEquals("paris/server-1", OpAmpResourcesMapper.key("paris", "server-1"));
		assertEquals("a%2Fb/c", OpAmpResourcesMapper.key("a/b", "c"));
		assertEquals("a/b%2Fc", OpAmpResourcesMapper.key("a", "b/c"));
		assertEquals("100%25/a%252F", OpAmpResourcesMapper.key("100%", "a%2F"));

		final ComponentHealth resources = OpAmpResourcesMapper.map(
			Map.of("a/b", Map.of("c", telemetryManager), "a", Map.of("b/c", telemetryManager)),
			null,
			null,
			NOW,
			System.nanoTime()
		);
		assertEquals("2 resources", resources.getStatus());
	}

	@Test
	void twoReadsWithNoChangeShouldGiveAnEqualComponent() {
		healthyHost();
		final ComponentHealth first = map(null, NOW, System.nanoTime());

		final ComponentHealth second = map(first, NOW + TimeUnit.SECONDS.toNanos(30), System.nanoTime());
		assertEquals(first, second);

		// A change moves the status time of what changed only
		final Monitor disk = telemetryManager.getMonitors().get("physical_disk").get("disk-1");
		state(disk, "hw.status{hw.type=\"physical_disk\"}", "degraded", HW_STATES);
		final long later = NOW + TimeUnit.SECONDS.toNanos(60);
		final ComponentHealth third = map(second, later, System.nanoTime()).getComponentHealthMapOrThrow(KEY);
		assertEquals(later, third.getStatusTimeUnixNano());
		assertEquals(NOW, third.getStartTimeUnixNano());
		assertEquals(NOW, third.getComponentHealthMapOrThrow("connector:Linux").getStatusTimeUnixNano());
	}
}
