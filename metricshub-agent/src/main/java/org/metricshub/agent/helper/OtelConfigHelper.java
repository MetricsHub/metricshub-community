package org.metricshub.agent.helper;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Agent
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

import static org.metricshub.agent.helper.AgentConstants.DEFAULT_OTEL_CONFIG_FILENAME;
import static org.metricshub.agent.helper.AgentConstants.DEFAULT_OTEL_CRT_FILENAME;
import static org.metricshub.agent.helper.AgentConstants.FILE_PATH_FORMAT;
import static org.metricshub.agent.helper.AgentConstants.OTEL_DIRECTORY_NAME;
import static org.metricshub.agent.helper.AgentConstants.PRODUCT_WIN_DIR_NAME;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.opentelemetry.OtelConfigConstants;
import org.metricshub.engine.common.helpers.LocalOsHandler;

/**
 * Helper class providing methods related to OpenTelemetry (OTEL) configuration.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
@Slf4j
public class OtelConfigHelper {

	/**
	 * Get security file path. E.g certificate or key file path
	 *
	 * @param securityFileDir         The directory of the security file
	 * @param defaultSecurityFilename The default security filename
	 * @param securityFile            Defines the security file
	 * @param otlpEndpoint            OpenTelemetry gRPC OTLP receiver endpoint
	 * @return Optional of {@link Path}
	 */
	static Optional<String> getSecurityFilePath(
		@NonNull final String securityFileDir,
		@NonNull final String defaultSecurityFilename,
		final String securityFile,
		@NonNull final String otlpEndpoint
	) {
		final Path securityFilePath;
		// No security file path? we will use the default one
		if (securityFile == null || securityFile.isBlank()) {
			securityFilePath = ConfigHelper.getSubPath(
				String.format(AgentConstants.FILE_PATH_FORMAT, securityFileDir, defaultSecurityFilename)
			);
		} else {
			securityFilePath = Path.of(securityFile);
		}

		// No security for HTTP
		if (otlpEndpoint.toLowerCase().startsWith("http://")) {
			log.debug(
				"There is no Otel security file to load for the OTLP exporter[endpoint: {}]. The security file {} is loaded only for https connections.",
				otlpEndpoint,
				securityFilePath
			);
			return Optional.empty();
		}

		// No file? we cannot proceed any more...
		if (!Files.exists(securityFilePath)) {
			log.debug("There is no Otel security file to load. Expected path: {}.", securityFilePath);
			return Optional.empty();
		}

		final String path = securityFilePath.toAbsolutePath().toString();
		if (securityFile == null || securityFile.isBlank()) {
			// Deprecated, removed by MetricsHub/metricshub-community#1726: the path to write, so that nothing breaks then.
			// The real path, without "..", since the customer copies it
			String realPath;
			try {
				realPath = securityFilePath.toRealPath().toString();
			} catch (IOException e) {
				realPath = path;
			}
			log.warn(
				"otel: trusts {} because it sets no certificate. This implicit certificate is deprecated and will be removed: add '{}: {}' under otel: in metricshub.yaml.",
				realPath,
				OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_CERTIFICATE,
				realPath
			);
		}
		return Optional.of(path);
	}

	/**
	 * Build OpenTelemetry configuration properties from the given agent configuration
	 *
	 * @param agentConfig The agent's configuration where the exporter's configuration can be overridden
	 * @return Map of key-value pair used to configure the OpenTelemetry Java exporter
	 */
	public static Map<String, String> buildOtelConfiguration(final AgentConfig agentConfig) {
		final Map<String, String> properties = new HashMap<>();

		properties.putAll(agentConfig.getOtelConfig());

		// Set the exporter pool size to the job pool size to prevent delays caused by
		// network latency and waiting for responses.
		// By doing this we ensure that if the user has increased a job pool size, the exporter
		// will automatically increase its pool size to handle the increased simultaneous jobs.
		if (properties.get(OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_POOL_SIZE) == null) {
			properties.put(
				OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_POOL_SIZE,
				String.valueOf(agentConfig.getJobPoolSize())
			);
		}

		// Certificate file path for metrics
		populateCertificate(
			properties,
			OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT,
			OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_CERTIFICATE
		);

		return properties;
	}

	/**
	 * Populates the OTLP certificate property in the given properties map based on the OTLP endpoint property.
	 *
	 * This method checks if the OTLP endpoint is specified in the properties map. If the endpoint is provided,
	 * it attempts to obtain the trusted certificates file path using the getSecurityFilePath method and updates
	 * the OTLP certificate property in the properties map accordingly.
	 *
	 * @param properties                 The map containing key-value pairs of properties.
	 * @param otlpEndpointPropertyKey    The key representing the OTLP endpoint property in the properties map.
	 * @param otlpCertificatePropertyKey The key representing the OTLP certificate property in the properties map.
	 */
	private static void populateCertificate(
		final Map<String, String> properties,
		final String otlpEndpointPropertyKey,
		final String otlpCertificatePropertyKey
	) {
		final String otlpEndpoint = properties.get(otlpEndpointPropertyKey);
		if (otlpEndpoint != null) {
			getSecurityFilePath(
				AgentConstants.SECURITY_DIRECTORY_NAME,
				DEFAULT_OTEL_CRT_FILENAME,
				properties.get(otlpCertificatePropertyKey),
				otlpEndpoint
			).ifPresent(trustedCertificatesFile -> properties.put(otlpCertificatePropertyKey, trustedCertificatesFile));
		}
	}

	/**
	 * Get the default configuration file path either in the Windows <em>ProgramData\metricshub\otel\otel-config.yaml</em>
	 * directory or under the installation directory <em>/opt/metricshub/lib/otel/otel-config.yaml</em> on Linux systems.
	 *
	 * @return new {@link Path} instance
	 */
	public static Path getDefaultOtelConfigFilePath() {
		if (LocalOsHandler.isWindows()) {
			return getProgramDataOtelConfigFile();
		}
		return ConfigHelper.getSubPath(String.format(FILE_PATH_FORMAT, OTEL_DIRECTORY_NAME, DEFAULT_OTEL_CONFIG_FILENAME));
	}

	/**
	 * Get the configuration file under the ProgramData windows directory.<br>
	 * If the ProgramData path is not valid then the configuration file will be located
	 * under the installation directory.
	 *
	 * @return new {@link Path} instance
	 */
	static Path getProgramDataOtelConfigFile() {
		return ConfigHelper.getProgramDataPath()
			.stream()
			.map(
				path -> Paths.get(
					ConfigHelper.createDirectories(Paths.get(path, PRODUCT_WIN_DIR_NAME, OTEL_DIRECTORY_NAME))
						.toAbsolutePath()
						.toString(),
					DEFAULT_OTEL_CONFIG_FILENAME
				)
			)
			.findFirst()
			.orElseGet(
				() -> ConfigHelper.getSubPath(
					String.format(FILE_PATH_FORMAT, OTEL_DIRECTORY_NAME, DEFAULT_OTEL_CONFIG_FILENAME)
				)
			);
	}
}
