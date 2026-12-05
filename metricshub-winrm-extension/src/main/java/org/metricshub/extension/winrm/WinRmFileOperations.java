package org.metricshub.extension.winrm;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub WinRm Extension
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2025 MetricsHub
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
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.common.helpers.FileHelper.PathPattern;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.telemetry.RequestStats;
import org.metricshub.extension.win.WinFileOperations;
import org.metricshub.winrm.RemoteDirectoryListing;
import org.metricshub.winrm.RemoteFile;
import org.metricshub.winrm.RemoteFileInfo;
import org.metricshub.winrm.WinRMClient;
import org.metricshub.winrm.exceptions.WinRMClientException;

/**
 * Remote file access through winrm-java's {@link WinRMClient#file(String)}: sizes, byte ranges and
 * whole files are read natively through the WinRM channel (raw bytes, host-side seek), and path
 * patterns are resolved with a host-side directory listing. Every operation runs on the client's
 * single authenticated connection; {@link #close()} releases it. Each operation is one request,
 * counted in the request statistics given at construction.
 */
@Slf4j
public class WinRmFileOperations implements WinFileOperations {

	private final WinRMClient client;
	private final String hostname;

	/**
	 * The request statistics of the monitored resource, or {@code null} to count nothing.
	 */
	private final RequestStats requestStats;

	/**
	 * Wrap a client. The client is owned by this instance and closed with it.
	 *
	 * @param client       the client to read through
	 * @param hostname     the hostname, for logging
	 * @param requestStats the request statistics of the monitored resource, where each operation is
	 *                     counted, or {@code null} to count nothing
	 */
	WinRmFileOperations(final WinRMClient client, final String hostname, final RequestStats requestStats) {
		this.client = client;
		this.hostname = hostname;
		this.requestStats = requestStats;
	}

	@Override
	public Long getFileSize(final String path) {
		try {
			final RemoteFile file = client.file(path);
			return WinRmRequestExecutor.executeRecorded(file::info, requestStats).map(RemoteFileInfo::size).orElse(null);
		} catch (WinRMClientException e) {
			log.info("Hostname {} - Unable to get \"{}\" file size: {}", hostname, path, e.getMessage());
			log.debug("Hostname {} - An error has occurred when reading the file size of {}: {}", hostname, path, e);
			return null;
		}
	}

	@Override
	public String readFromOffset(final String path, final Long offset, final Integer length) throws IOException {
		try {
			final RemoteFile file = client.file(path).offset(offset).length(length);
			return new String(WinRmRequestExecutor.executeRecorded(file::readBytes, requestStats), StandardCharsets.UTF_8);
		} catch (WinRMClientException e) {
			throw new IOException(String.format("Failed to read %s from offset %d on %s", path, offset, hostname), e);
		}
	}

	@Override
	public String readFileContent(final String path) {
		try {
			final RemoteFile file = client.file(path);
			return WinRmRequestExecutor.executeRecorded(() -> file.readText(StandardCharsets.UTF_8), requestStats);
		} catch (WinRMClientException e) {
			log.info("Hostname {} - Unable to get {} file content: {}", hostname, path, e.getMessage());
			log.debug("Hostname {} - An error has occurred when reading the content of {}: {}", hostname, path, e);
			return null;
		}
	}

	@Override
	public Set<String> resolve(final PathPattern pattern) throws ClientException {
		return list(pattern).stream().map(RemoteFileInfo::path).collect(Collectors.toSet());
	}

	/**
	 * List the files matching a pattern, with their properties. The host walks the pattern's root
	 * down to the pattern's depth and filters on the file name; each directory segment is then
	 * checked here, since winrm-java's glob applies to entry names only. Junctions and symbolic
	 * links are reported but never descended into.
	 *
	 * @param pattern the parsed path pattern
	 * @return the matching files
	 * @throws ClientException when the listing fails
	 */
	List<RemoteFileInfo> list(final PathPattern pattern) throws ClientException {
		final String rootPrefix = WinRmFileTransport.rootPrefix(pattern);
		final List<Pattern> globs = pattern.segments().stream().map(WinRmFileTransport::globToRegex).toList();
		try {
			final RemoteDirectoryListing listing = client.file(pattern.root())
				.list()
				.maxDepth(globs.size())
				.filesOnly()
				.glob(pattern.filename());
			return WinRmRequestExecutor.executeRecorded(listing::execute, requestStats)
				.entries()
				.stream()
				.filter(entry -> WinRmFileTransport.matches(rootPrefix, globs, false, entry.path()))
				.collect(Collectors.toList());
		} catch (WinRMClientException e) {
			throw new ClientException(String.format("Failed to list %s on %s", pattern.fullPattern(), hostname), e);
		}
	}

	@Override
	public void close() {
		// Deleting the shell is a request that ignores interrupts
		ThreadHelper.closeInterruptibly(client::close);
	}
}
