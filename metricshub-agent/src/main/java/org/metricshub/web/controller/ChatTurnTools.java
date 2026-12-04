package org.metricshub.web.controller;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Agent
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

import com.openai.models.responses.Tool;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.metricshub.web.mcp.HostDetailsService;
import org.metricshub.web.mcp.tool.DynamicToolCallback;
import org.metricshub.web.service.openai.SpringToolsToOpenAiTools;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The tools one chat turn offers the model, all taken from one snapshot of the agent's tools. The agent's own
 * tools are offered from the start. The protocol and connector tools of a host are offered once the model called
 * {@value HostDetailsService#TOOL_NAME} for it, which names them, until the end of the turn: they are added, never
 * removed, so a call the model already emitted still resolves.
 */
final class ChatTurnTools {

	/**
	 * The tools offered so far, by lower-case name, in the order they were offered.
	 */
	private final Map<String, ToolCallback> offered = new LinkedHashMap<>();

	/**
	 * The protocol and connector tools of the snapshot, by lower-case name.
	 */
	private final Map<String, ToolCallback> hostTools = new HashMap<>();

	private final JsonMapper mapper;

	/**
	 * @param callbacks the tools the agent's own chat exposes now
	 * @param mapper    reads the answers of {@value HostDetailsService#TOOL_NAME}
	 */
	ChatTurnTools(final ToolCallback[] callbacks, final JsonMapper mapper) {
		this.mapper = mapper;
		for (final ToolCallback callback : callbacks) {
			final String key = callback.getToolDefinition().name().toLowerCase(Locale.ROOT);
			if (callback instanceof DynamicToolCallback) {
				hostTools.put(key, callback);
			} else {
				offered.put(key, callback);
			}
		}
	}

	/**
	 * @param name the name of a tool the model called
	 * @return the tool, when it is offered, matched ignoring case, else {@code null}
	 */
	ToolCallback find(final String name) {
		return name == null ? null : offered.get(name.toLowerCase(Locale.ROOT));
	}

	/**
	 * @return the tools offered so far, as the OpenAI API takes them
	 */
	List<Tool> tools() {
		return SpringToolsToOpenAiTools.buildOpenAiTools(offered.values().toArray(ToolCallback[]::new));
	}

	/**
	 * Offers the tools a call to {@value HostDetailsService#TOOL_NAME} named for its hosts.
	 *
	 * @param toolName the tool the model called
	 * @param result   what it answered, as JSON
	 */
	void offerToolsOf(final String toolName, final String result) {
		if (!HostDetailsService.TOOL_NAME.equalsIgnoreCase(toolName)) {
			return;
		}
		final JsonNode hosts;
		try {
			hosts = mapper.readTree(result).path("hosts");
		} catch (JacksonException e) {
			return;
		}
		for (final JsonNode host : hosts) {
			for (final JsonNode name : host.path("response").path("tools")) {
				final String key = name.asString().toLowerCase(Locale.ROOT);
				final ToolCallback callback = hostTools.get(key);
				if (callback != null) {
					offered.putIfAbsent(key, callback);
				}
			}
		}
	}
}
