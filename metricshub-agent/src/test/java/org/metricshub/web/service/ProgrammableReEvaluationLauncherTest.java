package org.metricshub.web.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.service.ReloadService.ReloadResult;
import org.metricshub.agent.service.TestHelper;
import org.metricshub.configuration.YamlConfigurationProvider;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.extension.http.HttpExtension;
import org.metricshub.web.AgentContextHolder;
import org.metricshub.web.dto.RestartStatus;
import org.metricshub.web.service.ProgrammableReEvaluationLauncher.ReloadFailedException;

class ProgrammableReEvaluationLauncherTest {

	private static final Path CONFIGS = Path.of("src/test/resources/service/reload");

	@TempDir
	private Path configDirectory;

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

	/**
	 * The reload only changes the outgoing context: its change was lost when the restart ended.
	 */
	@Test
	void testAReloadDuringARestartIsNotLost() throws Exception {
		assertTrue(hasNewHostAfterRestart(true));
	}

	/**
	 * Otherwise a template whose output changes each time could restart the agent endlessly.
	 */
	@Test
	void testARestartWithoutReloadDoesNotReadTheConfigurationAgain() throws Exception {
		assertFalse(hasNewHostAfterRestart(false));
	}

	/**
	 * The restart queued by a reload must not install the extensions that the running restart replaces.
	 */
	@Test
	void testAQueuedRestartKeepsTheExtensionsLoadedMeanwhile() throws Exception {
		useConfig("default-config");
		final ExtensionManager previousManager = spy(newExtensionManager());
		final ExtensionManager loadedManager = spy(newExtensionManager());
		final AgentContextHolder holder = new AgentContextHolder(newContext(previousManager));
		final AgentLifecycleService lifecycle = newLifecycleService(holder);
		lifecycle.setOrphanedLoaderCloseGraceMs(0);
		final var launcher = new ProgrammableReEvaluationLauncher(holder, lifecycle);
		try {
			launcher.onStartup();

			final CountDownLatch contextBuilt = new CountDownLatch(1);
			final CountDownLatch release = new CountDownLatch(1);
			final AgentContext[] installed = new AgentContext[1];
			lifecycle.restartAsync(() -> {
				installed[0] = newContext(loadedManager);
				contextBuilt.countDown();
				await(release);
				return installed[0];
			});
			await(contextBuilt);

			final Path file = configDirectory.resolve("metricshub.yaml");
			Files.writeString(file, Files.readString(file).replace("jobPoolSize: 20", "jobPoolSize: 21"));
			assertEquals(ReloadResult.GLOBAL_RESTART_REQUIRED, launcher.reload());
			assertTrue(lifecycle.isRestartQueued());
			release.countDown();

			awaitRestart(lifecycle, 2L);
			// The reload that follows the first restart did not ask for a third one
			assertEquals(2L, lifecycle.getRestartStatus().getRequestId());
			assertNotSame(installed[0], holder.getAgentContext());
			assertEquals(21, holder.getAgentContext().getAgentConfig().getJobPoolSize());
			assertSame(loadedManager, holder.getAgentContext().getExtensionManager());
			verify(previousManager, timeout(5000)).close();
			verify(loadedManager, never()).close();
		} finally {
			stop(launcher, lifecycle, holder);
		}
	}

	/**
	 * Adds a host to the files while a restart is running, after that restart read them.
	 *
	 * @param reload whether the configuration is reloaded before the restart ends
	 * @return whether the context has the added host once the restart is over
	 */
	private boolean hasNewHostAfterRestart(final boolean reload) throws Exception {
		useConfig("default-config");
		final ExtensionManager extensionManager = newExtensionManager();
		final AgentContextHolder holder = new AgentContextHolder(newContext(extensionManager));
		final AgentLifecycleService lifecycle = newLifecycleService(holder);
		final var launcher = new ProgrammableReEvaluationLauncher(holder, lifecycle);
		try {
			launcher.onStartup();

			// A reload before the restart: the restart reads what it read
			assertEquals(ReloadResult.NO_CHANGE, launcher.reload());

			final CountDownLatch contextBuilt = new CountDownLatch(1);
			final CountDownLatch release = new CountDownLatch(1);
			final AgentContext[] installed = new AgentContext[1];
			lifecycle.restartAsync(() -> {
				installed[0] = newContext(extensionManager);
				contextBuilt.countDown();
				await(release);
				return installed[0];
			});
			await(contextBuilt);

			useConfig("additional-host-config");
			if (reload) {
				assertEquals(ReloadResult.LOCAL_ONLY, launcher.reload());
			}
			release.countDown();

			awaitRestart(lifecycle, 1L);
			assertSame(installed[0], holder.getAgentContext());
			return holder.getAgentContext().getAgentConfig().getResources().containsKey("top-level-server-3");
		} finally {
			stop(launcher, lifecycle, holder);
		}
	}

	private void useConfig(final String name) throws Exception {
		Files.copy(
			CONFIGS.resolve(name).resolve("metricshub.yaml"),
			configDirectory.resolve("metricshub.yaml"),
			StandardCopyOption.REPLACE_EXISTING
		);
	}

	private static ExtensionManager newExtensionManager() {
		TestHelper.configureGlobalLogger();
		return ExtensionManager.builder()
			.withConfigurationProviderExtensions(List.of(new YamlConfigurationProvider()))
			.withProtocolExtensions(List.of(new HttpExtension()))
			.build();
	}

	private AgentContext newContext(final ExtensionManager extensionManager) {
		try {
			return new AgentContext(configDirectory.toString(), extensionManager);
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * @return a service that starts neither the collector nor the enrollment
	 */
	private static AgentLifecycleService newLifecycleService(final AgentContextHolder holder) {
		final AgentLifecycleService lifecycle = new AgentLifecycleService(holder);
		lifecycle.setCollectorLaunchPredicate(_ -> false);
		lifecycle.setEnrollmentStarter(_ -> {});
		return lifecycle;
	}

	private static void await(final CountDownLatch latch) {
		try {
			assertTrue(latch.await(30, TimeUnit.SECONDS));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(e);
		}
	}

	private static void awaitRestart(final AgentLifecycleService lifecycle, final long requestId) {
		Awaitility.await().atMost(30, TimeUnit.SECONDS).untilAsserted(() -> {
			final RestartStatus status = lifecycle.getRestartStatus();
			assertTrue(status.getRequestId() >= requestId);
			assertEquals(RestartStatus.State.SUCCEEDED, status.getState());
		});
	}

	private static void stop(
		final ProgrammableReEvaluationLauncher launcher,
		final AgentLifecycleService lifecycle,
		final AgentContextHolder holder
	) {
		lifecycle.shutdown();
		launcher.stop();
		holder.getAgentContext().close();
	}
}
