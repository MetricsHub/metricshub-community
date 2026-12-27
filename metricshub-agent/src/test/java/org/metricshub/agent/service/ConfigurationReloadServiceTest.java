package org.metricshub.agent.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.agent.helper.ConfigHelper.TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY;
import static org.metricshub.agent.service.scheduling.ResourceGroupScheduling.METRICSHUB_RESOURCE_GROUP_KEY_FORMAT;
import static org.metricshub.agent.service.scheduling.ResourceScheduling.METRICSHUB_RESOURCE_KEY_FORMAT;
import static org.metricshub.agent.service.scheduling.SelfScheduling.METRICSHUB_OVERALL_SELF_TASK_KEY;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.service.ReloadService.ReloadResult;
import org.metricshub.configuration.YamlConfigurationProvider;
import org.metricshub.engine.extension.ExtensionManager;

class ConfigurationReloadServiceTest {

	/**
	 * Builds a context whose configuration equals the given one, so ReloadService concludes
	 * NO_CHANGE, which is the outcome that needs no scheduling machinery to observe.
	 */
	private static AgentContext contextWith(final AgentConfig agentConfig) {
		final AgentContext context = mock(AgentContext.class);
		when(context.getAgentConfig()).thenReturn(agentConfig);
		return context;
	}

	/** The configuration before the reload: one resource, and a group of two whose period is valid. */
	private static final String VALID_CONFIGURATION = """
		otel:
		  otel.exporter.otlp.metrics.protocol: noop
		resources:
		  unchanged:
		    attributes:
		      host.name: localhost
		resourceGroups:
		  group:
		    collectPeriod: 1m
		    resources:
		      inherits:
		        attributes:
		          host.name: localhost
		      own-period:
		        collectPeriod: 2m
		        attributes:
		          host.name: localhost
		""";

	/** The names of the jobs of the resources whose period is valid, and of their group. */
	private static final Set<String> VALID_JOBS = Set.of(
		METRICSHUB_RESOURCE_KEY_FORMAT.formatted(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY, "unchanged"),
		METRICSHUB_RESOURCE_KEY_FORMAT.formatted(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY, "added"),
		METRICSHUB_RESOURCE_KEY_FORMAT.formatted("group", "own-period"),
		METRICSHUB_RESOURCE_GROUP_KEY_FORMAT.formatted("group")
	);

