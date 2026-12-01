package org.metricshub.agent.fleet;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.agent.fleet.AgentStatus.Channel;

/**
 * The agent status file the installers poll: its transitions, its format, and how it is written.
 */
@Timeout(30)
class AgentStatusTest {

	private static final String ISSUER = "https://central.example.test";
	private static final String UID = "0192a6f4-7c1e-7b3a-9f20-0123456789ab";
	private static final ObjectMapper JSON = new ObjectMapper();

	@TempDir
	Path directory;

	private final AtomicInteger writes = new AtomicInteger();

	private AgentStatus status(final Path in) {
		return new AgentStatus(() -> new AgentCredentialStore(in, name -> {
			if (AgentCredentialStore.STATUS_FILENAME.equals(name)) {
				writes.incrementAndGet();
			}
		}));
	}

	private Path file() {
		return directory.resolve(AgentCredentialStore.STATUS_FILENAME);
	}

	private JsonNode written(final AgentStatus status) throws Exception {
		status.awaitWrites();
		return JSON.readTree(Files.readAllBytes(file()));
	}

	/**
	 * @param field a field of the file
	 * @return its value as {@code install.sh} reads it, with the same expression as {@code sed -n 's/...//p'}
	 */
	private String sed(final String field) throws IOException {
		final String text = Files.readString(file(), StandardCharsets.UTF_8);
		final Matcher matcher = Pattern.compile("^.*\"" + field + "\":\"?([a-z0-9_-]*)\"?.*$").matcher(text);
		return matcher.matches() ? matcher.group(1) : null;
	}

	@Test
	void theStatesShouldFollowTheEnrollmentAndTheChannels() throws Exception {
		final AgentStatus status = status(directory);
		status.enrolling(ISSUER, "3.9.09");
		JsonNode file = written(status);
		assertEquals("enrolling", file.path("state").asText());
		assertEquals("waiting", file.path("opamp").asText());
		assertEquals("waiting", file.path("tunnel").asText());
		assertEquals("", file.path("agent_uid").asText());
		assertEquals(ISSUER, file.path("issuer_url").asText());
		assertEquals("3.9.09", file.path("agent_version").asText());
		assertEquals(ProcessHandle.current().pid(), file.path("pid").asLong());

		status.retrying(AgentStatus.CENTRAL_UNAVAILABLE, "Central answered 503");
		assertEquals("central_unavailable", written(status).path("reason").asText());

		status.enrolled(ISSUER, null, UID);
		status.channel(Channel.OPAMP, AgentStatus.CONNECTING);
		status.channel(Channel.TUNNEL, AgentStatus.CONNECTING);
		file = written(status);
		assertEquals("enrolled", file.path("state").asText());
		assertEquals("", file.path("reason").asText(), "the enrollment's retry no longer stands");
		assertEquals(UID, file.path("agent_uid").asText());
		assertEquals("3.9.09", file.path("agent_version").asText(), "kept");

		status.channel(Channel.OPAMP, AgentStatus.CHANNEL_CONNECTED);
		assertEquals("enrolled", written(status).path("state").asText(), "the tunnel is not connected yet");
		status.channel(Channel.TUNNEL, AgentStatus.CHANNEL_CONNECTED);
		assertEquals("connected", written(status).path("state").asText());

		// Losing a channel goes back to enrolled
		status.channel(Channel.TUNNEL, AgentStatus.CONNECTING);
		assertEquals("enrolled", written(status).path("state").asText());

		// A channel that will never connect does not hold the others back
		status.channel(Channel.TUNNEL, AgentStatus.CHANNEL_DISABLED);
		assertEquals("connected", written(status).path("state").asText());
		status.channel(Channel.OPAMP, AgentStatus.CHANNEL_DISABLED);
		assertEquals("enrolled", written(status).path("state").asText(), "no channel at all: enrolled is final");
	}

	@Test
	void theFileShouldBeWrittenOnlyWhenItsContentChanges() throws Exception {
		final AgentStatus status = status(directory);
		status.enrolling(ISSUER, "3.9.09");
		status.awaitWrites();
		final long updatedAt = written(status).path("updated_at").asLong();
		final int before = writes.get();

		status.enrolling(ISSUER, "3.9.09");
		status.channel(Channel.OPAMP, AgentStatus.WAITING);
		status.awaitWrites();

		assertEquals(before, writes.get());
		assertEquals(updatedAt, written(status).path("updated_at").asLong());
	}

