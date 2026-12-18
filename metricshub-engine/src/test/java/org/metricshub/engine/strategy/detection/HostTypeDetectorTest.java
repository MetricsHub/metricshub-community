package org.metricshub.engine.strategy.detection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.metricshub.engine.strategy.detection.HostTypeDetector.DEVICE_TYPES;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.helpers.LocalOsHandler;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.extension.TestConfiguration;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.TelemetryManager;

class HostTypeDetectorTest {

	private static final Set<DeviceKind> LINUX_OR_DEVICE = Set.of(
		DeviceKind.LINUX,
		DeviceKind.STORAGE,
		DeviceKind.NETWORK,
		DeviceKind.OOB,
		DeviceKind.OTHER
	);

	@Test
	void testFindOperatingSystemInRealSystemDescriptions() {
		assertEquals(
			Optional.of(DeviceKind.WINDOWS),
			HostTypeDetector.findOperatingSystem(
				"Hardware: Intel64 Family 6 Model 85 Stepping 7 AT/AT COMPATIBLE - Software: Windows Version 6.3 (Build 17763 Multiprocessor Free)"
			)
		);
		assertEquals(
			Optional.of(DeviceKind.LINUX),
			HostTypeDetector.findOperatingSystem("Linux nas 4.4.302+ #72806 SMP Thu Sep 5 13:44:21 CST 2024 x86_64")
		);
		assertEquals(
			Optional.empty(),
			HostTypeDetector.findOperatingSystem(
				"Cisco IOS Software, C2960 Software (C2960-LANBASEK9-M), Version 15.0(2)SE11, RELEASE SOFTWARE (fc3)"
			)
		);
		assertEquals(
			Optional.of(DeviceKind.SOLARIS),
			HostTypeDetector.findOperatingSystem("SunOS sol11 5.11 11.4.0.15.0 i86pc")
		);
		assertEquals(Optional.of(DeviceKind.HPUX), HostTypeDetector.findOperatingSystem("HP-UX rx2800 B.11.31 U ia64"));
		assertEquals(Optional.of(DeviceKind.AIX), HostTypeDetector.findOperatingSystem("AIX toland 3 7 00F9C1964C00"));
		assertEquals(Optional.of(DeviceKind.WINDOWS), HostTypeDetector.findOperatingSystem("MINGW64_NT-10.0-20348"));
		assertEquals(Optional.empty(), HostTypeDetector.findOperatingSystem(null));
	}

	@Test
	void testFindOperatingSystemInCommandOutputsAndJavaNames() {
		assertEquals(
			Optional.of(DeviceKind.WINDOWS),
			HostTypeDetector.findOperatingSystem("\r\nMicrosoft Windows [Version 10.0.20348.2655]\r\n")
		);
		assertEquals(Optional.of(DeviceKind.WINDOWS), HostTypeDetector.findOperatingSystem("Windows Server 2022"));
		assertEquals(Optional.of(DeviceKind.LINUX), HostTypeDetector.findOperatingSystem("Linux\n"));
		assertEquals(Optional.of(DeviceKind.TRU64), HostTypeDetector.findOperatingSystem("OSF1"));
		assertEquals(Optional.of(DeviceKind.VMS), HostTypeDetector.findOperatingSystem("HP OpenVMS V8.4"));
		assertEquals(Optional.of(DeviceKind.IBMI), HostTypeDetector.findOperatingSystem("OS400"));
		assertEquals(Optional.empty(), HostTypeDetector.findOperatingSystem("Darwin"));
	}

	@Test
	void testFindOperatingSystemAfterLinesOfTheShellStartupScripts() {
		assertEquals(
			Optional.of(DeviceKind.LINUX),
			HostTypeDetector.findOperatingSystem("stty: standard input: Inappropriate ioctl for device\nLinux")
		);
		assertEquals(Optional.of(DeviceKind.HPUX), HostTypeDetector.findOperatingSystem("Welcome to rx2800\r\nHP-UX\r\n"));
	}

	@Test
	void testFindOperatingSystemMatchesAixCaseSensitively() {
		assertEquals(Optional.empty(), HostTypeDetector.findOperatingSystem("Core switch, Aix-en-Provence data center"));
	}

	@Test
	void testFromSystemDescription() {
		// The host did not answer
		assertNull(HostTypeDetector.fromSystemDescription(null));
		// Appliances run Linux too
		assertEquals(LINUX_OR_DEVICE, HostTypeDetector.fromSystemDescription("Linux"));
		assertEquals(Set.of(DeviceKind.HPUX), HostTypeDetector.fromSystemDescription("HP-UX rx2800 B.11.31 U ia64"));
		assertEquals(DEVICE_TYPES, HostTypeDetector.fromSystemDescription("Cisco IOS Software, C2960 Software"));
	}

	/**
	 * A protocol extension, valid for any configuration, that gives the given answer.
	 */
	private static IProtocolExtension extension(final Set<DeviceKind> answer) {
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		when(extension.isValidConfiguration(any())).thenReturn(true);
		when(extension.detectHostTypes(any())).thenReturn(answer);
		return extension;
	}

