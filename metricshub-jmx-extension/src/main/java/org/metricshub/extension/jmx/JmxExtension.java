package org.metricshub.extension.jmx;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub JMX Extension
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
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.common.helpers.TextTableHelper;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.identity.criterion.JmxCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.JmxSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolResult;
import org.metricshub.engine.tool.ToolTable;

/**
 * This class implements the {@link IProtocolExtension} contract for JMX protocol
 */
@Slf4j
public class JmxExtension implements IProtocolExtension {

	public static final String IDENTIFIER = "jmx";

	private JmxRequestExecutor jmxRequestExecutor;

	/**
	 * Default constructor initializing the JmxRequestExecutor.
	 */
	public JmxExtension() {
		this.jmxRequestExecutor = new JmxRequestExecutor();
	}

	@Override
	public boolean isValidConfiguration(final IConfiguration configuration) {
		return configuration instanceof JmxConfiguration;
	}

	@Override
	public Set<Class<? extends Source>> getSupportedSources() {
		return Set.of(JmxSource.class);
	}

	@Override
	public Map<Class<? extends IConfiguration>, Set<Class<? extends Source>>> getConfigurationToSourceMapping() {
		return Map.of(JmxConfiguration.class, Set.of(JmxSource.class));
	}

	@Override
	public Set<Class<? extends Criterion>> getSupportedCriteria() {
		return Set.of(JmxCriterion.class);
	}

