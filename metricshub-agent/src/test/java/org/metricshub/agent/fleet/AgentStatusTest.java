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

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.agent.config.CentralConfig;
import org.metricshub.agent.fleet.AgentStatus.Channel;
import org.metricshub.agent.fleet.AgentStatus.ChannelState;
import org.metricshub.engine.common.helpers.JsonHelper;

class AgentStatusTest {

	private static final String AGENT_UID = "0192a6f4-7c1e-7b3a-9f20-4d5e6a7b8c91";
	private static final String ISSUER = "https://central.example.com";
	private static final String OTHER_ISSUER = "https://central.example.org";
	private static final ObjectMapper JSON = new ObjectMapper();

	@TempDir
	Path directory;

	/**
	 * Waits until the status file of a directory holds a value.
	 *
	 * @param in    the security directory
	 * @param field the field
	 * @param value its expected value
	 * @return the whole file
	 */
	static JsonNode awaitStatus(final Path in, final String field, final String value) {
		return await().atMost(10, TimeUnit.SECONDS)
			.until(() -> read(in), node -> node != null && value.equals(node.path(field).asText(null)));
	}

	/**
	 * @param in the security directory
	 * @return its status file, {@code null} when missing or being replaced
	 */
	static JsonNode read(final Path in) {
		try {
			return JSON.readTree(Files.readAllBytes(in.resolve(AgentCredentialStore.STATUS_FILENAME)));
		} catch (IOException e) {
			return null;
		}
	}

	private final List<AgentStatus> statuses = new ArrayList<>();

	private AgentStatus status(final AgentCredentialStore store) {
		final AgentStatus status = new AgentStatus(() -> store, Duration.ofMillis(10));
		statuses.add(status);
		return status;
	}

	@AfterEach
	void lastWrites() {
		lastWrites(statuses);
	}

	/**
	 * Ends the statuses' writes, the one in progress included: nothing is written any more into the directory JUnit
	 * deletes.
	 *
	 * @param statuses the statuses of the test
	 */
	static void lastWrites(final List<AgentStatus> statuses) {
		for (final AgentStatus status : statuses) {
			status.startupFailed(new IllegalStateException("The test ended."));
		}
	}

	@Test
	void nothingShouldBeWrittenBeforeCentralIsActive() throws Exception {
		final Path security = directory.resolve("security");
		final AgentStatus status = status(new AgentCredentialStore(security));

		status.set(Channel.OPAMP, null, ChannelState.DISABLED);
		status.set(Channel.TUNNEL, null, ChannelState.NO_ENDPOINT);
		status.disabled();
		Thread.sleep(200);

		assertFalse(Files.exists(security), "no file and no directory without Central");
	}

	@Test
	void theTransitionsShouldBeWrittenFlatForSed() throws Exception {
		final AgentStatus status = status(new AgentCredentialStore(directory));
		final Object opamp = new Object();
		final Object tunnel = new Object();
		final long before = System.currentTimeMillis() / 1000;

		status.activate(ISSUER, "1.0.00", false);
		status.enrolling("", "");
		awaitStatus(directory, "state", "enrolling");
		status.enrolled(AGENT_UID);
		status.set(Channel.OPAMP, opamp, ChannelState.CONNECTING);
		status.set(Channel.TUNNEL, tunnel, ChannelState.CONNECTING);
		status.report(Channel.OPAMP, opamp, ChannelState.CONNECTED);
		awaitStatus(directory, "opamp", "connected");
		assertEquals("enrolled", read(directory).path("state").asText(), "the tunnel is not connected yet");
		status.report(Channel.TUNNEL, tunnel, ChannelState.CONNECTED);
		awaitStatus(directory, "state", "connected");

		final String written = Files.readString(directory.resolve(AgentCredentialStore.STATUS_FILENAME));
		// What install.sh reads, with sed and no jq
		assertEquals("connected", sed(written, "\"state\":\"([a-z_]*)\""));
		assertEquals("connected", sed(written, "\"tunnel\":\"([a-z_]*)\""));
		assertEquals(AGENT_UID, sed(written, "\"agent_uid\":\"([0-9a-f-]*)\""));
		assertTrue(Long.parseLong(sed(written, "\"started_at\":([0-9]*)")) <= before);
		assertTrue(Long.parseLong(sed(written, "\"updated_at\":([0-9]*)")) >= before);
		final List<String> keys = new ArrayList<>();
		JSON.readTree(written).fieldNames().forEachRemaining(keys::add);
		assertEquals(
			List.of(
				"state",
				"reason",
				"opamp",
				"tunnel",
				"agent_uid",
				"issuer_url",
				"agent_version",
				"pid",
				"started_at",
				"updated_at",
				"message"
			),
			keys
		);
		assertTrue(written.startsWith("{\"state\":\"connected\",\"reason\":\"\""), written);
		assertTrue(written.endsWith(",\"message\":\"\"}"), written);
		assertEquals(ProcessHandle.current().pid(), JSON.readTree(written).path("pid").asLong());
		assertEquals(ISSUER, JSON.readTree(written).path("issuer_url").asText());
		assertEquals("1.0.00", JSON.readTree(written).path("agent_version").asText());

		// A channel lost: back to enrolled; a disabled one does not count, and with both off, enrolled is final
		status.report(Channel.OPAMP, opamp, ChannelState.CONNECTING);
		awaitStatus(directory, "state", "enrolled");
		status.set(Channel.OPAMP, null, ChannelState.DISABLED);
		awaitStatus(directory, "state", "connected");
		status.set(Channel.TUNNEL, null, ChannelState.NO_ENDPOINT);
		awaitStatus(directory, "state", "enrolled");
	}