	private static Set<DeviceKind> detect(
		final boolean isLocalhost,
		final IConfiguration configuration,
		final IProtocolExtension... extensions
	) {
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname("host")
					.configurations(Map.of(TestConfiguration.class, configuration))
					.build()
			)
			.hostProperties(HostProperties.builder().isLocalhost(isLocalhost).build())
			.build();
		return HostTypeDetector.detect(
			telemetryManager,
			ExtensionManager.builder().withProtocolExtensions(List.of(extensions)).build()
		);
	}

	private static Set<DeviceKind> detectRemote(final IProtocolExtension... extensions) {
		return detect(false, new TestConfiguration(), extensions);
	}

	@Test
	void testDetectGivesTheOperatingSystemOfTheLocalSystem() {
		assumeTrue(LocalOsHandler.isWindows() || LocalOsHandler.getOS().equals(Optional.of(LocalOsHandler.LINUX)));
		final IProtocolExtension storage = extension(Set.of(DeviceKind.STORAGE));

		assertEquals(
			Set.of(LocalOsHandler.isWindows() ? DeviceKind.WINDOWS : DeviceKind.LINUX),
			detect(true, new TestConfiguration(), storage)
		);
		verify(storage, never()).detectHostTypes(any());
	}

	@Test
	void testDetectAsksTheProtocolsOfAnEmulatedLocalHost() {
		// A configuration that does not resolve the hostname stands in for another host (emulation)
		final IConfiguration emulation = mock(IConfiguration.class);
		when(emulation.resolvesHostname()).thenReturn(false);

		assertEquals(Set.of(DeviceKind.STORAGE), detect(true, emulation, extension(Set.of(DeviceKind.STORAGE))));
	}

	@Test
	void testDetectAsksEveryProtocol() {
		final IProtocolExtension aix = extension(Set.of(DeviceKind.AIX));

		// Contradicting answers: all the types they name
		assertEquals(
			union(DEVICE_TYPES, Set.of(DeviceKind.WINDOWS, DeviceKind.AIX)),
			detectRemote(extension(DEVICE_TYPES), extension(Set.of(DeviceKind.WINDOWS)), aix)
		);
		verify(aix).detectHostTypes(any());
	}

	@Test
	void testDetectWaitsForAFailedSshBesideAManagementCard() {
		// SSH did not answer, IPMI tells a BMC: nothing stored, detected again at the next discovery
		assertEquals(Set.of(), detectRemote(extension(null), extension(Set.of(DeviceKind.OOB))));
		assertEquals(Set.of(), detectRemote(extension(Set.of(DeviceKind.OOB)), extension(null)));
	}

	@Test
	void testDetectGivesBothSidesOfLinuxSshAndWmiInAnyOrder() {
		final Set<DeviceKind> expected = union(LINUX_OR_DEVICE, Set.of(DeviceKind.WINDOWS));
		assertEquals(expected, detectRemote(extension(LINUX_OR_DEVICE), extension(Set.of(DeviceKind.WINDOWS))));
		assertEquals(expected, detectRemote(extension(Set.of(DeviceKind.WINDOWS)), extension(LINUX_OR_DEVICE)));
	}

	@Test
	void testDetectKeepsStoragePossibleForAnApplianceCliWithSolarisSnmp() {
		// The CLI of a storage system over SSH, its SNMP agent on Solaris
		assertEquals(
			union(DEVICE_TYPES, Set.of(DeviceKind.SOLARIS)),
			detectRemote(extension(DEVICE_TYPES), extension(Set.of(DeviceKind.SOLARIS)))
		);
	}

	@Test
	void testDetectGivesTheSingleTypeEvenIfAProbeFailed() {
		assertEquals(Set.of(DeviceKind.WINDOWS), detectRemote(extension(Set.of(DeviceKind.WINDOWS)), extension(null)));
		assertEquals(Set.of(DeviceKind.WINDOWS), detectRemote(extension(null), extension(Set.of(DeviceKind.WINDOWS))));
	}

	@Test
	void testDetectGivesNothingWhenNoProtocolTellsAndNoneFailed() {
		// JDBC and HTTP without Redfish
		assertEquals(Set.of(), detectRemote(extension(Set.of()), extension(Set.of())));
	}

	@Test
	void testDetectGivesNothingForAManagementCardBesideASilentProtocol() {
		// JDBC + IPMI: the database server and its BMC; the type of the server is not known
		assertEquals(Set.of(), detectRemote(extension(Set.of()), extension(Set.of(DeviceKind.OOB))));
		assertEquals(Set.of(), HostTypeDetector.combine(List.of(Set.of(DeviceKind.OOB)), false, true));
		// A protocol that names the system still decides
		assertEquals(
			Set.of(DeviceKind.HPUX),
			HostTypeDetector.combine(List.of(Set.of(DeviceKind.HPUX), Set.of(DeviceKind.OOB)), false, true)
		);
	}

	@Test
	void testCombineManagementCard() {
		final Set<DeviceKind> oob = Set.of(DeviceKind.OOB);
		// OOB already in the Linux set
		assertEquals(LINUX_OR_DEVICE, HostTypeDetector.combine(List.of(LINUX_OR_DEVICE, oob), false, false));
		assertEquals(LINUX_OR_DEVICE, HostTypeDetector.combine(List.of(oob, LINUX_OR_DEVICE), false, false));
		// The management card of an HP-UX server
		assertEquals(
			Set.of(DeviceKind.HPUX),
			HostTypeDetector.combine(List.of(Set.of(DeviceKind.HPUX), oob), false, false)
		);
		assertEquals(oob, HostTypeDetector.combine(List.of(oob), false, false));
		assertEquals(oob, HostTypeDetector.combine(List.of(oob, oob), false, false));
		// A failed probe beside a management card alone: wait
		assertEquals(Set.of(), HostTypeDetector.combine(List.of(oob), true, false));
		// A multi-type answer beside a management card: OOB added
		assertEquals(
			Set.of(DeviceKind.STORAGE, DeviceKind.NETWORK, DeviceKind.OOB),
			HostTypeDetector.combine(List.of(Set.of(DeviceKind.STORAGE, DeviceKind.NETWORK), oob), false, false)
		);
	}

	@Test
	void testCombine() {
		assertEquals(Set.of(), HostTypeDetector.combine(List.of(), false, false));
		assertEquals(Set.of(), HostTypeDetector.combine(List.of(), true, false));
		// The intersection
		assertEquals(
			Set.of(DeviceKind.STORAGE, DeviceKind.NETWORK),
			HostTypeDetector.combine(List.of(LINUX_OR_DEVICE, Set.of(DeviceKind.STORAGE, DeviceKind.NETWORK)), false, false)
		);
		// Several types left and a failed probe: wait
		assertEquals(Set.of(), HostTypeDetector.combine(List.of(LINUX_OR_DEVICE), true, false));
		// One type left, even with a failed probe
		assertEquals(
			Set.of(DeviceKind.LINUX),
			HostTypeDetector.combine(List.of(LINUX_OR_DEVICE, Set.of(DeviceKind.LINUX)), true, false)
		);
		// The union of contradicting answers
		assertEquals(
			union(LINUX_OR_DEVICE, Set.of(DeviceKind.WINDOWS)),
			HostTypeDetector.combine(List.of(Set.of(DeviceKind.WINDOWS), LINUX_OR_DEVICE), false, false)
		);
		// Contradicting answers and a failed probe: wait
		assertEquals(Set.of(), HostTypeDetector.combine(List.of(Set.of(DeviceKind.WINDOWS), LINUX_OR_DEVICE), true, false));
	}

	private static Set<DeviceKind> union(final Set<DeviceKind> first, final Set<DeviceKind> second) {
		final Set<DeviceKind> union = EnumSet.copyOf(first);
		union.addAll(second);
		return union;
	}

	@Test
	void testDetectJoinsALoneOobAnswerToTheOthers() {
		// The BMC of a Linux server monitored over IPMI and SSH: OOB does not win
		assertEquals(LINUX_OR_DEVICE, detectRemote(extension(Set.of(DeviceKind.OOB)), extension(LINUX_OR_DEVICE)));
		assertEquals(Set.of(DeviceKind.OOB), detectRemote(extension(Set.of(DeviceKind.OOB))));
	}

	@Test
	void testDetectGivesTheUnionOfMultiTypeAnswers() {
		assertEquals(
			Set.of(DeviceKind.LINUX, DeviceKind.STORAGE, DeviceKind.NETWORK, DeviceKind.OTHER),
			detectRemote(
				extension(Set.of(DeviceKind.LINUX, DeviceKind.STORAGE)),
				extension(Set.of(DeviceKind.NETWORK, DeviceKind.OTHER))
			)
		);
	}

	@Test
	void testDetectSkipsAnExtensionThatFails() {
		final IProtocolExtension failing = mock(IProtocolExtension.class);
		when(failing.isValidConfiguration(any())).thenReturn(true);
		when(failing.detectHostTypes(any())).thenThrow(new IllegalStateException("No answer"));

		assertEquals(Set.of(DeviceKind.AIX), detectRemote(failing, extension(Set.of(DeviceKind.AIX))));
		// A RuntimeException is a failed probe
		assertEquals(Set.of(), detectRemote(failing, extension(LINUX_OR_DEVICE)));
	}

	@Test
	void testDetectGivesNothingWhenNoProtocolCanTell() {
		assertEquals(Set.of(), detectRemote(extension(Set.of()), extension(null)));
		assertEquals(Set.of(), detectRemote());
	}

	@Test
	void testDetectGivesNothingWhenInterrupted() {
		final IProtocolExtension notAsked = extension(Set.of(DeviceKind.WINDOWS));
		Thread.currentThread().interrupt();
		try {
			assertEquals(Set.of(), detectRemote(notAsked));
		} finally {
			Thread.interrupted();
		}
		verify(notAsked, never()).detectHostTypes(any());
	}
}
