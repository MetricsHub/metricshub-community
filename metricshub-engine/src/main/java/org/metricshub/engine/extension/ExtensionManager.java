package org.metricshub.engine.extension;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2026 MetricsHub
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

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Builder.Default;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import lombok.ToString;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.exception.NoCredentialProvidedException;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.RawConnectorStore;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.strategy.command.CommandTransport;
import org.metricshub.engine.strategy.command.OsCommandRecorder;
import org.metricshub.engine.strategy.source.file.FileTransport;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * Manages and aggregates various types of extensions used within MetricsHub.
 * This class acts as a central point for accessing and managing protocol
 * extensions, strategy provider extensions, connector store provider
 * extensions and source computation extensions.
 * <p>
 * The {@link ExtensionManager} is designed to be flexible and extensible,
 * supporting various types of extensions that can be added or removed as
 * needed. It uses the Builder pattern to simplify instantiation and setup.
 * </p>
 */
@Data
@Slf4j
@AllArgsConstructor
@NoArgsConstructor
@Builder(setterPrefix = "with")
public class ExtensionManager {

	@Default
	private List<IProtocolExtension> protocolExtensions = new ArrayList<>();

	@Default
	private List<IStrategyProviderExtension> strategyProviderExtensions = new ArrayList<>();

	@Default
	private List<IConnectorStoreProviderExtension> connectorStoreProviderExtensions = new ArrayList<>();

	@Default
	private List<ISourceComputationExtension> sourceComputationExtensions = new ArrayList<>();

	@Default
	private List<ICompositeSourceScriptExtension> compositeSourceScriptExtensions = new ArrayList<>();

	@Default
	private List<IConfigurationProvider> configurationProviderExtensions = new ArrayList<>();

	@Default
	private List<IMetricEnrichmentExtension> metricEnrichmentExtensions = new ArrayList<>();

	/**
	 * The class loaders backing the loaded extensions, held so they can be released via
	 * {@link #close()}. Excluded from {@code toString}/{@code equals} since they carry no business
	 * identity.
	 */
	@Default
	@ToString.Exclude
	@EqualsAndHashCode.Exclude
	private List<AutoCloseable> classLoaders = new ArrayList<>();

	/**
	 * Create a new empty instance of the Extension Manager.
	 * @return a new instance of {@link ExtensionManager}.
	 */
	public static ExtensionManager empty() {
		return ExtensionManager.builder().build();
	}

	/**
	 * Shuts down the loaded extensions then closes the class loaders backing them, releasing their
	 * jar file handles. The {@link IProtocolExtension#onShutdown()} hooks run first so extensions can
	 * dispose resources of their own (for example, isolated JDBC driver class loaders) before their
	 * loader disappears. Best-effort: a failure in one step is logged and does not prevent the
	 * others. Safe to call on an {@link #empty()} manager (no-op).
	 */
	public void close() {
		// Run the hooks in reverse discovery order: providers are discovered dependency-first, so
		// iterating backwards stops dependents before the extensions they require — a dependent's
		// cleanup may still need classes or state managed by its dependency.
		VirtualMachineError fatal = null;
		for (int i = protocolExtensions.size() - 1; i >= 0; i--) {
			try {
				protocolExtensions.get(i).onShutdown();
			} catch (VirtualMachineError e) {
				// Fatal JVM state (OutOfMemoryError, ...): remember the first one and rethrow it
				// after every remaining hook has run and every loader is closed.
				if (fatal == null) {
					fatal = e;
				}
				log.debug("Extension shutdown hook failed fatally: {}", e.getMessage());
			} catch (Exception | Error e) {
				// Shutdown is best-effort: whatever a hook throws (NoClassDefFoundError,
				// ServiceConfigurationError, FactoryConfigurationError, ...), the remaining hooks
				// must still release their own resources.
				log.debug("Extension shutdown hook failed: {}", e.getMessage());
			}
		}

		// The loaders are closed no matter what the hooks threw: extension jar handles must never
		// be left open.
		for (final AutoCloseable classLoader : classLoaders) {
			try {
				classLoader.close();
			} catch (Exception e) {
				log.debug("Failed to close an extension class loader: {}", e.getMessage());
			}
		}

		if (fatal != null) {
			throw fatal;
		}
	}

