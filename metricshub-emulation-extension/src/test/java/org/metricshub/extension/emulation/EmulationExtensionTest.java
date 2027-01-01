package org.metricshub.extension.emulation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.common.HttpMethod;
import org.metricshub.engine.connector.model.common.ResultContent;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.identity.criterion.HttpCriterion;
import org.metricshub.engine.connector.model.identity.criterion.IpmiCriterion;
import org.metricshub.engine.connector.model.identity.criterion.JmxCriterion;
import org.metricshub.engine.connector.model.identity.criterion.SnmpGetCriterion;
import org.metricshub.engine.connector.model.identity.criterion.SnmpGetNextCriterion;
import org.metricshub.engine.connector.model.identity.criterion.SqlCriterion;
import org.metricshub.engine.connector.model.identity.criterion.WbemCriterion;
import org.metricshub.engine.connector.model.identity.criterion.WmiCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.connector.model.monitor.task.source.IpmiRawSource;
import org.metricshub.engine.connector.model.monitor.task.source.IpmiSelSource;
import org.metricshub.engine.connector.model.monitor.task.source.IpmiSource;
import org.metricshub.engine.connector.model.monitor.task.source.JmxSource;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpGetSource;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpTableSource;
import org.metricshub.engine.connector.model.monitor.task.source.SqlSource;
import org.metricshub.engine.connector.model.monitor.task.source.WbemSource;
import org.metricshub.engine.connector.model.monitor.task.source.WmiSource;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.strategy.command.Command;
import org.metricshub.engine.strategy.command.CommandTransport;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.detection.DetectionStrategy;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.emulation.command.LocalCommandEmulationConfig;
import org.metricshub.extension.emulation.http.HttpEmulationConfig;
import org.metricshub.extension.emulation.ipmi.IpmiEmulationConfig;
import org.metricshub.extension.emulation.jdbc.JdbcEmulationConfig;
import org.metricshub.extension.emulation.snmp.SnmpEmulationConfig;
import org.metricshub.extension.emulation.wbem.WbemEmulationConfig;
import org.metricshub.extension.emulation.wmi.WmiEmulationConfig;
import org.metricshub.extension.http.HttpConfiguration;
import org.metricshub.extension.ipmi.IpmiConfiguration;
import org.metricshub.extension.jdbc.JdbcConfiguration;
import org.metricshub.extension.localcommand.LocalCommandConfiguration;
import org.metricshub.extension.snmp.SnmpConfiguration;
import org.metricshub.extension.wbem.WbemConfiguration;
import org.metricshub.extension.wmi.WmiConfiguration;

/**
 * Tests for {@link EmulationExtension}.
 */
class EmulationExtensionTest {

	private static final String HOSTNAME = "test-host";

	private final EmulationExtension emulationExtension = new EmulationExtension();

