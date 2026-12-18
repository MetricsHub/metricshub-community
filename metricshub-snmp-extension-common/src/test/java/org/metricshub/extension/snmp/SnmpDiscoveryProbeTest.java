package org.metricshub.extension.snmp;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.telemetry.RequestOutcome;

class SnmpDiscoveryProbeTest {

	private static final String LOOPBACK = "127.0.0.1";

	/**
	 * Starts a UDP socket on loopback that answers every datagram with one byte, as an SNMP engine answers the
	 * discovery message with a Report.
	 *
	 * @param received Receives the last datagram, when not {@code null}.
	 * @return The socket of the agent: close it to stop the agent.
	 */
	static DatagramSocket answeringAgent(final AtomicReference<byte[]> received) throws IOException {
		final DatagramSocket agent = new DatagramSocket(0, InetAddress.getLoopbackAddress());
		final Thread thread = new Thread(() -> {
			final byte[] buffer = new byte[1024];
			try {
				while (true) {
					final DatagramPacket request = new DatagramPacket(buffer, buffer.length);
					agent.receive(request);
					if (received != null) {
						received.set(Arrays.copyOf(buffer, request.getLength()));
					}
					agent.send(new DatagramPacket(new byte[] { 0x30 }, 1, request.getSocketAddress()));
				}
			} catch (IOException closed) {
				// the test is over
			}
		}, "fake-snmp-agent");
		thread.setDaemon(true);
		thread.start();
		return agent;
	}

	/**
	 * Binds a UDP socket on loopback that never answers.
	 *
	 * @return The socket: close it when the test is over.
	 */
	static DatagramSocket silentAgent() throws IOException {
		return new DatagramSocket(0, InetAddress.getLoopbackAddress());
	}

	@Test
	void testAnsweredProbeIsAlive() throws Exception {
		final AtomicReference<byte[]> received = new AtomicReference<>();
		final List<RequestOutcome> outcomes = new ArrayList<>();
		try (DatagramSocket agent = answeringAgent(received)) {
			assertTrue(SnmpDiscoveryProbe.answers(LOOPBACK, agent.getLocalPort(), outcomes::add));
		}
		assertEquals(List.of(RequestOutcome.COMPLETED), outcomes);

		// SNMPv3, noAuthNoPriv and reportable, empty engine ID, empty user, no community, a GET without varbinds
		final byte[] message = received.get();
		final byte[] expected = HexFormat.of()
			.parseHex(
				"3037020103300d020100020205140401040201030410300e0400020100020100040004000400301104000400a00b0201000201000201003000"
			);
		assertEquals(expected.length, message.length);
		assertTrue(message[9] > 0 && message[48] > 0, "random msgID and requestID");
		message[9] = 0;
		message[48] = 0;
		assertArrayEquals(expected, message);
	}

	@Test
	void testFreedPortIsRefused() throws Exception {
		final int port;
		try (DatagramSocket freed = silentAgent()) {
			port = freed.getLocalPort();
		}
		final List<RequestOutcome> outcomes = new ArrayList<>();
		assertFalse(SnmpDiscoveryProbe.answers(LOOPBACK, port, outcomes::add));
		// The port unreachable error ends the probe, after the first or the second message
		assertEquals(RequestOutcome.FAILED, outcomes.get(outcomes.size() - 1));
	}

	@Test
	void testSilentAgentIsUnknownAfterTwoMessages() throws Exception {
		final List<RequestOutcome> outcomes = new ArrayList<>();
		try (DatagramSocket agent = silentAgent()) {
			final long start = System.currentTimeMillis();
			assertFalse(SnmpDiscoveryProbe.answers(LOOPBACK, agent.getLocalPort(), outcomes::add));
			assertTrue(System.currentTimeMillis() - start >= SnmpDiscoveryProbe.WAIT_MILLIS - 50, "waits 1.5 s");

			// Both messages are queued on the silent socket
			agent.setSoTimeout(100);
			final DatagramPacket packet = new DatagramPacket(new byte[1024], 1024);
			agent.receive(packet);
			agent.receive(packet);
			try {
				agent.receive(packet);
				throw new AssertionError("a third message was sent");
			} catch (SocketTimeoutException expected) {
				// two messages only
			}
		}
		assertEquals(List.of(RequestOutcome.TIMEOUT, RequestOutcome.TIMEOUT), outcomes);
	}

	@Test
	void testInterruptStopsTheProbe() throws Exception {
		final List<RequestOutcome> outcomes = new CopyOnWriteArrayList<>();
		try (DatagramSocket agent = silentAgent()) {
			final AtomicBoolean answered = new AtomicBoolean(true);
			final Thread probe = new Thread(
				() -> answered.set(SnmpDiscoveryProbe.answers(LOOPBACK, agent.getLocalPort(), outcomes::add))
			);
			probe.start();

			// Interrupted while it waits for the answer to its first message
			final DatagramPacket packet = new DatagramPacket(new byte[1024], 1024);
			agent.setSoTimeout(5000);
			agent.receive(packet);
			probe.interrupt();
			probe.join(5000);
			assertFalse(probe.isAlive());
			assertFalse(answered.get());

			// No second message
			agent.setSoTimeout(SnmpDiscoveryProbe.WAIT_MILLIS);
			assertThrows(SocketTimeoutException.class, () -> agent.receive(packet));
		}
		assertEquals(List.of(RequestOutcome.TIMEOUT), outcomes);
	}

	@Test
	void testInvalidPortIsNotAlive() {
		final List<RequestOutcome> outcomes = new ArrayList<>();
		assertFalse(SnmpDiscoveryProbe.answers(LOOPBACK, 70000, outcomes::add));
		assertEquals(List.of(RequestOutcome.FAILED), outcomes);
	}

	@Test
	void testUnknownHostIsNotAlive() {
		final List<RequestOutcome> outcomes = new ArrayList<>();
		assertFalse(SnmpDiscoveryProbe.answers("unknown-host.invalid", 161, outcomes::add));
		assertEquals(List.of(RequestOutcome.FAILED), outcomes);
	}
}