	/**
	 * Builds a real context.
	 *
	 * @param directory     where to write the configuration
	 * @param configuration the content of metricshub.yaml
	 */
	private static AgentContext contextOf(final Path directory, final String configuration) {
		try {
			Files.writeString(directory.resolve("metricshub.yaml"), configuration);
			return new AgentContext(
				directory.toString(),
				ExtensionManager.builder().withConfigurationProviderExtensions(List.of(new YamlConfigurationProvider())).build()
			);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * @param period a collect period below one second
	 * @return {@link #VALID_CONFIGURATION} with that period on the group and on a new resource, and another new resource
	 */
	private static String withPeriodOnAGroupAndAResource(final String period) {
		return VALID_CONFIGURATION.replace("collectPeriod: 1m", "collectPeriod: " + period).replace("resourceGroups:", """
			  refused:
			    collectPeriod: %s
			    attributes:
			      host.name: localhost
			  added:
			    attributes:
			      host.name: localhost
			resourceGroups:""".formatted(period));
	}

	/**
	 * @param context a started context
	 * @return the names of the agent's jobs still scheduled, without the one of the agent itself
	 */
	private static Set<String> jobs(final AgentContext context) {
		final Map<String, ScheduledFuture<?>> schedules = context.getTaskSchedulingService().getSchedules();
		return schedules.entrySet()
			.stream()
			.filter(entry -> !entry.getValue().isCancelled())
			.map(Map.Entry::getKey)
			.filter(name -> !METRICSHUB_OVERALL_SELF_TASK_KEY.equals(name))
			.collect(Collectors.toSet());
	}

	/** Only the resources whose own or inherited period is below one second are left out (#2001). */
	@ParameterizedTest
	@ValueSource(strings = { "-5", "0", "0s", "500ms", "''" })
	void testReloadShouldOnlyLeaveOutTheResourcesWithACollectPeriodBelowOneSecond(
		final String period,
		@TempDir final Path directory
	) {
		try (AgentContext running = contextOf(directory, VALID_CONFIGURATION)) {
			running.getTaskSchedulingService().start();

			final ReloadResult result = ConfigurationReloadService.builder()
				.withRunningAgentContext(running)
				.withComparisonContextSupplier(() -> contextOf(directory, withPeriodOnAGroupAndAResource(period)))
				.withRestartRequester(_ -> true)
				.build()
				.reload();

			assertEquals(ReloadResult.LOCAL_ONLY, result);
			assertEquals(VALID_JOBS, jobs(running));
		}
	}

	/** As on a reload, the agent starts without the refused resources (#2001). */
	@ParameterizedTest
	@ValueSource(strings = { "-5", "0", "0s", "500ms", "''" })
	void testStartupShouldOnlyLeaveOutTheResourcesWithACollectPeriodBelowOneSecond(
		final String period,
		@TempDir final Path directory
	) {
		try (AgentContext context = contextOf(directory, withPeriodOnAGroupAndAResource(period))) {
			context.getTaskSchedulingService().start();
			assertEquals(VALID_JOBS, jobs(context));
		}
	}

	/** The period of the agent is refused before a restart is requested: the collection goes on (#2001). */
	@ParameterizedTest
	@ValueSource(strings = { "-5", "0", "0s", "500ms", "''" })
	void testReloadShouldKeepCollectingWhenTheCollectPeriodOfTheAgentIsBelowOneSecond(
		final String period,
		@TempDir final Path directory
	) {
		try (AgentContext running = contextOf(directory, VALID_CONFIGURATION)) {
			running.getTaskSchedulingService().start();
			final Set<String> before = jobs(running);
			final AtomicBoolean restartRequested = new AtomicBoolean();

			final ConfigurationReloadService service = ConfigurationReloadService.builder()
				.withRunningAgentContext(running)
				.withComparisonContextSupplier(
					() -> contextOf(directory, "collectPeriod: " + period + "\n" + VALID_CONFIGURATION)
				)
				.withRestartRequester(_ -> {
					restartRequested.set(true);
					return true;
				})
				.build();

			final IllegalStateException refused = assertThrows(IllegalStateException.class, service::reload);
			assertTrue(refused.getMessage().contains("collectPeriod"), refused.getMessage());
			assertFalse(restartRequested.get());
			assertEquals(before, jobs(running));
		}
	}

	@Test
	void testShouldCloseTheComparisonContextWhenNothingChanged() {
		final AgentConfig config = AgentConfig.builder().build();
		final AgentContext running = contextWith(config);
		final AgentContext comparison = contextWith(config);

		final ReloadResult result = ConfigurationReloadService.builder()
			.withRunningAgentContext(running)
			.withComparisonContextSupplier(() -> comparison)
			.withRestartContextSupplier(() -> mock(AgentContext.class))
			.withRestartRequester(_ -> true)
			.build()
			.reload();

		assertEquals(ReloadResult.NO_CHANGE, result);
		// The throwaway context must never outlive the diff, whatever the outcome.
		verify(comparison, times(1)).close();
	}

	@Test
	void testShouldNotRunTheAfterLocalChangesActionWhenNothingChanged() {
		final AgentConfig config = AgentConfig.builder().build();
		final AtomicBoolean ran = new AtomicBoolean();

		ConfigurationReloadService.builder()
			.withRunningAgentContext(contextWith(config))
			.withComparisonContextSupplier(() -> contextWith(config))
			.withRestartContextSupplier(() -> mock(AgentContext.class))
			.withRestartRequester(_ -> true)
			.withAfterLocalChanges(() -> ran.set(true))
			.build()
			.reload();

		assertFalse(ran.get(), "Nothing changed, so no resource-level follow-up must run");
	}

	@Test
	void testShouldNotBuildTheRestartContextEagerly() {
		final AgentConfig config = AgentConfig.builder().build();
		final AtomicInteger restartContextBuilds = new AtomicInteger();

		ConfigurationReloadService.builder()
			.withRunningAgentContext(contextWith(config))
			.withComparisonContextSupplier(() -> contextWith(config))
			.withRestartContextSupplier(() -> {
				restartContextBuilds.incrementAndGet();
				return mock(AgentContext.class);
			})
			.withRestartRequester(_ -> true)
			.build()
			.reload();

		// The supplier is handed over, never invoked here: a coalesced restart must build nothing.
		assertEquals(0, restartContextBuilds.get(), "The restart context must be built lazily");
	}

	@Test
	void testShouldCloseTheComparisonContextWhenTheDiffThrows() {
		final AgentContext running = mock(AgentContext.class);
		when(running.getAgentConfig()).thenThrow(new IllegalStateException("diff blew up"));
		final AgentContext comparison = mock(AgentContext.class);

		final ConfigurationReloadService service = ConfigurationReloadService.builder()
			.withRunningAgentContext(running)
			.withComparisonContextSupplier(() -> comparison)
			.withRestartContextSupplier(() -> mock(AgentContext.class))
			.withRestartRequester(_ -> true)
			.build();

		assertThrows(IllegalStateException.class, service::reload);

		// A failed diff must not leak the context it had already built.
		verify(comparison, times(1)).close();
	}

	@Test
	void testShouldRequestARestartWhenAGlobalSettingChanged() {
		// A global setting differs, so the diff calls for a full restart.
		final AgentContext running = contextWith(AgentConfig.builder().loggerLevel("info").build());
		final AgentContext comparison = contextWith(AgentConfig.builder().loggerLevel("debug").build());
		final AtomicBoolean asked = new AtomicBoolean();

		final ReloadResult result = ConfigurationReloadService.builder()
			.withRunningAgentContext(running)
			.withComparisonContextSupplier(() -> comparison)
			.withRestartContextSupplier(() -> mock(AgentContext.class))
			.withRestartRequester(_ -> {
				asked.set(true);
				return true;
			})
			.build()
			.reload();

		assertEquals(ReloadResult.GLOBAL_RESTART_REQUIRED, result);
		assertTrue(asked.get(), "A global change must request a restart");
		// Closed before the restart is served, so a coalesced request leaves nothing running.
		verify(comparison, times(1)).close();
	}

	@Test
	void testShouldSurviveARestartRequesterThatRefuses() {
		final AgentContext running = contextWith(AgentConfig.builder().loggerLevel("info").build());
		final AgentContext comparison = contextWith(AgentConfig.builder().loggerLevel("debug").build());

		// The lifecycle service is not up yet: the refusal is logged, never thrown, and the
		// comparison context is still released.
		final ReloadResult result = ConfigurationReloadService.builder()
			.withRunningAgentContext(running)
			.withComparisonContextSupplier(() -> comparison)
			.withRestartContextSupplier(() -> mock(AgentContext.class))
			.withRestartRequester(_ -> false)
			.build()
			.reload();

		assertEquals(ReloadResult.GLOBAL_RESTART_REQUIRED, result);
		verify(comparison, times(1)).close();
	}
}
