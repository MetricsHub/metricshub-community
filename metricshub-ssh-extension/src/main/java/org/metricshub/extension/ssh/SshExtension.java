package org.metricshub.extension.ssh;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub SSH Extension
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

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.function.UnaryOperator;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.exception.NoCredentialProvidedException;
import org.metricshub.engine.common.helpers.LocalOsHandler;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.extension.ICommandTransportExtension;
import org.metricshub.engine.extension.IFileTransportExtension;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.command.CommandSettings;
import org.metricshub.engine.strategy.command.CommandTransport;
import org.metricshub.engine.strategy.command.LocalCommandTransport;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.detection.HostTypeDetector;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.source.file.FileTools;
import org.metricshub.engine.strategy.source.file.FileTransport;
import org.metricshub.engine.strategy.utils.SudoInformation;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.RequestStats;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolResult;
import org.metricshub.engine.tool.ToolText;
import org.metricshub.extension.ssh.file.SftpFileTransport;

/**
 * Provides an extension to handle SSH and OS command-based protocols for device monitoring. This extension
 * supports configuration validation, source and criterion processing, and protocol health checks.
 */
@Slf4j
public class SshExtension implements IProtocolExtension, IFileTransportExtension, ICommandTransportExtension {

	/**
	 * Supported configuration types
	 */
	public static final Set<String> SUPPORTED_CONFIGURATION_TYPES = Set.of("ssh", "oscommand");

	private final SshService sshService;

	/**
	 * Creates a new {@link SshExtension} with a default {@link SshService}.
	 */
	public SshExtension() {
		this(new SshService());
	}

	/**
	 * Creates a new {@link SshExtension} with the given {@link SshService}.
	 * Intended for testing.
	 *
	 * @param sshService The OS command service to use.
	 */
	SshExtension(final SshService sshService) {
		this.sshService = sshService;
	}

	/**
	 * Protocol up status value '1.0'
	 */
	public static final Double UP = 1.0;

	/**
	 * Protocol down status value '0.0'
	 */
	public static final Double DOWN = 0.0;

	/**
	 * SSH test command to execute
	 */
	public static final String SSH_TEST_COMMAND = "echo test";

	/**
	 * Prints the current time of a Unix host, in seconds since the epoch
	 */
	static final String UNIX_TIME_COMMAND = "date -u +%s";

	/**
	 * Prints the current time of a Windows host, in seconds since the epoch, whether OpenSSH runs cmd.exe or PowerShell
	 */
	static final String WINDOWS_TIME_COMMAND = "powershell -NoProfile -Command [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()";

	/**
	 * The command that names a Unix system: Linux, SunOS, HP-UX, AIX, OSF1, OS400, or MINGW/MSYS/CYGWIN on Windows
	 */
	static final String UNIX_NAME_COMMAND = "uname -s";

	/**
	 * The command that names a Windows system, from cmd.exe or PowerShell: "Microsoft Windows [Version ...]". Not
	 * <code>cmd /c ver</code>, which the OpenSSH server of Windows runs as <code>ver"</code>.
	 */
	static final String WINDOWS_VERSION_COMMAND = "cmd.exe /c ver";

	/**
	 * Identifier reported for the SSH protocol health check, and {@code operation_type} of the requests sent over SSH
	 * (remote commands, SSH health check, SFTP file operations)
	 */
	public static final String SSH_IDENTIFIER = "ssh";

	/**
	 * Identifier reported for the OS Command protocol health check, and {@code operation_type} of the local commands
	 */
	public static final String OS_COMMAND_IDENTIFIER = "oscommand";

	@Override
	public boolean isValidConfiguration(IConfiguration configuration) {
		return configuration instanceof SshConfiguration || configuration instanceof OsCommandConfiguration;
	}

	@Override
	public Set<Class<? extends Source>> getSupportedSources() {
		return Set.of(CommandLineSource.class, ListFilesSource.class, ReadFileSource.class);
	}

	@Override
	public Map<Class<? extends IConfiguration>, Set<Class<? extends Source>>> getConfigurationToSourceMapping() {
		return Map.ofEntries(
			Map.entry(SshConfiguration.class, Set.of(CommandLineSource.class, ListFilesSource.class, ReadFileSource.class)),
			Map.entry(OsCommandConfiguration.class, Set.of(CommandLineSource.class))
		);
	}

