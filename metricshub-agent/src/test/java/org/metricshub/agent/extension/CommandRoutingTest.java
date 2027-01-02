package org.metricshub.agent.extension;

import static java.util.function.Function.identity;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.helpers.LocalOsHandler;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.command.CommandSettings;
import org.metricshub.engine.strategy.command.CommandTransport;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.localcommand.LocalCommandConfiguration;
import org.metricshub.extension.ssh.SshConfiguration;

/**
 * Who runs the commands of a host, for every combination of protocols, with the real extensions. A change in this table
 * changes the account that runs the commands of existing configurations, or the connectors they detect.
 */
class CommandRoutingTest {

	private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

	private static final String SSH = "ssh: { username: sshUser, password: x, timeout: 31 }";
	private static final String SSH_SUDO = "ssh: { username: sshUser, password: x, timeout: 31, useSudo: true }";
	private static final String OS = "localCommand: { timeout: 32 }";
	private static final String OS_SUDO = "localCommand: { timeout: 32, useSudo: true }";
	private static final String OS_USER = "localCommand: { timeout: 32, username: osUser, password: x }";
	private static final String WMI = "wmi: { timeout: 33 }";
	private static final String WMI_USER = "wmi: { username: wmiUser, password: x, timeout: 33 }";
	private static final String WINRM = "winrm: { username: winrmUser, password: x, timeout: 34 }";
	private static final String SNMP = "snmp: { community: public }";
	private static final String IPMI_BMC = "ipmi: { username: u, password: x, hostname: 192.0.2.2 }";

	private static final String LOCAL = "localhost";
	private static final String REMOTE = "192.0.2.1";

