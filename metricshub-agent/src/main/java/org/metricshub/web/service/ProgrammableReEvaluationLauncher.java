package org.metricshub.web.service;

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

import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.service.ConfigurationReloadService;
import org.metricshub.agent.service.ProgrammableReEvaluationScheduler;
import org.metricshub.agent.service.ProgrammableReEvaluationScheduler.ReEvaluationOutcome;
import org.metricshub.agent.service.ReloadService;
import org.metricshub.agent.service.ReloadService.ReloadResult;
import org.metricshub.agent.service.TaskSchedulingService;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IConfigurationProvider;
import org.metricshub.web.AgentContextHolder;
import org.metricshub.web.dto.RestartStatus;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;

/**
 * {@link StartupHook} that starts the {@link ProgrammableReEvaluationScheduler} when the agent has
 * started.
 * <p>
 * As a {@code StartupHook} it is run by {@link AgentStartupRunner} on application startup, so it
 * starts in <b>both</b> the community and enterprise agents (which boot the same Spring context)
 * without any edition-specific wiring.
 * </p>
 * <p>
 * The reload triggered after a template's output changed rebuilds the configuration, diffs it via
 * {@link ReloadService}, and either applies resource-level changes in place or delegates a global
 * restart to {@link AgentLifecycleService} — the same outcomes as a configuration-file edit. A
 * resource-level ({@code LOCAL_ONLY}) outcome also re-syncs the scheduler's own discovery
 * ({@link ProgrammableReEvaluationScheduler#rediscoverNewRegistrations()}), so a schedule declared
 * by a newly added template is picked up without waiting for a full restart.
 * </p>
 * <p>
 * Around a global restart the schedules are paused before the new context is built, so no firing
 * changes what that build reads or runs against a context being torn down. They are re-created
 * against the rebuilt context when the restart succeeds, and resumed when it fails. The restart
 * itself is handed a lazy supplier rather than a pre-built context, so a request that gets coalesced
 * away leaks nothing.
 * </p>
 * <p>
 * A configuration reload that runs while a restart builds its context only changes the outgoing one,
 * so the configuration is reloaded once more after that restart.
 * </p>
 */
@Service
@Slf4j
public class ProgrammableReEvaluationLauncher implements StartupHook {

	/** Thread-pool size of the dedicated scheduler that fires re-evaluations. */
	private static final int POOL_SIZE = 2;

	private final AgentContextHolder agentContextHolder;
	private final AgentLifecycleService agentLifecycleService;

	private ThreadPoolTaskScheduler taskScheduler;
	private ProgrammableReEvaluationScheduler scheduler;

	/**
	 * Creates the launcher.
	 *
	 * @param agentContextHolder    holder of the active {@link AgentContext}
	 * @param agentLifecycleService lifecycle service used to apply global restarts and to re-sync the
	 *                              scheduler after a restart rebuilds the providers
	 */
	public ProgrammableReEvaluationLauncher(
		final AgentContextHolder agentContextHolder,
		final AgentLifecycleService agentLifecycleService
	) {
		this.agentContextHolder = agentContextHolder;
		this.agentLifecycleService = agentLifecycleService;
	}

