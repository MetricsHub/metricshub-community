package org.metricshub.extension.win;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.common.exception.NoCredentialProvidedException;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.strategy.command.Command;
import org.metricshub.engine.strategy.command.CommandSettings;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.TelemetryManager;

class WinCommandTransportTest {

	private static final String HOSTNAME = "test-host";

	private final IWinRequestExecutor executor = mock(IWinRequestExecutor.class);

	private static TelemetryManager telemetryManager(final boolean localhost, final WmiTestConfiguration configuration) {
		return TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(HOSTNAME)
					.hostId(HOSTNAME)
					.hostType(DeviceKind.WINDOWS)
					.configurations(Map.of(WmiTestConfiguration.class, configuration))
					.build()
			)
			.hostProperties(HostProperties.builder().isLocalhost(localhost).build())
			.build();
	}

	private static WmiTestConfiguration configuration(final String username) {
		return WmiTestConfiguration.builder().username(username).password("pwd".toCharArray()).timeout(120L).build();
	}

	private WinCommandTransport open(final TelemetryManager telemetryManager, final boolean executeLocally)
		throws Exception {
		return WinCommandTransport.open(executor, WmiTestConfiguration.class, telemetryManager, executeLocally);
	}

	@Test
	void aCommandRunsOnTheHostWithItsFilesAndItsTimeout() throws Exception {
		// localhost too, when credentials are configured for it
		for (final boolean localhost : new boolean[] { false, true }) {
			final TelemetryManager telemetryManager = telemetryManager(localhost, configuration("DOMAIN\\user"));
			final File script = new File("script.bat");
			when(
				executor.executeWinRemoteCommand(
					HOSTNAME,
					configuration("DOMAIN\\user"),
					"command",
					5L,
					List.of(script.getAbsolutePath()),
					telemetryManager.getRequestStats()
				)
			).thenReturn("output");

			final WinCommandTransport transport = open(telemetryManager, false);
			assertEquals("output", transport.execute(new Command("command", "masked", List.of(script), 5L)));

			final CommandSettings settings = transport.settings();
			assertEquals(HOSTNAME, settings.hostname());
			assertEquals("DOMAIN\\user", settings.username());
			assertArrayEquals("pwd".toCharArray(), settings.password());
			assertEquals(120L, settings.timeout());
			assertNull(settings.sudo());
			assertTrue(settings.windows());
		}
	}

	@Test
	void aCommandNeedsCredentials() {
		assertThrows(NoCredentialProvidedException.class, () -> open(telemetryManager(false, configuration(null)), false));
		assertThrows(NoCredentialProvidedException.class, () -> open(telemetryManager(false, configuration(" ")), false));
	}

	@Test
	void aCommandCannotRunOnTheCollector() {
		assertThrows(ClientException.class, () -> open(telemetryManager(false, configuration("user")), true));
	}
}
