package org.metricshub.extension.localcommand;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Local Command Extension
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
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.command.LocalCommandTransport;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * The <code>localCommand</code> protocol: commands that run on the collector itself. The engine runs them (see
 * {@link org.metricshub.engine.configuration.HostConfiguration#runsCommandsLocally}); this extension reads the
 * configuration and checks the shell of the collector.
 */
@Slf4j
public class LocalCommandExtension implements IProtocolExtension {

	/**
	 * The identifier of the protocol
	 */
	public static final String IDENTIFIER = LocalCommandTransport.OPERATION_TYPE;

	private static final JsonMapper MAPPER = JsonMapper.builder(new YAMLFactory())
		.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
		.build();

	@Override
	public boolean isValidConfiguration(final IConfiguration configuration) {
		return configuration instanceof LocalCommandConfiguration;
	}

	@Override
	public Set<Class<? extends Source>> getSupportedSources() {
		return Set.of(CommandLineSource.class);
	}

	@Override
	public Map<Class<? extends IConfiguration>, Set<Class<? extends Source>>> getConfigurationToSourceMapping() {
		return Map.of(LocalCommandConfiguration.class, Set.of(CommandLineSource.class));
	}

	@Override
	public Set<Class<? extends Criterion>> getSupportedCriteria() {
		return Set.of(CommandLineCriterion.class);
	}

	/**
	 * Runs a test command on the collector: for localhost, or for a remote host that has only <code>localCommand</code> and
	 * whose connectors run commands on the collector. With another protocol, the command must not tell that a device that
	 * does not answer is up. With an <code>ssh</code> configuration, the check of SSH does it, so that the host keeps one
	 * series.
	 */
	@Override
	public Optional<Boolean> checkProtocol(final TelemetryManager telemetryManager) {
		final HostProperties hostProperties = telemetryManager.getHostProperties();
		final HostConfiguration hostConfiguration = telemetryManager.getHostConfiguration();
		if (
			hostConfiguration.findConfiguration("ssh") != null ||
				!hostProperties.isLocalhost() &&
					(!hostProperties.isCommandExecutesLocally() || hostConfiguration.getConfigurations().size() > 1)
		) {
			return Optional.empty();
		}
		final LocalCommandConfiguration configuration = (LocalCommandConfiguration) hostConfiguration.getConfigurations()
			.get(LocalCommandConfiguration.class);
		if (configuration == null) {
			return Optional.empty();
		}
		final String hostname = telemetryManager.getHostname(List.of(LocalCommandConfiguration.class));
		log.info("Hostname {} - Checking local command protocol status. Running a local 'echo test' command.", hostname);
		final Long timeout = configuration.getTimeout();
		return Optional.of(
			LocalCommandTransport.check(
				hostname,
				timeout != null && timeout > 0 ? timeout : LocalCommandConfiguration.DEFAULT_TIMEOUT,
				telemetryManager.getRequestStats()
			)
		);
	}

	@Override
	public SourceResult processSource(
		final Source source,
		final String connectorId,
		final TelemetryManager telemetryManager
	) {
		throw new IllegalArgumentException(
			"Hostname %s - Cannot process source %s.".formatted(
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
		throw new IllegalArgumentException(
			"Hostname %s - Cannot process criterion %s.".formatted(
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
			final LocalCommandConfiguration configuration = MAPPER.treeToValue(jsonNode, LocalCommandConfiguration.class);
			if (decrypt != null && configuration.getPassword() != null) {
				configuration.setPassword(decrypt.apply(configuration.getPassword()));
			}
			return configuration;
		} catch (Exception e) {
			final String errorMessage = String.format(
				"Error while reading LocalCommand Configuration. Error: %s",
				e.getMessage()
			);
			log.error(errorMessage);
			log.debug("Error while reading LocalCommand Configuration. Stack trace:", e);
			throw new InvalidConfigurationException(errorMessage, e);
		}
	}

	@Override
	public String getIdentifier() {
		return IDENTIFIER;
	}

	@Override
	public String executeQuery(final IConfiguration configuration, final JsonNode queryNode) {
		throw new UnsupportedOperationException("The localCommand protocol runs no query.");
	}

	@Override
	public boolean isToolConfiguration(final IConfiguration configuration) {
		// No tool: a client of the MCP server never runs a command of its own on the collector
		return false;
	}
}
