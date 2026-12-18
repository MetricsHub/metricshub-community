package org.metricshub.extension.snmp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.DatagramSocket;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.criterion.SnmpGetCriterion;
import org.metricshub.engine.connector.model.identity.criterion.SnmpGetNextCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpGetSource;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpTableSource;
import org.metricshub.engine.strategy.collect.ProtocolCheckResult;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.detection.HostTypeDetector;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import uk.co.westhawk.snmp.stack.AgentException;
import uk.co.westhawk.snmp.stack.DecodingException;
import uk.co.westhawk.snmp.stack.PduException;

@ExtendWith(MockitoExtension.class)
class AbstractSnmpExtensionTest {

	private static final String HOSTNAME = "test-host";
	private static final String TEST_OID = "1.3.6.1";
	private static final String IDENTIFIER = "snmp";

	@Mock
	private AbstractSnmpRequestExecutor requestExecutor;

	@Mock
	private ISnmpConfiguration snmpConfiguration;

	private AbstractSnmpExtension extension;

	@BeforeEach
	void setUp() {
		extension = new AbstractSnmpExtension() {
			@Override
			protected AbstractSnmpRequestExecutor getRequestExecutor() {
				return requestExecutor;
			}

			@Override
			protected Class<? extends ISnmpConfiguration> getConfigurationClass() {
				return ISnmpConfiguration.class;
			}

			@Override
			public String getIdentifier() {
				return IDENTIFIER;
			}

			@Override
			public IConfiguration buildConfiguration(
				String configurationType,
				JsonNode jsonNode,
				UnaryOperator<char[]> decrypt
			) throws InvalidConfigurationException {
				return null;
			}

			@Override
			public boolean isValidConfiguration(IConfiguration configuration) {
				return configuration instanceof ISnmpConfiguration;
			}
		};
	}

	private TelemetryManager createTelemetryManager(final ISnmpConfiguration config) {
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations = config != null
			? Map.of(ISnmpConfiguration.class, config)
			: Map.of();
		return TelemetryManager.builder()
			.hostConfiguration(HostConfiguration.builder().hostname(HOSTNAME).configurations(configurations).build())
			.build();
	}

	@Test
	void testGetSupportedSources() {
		final var sources = extension.getSupportedSources();
		assertEquals(2, sources.size());
		assertTrue(sources.contains(SnmpTableSource.class));
		assertTrue(sources.contains(SnmpGetSource.class));
	}

	@Test
	void testGetSupportedCriteria() {
		final var criteria = extension.getSupportedCriteria();
		assertEquals(2, criteria.size());
		assertTrue(criteria.contains(SnmpGetCriterion.class));
		assertTrue(criteria.contains(SnmpGetNextCriterion.class));
	}

	/**
	 * Runs the SNMP probe of the host type on a host whose sysDescr is the given text.
	 */
	private Set<DeviceKind> detectHostTypesFromSysDescr(final String sysDescr) throws Exception {
		final TelemetryManager telemetryManager = createTelemetryManager(snmpConfiguration);
		when(
			requestExecutor.executeSNMPGet(
				eq(AbstractSnmpExtension.SYS_DESCR_OID),
				same(snmpConfiguration),
				anyString(),
				anyBoolean(),
				same(telemetryManager.getRequestStats())
			)
		).thenReturn(sysDescr);
		return extension.detectHostTypes(telemetryManager);
	}

	@Test
	void testDetectHostTypesWindowsSysDescr() throws Exception {
		assertEquals(
			Set.of(DeviceKind.WINDOWS),
			detectHostTypesFromSysDescr(
				"Hardware: Intel64 Family 6 Model 85 - Software: Windows Version 6.3 (Build 20348 Multiprocessor Free)"
			)
		);
	}

	@Test
	void testDetectHostTypesCiscoSysDescrIsDevice() throws Exception {
		assertEquals(
			HostTypeDetector.DEVICE_TYPES,
			detectHostTypesFromSysDescr("Cisco IOS Software, C2960 Software (C2960-LANBASEK9-M), Version 15.0(2)SE4")
		);
	}

	@Test
	void testDetectHostTypesLinuxSysDescrMayBeDevice() throws Exception {
		final Set<DeviceKind> hostTypes = detectHostTypesFromSysDescr("Linux srv01 5.14.0-362.el9.x86_64 #1 SMP x86_64");
		assertTrue(hostTypes.contains(DeviceKind.LINUX));
		assertTrue(hostTypes.containsAll(HostTypeDetector.DEVICE_TYPES));
	}

