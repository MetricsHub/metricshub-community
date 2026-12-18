package org.metricshub.engine.extension;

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

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolResult;

/**
 * Defines the contract for protocol extensions within the system. Protocol extensions are responsible for
 * executing network queries for data exchange such as HTTP, SNMP, WBEM, WMI, SSH, etc
 * standards. Implementations of this interface must provide mechanisms to validate configurations, determine
 * support for specific sources and criteria, perform protocol checks, and execute operations related to sources
 * and criteria.
 */
public interface IProtocolExtension {
	/**
	 * Checks if the given configuration is valid for this extension. This method
	 * is intended to validate the configuration credentials to ensure they meet
	 * the expectations of the specific protocol extension.
	 *
	 * @param configuration Represents the generic configuration that's used and
	 *                      implemented by various protocol configurations.
	 * @return {@code true} if the configuration is valid, otherwise {@code false}.
	 */
	boolean isValidConfiguration(IConfiguration configuration);

	/**
	 * Retrieves the set of source classes that this extension supports. These sources
	 * define the protocol query this extension uses to fetch data.
	 *
	 * @return A set of classes extending {@link Source}, representing the supported sources.
	 */
	Set<Class<? extends Source>> getSupportedSources();

	/**
	 * Provides a mapping between configuration classes and their corresponding sets
	 * of source classes.<br>
	 * This method must provide a strict mapping between the configuration
	 * and the evident source to process.
	 *
	 * @return A map where the keys are classes extending {@link IConfiguration}
	 *         representing different types of protocol configurations, and the
	 *         values are sets of classes extending {@link Source}, indicating the
	 *         sources that are compatible and can be utilized with each
	 *         configuration type for data exchange operations.
	 */
	Map<Class<? extends IConfiguration>, Set<Class<? extends Source>>> getConfigurationToSourceMapping();

	/**
	 * Retrieves the set of criterion classes that this extension supports. Criteria
	 * represent specific conditions or checks that the engine execute to match connectors.
	 *
	 * @return A set of classes extending {@link Criterion}, representing the supported criteria.
	 */
	Set<Class<? extends Criterion>> getSupportedCriteria();

	/**
	 * Checks the protocol for the hostname defined by the telemetry manager.
	 * <p>
	 * When {@link #checkConnectivity(TelemetryManager)} returns a value, this method is the authentication check,
	 * called only once the service answered: {@code Optional.of(true)} when the credentials are accepted (an error
	 * that proves it, such as an unknown namespace, included), {@code Optional.of(false)} only when the credentials
	 * are certainly refused, {@code Optional.empty()} on a timeout or any other error.
	 * <p>
	 * When {@link #checkConnectivity(TelemetryManager)} returns {@code Optional.empty()}, this method keeps its
	 * legacy meaning and reports the connectivity: {@code Optional.of(false)} when the service is not usable, so
	 * that a service that is down still reads 0.
	 *
	 * @param telemetryManager The telemetry manager to use for monitoring.
	 * @return The verdict of the check, or {@code Optional.empty()} when there is none.
	 */
	Optional<Boolean> checkProtocol(TelemetryManager telemetryManager);

	/**
	 * Checks whether the service answers on the hostname defined by the telemetry manager, without sending any
	 * credentials.
	 *
	 * @param telemetryManager The telemetry manager to use for monitoring.
	 * @return {@code Optional.of(true)} when the service answers, {@code Optional.of(false)} only when it certainly
	 *         does not answer, {@code Optional.empty()} when the extension has no probe or no conclusion this cycle
	 *         (the default), in which case {@link #checkProtocol(TelemetryManager)} reports the connectivity.
	 */
	default Optional<Boolean> checkConnectivity(TelemetryManager telemetryManager) {
		return Optional.empty();
	}

