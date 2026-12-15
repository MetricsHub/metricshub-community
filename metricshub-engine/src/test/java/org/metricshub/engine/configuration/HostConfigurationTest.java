package org.metricshub.engine.configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.WmiSource;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.extension.TestConfiguration;

class HostConfigurationTest {

	private static HostConfiguration hostConfiguration(final DeviceKind hostType, final Set<DeviceKind> detected) {
		return HostConfiguration.builder().hostname("host").hostType(hostType).detectedHostTypes(detected).build();
	}

	@Test
	void testGetHostTypesGivesTheDeclaredTypeOverTheDetectedTypes() {
		assertEquals(
			Set.of(DeviceKind.LINUX),
			hostConfiguration(DeviceKind.LINUX, Set.of(DeviceKind.WINDOWS)).getHostTypes()
		);
	}

	@Test
	void testGetHostTypesGivesTheDetectedTypesWhenNoTypeIsDeclared() {
		final Set<DeviceKind> detected = Set.of(DeviceKind.LINUX, DeviceKind.STORAGE);
		assertEquals(detected, hostConfiguration(null, detected).getHostTypes());
	}

	@Test
	void testGetHostTypesGivesEveryTypeWithoutDeclarationNorDetection() {
		assertEquals(DeviceKind.DEVICE_KINDS, hostConfiguration(null, null).getHostTypes());
		assertEquals(DeviceKind.DEVICE_KINDS, hostConfiguration(null, Set.of()).getHostTypes());
	}

	@Test
	void testGetEffectiveHostTypeIsKnownOnlyForASingleType() {
		assertEquals(DeviceKind.AIX, hostConfiguration(DeviceKind.AIX, null).getEffectiveHostType());
		assertEquals(DeviceKind.SOLARIS, hostConfiguration(null, Set.of(DeviceKind.SOLARIS)).getEffectiveHostType());
		// A management card beside the system does not change its type
		assertEquals(
			DeviceKind.LINUX,
			hostConfiguration(null, Set.of(DeviceKind.LINUX, DeviceKind.OOB)).getEffectiveHostType()
		);
		assertNull(hostConfiguration(null, Set.of(DeviceKind.LINUX, DeviceKind.STORAGE)).getEffectiveHostType());
		assertNull(
			hostConfiguration(null, Set.of(DeviceKind.LINUX, DeviceKind.NETWORK, DeviceKind.OOB)).getEffectiveHostType()
		);
		assertNull(hostConfiguration(null, null).getEffectiveHostType());
	}

	@Test
	void testIsWindowsOnlyWhenWindowsIsTheEffectiveType() {
		assertTrue(hostConfiguration(DeviceKind.WINDOWS, null).isWindows());
		assertTrue(hostConfiguration(null, Set.of(DeviceKind.WINDOWS)).isWindows());
		assertFalse(hostConfiguration(null, Set.of(DeviceKind.WINDOWS, DeviceKind.LINUX)).isWindows());
		assertFalse(hostConfiguration(null, null).isWindows());
		assertFalse(hostConfiguration(DeviceKind.LINUX, Set.of(DeviceKind.WINDOWS)).isWindows());
	}

	@Test
	void testCopyKeepsTheDetectedTypes() {
		final Set<DeviceKind> detected = Set.of(DeviceKind.LINUX, DeviceKind.NETWORK);
		assertEquals(detected, hostConfiguration(null, detected).copy().getDetectedHostTypes());
	}

	@Test
	void testEqualsIgnoresTheDetectedTypes() {
		final HostConfiguration detected = hostConfiguration(null, Set.of(DeviceKind.WINDOWS));
		final HostConfiguration notDetected = hostConfiguration(null, null);
		assertEquals(notDetected, detected);
		assertEquals(notDetected.hashCode(), detected.hashCode());
	}

	@Test
	void testDetermineAcceptedSourcesKeepsWmiForADetectedWindowsHost() {
		final IProtocolExtension wmiExtension = mock(IProtocolExtension.class);
		when(wmiExtension.getConfigurationToSourceMapping()).thenReturn(
			Map.of(TestConfiguration.class, Set.of(WmiSource.class))
		);
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(wmiExtension))
			.build();
		final Map<Class<? extends IConfiguration>, IConfiguration> configurations = Map.of(
			TestConfiguration.class,
			new TestConfiguration()
		);

		final HostConfiguration windows = hostConfiguration(null, Set.of(DeviceKind.WINDOWS));
		windows.setConfigurations(configurations);
		assertEquals(
			Set.of(WmiSource.class, CommandLineSource.class),
			windows.determineAcceptedSources(false, extensionManager)
		);

		// Windows is one of the types the host may be: WMI is tried, but commands do not go through it
		final HostConfiguration maybeWindows = hostConfiguration(null, Set.of(DeviceKind.WINDOWS, DeviceKind.LINUX));
		maybeWindows.setConfigurations(configurations);
		assertEquals(Set.of(WmiSource.class), maybeWindows.determineAcceptedSources(false, extensionManager));
		assertTrue(maybeWindows.mayBeWindows());
		assertFalse(maybeWindows.isWindows());

		// A host that cannot be Windows: no WMI
		final HostConfiguration linux = hostConfiguration(null, Set.of(DeviceKind.LINUX, DeviceKind.STORAGE));
		linux.setConfigurations(configurations);
		assertEquals(Set.of(), linux.determineAcceptedSources(false, extensionManager));
		assertFalse(linux.mayBeWindows());
	}

	@Test
	void testCopyKeepsTheClockOffsetPeriod() {
		assertEquals(0, HostConfiguration.builder().clockOffsetPeriod(0).build().copy().getClockOffsetPeriod());
	}
}