	private static String sed(final String written, final String expression) {
		final Matcher matcher = Pattern.compile(".*" + expression + ".*").matcher(written);
		assertTrue(matcher.matches(), written);
		return matcher.group(1);
	}

	@Test
	void onlyAChangeShouldBeWritten() throws Exception {
		final AtomicInteger writes = new AtomicInteger();
		final AgentStatus status = status(new AgentCredentialStore(directory, name -> writes.incrementAndGet()));

		status.activate(ISSUER, "1.0.00", false);
		status.enrolled(AGENT_UID);
		awaitStatus(directory, "state", "enrolled");
		// The OpAMP supervisor waiting again every tick, the same settings activated again
		status.set(Channel.OPAMP, null, ChannelState.WAITING);
		status.activate(ISSUER, "1.0.00", false);
		status.enrolled(AGENT_UID);
		Thread.sleep(200);

		assertEquals(1, writes.get());
		status.set(Channel.OPAMP, null, ChannelState.DISABLED);
		awaitStatus(directory, "opamp", "disabled");
		assertEquals(2, writes.get());
	}

	@Test
	void aReplacedClientShouldChangeNothing() {
		final AgentStatus status = status(new AgentCredentialStore(directory));
		final Object former = new Object();
		final Object current = new Object();
		status.activate(ISSUER, "1.0.00", false);
		status.enrolled(AGENT_UID);
		status.set(Channel.OPAMP, former, ChannelState.CONNECTING);
		status.set(Channel.OPAMP, current, ChannelState.CONNECTING);

		status.report(Channel.OPAMP, former, ChannelState.CONNECTED);
		status.superseded(former);
		status.set(Channel.TUNNEL, null, ChannelState.DISABLED);

		final JsonNode written = awaitStatus(directory, "tunnel", "disabled");
		assertEquals("connecting", written.path("opamp").asText());
		assertEquals("enrolled", written.path("state").asText());
		assertEquals("", written.path("reason").asText());
	}

	@Test
	void aSupersededTunnelShouldSayWhyUntilItRegistersAgain() {
		final AgentStatus status = status(new AgentCredentialStore(directory));
		final Object tunnel = new Object();
		status.activate(ISSUER, "1.0.00", false);
		status.enrolled(AGENT_UID);
		status.set(Channel.TUNNEL, tunnel, ChannelState.CONNECTING);
		status.report(Channel.TUNNEL, tunnel, ChannelState.CONNECTED);

		status.superseded(tunnel);
		final JsonNode superseded = awaitStatus(directory, "reason", "superseded");
		assertEquals("connecting", superseded.path("tunnel").asText());
		assertEquals("enrolled", superseded.path("state").asText());

		status.report(Channel.TUNNEL, tunnel, ChannelState.CONNECTED);
		assertEquals("connected", awaitStatus(directory, "reason", "").path("tunnel").asText());

		// Superseded again, then turned off before it reconnects
		status.superseded(tunnel);
		awaitStatus(directory, "reason", "superseded");
		status.set(Channel.TUNNEL, null, ChannelState.DISABLED);
		assertEquals("disabled", awaitStatus(directory, "reason", "").path("tunnel").asText());
	}