	@Test
	void testDetectHostTypesNullWhenSnmpFails() throws Exception {
		final TelemetryManager telemetryManager = createTelemetryManager(snmpConfiguration);
		when(requestExecutor.executeSNMPGet(anyString(), any(), anyString(), anyBoolean(), any())).thenThrow(
			new TimeoutException()
		);
		assertNull(extension.detectHostTypes(telemetryManager));
	}

	@Test
	void testDetectHostTypesNullWithoutSysDescr() throws Exception {
		assertNull(detectHostTypesFromSysDescr(null));
	}

	@Test
	void testDetectHostTypesSolarisSysDescr() throws Exception {
		assertEquals(Set.of(DeviceKind.SOLARIS), detectHostTypesFromSysDescr("SunOS sol11 5.11 11.4.0.15.0 i86pc"));
	}

	@Test
	void testDetectHostTypesEmptyWithoutConfiguration() {
		assertTrue(extension.detectHostTypes(createTelemetryManager(null)).isEmpty());
	}

	@Test
	void testCheckProtocolNoConfiguration() {
		final TelemetryManager telemetryManager = createTelemetryManager(null);
		assertEquals(Optional.empty(), extension.checkProtocol(telemetryManager));
	}

	@Test
	void testCheckProtocolSuccess() throws Exception {
		when(snmpConfiguration.getHostname()).thenReturn(HOSTNAME);
		final TelemetryManager telemetryManager = createTelemetryManager(snmpConfiguration);
		when(
			requestExecutor.executeSNMPGetNext(
				anyString(),
				any(),
				anyString(),
				anyBoolean(),
				same(telemetryManager.getRequestStats())
			)
		).thenReturn("result");
		final Optional<Boolean> result = extension.checkProtocol(telemetryManager);
		assertTrue(result.isPresent());
		assertTrue(result.get());
	}

	@Test
	void testGetHostTime() throws Exception {
		when(snmpConfiguration.getHostname()).thenReturn(HOSTNAME);
		final TelemetryManager telemetryManager = createTelemetryManager(snmpConfiguration);
		// 2026-12-12 11:30:05.0 +01:00
		when(
			requestExecutor.executeSNMPGet(
				AbstractSnmpExtension.HR_SYSTEM_DATE_OID,
				snmpConfiguration,
				HOSTNAME,
				false,
				telemetryManager.getRequestStats()
			)
		).thenReturn("07 ea 0c 0c 0b 1e 05 00 2b 01 00");
		assertEquals(Optional.of(1797071405L), extension.getHostTime(telemetryManager));

		assertEquals(Optional.of(1797071405L), AbstractSnmpExtension.parseDateAndTime("07 EA 0C 0C 09 00 05 00 2D 01 1E"));
		// Without its time zone, or not a DateAndTime
		assertEquals(Optional.empty(), AbstractSnmpExtension.parseDateAndTime("07 ea 0c 0c 0b 1e 05 00"));
		assertEquals(Optional.empty(), AbstractSnmpExtension.parseDateAndTime("No Such Object"));
		assertEquals(Optional.empty(), AbstractSnmpExtension.parseDateAndTime(null));
	}

	@Test
	void testCheckProtocolFailure() throws Exception {
		when(snmpConfiguration.getHostname()).thenReturn(HOSTNAME);
		final TelemetryManager telemetryManager = createTelemetryManager(snmpConfiguration);
		when(
			requestExecutor.executeSNMPGetNext(
				anyString(),
				any(),
				anyString(),
				anyBoolean(),
				same(telemetryManager.getRequestStats())
			)
		).thenThrow(new TimeoutException("timeout"));
		final Optional<Boolean> result = extension.checkProtocol(telemetryManager);
		assertTrue(result.isPresent());
		assertFalse(result.get());
	}