	private static final String EXPECTED = """
		local linux localCommand -> eligible | LocalCommandTransport user=null timeout=32 | LocalCommandTransport user=null timeout=32
		local linux localCommand+sudo -> eligible | LocalCommandTransport user=null timeout=32 sudo | LocalCommandTransport user=null timeout=32 sudo
		local linux localCommand+user -> eligible | LocalCommandTransport user=osUser timeout=32 | LocalCommandTransport user=osUser timeout=32
		local linux ssh+user -> eligible | LocalCommandTransport user=sshUser timeout=31 | LocalCommandTransport user=sshUser timeout=31
		local linux ssh+user+sudo -> eligible | LocalCommandTransport user=sshUser timeout=31 | LocalCommandTransport user=sshUser timeout=31
		local linux ssh+user localCommand+sudo -> eligible | LocalCommandTransport user=sshUser timeout=32 sudo | LocalCommandTransport user=sshUser timeout=32 sudo
		local linux ssh+user localCommand+user -> eligible | LocalCommandTransport user=osUser timeout=32 | LocalCommandTransport user=osUser timeout=32
		local linux snmp -> not eligible | nobody | ClientException
		local linux localCommand ipmi+user@192.0.2.2 -> eligible | LocalCommandTransport user=null timeout=32 | LocalCommandTransport user=null timeout=32
		local linux ssh+user ipmi+user@192.0.2.2 -> eligible | SshCommandTransport user=sshUser timeout=31 | LocalCommandTransport user=sshUser timeout=31
		local windows wmi -> eligible | LocalCommandTransport user=null timeout=33 | LocalCommandTransport user=null timeout=33
		local windows wmi+user -> eligible | LocalCommandTransport user=null timeout=33 | LocalCommandTransport user=null timeout=33
		local windows wmi localCommand -> eligible | LocalCommandTransport user=null timeout=32 | LocalCommandTransport user=null timeout=32
		local windows wmi+user localCommand -> eligible | LocalCommandTransport user=null timeout=32 | LocalCommandTransport user=null timeout=32
		local windows wmi ssh+user -> eligible | LocalCommandTransport user=sshUser timeout=31 | LocalCommandTransport user=sshUser timeout=31
		local windows wmi ipmi+user@192.0.2.2 -> eligible | LocalCommandTransport user=null timeout=33 | LocalCommandTransport user=null timeout=33
		local windows winrm+user -> eligible | WinRmRequestExecutor user=winrmUser timeout=34 | LocalCommandTransport user=null timeout=34
		local windows winrm+user wmi -> eligible | WinRmRequestExecutor user=winrmUser timeout=34 | LocalCommandTransport user=null timeout=33
		local windows winrm+user localCommand -> eligible | LocalCommandTransport user=null timeout=32 | LocalCommandTransport user=null timeout=32
		local windows winrm+user ssh+user -> eligible | LocalCommandTransport user=sshUser timeout=31 | LocalCommandTransport user=sshUser timeout=31
		remote linux ssh+user -> eligible | SshCommandTransport user=sshUser timeout=31 | LocalCommandTransport user=sshUser timeout=31
		remote linux ssh+user+sudo -> eligible | SshCommandTransport user=sshUser timeout=31 sudo | LocalCommandTransport user=sshUser timeout=31
		remote linux ssh+user localCommand+sudo -> eligible | SshCommandTransport user=sshUser timeout=32 sudo | LocalCommandTransport user=sshUser timeout=32 sudo
		remote linux ssh+user localCommand+user -> eligible | SshCommandTransport user=sshUser timeout=32 | LocalCommandTransport user=osUser timeout=32
		remote linux ssh+user localCommand@localhost -> eligible | SshCommandTransport user=sshUser timeout=32 | LocalCommandTransport user=sshUser timeout=32
		remote storage localCommand -> eligible | nobody | LocalCommandTransport user=null timeout=32
		remote storage localCommand+user snmp -> eligible | nobody | LocalCommandTransport user=osUser timeout=32
		remote storage snmp -> not eligible | nobody | ClientException
		remote storage snmp localCommand@localhost -> eligible | nobody | LocalCommandTransport user=null timeout=32
		remote windows wmi+user -> eligible | WmiRequestExecutor user=wmiUser timeout=33 | ClientException
		remote windows wmi -> eligible | NoCredentialProvidedException | ClientException
		remote windows winrm+user -> eligible | WinRmRequestExecutor user=winrmUser timeout=34 | ClientException
		remote windows winrm+user wmi+user -> eligible | WinRmRequestExecutor user=winrmUser timeout=34 | ClientException
		remote windows winrm+user wmi+user localCommand -> eligible | WinRmRequestExecutor user=winrmUser timeout=34 | LocalCommandTransport user=null timeout=32
		remote windows wmi+user localCommand -> eligible | WmiRequestExecutor user=wmiUser timeout=33 | LocalCommandTransport user=null timeout=32
		remote windows wmi+user ssh+user -> eligible | WmiRequestExecutor user=wmiUser timeout=33 | LocalCommandTransport user=sshUser timeout=31
		remote ? wmi+user -> not eligible | WmiRequestExecutor user=wmiUser timeout=33 | ClientException
		remote ? winrm+user ssh+user -> eligible | SshCommandTransport user=sshUser timeout=31 | LocalCommandTransport user=sshUser timeout=31""";

	private static final ExtensionManager EXTENSIONS = ExtensionManager.builder()
		.withProtocolExtensions(
			// The order of the jars in the extensions folder
			ServiceLoader.load(IProtocolExtension.class)
				.stream()
				.map(ServiceLoader.Provider::get)
				.sorted(Comparator.comparing(IProtocolExtension::getIdentifier))
				.toList()
		)
		.build();

