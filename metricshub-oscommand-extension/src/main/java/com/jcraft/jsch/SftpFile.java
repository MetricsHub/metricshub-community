package com.jcraft.jsch;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub OS Command Extension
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

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * A remote file opened for reading, on the channel of a {@link ChannelSftp}.
 * <p>
 * {@link ChannelSftp} reports the attributes of a path only, not those of the file that it opened: when a log is rotated
 * in between, they are the ones of another file.
 * <p>
 * It is in the package of jsch because the packets of a channel are not public.
 */
public class SftpFile implements AutoCloseable {

	private static final int SSH_FXP_OPEN = 3;
	private static final int SSH_FXP_CLOSE = 4;
	private static final int SSH_FXP_READ = 5;
	private static final int SSH_FXP_FSTAT = 8;
	private static final int SSH_FXP_STATUS = 101;
	private static final int SSH_FXP_HANDLE = 102;
	private static final int SSH_FXP_DATA = 103;
	private static final int SSH_FXP_ATTRS = 105;

	private static final int SSH_FXF_READ = 1;

	/**
	 * The most that a server has to return at once
	 */
	private static final int READ_SIZE = 32768;

	/**
	 * The longest response accepted, as in {@link ChannelSftp}
	 */
	private static final int MAX_RESPONSE_SIZE = 256 * 1024;

	private final ChannelSftp sftp;
	private final byte[] handle;
	private int requestId;

	/**
	 * Whether a request got no valid response: the channel cannot be used anymore
	 */
	private boolean broken;

	/**
	 * Opens a file.
	 *
	 * @param sftp The connected SFTP channel, not used by anything else until the file is closed
	 * @param path The path of the file, without any wildcard or escape character
	 * @throws SftpException When the server refuses
	 * @throws IOException   When the communication fails: the channel must be closed
	 */
	public SftpFile(final ChannelSftp sftp, final String path) throws SftpException, IOException {
		this.sftp = sftp;
		final byte[] pathBytes = path.getBytes(StandardCharsets.UTF_8);
		final Buffer arguments = new Buffer(pathBytes.length + 12);
		arguments.putString(pathBytes);
		arguments.putInt(SSH_FXF_READ);
		// No attributes
		arguments.putInt(0);
		handle = request(SSH_FXP_OPEN, arguments, SSH_FXP_HANDLE, Buffer::getString);
	}

	/**
	 * Returns the attributes of the open file.
	 *
	 * @return The attributes, whatever its path is now
	 * @throws SftpException When the server refuses
	 * @throws IOException   When the communication fails: the channel must be closed
	 */
	public SftpATTRS stat() throws SftpException, IOException {
		return request(SSH_FXP_FSTAT, handleArgument(), SSH_FXP_ATTRS, SftpATTRS::getATTR);
	}

	/**
	 * Reads up to length bytes from offset.
	 *
	 * @param offset Offset to read from
	 * @param length Maximum number of bytes to read
	 * @return The bytes read, fewer than length at the end of the file
	 * @throws SftpException When the server refuses
	 * @throws IOException   When the communication fails: the channel must be closed
	 */
	public byte[] read(final long offset, final int length) throws SftpException, IOException {
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		while (bytes.size() < length) {
			final int size = Math.min(length - bytes.size(), READ_SIZE);
			final Buffer arguments = handleArgument();
			arguments.putLong(offset + bytes.size());
			arguments.putInt(size);
			final byte[] data;
			try {
				data = request(SSH_FXP_READ, arguments, SSH_FXP_DATA, Buffer::getString);
			} catch (SftpException e) {
				if (e.id == ChannelSftp.SSH_FX_EOF) {
					break;
				}
				throw e;
			}
			if (data.length == 0) {
				break;
			}
			if (data.length > size) {
				broken = true;
				throw new IOException("The server returned " + data.length + " bytes instead of " + size);
			}
			bytes.write(data);
		}
		return bytes.toByteArray();
	}

	@Override
	public void close() throws SftpException, IOException {
		// The next response may be the one of the request that failed
		if (!broken) {
			request(SSH_FXP_CLOSE, handleArgument(), SSH_FXP_STATUS, response -> response);
		}
	}

	private Buffer handleArgument() {
		// Room for the offset and the length of a read
		final Buffer arguments = new Buffer(handle.length + 16);
		arguments.putString(handle);
		return arguments;
	}

	/**
	 * Reads what follows the identifier of a response.
	 */
	@FunctionalInterface
	private interface Parser<T> {
		T parse(Buffer response) throws SftpException;
	}

	/**
	 * Sends a request and waits for its response.
	 *
	 * @param type         The type of the request
	 * @param arguments    What follows the identifier of the request
	 * @param responseType The type of the expected response
	 * @param parser       Reads the expected response
	 * @return What the parser returns
	 * @throws SftpException When the server returns an error status
	 * @throws IOException   When the communication fails, or the response is not valid
	 */
	private <T> T request(final int type, final Buffer arguments, final int responseType, final Parser<T> parser)
		throws SftpException, IOException {
		T result = null;
		SftpException refusal = null;
		broken = true;
		try {
			if (!sftp.isConnected()) {
				throw new EOFException();
			}
			// The pipe refuses the data of the server when the last thread that read it is dead
			((Channel.MyPipedInputStream) sftp.io.in).updateReadSide();

			final int id = ++requestId;
			final int length = 1 + 4 + arguments.getLength();
			final Buffer buffer = new Buffer(length + 1024);
			final Packet packet = new Packet(buffer);
			packet.reset();
			buffer.putByte((byte) Session.SSH_MSG_CHANNEL_DATA);
			buffer.putInt(sftp.getRecipient());
			buffer.putInt(4 + length);
			buffer.putInt(length);
			buffer.putByte((byte) type);
			buffer.putInt(id);
			buffer.putByte(arguments.buffer, 0, arguments.getLength());
			sftp.getSession().write(packet, sftp, 4 + length);

			final DataInputStream input = new DataInputStream(sftp.io.in);
			final int responseLength = input.readInt();
			if (responseLength < 5 || responseLength > MAX_RESPONSE_SIZE) {
				throw new IOException("Invalid length of an SFTP response: " + responseLength);
			}
			final int receivedType = input.readUnsignedByte();
			final int receivedId = input.readInt();
			final Buffer response = new Buffer(responseLength - 5);
			input.readFully(response.buffer);
			response.skip(response.buffer.length);

			final int status = receivedType == SSH_FXP_STATUS ? response.getInt() : ChannelSftp.SSH_FX_OK;
			if (receivedId == id && status != ChannelSftp.SSH_FX_OK) {
				// Some servers send no message
				final String message = response.getLength() >= 4 ? Util.byte2str(response.getString()) : "";
				refusal = new SftpException(status, "SFTP status " + status + (message.isEmpty() ? "" : ": " + message));
			} else if (receivedId == id && receivedType == responseType) {
				result = parser.parse(response);
			} else {
				throw new IOException("Unexpected SFTP response " + receivedType + " to the request " + type);
			}
		} catch (EOFException e) {
			throw new IOException("The SFTP channel was closed", e);
		} catch (IOException e) {
			throw e;
		} catch (Exception e) {
			// Such as a response shorter than what it announces
			throw new IOException("Invalid SFTP response: " + e, e);
		}
		broken = false;
		if (refusal != null) {
			throw refusal;
		}
		return result;
	}
}
