package org.metricshub.extension.oscommand;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.command.LocalCommandTransport;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.mockito.MockedStatic;

class OsCommandExtensionTest {

	private final OsCommandExtension extension = new OsCommandExtension();

	private static TelemetryManager telemetryManager(
		final HostProperties hostProperties,
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations
	) {
		return TelemetryManager.builder()
			.hostConfiguration(HostConfiguration.builder().hostname("host").configurations(configurations).build())
			.hostProperties(hostProperties)
			.build();
	}

	@Test
	void testIsFoundByTheServiceLoader() {
		assertTrue(
			ServiceLoader.load(IProtocolExtension.class)
				.stream()
				.anyMatch(provider -> OsCommandExtension.class.equals(provider.type()))
		);
		assertEquals("oscommand", extension.getIdentifier());
		assertTrue(extension.isSupportedConfigurationType("osCommand"));
		assertFalse(extension.isSupportedConfigurationType("ssh"));
		assertTrue(extension.isValidConfiguration(new OsCommandConfiguration()));
		assertFalse(extension.isValidConfiguration(mock(IConfiguration.class)));
		assertEquals(
			Map.of(OsCommandConfiguration.class, Set.of(CommandLineSource.class)),
			extension.getConfigurationToSourceMapping()
		);
	}

	@Test
	void testBuildConfiguration() throws Exception {
		final ObjectMapper mapper = new ObjectMapper();
		final OsCommandConfiguration configuration = (OsCommandConfiguration) extension.buildConfiguration(
			"osCommand",
			mapper.readTree("{\"timeout\":\"2m\",\"username\":\"user\",\"password\":\"encrypted\",\"useSudo\":true}"),
			password -> "decrypted".toCharArray()
		);
		assertEquals(120L, configuration.getTimeout());
		assertEquals("user", configuration.getUsername());
		assertArrayEquals("decrypted".toCharArray(), configuration.getPassword());
		assertTrue(configuration.isUseSudo());
		assertEquals("sudo", configuration.getSudoCommand());

		final var invalid = mapper.readTree("{\"timeout\":\"soon\"}");
		assertThrows(InvalidConfigurationException.class, () -> extension.buildConfiguration("osCommand", invalid, null));
	}

	@Test
	void testCheckProtocol() {
		final Map<Class<? extends IConfiguration>, IConfiguration> osCommand = Map.of(
			OsCommandConfiguration.class,
			OsCommandConfiguration.builder().timeout(5L).build()
		);
		final HostProperties localhost = HostProperties.builder().isLocalhost(true).build();
		final HostProperties localCommands = HostProperties.builder().osCommandExecutesLocally(true).build();
		try (MockedStatic<LocalCommandTransport> local = mockStatic(LocalCommandTransport.class)) {
			local.when(() -> LocalCommandTransport.check(eq("host"), eq(5L), any())).thenReturn(true, false);

			// localhost, then a remote host whose connectors run commands on the collector
			assertEquals(Optional.of(true), extension.checkProtocol(telemetryManager(localhost, osCommand)));
			assertEquals(Optional.of(false), extension.checkProtocol(telemetryManager(localCommands, osCommand)));
			local.clearInvocations();

			// No command, no osCommand, or the check of ssh
			final IConfiguration ssh = mock(IConfiguration.class);
			when(ssh.isCorrespondingProtocol("ssh")).thenReturn(true);
			assertEquals(
				Optional.empty(),
				extension.checkProtocol(telemetryManager(HostProperties.builder().build(), osCommand))
			);
			assertEquals(Optional.empty(), extension.checkProtocol(telemetryManager(localhost, Map.of())));
			assertEquals(
				Optional.empty(),
				extension.checkProtocol(
					telemetryManager(
						localhost,
						Map.of(IConfiguration.class, ssh, OsCommandConfiguration.class, new OsCommandConfiguration())
					)
				)
			);
			// The other protocol of a remote host tells whether the device answers
			assertEquals(
				Optional.empty(),
				extension.checkProtocol(
					telemetryManager(
						localCommands,
						Map.of(
							IConfiguration.class,
							mock(IConfiguration.class),
							OsCommandConfiguration.class,
							new OsCommandConfiguration()
						)
					)
				)
			);
			local.verify(() -> LocalCommandTransport.check(any(), any(Long.class), any()), never());
		}
	}

	@Test
	void testCheckRunsARealCommand() {
		assertEquals(
			Optional.of(true),
			extension.checkProtocol(
				telemetryManager(
					HostProperties.builder().isLocalhost(true).build(),
					Map.of(OsCommandConfiguration.class, new OsCommandConfiguration())
				)
			)
		);
	}
}