	/**
	 * Starts the scheduler on agent startup, and registers a post-restart hook so the declared
	 * re-evaluations are re-discovered against each rebuilt context. Any failure is caught so it never
	 * prevents the agent from starting.
	 */
	@Override
	public synchronized void onStartup() {
		if (scheduler != null) {
			return;
		}
		try {
			taskScheduler = TaskSchedulingService.newScheduler(POOL_SIZE);
			scheduler = new ProgrammableReEvaluationScheduler(
				agentContextHolder,
				taskScheduler,
				this::reload,
				this::isRestartPending
			);
			scheduler.start();

			// A restart first builds the new context, which re-runs every template and can be slow. Pause
			// the schedules before that build, so no firing changes the template cache it reads or asks
			// for another reload meanwhile.
			agentLifecycleService.addBeforeContextBuildHook(this::quiesce);

			// The context built from now on reads what the reloads started so far have read
			agentLifecycleService.addBeforeContextBuildHook(agentContextHolder::resetReloaded);

			// Also before the services of the outgoing context are stopped, for a restart handed an
			// already built context. Pausing twice is harmless.
			agentLifecycleService.addPreRestartHook(this::quiesce);

			// A failed restart leaves the agent on its current context: resume the schedules, with the
			// baselines kept, so the change whose restart failed is retried.
			agentLifecycleService.addRestartFailureHook(this::resumeAfterFailedRestart);

			// After a full restart the extension manager (and its providers) is rebuilt, so re-discover
			// the declared re-evaluations against the new context.
			agentLifecycleService.addPostRestartHook(_ -> resync());

			agentLifecycleService.addPostRestartHook(_ -> reloadAgainIfNeeded());
		} catch (Exception e) {
			log.error("Failed to start the programmable re-evaluation scheduler: {}", e.getMessage());
			log.debug("Programmable re-evaluation scheduler startup error", e);
		}
	}

	/**
	 * Pauses every schedule before a global restart builds the new context and tears the current one
	 * down. The scheduler keeps its baselines: {@link #resync()} replaces it once the new context is in
	 * place, and {@link #resumeAfterFailedRestart()} resumes it if the restart fails. Any failure is
	 * caught so it never aborts the restart.
	 */
	private synchronized void quiesce() {
		try {
			if (scheduler != null) {
				scheduler.pause();
			}
		} catch (Exception e) {
			log.error("Failed to quiesce the programmable re-evaluation scheduler: {}", e.getMessage());
			log.debug("Programmable re-evaluation scheduler quiesce error", e);
		}
	}

	/**
	 * Resumes the schedules paused by {@link #quiesce()} when the restart failed and the agent keeps
	 * running on its current context. Any failure is caught and logged.
	 */
	private synchronized void resumeAfterFailedRestart() {
		try {
			if (scheduler != null) {
				scheduler.resume();
			}
		} catch (Exception e) {
			log.error("Failed to resume the programmable re-evaluation scheduler: {}", e.getMessage());
			log.debug("Programmable re-evaluation scheduler resume error", e);
		}
	}

	/**
	 * Stops and re-starts the scheduler against the current context (used after a global restart).
	 */
	private synchronized void resync() {
		try {
			if (scheduler != null) {
				scheduler.stop();
			}
			scheduler = new ProgrammableReEvaluationScheduler(
				agentContextHolder,
				taskScheduler,
				this::reload,
				this::isRestartPending
			);
			scheduler.start();
		} catch (Exception e) {
			log.error("Failed to re-sync the programmable re-evaluation scheduler: {}", e.getMessage());
			log.debug("Programmable re-evaluation scheduler re-sync error", e);
		}
	}

	/**
	 * Reloads the configuration after a restart, when a reload ran during that restart: it only changed
	 * the outgoing context. Without such a reload, nothing is read again: a template whose output changes
	 * each time could otherwise restart the agent endlessly.
	 */
	private void reloadAgainIfNeeded() {
		if (agentContextHolder.isReloaded()) {
			log.info("The configuration was reloaded during the restart; reloading it on the new context.");
			reload();
		}
	}

