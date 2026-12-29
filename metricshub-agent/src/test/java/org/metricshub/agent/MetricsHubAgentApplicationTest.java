package org.metricshub.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.service.TestHelper;
import org.metricshub.configuration.YamlConfigurationProvider;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.extension.http.HttpExtension;
import org.metricshub.web.AgentContextHolder;

class MetricsHubAgentApplicationTest {

	/**
	 * What is built from the context (tunnel hosts, tools) is refreshed when its generation changes.
	 */
	@Test
	void testAFileChangeThatOnlyChangesResourcesRepublishesTheContext() throws Exception {
		TestHelper.configureGlobalLogger();
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withConfigurationProviderExtensions(List.of(new YamlConfigurationProvider()))
			.withProtocolExtensions(List.of(new HttpExtension()))
			.build();
		try (
			AgentContext context = new AgentContext("src/test/resources/service/reload/default-config", extensionManager)
		) {
			final AgentContextHolder holder = new AgentContextHolder(context);
			final MetricsHubAgentApplication application = new MetricsHubAgentApplication();
			application.setAlternateConfigDirectory("src/test/resources/service/reload/additional-host-config");

			application.onConfigurationChange(holder);

			assertSame(context, holder.getAgentContext());
			assertEquals(2L, holder.getGeneration());
			assertTrue(holder.isReloaded());
		}
	}
}