	/**
	 * Reads the current time of the host defined by the telemetry manager with one cheap request, to measure its
	 * clock offset. The default implementation reads nothing.
	 *
	 * @param telemetryManager The telemetry manager of the host.
	 * @return the time of the host in seconds since the epoch, empty when the protocol cannot read it or fails.
	 */
	default Optional<Long> getHostTime(TelemetryManager telemetryManager) {
		return Optional.empty();
	}

	/**
	 * Tells which types the host may be, through the protocol of this extension, for a host whose type is not
	 * declared. Called once per host, before the detection of the connectors, only when the host configuration holds
	 * a configuration this extension validates. A probe sends at most a few harmless requests, without credentials
	 * when the protocol allows it.<br>
	 * The default implementation cannot tell.
	 *
	 * @param telemetryManager The telemetry manager holding the host configuration.
	 * @return The types the host may be, an empty set when this protocol cannot tell, or <code>null</code> when the
	 *         host did not answer the probe: the detection is tried again at the next discovery
	 */
	default Set<DeviceKind> detectHostTypes(TelemetryManager telemetryManager) {
		return Set.of();
	}

	/**
	 * Executes a source operation based on the given source and configuration within the telemetry manager.
	 *
	 * @param source           The source to execute.
	 * @param connectorId      The unique identifier of the connector.
	 * @param telemetryManager The telemetry manager to use for monitoring.
	 * @return A {@link SourceResult} object representing the result of the source execution.
	 */
	SourceResult processSource(Source source, String connectorId, TelemetryManager telemetryManager);

	/**
	 * Executes a criterion check based on the given criterion and configuration within the telemetry manager.
	 *
	 * @param criterion        The criterion to execute.
	 * @param connectorId      The unique identifier of the connector.
	 * @param telemetryManager The telemetry manager to use for monitoring.
	 * @param logMode          Whether logs should be emitted during criterion processing.
	 *                         {@code true} for cycle-phase strategies, {@code false} for detection strategies.
	 * @return A {@link CriterionTestResult} object representing the result of the criterion execution.
	 */
	CriterionTestResult processCriterion(
		Criterion criterion,
		String connectorId,
		TelemetryManager telemetryManager,
		boolean logMode
	);

	/**
	 * Whether the configuration type expressed in the {@code configurationType} argument is supported or not
	 * @param configurationType A string representing the type of configuration to be checked. This type is used
	 *                          to select the appropriate configuration constructor through the {@code buildConfiguration}
	 *                          method.
	 * @return <code>true</code> if the configuration type is supported otherwise <code>false</code>.
	 */
	boolean isSupportedConfigurationType(String configurationType);

	/**
	 * Creates and returns a configuration object of the specified type based on the provided JSON node.
	 * This method is designed to parse and construct a configuration instance specific to a protocol (e.g., HTTP, SNMP)
	 * using the provided JSON structure. If the provided JSON node contains valid data for constructing a configuration,
	 * an {@link IConfiguration} configuration instance is returned. If the JSON node does not
	 * contain valid data or if the specified configuration type is not supported, the {@link InvalidConfigurationException} should
	 * be thrown.
	 *
	 * @param configurationType A string representing the type of configuration to be checked. This type is used
	 *                          to select the appropriate configuration constructor. This type should be used when several
	 *                          configurations are managed by the same extension.
	 * @param jsonNode          A {@link JsonNode} containing the configuration data in JSON format. This data is parsed
	 *                          to construct the configuration object.
	 * @param decrypt           Decrypt function.
	 * @return An {@link Optional} containing the created {@link IConfiguration} object if the construction is successful
	 *         and the JSON data is valid; otherwise, the {@link InvalidConfigurationException} should be thrown.
	 * @throws InvalidConfigurationException if the provided {@link JsonNode} is invalid and cannot be parsed.
	 */
	IConfiguration buildConfiguration(String configurationType, JsonNode jsonNode, UnaryOperator<char[]> decrypt)
		throws InvalidConfigurationException;

	/**
	 * Returns the identifier for protocol extension.
	 *
	 * @return The protocol identifier as a string.
	 */
	String getIdentifier();

