package org.metricshub.web;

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.fleet.AgentStatus;
import org.mockito.MockedStatic;

class MetricsHubAgentServerTest {

	@Test
	void aServerThatCannotStartShouldFailTheStartupInTheStatusFile() {
		final AgentContextHolder holder = mock(AgentContextHolder.class);
		final IllegalStateException failure = new IllegalStateException("The port is in use.");
		when(holder.getAgentContext()).thenThrow(failure);
		final AgentStatus status = mock(AgentStatus.class);
		try (MockedStatic<AgentStatus> global = mockStatic(AgentStatus.class)) {
			global.when(AgentStatus::global).thenReturn(status);

			MetricsHubAgentServer.startServer(holder);
		}

		verify(status).startupFailed(failure);
	}

	@Test
	void shouldMergeDefaultAndUserWebConfiguration() {
		final AgentConfig agentConfig = AgentConfig.builder()
			.webConfig(Map.of("server.port", "1234", "spring.ai.mcp.server.enabled", "false"))
			.build();

		final Map<String, String> merged = MetricsHubAgentServer.mergeWebConfiguration(agentConfig);

		assertThat(merged.get("server.port")).isEqualTo("1234");
		assertThat(merged.get("spring.ai.mcp.server.enabled")).isEqualTo("false");
		assertThat(merged.get("spring.ai.mcp.server.name")).isEqualTo("metricshub-mcp-server");
	}

	@Test
	void shouldSkipNullValuesWhenMergingWebConfiguration() {
		final Map<String, String> userConfiguration = new HashMap<>();
		userConfiguration.put("server.port", null);
		final AgentConfig agentConfig = AgentConfig.builder().webConfig(userConfiguration).build();

		final Map<String, String> merged = MetricsHubAgentServer.mergeWebConfiguration(agentConfig);

		assertThat(merged.get("server.port")).isEqualTo("31888");
	}
}
