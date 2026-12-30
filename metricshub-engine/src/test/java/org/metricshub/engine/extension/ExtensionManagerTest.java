package org.metricshub.engine.extension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.RawConnector;
import org.metricshub.engine.connector.model.RawConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.strategy.command.Command;
import org.metricshub.engine.strategy.command.CommandSettings;
import org.metricshub.engine.strategy.command.CommandTransport;
import org.metricshub.engine.strategy.source.file.FileEntry;
import org.metricshub.engine.strategy.source.file.FileQuery;
import org.metricshub.engine.strategy.source.file.FileTransport;
import org.metricshub.engine.strategy.source.file.ReadResult;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.mockito.InOrder;

class ExtensionManagerTest {

	private static final String CONNECTOR_ID_1 = "connector_1";
	private static final String CONNECTOR_ID_2 = "connector_2";

	@Test
	void test() {
		final IConnectorStoreProviderExtension connectorStoreProviderExt1 = new IConnectorStoreProviderExtension() {
			private RawConnectorStore rawConnectorStore;

			@Override
			public void load() {
				final RawConnector rawConnector = new RawConnector();

				final Map<String, RawConnector> store = Map.of(CONNECTOR_ID_1, rawConnector);

				rawConnectorStore = new RawConnectorStore();
				rawConnectorStore.setStore(store);
			}

			@Override
			public RawConnectorStore getRawConnectorStore() {
				return rawConnectorStore;
			}
		};
		final IConnectorStoreProviderExtension connectorStoreProviderExt2 = new IConnectorStoreProviderExtension() {
			private RawConnectorStore rawConnectorStore;

			@Override
			public void load() {
				final RawConnector rawConnector = new RawConnector();

				final Map<String, RawConnector> store = Map.of(CONNECTOR_ID_2, rawConnector);

				rawConnectorStore = new RawConnectorStore();
				rawConnectorStore.setStore(store);
			}

			@Override
			public RawConnectorStore getRawConnectorStore() {
				return rawConnectorStore;
			}
		};

		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withConnectorStoreProviderExtensions(List.of(connectorStoreProviderExt1, connectorStoreProviderExt2))
			.build();
		final RawConnectorStore rawConnectorStore = extensionManager.aggregateExtensionRawConnectorStores();
		final Map<String, RawConnector> rawStore = new HashMap<>(
			Map.of(CONNECTOR_ID_1, new RawConnector(), CONNECTOR_ID_2, new RawConnector())
		);

		final RawConnectorStore rawConnectorStoreExpected = new RawConnectorStore();
		rawConnectorStoreExpected.setStore(rawStore);
		assertInstanceOf(TreeMap.class, rawConnectorStore.getStore());
		assertEquals(rawConnectorStoreExpected.getStore(), rawConnectorStore.getStore());
	}

	@Test
	void testCloseRunsShutdownHooksBeforeClosingLoaders() throws Exception {
		final IProtocolExtension protocolExtension = mock(IProtocolExtension.class);
		final AutoCloseable classLoader = mock(AutoCloseable.class);

		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(protocolExtension))
			.withClassLoaders(List.of(classLoader))
			.build();

		extensionManager.close();

