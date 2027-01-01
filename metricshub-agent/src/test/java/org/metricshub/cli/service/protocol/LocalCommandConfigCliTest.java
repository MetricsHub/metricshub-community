package org.metricshub.cli.service.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mockStatic;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.metricshub.cli.service.CliExtensionManager;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.extension.localcommand.LocalCommandConfiguration;
import org.metricshub.extension.localcommand.LocalCommandExtension;
import org.mockito.MockedStatic;
import picocli.CommandLine;

class LocalCommandConfigCliTest {

	private static LocalCommandConfiguration parse(final String defaultUsername, final String... arguments)
		throws Exception {
		final LocalCommandConfigCli cli = new LocalCommandConfigCli();
		new CommandLine(cli).parseArgs(arguments);
		return (LocalCommandConfiguration) cli.toConfiguration(defaultUsername, "default".toCharArray());
	}

	@Test
	void testToConfiguration() throws Exception {
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(new LocalCommandExtension()))
			.build();
		try (MockedStatic<CliExtensionManager> cliExtensionManager = mockStatic(CliExtensionManager.class)) {
			cliExtensionManager.when(CliExtensionManager::getExtensionManagerSingleton).thenReturn(extensionManager);

			final LocalCommandConfiguration all = parse(
				"admin",
				"--localcommand",
				"--localcommand-username=user",
				"--localcommand-password=secret",
				"--localcommand-timeout=2m",
				"--localcommand-usesudo-commands=lsof,dmidecode",
				"--localcommand-sudo-command=pfexec",
				"--localcommand-hostname=array"
			);
			assertEquals("user", all.getUsername());
			assertArrayEquals("secret".toCharArray(), all.getPassword());
			assertEquals(120L, all.getTimeout());
			assertTrue(all.isUseSudo());
			assertEquals(Set.of("lsof", "dmidecode"), all.getUseSudoCommands());
			assertEquals("pfexec", all.getSudoCommand());
			assertEquals("array", all.getHostname());

			// Without its own options: the top-level credentials, no sudo, the default timeout
			final LocalCommandConfiguration defaults = parse("admin", "--localcommand");
			assertEquals("admin", defaults.getUsername());
			assertArrayEquals("default".toCharArray(), defaults.getPassword());
			assertEquals(30L, defaults.getTimeout());
			assertFalse(defaults.isUseSudo());

			assertNull(parse(null, "--localcommand").getUsername());
		}
	}
}
