package org.metricshub.engine.connector.deserializer.custom;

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

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.metricshub.engine.common.helpers.JsonHelper;

/**
 * Custom deserializer for the <em>information</em> of a connector: a Markdown document, with the short description of
 * the connector in its front matter. The document is for the documentation only: the engine keeps the short description.
 */
public class ConnectorInformationDeserializer extends JsonDeserializer<String> {

	/**
	 * The YAML front matter of a Markdown document
	 */
	private static final Pattern FRONT_MATTER_PATTERN = Pattern.compile(
		"^---\\R(.*?)^---$",
		Pattern.DOTALL | Pattern.MULTILINE
	);

	private static final ObjectMapper YAML_MAPPER = JsonHelper.buildYamlMapper();

	@Override
	public String deserialize(final JsonParser parser, final DeserializationContext ctxt) throws IOException {
		return getShortDescription(parser.getValueAsString());
	}

	/**
	 * Gets the short description of a connector.
	 *
	 * @param information The <em>information</em> of the connector, as written in its YAML file
	 * @return the <em>description</em> of the front matter, or the text itself when there is none
	 */
	public static String getShortDescription(final String information) {
		if (information == null) {
			return null;
		}
		final Matcher matcher = FRONT_MATTER_PATTERN.matcher(information.trim());
		if (matcher.lookingAt()) {
			try {
				return YAML_MAPPER.readTree(matcher.group(1)).path("description").asText(information).trim();
			} catch (JsonProcessingException e) {
				// Not a front matter
				return information;
			}
		}
		return information;
	}
}
