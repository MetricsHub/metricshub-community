package org.metricshub.extension.snmp;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub SNMP Extension Common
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

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.channels.DatagramChannel;
import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.telemetry.RequestOutcome;

/**
 * Credential-free SNMP probe: an SNMPv3 noAuthNoPriv engine ID discovery message, with an empty user and an empty
 * engine ID and no community. An SNMP engine answers it with a {@code usmStatsUnknownEngineIDs} Report, whatever
 * the SNMP version it is configured for. The Windows SNMP Service (no SNMPv3) does not answer it.
 * <p>
 * The message is built here, outside snmp-java, so that no engine ID or time window is cached for the host.
 */
@Slf4j
final class SnmpDiscoveryProbe {

	/**
	 * The discovery message snmp-java sends (57 bytes), with a one-byte msgID at {@link #MSG_ID_INDEX} and a
	 * one-byte requestID at {@link #REQUEST_ID_INDEX}.
	 */
	private static final String DISCOVERY_MESSAGE = "3037020103300d020100020205140401040201030410300e0400020100020100040004000400301104000400a00b0201000201000201003000";

	/**
	 * Index of the msgID in {@link #DISCOVERY_MESSAGE}.
	 */
	private static final int MSG_ID_INDEX = 9;

	/**
	 * Index of the requestID in {@link #DISCOVERY_MESSAGE}.
	 */
	private static final int REQUEST_ID_INDEX = 48;

	/**
	 * Delay before the message is sent again.
	 */
	static final int RESEND_MILLIS = 500;

	/**
	 * Maximum time the probe waits for an answer, from the first message.
	 */
	static final int WAIT_MILLIS = 1500;

	private SnmpDiscoveryProbe() {}

	/**
	 * Sends the discovery message to the given host and port, sends it again after {@link #RESEND_MILLIS} and waits
	 * {@link #WAIT_MILLIS} at most for any datagram back.
	 *
	 * @param hostname The host of the SNMP agent.
	 * @param port     The UDP port of the SNMP agent.
	 * @param recorder Receives the outcome of each message sent (one or two), to count it as an SNMP request.
	 * @return {@code true} when a datagram came back, {@code false} on a timeout, a refused port (ICMP port
	 *         unreachable), an unreachable network, an unknown host or a cancellation of the current job.
	 */
	static boolean answers(final String hostname, final int port, final Consumer<RequestOutcome> recorder) {
		final byte[] message = HexFormat.of().parseHex(DISCOVERY_MESSAGE);
		message[MSG_ID_INDEX] = (byte) ThreadLocalRandom.current().nextInt(1, 128);
		message[REQUEST_ID_INDEX] = (byte) ThreadLocalRandom.current().nextInt(1, 128);
		final DatagramPacket request = new DatagramPacket(message, message.length);
		final DatagramPacket answer = new DatagramPacket(new byte[512], 512);

		if (ThreadHelper.isCancelled()) {
			return false;
		}

		// The socket of a channel: an interrupt (job timeout) ends a pending receive and refuses any further send
		try (DatagramSocket socket = DatagramChannel.open().socket()) {
			// connect(SocketAddress) throws a SocketException, where connect(InetAddress, int) throws an unchecked one
			socket.connect(new InetSocketAddress(hostname, port));
			socket.send(request);
			socket.setSoTimeout(RESEND_MILLIS);
			try {
				socket.receive(answer);
				recorder.accept(RequestOutcome.COMPLETED);
				return true;
			} catch (SocketTimeoutException e) {
				recorder.accept(RequestOutcome.TIMEOUT);
			}
			socket.send(request);
			socket.setSoTimeout(WAIT_MILLIS - RESEND_MILLIS);
			socket.receive(answer);
			recorder.accept(RequestOutcome.COMPLETED);
			return true;
		} catch (IOException | IllegalArgumentException e) {
			// SocketTimeoutException, PortUnreachableException, other SocketException, unresolved host, invalid port. An
			// interrupted wait counts as a timeout, as any request of a job that ran out of time
			recorder.accept(ThreadHelper.isCancelled() ? RequestOutcome.TIMEOUT : RequestOutcome.of(e));
			log.debug("Hostname {} - The SNMP discovery message got no answer on port {}: {}", hostname, port, e.toString());
			return false;
		}
	}
}