	@Test
	void testRouting() {
		final String actual = Stream.of(
			route(LOCAL, DeviceKind.LINUX, OS),
			route(LOCAL, DeviceKind.LINUX, OS_SUDO),
			route(LOCAL, DeviceKind.LINUX, OS_USER),
			route(LOCAL, DeviceKind.LINUX, SSH),
			route(LOCAL, DeviceKind.LINUX, SSH_SUDO),
			route(LOCAL, DeviceKind.LINUX, SSH, OS_SUDO),
			route(LOCAL, DeviceKind.LINUX, SSH, OS_USER),
			route(LOCAL, DeviceKind.LINUX, SNMP),
			route(LOCAL, DeviceKind.LINUX, OS, IPMI_BMC),
			route(LOCAL, DeviceKind.LINUX, SSH, IPMI_BMC),
			route(LOCAL, DeviceKind.WINDOWS, WMI),
			route(LOCAL, DeviceKind.WINDOWS, WMI_USER),
			route(LOCAL, DeviceKind.WINDOWS, WMI, OS),
			route(LOCAL, DeviceKind.WINDOWS, WMI_USER, OS),
			route(LOCAL, DeviceKind.WINDOWS, WMI, SSH),
			route(LOCAL, DeviceKind.WINDOWS, WMI, IPMI_BMC),
			route(LOCAL, DeviceKind.WINDOWS, WINRM),
			route(LOCAL, DeviceKind.WINDOWS, WINRM, WMI),
			route(LOCAL, DeviceKind.WINDOWS, WINRM, OS),
			route(LOCAL, DeviceKind.WINDOWS, WINRM, SSH),
			route(REMOTE, DeviceKind.LINUX, SSH),
			route(REMOTE, DeviceKind.LINUX, SSH_SUDO),
			route(REMOTE, DeviceKind.LINUX, SSH, OS_SUDO),
			route(REMOTE, DeviceKind.LINUX, SSH, OS_USER),
			route(REMOTE, DeviceKind.LINUX, SSH, "localCommand: { timeout: 32, hostname: localhost }"),
			route(REMOTE, DeviceKind.STORAGE, OS),
			route(REMOTE, DeviceKind.STORAGE, OS_USER, SNMP),
			route(REMOTE, DeviceKind.STORAGE, SNMP),
			route(REMOTE, DeviceKind.STORAGE, SNMP, "localCommand: { timeout: 32, hostname: localhost }"),
			route(REMOTE, DeviceKind.WINDOWS, WMI_USER),
			route(REMOTE, DeviceKind.WINDOWS, WMI),
			route(REMOTE, DeviceKind.WINDOWS, WINRM),
			route(REMOTE, DeviceKind.WINDOWS, WINRM, WMI_USER),
			route(REMOTE, DeviceKind.WINDOWS, WINRM, WMI_USER, OS),
			route(REMOTE, DeviceKind.WINDOWS, WMI_USER, OS),
			route(REMOTE, DeviceKind.WINDOWS, WMI_USER, SSH),
			route(REMOTE, null, WMI_USER),
			route(REMOTE, null, WINRM, SSH)
		).collect(Collectors.joining("\n"));

		assertEquals(EXPECTED, actual);
	}

	@Test
	void testSettings() {
		final SshConfiguration ssh = SshConfiguration.sshConfigurationBuilder()
			.username("user")
			.password("password".toCharArray())
			.timeout(4L)
			.useSudo(true)
			.useSudoCommands(Set.of("ssh"))
			.build();
		final LocalCommandConfiguration localCommand = LocalCommandConfiguration.builder()
			.hostname("array-management")
			.timeout(2L)
			.useSudo(true)
			.useSudoCommands(Set.of("os"))
			.build();
		final TelemetryManager both = telemetryManager(ssh, localCommand);

		// Over SSH: the longer timeout, so that localCommand does not shorten it, and the sudo of ssh first
		final CommandSettings remote = CommandSettings.ssh(both);
		assertEquals(REMOTE, remote.hostname());
		assertEquals("user", remote.username());
		assertArrayEquals("password".toCharArray(), remote.password());
		assertFalse(remote.windows());
		assertEquals(4L, remote.timeout());
		assertEquals(Set.of("ssh"), remote.sudo().useSudoCommands());

		// On the collector: never the sudo of ssh, and the account of ssh when localCommand has none
		final CommandSettings local = CommandSettings.local(both);
		assertEquals(REMOTE, local.hostname());
		assertEquals("user", local.username());
		assertArrayEquals("password".toCharArray(), local.password());
		assertEquals(LocalOsHandler.isWindows(), local.windows());
		assertEquals(2L, local.timeout());
		assertEquals(Set.of("os"), local.sudo().useSudoCommands());
		assertNull(CommandSettings.local(telemetryManager(ssh)).sudo());
		assertEquals(4L, CommandSettings.local(telemetryManager(ssh)).timeout());

		// localCommand has a username: its hostname and its password go with it, even without a password
		localCommand.setUsername("monitoring");
		assertEquals("array-management", CommandSettings.local(both).hostname());
		assertEquals("monitoring", CommandSettings.local(both).username());
		assertNull(CommandSettings.local(both).password());
		assertEquals("user", CommandSettings.ssh(both).username());

		// ssh does not enable sudo: localCommand
		ssh.setUseSudo(false);
		assertEquals(Set.of("os"), CommandSettings.ssh(both).sudo().useSudoCommands());

		// The call of a tool decides, for each command
		both.setToolSudo(false);
		assertFalse(CommandSettings.ssh(both).sudo().isUseSudo());
		assertFalse(CommandSettings.local(both).sudo().isUseSudo());

		final CommandSettings none = CommandSettings.local(telemetryManager());
		assertEquals(REMOTE, none.hostname());
		assertNull(none.username());
		assertNull(none.sudo());
		assertNull(none.timeout());
	}

