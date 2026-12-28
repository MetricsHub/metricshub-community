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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.extension.oscommand.SshConfiguration;
import org.metricshub.web.dto.uiconfig.HostTypeDetectionResponseDto;
import org.metricshub.web.dto.uiconfig.HostUpCheckResponseDto;
import org.metricshub.web.dto.uiconfig.ProtocolCheckRequestDto;
import org.metricshub.web.mcp.ProtocolCheckResponse;
import org.mockito.Mockito;
import org.springframework.web.server.ResponseStatusException;

class UiProtocolCheckServiceTest {

	private ProtocolHealthCheckService protocolHealthCheckService;
	private UiProtocolCheckService uiProtocolCheckService;

	@BeforeEach
	void setUp() {
		protocolHealthCheckService = Mockito.mock(ProtocolHealthCheckService.class);
		uiProtocolCheckService = new UiProtocolCheckService(protocolHealthCheckService);
	}

	@Test
	void testCheckLocalhost() {
		// 192.0.2.1 is reserved for documentation (RFC 5737): never an address of this machine, and no DNS query
		assertEquals(
			Map.of("localhost", true, "127.0.0.1", true, "192.0.2.1", false),
			uiProtocolCheckService.checkLocalhost(List.of("localhost", "127.0.0.1", "192.0.2.1", "localhost", " "))
		);
	}

	@Test
	void testHostUpWhenReachable() {
		when(protocolHealthCheckService.checkWithInlineConfiguration(eq("server1"), eq("ssh"), any())).thenReturn(
			ProtocolCheckResponse.builder().hostname("server1").isReachable(true).responseTime(42.0).build()
		);

		final ProtocolCheckRequestDto request = new ProtocolCheckRequestDto();
		request.setHostname("server1");
		request.setProtocol("ssh");
		request.setProtocolConfig(
			Map.of("ssh", SshConfiguration.sshConfigurationBuilder().username("admin").port(22).build())
		);

		final HostUpCheckResponseDto result = uiProtocolCheckService.checkHostUp(request);

		assertEquals(1, result.getHostUp());
		assertFalse(result.isTimedOut());
		assertEquals(42.0, result.getResponseTimeMs());
	}

	@ParameterizedTest
	@MethodSource("authenticationVerdicts")
	void testAuthenticationMappedToFlag(final Boolean authentication, final Integer expected) {
		when(protocolHealthCheckService.checkWithInlineConfiguration(eq("server1"), eq("ssh"), any())).thenReturn(
			ProtocolCheckResponse.builder().hostname("server1").isReachable(true).authentication(authentication).build()
		);

		final ProtocolCheckRequestDto request = new ProtocolCheckRequestDto();
		request.setHostname("server1");
		request.setProtocol("ssh");

		final HostUpCheckResponseDto result = uiProtocolCheckService.checkHostUp(request);

		assertEquals(1, result.getHostUp());
		assertEquals(expected, result.getAuthentication());
	}

	private static Stream<Arguments> authenticationVerdicts() {
		return Stream.of(Arguments.of(true, 1), Arguments.of(false, 0), Arguments.of(null, null));
	}

	@Test
	void testHostDownWhenUnreachable() {
		when(protocolHealthCheckService.checkWithInlineConfiguration(eq("server1"), eq("ssh"), any())).thenReturn(
			ProtocolCheckResponse.builder().hostname("server1").isReachable(false).build()
		);

		final ProtocolCheckRequestDto request = new ProtocolCheckRequestDto();
		request.setHostname("server1");
		request.setProtocol("ssh");

		final HostUpCheckResponseDto result = uiProtocolCheckService.checkHostUp(request);

		assertEquals(0, result.getHostUp());
		assertFalse(result.isTimedOut());
	}

	@Test
	void testTimeoutMessage() {
		when(protocolHealthCheckService.checkWithInlineConfiguration(eq("server1"), eq("ssh"), any())).thenReturn(
			ProtocolCheckResponse.builder()
				.hostname("server1")
				.errorMessage("Command \"echo test\" execution has timed out after 2 s")
				.build()
		);

		final ProtocolCheckRequestDto request = new ProtocolCheckRequestDto();
		request.setHostname("server1");
		request.setProtocol("ssh");

		final HostUpCheckResponseDto result = uiProtocolCheckService.checkHostUp(request);

		assertTrue(result.isTimedOut());
		assertNull(result.getHostUp());
		assertEquals("Connection timed out.", result.getErrorMessage());
	}

	private HostTypeDetectionResponseDto detect(final Set<DeviceKind> hostTypes) throws InvalidConfigurationException {
		when(protocolHealthCheckService.detectHostTypes(eq("server1"), any())).thenReturn(hostTypes);
		final ProtocolCheckRequestDto request = new ProtocolCheckRequestDto();
		request.setHostname("server1");
		request.setProtocolConfig(Map.of("ssh", SshConfiguration.sshConfigurationBuilder().username("admin").build()));
		return uiProtocolCheckService.detectHostTypes(request);
	}

	@Test
	void testDetectHostTypes() throws InvalidConfigurationException {
		// One type and a management card: the type of the host
		HostTypeDetectionResponseDto result = detect(Set.of(DeviceKind.LINUX, DeviceKind.OOB));
		assertEquals(List.of("linux", "oob"), result.getHostTypes());
		assertEquals("linux", result.getHostType());

		// Several candidates: no type yet
		result = detect(Set.of(DeviceKind.LINUX, DeviceKind.NETWORK, DeviceKind.STORAGE));
		assertEquals(List.of("linux", "network", "storage"), result.getHostTypes());
		assertNull(result.getHostType());

		// The protocols cannot tell
		result = detect(Set.of());
		assertEquals(List.of(), result.getHostTypes());
		assertNull(result.getHostType());
	}

	@Test
	void testDetectHostTypesWithInvalidConfiguration() throws InvalidConfigurationException {
		when(protocolHealthCheckService.detectHostTypes(eq("server1"), any())).thenThrow(
			new InvalidConfigurationException("No username configured for protocol SSH.")
		);
		final ProtocolCheckRequestDto request = new ProtocolCheckRequestDto();
		request.setHostname("server1");
		request.setProtocolConfig(Map.of("ssh", SshConfiguration.sshConfigurationBuilder().build()));
		final HostTypeDetectionResponseDto result = uiProtocolCheckService.detectHostTypes(request);
		assertEquals("No username configured for protocol SSH.", result.getErrorMessage());
		assertEquals(List.of(), result.getHostTypes());
		assertNull(result.getHostType());
	}

	@Test
	void testDetectHostTypesWithoutHostname() {
		final ProtocolCheckRequestDto request = new ProtocolCheckRequestDto();
		request.setHostname(" ");
		assertThrows(ResponseStatusException.class, () -> uiProtocolCheckService.detectHostTypes(request));
	}

	@Test
	void testDetectHostTypesWithoutProtocol() throws InvalidConfigurationException {
		// The protocols that cannot be built are dropped by the deserializer
		final ProtocolCheckRequestDto request = new ProtocolCheckRequestDto();
		request.setHostname("server1");
		request.setProtocolConfig(Map.of());
		assertThrows(ResponseStatusException.class, () -> uiProtocolCheckService.detectHostTypes(request));
		verify(protocolHealthCheckService, never()).detectHostTypes(any(), any());
	}
}
