package org.metricshub.web.service;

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

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.helpers.NetworkHelper;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.web.dto.uiconfig.HostTypeDetectionResponseDto;
import org.metricshub.web.dto.uiconfig.HostUpCheckResponseDto;
import org.metricshub.web.dto.uiconfig.ProtocolCheckRequestDto;
import org.metricshub.web.mcp.ProtocolCheckResponse;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Guided-configuration UI adapter for on-demand protocol health checks.
 */
@Service
public class UiProtocolCheckService {

	private final ProtocolHealthCheckService protocolHealthCheckService;

	/**
	 * Creates a new {@link UiProtocolCheckService}.
	 *
	 * @param protocolHealthCheckService shared protocol health-check executor
	 */
	public UiProtocolCheckService(final ProtocolHealthCheckService protocolHealthCheckService) {
		this.protocolHealthCheckService = protocolHealthCheckService;
	}

	/**
	 * Runs a protocol check using the inline configuration supplied by the UI configuration form.
	 *
	 * @param request hostname, protocol id, and protocol configuration map
	 * @return connectivity and authentication results for display in the guided configuration UI
	 */
	public HostUpCheckResponseDto checkHostUp(final ProtocolCheckRequestDto request) {
		final ProtocolCheckResponse response = protocolHealthCheckService.checkWithInlineConfiguration(
			request.getHostname(),
			request.getProtocol(),
			request.getProtocolConfig()
		);
		return toHostUpResponse(response);
	}

	/**
	 * Detects the type of the host with the protocols of the UI configuration form.
	 *
	 * @param request hostname and protocol configurations keyed by protocol (the protocol id is not used)
	 * @return the types the host may be, and the one MetricsHub will consider it to be when there is one
	 */
	public HostTypeDetectionResponseDto detectHostTypes(final ProtocolCheckRequestDto request) {
		if (request.getHostname() == null || request.getHostname().isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Hostname must be provided.");
		}
		// A protocol that cannot be built is dropped: with none left, the detection would describe the agent's own system
		if (request.getProtocolConfig() == null || request.getProtocolConfig().isEmpty()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No valid protocol configuration was provided.");
		}

		final Set<DeviceKind> hostTypes;
		try {
			hostTypes = protocolHealthCheckService.detectHostTypes(request.getHostname(), request.getProtocolConfig());
		} catch (InvalidConfigurationException e) {
			// Missing credentials, for example: the probes would fail and the detection could not tell why
			return HostTypeDetectionResponseDto.builder().hostTypes(List.of()).errorMessage(e.getMessage()).build();
		}

		// The engine's rule: one type, or one type and a management card, is the type of the host
		final HostConfiguration detected = HostConfiguration.builder().build();
		detected.setDetectedHostTypes(hostTypes.isEmpty() ? null : hostTypes);
		final DeviceKind hostType = detected.getEffectiveHostType();

		return HostTypeDetectionResponseDto.builder()
			.hostTypes(hostTypes.stream().map(UiConnectorCompatibilityService::deviceKindKey).sorted().toList())
			.hostType(hostType == null ? null : UiConnectorCompatibilityService.deviceKindKey(hostType))
			.build();
	}

	/**
	 * Tells which hostnames are the agent's own host, as the engine decides when it monitors them.
	 *
	 * @param hostnames hostnames of the UI configuration form
	 * @return whether each hostname is the agent's own host, blank ones left out
	 */
	public Map<String, Boolean> checkLocalhost(final List<String> hostnames) {
		// In parallel: a name that the DNS does not know may take seconds
		return hostnames.parallelStream()
			.filter(hostname -> hostname != null && !hostname.isBlank())
			.distinct()
			.collect(Collectors.toMap(Function.identity(), hostname -> NetworkHelper.isLocalhost(hostname.trim())));
	}

	private static HostUpCheckResponseDto toHostUpResponse(final ProtocolCheckResponse response) {
		final String errorMessage = response.getErrorMessage();
		final boolean timedOut = isTimeoutMessage(errorMessage);

		if (timedOut) {
			return HostUpCheckResponseDto.builder().timedOut(true).errorMessage("Connection timed out.").build();
		}

		if (errorMessage != null && !errorMessage.isBlank()) {
			return HostUpCheckResponseDto.builder().errorMessage(errorMessage).build();
		}

		return HostUpCheckResponseDto.builder()
			.hostUp(response.isReachable() ? 1 : 0)
			.authentication(toFlag(response.getAuthentication()))
			.responseTimeMs(response.getResponseTime() > 0 ? response.getResponseTime() : null)
			.build();
	}

	private static Integer toFlag(final Boolean value) {
		if (value == null) {
			return null;
		}
		return value ? 1 : 0;
	}

	private static boolean isTimeoutMessage(final String message) {
		if (message == null || message.isBlank()) {
			return false;
		}
		final String lower = message.toLowerCase();
		return lower.contains("timed out") || lower.contains("timeout");
	}
}