	/**
	 * Find the extension which satisfies the processing of the given criterion according to the user's configuration.
	 *
	 * @param criterion        Any {@link Criterion} implementation
	 * @param telemetryManager {@link TelemetryManager} instance where the configurations are located.
	 * @return an {@link Optional} of an {@link IProtocolExtension} instance.
	 */
	public Optional<IProtocolExtension> findCriterionExtension(
		final Criterion criterion,
		final TelemetryManager telemetryManager
	) {
		return findExtension(
			telemetryManager,
			extension -> extension.getSupportedCriteria().contains(criterion.getClass())
		);
	}

	/**
	 * Finds the extension that handles a request, among those that have a configuration on the host.
	 *
	 * @param telemetryManager The telemetry manager, which gives the host and its configurations
	 * @param supports         Whether an extension supports the request, whatever the configuration
	 * @return the extension, empty when there is none
	 */
	private Optional<IProtocolExtension> findExtension(
		final TelemetryManager telemetryManager,
		final Predicate<IProtocolExtension> supports
	) {
		return filterWithBusinessLogic(
			telemetryManager,
			findProtocolCheckExtensions(telemetryManager).stream().filter(supports).toList(),
			supports
		);
	}

	/**
	 * Filters a list of {@link IProtocolExtension} based on the business logic tied to the telemetry context
	 * and the type of host configuration. The method selects the appropriate protocol extension based on the
	 * type of host (Windows vs. others) and whether the operation is performed on localhost or not.
	 *
	 * The method first checks for extensions supporting "wmi", "winrm", and "oscommand" configuration types.
	 * If the host is of type WINDOWS and it is not localhost, it prioritizes "wmi" and "winrm" extensions.
	 * Otherwise, it returns the "oscommand" extension if present. If none of these conditions are met,
	 * the method returns the first available extension from the list, unless that is "wmi" or "winrm" without a username
	 * on localhost: the "oscommand" extension then runs the commands locally, without any configuration of its own.
	 *
	 * @param telemetryManager    The {@link TelemetryManager} instance used to access host configuration and properties.
	 * @param candidateExtensions A list of {@link IProtocolExtension} to be filtered based on the supported configuration.
	 * @param supports            Whether an extension supports the criterion or source, whatever the configuration.
	 * @return An {@link Optional} containing the selected {@link IProtocolExtension}, or empty if no suitable extension is found.
	 */
	private Optional<IProtocolExtension> filterWithBusinessLogic(
		final TelemetryManager telemetryManager,
		final List<IProtocolExtension> candidateExtensions,
		final Predicate<IProtocolExtension> supports
	) {
		final Optional<IProtocolExtension> maybeWmiExtension = findExtensionByType(candidateExtensions, "wmi");
		final Optional<IProtocolExtension> maybeWinrmExtension = findExtensionByType(candidateExtensions, "winrm");
		final Optional<IProtocolExtension> maybeOsCommandExtension = findExtensionByType(candidateExtensions, "oscommand");

		if ((maybeWmiExtension.isPresent() || maybeWinrmExtension.isPresent()) && maybeOsCommandExtension.isPresent()) {
			if (telemetryManager.getHostConfiguration().isWindows() && !telemetryManager.getHostProperties().isLocalhost()) {
				return Stream.of(maybeWmiExtension, maybeWinrmExtension)
					.filter(Optional::isPresent)
					.map(Optional::get)
					.findFirst();
			} else {
				return maybeOsCommandExtension;
			}
		}

		// The agent's own host reached by WMI or WinRM without a username, which cannot run its commands: they run
		// locally, as the "oscommand" extension runs them on localhost
		final Optional<IProtocolExtension> maybeFirstExtension = candidateExtensions.stream().findFirst();
		if (
			telemetryManager.getHostProperties().isLocalhost() &&
				maybeFirstExtension.filter(extension -> isWindowsWithoutUsername(extension, telemetryManager)).isPresent()
		) {
			return findExtensionByType(protocolExtensions, "oscommand").filter(supports).or(() -> maybeFirstExtension);
		}

		return maybeFirstExtension;
	}