	/**
	 * Runs {@code checkProtocol} with a GETNEXT that throws the given exception, or returns {@code null} when it is
	 * {@code null}.
	 *
	 * @param error The exception thrown by the GETNEXT, or {@code null} for an answer without a value.
	 * @return The result of {@code checkProtocol}.
	 */
	private Optional<Boolean> checkProtocolWithGetNext(final Exception error) throws Exception {
		when(snmpConfiguration.getHostname()).thenReturn(HOSTNAME);
		final TelemetryManager telemetryManager = createTelemetryManager(snmpConfiguration);
		final var getNext = when(requestExecutor.executeSNMPGetNext(anyString(), any(), anyString(), anyBoolean(), any()));
		if (error == null) {
			getNext.thenReturn(null);
		} else {
			getNext.thenThrow(error);
		}
		return extension.checkProtocol(telemetryManager);
	}

	@Test
	void testCheckProtocolAnswerWithoutValueIsUp() throws Exception {
		assertEquals(Optional.of(true), checkProtocolWithGetNext(null));
	}

	@Test
	void testCheckProtocolAgentErrorStatusIsUp() throws Exception {
		assertEquals(
			Optional.of(true),
			checkProtocolWithGetNext(new ExecutionException(new AgentException("General error")))
		);
	}

	@Test
	void testCheckProtocolAgentTimeoutIsDown() throws Exception {
		assertEquals(Optional.of(false), checkProtocolWithGetNext(new ExecutionException(new AgentException("Timed out"))));
	}

	@Test
	void testCheckProtocolLocalErrorGivesNoVerdict() throws Exception {
		assertEquals(
			Optional.empty(),
			checkProtocolWithGetNext(new ExecutionException(new IllegalStateException("local")))
		);
	}

	@Test
	void testCheckProtocolRefusedCredentialsAreDown() throws Exception {
		assertEquals(
			Optional.of(false),
			checkProtocolWithGetNext(new ExecutionException(new PduException("Report received: usmStatsWrongDigests 3")))
		);
	}

	@Test
	void testCheckProtocolUnknownUserIsDown() throws Exception {
		assertEquals(
			Optional.of(false),
			checkProtocolWithGetNext(
				new ExecutionException(
					new DecodingException(
						"User admin does support authentication, but received message without authentication: usmStatsUnknownUserNames 1"
					)
				)
			)
		);
	}

	@Test
	void testCheckProtocolDecryptionErrorIsDown() throws Exception {
		assertEquals(
			Optional.of(false),
			checkProtocolWithGetNext(new ExecutionException(new PduException("Report received: usmStatsDecryptionErrors 1")))
		);
	}

	@Test
	void testCheckProtocolNotInTimeWindowGivesNoVerdict() throws Exception {
		assertEquals(
			Optional.empty(),
			checkProtocolWithGetNext(new ExecutionException(new PduException("Report received: usmStatsNotInTimeWindows 1")))
		);
	}

	@Test
	void testCheckConnectivityNoConfiguration() {
		assertEquals(Optional.empty(), extension.checkConnectivity(createTelemetryManager(null)));
	}

	/**
	 * Points the SNMP configuration at the given loopback agent and makes the GETNEXT throw the given exception, or
	 * return a value when it is {@code null}.
	 *
	 * @param agent The fake agent the discovery message is sent to.
	 * @param error The exception thrown by the GETNEXT, or {@code null} for an answer.
	 * @return The telemetry manager of the host.
	 */
	private TelemetryManager loopbackHost(final DatagramSocket agent, final Exception error) throws Exception {
		when(snmpConfiguration.getHostname()).thenReturn("127.0.0.1");
		when(snmpConfiguration.getPort()).thenReturn(agent.getLocalPort());
		final TelemetryManager telemetryManager = createTelemetryManager(snmpConfiguration);
		final var getNext = lenient().when(
			requestExecutor.executeSNMPGetNext(anyString(), any(), anyString(), anyBoolean(), any())
		);
		if (error == null) {
			getNext.thenReturn("1.3.6.1.2.1.1.1.0\tstring\tagent");
		} else {
			getNext.thenThrow(error);
		}
		return telemetryManager;
	}

	@Test
	void testCheckConnectivityAnsweredProbeSendsNoRequest() throws Exception {
		try (DatagramSocket agent = SnmpDiscoveryProbeTest.answeringAgent(null)) {
			final TelemetryManager telemetryManager = loopbackHost(agent, null);
			assertEquals(Optional.of(true), extension.checkConnectivity(telemetryManager));
			verify(requestExecutor, never()).executeSNMPGetNext(anyString(), any(), anyString(), anyBoolean(), any());
			verify(requestExecutor).recordRequest(telemetryManager.getRequestStats(), RequestOutcome.COMPLETED);
		}
	}

