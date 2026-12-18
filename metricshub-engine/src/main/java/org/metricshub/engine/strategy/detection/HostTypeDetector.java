package org.metricshub.engine.strategy.detection;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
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

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.helpers.LocalOsHandler;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * Detects the types a host may be when its type is not declared: the operating system of the local system, otherwise
 * what the protocol extensions of the configured protocols tell (see
 * {@link IProtocolExtension#detectHostTypes(TelemetryManager)}).
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class HostTypeDetector {

	/**
	 * The types of a host that is not identified as an operating system.
	 */
	public static final Set<DeviceKind> DEVICE_TYPES = Set.of(
		DeviceKind.STORAGE,
		DeviceKind.NETWORK,
		DeviceKind.OOB,
		DeviceKind.OTHER
	);

	/**
	 * Linux runs servers, but also many appliances: storage systems, network devices, management cards, tape
	 * libraries. A remote system that says it runs Linux may be any of them.
	 */
	private static final Set<DeviceKind> LINUX_OR_DEVICE_TYPES = Set.of(
		DeviceKind.LINUX,
		DeviceKind.STORAGE,
		DeviceKind.NETWORK,
		DeviceKind.OOB,
		DeviceKind.OTHER
	);

	/**
	 * The flags of the patterns that name an operating system
	 */
	private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.MULTILINE;

	/**
	 * The patterns that find an operating system in a system description (<code>uname -s</code>, SNMP
	 * <code>sysDescr</code>, the Windows <code>ver</code> command, the <code>os.name</code> of Java), tested in this
	 * order. An anchored pattern matches at the start of any line: the startup scripts of a shell may write lines before
	 * the output of a command.
	 */
	private static final List<Map.Entry<Pattern, DeviceKind>> OPERATING_SYSTEMS = List.of(
		Map.entry(
			Pattern.compile("^(Microsoft\\s+)?Windows|Software: Windows|^(MINGW|MSYS|CYGWIN)", FLAGS),
			DeviceKind.WINDOWS
		),
		Map.entry(Pattern.compile("^Linux\\b", FLAGS), DeviceKind.LINUX),
		Map.entry(Pattern.compile("^SunOS\\b|\\bSolaris\\b", FLAGS), DeviceKind.SOLARIS),
		Map.entry(Pattern.compile("^HP-UX\\b", FLAGS), DeviceKind.HPUX),
		Map.entry(Pattern.compile("\\bAIX\\b", Pattern.MULTILINE), DeviceKind.AIX),
		Map.entry(Pattern.compile("^OSF1\\b|\\bTru64\\b|\\bDigital UNIX\\b", FLAGS), DeviceKind.TRU64),
		Map.entry(Pattern.compile("\\bOpenVMS\\b", FLAGS), DeviceKind.VMS),
		Map.entry(Pattern.compile("^OS400\\b|\\bOS/400\\b|^IBM i\\b", FLAGS), DeviceKind.IBMI)
	);

	/**
	 * Finds the operating system a system description names.
	 *
	 * @param text A system description: the output of <code>uname -s</code>, an SNMP <code>sysDescr</code>...
	 * @return The operating system, empty when the text names none
	 */
	public static Optional<DeviceKind> findOperatingSystem(final String text) {
		if (text == null) {
			return Optional.empty();
		}
		final String trimmed = text.trim();
		return OPERATING_SYSTEMS.stream()
			.filter(entry -> entry.getKey().matcher(trimmed).find())
			.map(Map.Entry::getValue)
			.findFirst();
	}

	/**
	 * Gives the types a remote host may be from its system description. A system that names no operating system is a
	 * device. Linux may also be a device.
	 *
	 * @param text A system description, <code>null</code> when the host did not answer
	 * @return The types the host may be, <code>null</code> when the host did not answer
	 */
	public static Set<DeviceKind> fromSystemDescription(final String text) {
		if (text == null) {
			return null;
		}
		return findOperatingSystem(text).map(os -> os == DeviceKind.LINUX ? LINUX_OR_DEVICE_TYPES : Set.of(os))
			.orElse(DEVICE_TYPES);
	}

	/**
	 * Detects the types the host of the given telemetry manager may be. On the local system, its operating system.
	 * Otherwise the types every protocol agrees on (see {@link #combine}).
	 *
	 * @param telemetryManager The telemetry manager of the host, its <code>isLocalhost</code> property set.
	 * @param extensionManager The extension manager.
	 * @return The types the host may be, empty when the protocols cannot tell yet
	 */
	public static Set<DeviceKind> detect(
		@NonNull final TelemetryManager telemetryManager,
		@NonNull final ExtensionManager extensionManager
	) {
		final String hostname = telemetryManager.getHostname();

		if (isLocalSystem(telemetryManager)) {
			final Optional<DeviceKind> localOs = LocalOsHandler.getSystemOsName()
				.flatMap(HostTypeDetector::findOperatingSystem);
			if (localOs.isPresent()) {
				log.debug("Hostname {} - The local system is {}.", hostname, localOs.get());
				return Set.of(localOs.get());
			}
		}

		final List<Set<DeviceKind>> answers = new ArrayList<>();
		boolean failed = false;
		boolean silent = false;
		for (final IProtocolExtension extension : extensionManager.findProtocolCheckExtensions(telemetryManager)) {
			if (Thread.currentThread().isInterrupted()) {
				return Set.of();
			}

			Set<DeviceKind> answer;
			try {
				answer = extension.detectHostTypes(telemetryManager);
			} catch (RuntimeException e) {
				log.debug("Hostname {} - {} could not tell the host type.", hostname, extension.getIdentifier(), e);
				answer = null;
			}

			if (answer == null) {
				log.debug("Hostname {} - {} did not answer the probe of the host type.", hostname, extension.getIdentifier());
				failed = true;
			} else if (answer.isEmpty()) {
				silent = true;
			} else {
				log.debug("Hostname {} - {} tells the host may be: {}.", hostname, extension.getIdentifier(), answer);
				answers.add(answer);
			}
		}

		return combine(answers, failed, silent);
	}

	/**
	 * Combines the answers of the protocols. The host is of a type every answer allows. A management card (an answer
	 * that is only OOB, from IPMI or Redfish) is often reached beside the system it manages, such as the BMC of a Linux
	 * server monitored over SSH and IPMI: it only adds OOB to the types, when the other answers do not name one
	 * system. Answers that contradict each other, such as WMI and a Linux SSH server, give all the types they name: the
	 * connectors that match tell which.
	 *
	 * @param answers The answers of the protocols that could tell, none empty.
	 * @param failed  Whether a protocol that could tell did not answer: unless the others name one type, the
	 *                detection waits for its answer, at the next discovery.
	 * @param silent  Whether a protocol cannot tell (JDBC, JMX, WBEM, a web server that is not Redfish): a management
	 *                card beside it says nothing of the system it reaches.
	 * @return The types the host may be, empty when the protocols cannot tell yet
	 */
	static Set<DeviceKind> combine(final List<Set<DeviceKind>> answers, final boolean failed, final boolean silent) {
		final Set<DeviceKind> managementCard = Set.of(DeviceKind.OOB);
		final List<Set<DeviceKind>> systems = answers.stream().filter(answer -> !managementCard.equals(answer)).toList();
		final boolean hasManagementCard = systems.size() < answers.size();

		final Set<DeviceKind> common = EnumSet.allOf(DeviceKind.class);
		systems.forEach(common::retainAll);
		if (!systems.isEmpty() && common.size() == 1) {
			return Set.copyOf(common);
		}

		if (failed || (systems.isEmpty() && silent)) {
			return Set.of();
		}

		final Set<DeviceKind> hostTypes = EnumSet.noneOf(DeviceKind.class);
		if (common.isEmpty()) {
			systems.forEach(hostTypes::addAll);
		} else if (!systems.isEmpty()) {
			hostTypes.addAll(common);
		}
		if (hasManagementCard) {
			hostTypes.add(DeviceKind.OOB);
		}
		return Set.copyOf(hostTypes);
	}

	/**
	 * Tells whether the host is the local system itself, and not an emulation that stands in for a host.
	 *
	 * @param telemetryManager The telemetry manager of the host.
	 * @return <code>true</code> when the host is the local system
	 */
	private static boolean isLocalSystem(final TelemetryManager telemetryManager) {
		final HostConfiguration hostConfiguration = telemetryManager.getHostConfiguration();
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations = hostConfiguration.getConfigurations();
		return (telemetryManager.getHostProperties().isLocalhost() &&
			(configurations == null || configurations.values().stream().allMatch(IConfiguration::resolvesHostname)));
	}
}