	/**
	 * Whether the extension is "wmi" or "winrm" and none of the host's configurations it handles has a username.
	 *
	 * @param extension        The extension
	 * @param telemetryManager The telemetry manager holding the host configurations
	 * @return {@code true} for a Windows extension without a username
	 */
	private static boolean isWindowsWithoutUsername(
		final IProtocolExtension extension,
		final TelemetryManager telemetryManager
	) {
		return (extension.isSupportedConfigurationType("wmi") || extension.isSupportedConfigurationType("winrm")) &&
			telemetryManager.getHostConfiguration()
				.getConfigurations()
				.values()
				.stream()
				.filter(extension::isValidConfiguration)
				.map(configuration -> configuration.getProperty("username"))
				.allMatch(username -> username == null || username.isBlank());
	}

	/**
	 * Finds the first protocol extension that supports the specified type.
	 *
	 * @param extensions List of extensions to search.
	 * @param type       The configuration type to match.
	 * @return An {@code Optional} describing the first matching extension, or an empty {@code Optional} if none match.
	 */
	private Optional<IProtocolExtension> findExtensionByType(
		final List<IProtocolExtension> extensions,
		final String type
	) {
		return extensions.stream().filter(extension -> extension.isSupportedConfigurationType(type)).findFirst();
	}

	/**
	 * Finds the first protocol extension that supports the specified type.
	 *
	 * @param type       The configuration type to match.
	 * @return An {@code Optional} describing the first matching extension, or an empty {@code Optional} if none match.
	 */
	public Optional<IProtocolExtension> findExtensionByType(final String type) {
		return findExtensionByType(protocolExtensions, type);
	}

	/**
	 * Find a metric enrichment extension by its unique identifier.
	 *
	 * @param extensionId unique extension identifier
	 * @return matching metric enrichment extension if present
	 */
	public Optional<IMetricEnrichmentExtension> findMetricEnrichmentExtensionById(final String extensionId) {
		if (extensionId == null || extensionId.isBlank()) {
			return Optional.empty();
		}
		return metricEnrichmentExtensions.stream()
			.filter(extension -> extensionId.equalsIgnoreCase(extension.getId()))
			.findFirst();
	}

	/**
	 * Resolve metric enrichment extensions by their identifiers.
	 *
	 * @param enrichmentIds enrichment identifiers to resolve
	 * @return ordered list of resolved metric enrichment extensions
	 */
	public List<IMetricEnrichmentExtension> resolveMetricEnrichmentExtensions(final List<String> enrichmentIds) {
		if (enrichmentIds == null || enrichmentIds.isEmpty()) {
			return List.of();
		}

		final List<IMetricEnrichmentExtension> resolved = new ArrayList<>();
		final Set<String> seen = new HashSet<>();
		for (String enrichmentId : enrichmentIds) {
			if (enrichmentId == null || enrichmentId.isBlank()) {
				continue;
			}
			final String normalizedId = enrichmentId.trim().toLowerCase();
			if (!seen.add(normalizedId)) {
				continue;
			}
			findMetricEnrichmentExtensionById(enrichmentId).ifPresent(resolved::add);
		}

		return resolved;
	}

	/**
	 * Find the extension which satisfies the processing of the given source according to the user's configuration.
	 *
	 * @param source           Any {@link Source} implementation
	 * @param telemetryManager {@link TelemetryManager} instance where the configurations are located.
	 * @return an {@link Optional} of an {@link IProtocolExtension} instance.
	 */
	public Optional<IProtocolExtension> findSourceExtension(
		final Source source,
		final TelemetryManager telemetryManager
	) {
		return findExtension(telemetryManager, extension -> extension.getSupportedSources().contains(source.getClass()));
	}

