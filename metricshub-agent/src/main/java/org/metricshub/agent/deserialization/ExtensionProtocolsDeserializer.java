package org.metricshub.agent.deserialization;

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

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.agent.helper.ConfigHelper;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.extension.ExtensionManager;

/**
 * Deserializer for extension protocols. Converts JSON into a Map of protocol
 * names to IConfiguration instances.
 */
@Slf4j
public class ExtensionProtocolsDeserializer extends JsonDeserializer<Map<String, IConfiguration>> {

	private static final String LOCAL_COMMAND = "localCommand";

	/**
	 * The name of <code>localCommand</code> up to MetricsHub 3.9.08, accepted until 5.0.00
	 */
	private static final String FORMER_LOCAL_COMMAND = "osCommand";

	/**
	 * Deserializes JSON content into a Map of protocol configurations.
	 *
	 * @param parser  the JSON parser
	 * @param context the deserialization context
	 * @return a Map of protocol names to IConfiguration instances
	 * @throws IOException if an I/O error occurs
	 */
	@Override
	public Map<String, IConfiguration> deserialize(JsonParser parser, DeserializationContext context) throws IOException {
		final Map<String, IConfiguration> protocols = new HashMap<>();

		if (parser == null || context == null) {
			return protocols;
		}

		final JsonNode node = parser.readValueAsTree();

		if (node != null) {
			// Retrieve the ExtensionManager from the context
			final var extensionManager = (ExtensionManager) context.findInjectableValue(
				ExtensionManager.class.getName(),
				null,
				null,
				null,
				null
			);

			node.properties().forEach((Entry<String, JsonNode> entry) -> {
				final boolean isFormerName = FORMER_LOCAL_COMMAND.equalsIgnoreCase(entry.getKey());
				if (isFormerName && isFormerNameIgnored(node, parser)) {
					return;
				}
				final String protocolName = isFormerName ? LOCAL_COMMAND : entry.getKey();
				final JsonNode protocolConfigNode = entry.getValue();

				final Optional<IConfiguration> protocolConfig = buildConfigurationFromJsonNode(
					extensionManager,
					protocolName,
					protocolConfigNode
				);

				protocolConfig.ifPresent(config -> protocols.put(protocolName, config));
			});
		}

		return protocols;
	}

	/**
	 * Warns that a resource uses the former name of <code>localCommand</code>.
	 *
	 * @param protocolsNode the protocols of the resource, which have the former name
	 * @param parser        the JSON parser, which tells where the protocols are in the configuration
	 * @return whether the resource has <code>localCommand</code> too, which wins
	 */
	private static boolean isFormerNameIgnored(final JsonNode protocolsNode, final JsonParser parser) {
		final boolean hasBoth = protocolsNode.properties()
			.stream()
			.anyMatch(entry -> LOCAL_COMMAND.equalsIgnoreCase(entry.getKey()));
		log.warn(
			"{} - The osCommand protocol is now named localCommand. {}",
			parser.getParsingContext().pathAsPointer(),
			hasBoth
				? "This osCommand is ignored, because the resource also has localCommand."
				: "Rename it in the configuration: MetricsHub 5.0.00 will not accept osCommand."
		);
		return hasBoth;
	}

	/**
	 * Builds a protocol configuration from the given JSON node.
	 *
	 * @param extensionManager the ExtensionManager instance
	 * @param protocolName     the name of the protocol
	 * @param configNode       the JSON node containing the protocol configuration
	 * @return an IConfiguration instance or null if an error occurs
	 */
	private Optional<IConfiguration> buildConfigurationFromJsonNode(
		final ExtensionManager extensionManager,
		final String protocolName,
		JsonNode configNode
	) {
		if (protocolName.isBlank()) {
			log.error("The protocol name cannot be blank. Returning an empty configuration.");
			return Optional.empty();
		}

		// If the configuration node is null, the extension should return a default configuration
		// The underlying extension will decide whether the configuration is valid or not
		if (configNode == null || configNode.isNull()) {
			configNode = JsonNodeFactory.instance.objectNode();
		}

		try {
			return extensionManager.buildConfigurationFromJsonNode(protocolName, configNode, ConfigHelper::decrypt);
		} catch (Exception e) {
			log.error("Failed to build protocol configuration for {}: {}", protocolName, e.getMessage());
			log.debug("Failed to build protocol configuration for {}", protocolName, e);
			return Optional.empty();
		}
	}
}