	/**
	 * Re-evaluates a single template on demand and applies the resulting configuration changes.
	 * <p>
	 * This is the manual counterpart of a cron firing, and runs through the very same path: it works
	 * whether or not the template declares a {@code $schedule.cron(...)}, so a user can refresh a
	 * template's data whenever they want. Only the targeted template is re-run; the configuration of
	 * every other one is reused as it stands, and the reload is skipped altogether when the template
	 * produced the same result as before.
	 * </p>
	 *
	 * @param fileName name of the template file, relative to the configuration directory
	 * @return what the re-evaluation ended up doing
	 * @throws IllegalStateException when the agent context or the scheduler is unavailable
	 * @throws IllegalArgumentException when no provider handles the given file
	 */
	public ReEvaluationOutcome reevaluateTemplate(final String fileName) {
		final AgentContext currentContext = agentContextHolder.getAgentContext();
		if (currentContext == null || currentContext.getExtensionManager() == null) {
			throw new IllegalStateException("The agent context is not available yet.");
		}

		final String reEvaluationId = currentContext.getConfigDirectory().resolve(fileName).toAbsolutePath().toString();

		final IConfigurationProvider provider = currentContext.getExtensionManager()
			.getConfigurationProviderExtensions()
			.stream()
			.filter(candidate -> candidate.getFileExtensions().stream().anyMatch(fileName.toLowerCase(Locale.ROOT)::endsWith))
			.findFirst()
			.orElseThrow(() -> new IllegalArgumentException("No configuration provider handles '" + fileName + "'."));

		final ProgrammableReEvaluationScheduler currentScheduler = scheduler;
		if (currentScheduler == null) {
			throw new IllegalStateException("The re-evaluation scheduler is not available yet.");
		}

		log.info("Manual re-evaluation of '{}' requested.", fileName);

		// Delegate to the scheduler rather than reloading here: a cron firing and a manual request then
		// share the same change detection, the same baseline and the same lock, so the two can never
		// interleave and neither leaves the other's change detection stale.
		return currentScheduler.reevaluateNow(provider, reEvaluationId);
	}

	/**
	 * Reloads the whole configuration on demand, re-running <b>every</b> configuration source rather
	 * than a single template, and applies the differences.
	 *
	 * @return what the reload did: nothing to apply, resource changes applied in place, or a restart
	 *         requested (which then runs in the background)
	 * @throws IllegalStateException    when the agent context is unavailable
	 * @throws ReloadFailedException when the configuration could not be rebuilt or applied
	 */
	public ReloadResult reloadConfiguration() {
		if (agentContextHolder.getAgentContext() == null) {
			throw new IllegalStateException("The agent context is not available yet.");
		}
		log.info("Manual configuration reload requested.");
		try {
			return reload();
		} catch (Exception e) {
			log.error("Manual configuration reload failed: {}", e.getMessage());
			log.debug("Manual configuration reload error:", e);
			throw new ReloadFailedException(e);
		}
	}

