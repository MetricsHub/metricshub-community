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
import org.metricshub.extension.oscommand.OsCommandConfiguration;
import org.metricshub.extension.oscommand.OsCommandExtension;
import org.mockito.MockedStatic;
import picocli.CommandLine;

class OsCommandConfigCliTest {

	private static OsCommandConfiguration parse(final String defaultUsername, final String... arguments)
		throws Exception {
		final OsCommandConfigCli cli = new OsCommandConfigCli();
		new CommandLine(cli).parseArgs(arguments);
		return (OsCommandConfiguration) cli.toConfiguration(defaultUsername, "default".toCharArray());
	}

	@Test
	void testToConfiguration() throws Exception {
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(new OsCommandExtension()))
			.build();
		try (MockedStatic<CliExtensionManager> cliExtensionManager = mockStatic(CliExtensionManager.class)) {
			cliExtensionManager.when(CliExtensionManager::getExtensionManagerSingleton).thenReturn(extensionManager);

			final OsCommandConfiguration all = parse(
				"admin",
				"--oscommand",
				"--oscommand-username=user",
				"--oscommand-password=secret",
				"--oscommand-timeout=2m",
				"--oscommand-usesudo-commands=lsof,dmidecode",
				"--oscommand-sudo-command=pfexec",
				"--oscommand-hostname=array"
			);
			assertEquals("user", all.getUsername());
			assertArrayEquals("secret".toCharArray(), all.getPassword());
			assertEquals(120L, all.getTimeout());
			assertTrue(all.isUseSudo());
			assertEquals(Set.of("lsof", "dmidecode"), all.getUseSudoCommands());
			assertEquals("pfexec", all.getSudoCommand());
			assertEquals("array", all.getHostname());

			// Without its own options: the top-level credentials, no sudo, the default timeout
			final OsCommandConfiguration defaults = parse("admin", "--oscommand");
			assertEquals("admin", defaults.getUsername());
			assertArrayEquals("default".toCharArray(), defaults.getPassword());
			assertEquals(30L, defaults.getTimeout());
			assertFalse(defaults.isUseSudo());

			assertNull(parse(null, "--oscommand").getUsername());
		}
	}
}
