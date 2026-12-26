package org.metricshub.web.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.service.ReloadService.ReloadResult;
import org.metricshub.agent.service.TestHelper;
import org.metricshub.configuration.YamlConfigurationProvider;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.extension.http.HttpExtension;
import org.metricshub.web.AgentContextHolder;
import org.metricshub.web.service.ProgrammableReEvaluationLauncher.ReloadFailedException;

class ProgrammableReEvaluationLauncherTest {

	/**
	 * A reload that fails must reach the caller. It used to be logged and swallowed, so the reload
	 * endpoint reported a success and the scheduler moved its baseline on a change never applied.
	 */
	@Test
	void testAFailedReloadIsReportedToTheCaller() {
		final AgentContext context = mock(AgentContext.class);
		when(context.getConfigDirectory()).thenThrow(new IllegalStateException("The directory is gone."));
		final AgentContextHolder holder = mock(AgentContextHolder.class);
		when(holder.getAgentContext()).thenReturn(context);
		final AgentLifecycleService lifecycle = mock(AgentLifecycleService.class);

		final var launcher = new ProgrammableReEvaluationLauncher(holder, lifecycle);

		assertThrows(ReloadFailedException.class, launcher::reloadConfiguration);
		verify(lifecycle, never()).restartAsync(org.mockito.ArgumentMatchers.any());
	}

	/**
	 * What is built from the context (tunnel hosts, tools) is refreshed when its generation changes.
	 */
	@Test
	void testAReloadThatOnlyChangesResourcesRepublishesTheContext() throws Exception {
		TestHelper.configureGlobalLogger();
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withConfigurationProviderExtensions(List.of(new YamlConfigurationProvider()))
			.withProtocolExtensions(List.of(new HttpExtension()))
			.build();
		try (
			AgentContext context = new AgentContext("src/test/resources/service/reload/default-config", extensionManager)
		) {
			final AgentContextHolder holder = new AgentContextHolder(context);
			final var launcher = new ProgrammableReEvaluationLauncher(holder, mock(AgentLifecycleService.class));

			assertEquals(ReloadResult.NO_CHANGE, launcher.reload());
			assertEquals(1L, holder.getGeneration());

			context.setConfigDirectory(Path.of("src/test/resources/service/reload/additional-host-config"));
			assertEquals(ReloadResult.LOCAL_ONLY, launcher.reload());
			assertSame(context, holder.getAgentContext());
			assertEquals(2L, holder.getGeneration());
		}
	}

	@Test
	void testAReloadWithoutContextIsRejected() {
		final var launcher = new ProgrammableReEvaluationLauncher(
			mock(AgentContextHolder.class),
			mock(AgentLifecycleService.class)
		);

		assertThrows(IllegalStateException.class, launcher::reloadConfiguration);
	}
}