	/**
	 * Thrown when a requested reload could not be carried out, so the caller can report a failure
	 * instead of a success.
	 */
	public static class ReloadFailedException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		/**
		 * Creates the exception.
		 *
		 * @param cause what made the reload fail
		 */
		public ReloadFailedException(final Throwable cause) {
			super(cause);
		}
	}

	/**
	 * Rebuilds the configuration and applies the differences. Invoked by the scheduler after a
	 * re-evaluation changed a template's output, and by the manual entry points above.
	 * <p>
	 * A failure is thrown, not only logged: the scheduler relies on it to keep its baseline behind and
	 * retry on the next firing, and the reload endpoint relies on it to report the failure.
	 * </p>
	 *
	 * @return what the reload concluded
	 * @throws IllegalStateException when the agent context is unavailable
	 */
	ReloadResult reload() {
		final AgentContext currentContext = agentContextHolder.getAgentContextToReload();
		if (currentContext == null) {
			throw new IllegalStateException("The agent context is not available.");
		}
		final String configDirectory = currentContext.getConfigDirectory().toString();
		final ExtensionManager extensionManager = currentContext.getExtensionManager();

		return ConfigurationReloadService.builder()
			.withRunningAgentContext(currentContext)
			.withComparisonContextSupplier(() -> buildContext(configDirectory, extensionManager))
			.withRestartContextSupplier(restartContextSupplier(configDirectory, extensionManager))
			.withRestartRequester(reloadedContextSupplier -> {
				// A queued restart will read this change too, and it may load the extensions again: keep it
				if (!agentLifecycleService.isRestartQueued()) {
					agentLifecycleService.restartAsync(reloadedContextSupplier);
				}
				return true;
			})
			// A resource-level reload does not rebuild the AgentContext, so nothing else will pick up
			// the changed resources, nor the schedule a newly added template declares.
			.withAfterLocalChanges(() -> {
				agentContextHolder.republish(currentContext);
				rediscoverSchedules();
			})
			.build()
			.reload();
	}

	/**
	 * Tells whether a restart of the agent is still running, so the scheduler does not request the same
	 * restart again while it runs.
	 *
	 * @return {@code true} while a restart is in progress
	 */
	private boolean isRestartPending() {
		final RestartStatus status = agentLifecycleService.getRestartStatus();
		return status != null && status.getState() == RestartStatus.State.IN_PROGRESS;
	}

	/**
	 * Re-runs the scheduler's discovery, if it is up, after resource-level changes were applied.
	 */
	private void rediscoverSchedules() {
		final ProgrammableReEvaluationScheduler currentScheduler = scheduler;
		if (currentScheduler != null) {
			currentScheduler.rediscoverNewRegistrations();
		}
	}

	/**
	 * Builds the supplier that serves a full restart, carrying over the fragment-reuse scope this
	 * reload runs in, if any.
	 * <p>
	 * A reload started by a re-evaluation runs inside
	 * {@link IConfigurationProvider#runReusingCachedFragments(Runnable)}: the targeted template was
	 * re-rendered, every other one is served from its cache. That scope belongs to this thread and
	 * ends when this method's caller returns, while the restart context is built later, on the
	 * lifecycle service's own thread. Captured here, the scope applies there too, so the restart
	 * installs the configuration the diff was made on rather than re-running every data source again
	 * &mdash; which could install something different, or drop a template whose source just failed.
	 * </p>
	 * <p>
	 * Outside such a scope (a manual reload of the whole configuration, for instance) every provider
	 * returns the supplier untouched and the restart rebuilds everything, as it should.
	 * </p>
	 * <p>
	 * A restart that ran in between may have loaded the extensions again. The given manager, with the
	 * scope tied to it, is then about to be closed: the context is built with the active manager.
	 * </p>
	 *
	 * @param configDirectory  the configuration directory the context is built from
	 * @param extensionManager the extension manager of the context being reloaded
	 * @return the supplier handed to the lifecycle service
	 */
	private Supplier<AgentContext> restartContextSupplier(
		final String configDirectory,
		final ExtensionManager extensionManager
	) {
		Supplier<AgentContext> supplier = () -> buildContext(configDirectory, extensionManager);
		final List<IConfigurationProvider> providers = extensionManager.getConfigurationProviderExtensions();
		if (providers != null) {
			for (final IConfigurationProvider provider : providers) {
				supplier = provider.captureCachedFragmentsScope(supplier);
			}
		}
		final Supplier<AgentContext> sameManagerSupplier = supplier;
		return () -> {
			final ExtensionManager activeManager = agentContextHolder.getAgentContext().getExtensionManager();
			return activeManager == extensionManager
				? sameManagerSupplier.get()
				: buildContext(configDirectory, activeManager);
		};
	}

	/**
	 * Builds the {@link AgentContext} served to a full restart. Invoked lazily, on the restart thread,
	 * and only when the queued restart actually runs. The checked exception the constructor declares
	 * is wrapped, since the lifecycle service consumes a plain supplier and records the failure.
	 *
	 * @param configDirectory  the configuration directory the context is built from
	 * @param extensionManager the extension manager carried into the new context
	 * @return the newly built context
	 */
	private static AgentContext buildContext(final String configDirectory, final ExtensionManager extensionManager) {
		try {
			return new AgentContext(configDirectory, extensionManager);
		} catch (Exception e) {
			throw new IllegalStateException("Failed to build the reloaded AgentContext: " + e.getMessage(), e);
		}
	}

	/**
	 * Stops the scheduler and shuts down its thread pool when the application shuts down.
	 */
	@PreDestroy
	public synchronized void stop() {
		if (scheduler != null) {
			scheduler.stop();
			scheduler = null;
		}
		if (taskScheduler != null) {
			taskScheduler.shutdown();
			taskScheduler = null;
		}
	}
}