	@Test
	void aReplacedTokenProviderShouldChangeNothingAndClearWhatItLearnt() {
		final AgentStatus status = status(new AgentCredentialStore(directory));
		final Object former = new Object();
		final Object current = new Object();
		status.activate(ISSUER, "1.0.00", false);
		status.enrolled(AGENT_UID);
		status.tokenProvider(former);
		status.suspended(former, true);
		awaitStatus(directory, "reason", "workspace_suspended");

		// A reload moves the issuer: the former provider's suspension is the former issuer's, and so are its late answers
		status.activate(OTHER_ISSUER, "1.0.00", true);
		assertEquals("", awaitStatus(directory, "issuer_url", OTHER_ISSUER).path("reason").asText());
		status.suspended(former, true);
		status.tokenProvider(current);
		status.suspended(former, true);
		status.set(Channel.OPAMP, null, ChannelState.CONNECTING);
		assertEquals("", awaitStatus(directory, "opamp", "connecting").path("reason").asText(), "a late refusal");

		status.suspended(current, true);
		awaitStatus(directory, "reason", "workspace_suspended");
		status.suspended(former, false);
		status.set(Channel.OPAMP, null, ChannelState.WAITING);
		assertEquals("workspace_suspended", awaitStatus(directory, "opamp", "waiting").path("reason").asText());
	}

	@Test
	void aNewIssuerShouldNeverBeConnectedThroughTheFormerClients() {
		final AgentStatus status = status(new AgentCredentialStore(directory));
		final Object tunnel = new Object();
		status.activate(ISSUER, "1.0.00", false);
		status.enrolled(AGENT_UID);
		status.set(Channel.OPAMP, null, ChannelState.DISABLED);
		status.set(Channel.TUNNEL, tunnel, ChannelState.CONNECTED);
		awaitStatus(directory, "state", "connected");

		// Revoked: the tunnel's socket stays open, nothing reports it
		status.revoked("The agent credential was refused by Central (invalid_client).");
		awaitStatus(directory, "state", "revoked");
		status.activate(OTHER_ISSUER, "1.0.00", true);
		JsonNode written = awaitStatus(directory, "issuer_url", OTHER_ISSUER);
		assertEquals("enrolled", written.path("state").asText());
		assertEquals("connecting", written.path("tunnel").asText());

		// The former tunnel registers again before its supervisor replaced it: not the new settings' client
		status.report(Channel.TUNNEL, tunnel, ChannelState.CONNECTED);
		status.set(Channel.OPAMP, null, ChannelState.NO_ENDPOINT);
		assertEquals("connecting", awaitStatus(directory, "opamp", "no_endpoint").path("tunnel").asText());

		// Connected again once the replacement registers, then moved again
		final Object replacement = new Object();
		status.set(Channel.TUNNEL, replacement, ChannelState.CONNECTING);
		status.report(Channel.TUNNEL, replacement, ChannelState.CONNECTED);
		awaitStatus(directory, "state", "connected");
		status.activate(ISSUER, "1.0.00", true);
		written = awaitStatus(directory, "issuer_url", ISSUER);
		assertEquals("enrolled", written.path("state").asText());
		assertEquals("no_endpoint", written.path("opamp").asText());
	}

	@Test
	void aStartupFailureShouldBeWrittenOverWhatCentralHadWrittenEvenNotOnTheDiskYet() throws Exception {
		final AgentCredentialStore store = new AgentCredentialStore(directory);
		final AgentStatus status = status(store);
		status.activate(ISSUER, "1.0.00", false);
		status.enrolling("", "");
		awaitStatus(directory, "state", "enrolling");
		// As if the boot failed before the writer wrote it
		Files.delete(store.statusFile());

		status.startupFailed(new IllegalStateException("The scheduler cannot start."));

		final JsonNode written = read(directory);
		assertEquals("startup_failed", written.path("state").asText());
		assertEquals(ISSUER, written.path("issuer_url").asText());
	}