	/**
	 * Returns the identifier of the protocol actually exercised by {@link #checkConnectivity(TelemetryManager)}
	 * and {@link #checkProtocol(TelemetryManager)} for the given host.
	 * <p>
	 * Extensions handling several protocols override this method so that both health metrics (connectivity and
	 * authentication) are labelled with the protocol that was really checked. The default implementation returns
	 * {@link #getIdentifier()}.
	 *
	 * @param telemetryManager The telemetry manager holding the host configuration and properties.
	 * @return The protocol identifier as a string.
	 */
	default String getIdentifier(TelemetryManager telemetryManager) {
		return getIdentifier();
	}

	/**
	 * Executes a query based on the provided configuration and query parameters.
	 * <p>
	 * The Windows extensions (WMI, WinRM) read {@code query} and {@code queryType} from the node:
	 * {@code wql} for a WQL query and {@code command} for a remote command. {@code wmi} and
	 * {@code winremote} are the deprecated former names of
	 * {@code wql} and {@code command}: still accepted, to be removed in a later release.
	 *
	 * @param configuration the IConfiguration object containing the configuration details.
	 * @param queryNode     a JsonNode representing the query to be executed.
	 * @throws Exception if the query execution fails due to an error or unexpected condition.
	 */
	String executeQuery(IConfiguration configuration, JsonNode queryNode) throws Exception;

	/**
	 * Returns the tools this extension offers to an LLM: the ad-hoc operations its protocol supports on a host,
	 * such as running a command, listing files or reading a log. Each is executed through
	 * {@link #executeTool(String, IConfiguration, JsonNode)}. The default implementation offers none.
	 *
	 * @return the tool definitions, empty when the extension offers no tool
	 */
	default List<ToolDefinition> getTools() {
		return List.of();
	}

	/**
	 * Executes one of the tools returned by {@link #getTools()} on a host. An extension that offers tools
	 * implements it.
	 *
	 * @param toolName      the name of the tool, as declared by {@link #getTools()}
	 * @param configuration the configuration of the host, hostname and timeout set
	 * @param arguments     the arguments of the invocation, by parameter name
	 * @return the result, a table or a text
	 * @throws Exception if the tool fails
	 */
	default ToolResult executeTool(String toolName, IConfiguration configuration, JsonNode arguments) throws Exception {
		throw new UnsupportedOperationException("Extension %s offers no tool".formatted(getIdentifier()));
	}

	/**
	 * Tells whether a host configuration is one the tools of this extension can run with. The default is
	 * {@link #isValidConfiguration(IConfiguration)}; an extension that accepts several configuration types for
	 * monitoring but runs its tools over one of them only (SSH, not the local OS command) narrows it.
	 *
	 * @param configuration a configuration of the host
	 * @return whether {@link #executeTool(String, IConfiguration, JsonNode)} accepts it
	 */
	default boolean isToolConfiguration(IConfiguration configuration) {
		return isValidConfiguration(configuration);
	}

	/**
	 * Invoked when a recording session ends for a host.
	 *
	 * <p>Extensions that buffer recording data in memory can override this hook
	 * to flush buffered payloads and release related resources. Implementations
	 * that do not record data can rely on this default no-op behavior.
	 *
	 * @param telemetryManager The telemetry manager of the completed session.
	 */
	default void onRecordingSessionEnd(TelemetryManager telemetryManager) {}

	/**
	 * Invoked when the extension's hosting {@link ExtensionManager} is shut down, before the
	 * extension's class loader is closed.
	 *
	 * <p>Extensions that hold process-wide resources of their own — additional class loaders
	 * (for example, isolated JDBC driver loaders), caches, background threads — should override
	 * this hook to release them so the whole loader graph can be reclaimed deterministically.
	 * Implementations without such resources can rely on this default no-op behavior.
	 */
	default void onShutdown() {}
}