	/**
	 * Opens the file transport of the extension that gives access to the files of the host, for a
	 * <code>listFiles</code> or <code>readFile</code> source: the extension found as for any source, when it is an
	 * {@link IFileTransportExtension}. The transport outlives this call, so the SPI proxy of the extension does not
	 * cover its methods: it is wrapped too, so that the code of the extension always runs under its own context class
	 * loader.
	 *
	 * @param source           The source, which selects the extension
	 * @param telemetryManager The telemetry manager, which gives the host and its configurations
	 * @return the transport, which the caller closes, or empty when no extension gives access to the files of the host
	 * @throws IOException When the host cannot be reached or refuses the credentials
	 */
	public Optional<FileTransport> openFileTransport(final Source source, final TelemetryManager telemetryManager)
		throws IOException {
		final Optional<IFileTransportExtension> extension = findSourceExtension(source, telemetryManager).filter(
			IFileTransportExtension.class::isInstance
		).map(IFileTransportExtension.class::cast);
		if (extension.isEmpty()) {
			return Optional.empty();
		}
		final FileTransport transport = extension.get().openFileTransport(telemetryManager);
		return Optional.of(
			TcclClassLoaderDecorator.wrap(FileTransport.class, transport, transport.getClass().getClassLoader())
		);
	}

	/**
	 * Opens the command transport of the extension that runs commands on the host, for the <code>commandLine</code>
	 * sources and criteria: the first {@link ICommandTransportExtension}, by the same rules as for any source. It is
	 * wrapped like the one of {@link #openFileTransport}.
	 *
	 * @param telemetryManager The telemetry manager, which gives the host and its configurations
	 * @param executeLocally   Whether the commands run on the collector, whatever the host
	 * @return the transport, which the caller closes, or empty when no extension runs commands on the host
	 * @throws NoCredentialProvidedException When the commands run remotely and no username is configured
	 * @throws ClientException               When the extension cannot run commands on this host, or on the collector
	 */
	public Optional<CommandTransport> openCommandTransport(
		final TelemetryManager telemetryManager,
		final boolean executeLocally
	) throws NoCredentialProvidedException, ClientException {
		final Optional<IProtocolExtension> extension = findExtension(
			telemetryManager,
			ICommandTransportExtension.class::isInstance
		);
		if (extension.isEmpty()) {
			return Optional.empty();
		}
		final CommandTransport transport = ((ICommandTransportExtension) extension.get()).openCommandTransport(
			telemetryManager,
			executeLocally
		);
		return Optional.of(
			TcclClassLoaderDecorator.wrap(CommandTransport.class, transport, transport.getClass().getClassLoader())
		);
	}

	/**
	 * Find the extensions that satisfy the protocol check according to the user's configuration.
	 *
	 * @param telemetryManager {@link TelemetryManager} instance where the configurations are located.
	 * @return a {@link List} of {@link IProtocolExtension} instances.
	 */
	public List<IProtocolExtension> findProtocolCheckExtensions(@NonNull TelemetryManager telemetryManager) {
		return protocolExtensions.stream()
			.filter(
				extension -> telemetryManager.getHostConfiguration()
					.getConfigurations()
					.values()
					.stream()
					.anyMatch(extension::isValidConfiguration)
			)
			.collect(Collectors.toList());
	}