	@Test
	void testProbeAnswersRequestSilent() throws Exception {
		// Decision 6a: connectivity 1, authentication 0
		try (DatagramSocket agent = SnmpDiscoveryProbeTest.answeringAgent(null)) {
			final TelemetryManager telemetryManager = loopbackHost(agent, new TimeoutException("timeout"));
			final ProtocolCheckResult result = ProtocolCheckResult.check(extension, telemetryManager);
			assertEquals(Boolean.TRUE, result.connectivity());
			assertEquals(Boolean.FALSE, result.authentication());
		}
	}

	@Test
	void testProbeSilentRequestAnswers() throws Exception {
		// Decision 15: connectivity 1, authentication 1
		try (DatagramSocket agent = SnmpDiscoveryProbeTest.silentAgent()) {
			final TelemetryManager telemetryManager = loopbackHost(agent, null);
			final ProtocolCheckResult result = ProtocolCheckResult.check(extension, telemetryManager);
			assertEquals(Boolean.TRUE, result.connectivity());
			assertEquals(Boolean.TRUE, result.authentication());
			verify(requestExecutor, times(2)).recordRequest(telemetryManager.getRequestStats(), RequestOutcome.TIMEOUT);
		}
	}

	@Test
	void testProbeSilentRequestRefusedByReport() throws Exception {
		// A usmStats Report answers: the agent answers and refuses the user
		try (DatagramSocket agent = SnmpDiscoveryProbeTest.silentAgent()) {
			final TelemetryManager telemetryManager = loopbackHost(
				agent,
				new ExecutionException(new PduException("Report received: usmStatsUnknownUserNames 2"))
			);
			final ProtocolCheckResult result = ProtocolCheckResult.check(extension, telemetryManager);
			assertEquals(Boolean.TRUE, result.connectivity());
			assertEquals(Boolean.FALSE, result.authentication());
		}
	}

	@Test
	void testProbeSilentRequestSilent() throws Exception {
		// Decision 6a: connectivity 0, no authentication series
		try (DatagramSocket agent = SnmpDiscoveryProbeTest.silentAgent()) {
			final TelemetryManager telemetryManager = loopbackHost(
				agent,
				new ExecutionException(new AgentException("Timed out"))
			);
			final ProtocolCheckResult result = ProtocolCheckResult.check(extension, telemetryManager);
			assertEquals(Boolean.FALSE, result.connectivity());
			assertNull(result.authentication());
		}
	}

	@Test
	void testProcessSourceSnmpTable() throws Exception {
		final TelemetryManager telemetryManager = createTelemetryManager(snmpConfiguration);
		final SnmpTableSource source = SnmpTableSource.builder().oid(TEST_OID).selectColumns(List.of("1", "2")).build();
		when(
			requestExecutor.executeSNMPTable(
				anyString(),
				any(String[].class),
				any(),
				anyString(),
				anyBoolean(),
				same(telemetryManager.getRequestStats())
			)
		).thenReturn(List.of(List.of("a", "b")));
		final SourceResult result = extension.processSource(source, "connector1", telemetryManager);
		assertNotNull(result);
	}

	@Test
	void testProcessSourceSnmpGet() throws Exception {
		final TelemetryManager telemetryManager = createTelemetryManager(snmpConfiguration);
		final SnmpGetSource source = SnmpGetSource.builder().oid(TEST_OID).build();
		when(
			requestExecutor.executeSNMPGet(
				anyString(),
				any(),
				anyString(),
				anyBoolean(),
				same(telemetryManager.getRequestStats())
			)
		).thenReturn("value");
		final SourceResult result = extension.processSource(source, "connector1", telemetryManager);
		assertEquals(SourceResult.ofText("value"), result);
	}

	@Test
	void testProcessCriterionSnmpGet() throws Exception {
		final TelemetryManager telemetryManager = createTelemetryManager(snmpConfiguration);
		final SnmpGetCriterion criterion = SnmpGetCriterion.builder().oid(TEST_OID).build();
		when(
			requestExecutor.executeSNMPGet(
				anyString(),
				any(),
				anyString(),
				anyBoolean(),
				same(telemetryManager.getRequestStats())
			)
		).thenReturn("value");
		final CriterionTestResult result = extension.processCriterion(criterion, "connector1", telemetryManager, true);
		assertNotNull(result);
	}