		// The extension's own resources (e.g. isolated JDBC driver loaders) must be released
		// before its class loader disappears.
		final InOrder order = inOrder(protocolExtension, classLoader);
		order.verify(protocolExtension).onShutdown();
		order.verify(classLoader).close();
	}

	@Test
	void testCloseSurvivesLinkageErrorFromShutdownHook() throws Exception {
		// A hook lazily touching an absent class throws NoClassDefFoundError (a LinkageError):
		// the remaining hooks and every class loader must still be closed.
		final IProtocolExtension failing = mock(IProtocolExtension.class);
		final IProtocolExtension healthy = mock(IProtocolExtension.class);
		final AutoCloseable classLoader = mock(AutoCloseable.class);
		doThrow(new NoClassDefFoundError("com/acme/Gone")).when(failing).onShutdown();

		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(healthy, failing))
			.withClassLoaders(List.of(classLoader))
			.build();

		extensionManager.close();

		verify(healthy).onShutdown();
		verify(classLoader).close();
	}

	@Test
	void testCloseClosesLoadersWhenHookThrowsServiceConfigurationError() throws Exception {
		// Cleanup-time service discovery can throw ServiceConfigurationError (an Error): the
		// remaining hooks and the loader closes must still run, without propagation.
		final IProtocolExtension failing = mock(IProtocolExtension.class);
		final IProtocolExtension healthy = mock(IProtocolExtension.class);
		final AutoCloseable classLoader = mock(AutoCloseable.class);
		doThrow(new ServiceConfigurationError("boom")).when(failing).onShutdown();

		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(healthy, failing))
			.withClassLoaders(List.of(classLoader))
			.build();

		extensionManager.close();

		verify(healthy).onShutdown();
		verify(classLoader).close();
	}

	@Test
	void testCloseContinuesHooksAfterArbitraryError() throws Exception {
		// A non-fatal Error outside the usual categories (e.g. FactoryConfigurationError during
		// JAXP cleanup) must not prevent the remaining hooks from releasing their own resources.
		final IProtocolExtension failing = mock(IProtocolExtension.class);
		final IProtocolExtension healthy = mock(IProtocolExtension.class);
		final AutoCloseable classLoader = mock(AutoCloseable.class);
		doThrow(new Error("boom")).when(failing).onShutdown();

		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(healthy, failing))
			.withClassLoaders(List.of(classLoader))
			.build();

		extensionManager.close();

		verify(healthy).onShutdown();
		verify(classLoader).close();
	}

	@Test
	void testCloseRethrowsVirtualMachineErrorAfterFullCleanup() throws Exception {
		// A fatal JVM error is rethrown, but only after every remaining hook has run and every
		// loader has been closed.
		final IProtocolExtension fatal = mock(IProtocolExtension.class);
		final IProtocolExtension healthy = mock(IProtocolExtension.class);
		final AutoCloseable classLoader = mock(AutoCloseable.class);
		doThrow(new OutOfMemoryError("boom")).when(fatal).onShutdown();

		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(healthy, fatal))
			.withClassLoaders(List.of(classLoader))
			.build();

		assertThrows(OutOfMemoryError.class, extensionManager::close);

		verify(healthy).onShutdown();
		verify(classLoader).close();
	}

	@Test
	void testCloseRunsShutdownHooksInReverseDiscoveryOrder() {
		// Providers are discovered dependency-first ([dependency, dependent]); shutdown must run in
		// reverse so a dependent can still use its dependency's state while cleaning up.
		final IProtocolExtension dependency = mock(IProtocolExtension.class);
		final IProtocolExtension dependent = mock(IProtocolExtension.class);

		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(dependency, dependent))
			.build();

		extensionManager.close();

		final InOrder order = inOrder(dependency, dependent);
		order.verify(dependent).onShutdown();
		order.verify(dependency).onShutdown();
	}

	@Test
	void testCommandsOfTheLocalHostReachedByWmiWithoutUsernameRunLocally() {
		final IConfiguration wmiConfiguration = mock(IConfiguration.class);
		final IProtocolExtension wmi = commandExtension("wmi");
		when(wmi.isValidConfiguration(wmiConfiguration)).thenReturn(true);
		final IProtocolExtension osCommand = commandExtension("oscommand");
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(wmi, osCommand))
			.build();
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname("host")
					.hostType(DeviceKind.WINDOWS)
					.configurations(Map.of(IConfiguration.class, wmiConfiguration))
					.build()
			)
			.hostProperties(HostProperties.builder().isLocalhost(true).build())
			.build();
		final CommandLineCriterion criterion = new CommandLineCriterion();
		final CommandLineSource source = new CommandLineSource();

		// No osCommand configured: the local commands run all the same
		assertSame(osCommand, extensionManager.findCriterionExtension(criterion, telemetryManager).orElseThrow());
		assertSame(osCommand, extensionManager.findSourceExtension(source, telemetryManager).orElseThrow());

		// With a username, WMI runs them as that user
		when(wmiConfiguration.getProperty("username")).thenReturn("user");
		assertSame(wmi, extensionManager.findSourceExtension(source, telemetryManager).orElseThrow());

		// A remote host
		when(wmiConfiguration.getProperty("username")).thenReturn(null);
		telemetryManager.getHostProperties().setLocalhost(false);
		assertSame(wmi, extensionManager.findCriterionExtension(criterion, telemetryManager).orElseThrow());
	}

	/**
	 * A mock extension of the given configuration type, for the <code>commandLine</code> criterion and source.
	 */
	private static IProtocolExtension commandExtension(final String type) {
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		when(extension.isSupportedConfigurationType(type)).thenReturn(true);
		when(extension.getSupportedCriteria()).thenReturn(Set.of(CommandLineCriterion.class));
		when(extension.getSupportedSources()).thenReturn(Set.of(CommandLineSource.class));
		return extension;
	}

	/**
	 * A mock extension for the <code>readFile</code> source, valid for any configuration.
	 */
	private static IProtocolExtension readFileExtension(final Class<?>... extraInterfaces) {
		final IProtocolExtension extension = extraInterfaces.length == 0
			? mock(IProtocolExtension.class)
			: mock(IProtocolExtension.class, withSettings().extraInterfaces(extraInterfaces));
		when(extension.getIdentifier()).thenReturn("files");
		when(extension.isValidConfiguration(any())).thenReturn(true);
		when(extension.getSupportedSources()).thenReturn(Set.of(ReadFileSource.class));
		return extension;
	}

	/**
	 * A mock extension of the given configuration type that processes command lines, valid for any configuration.
	 */
	private static IProtocolExtension commandLineExtension(final String type) {
		final IProtocolExtension extension = mock(IProtocolExtension.class);
		when(extension.isSupportedConfigurationType(type)).thenReturn(true);
		when(extension.isValidConfiguration(any())).thenReturn(true);
		when(extension.getSupportedCriteria()).thenReturn(Set.of(CommandLineCriterion.class));
		return extension;
	}

	@Test
	void testFindCriterionExtensionPrefersWmiOnADetectedWindowsHost() {
		final IProtocolExtension osCommand = commandLineExtension("oscommand");
		final IProtocolExtension wmi = commandLineExtension("wmi");
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withProtocolExtensions(List.of(osCommand, wmi))
			.build();
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname("host")
			.detectedHostTypes(Set.of(DeviceKind.WINDOWS))
			.configurations(Map.of(IConfiguration.class, mock(IConfiguration.class)))
			.build();
		final TelemetryManager telemetryManager = TelemetryManager.builder().hostConfiguration(hostConfiguration).build();
		final CommandLineCriterion criterion = new CommandLineCriterion();

		assertSame(wmi, extensionManager.findCriterionExtension(criterion, telemetryManager).orElseThrow());

		// Windows is only one of the types the host may be: the commands run over SSH
		hostConfiguration.setDetectedHostTypes(Set.of(DeviceKind.WINDOWS, DeviceKind.LINUX));
		assertSame(osCommand, extensionManager.findCriterionExtension(criterion, telemetryManager).orElseThrow());
	}

	@Test
	void testOpenFileTransportRunsTheTransportUnderTheClassLoaderOfItsExtension() throws IOException {
		final ClassLoader[] contextClassLoader = new ClassLoader[1];
		final FileTransport transport = new FileTransport() {
			@Override
			public DeviceKind hostType() {
				contextClassLoader[0] = Thread.currentThread().getContextClassLoader();
				return DeviceKind.LINUX;
			}

			@Override
			public List<FileEntry> list(final FileQuery query) {
				return List.of();
			}

			@Override
			public Optional<ReadResult> read(final String path, final long offset, final int length) {
				return Optional.empty();
			}
		};
		final IProtocolExtension extension = readFileExtension(IFileTransportExtension.class);
		when(((IFileTransportExtension) extension).openFileTransport(any())).thenReturn(transport);
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname("host")
					.configurations(Map.of(IConfiguration.class, mock(IConfiguration.class)))
					.build()
			)
			.build();
		final ReadFileSource source = new ReadFileSource();

		final FileTransport opened = ExtensionManager.builder()
			.withProtocolExtensions(List.of(extension))
			.build()
			.openFileTransport(source, telemetryManager)
			.orElseThrow();

		// Called later, from another context class loader: the call runs under the class loader of the transport
		final Thread thread = Thread.currentThread();
		final ClassLoader previous = thread.getContextClassLoader();
		try (URLClassLoader other = new URLClassLoader(new URL[0], null)) {
			thread.setContextClassLoader(other);
			assertEquals(DeviceKind.LINUX, opened.hostType());
			assertSame(other, thread.getContextClassLoader());
		} finally {
			thread.setContextClassLoader(previous);
		}
		assertSame(transport.getClass().getClassLoader(), contextClassLoader[0]);

		// An extension that does not give access to the files of the host
		assertTrue(
			ExtensionManager.builder()
				.withProtocolExtensions(List.of(readFileExtension()))
				.build()
				.openFileTransport(source, telemetryManager)
				.isEmpty()
		);
	}

	@Test
	void testOpenCommandTransportRunsTheTransportUnderTheClassLoaderOfItsExtension() throws Exception {
		final ClassLoader[] contextClassLoader = new ClassLoader[1];
		final TimeoutException timeout = new TimeoutException();
		final CommandTransport transport = new CommandTransport() {
			@Override
			public CommandSettings settings() {
				contextClassLoader[0] = Thread.currentThread().getContextClassLoader();
				return null;
			}

			@Override
			public String execute(final Command command) throws Exception {
				throw timeout;
			}
		};
		final IProtocolExtension extension = mock(
			IProtocolExtension.class,
			withSettings().extraInterfaces(ICommandTransportExtension.class)
		);
		when(extension.isValidConfiguration(any())).thenReturn(true);
		when(((ICommandTransportExtension) extension).openCommandTransport(any(), eq(true))).thenReturn(transport);
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname("host")
					.configurations(Map.of(IConfiguration.class, mock(IConfiguration.class)))
					.build()
			)
			.build();

		final CommandTransport opened = ExtensionManager.builder()
			.withProtocolExtensions(List.of(readFileExtension(), extension))
			.build()
			.openCommandTransport(telemetryManager, true)
			.orElseThrow();
		assertNull(opened.settings());
		assertSame(transport.getClass().getClassLoader(), contextClassLoader[0]);
		// The runner reads the exceptions: they are not wrapped
		assertSame(timeout, assertThrows(TimeoutException.class, () -> opened.execute(null)));

		assertTrue(
			ExtensionManager.builder()
				.withProtocolExtensions(List.of(readFileExtension()))
				.build()
				.openCommandTransport(telemetryManager, true)
				.isEmpty()
		);
	}
}