	@Test
	void aSuspendedWorkspaceShouldNeverBeConnected() {
		final AgentStatus status = status(new AgentCredentialStore(directory));
		final Object provider = new Object();
		final Object tunnel = new Object();
		status.activate(ISSUER, "1.0.00", false);
		status.enrolled(AGENT_UID);
		status.tokenProvider(provider);
		status.set(Channel.OPAMP, null, ChannelState.CONNECTED);
		status.set(Channel.TUNNEL, tunnel, ChannelState.CONNECTED);
		awaitStatus(directory, "state", "connected");

		// The cached token still valid: both channels stay connected
		status.suspended(provider, true);
		assertEquals("enrolled", awaitStatus(directory, "reason", "workspace_suspended").path("state").asText());

		// Superseded meanwhile, then registered again: the workspace is still suspended
		status.superseded(tunnel);
		awaitStatus(directory, "tunnel", "connecting");
		status.report(Channel.TUNNEL, tunnel, ChannelState.CONNECTED);
		final JsonNode written = awaitStatus(directory, "tunnel", "connected");
		assertEquals("enrolled", written.path("state").asText());
		assertEquals("workspace_suspended", written.path("reason").asText());

		status.suspended(provider, false);
		assertEquals("connected", awaitStatus(directory, "reason", "").path("state").asText());
	}

	@Test
	void aRefusalOrARevocationShouldNeverBeWrittenForOtherSettings() {
		final AgentStatus status = status(new AgentCredentialStore(directory));
		status.activate(ISSUER, "1.0.00", false);
		status.refused(AgentStatus.NO_ENROLLMENT_KEY, "No enrollment key.");
		awaitStatus(directory, "state", "refused");

		// Central turned off, then back with the refused settings: still refused
		status.disabled();
		awaitStatus(directory, "state", "disabled");
		status.activate(ISSUER, "1.0.00", false);
		awaitStatus(directory, "state", "refused");

		// Other settings: the enrollment starts again, the former refusal is never written with them
		status.activate(OTHER_ISSUER, "1.0.00", true);
		JsonNode written = awaitStatus(directory, "issuer_url", OTHER_ISSUER);
		assertEquals("enrolling", written.path("state").asText());
		assertEquals("", written.path("reason").asText());

		status.enrolled(AGENT_UID);
		status.revoked("The agent credential was refused by Central (invalid_client).");
		awaitStatus(directory, "state", "revoked");
		status.activate(ISSUER, "1.0.00", true);
		written = awaitStatus(directory, "issuer_url", ISSUER);
		assertEquals("enrolled", written.path("state").asText());
		assertEquals("", written.path("reason").asText());
	}

	@Test
	void nothingShouldBeWrittenOverAStartupFailure() throws Exception {
		final AgentStatus status = status(new AgentCredentialStore(directory));
		status.activate(ISSUER, "1.0.00", false);
		status.enrolled(AGENT_UID);
		awaitStatus(directory, "state", "enrolled");

		status.startupFailed(new IllegalStateException("The directory watcher cannot start."));
		awaitStatus(directory, "state", "startup_failed");
		// A thread the boot started finishes after it
		status.activate(ISSUER, "1.0.00", false);
		status.enrolled(AGENT_UID);
		status.set(Channel.OPAMP, null, ChannelState.CONNECTING);
		Thread.sleep(200);

		assertEquals("startup_failed", read(directory).path("state").asText());
	}

	@Test
	void revokedAndDisabledShouldShowTheChannelsSoAndKeepTheUid() {
		final AgentStatus status = status(new AgentCredentialStore(directory));
		status.activate(ISSUER, "1.0.00", false);
		status.enrolled(AGENT_UID);
		status.set(Channel.OPAMP, null, ChannelState.CONNECTING);

		status.disabled();
		JsonNode written = awaitStatus(directory, "state", "disabled");
		assertEquals("disabled", written.path("opamp").asText());
		assertEquals("disabled", written.path("tunnel").asText());
		assertEquals(AGENT_UID, written.path("agent_uid").asText());

		status.activate(ISSUER, "1.0.00", false);
		written = awaitStatus(directory, "state", "enrolled");
		assertEquals("connecting", written.path("opamp").asText());
		status.revoked("The agent credential was refused by Central (invalid_client).");
		written = awaitStatus(directory, "state", "revoked");
		assertEquals("invalid_client", written.path("reason").asText());
		assertEquals("stopped", written.path("opamp").asText());
		assertEquals("stopped", written.path("tunnel").asText());
		assertEquals(AGENT_UID, written.path("agent_uid").asText());
	}

	@Test
	void aFailedWriteShouldBeRetriedUntilTheLatestSnapshotLands() throws Exception {
		// A file where the directory should be: every write fails until it goes
		final Path security = Files.writeString(directory.resolve("security"), "");
		final AgentStatus status = status(new AgentCredentialStore(security));

		status.activate(ISSUER, "1.0.00", false);
		status.enrolling(AgentStatus.CENTRAL_UNREACHABLE, "Central is unreachable.");
		Thread.sleep(100);
		status.enrolled(AGENT_UID);
		Thread.sleep(100);
		Files.delete(security);

		assertEquals(AGENT_UID, awaitStatus(security, "state", "enrolled").path("agent_uid").asText());
	}