	/**
	 * Reads the time of the JVM: <code>StartTime + Uptime</code> of <code>java.lang:type=Runtime</code>, the only
	 * clock that every JVM exposes. A clock set after the JVM started is not seen until the JVM restarts.
	 */
	@Override
	public Optional<Long> getHostTime(final TelemetryManager telemetryManager) {
		final JmxConfiguration configuration = (JmxConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(JmxConfiguration.class);
		if (configuration == null) {
			return Optional.empty();
		}
		try {
			final List<String> runtime = jmxRequestExecutor.fetchMBean(
				configuration,
				"java.lang:type=Runtime",
				List.of("StartTime", "Uptime"),
				List.of(),
				telemetryManager.getRequestStats(),
				null
			).get(0);
			return Optional.of((Long.parseLong(runtime.get(0)) + Long.parseLong(runtime.get(1))) / 1000);
		} catch (Exception e) {
			return Optional.empty();
		}
	}

	@Override
	public Optional<Boolean> checkConnectivity(final TelemetryManager telemetryManager) {
		final JmxConfiguration configuration = getConfiguration(telemetryManager);
		if (configuration == null) {
			return Optional.empty();
		}

		log.info("Hostname {} - Performing {} connectivity check.", configuration.getHostname(), getIdentifier());

		try {
			return Optional.of(jmxRequestExecutor.checkConnectivity(configuration, telemetryManager.getRequestStats()));
		} catch (Exception e) {
			log.error("Hostname {} - JMX connectivity check failed: {}", configuration.getHostname(), e.getMessage());
			log.debug("Hostname {} - JMX connectivity check failed.", configuration.getHostname(), e);
			return Optional.of(false);
		}
	}

	@Override
	public Optional<Boolean> checkProtocol(final TelemetryManager telemetryManager) {
		final JmxConfiguration configuration = getConfiguration(telemetryManager);

		// No credentials, nothing to authenticate
		if (configuration == null || configuration.getUsername() == null) {
			return Optional.empty();
		}

		log.info("Hostname {} - Performing {} authentication check.", configuration.getHostname(), getIdentifier());

		try {
			return Optional.of(jmxRequestExecutor.checkConnection(configuration, telemetryManager.getRequestStats()));
		} catch (Exception e) {
			log.error("Hostname {} - JMX authentication check failed: {}", configuration.getHostname(), e.getMessage());
			log.debug("Hostname {} - JMX authentication check failed.", configuration.getHostname(), e);
			return Optional.empty();
		}
	}

	/**
	 * Returns the JMX configuration of the host.
	 *
	 * @param telemetryManager the telemetry manager of the host
	 * @return the JMX configuration, or {@code null} when the host has none
	 */
	private static JmxConfiguration getConfiguration(final TelemetryManager telemetryManager) {
		return (JmxConfiguration) telemetryManager.getHostConfiguration().getConfigurations().get(JmxConfiguration.class);
	}

	@Override
	public SourceResult processSource(
		final Source source,
		final String connectorId,
		final TelemetryManager telemetryManager
	) {
		if (source instanceof JmxSource jmxSource) {
			return new JmxSourceProcessor(jmxRequestExecutor).process(jmxSource, telemetryManager);
		}
		throw new IllegalArgumentException(
			String.format(
				"Hostname %s - Cannot process source %s under JMX extension.",
				telemetryManager.getHostname(),
				source != null ? source.getClass().getSimpleName() : "<null>"
			)
		);
	}

	@Override
	public CriterionTestResult processCriterion(
		final Criterion criterion,
		final String connectorId,
		final TelemetryManager telemetryManager,
		final boolean logMode
	) {
		if (criterion instanceof JmxCriterion jmxCriterion) {
			return new JmxCriterionProcessor(jmxRequestExecutor, logMode).process(
				jmxCriterion,
				connectorId,
				telemetryManager
			);
		}
		throw new IllegalArgumentException(
			String.format(
				"Hostname %s - Cannot process criterion %s under JMX extension.",
				telemetryManager.getHostname(),
				criterion != null ? criterion.getClass().getSimpleName() : "<null>"
			)
		);
	}

	@Override
	public boolean isSupportedConfigurationType(final String configurationType) {
		return IDENTIFIER.equalsIgnoreCase(configurationType);
	}

	@Override
	public IConfiguration buildConfiguration(
		final String configurationType,
		final JsonNode jsonNode,
		final UnaryOperator<char[]> decrypt
	) throws InvalidConfigurationException {
		try {
			final JmxConfiguration jmxConfiguration = newObjectMapper().treeToValue(jsonNode, JmxConfiguration.class);

			if (decrypt != null) {
				char[] password = jmxConfiguration.getPassword();
				if (password != null) {
					jmxConfiguration.setPassword(decrypt.apply(password));
				}
			}
			return jmxConfiguration;
		} catch (Exception e) {
			final var message = String.format("Error reading JMX Configuration: %s", e.getMessage());
			log.error(message, e);
			throw new InvalidConfigurationException(message, e);
		}
	}

	/**
	 * Creates a new instance of JsonMapper configured for YAML processing. This
	 * mapper is used to deserialize YAML configurations into Java objects.
	 *
	 * @return a configured JsonMapper instance
	 */
	public JsonMapper newObjectMapper() {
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
		return IDENTIFIER;
	}

	/**
	 * Flushes and releases recorder resources at the end of a recording session.
	 *
	 * @param telemetryManager telemetry manager that carries the recording output directory
	 */
	@Override
	public void onRecordingSessionEnd(final TelemetryManager telemetryManager) {
		final String recordOutputDirectory = telemetryManager.getRecordOutputDirectory();
		if (recordOutputDirectory != null && !recordOutputDirectory.isBlank()) {
			JmxRecorder.flushAndRemoveInstance(recordOutputDirectory);
		}
	}

	@Override
	public String executeQuery(final IConfiguration configuration, final JsonNode query) throws Exception {
		final ToolTable table = fetchMBean(configuration, query);
		return TextTableHelper.generateTextTable(table.columns(), table.rows());
	}

	/**
	 * Reads the MBeans of a query.
	 *
	 * @param configuration the JMX configuration of the host
	 * @param query         the object name, the attributes and the key properties
	 * @return one row per MBean, under the names of the key properties then of the attributes
	 * @throws Exception if the query is invalid or fails
	 */
	private ToolTable fetchMBean(final IConfiguration configuration, final JsonNode query) throws Exception {
		if (!(configuration instanceof JmxConfiguration)) {
			throw new IllegalArgumentException("Invalid configuration type for JMX query execution.");
		}
		// Expected JSON structure:
		// {
		//   "objectName": "com.example:type=Example,scope=*,name=*",
		//   "attributes": ["Attribute1", "Attribute2"],
		//   "keyProperties": ["scope", "name"]
		// }

		final var objectNameNode = query.get("objectName");
		if (objectNameNode == null || objectNameNode.isNull()) {
			throw new IllegalArgumentException("Object name must be specified for JMX query.");
		}
		final String objectName = objectNameNode.asText();
		if (objectName.isBlank()) {
			throw new IllegalArgumentException("Object name cannot be blank for JMX query.");
		}

		final JsonNode attributesNodes = query.get("attributes");
		final List<String> attributes = new ArrayList<>();
		if (attributesNodes != null && !attributesNodes.isNull()) {
			attributesNodes.forEach(node -> attributes.add(node.asText()));
		}
		final JsonNode keyPropertiesNode = query.get("keyProperties");
		final List<String> keyProperties = new ArrayList<>();
		if (keyPropertiesNode != null && !keyPropertiesNode.isNull()) {
			keyPropertiesNode.forEach(node -> keyProperties.add(node.asText()));
		}

		if (attributes.isEmpty() && keyProperties.isEmpty()) {
			throw new IllegalArgumentException("At least one attribute or key property must be specified for JMX query.");
		}

		final List<List<String>> result = jmxRequestExecutor.fetchMBean(
			(JmxConfiguration) configuration,
			objectName,
			attributes,
			keyProperties,
			null,
			null
		);
		final List<String> columns = new ArrayList<>();
		columns.addAll(keyProperties);
		columns.addAll(attributes);

		return new ToolTable(columns, result);
	}

	@Override
	public List<ToolDefinition> getTools() {
		return List.of(
			ToolDefinition.builder(
				"fetchMBean",
				"Reads attributes of the MBeans matching an object name pattern on a JMX host and returns them as a table."
			)
				.requiredParameter("objectName", "The MBean object name pattern, e.g. java.lang:type=MemoryPool,name=*")
				.requiredParameter("attributes", "Comma-separated attributes to read, e.g. Usage,PeakUsage")
				.parameter(
					"keyProperties",
					"Comma-separated key properties of the object name to include as columns, e.g. name"
				)
				.build()
		);
	}

	@Override
	public ToolResult executeTool(final String toolName, final IConfiguration configuration, final JsonNode arguments)
		throws Exception {
		if (!"fetchMBean".equals(toolName)) {
			throw new IllegalArgumentException("Unknown JMX tool: " + toolName);
		}
		final ObjectNode query = JsonNodeFactory.instance.objectNode();
		query.set("objectName", arguments.get("objectName"));
		splitList(arguments, "attributes").forEach(query.putArray("attributes")::add);
		splitList(arguments, "keyProperties").forEach(query.putArray("keyProperties")::add);
		return fetchMBean(configuration, query);
	}

	private static List<String> splitList(final JsonNode arguments, final String field) {
		if (!arguments.hasNonNull(field)) {
			return List.of();
		}
		return Stream.of(arguments.get(field).asText().split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
	}
}