	/**
	 * Find a mapping between configuration classes and their corresponding sets
	 * of source classes.
	 * @return A map where the keys are classes extending {@link IConfiguration}
	 *         representing different types of protocol configurations, and the
	 *         values are sets of classes extending {@link Source}, indicating the
	 *         sources that are compatible and can be utilized with each
	 *         configuration type for data exchange operations.
	 */
	public Map<Class<? extends IConfiguration>, Set<Class<? extends Source>>> findConfigurationToSourceMapping() {
		return protocolExtensions.stream()
			.map(IProtocolExtension::getConfigurationToSourceMapping)
			.flatMap(map -> map.entrySet().stream())
			.collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (oldValue, _) -> oldValue));
	}

	/**
	 * Constructs a configuration object from a given JSON node based on the specified configuration type.
	 * This method iterates over a collection of protocol extensions to find the first extension that supports
	 * the specified configuration type. It then uses this extension to build a configuration object from the
	 * provided JSON node. If no suitable extension is found, an <code>null</code> value is returned.
	 *
	 * @param configurationType     A {@link String} representing the type of configuration to be created.
	 *                              This is used to identify the appropriate protocol extension that can
	 *                              handle the specified configuration type.
	 * @param configurationJsonNode A {@link JsonNode} containing the configuration data in JSON format.
	 *                              This data is used by the selected protocol extension to build the configuration object.
	 * @param decrypt               A {@link UnaryOperator} function that takes a {@code char[]} array and
	 *                              returns a {@code char[]} array. This function is intended to decrypt the configuration
	 *                              data if necessary before building the configuration object.
	 * @return An {@link Optional} of {@link IConfiguration} representing the constructed configuration object.
	 *         Returns an empty {@link Optional} if no suitable protocol extension is found or if the configuration
	 *         object cannot be created for any reason.
	 * @throws InvalidConfigurationException If the given configuration JSON node is invalid.
	 */
	public Optional<IConfiguration> buildConfigurationFromJsonNode(
		final String configurationType,
		final JsonNode configurationJsonNode,
		final UnaryOperator<char[]> decrypt
	) throws InvalidConfigurationException {
		for (IProtocolExtension extension : protocolExtensions) {
			if (extension.isSupportedConfigurationType(configurationType)) {
				return Optional.ofNullable(extension.buildConfiguration(configurationType, configurationJsonNode, decrypt));
			}
		}

		return Optional.empty();
	}

	/**
	 * Aggregates connector stores from various provider extensions into a single {@link RawConnectorStore}.
	 * This method initializes a new {@link RawConnectorStore} and iteratively loads data from each registered
	 * connector store provider extension. All connectors from each extension are added to the newly created store.
	 *
	 * This centralized store can be used to manage or interpret connectors across different extensions efficiently,
	 * providing a unified view of all connectors available in MetricsHub.
	 *
	 * @return A {@link RawConnectorStore} containing all connectors from various extensions combined into one store.
	 */
	public RawConnectorStore aggregateExtensionRawConnectorStores() {
		final RawConnectorStore rawConnectorStore = new RawConnectorStore();
		connectorStoreProviderExtensions.forEach((IConnectorStoreProviderExtension connectorStoreProviderExtension) -> {
			connectorStoreProviderExtension.load();
			RawConnectorStore extensionStore = connectorStoreProviderExtension.getRawConnectorStore();
			rawConnectorStore.addMany(extensionStore.getStore());
			// Set all the extensions subtypes to use them for the deserialization
			rawConnectorStore.getSubtypes().addAll(extensionStore.getSubtypes());
		});
		return rawConnectorStore;
	}

	/**
	 * Find the extension which satisfies the processing of the given source according to its type.
	 *
	 * @param source Any {@link Source} implementation
	 * @return an {@link Optional} of an {@link ISourceComputationExtension} instance.
	 */
	public Optional<ISourceComputationExtension> findSourceComputationExtension(final Source source) {
		return sourceComputationExtensions.stream().filter(extension -> extension.isValidSource(source)).findFirst();
	}

	/**
	 * Find the extension which satisfies the processing of the given source according to its type.
	 *
	 * @param source Any {@link Source} implementation
	 * @return an {@link Optional} of an {@link ICompositeSourceScriptExtension} instance.
	 */
	public Optional<ICompositeSourceScriptExtension> findCompositeSourceScriptExtension(final Source source) {
		return compositeSourceScriptExtensions.stream().filter(extension -> extension.isValidSource(source)).findFirst();
	}

	/**
	 * Finds the file extensions supported by all configuration providers.
	 *
	 * @return A set of supported file extensions.
	 */
	public Set<String> findConfigurationFileExtensions() {
		return configurationProviderExtensions.stream()
			.flatMap((IConfigurationProvider provider) -> provider.getFileExtensions().stream())
			.collect(Collectors.toSet());
	}

	/**
	 * Notify protocol extensions that the recording session has ended.
	 *
	 * @param telemetryManager The telemetry manager associated to the completed session.
	 */
	public void onRecordingSessionEnd(final TelemetryManager telemetryManager) {
		if (telemetryManager == null) {
			return;
		}
		// The engine records the commands itself
		final String recordOutputDirectory = telemetryManager.getRecordOutputDirectory();
		if (recordOutputDirectory != null && !recordOutputDirectory.isBlank()) {
			OsCommandRecorder.flushAndRemoveInstance(recordOutputDirectory);
		}
		protocolExtensions.forEach(extension -> {
			try {
				extension.onRecordingSessionEnd(telemetryManager);
			} catch (Exception _) {
				// NOSONAR keep flush resilient
				// Recording flush should not fail the engine lifecycle.
			}
		});
	}
}