	private static TelemetryManager telemetryManager(final IConfiguration... configurations) {
		return TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname(REMOTE)
					.hostType(DeviceKind.LINUX)
					.configurations(Stream.of(configurations).collect(Collectors.toMap(IConfiguration::getClass, identity())))
					.build()
			)
			.build();
	}

	/**
	 * @param hostname  The name of the host
	 * @param hostType  Its type, <code>null</code> when it is not known
	 * @param protocols Its protocols, in YAML
	 * @return Who runs its commands: whether the commandLine connectors are tested, then who runs a command, and a command
	 *         with executeLocally
	 */
	private static String route(final String hostname, final DeviceKind hostType, final String... protocols) {
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations = new HashMap<>();
		final StringBuilder name = new StringBuilder(hostname.equals(LOCAL) ? "local" : "remote").append(' ')
			.append(hostType == null ? "?" : hostType.name().toLowerCase());
		for (final String protocol : protocols) {
			try {
				final Map.Entry<String, JsonNode> entry = YAML.readTree(protocol).fields().next();
				final IConfiguration configuration = EXTENSIONS.buildConfigurationFromJsonNode(
					entry.getKey(),
					entry.getValue(),
					password -> password
				).orElseThrow();
				if (configuration.getHostname() == null) {
					configuration.setHostname(hostname);
				}
				configurations.put(configuration.getClass(), configuration);
				name.append(' ')
					.append(entry.getKey())
					.append(entry.getValue().has("username") ? "+user" : "")
					.append(entry.getValue().has("useSudo") ? "+sudo" : "")
					.append(entry.getValue().has("hostname") ? "@" + entry.getValue().get("hostname").asText() : "");
			} catch (Exception e) {
				throw new IllegalStateException(e);
			}
		}
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname(hostname)
			.hostType(hostType)
			.configurations(configurations)
			.build();
		final boolean localhost = hostConfiguration.targetsLocalhost();
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(hostConfiguration)
			.hostProperties(HostProperties.builder().isLocalhost(localhost).build())
			.build();
		return "%s -> %s | %s | %s".formatted(
			name,
			hostConfiguration.determineAcceptedSources(localhost, EXTENSIONS).contains(CommandLineSource.class)
				? "eligible"
				: "not eligible",
			open(telemetryManager, false),
			open(telemetryManager, true)
		);
	}

	private static String open(final TelemetryManager telemetryManager, final boolean executeLocally) {
		try {
			final Optional<CommandTransport> transport = EXTENSIONS.openCommandTransport(telemetryManager, executeLocally);
			if (transport.isEmpty()) {
				return "nobody";
			}
			final String implementation = transport.get().toString();
			final CommandSettings settings = transport.get().settings();
			return "%s user=%s timeout=%s%s".formatted(
				List.of("LocalCommandTransport", "SshCommandTransport", "WinRmRequestExecutor", "WmiRequestExecutor")
					.stream()
					.filter(implementation::contains)
					.findFirst()
					.orElse(implementation),
				settings.username(),
				settings.timeout(),
				settings.sudo() != null && settings.sudo().isUseSudo() ? " sudo" : ""
			);
		} catch (Exception e) {
			return e.getClass().getSimpleName();
		}
	}
}