	private TelemetryManager buildTelemetryManager(final Map<Class<? extends IConfiguration>, IConfiguration> configs) {
		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(Map.of("connector", Connector.builder().build()));
		return TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOSTNAME)
					.hostId(HOSTNAME)
					.hostType(DeviceKind.LINUX)
					.configurations(configs)
					.build()
			)
			.connectorStore(connectorStore)
			.hostProperties(HostProperties.builder().isLocalhost(true).build())
			.build();
	}

	private EmulationConfiguration buildEmulationConfiguration(final String directory) {
		return EmulationConfiguration.builder()
			.hostname(HOSTNAME)
			.http(new HttpEmulationConfig(HttpConfiguration.builder().hostname(HOSTNAME).build(), directory))
			.snmp(new SnmpEmulationConfig(SnmpConfiguration.builder().hostname(HOSTNAME).build(), directory))
			.localcommand(new LocalCommandEmulationConfig(new LocalCommandConfiguration(), directory))
			.wbem(new WbemEmulationConfig(WbemConfiguration.builder().hostname(HOSTNAME).build(), directory))
			.build();
	}

	// ---- isValidConfiguration ----

	@Test
	void testIsValidConfigurationWithEmulationConfig() {
		assertTrue(emulationExtension.isValidConfiguration(EmulationConfiguration.builder().build()));
	}

	@Test
	void testIsValidConfigurationWithOtherConfig() {
		assertFalse(emulationExtension.isValidConfiguration(HttpConfiguration.builder().build()));
	}

	@Test
	void testIsValidConfigurationWithAnonymousConfig() {
		assertFalse(emulationExtension.isValidConfiguration(new IConfiguration() {
			@Override
			public void validateConfiguration(String resourceKey) throws InvalidConfigurationException {}

			@Override
			public String getHostname() {
				return null;
			}

			@Override
			public void setHostname(String hostname) {}

			@Override
			public IConfiguration copy() {
				return null;
			}

			@Override
			public void setTimeout(Long timeout) {}

			@Override
			public String getProperty(String property) {
				return null;
			}

			@Override
			public boolean isCorrespondingProtocol(String protocol) {
				return false;
			}
		}));
	}

	// ---- getSupportedSources ----

	@Test
	void testGetSupportedSources() {
		assertFalse(emulationExtension.getSupportedSources().isEmpty());
		assertTrue(emulationExtension.getSupportedSources().contains(HttpSource.class));
		assertTrue(emulationExtension.getSupportedSources().contains(CommandLineSource.class));
		assertTrue(emulationExtension.getSupportedSources().contains(SnmpGetSource.class));
		assertTrue(emulationExtension.getSupportedSources().contains(SnmpTableSource.class));
		assertTrue(emulationExtension.getSupportedSources().contains(WbemSource.class));
		assertTrue(emulationExtension.getSupportedSources().contains(SqlSource.class));
		assertTrue(emulationExtension.getSupportedSources().contains(IpmiSource.class));
		assertTrue(emulationExtension.getSupportedSources().contains(JmxSource.class));
		assertTrue(emulationExtension.getSupportedSources().contains(WmiSource.class));
	}

	// ---- getSupportedCriteria ----

	@Test
	void testGetSupportedCriteria() {
		assertFalse(emulationExtension.getSupportedCriteria().isEmpty());
		assertTrue(emulationExtension.getSupportedCriteria().contains(HttpCriterion.class));
		assertTrue(emulationExtension.getSupportedCriteria().contains(CommandLineCriterion.class));
		assertTrue(emulationExtension.getSupportedCriteria().contains(SnmpGetCriterion.class));
		assertTrue(emulationExtension.getSupportedCriteria().contains(SnmpGetNextCriterion.class));
		assertTrue(emulationExtension.getSupportedCriteria().contains(WbemCriterion.class));
		assertTrue(emulationExtension.getSupportedCriteria().contains(SqlCriterion.class));
		assertTrue(emulationExtension.getSupportedCriteria().contains(IpmiCriterion.class));
		assertTrue(emulationExtension.getSupportedCriteria().contains(JmxCriterion.class));
		assertTrue(emulationExtension.getSupportedCriteria().contains(WmiCriterion.class));
	}

	// ---- getConfigurationToSourceMapping ----

	@Test
	void testGetConfigurationToSourceMapping() {
		final var mapping = emulationExtension.getConfigurationToSourceMapping();
		assertFalse(mapping.isEmpty());
		assertTrue(mapping.containsKey(EmulationConfiguration.class));
		assertTrue(mapping.get(EmulationConfiguration.class).contains(HttpSource.class));
		assertTrue(mapping.get(EmulationConfiguration.class).contains(CommandLineSource.class));
	}

	// ---- checkProtocol ----

	@Test
	void testCheckProtocolWithEmulationConfigured() {
		final TelemetryManager tm = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, EmulationConfiguration.builder().hostname(HOSTNAME).build())
		);

		final Optional<Boolean> result = emulationExtension.checkProtocol(tm);
		assertTrue(result.isPresent());
		assertTrue(result.get());
	}

	@Test
	void testCheckProtocolWithoutEmulationConfiguration() {
		final TelemetryManager tm = buildTelemetryManager(
			Map.of(HttpConfiguration.class, HttpConfiguration.builder().build())
		);

		final Optional<Boolean> result = emulationExtension.checkProtocol(tm);
		assertTrue(result.isEmpty());
	}

	@Test
	void testCheckProtocolEmptyConfigurations() {
		final TelemetryManager tm = buildTelemetryManager(new HashMap<>());

		final Optional<Boolean> result = emulationExtension.checkProtocol(tm);
		assertTrue(result.isEmpty());
	}

	// ---- processSource ----

	@Test
	void testProcessSourceWithSnmpGetSourceNoEmulationDir() {
		final TelemetryManager tm = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, EmulationConfiguration.builder().build())
		);

		final SnmpGetSource snmpSource = SnmpGetSource.builder().oid("1.3.6.1").build();
		// No emulation input directory: the request is not executed, the source fails
		final SourceResult result = emulationExtension.processSource(snmpSource, "connector", tm);

		assertTrue(result.isFailed());
		assertTrue(result.getError().contains("Emulation input directory is not configured."), result.getError());
	}

	@Test
	void testProcessSourceWithSnmpGetSource(@TempDir Path tempDir) throws IOException {
		Files.writeString(
			tempDir.resolve("device.walk"),
			"1.3.6.1.2.1.1.1.0\tOctetString\tLinux server 5.4.0\n",
			StandardCharsets.UTF_8
		);

		final TelemetryManager tm = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, buildEmulationConfiguration(tempDir.toString()))
		);

		final SnmpGetSource snmpSource = SnmpGetSource.builder().oid("1.3.6.1.2.1.1.1.0").build();
		final SourceResult result = emulationExtension.processSource(snmpSource, "connector", tm);

		assertEquals(SourceResult.ofText("Linux server 5.4.0"), result);
	}

	@Test
	void testProcessSourceWithHttpSourceNoEmulationDir() {
		final TelemetryManager tm = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, EmulationConfiguration.builder().build())
		);

		final HttpSource httpSource = HttpSource.builder()
			.url("/api/test")
			.method(HttpMethod.GET)
			.resultContent(ResultContent.BODY)
			.build();
		// No emulation input directory → returns empty table (no match in executor)
		final SourceResult result = emulationExtension.processSource(httpSource, "connector", tm);

		assertNotNull(result);
	}

	@Test
	void testCommandTransport(@TempDir Path tempDir) throws Exception {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - command: "echo test"
			    result: "r1.txt"
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("r1.txt"), "ok", StandardCharsets.UTF_8);

		final TelemetryManager tm = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, buildEmulationConfiguration(tempDir.toString()))
		);

		final CommandTransport transport = emulationExtension.openCommandTransport(tm);

		// The command line is the one of the connector
		assertNull(transport.settings());
		assertEquals("ok", transport.execute(new Command("echo test", "echo test", List.of(), 30L)));
	}

	@Test
	void testProcessSourceWithSqlSource(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - query: SELECT * FROM test_table
			    response: r1.csv
			""", StandardCharsets.UTF_8);
		Files.writeString(
			tempDir.resolve("r1.csv"),
			SourceResult.tableToCsv(List.of(List.of("col1", "col2")), ";", true),
			StandardCharsets.UTF_8
		);

		final TelemetryManager tm = buildTelemetryManager(
			Map.of(
				EmulationConfiguration.class,
				EmulationConfiguration.builder()
					.hostname(HOSTNAME)
					.jdbc(new JdbcEmulationConfig(JdbcConfiguration.builder().hostname(HOSTNAME).build(), tempDir.toString()))
					.build()
			)
		);

		final SqlSource sqlSource = SqlSource.builder().query("SELECT * FROM test_table").build();
		final SourceResult result = emulationExtension.processSource(sqlSource, "connector", tm);

		assertNotNull(result);
		assertFalse(result.getTable().isEmpty());
		assertEquals("col1", result.getTable().get(0).get(0));
	}

	@Test
	void testProcessSourceWithSqlSourceNoEmulationDir() {
		final TelemetryManager tm = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, EmulationConfiguration.builder().build())
		);

		final SqlSource sqlSource = SqlSource.builder().query("SELECT * FROM test_table").build();
		final SourceResult result = emulationExtension.processSource(sqlSource, "connector", tm);

		assertNotNull(result);
		assertTrue(result.getTable().isEmpty());
	}

	@Test
	void testProcessSourceWithIpmiSource(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request: GetSensors
			    response: sensors.txt
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("sensors.txt"), "FRU data here", StandardCharsets.UTF_8);

		final TelemetryManager tm = buildTelemetryManager(
			Map.of(
				EmulationConfiguration.class,
				EmulationConfiguration.builder()
					.hostname(HOSTNAME)
					.ipmi(new IpmiEmulationConfig(IpmiConfiguration.builder().hostname(HOSTNAME).build(), tempDir.toString()))
					.build()
			)
		);

		final IpmiSource ipmiSource = IpmiSource.builder().build();
		final SourceResult result = emulationExtension.processSource(ipmiSource, "connector", tm);

		assertNotNull(result);
		assertEquals(SourceResult.ofText("FRU data here"), result);
	}

	@Test
	void testProcessSourceWithIpmiSourceNoEmulationDir() {
		final TelemetryManager tm = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, EmulationConfiguration.builder().build())
		);

		final IpmiSource ipmiSource = IpmiSource.builder().build();
		final SourceResult result = emulationExtension.processSource(ipmiSource, "connector", tm);

		assertNotNull(result);
		assertTrue(result.getTable().isEmpty());
	}

	@Test
	void testProcessSourceWithIpmiRawAndSelSources(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request: Raw
			    query: 06 01
			    response: raw.txt
			  - request: GetSel
			    response: sel.txt
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("raw.txt"), "00;20 01", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("sel.txt"), "5;1593835520;PowerSupply;\n6;;;\n", StandardCharsets.UTF_8);

		final TelemetryManager tm = buildTelemetryManager(
			Map.of(
				EmulationConfiguration.class,
				EmulationConfiguration.builder()
					.hostname(HOSTNAME)
					.ipmi(new IpmiEmulationConfig(IpmiConfiguration.builder().hostname(HOSTNAME).build(), tempDir.toString()))
					.build()
			)
		);

		final IpmiRawSource rawSource = IpmiRawSource.builder().netFn("6").command("1").build();
		assertEquals(
			List.of(List.of("00", "20 01")),
			emulationExtension.processSource(rawSource, "connector", tm).getTable()
		);
		final IpmiRawSource unknown = IpmiRawSource.builder().netFn("6").command("2").build();
		assertTrue(emulationExtension.processSource(unknown, "connector", tm).getTable().isEmpty());

		final SourceResult sel = emulationExtension.processSource(IpmiSelSource.builder().build(), "connector", tm);
		assertEquals(List.of(List.of("5", "1593835520", "PowerSupply"), List.of("6", "", "")), sel.getTable());
	}

	// ---- processCriterion ----

	@Test
	void testProcessCriterionWithNonHttpCriterion() {
		final TelemetryManager tm = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, EmulationConfiguration.builder().build())
		);

		// null criterion triggers the empty path
		final CriterionTestResult result = emulationExtension.processCriterion(null, "connector", tm, false);
		assertEquals(CriterionTestResult.empty(), result);
	}

	/**
	 * A replayed criterion that verifies the credentials accepts them when it passes.
	 */
	@Test
	void testProcessCriterionHttpAuthenticationCheck(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request:
			      method: GET
			      path: /api/session
			    response:
			      file: session.txt
			      resultContent: body
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("session.txt"), "{\"user\":\"admin\"}", StandardCharsets.UTF_8);
		final TelemetryManager tm = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, buildEmulationConfiguration(tempDir.toString()))
		);

		final CriterionTestResult result = emulationExtension.processCriterion(
			HttpCriterion.builder()
				.type("http")
				.method(HttpMethod.GET)
				.path("/api/session")
				.expectedResult("admin")
				.authenticationCheck(true)
				.build(),
			"connector",
			tm,
			false
		);
		assertTrue(result.isSuccess());
		assertTrue(result.getAuthentication());
	}

	@Test
	void testProcessCriterionWbemAutomaticNamespaceSkipsUnrecordedRequests(@TempDir Path tempDir) throws IOException {
		// Only the requests that answered are recorded: the other interop queries and the query on root/aaa failed
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request:
			      wql: SELECT Name from CIM_Namespace
			      namespace: root/PG_Interop
			    response: namespaces.csv
			  - request:
			      wql: SELECT Name FROM EMC_StorageSystem
			      namespace: root/emc
			    response: system.csv
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("namespaces.csv"), "aaa;\nemc;\n", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("system.csv"), "VNX;\n", StandardCharsets.UTF_8);

		final TelemetryManager tm = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, buildEmulationConfiguration(tempDir.toString()))
		);
		final WbemCriterion criterion = WbemCriterion.builder()
			.query("SELECT Name FROM EMC_StorageSystem")
			.namespace("Automatic")
			.build();

		assertTrue(emulationExtension.processCriterion(criterion, "connector", tm, false).isSuccess());
		assertEquals("root/emc", tm.getHostProperties().getConnectorNamespace("connector").getAutomaticWbemNamespace());
	}

	@Test
	void testProcessCriterionWmiAutomaticNamespaceSkipsUnrecordedRequests(@TempDir Path tempDir) throws IOException {
		// The query on root/aaa failed: it is not recorded
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request:
			      wql: SELECT Name FROM __NAMESPACE
			      namespace: root
			    response: namespaces.csv
			  - request:
			      wql: SELECT Name FROM HP_Chassis
			      namespace: root/hp
			    response: chassis.csv
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("namespaces.csv"), "aaa;\nhp;\n", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("chassis.csv"), "Chassis;\n", StandardCharsets.UTF_8);

		final TelemetryManager tm = buildTelemetryManager(
			Map.of(
				EmulationConfiguration.class,
				EmulationConfiguration.builder()
					.hostname(HOSTNAME)
					.wmi(new WmiEmulationConfig(WmiConfiguration.builder().hostname(HOSTNAME).build(), tempDir.toString()))
					.build()
			)
		);
		final WmiCriterion criterion = WmiCriterion.builder()
			.query("SELECT Name FROM HP_Chassis")
			.namespace("Automatic")
			.build();

		assertTrue(emulationExtension.processCriterion(criterion, "connector", tm, false).isSuccess());
		assertEquals("root/hp", tm.getHostProperties().getConnectorNamespace("connector").getAutomaticWmiNamespace());
	}

	@Test
	void testProcessCriterionSnmpGetCriterion(@TempDir Path tempDir) throws IOException {
		Files.writeString(
			tempDir.resolve("device.walk"),
			"1.3.6.1.2.1.1.1.0\tOctetString\tLinux server 5.4.0\n",
			StandardCharsets.UTF_8
		);

		final TelemetryManager tm = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, buildEmulationConfiguration(tempDir.toString()))
		);

		final SnmpGetCriterion snmpGetCriterion = SnmpGetCriterion.builder().oid("1.3.6.1.2.1.1.1.0").build();
		final CriterionTestResult result = emulationExtension.processCriterion(snmpGetCriterion, "connector", tm, false);

		assertNotNull(result);
		assertTrue(result.isSuccess());
	}

	@Test
	void testProcessCriterionSnmpGetNextCriterion(@TempDir Path tempDir) throws IOException {
		Files.writeString(
			tempDir.resolve("device.walk"),
			"1.3.6.1.2.1.1.1.0\tOctetString\tLinux server 5.4.0\n" + "1.3.6.1.2.1.1.3.0\tTimeTicks\t123456\n",
			StandardCharsets.UTF_8
		);

		final TelemetryManager tm = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, buildEmulationConfiguration(tempDir.toString()))
		);

		final SnmpGetNextCriterion snmpGetNextCriterion = SnmpGetNextCriterion.builder().oid("1.3.6.1.2.1.1").build();
		final CriterionTestResult result = emulationExtension.processCriterion(
			snmpGetNextCriterion,
			"connector",
			tm,
			false
		);

		assertNotNull(result);
		assertTrue(result.isSuccess());
	}

	@Test
	void testSnmpExecutorCacheReusedForSameDirectory(@TempDir Path tempDir) throws Exception {
		Files.writeString(
			tempDir.resolve("device.walk"),
			"1.3.6.1.2.1.1.1.0\tOctetString\tLinux server 5.4.0\n",
			StandardCharsets.UTF_8
		);

		final TelemetryManager tm = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, buildEmulationConfiguration(tempDir.toString()))
		);

		final SnmpGetSource snmpSource = SnmpGetSource.builder().oid("1.3.6.1.2.1.1.1.0").build();
		emulationExtension.processSource(snmpSource, "connector", tm);
		emulationExtension.processSource(snmpSource, "connector", tm);

		assertEquals(1, getSnmpExecutorCacheSize(emulationExtension));
	}

	@Test
	void testSnmpExecutorCacheCreatesOneEntryPerDirectory(@TempDir Path tempDir) throws Exception {
		final Path dir1 = tempDir.resolve("snmp1");
		final Path dir2 = tempDir.resolve("snmp2");
		Files.createDirectories(dir1);
		Files.createDirectories(dir2);
		Files.writeString(
			dir1.resolve("device.walk"),
			"1.3.6.1.2.1.1.1.0\tOctetString\tLinux server 1\n",
			StandardCharsets.UTF_8
		);
		Files.writeString(
			dir2.resolve("device.walk"),
			"1.3.6.1.2.1.1.1.0\tOctetString\tLinux server 2\n",
			StandardCharsets.UTF_8
		);

		final TelemetryManager tm1 = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, buildEmulationConfiguration(dir1.toString()))
		);
		final TelemetryManager tm2 = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, buildEmulationConfiguration(dir2.toString()))
		);

		final SnmpGetSource snmpSource = SnmpGetSource.builder().oid("1.3.6.1.2.1.1.1.0").build();
		emulationExtension.processSource(snmpSource, "connector", tm1);
		emulationExtension.processSource(snmpSource, "connector", tm2);

		assertEquals(2, getSnmpExecutorCacheSize(emulationExtension));
	}

	@Test
	void testProcessCriterionSqlCriterion(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - query: SELECT * FROM test_table
			    response: r1.csv
			""", StandardCharsets.UTF_8);
		Files.writeString(
			tempDir.resolve("r1.csv"),
			SourceResult.tableToCsv(List.of(List.of("col1", "col2")), ";", true),
			StandardCharsets.UTF_8
		);

		final TelemetryManager tm = buildTelemetryManager(
			Map.of(
				EmulationConfiguration.class,
				EmulationConfiguration.builder()
					.hostname(HOSTNAME)
					.jdbc(new JdbcEmulationConfig(JdbcConfiguration.builder().hostname(HOSTNAME).build(), tempDir.toString()))
					.build()
			)
		);

		final SqlCriterion sqlCriterion = SqlCriterion.builder().query("SELECT * FROM test_table").build();
		final CriterionTestResult result = emulationExtension.processCriterion(sqlCriterion, "connector", tm, false);

		assertNotNull(result);
		assertTrue(result.isSuccess());
	}

	@Test
	void testProcessCriterionIpmiCriterion(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request: IpmiDetection
			    response: detection.txt
			""", StandardCharsets.UTF_8);
		Files.writeString(tempDir.resolve("detection.txt"), "System power state is up.", StandardCharsets.UTF_8);

		final TelemetryManager tm = buildTelemetryManager(
			Map.of(
				EmulationConfiguration.class,
				EmulationConfiguration.builder()
					.hostname(HOSTNAME)
					.ipmi(new IpmiEmulationConfig(IpmiConfiguration.builder().hostname(HOSTNAME).build(), tempDir.toString()))
					.build()
			)
		);

		final IpmiCriterion ipmiCriterion = IpmiCriterion.builder().build();
		final CriterionTestResult result = emulationExtension.processCriterion(ipmiCriterion, "connector", tm, false);

		assertNotNull(result);
		assertTrue(result.isSuccess());
		assertEquals("System power state is up.", result.getResult());
	}

	@Test
	void testProcessSourceWithWmiSource(@TempDir Path tempDir) throws IOException {
		Files.writeString(tempDir.resolve("image.yaml"), """
			image:
			  - request:
			      wql: SELECT Name FROM Win32_ComputerSystem
			      namespace: root\\cimv2
			    response: r1.csv
			""", StandardCharsets.UTF_8);
		Files.writeString(
			tempDir.resolve("r1.csv"),
			SourceResult.tableToCsv(List.of(List.of("MyHost")), ";", true),
			StandardCharsets.UTF_8
		);

		final TelemetryManager tm = buildTelemetryManager(
			Map.of(
				EmulationConfiguration.class,
				EmulationConfiguration.builder()
					.hostname(HOSTNAME)
					.wmi(new WmiEmulationConfig(WmiConfiguration.builder().hostname(HOSTNAME).build(), tempDir.toString()))
					.build()
			)
		);

		final WmiSource wmiSource = WmiSource.builder()
			.query("SELECT Name FROM Win32_ComputerSystem")
			.namespace("root\\cimv2")
			.build();
		final SourceResult result = emulationExtension.processSource(wmiSource, "connector", tm);

		assertNotNull(result);
		assertFalse(result.getTable().isEmpty());
		assertEquals("MyHost", result.getTable().get(0).get(0));
	}

	@Test
	void testProcessSourceWithWmiSourceNoEmulationDir() {
		final TelemetryManager tm = buildTelemetryManager(
			Map.of(EmulationConfiguration.class, EmulationConfiguration.builder().build())
		);

		final WmiSource wmiSource = WmiSource.builder()
			.query("SELECT Name FROM Win32_ComputerSystem")
			.namespace("root\\cimv2")
			.build();
		final SourceResult result = emulationExtension.processSource(wmiSource, "connector", tm);

		assertNotNull(result);
		assertTrue(result.getTable().isEmpty());
	}

	// ---- isSupportedConfigurationType ----

	@Test
	void testIsSupportedConfigurationType() {
		assertTrue(emulationExtension.isSupportedConfigurationType("emulation"));
		assertTrue(emulationExtension.isSupportedConfigurationType("EMULATION"));
		assertTrue(emulationExtension.isSupportedConfigurationType("Emulation"));
		assertFalse(emulationExtension.isSupportedConfigurationType("http"));
		assertFalse(emulationExtension.isSupportedConfigurationType("snmp"));
		assertFalse(emulationExtension.isSupportedConfigurationType(null));
	}

	// ---- buildConfiguration ----

	@Test
	void testBuildConfigurationSuccess() throws InvalidConfigurationException {
		final ObjectNode jsonNode = JsonNodeFactory.instance.objectNode();
		final IConfiguration config = emulationExtension.buildConfiguration("emulation", jsonNode, value -> value);

		assertNotNull(config);
		assertTrue(config instanceof EmulationConfiguration);
	}

	@Test
	void testBuildConfigurationAcceptsTheFormerNameOfLocalCommand() throws InvalidConfigurationException {
		final ObjectNode jsonNode = JsonNodeFactory.instance.objectNode();
		jsonNode.putObject("oscommand").put("directory", "former");
		assertEquals(
			"former",
			((EmulationConfiguration) emulationExtension.buildConfiguration("emulation", jsonNode, null)).getLocalcommand()
				.getDirectory()
		);

		jsonNode.putObject("localcommand").put("directory", "current");
		assertEquals(
			"current",
			((EmulationConfiguration) emulationExtension.buildConfiguration("emulation", jsonNode, null)).getLocalcommand()
				.getDirectory(),
			"The current name wins when both are present"
		);
	}

	@Test
	void testBuildConfigurationNullDecrypt() throws InvalidConfigurationException {
		final ObjectNode jsonNode = JsonNodeFactory.instance.objectNode();
		final IConfiguration config = emulationExtension.buildConfiguration("emulation", jsonNode, null);

		assertNotNull(config);
		assertTrue(config instanceof EmulationConfiguration);
	}

	// ---- getIdentifier ----

	@Test
	void testGetIdentifier() {
		assertEquals("emulation", emulationExtension.getIdentifier());
	}

	// ---- executeQuery ----

	@Test
	void testExecuteQueryThrowsUnsupported() {
		final ObjectNode queryNode = JsonNodeFactory.instance.objectNode();
		assertThrows(
			UnsupportedOperationException.class,
			() -> emulationExtension.executeQuery(EmulationConfiguration.builder().build(), queryNode)
		);
	}

	private int getSnmpExecutorCacheSize(final EmulationExtension extension) throws Exception {
		return extension.getSnmpExecutorCacheSizeForTesting();
	}

	@Test
	void testDetectionRunsWithAnEmulationConfiguration() {
		for (final String hostname : List.of("localhost", "my-array")) {
			final TelemetryManager telemetryManager = TelemetryManager.builder()
				.hostConfiguration(
					HostConfiguration.builder()
						.hostId(hostname)
						.hostname(hostname)
						.configurations(
							Map.of(
								EmulationConfiguration.class,
								EmulationConfiguration.builder()
									.hostname(hostname)
									.wmi(new WmiEmulationConfig(WmiConfiguration.builder().username("user").build(), "wmi"))
									.build()
							)
						)
						.build()
				)
				.connectorStore(new ConnectorStore())
				.build();

			DetectionStrategy.builder()
				.telemetryManager(telemetryManager)
				.strategyTime(System.currentTimeMillis())
				.clientsExecutor(new ClientsExecutor(telemetryManager))
				.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(new EmulationExtension())).build())
				.build()
				.run();

			assertNotNull(telemetryManager.getEndpointHostMonitor(), hostname);
		}
	}
}
