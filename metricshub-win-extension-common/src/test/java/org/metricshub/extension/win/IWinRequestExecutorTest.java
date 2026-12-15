package org.metricshub.extension.win;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.exception.ClientException;

class IWinRequestExecutorTest {

	@Test
	void testIsAcceptableWmiComError() {
		assertFalse(IWinRequestExecutor.isAcceptableWmiComError(null));
		assertFalse(IWinRequestExecutor.isAcceptableWmiComError(" "));
		assertTrue(IWinRequestExecutor.isAcceptableWmiComError("WBEM_E_INVALID_CLASS"));
		assertTrue(IWinRequestExecutor.isAcceptableWmiComError("WBEM_E_INVALID_NAMESPACE"));
		assertTrue(IWinRequestExecutor.isAcceptableWmiComError("WBEM_E_NOT_FOUND"));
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
