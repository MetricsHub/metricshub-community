package org.metricshub.agent.opamp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.config.CentralAuthConfig;
import org.metricshub.agent.config.CentralConfig;
import org.metricshub.agent.config.OpAmpConfig;
import org.metricshub.agent.config.UpgradeConfig;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.context.AgentInfo;
import org.metricshub.agent.fleet.AgentCredentialStore;
import org.metricshub.agent.fleet.AgentInstanceUid;
import org.metricshub.agent.fleet.AgentStatus;
import org.metricshub.agent.fleet.AgentStatus.Channel;
import org.metricshub.agent.fleet.AgentStatus.ChannelState;
import org.metricshub.agent.fleet.EnrollmentCoordinator;
import org.metricshub.agent.upgrade.runner.DeploymentDetector;
import org.metricshub.opamp.client.OpampClient;
import org.metricshub.opamp.client.OpampClientSettings;
import org.metricshub.opamp.proto.AgentDescription;
import org.metricshub.opamp.proto.KeyValue;
import org.metricshub.web.AgentContextHolder;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OpAmpServiceTest {

	private static final String ENDPOINT = "https://opamp.example.com/v1/opamp";

	@Mock
	private AgentContextHolder agentContextHolder;

	@Mock
	private AgentContext agentContext;

	@Mock
	private AgentInfo agentInfo;

	@Mock
	private OpampClient client;

	private AgentConfig agentConfig;
	private AtomicReference<OpampClientSettings> capturedSettings;
	private OpAmpService opAmpService;
	private int factoryInvocations;

	@BeforeEach
	void setUp() {
		agentConfig = AgentConfig.builder().build();
		capturedSettings = new AtomicReference<>();
		factoryInvocations = 0;

		when(agentContextHolder.getAgentContext()).thenReturn(agentContext);
		when(agentContext.getAgentConfig()).thenAnswer(_ -> agentConfig);
		when(agentContext.getAgentInfo()).thenReturn(agentInfo);
		when(agentInfo.getAttributes()).thenReturn(
			Map.of("service.name", "MetricsHub Agent", "version", "3.9.05", "host.name", "test-host")
		);
		when(client.isStarted()).thenReturn(true);

		opAmpService = new OpAmpService(agentContextHolder, settings -> {
			capturedSettings.set(settings);
			factoryInvocations++;
			return client;
		});
		stubDeploymentDetection(opAmpService);
	}

	/**
	 * Replaces the real deployment probes with an always-failing fake, so unit tests never run
	 * dpkg/rpm/registry commands.
	 *
	 * @param service the service under test
	 */
	private static void stubDeploymentDetection(final OpAmpService service) {
		service.setDeploymentDetector(new DeploymentDetector(command -> false));
	}

	@Test
	void indeterminateDeploymentDetectionShouldStillReportTheDescription() {
		agentConfig.setCentral(CentralConfig.builder().enabled(true).opamp(enabledConfig(ENDPOINT)).build());
		opAmpService.setDeploymentDetector(new DeploymentDetector(command -> {
			throw new DeploymentDetector.DetectionIndeterminateException("Simulated probe timeout");
		}));

		opAmpService.supervise();

		// The description is still reported (with installer.type omitted):
		// an indeterminate detection must not break the supervision tick.
		verify(client, times(1)).start();
		verify(client, atLeastOnce()).setAgentDescription(any());
	}

	@Test
	void reportedDescriptionShouldCarryTheConfiguredAgentAttributes() {
		final OpAmpConfig opAmpConfig = enabledConfig(ENDPOINT);
		agentConfig.setCentral(
			CentralConfig.builder()
				.enabled(true)
				.attributes(Map.of("fleet", "emea", "site", "opamp-site"))
				.opamp(opAmpConfig)
				.build()
		);
		agentConfig.setAttributes(Map.of("site", "data-center-1", "host.name", "configured-host"));

		opAmpService.supervise();

		final ArgumentCaptor<AgentDescription> captor = ArgumentCaptor.forClass(AgentDescription.class);
		verify(client, atLeastOnce()).setAgentDescription(captor.capture());
		final AgentDescription description = captor.getValue();

		assertEquals(
			"opamp-site",
			attributeValue(description.getNonIdentifyingAttributesList(), "site"),
			"The opamp: attributes must win over the agent-level ones"
		);
		assertEquals(
			"emea",
			attributeValue(description.getNonIdentifyingAttributesList(), "fleet"),
			"An attribute defined only under opamp: must reach the OpAMP server"
		);
		assertEquals(
			"configured-host",
			attributeValue(description.getIdentifyingAttributesList(), "host.name"),
			"A configured attribute must override the pre-built one"
		);
		assertEquals(
			"MetricsHub Agent",
			attributeValue(description.getIdentifyingAttributesList(), "service.name"),
			"The pre-built attributes are still reported"
		);
	}

	private static String attributeValue(final List<KeyValue> attributes, final String key) {
		return attributes.stream()
			.filter(keyValue -> keyValue.getKey().equals(key))
			.map(keyValue -> keyValue.getValue().getStringValue())
			.findFirst()
			.orElse(null);
	}

	private static OpAmpConfig enabledConfig(final String endpoint) {
		return OpAmpConfig.builder().enabled(true).endpoint(endpoint).build();
	}

	@Test
	void disabledConfigurationShouldNotStartTheClient() {
		opAmpService.supervise();

		assertEquals(0, factoryInvocations);
	}

	@Test
	void anIdentityFoundEnrolledWhenStartingShouldNotReconnectAtTheNextTick() {
		final EnrollmentCoordinator enrollment = mock(EnrollmentCoordinator.class);
		// Not ready when the state is computed, found ready while starting (an identity already persisted)
		when(enrollment.isReady()).thenReturn(false, true);
		when(enrollment.ready(agentContext)).thenReturn(true);
		opAmpService.setEnrollment(enrollment);
		agentConfig.setCentral(
			CentralConfig.builder()
				.enabled(true)
				.opamp(enabledConfig(ENDPOINT))
				.auth(CentralAuthConfig.builder().issuerUrl("https://issuer.example.com").enrollmentKey("used").build())
				.build()
		);

		opAmpService.supervise();
		opAmpService.supervise();

		assertEquals(1, factoryInvocations);
		verify(client, never()).stop(any());
	}

	@Test
	void aNewEnrollmentKeyOnceEnrolledShouldNotReconnect() {
		final EnrollmentCoordinator enrollment = mock(EnrollmentCoordinator.class);
		when(enrollment.ready(agentContext)).thenReturn(true);
		when(enrollment.isReady()).thenReturn(true);
		opAmpService.setEnrollment(enrollment);
		agentConfig.setCentral(
			CentralConfig.builder()
				.enabled(true)
				.opamp(enabledConfig(ENDPOINT))
				.auth(CentralAuthConfig.builder().issuerUrl("https://issuer.example.com").enrollmentKey("first").build())
				.build()
		);
		opAmpService.supervise();

		// The key is consumed: removing or replacing it changes nothing
		agentConfig.getCentral().getAuth().setEnrollmentKey(null);
		opAmpService.supervise();

		assertEquals(1, factoryInvocations);
		verify(client, never()).stop(any());
	}

	@Test
	void aNewKeyOrCertificateShouldReachTheEnrollmentWhateverTheChannel() {
		final EnrollmentCoordinator enrollment = mock(EnrollmentCoordinator.class);
		opAmpService.setEnrollment(enrollment);
		agentConfig.setCentral(
			CentralConfig.builder()
				.enabled(true)
				.opamp(OpAmpConfig.builder().build())
				.auth(CentralAuthConfig.builder().issuerUrl("https://issuer.example.com").enrollmentKey("refused").build())
				.build()
		);
		opAmpService.supervise();

		// Not enrolled: a new key is reconciled, the channel disabled
		agentConfig.getCentral().getAuth().setEnrollmentKey("new");
		opAmpService.supervise();
		verify(enrollment, times(2)).ready(agentContext);

		// Enrolled: Central's certificate, which the token provider uses whatever the channels override
		when(enrollment.isReady()).thenReturn(true);
		opAmpService.supervise();
		agentConfig.getCentral().setCertificateFile("/tmp/central-ca.pem");
		opAmpService.supervise();
		verify(enrollment, times(4)).ready(agentContext);
	}

	@Test
	void aDisabledChannelShouldStillReconcileTheEnrollment() {
		final EnrollmentCoordinator enrollment = mock(EnrollmentCoordinator.class);
		opAmpService.setEnrollment(enrollment);
		agentConfig.setCentral(CentralConfig.builder().enabled(true).opamp(OpAmpConfig.builder().build()).build());

		opAmpService.supervise();

		verify(enrollment).ready(agentContext);
		assertEquals(0, factoryInvocations);
	}

	@Test
	void aReloadAddingCentralAuthShouldWaitForTheEnrollment() {
		final EnrollmentCoordinator enrollment = mock(EnrollmentCoordinator.class);
		when(enrollment.ready(agentContext)).thenReturn(true, false, true);
		opAmpService.setEnrollment(enrollment);
		agentConfig.setCentral(CentralConfig.builder().enabled(true).opamp(enabledConfig(ENDPOINT)).build());
		opAmpService.supervise();
		assertEquals(1, factoryInvocations);

		// Same channel settings, a new central.auth
		agentConfig.getCentral().setAuth(CentralAuthConfig.builder().issuerUrl("https://issuer.example.com").build());
		opAmpService.supervise();
		verify(client, times(1)).stop(any());
		assertEquals(1, factoryInvocations, "nothing connects before the enrollment");

		opAmpService.supervise();
		assertEquals(2, factoryInvocations);
	}

	@Test
	void enabledConfigurationShouldStartTheClientOnce() {
		agentConfig.setCentral(CentralConfig.builder().enabled(true).opamp(enabledConfig(ENDPOINT)).build());

		opAmpService.supervise();
		opAmpService.supervise();

		assertEquals(1, factoryInvocations);
		verify(client, times(1)).start();
		// Description and health are reported before start and refreshed on every tick
		verify(client, times(3)).setAgentDescription(any());
		verify(client, times(3)).setHealth(any());
		assertEquals(URI.create(ENDPOINT), capturedSettings.get().getEndpoint());
	}

	@Test
	void anAgentNotEnrolledYetShouldNotStartTheClientUntilItIs() {
		final EnrollmentCoordinator enrollment = mock(EnrollmentCoordinator.class);
		when(enrollment.ready(agentContext)).thenReturn(false, true);
		opAmpService.setEnrollment(enrollment);
		agentConfig.setCentral(CentralConfig.builder().enabled(true).opamp(enabledConfig(ENDPOINT)).build());

		opAmpService.supervise();
		assertEquals(0, factoryInvocations);

		opAmpService.supervise();
		assertEquals(1, factoryInvocations);
	}

	@Test
	void theStatusFileShouldFollowWhatTheSupervisorDoes() {
		final AgentStatus status = mock(AgentStatus.class);
		opAmpService.setStatus(status);
		final EnrollmentCoordinator enrollment = mock(EnrollmentCoordinator.class);
		// Not enrolled for the first three ticks
		when(enrollment.ready(agentContext)).thenReturn(false, false, false, true);
		opAmpService.setEnrollment(enrollment);

		opAmpService.supervise();
		verify(status).set(Channel.OPAMP, null, ChannelState.DISABLED);

		agentConfig.setCentral(
			CentralConfig.builder().enabled(true).opamp(OpAmpConfig.builder().enabled(true).build()).build()
		);
		opAmpService.supervise();
		verify(status).set(Channel.OPAMP, null, ChannelState.NO_ENDPOINT);

		agentConfig.setCentral(CentralConfig.builder().enabled(true).opamp(enabledConfig(ENDPOINT)).build());
		opAmpService.supervise();
		verify(status).set(Channel.OPAMP, null, ChannelState.WAITING);

		opAmpService.supervise();
		// Before the start: a callback of the new client is never ignored
		final InOrder order = inOrder(status, client);
		order.verify(status).set(Channel.OPAMP, capturedSettings.get(), ChannelState.CONNECTING);
		order.verify(client).start();
	}

	@Test
	void theCallbacksShouldReportForTheirOwnClientOnly() {
		final AgentStatus status = mock(AgentStatus.class);
		opAmpService.setStatus(status);
		agentConfig.setCentral(CentralConfig.builder().enabled(true).opamp(enabledConfig(ENDPOINT)).build());
		opAmpService.supervise();
		final OpampClientSettings former = capturedSettings.get();
		agentConfig.setCentral(
			CentralConfig.builder().enabled(true).opamp(enabledConfig("https://other.example.com/v1/opamp")).build()
		);
		opAmpService.supervise();
		final OpampClientSettings current = capturedSettings.get();

		final OpAmpService.LoggingCallbacks callbacks = new OpAmpService.LoggingCallbacks(status, current);
		callbacks.onConnect();
		callbacks.onConnectFailed(new IllegalStateException("refused"), Duration.ofSeconds(1));

		verify(status).set(Channel.OPAMP, former, ChannelState.CONNECTING);
		verify(status).set(Channel.OPAMP, current, ChannelState.CONNECTING);
		verify(status).report(Channel.OPAMP, current, ChannelState.CONNECTED);
		verify(status).report(Channel.OPAMP, current, ChannelState.CONNECTING);
		// The former client's callbacks name another client than the one the status file follows now
		assertFalse(former == current);
	}

	@Test
	void enabledConfigurationWithoutEndpointShouldNotStartTheClient() {
		agentConfig.setCentral(
			CentralConfig.builder().enabled(true).opamp(OpAmpConfig.builder().enabled(true).build()).build()
		);

		opAmpService.supervise();

		assertEquals(0, factoryInvocations);
	}

	@Test
	void configurationChangeShouldRebuildTheClient() {
		agentConfig.setCentral(CentralConfig.builder().enabled(true).opamp(enabledConfig(ENDPOINT)).build());
		opAmpService.supervise();

		agentConfig.setCentral(
			CentralConfig.builder().enabled(true).opamp(enabledConfig("https://other.example.com/v1/opamp")).build()
		);
		opAmpService.supervise();

		assertEquals(2, factoryInvocations);
		verify(client, times(1)).stop("OpAMP configuration changed");
		assertEquals(URI.create("https://other.example.com/v1/opamp"), capturedSettings.get().getEndpoint());
	}

	@Test
	void disablingShouldStopTheClient() {
		agentConfig.setCentral(CentralConfig.builder().enabled(true).opamp(enabledConfig(ENDPOINT)).build());
		opAmpService.supervise();

		agentConfig.setCentral(
			CentralConfig.builder().enabled(true).opamp(OpAmpConfig.builder().enabled(false).build()).build()
		);
		opAmpService.supervise();

		assertEquals(1, factoryInvocations);
		verify(client, times(1)).stop("OpAMP configuration changed");
	}

	@Test
	void shutdownShouldStopTheClient() {
		agentConfig.setCentral(CentralConfig.builder().enabled(true).opamp(enabledConfig(ENDPOINT)).build());
		opAmpService.supervise();

		opAmpService.shutdown();

		verify(client, times(1)).stop("Agent shutting down");
	}

	@Test
	void clientStartFailureShouldBeContained() {
		agentConfig.setCentral(CentralConfig.builder().enabled(true).opamp(enabledConfig(ENDPOINT)).build());
		final OpAmpService failingService = new OpAmpService(agentContextHolder, _ -> {
			throw new IllegalStateException("Simulated client creation failure");
		});
		stubDeploymentDetection(failingService);
		final AgentStatus status = mock(AgentStatus.class);
		failingService.setStatus(status);

		failingService.supervise();

		verify(client, never()).start();
		// Never the value of the client it replaces: retried at the next tick
		verify(status).set(Channel.OPAMP, null, ChannelState.CONNECTING);
	}

	@Test
	void failedStartShouldReleaseTheClientResources() {
		agentConfig.setCentral(CentralConfig.builder().enabled(true).opamp(enabledConfig(ENDPOINT)).build());
		org.mockito.Mockito.doThrow(new IllegalStateException("Simulated start failure")).when(client).start();

		opAmpService.supervise();

		verify(client, times(1)).stop("OpAMP client startup failed");
	}

	@Test
	void startupFailureShouldBeRetriedOnTheNextTick() {
		agentConfig.setCentral(CentralConfig.builder().enabled(true).opamp(enabledConfig(ENDPOINT)).build());
		final AtomicReference<Boolean> failFirstAttempt = new AtomicReference<>(true);
		final OpAmpService retryingService = new OpAmpService(agentContextHolder, _ -> {
			factoryInvocations++;
			if (Boolean.TRUE.equals(failFirstAttempt.getAndSet(false))) {
				throw new IllegalStateException("Simulated transient startup failure");
			}
			return client;
		});
		stubDeploymentDetection(retryingService);

		retryingService.supervise();
		// The transient failure is retried with the unchanged configuration
		retryingService.supervise();

		assertEquals(2, factoryInvocations);
		verify(client, times(1)).start();
	}

	@Test
	void invalidDurationsShouldFallBackToDefaults() {
		final OpAmpConfig config = OpAmpConfig.builder()
			.enabled(true)
			.endpoint(ENDPOINT)
			.pollInterval(0)
			.requestTimeout(-5)
			.build();

		final OpampClientSettings settings = opAmpService.buildSettings(config);

		assertEquals(Duration.ofSeconds(OpAmpConfig.DEFAULT_POLL_INTERVAL), settings.getPollInterval());
		assertEquals(Duration.ofSeconds(OpAmpConfig.DEFAULT_REQUEST_TIMEOUT), settings.getRequestTimeout());
	}

	@Test
	void withCentralAuthEachPostShouldCarryTheCurrentTokenAndA401DropIt() {
		final EnrollmentCoordinator enrollment = mock(EnrollmentCoordinator.class);
		when(enrollment.headers(eq(Map.of("X-Site", "a")), anyLong())).thenReturn(
			Map.of("X-Site", "a", "Authorization", "Bearer one"),
			Map.of("X-Site", "a", "Authorization", "Bearer two")
		);
		// The generation of the token provider when the client is built, then a reload moves the issuer
		when(enrollment.tokenGeneration()).thenReturn(7L, 8L);
		opAmpService.setEnrollment(enrollment);
		final OpAmpConfig config = OpAmpConfig.builder()
			.enabled(true)
			.endpoint(ENDPOINT)
			.headers(Map.of("X-Site", "a"))
			.build();

		final OpampClientSettings settings = opAmpService.buildSettings(config, true);

		assertEquals("Bearer one", settings.currentHeaders().get("Authorization"));
		assertEquals("Bearer two", settings.currentHeaders().get("Authorization"));
		verify(enrollment, times(2)).headers(Map.of("X-Site", "a"), 7L);
		settings.getOnUnauthorized().run();
		// The token of the refused POST, never a newer one
		verify(enrollment).invalidateToken("Bearer two");
		assertFalse(settings.isAcceptsNewInstanceUid(), "the uid is the enrolled one");

		opAmpService.setEnrolledIdentity(() -> false);
		final OpampClientSettings without = opAmpService.buildSettings(config, false);
		assertEquals(Map.of("X-Site", "a"), without.currentHeaders());
		assertTrue(without.isAcceptsNewInstanceUid());
	}

	@Test
	void onlyAReadyIdentityShouldKeepItsUid(@TempDir final Path security) throws Exception {
		final AgentCredentialStore store = new AgentCredentialStore(security);
		assertFalse(OpAmpService.hasReadyIdentity(store), "nothing stored");

		store.beginAttempt(
			"a5ccfb10-f1fa-4ae9-803d-32bd1b74b49d",
			"cmVjb3ZlcnlyZWNvdmVyeXJlY292ZXJ5cmVjb3Zlcnk".getBytes()
		);
		assertFalse(OpAmpService.hasReadyIdentity(store), "a pending attempt holds no uid yet");

		store.complete("0192a6f4-7c1e-7b3a-9f20-4d5e6a7b8c91", "c2VjcmV0c2VjcmV0c2VjcmV0c2VjcmV0c2VjcmV0c2U".toCharArray());
		assertTrue(OpAmpService.hasReadyIdentity(store));
	}

	@Test
	void anEnrolledIdentityShouldKeepItsUidEvenWithoutCentralAuth() {
		opAmpService.setEnrolledIdentity(() -> true);
		final OpAmpConfig config = OpAmpConfig.builder().enabled(true).endpoint(ENDPOINT).build();

		assertFalse(opAmpService.buildSettings(config, false).isAcceptsNewInstanceUid());
	}

	@Test
	void upgradeAdapterSinkShouldBeReboundOnEveryClientBuild() {
		final org.metricshub.agent.upgrade.UpgradeManager upgradeManager = mock(
			org.metricshub.agent.upgrade.UpgradeManager.class
		);
		final org.metricshub.agent.upgrade.opamp.OpampUpgradeAdapter adapter = new org.metricshub.agent.upgrade.opamp.OpampUpgradeAdapter(
			upgradeManager
		);
		final org.metricshub.opamp.client.packages.PackageStatusSink clientSink = mock(
			org.metricshub.opamp.client.packages.PackageStatusSink.class
		);
		when(client.packageStatusSink()).thenReturn(clientSink);

		final OpAmpService service = new OpAmpService(agentContextHolder, adapter, _ -> {
			factoryInvocations++;
			return client;
		});
		stubDeploymentDetection(service);
		agentConfig.setCentral(CentralConfig.builder().enabled(true).opamp(enabledConfig(ENDPOINT)).build());

		service.supervise();

		verify(client).setPackagesHandler(adapter);
		verify(client).packageStatusSink();
	}

	@Test
	void packagesHandlerShouldNotBeRegisteredWhenUpgradesAreDisabled() {
		final org.metricshub.opamp.client.packages.OpampPackagesHandler handler = mock(
			org.metricshub.opamp.client.packages.OpampPackagesHandler.class
		);
		final OpAmpService service = new OpAmpService(agentContextHolder, handler, _ -> {
			factoryInvocations++;
			return client;
		});
		stubDeploymentDetection(service);
		agentConfig.setCentral(
			CentralConfig.builder()
				.enabled(true)
				.opamp(enabledConfig(ENDPOINT))
				.upgrade(UpgradeConfig.builder().enabled(false).build())
				.build()
		);

		service.supervise();

		verify(client, never()).setPackagesHandler(any());
		verify(client, times(1)).start();
	}

	@Test
	void buildSettingsShouldMapTheConfiguration() {
		final OpAmpConfig config = OpAmpConfig.builder()
			.enabled(true)
			.endpoint(" " + ENDPOINT + " ")
			.headers(Map.of("Authorization", "Bearer token"))
			.certificateFile("/tmp/ca.pem")
			.pollInterval(60)
			.requestTimeout(15)
			.reportHealth(false)
			.build();

		final OpampClientSettings settings = opAmpService.buildSettings(config);

		assertEquals(URI.create(ENDPOINT), settings.getEndpoint());
		assertEquals(Map.of("Authorization", "Bearer token"), settings.getHeaders());
		assertEquals("/tmp/ca.pem", settings.getCertificateFile());
		assertEquals(Duration.ofSeconds(60), settings.getPollInterval());
		assertEquals(Duration.ofSeconds(15), settings.getRequestTimeout());
		assertEquals(false, settings.isReportHealth());
		assertEquals(List.of(AgentInstanceUid.FILENAME), List.of(settings.getInstanceUidFile().getFileName().toString()));
	}

	@Test
	void buildSettingsShouldIgnoreHeadersWithoutAValue() {
		// A YAML entry without a value (Authorization:) deserializes to a null value; the HTTP
		// client rejects null header values, so one bad entry must not fail every poll.
		final Map<String, String> headers = new java.util.HashMap<>();
		headers.put("Authorization", null);
		headers.put("X-Tenant", "kept");
		final OpAmpConfig config = OpAmpConfig.builder().enabled(true).endpoint(ENDPOINT).headers(headers).build();

		final OpampClientSettings settings = opAmpService.buildSettings(config);

		assertEquals(Map.of("X-Tenant", "kept"), settings.getHeaders());
	}
}
