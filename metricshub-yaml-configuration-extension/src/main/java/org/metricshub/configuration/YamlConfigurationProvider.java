package org.metricshub.configuration;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub YAML Configuration Extension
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
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.extension.IConfigurationProvider;

/**
 * This class lists the YAML files under the configuration directory and loads
 * them as configuration fragments.
 */
@Slf4j
public class YamlConfigurationProvider implements IConfigurationProvider {

	private static final ObjectMapper YAML_MAPPER = JsonHelper.buildYamlMapper();

	/**
	 * Name of the UI managed configuration file. It is excluded from the regular
	 * {@link #load(Path)} pass and only returned by {@link #loadUiFragments(Path)} so it
	 * is always merged after every other configuration fragment.
	 */
	static final String UI_CONFIGURATION_FILENAME = "metricshub-ui.yaml";

	/**
	 * Prefix of the names under which a deb or rpm upgrade keeps the example that older packages shipped in the
	 * configuration directory (<em>metricshub-example-preserved.yaml</em>, or a dated name when that one is taken).
	 * These copies are merged before every other fragment so that the user's files keep precedence over them.
	 */
	static final String PRESERVED_EXAMPLE_PREFIX = "metricshub-example-preserved";

	@Override
	public Collection<JsonNode> load(final Path configDirectory) {
		final List<JsonNode> configurations = new ArrayList<>();

		try (Stream<Path> stream = Files.list(configDirectory)) {
			final List<Path> paths = stream.filter((Path path) -> !Files.isDirectory(path)).filter((Path path) -> {
				String fileName = path.getFileName().toString().toLowerCase(Locale.ROOT);
				return getFileExtensions().stream().anyMatch(fileName::endsWith);
			}).filter((Path path) -> !isUiConfigurationFile(path)).collect(Collectors.toCollection(ArrayList::new));

			// Stable sort: the preserved examples first, the other files in listing order
			paths.sort(
				Comparator.comparing((Path path) -> !path.getFileName().toString().startsWith(PRESERVED_EXAMPLE_PREFIX))
			);

			paths.forEach((Path path) -> readFragment(path).ifPresent((JsonNode jsonNode) -> {
				configurations.add(jsonNode);
				log.debug("Successfully loaded YAML configuration fragment: '{}'", path);
			}));
		} catch (IOException e) {
			log.error("Failed to list configuration directory: '{}'. Error: {}", configDirectory, e.getMessage());
			log.debug("Failed to list configuration directory: '{}'. Exception:", configDirectory, e);
		}

		final int size = configurations.size();
		log.info("Loaded {} YAML configuration fragment{} from '{}'.", size, size > 1 ? "s" : "", configDirectory);
		return configurations;
	}

	@Override
	public Collection<JsonNode> loadUiFragments(final Path configDirectory) {
		final List<JsonNode> configurations = new ArrayList<>();

		try (Stream<Path> stream = Files.list(configDirectory)) {
			stream.filter((Path path) -> !Files.isDirectory(path))
				.filter(YamlConfigurationProvider::isUiConfigurationFile)
				.forEach((Path path) -> readFragment(path).ifPresent((JsonNode jsonNode) -> {
					configurations.add(jsonNode);
					log.debug("Successfully loaded UI YAML configuration fragment: '{}'", path);
				}));
		} catch (IOException e) {
			log.error("Failed to list configuration directory: '{}'. Error: {}", configDirectory, e.getMessage());
			log.debug("Failed to list configuration directory: '{}'. Exception:", configDirectory, e);
		}

		return configurations;
	}

	/**
	 * Checks whether the given path is the UI managed configuration file.
	 * <p>
	 * The comparison relies on filesystem identity ({@link Files#isSameFile}) against the
	 * canonical {@value #UI_CONFIGURATION_FILENAME} sibling, mirroring how the UI resolves
	 * the file it reads and writes. On case-insensitive filesystems (e.g. Windows) an
	 * alternate-case variant is the UI file itself and is deferred accordingly, while on
	 * case-sensitive filesystems it is a distinct, hand-made file treated as a regular
	 * fragment and therefore merged before the UI configuration.
	 *
	 * @param path The path to check (an existing file).
	 * @return {@code true} if the path designates the UI managed configuration file.
	 */
	static boolean isUiConfigurationFile(final Path path) {
		final Path uiConfigurationFile = path.resolveSibling(UI_CONFIGURATION_FILENAME);
		try {
			return Files.exists(uiConfigurationFile) && Files.isSameFile(path, uiConfigurationFile);
		} catch (IOException e) {
			log.debug("Cannot compare '{}' with the UI configuration file '{}'. Exception:", path, uiConfigurationFile, e);
			return false;
		}
	}

	/**
	 * This method reads the YAML file and returns the Optional JSON node
	 * representing the configuration.
	 *
	 * @param path           The path to the configuration file.
	 * @return An Optional containing the JSON node representing the configuration, or
	 *         an empty Optional if an error occurred.
	 */
	private Optional<JsonNode> readFragment(final Path path) {
		try {
			return Optional.of(YAML_MAPPER.readTree(path.toFile()));
		} catch (IOException e) {
			log.error("Failed to load YAML configuration fragment: '{}'. Error: {}", path, e.getMessage());
			log.debug("Failed to load YAML configuration fragment: '{}'. Exception:", path, e);
			return Optional.empty();
		}
	}

	@Override
	public Set<String> getFileExtensions() {
		return Set.of(".yaml", ".yml");
	}
}
