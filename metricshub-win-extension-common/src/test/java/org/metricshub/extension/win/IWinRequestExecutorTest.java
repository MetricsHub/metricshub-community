package org.metricshub.extension.win;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.WMI_DEFAULT_NAMESPACE;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.telemetry.TelemetryManager;

class IWinRequestExecutorTest {

	private static final String HOSTNAME = "host";

	@Test
	void testIsAcceptableWmiComError() {
		assertFalse(IWinRequestExecutor.isAcceptableWmiComError(null));
		assertFalse(IWinRequestExecutor.isAcceptableWmiComError(" "));
		assertTrue(IWinRequestExecutor.isAcceptableWmiComError("WBEM_E_INVALID_CLASS"));
		assertTrue(IWinRequestExecutor.isAcceptableWmiComError("WBEM_E_INVALID_NAMESPACE"));
		assertTrue(IWinRequestExecutor.isAcceptableWmiComError("WBEM_E_NOT_FOUND"));
	}

	@Test
	void testIsAuthenticationRefusedIsFalseByDefault() {
		assertFalse(mock(IWinRequestExecutor.class, CALLS_REAL_METHODS).isAuthenticationRefused(new Exception()));
	}

	@Test
	void testCheckWqlCredentials() throws ClientException {
		final IWinConfiguration configuration = WmiTestConfiguration.builder().build();
		final TelemetryManager telemetryManager = TelemetryManager.builder().build();
		final IWinRequestExecutor executor = mock(IWinRequestExecutor.class, CALLS_REAL_METHODS);
		final ClientException refusal = new ClientException("refused");
		final ClientException timeout = new ClientException("timed out");
		doReturn(true).when(executor).isAuthenticationRefused(same(refusal));
		doReturn(false).when(executor).isAuthenticationRefused(same(timeout));
		doReturn(false).when(executor).isAcceptableException(any());

		// A result: the credentials are accepted
		doReturn(List.of(List.of("HOST"))).when(executor)
			.executeWmi(
				eq(HOSTNAME),
				same(configuration),
				eq(IWinRequestExecutor.WQL_TEST_QUERY),
				eq(WMI_DEFAULT_NAMESPACE),
				isNull(),
				same(telemetryManager.getRequestStats())
			);
		assertEquals(Optional.of(true), executor.checkWqlCredentials(HOSTNAME, configuration, telemetryManager));

		// A refusal
		doThrow(refusal).when(executor).executeWmi(any(), any(), any(), any(), any(), any());
		assertEquals(Optional.of(false), executor.checkWqlCredentials(HOSTNAME, configuration, telemetryManager));

		// A timeout: no verdict
		doThrow(timeout).when(executor).executeWmi(any(), any(), any(), any(), any(), any());
		assertEquals(Optional.empty(), executor.checkWqlCredentials(HOSTNAME, configuration, telemetryManager));

		// A missing class or namespace: only an authenticated session learns it
		doReturn(true).when(executor).isAcceptableException(same(timeout));
		assertEquals(Optional.of(true), executor.checkWqlCredentials(HOSTNAME, configuration, telemetryManager));
	}

	@Test
	void testReadHostTime() throws Exception {
		final IWinRequestExecutor executor = mock(IWinRequestExecutor.class, CALLS_REAL_METHODS);
		final WmiTestConfiguration configuration = WmiTestConfiguration.builder().build();
		doReturn(List.of(List.of("2026", "12", "12", "10", "30", "5"))).when(executor)
			.executeWmi("host", configuration, IWinRequestExecutor.UTC_TIME_QUERY, "root\\cimv2", null, null);
		assertEquals(Optional.of(1797071405L), executor.readHostTime("host", configuration, null));

		doThrow(new ClientException("timeout")).when(executor)
			.executeWmi("host", configuration, IWinRequestExecutor.UTC_TIME_QUERY, "root\\cimv2", null, null);
		assertEquals(Optional.empty(), executor.readHostTime("host", configuration, null));
	}
}