	@Test
	void anUpdateShouldReturnWhileAWriteIsBlocked() throws Exception {
		final CountDownLatch writing = new CountDownLatch(1);
		final CountDownLatch release = new CountDownLatch(1);
		final AgentStatus status = status(new AgentCredentialStore(directory, name -> {
			writing.countDown();
			try {
				release.await();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}));
		status.activate(ISSUER, "1.0.00", false);
		status.enrolling("", "");
		assertTrue(writing.await(10, TimeUnit.SECONDS));

		assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
			status.enrolled(AGENT_UID);
			status.set(Channel.OPAMP, null, ChannelState.DISABLED);
			status.set(Channel.TUNNEL, null, ChannelState.DISABLED);
		});

		release.countDown();
		assertEquals("disabled", awaitStatus(directory, "tunnel", "disabled").path("opamp").asText());
	}

	@Test
	void aStartupFailureShouldKeepTheFormerUidAndNeverQuoteTheError() throws Exception {
		final AgentStatus former = status(new AgentCredentialStore(directory));
		former.activate(ISSUER, "1.0.00", false);
		former.enrolled(AGENT_UID);
		awaitStatus(directory, "state", "enrolled");

		// The next process
		status(new AgentCredentialStore(directory)).startupFailed(
			new IllegalStateException("Cannot read metricshub.yaml: password: s3cr3t")
		);

		final JsonNode written = read(directory);
		assertEquals("startup_failed", written.path("state").asText());
		assertEquals("startup_failed", written.path("reason").asText());
		assertEquals(AGENT_UID, written.path("agent_uid").asText());
		assertEquals(ISSUER, written.path("issuer_url").asText());
		assertEquals("stopped", written.path("opamp").asText());
		assertEquals("", written.path("message").asText());
	}

	@Test
	void anInvalidEnrollmentFileShouldFailTheStartupWithItsReason() throws Exception {
		Files.writeString(
			directory.resolve(AgentCredentialStore.ENROLLMENT_FILENAME),
			"{\"issuer_url\": \"http://central.example.com\", \"enrollment_key\": \"mh_enr_s3cr3t.s3cr3t\"}"
		);
		final ObjectMapper yaml = JsonHelper.buildYamlMapper();
		final IllegalStateException refused = assertThrows(
			IllegalStateException.class,
			() -> CentralBootstrap.apply(
				CentralConfig.builder().build(),
				yaml.createObjectNode(),
				new AgentCredentialStore(directory)
			)
		);

		status(new AgentCredentialStore(directory)).startupFailed(
			new IllegalStateException("Error dectected during MetricsHub agent startup.", refused)
		);

		final String written = Files.readString(directory.resolve(AgentCredentialStore.STATUS_FILENAME));
		final JsonNode node = JSON.readTree(written);
		assertEquals("startup_failed", node.path("state").asText());
		assertEquals("invalid_configuration", node.path("reason").asText());
		assertTrue(node.path("message").asText().contains(AgentCredentialStore.ENROLLMENT_FILENAME), written);
		assertTrue(node.path("message").asText().contains("issuer_url"), written);
		assertFalse(written.contains("s3cr3t"), written);
	}

	@Test
	void aStandaloneAgentWithABrokenConfigurationShouldCreateNothing() {
		final Path security = directory.resolve("security");

		status(new AgentCredentialStore(security)).startupFailed(new IllegalStateException("Invalid YAML"));

		assertFalse(Files.exists(security));
	}

	@Test
	void aRefusedCentralConfigurationShouldBeWrittenEvenWithoutAFormerFile() throws Exception {
		final Path security = directory.resolve("security");

		status(new AgentCredentialStore(security)).startupFailed(
			new CentralConfigurationException(
				AgentStatus.NO_ENROLLMENT_KEY,
				"central.auth.enrollmentKey is required: this agent is not enrolled into Central yet."
			)
		);

		final JsonNode written = JSON.readTree(
			Files.readString(security.resolve(AgentCredentialStore.STATUS_FILENAME), StandardCharsets.UTF_8)
		);
		assertEquals("no_enrollment_key", written.path("reason").asText());
		assertEquals("", written.path("agent_uid").asText());
	}
}