	@Test
	void theFileShouldBeFlatJsonThatSedReads() throws Exception {
		final AgentStatus status = status(directory);
		status.enrolling(ISSUER, "3.9.09");
		status.refused("enrollment_expired", "Central refused the enrollment of this agent (410 \"enrollment_expired\").");
		final JsonNode file = written(status);

		assertEquals("refused", sed("state"));
		assertEquals("enrollment_expired", sed("reason"));
		assertEquals("waiting", sed("opamp"));
		assertEquals(String.valueOf(file.path("started_at").asLong()), sed("started_at"));
		assertTrue(file.path("started_at").isIntegralNumber());
		assertTrue(file.path("updated_at").isIntegralNumber());
		assertTrue(file.path("pid").isIntegralNumber());
		file.fields().forEachRemaining(field -> assertTrue(field.getValue().isValueNode(), field.getKey() + " is flat"));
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
			iterate(file)
		);
		final String text = Files.readString(file());
		assertFalse(text.contains("\n"), "compact");
		assertTrue(text.startsWith("{\"state\":\"refused\""), text);
	}

	private static List<String> iterate(final JsonNode node) {
		final List<String> names = new java.util.ArrayList<>();
		node.fieldNames().forEachRemaining(names::add);
		return names;
	}

	@Test
	void aRevokedAgentShouldShowItsChannelsStopped() throws Exception {
		final AgentStatus status = status(directory);
		status.enrolled(ISSUER, "3.9.09", UID);
		status.channel(Channel.OPAMP, AgentStatus.CHANNEL_CONNECTED);
		status.revoked();
		// A channel still trying after the revocation changes nothing
		status.channel(Channel.OPAMP, AgentStatus.CONNECTING);
		JsonNode file = written(status);
		assertEquals("revoked", file.path("state").asText());
		assertEquals("invalid_client", file.path("reason").asText());
		assertEquals("stopped", file.path("opamp").asText());
		assertEquals("stopped", file.path("tunnel").asText());

		// Not even a reload lifts it, only a token the current issuer hands out
		status.enrolled(ISSUER, "3.9.09", UID);
		assertEquals("revoked", written(status).path("state").asText());
		status.tokenAccepted();
		file = written(status);
		assertEquals("enrolled", file.path("state").asText());
		assertEquals("", file.path("reason").asText());
	}

	@Test
	void aSuspendedWorkspaceAndASupersededTunnelShouldBeReasonsOfAnEnrolledAgent() throws Exception {
		final AgentStatus status = status(directory);
		status.enrolled(ISSUER, "3.9.09", UID);
		status.suspended();
		assertEquals("workspace_suspended", written(status).path("reason").asText());
		status.tokenAccepted();
		assertEquals("", written(status).path("reason").asText());

		status.channel(Channel.TUNNEL, AgentStatus.CHANNEL_CONNECTED);
		status.channel(Channel.TUNNEL, AgentStatus.CONNECTING);
		status.superseded();
		JsonNode file = written(status);
		assertEquals("enrolled", file.path("state").asText());
		assertEquals("superseded", file.path("reason").asText());
		assertEquals("connecting", file.path("tunnel").asText());
		status.channel(Channel.TUNNEL, AgentStatus.CHANNEL_CONNECTED);
		assertEquals("", written(status).path("reason").asText());
	}

	@Test
	void turningCentralOffShouldKeepTheIdentityAndOnlyOverAnExistingFile() throws Exception {
		final Path none = directory.resolve("security");
		final AgentStatus standalone = status(none);
		standalone.disabled();
		standalone.channel(Channel.OPAMP, AgentStatus.CHANNEL_DISABLED);
		standalone.awaitWrites();
		assertFalse(Files.exists(none), "a standalone agent creates nothing");

		final AgentStatus enrolled = status(directory);
		enrolled.enrolled(ISSUER, "3.9.09", UID);
		enrolled.awaitWrites();

		// A later process that starts with Central off
		final AgentStatus restarted = status(directory);
		restarted.disabled();
		final JsonNode file = written(restarted);
		assertEquals("disabled", file.path("state").asText());
		assertEquals(UID, file.path("agent_uid").asText());
		assertEquals(ISSUER, file.path("issuer_url").asText());
		assertEquals("disabled", file.path("opamp").asText());
		assertEquals("disabled", file.path("tunnel").asText());

		// Turned on again: the live state
		restarted.enrolled(ISSUER, "3.9.09", UID);
		assertEquals("enrolled", written(restarted).path("state").asText());
	}

	@Test
	void aStartupFailureShouldBeWrittenForCentralOnly() throws Exception {
		final Path none = directory.resolve("security");
		status(none).startupFailed(new IllegalStateException("broken YAML: password: x"));
		assertFalse(Files.exists(none), "a standalone agent with a broken YAML creates nothing");

		// A refused Central setting: its reason and its message, which never quotes a value
		status(directory).startupFailed(
			new IllegalStateException(
				"Error",
				new CentralConfigurationException(
					AgentStatus.INVALID_CONFIGURATION,
					"metricshub-enrollment.json: issuer_url must use https://"
				)
			)
		);
		JsonNode file = JSON.readTree(Files.readAllBytes(file()));
		assertEquals("startup_failed", file.path("state").asText());
		assertEquals("invalid_configuration", file.path("reason").asText());
		assertEquals("metricshub-enrollment.json: issuer_url must use https://", file.path("message").asText());

		// An enrolled agent that fails to start for another reason: still seen enrolled, no message
		final AgentStatus enrolled = status(directory);
		enrolled.enrolled(ISSUER, "3.9.09", UID);
		enrolled.awaitWrites();
		status(directory).startupFailed(new IllegalStateException("broken YAML: password: x"));
		file = JSON.readTree(Files.readAllBytes(file()));
		assertEquals("startup_failed", file.path("state").asText());
		assertEquals("startup_failed", file.path("reason").asText());
		assertEquals("", file.path("message").asText());
		assertEquals(UID, file.path("agent_uid").asText());
		assertEquals(ISSUER, file.path("issuer_url").asText());
	}

	@Test
	void anEnrollmentFileAloneShouldBeEnoughForAStartupFailure() throws Exception {
		Files.writeString(directory.resolve(AgentCredentialStore.ENROLLMENT_FILENAME), "{}");
		status(directory).startupFailed(new IllegalStateException("anything"));
		assertEquals("startup_failed", JSON.readTree(Files.readAllBytes(file())).path("state").asText());
	}

	@Test
	void aFailedWriteShouldBeRetriedUntilTheLatestContentLands() throws Exception {
		// A directory in the way: the move over it fails
		Files.createDirectories(file().resolve("in-the-way"));
		final AgentStatus status = status(directory);
		status.retry = Duration.ofMillis(50);
		status.enrolling(ISSUER, "3.9.09");
		status.refused("enrollment_expired", "expired");

		Thread.sleep(200);
		Files.delete(file().resolve("in-the-way"));
		Files.delete(file());

		await().atMost(10, TimeUnit.SECONDS).until(() -> Files.isRegularFile(file()));
		assertEquals("refused", written(status).path("state").asText());
	}

	@Test
	void anUpdateShouldNeverWaitForTheDisk() throws Exception {
		final CountDownLatch release = new CountDownLatch(1);
		final AgentStatus status = new AgentStatus(() -> new AgentCredentialStore(directory, name -> {
			try {
				release.await();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}));
		status.enrolling(ISSUER, "3.9.09");
		assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
			for (int i = 0; i < 20; i++) {
				status.channel(Channel.OPAMP, i % 2 == 0 ? AgentStatus.CONNECTING : AgentStatus.WAITING);
			}
			status.enrolled(ISSUER, "3.9.09", UID);
		});
		release.countDown();
		assertEquals("enrolled", written(status).path("state").asText(), "the latest content lands");
	}

	@Test
	void theFileShouldBeRestrictedToTheOwner() throws Exception {
		final AgentStatus status = status(directory);
		status.enrolling(ISSUER, "3.9.09");
		status.awaitWrites();
		final PosixFileAttributeView posix = Files.getFileAttributeView(file(), PosixFileAttributeView.class);
		if (posix != null) {
			assertEquals("rw-------", PosixFilePermissions.toString(posix.readAttributes().permissions()));
		}
	}
}