	@Override
	public Set<Class<? extends Criterion>> getSupportedCriteria() {
		return Set.of(CommandLineCriterion.class);
	}

	/**
	 * Checks that the SSH server answers, without sending any credentials: connects to it (version and key exchange)
	 * and disconnects. Only when a detected connector runs commands remotely over SSH; empty otherwise, so that a local
	 * command check keeps its single series.
	 *
	 * @param telemetryManager The telemetry manager holding the host configuration and properties
	 * @return {@code true} when the SSH server answers, {@code false} when it does not, empty when not checked
	 */
	@Override
	public Optional<Boolean> checkConnectivity(final TelemetryManager telemetryManager) {
		final SshConfiguration sshConfiguration = (SshConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(SshConfiguration.class);

		// The gates of the remote test of checkProtocol
		if (
			sshConfiguration == null ||
				!telemetryManager.getHostProperties().isMustCheckSshStatus() ||
				!telemetryManager.getHostProperties().isOsCommandExecutesRemotely()
		) {
			return Optional.empty();
		}

		final String hostname = telemetryManager.getHostname(List.of(SshConfiguration.class));

		log.info("Hostname {} - Checking SSH connectivity. Connecting without credentials.", hostname);

		try {
			SshService.recordSshCommand(telemetryManager.getRequestStats(), () -> {
				sshService.checkSshConnection(hostname, sshConfiguration, resolveTimeout(sshConfiguration));
				return null;
			});
			return Optional.of(true);
		} catch (Exception e) {
			// An interrupted check (job timeout, reload): keep the interrupt so that no other protocol is checked
			ThreadHelper.restoreInterrupt(e);
			log.debug("Hostname {} - Checking SSH connectivity. The SSH server does not answer: ", hostname, e);
			return Optional.of(false);
		}
	}

	/**
	 * Checks the protocol of the host:
	 * <ul>
	 * <li>without an SSH configuration, the local shell (see {@link #checkLocalOsCommand(TelemetryManager)});</li>
	 * <li>when a detected connector runs commands remotely over SSH, the SSH authentication: an {@code echo test}
	 * command sent with the configured credentials, {@code false} only when the server refuses them, empty on any other
	 * error. {@link #checkConnectivity(TelemetryManager)} reports whether the server answers;</li>
	 * <li>when the commands only run locally, the local shell.</li>
	 * </ul>
	 *
	 * @param telemetryManager The telemetry manager holding the host configuration and properties
	 * @return The verdict, empty when nothing is checked or no verdict is reached
	 */
	@Override
	public Optional<Boolean> checkProtocol(TelemetryManager telemetryManager) {
		// Retrieve SSH Configuration
		final SshConfiguration sshConfiguration = (SshConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(SshConfiguration.class);

		// Without an SSH configuration, OS commands can only run locally: check the local shell instead.
		if (sshConfiguration == null) {
			return checkLocalOsCommand(telemetryManager);
		}

		// Stop the SSH health check when the SSH status doesn't have to be checked
		if (!telemetryManager.getHostProperties().isMustCheckSshStatus()) {
			return Optional.empty();
		}

		// Retrieve the hostname from the SshConfiguration, otherwise from the telemetryManager
		String hostname = telemetryManager.getHostname(List.of(SshConfiguration.class));

		log.info("Hostname {} - Performing {} protocol health check.", hostname, getIdentifier());
		log.info("Hostname {} - Checking SSH protocol status. Sending an SSH 'echo test' command.", hostname);

		// Create and set the SSH result to null
		Double sshResult = UP;

		final long timeout = resolveTimeout(sshConfiguration);

		final RequestStats requestStats = telemetryManager.getRequestStats();

		// Execute Local test
		if (telemetryManager.getHostProperties().isOsCommandExecutesLocally()) {
			sshResult = localSshTest(hostname, timeout, requestStats);
		}

		// Remote commands: checkConnectivity probed the server, this is the authentication check
		if (telemetryManager.getHostProperties().isOsCommandExecutesRemotely()) {
			return remoteSshTest(
				hostname,
				sshConfiguration,
				telemetryManager.getHostConfiguration().getEffectiveHostType(),
				timeout,
				requestStats
			);
		}

		return Optional.of(UP.equals(sshResult));
	}

	/**
	 * Reads the time of the host with an SSH command. None on localhost, whose commands the collector runs itself, nor
	 * when the detected connectors only run commands locally ({@link #getIdentifier(TelemetryManager)} reports
	 * {@value #OS_COMMAND_IDENTIFIER}).
	 */
	@Override
	public Optional<Long> getHostTime(final TelemetryManager telemetryManager) {
		if (!SSH_IDENTIFIER.equals(getIdentifier(telemetryManager)) || telemetryManager.getHostProperties().isLocalhost()) {
			return Optional.empty();
		}
		final SshConfiguration sshConfiguration = (SshConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(SshConfiguration.class);
		return readHostTime(
			telemetryManager.getHostname(List.of(SshConfiguration.class)),
			sshConfiguration,
			telemetryManager.getHostConfiguration().getEffectiveHostType(),
			telemetryManager.getRequestStats()
		);
	}

	/**
	 * Reads the time of a host with an SSH command.
	 *
	 * @param hostname         The host
	 * @param sshConfiguration Its SSH configuration
	 * @param hostType         Its type: a Windows host runs PowerShell
	 * @param requestStats     The request statistics of the host, where the command is recorded, null for a tool
	 * @return the time of the host in seconds since the epoch, empty when the command fails
	 */
	private Optional<Long> readHostTime(
		final String hostname,
		final SshConfiguration sshConfiguration,
		final DeviceKind hostType,
		final RequestStats requestStats
	) {
		try {
			final String output = SshService.recordSshCommand(
				requestStats,
				() -> sshService.runSshCommand(
					DeviceKind.WINDOWS == hostType ? WINDOWS_TIME_COMMAND : UNIX_TIME_COMMAND,
					hostname,
					sshConfiguration,
					resolveTimeout(sshConfiguration),
					null,
					null,
					hostType
				)
			);
			return Optional.of(Long.parseLong(output.trim()));
		} catch (Exception e) {
			ThreadHelper.restoreInterrupt(e);
			log.debug("Hostname {} - Unable to read the time of the host through SSH: {}", hostname, e.getMessage());
			return Optional.empty();
		}
	}

	/**
	 * Over SSH, <code>uname -s</code> names a Unix system, otherwise <code>cmd.exe /c ver</code> names a Windows system. A
	 * host that runs neither, such as the command line interface of a storage system or a switch, is a device. A local
	 * host is the business of the engine, which knows its system.
	 */
	@Override
	public Set<DeviceKind> detectHostTypes(final TelemetryManager telemetryManager) {
		final SshConfiguration sshConfiguration = (SshConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(SshConfiguration.class);
		if (sshConfiguration == null) {
			return Set.of();
		}

		final String hostname = telemetryManager.getHostname(List.of(SshConfiguration.class));
		final long timeout = resolveTimeout(sshConfiguration);
		final RequestStats requestStats = telemetryManager.getRequestStats();

		try {
			final String unixName = runSshProbe(UNIX_NAME_COMMAND, hostname, sshConfiguration, timeout, requestStats);
			if (HostTypeDetector.findOperatingSystem(unixName).isPresent()) {
				return HostTypeDetector.fromSystemDescription(unixName);
			}

			final String windowsVersion = runSshProbe(
				WINDOWS_VERSION_COMMAND,
				hostname,
				sshConfiguration,
				timeout,
				requestStats
			);
			if (unixName == null && windowsVersion == null) {
				return null;
			}
			return HostTypeDetector.findOperatingSystem(windowsVersion).orElse(null) == DeviceKind.WINDOWS
				? Set.of(DeviceKind.WINDOWS)
				: HostTypeDetector.DEVICE_TYPES;
		} catch (Exception e) {
			// An interrupted detection (job timeout, reload): keep the interrupt
			ThreadHelper.restoreInterrupt(e);
			log.debug("Hostname {} - The SSH probe of the host type failed.", hostname, e);
			return null;
		}
	}

	/**
	 * Runs a command of the host type probe over SSH, counted in the requests of the host.
	 *
	 * @param command          The command to run.
	 * @param hostname         The hostname.
	 * @param sshConfiguration The SSH configuration.
	 * @param timeout          The timeout in seconds.
	 * @param requestStats     The request statistics of the host.
	 * @return What the command wrote
	 * @throws Exception When the SSH request fails.
	 */
	private String runSshProbe(
		final String command,
		final String hostname,
		final SshConfiguration sshConfiguration,
		final long timeout,
		final RequestStats requestStats
	) throws Exception {
		return SshService.recordSshCommand(
			requestStats,
			() -> sshService.runSshCommand(command, hostname, sshConfiguration, timeout, null, command, null)
		);
	}

	/**
	 * Opens the files of the host over SFTP: one SSH connection, which the engine closes.
	 */
	@Override
	public FileTransport openFileTransport(final TelemetryManager telemetryManager) throws IOException {
		return SftpFileTransport.open(
			SshRequestExecutor.createSshClientInstance(telemetryManager.getHostname(List.of(SshConfiguration.class))),
			telemetryManager
		);
	}

	@Override
	public CommandTransport openCommandTransport(final TelemetryManager telemetryManager, final boolean executeLocally)
		throws NoCredentialProvidedException {
		if (executeLocally || telemetryManager.getHostProperties().isLocalhost()) {
			return new LocalCommandTransport(
				() -> commandSettings(telemetryManager, true),
				telemetryManager.getRequestStats()
			);
		}
		final SshConfiguration sshConfiguration = sshConfiguration(telemetryManager);
		if (
			sshConfiguration == null || sshConfiguration.getUsername() == null || sshConfiguration.getUsername().isBlank()
		) {
			throw new NoCredentialProvidedException();
		}
		return new SshCommandTransport(sshService, telemetryManager);
	}

	/**
	 * @param telemetryManager The telemetry manager, which gives the configurations of the host
	 * @return the SSH configuration of the host, <code>null</code> when there is none
	 */
	static SshConfiguration sshConfiguration(final TelemetryManager telemetryManager) {
		return (SshConfiguration) telemetryManager.getHostConfiguration().getConfigurations().get(SshConfiguration.class);
	}

	/**
	 * Gives what the engine needs to prepare a command.
	 *
	 * @param telemetryManager The telemetry manager, which gives the host and its configurations
	 * @param local            Whether the command runs on the collector, instead of over SSH
	 * @return the settings
	 */
	static CommandSettings commandSettings(final TelemetryManager telemetryManager, final boolean local) {
		final SshConfiguration ssh = sshConfiguration(telemetryManager);
		final OsCommandConfiguration osCommand = (OsCommandConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(OsCommandConfiguration.class);
		// A command run over SSH takes the sudo settings of ssh when they enable sudo, otherwise those of osCommand,
		// which used to apply to every command
		final OsCommandConfiguration sudo = !local && ssh != null && ssh.isUseSudo() ? ssh : osCommand;
		final OsCommandConfiguration timeout = osCommand != null && osCommand.getTimeout() != null ? osCommand : ssh;
		return new CommandSettings(
			telemetryManager.getHostname(List.of(SshConfiguration.class, OsCommandConfiguration.class)),
			ssh == null ? null : ssh.getUsername(),
			ssh == null ? null : ssh.getPassword(),
			sudo == null ? null : sudoInformation(sudo, telemetryManager.getToolSudo()),
			timeout == null ? null : timeout.getTimeout(),
			local ? LocalOsHandler.isWindows() : telemetryManager.getHostConfiguration().isWindows()
		);
	}

	/**
	 * Tells which <code>${sudo::command}</code> are elevated.
	 *
	 * @param configuration The configuration that gives the sudo settings
	 * @param toolSudo      Whether the call of the connector tool being run elevates its commands, every one of them;
	 *                      <code>null</code> outside a tool
	 * @return the sudo information
	 */
	static SudoInformation sudoInformation(final OsCommandConfiguration configuration, final Boolean toolSudo) {
		if (toolSudo != null) {
			// A tool: the call decides, and a host that does not enable sudo never elevates
			return new SudoInformation(toolSudo && configuration.isUseSudo(), null, configuration.getSudoCommand());
		}
		// useSudo alone elevates every ${sudo::command}: the macro is the connector's declaration
		final Set<String> useSudoCommands = configuration.getUseSudoCommands();
		return new SudoInformation(
			configuration.isUseSudo(),
			useSudoCommands == null || useSudoCommands.isEmpty() ? null : useSudoCommands,
			configuration.getSudoCommand()
		);
	}

	@Override
	public SourceResult processSource(Source source, String connectorId, TelemetryManager telemetryManager) {
		throw new IllegalArgumentException(
			String.format(
				"Hostname %s - Cannot process source %s.",
				telemetryManager.getHostname(),
				source != null ? source.getClass().getSimpleName() : "<null>"
			)
		);
	}

	@Override
	public CriterionTestResult processCriterion(
		Criterion criterion,
		String connectorId,
		TelemetryManager telemetryManager,
		boolean logMode
	) {
		throw new IllegalArgumentException(
			String.format(
				"Hostname %s - Cannot process criterion %s.",
				telemetryManager.getHostname(),
				criterion != null ? criterion.getClass().getSimpleName() : "<null>"
			)
		);
	}

	@Override
	public boolean isSupportedConfigurationType(String configurationType) {
		return SUPPORTED_CONFIGURATION_TYPES.contains(configurationType.toLowerCase());
	}

	@Override
	public IConfiguration buildConfiguration(String configurationType, JsonNode jsonNode, UnaryOperator<char[]> decrypt)
		throws InvalidConfigurationException {
		if (configurationType.equalsIgnoreCase("ssh")) {
			try {
				final SshConfiguration sshConfiguration = newObjectMapper().treeToValue(jsonNode, SshConfiguration.class);

				if (decrypt != null) {
					final char[] password = sshConfiguration.getPassword();
					if (password != null) {
						// Decrypt the password
						sshConfiguration.setPassword(decrypt.apply(password));
					}
				}

				return sshConfiguration;
			} catch (Exception e) {
				final String errorMessage = String.format("Error while reading SSH Configuration. Error: %s", e.getMessage());
				log.error(errorMessage);
				log.debug("Error while reading SSH Configuration. Stack trace:", e);
				throw new InvalidConfigurationException(errorMessage, e);
			}
		} else if (configurationType.equalsIgnoreCase("oscommand")) {
			try {
				return newObjectMapper().treeToValue(jsonNode, OsCommandConfiguration.class);
			} catch (Exception e) {
				final String errorMessage = String.format(
					"Error while reading OsCommand Configuration. Error: %s",
					e.getMessage()
				);
				log.error(errorMessage);
				log.debug("Error while reading OsCommand Configuration. Stack trace:", e);
				throw new InvalidConfigurationException(errorMessage, e);
			}
		}
		final String errorMessage = String.format("Unhandled %s configuration in the SshExtension.", configurationType);
		log.error(errorMessage);
		log.debug(errorMessage);
		throw new InvalidConfigurationException(errorMessage);
	}

	/**
	 * Checks a host configured with an {@link OsCommandConfiguration} but no {@link SshConfiguration}.
	 * <p>
	 * Such a configuration only executes commands on the local machine
	 * (see {@link #openCommandTransport}), so the check is a local command test and is
	 * skipped for remote hosts. The result is reported as {@value #OS_COMMAND_IDENTIFIER}, not as SSH:
	 * see {@link #getIdentifier(TelemetryManager)}.
	 *
	 * @param telemetryManager The telemetry manager holding the host configuration and properties
	 * @return {@code true} or {@code false} when the local shell could be tested, empty otherwise
	 */
	private Optional<Boolean> checkLocalOsCommand(final TelemetryManager telemetryManager) {
		final OsCommandConfiguration osCommandConfiguration = (OsCommandConfiguration) telemetryManager
			.getHostConfiguration()
			.getConfigurations()
			.get(OsCommandConfiguration.class);

		// OS Command without SSH cannot reach a remote host, there is nothing to check there
		if (osCommandConfiguration == null || !telemetryManager.getHostProperties().isLocalhost()) {
			return Optional.empty();
		}

		final String hostname = telemetryManager.getHostname(List.of(OsCommandConfiguration.class));

		log.info("Hostname {} - Checking OS Command protocol status. Running a local 'echo test' command.", hostname);

		return Optional.of(
			UP.equals(localSshTest(hostname, resolveTimeout(osCommandConfiguration), telemetryManager.getRequestStats()))
		);
	}

	/**
	 * Returns the timeout configured for the OS commands, or {@link OsCommandConfiguration#DEFAULT_TIMEOUT}
	 * when it is not set to a positive value.
	 *
	 * @param osCommandConfiguration The OS Command configuration to read the timeout from
	 * @return The timeout in seconds
	 */
	private static long resolveTimeout(final OsCommandConfiguration osCommandConfiguration) {
		final Long timeout = osCommandConfiguration.getTimeout();
		return timeout != null && timeout > 0 ? timeout : OsCommandConfiguration.DEFAULT_TIMEOUT;
	}

	/**
	 * Performs a local Os Command test to determine whether the SSH protocol is UP.
	 *
	 * @param hostname  The hostname on which we perform health check
	 * @param timeout   The timeout, in seconds, granted to the test command
	 * @param requestStats The request statistics of the checked resource, where the test command is recorded
	 * @return The SSH health check result after performing the tests
	 */
	private Double localSshTest(String hostname, long timeout, final RequestStats requestStats) {
		try {
			if (new LocalCommandTransport(null, requestStats).run(SSH_TEST_COMMAND, timeout, SSH_TEST_COMMAND) == null) {
				log.debug(
					"Hostname {} - Checking SSH protocol status. Local OS command has not returned any results.",
					hostname
				);
				return DOWN;
			}
		} catch (Exception e) {
			// An interrupted check (job timeout, reload): keep the interrupt so that no other protocol is checked
			ThreadHelper.restoreInterrupt(e);
			log.debug(
				"Hostname {} - Checking SSH protocol status. SSH exception when performing a local OS command test: ",
				hostname,
				e
			);
			return DOWN;
		}

		return UP;
	}

	/**
	 * Performs a remote SSH test to determine whether the SSH server accepts the configured credentials.
	 *
	 * @param hostname           The hostname on which we perform health check
	 * @param sshConfiguration   The SSH configuration retrieved from the telemetryManager
	 * @param hostType           The type of the host
	 * @param timeout            The timeout, in seconds, granted to the test command
	 * @param requestStats       The request statistics of the checked resource, where the test command is recorded
	 * @return {@code true} when the test command ran, {@code false} when the server refused the credentials, empty on
	 *         any other error
	 */
	private Optional<Boolean> remoteSshTest(
		final String hostname,
		final SshConfiguration sshConfiguration,
		final DeviceKind hostType,
		final long timeout,
		final RequestStats requestStats
	) {
		try {
			if (
				SshService.recordSshCommand(
					requestStats,
					() -> sshService.runSshCommand(SSH_TEST_COMMAND, hostname, sshConfiguration, timeout, null, null, hostType)
				) == null
			) {
				log.debug(
					"Hostname {} - Checking SSH protocol status. Remote SSH command has not returned any results.",
					hostname
				);
				return Optional.empty();
			}
		} catch (Exception e) {
			// An interrupted check (job timeout, reload): keep the interrupt so that no other protocol is checked
			ThreadHelper.restoreInterrupt(e);
			log.debug(
				"Hostname {} - Checking SSH protocol status. SSH exception when performing a remote SSH command test: ",
				hostname,
				e
			);
			return isAuthenticationRefused(e) ? Optional.of(false) : Optional.empty();
		}
		return Optional.of(true);
	}

	/**
	 * @param exception The exception of an SSH request
	 * @return whether the exception, or one of its causes, is a refusal of the credentials
	 */
	private static boolean isAuthenticationRefused(final Throwable exception) {
		for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
			if (cause instanceof SshAuthenticationException) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Creates and configures a new instance of the Jackson ObjectMapper for handling YAML data.
	 *
	 * @return A configured ObjectMapper instance.
	 */
	public static JsonMapper newObjectMapper() {
		return JsonMapper.builder(new YAMLFactory())
			.enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
			.enable(SerializationFeature.INDENT_OUTPUT)
			.configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false)
			.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
			.configure(DeserializationFeature.FAIL_ON_INVALID_SUBTYPE, false)
			.build();
	}

	@Override
	public String getIdentifier() {
		return SSH_IDENTIFIER;
	}

	/**
	 * Mirrors {@link #checkProtocol(TelemetryManager)}: the transport its check really exercises. {@value #OS_COMMAND_IDENTIFIER}
	 * for the local shell test, run without an SSH configuration or when the detected connectors only run commands locally
	 * (the host itself is not contacted over SSH); {@value #SSH_IDENTIFIER} otherwise.
	 */
	@Override
	public String getIdentifier(final TelemetryManager telemetryManager) {
		final HostProperties hostProperties = telemetryManager.getHostProperties();
		final boolean localTestOnly = hostProperties.isOsCommandExecutesLocally() &&
			!hostProperties.isOsCommandExecutesRemotely();
		return telemetryManager.getHostConfiguration().getConfigurations().containsKey(SshConfiguration.class) &&
			!localTestOnly ? SSH_IDENTIFIER : OS_COMMAND_IDENTIFIER;
	}

	@Override
	public String executeQuery(final IConfiguration configuration, final JsonNode queryNode) throws Exception {
		final String commandLine = queryNode.get("commandLine").asText();
		final SshConfiguration sshConfiguration = (SshConfiguration) configuration;
		final String hostname = configuration.getHostname();
		return sshService.runSshCommand(
			commandLine,
			hostname,
			sshConfiguration,
			sshConfiguration.getTimeout(),
			null,
			commandLine,
			null
		);
	}

	@Override
	public List<ToolDefinition> getTools() {
		final List<ToolDefinition> tools = new ArrayList<>();
		tools.add(
			ToolDefinition.builder("runCommand", "Runs a shell command on a host through SSH and returns its output.")
				.requiredParameter("commandLine", "The command line to run, e.g. df -h")
				.destructive()
				.build()
		);
		tools.addAll(FileTools.definitions("through SSH (SFTP)", "/var/log/*.log"));
		return tools;
	}

	@Override
	public ToolResult executeTool(final String toolName, final IConfiguration configuration, final JsonNode arguments)
		throws Exception {
		if (FileTools.LIST_FILES.equals(toolName)) {
			return executeFileTool(toolName, (SshConfiguration) configuration, arguments);
		}
		// runCommand takes the arguments of the query
		return new ToolText(executeQuery(configuration, arguments));
	}

	/**
	 * Runs the file tool through SFTP, within the timeout of the configuration: an SFTP request has no timeout of its own,
	 * the call is interrupted when the timeout expires.
	 *
	 * @param toolName         {@link FileTools#LIST_FILES}
	 * @param sshConfiguration The configuration of the host
	 * @param arguments        The arguments of the tool
	 * @return the table of the files
	 * @throws Exception When the host cannot be reached, or the timeout expires
	 */
	private ToolResult executeFileTool(
		final String toolName,
		final SshConfiguration sshConfiguration,
		final JsonNode arguments
	) throws Exception {
		final String hostname = sshConfiguration.getHostname();
		final long timeout = sshConfiguration.getTimeout() == null
			? OsCommandConfiguration.DEFAULT_TIMEOUT
			: sshConfiguration.getTimeout();
		try {
			return ThreadHelper.execute(() -> {
				// A tool does not know the type of the host: its path tells it
				final DeviceKind hostType = FileTools.hostTypeOf(arguments);
				try (FileTransport transport = openSftp(hostname, sshConfiguration, hostType)) {
					return FileTools.execute(
						toolName,
						transport,
						arguments,
						() -> readHostTime(hostname, sshConfiguration, hostType, null).orElseGet(
							() -> System.currentTimeMillis() / 1000
						),
						hostname
					);
				}
			}, timeout);
		} catch (TimeoutException e) {
			throw new TimeoutException("No answer from %s through SFTP within %d seconds.".formatted(hostname, timeout));
		} catch (ExecutionException e) {
			throw e.getCause() instanceof Exception cause ? cause : e;
		}
	}

	/**
	 * Opens the files of a host through SFTP, for a tool.
	 *
	 * @param hostname         The hostname
	 * @param sshConfiguration The configuration of the host
	 * @param hostType         The type of the host, which gives the syntax of its paths
	 * @return the transport, to close
	 * @throws IOException When the host cannot be reached or refuses the credentials
	 */
	FileTransport openSftp(final String hostname, final SshConfiguration sshConfiguration, final DeviceKind hostType)
		throws IOException {
		return SftpFileTransport.open(
			SshRequestExecutor.createSshClientInstance(hostname),
			sshConfiguration,
			hostname,
			hostType,
			null
		);
	}

	@Override
	public boolean isToolConfiguration(final IConfiguration configuration) {
		// The command tool runs over SSH only: the local OS command configuration is not a remote host
		return configuration instanceof SshConfiguration;
	}
}
