package org.metricshub.web.mcp;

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

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Map;
import lombok.Getter;
import tools.jackson.databind.JsonNode;

/**
 * What {@code GetHostDetails} answers: the details of each host and, when asked for, the description of each tool
 * they name, once whatever the number of hosts it applies to.
 */
@Getter
public class HostDetailsResponse extends MultiHostToolResponse<HostDetails> {

	/**
	 * The tools the hosts name, by name, or {@code null}, left out of the answer, when they were not asked for.
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	private final Map<String, ToolSchema> toolSchemas;

	/**
	 * @param details     the details of each host
	 * @param toolSchemas the tools they name, by name, or {@code null} when not asked for
	 */
	public HostDetailsResponse(
		final MultiHostToolResponse<HostDetails> details,
		final Map<String, ToolSchema> toolSchemas
	) {
		super(details.getHosts(), details.getErrorMessage());
		this.toolSchemas = toolSchemas;
	}

	/**
	 * A tool of the hosts, as {@code InvokeHostTool} runs it.
	 *
	 * @param description what the tool does, or {@code null} for a {@code write} tool
	 * @param access      {@code read}, or {@code write} for a tool that changes the state of the host, which
	 *                    {@code InvokeHostTool} does not run: the MCP server advertises it on its own
	 * @param inputSchema the JSON schema of its arguments without {@code hostname}, or {@code null} for a
	 *                    {@code write} tool
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record ToolSchema(String description, String access, JsonNode inputSchema) {}
}