	@Test
	void testProcessCriterionSnmpGetNext() throws Exception {
		final TelemetryManager telemetryManager = createTelemetryManager(snmpConfiguration);
		final SnmpGetNextCriterion criterion = SnmpGetNextCriterion.builder().oid(TEST_OID).build();
		when(
			requestExecutor.executeSNMPGetNext(
				anyString(),
				any(),
				anyString(),
				anyBoolean(),
				same(telemetryManager.getRequestStats())
			)
		).thenReturn("value");
		final CriterionTestResult result = extension.processCriterion(criterion, "connector1", telemetryManager, true);
		assertNotNull(result);
	}

	@Test
	void testIsSupportedConfigurationType() {
		assertTrue(extension.isSupportedConfigurationType("snmp"));
		assertTrue(extension.isSupportedConfigurationType("SNMP"));
		assertFalse(extension.isSupportedConfigurationType("wbem"));
	}

	@Test
	void testGetConfigurationToSourceMapping() {
		final var mapping = extension.getConfigurationToSourceMapping();
		assertNotNull(mapping);
		assertTrue(mapping.containsKey(ISnmpConfiguration.class));
		assertEquals(2, mapping.get(ISnmpConfiguration.class).size());
	}

	@Test
	void testExecuteQueryGet() throws Exception {
		final ObjectMapper mapper = new ObjectMapper();
		final JsonNode queryNode = mapper.readTree("{\"action\": \"get\", \"oid\": \"1.3.6.1\"}");
		when(snmpConfiguration.getHostname()).thenReturn(HOSTNAME);
		when(requestExecutor.executeSNMPGet(anyString(), any(), anyString(), anyBoolean(), isNull())).thenReturn("result");
		final String result = extension.executeQuery(snmpConfiguration, queryNode);
		assertEquals("result", result);
	}

	@Test
	void testExecuteQueryGetNext() throws Exception {
		final ObjectMapper mapper = new ObjectMapper();
		final JsonNode queryNode = mapper.readTree("{\"action\": \"getnext\", \"oid\": \"1.3.6.1\"}");
		when(snmpConfiguration.getHostname()).thenReturn(HOSTNAME);
		when(requestExecutor.executeSNMPGetNext(anyString(), any(), anyString(), anyBoolean(), isNull())).thenReturn(
			"result"
		);
		final String result = extension.executeQuery(snmpConfiguration, queryNode);
		assertEquals("result", result);
	}

	@Test
	void testExecuteQueryWalk() throws Exception {
		final ObjectMapper mapper = new ObjectMapper();
		final JsonNode queryNode = mapper.readTree("{\"action\": \"walk\", \"oid\": \"1.3.6.1\"}");
		when(snmpConfiguration.getHostname()).thenReturn(HOSTNAME);
		when(requestExecutor.executeSNMPWalk(anyString(), any(), anyString(), anyBoolean(), isNull())).thenReturn(
			"walk-result"
		);
		final String result = extension.executeQuery(snmpConfiguration, queryNode);
		assertEquals("walk-result", result);
	}

	@Test
	void testExecuteQueryTable() throws Exception {
		final ObjectMapper mapper = new ObjectMapper();
		final JsonNode queryNode = mapper.readTree(
			"{\"action\": \"table\", \"oid\": \"1.3.6.1\", \"columns\": [\"1\", \"2\"]}"
		);
		when(snmpConfiguration.getHostname()).thenReturn(HOSTNAME);
		when(requestExecutor.executeSNMPTable(anyString(), any(String[].class), any(), anyString(), anyBoolean(), isNull()))
			.thenReturn(List.of(List.of("a", "b")));
		final String result = extension.executeQuery(snmpConfiguration, queryNode);
		assertNotNull(result);
	}

	@Test
	void testExecuteQueryInvalidAction() throws Exception {
		final ObjectMapper mapper = new ObjectMapper();
		final JsonNode queryNode = mapper.readTree("{\"action\": \"invalid\", \"oid\": \"1.3.6.1\"}");
		when(snmpConfiguration.getHostname()).thenReturn(HOSTNAME);
		// Should not throw because the exception is caught internally
		final String result = extension.executeQuery(snmpConfiguration, queryNode);
		assertEquals("Failed Executing SNMP query", result);
	}

	@Test
	void testNewObjectMapper() {
		assertNotNull(AbstractSnmpExtension.newObjectMapper());
	}
}
