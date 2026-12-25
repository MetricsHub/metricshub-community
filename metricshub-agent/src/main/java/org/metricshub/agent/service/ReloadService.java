package org.metricshub.agent.service;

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

import static org.metricshub.agent.helper.ConfigHelper.TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY;
import static org.metricshub.agent.service.scheduling.ResourceGroupScheduling.METRICSHUB_RESOURCE_GROUP_KEY_FORMAT;
import static org.metricshub.agent.service.scheduling.ResourceScheduling.METRICSHUB_RESOURCE_KEY_FORMAT;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.function.IntSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.config.ResourceConfig;
import org.metricshub.agent.config.ResourceGroupConfig;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * Handles the reload process of the running agent by comparing the current and reloaded configurations.
 * <p>
 * Applies changes dynamically when possible (e.g., resource additions/removals/updates) and reports back
 * to the caller when a full agent restart is required (via {@link ReloadResult#GLOBAL_RESTART_REQUIRED}).
 * </p>
 * <p>
 * <b>Note:</b> unlike previous versions, {@link #reload()} no longer performs a full agent restart itself on
 * global configuration changes. It only detects them and returns {@link ReloadResult#GLOBAL_RESTART_REQUIRED};
 * the caller must route through {@code AgentLifecycleService.restartAsync(...)} to actually swap the context.
 * This makes the two restart triggers (config-file edit and API call) share the same concurrency guard,
 * status tracking and old-context disposal path. Actions that previously ran after a global restart
 * (formerly the {@code afterGlobalRestartCallback}) must now be registered through
 * {@code AgentLifecycleService.addPostRestartHook(...)}.
 * </p>
 */
@Data
@Slf4j
@Builder(setterPrefix = "with")
public class ReloadService {

	/**
	 * Outcome of a {@link ReloadService#reload()} invocation.
	 */
	public enum ReloadResult {
		/** The old and new configurations were identical; nothing was changed. */
		NO_CHANGE,
		/** Only resource-level differences were detected and applied in place on the running context. */
		LOCAL_ONLY,
		/**
		 * Global configuration differences were detected. The caller must perform a full agent restart
		 * (typically via {@code AgentLifecycleService.restartAsync(...)}) using the reloaded context.
		 */
		GLOBAL_RESTART_REQUIRED
	}

	private static final int UNLIMITED_RESOURCE_QUOTA = -1;

	/**
	 * The running Agent context
	 */
	private AgentContext runningAgentContext;

	/**
	 * The Agent Context that have been created after that the configuration file(s) have been modified.
	 */
	private AgentContext reloadedAgentContext;

	/**
	 * Callback to execute before restarting the agent
	 */
	@Builder.Default
	private Runnable beforeRestartCallback = () -> {};

	/**
	 * Callback to execute before scheduling resources
	 */
	@Builder.Default
	private Runnable beforeResourcesUpdateCallback = () -> {};

	/**
	 * Int Supplier to store and retrieve the maximum number of resources to monitor
	 */
	@Builder.Default
	private IntSupplier resourceQuotaSupplier = () -> UNLIMITED_RESOURCE_QUOTA;

	/**
	 * Reloads the running agent context by comparing it with the reloaded configuration.
	 * <p>
	 * On resource-level changes only, the changes are applied in place on the running context and
	 * {@link ReloadResult#LOCAL_ONLY} is returned. On global configuration changes, this method does
	 * <b>not</b> restart the agent itself: it simply returns
	 * {@link ReloadResult#GLOBAL_RESTART_REQUIRED}, leaving the caller responsible for scheduling
	 * a full restart through the lifecycle service.
	 * </p>
	 * <p>
	 * One reload at a time, whoever starts it. The running context is read by other threads meanwhile.
	 * {@link ConfigurationReloadService} also reads the configuration files under the same lock: prefer it, so that an
	 * older configuration is never applied over a newer one.
	 * </p>
	 *
	 * @return the {@link ReloadResult} describing what happened
	 */
	public ReloadResult reload() {
		synchronized (ConfigurationReloadService.RELOAD_LOCK) {
			return reloadExclusively();
		}
	}

	/**
	 * Performs the reload. Called with {@link ConfigurationReloadService#RELOAD_LOCK} held.
	 *
	 * @return the {@link ReloadResult} describing what happened
	 */
	private ReloadResult reloadExclusively() {
		log.info("Reloading the Agent Context...");

		// No changes have been made to Agent Context
		if (runningAgentContext.getAgentConfig().equals(reloadedAgentContext.getAgentConfig())) {
			return ReloadResult.NO_CHANGE;
		}

		// Execute the callback
		beforeRestartCallback.run();

		// Compare global configurations
		if (globalConfigurationHasChanged(runningAgentContext.getAgentConfig(), reloadedAgentContext.getAgentConfig())) {
			log.info("Global configuration has changed. A full agent restart is required.");
			// Delegate the full restart to the caller (typically AgentLifecycleService.restartAsync)
			// so both restart triggers (file edit + API call) share the same concurrency guard,
			// status tracking and old-context disposal path.
			return ReloadResult.GLOBAL_RESTART_REQUIRED;
		}

		// Execute the restart callback
		beforeResourcesUpdateCallback.run();

		// Create a map that will be used to schedule new resources
		final Map<String, Map<String, ResourceConfig>> resourcesToSchedule = new HashMap<>();

		final AgentConfig runningConfig = runningAgentContext.getAgentConfig();

		// Compare top level resources
		log.info("Comparing and applying changes to top-level resources...");

		// Other threads read the running configuration: a copy is modified, then published
		final Map<String, ResourceConfig> resources = new LinkedHashMap<>(runningConfig.getResources());
		resourcesToSchedule.put(
			TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY,
			compareResources(
				TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY,
				resources,
				reloadedAgentContext.getAgentConfig().getResources()
			)
		);
		runningConfig.setResources(resources);

		// Compare Resource Groups
		log.info("Comparing and applying changes to resource groups...");
		final Map<String, ResourceGroupConfig> resourceGroups = new LinkedHashMap<>(runningConfig.getResourceGroups());
		resourcesToSchedule.putAll(
			compareResourceGroups(resourceGroups, reloadedAgentContext.getAgentConfig().getResourceGroups())
		);
		runningConfig.setResourceGroups(resourceGroups);

		// Schedule the additional resources
		scheduleResources(resourcesToSchedule, resourceQuotaSupplier.getAsInt());

		return ReloadResult.LOCAL_ONLY;
	}

	/**
	 * Checks whether the global agent configuration has changed between the current and reloaded context.
	 * <p>
	 * If any of the high-level settings (like timeouts, directories, filters, etc.) differ, this method returns {@code true}.
	 * </p>
	 *
	 * @param runningConf current agent configuration
	 * @param newConf reloaded agent configuration
	 * @return {@code true} if global settings have changed, otherwise {@code false}
	 */
	public boolean globalConfigurationHasChanged(final AgentConfig runningConf, final AgentConfig newConf) {
		return (runningConf.getJobPoolSize() != newConf.getJobPoolSize() ||
			!Objects.equals(runningConf.getLoggerLevel(), newConf.getLoggerLevel()) ||
			!Objects.equals(runningConf.getOutputDirectory(), newConf.getOutputDirectory()) ||
			runningConf.getCollectPeriod() != newConf.getCollectPeriod() ||
			runningConf.getDiscoveryCycle() != newConf.getDiscoveryCycle() ||
			!Objects.equals(runningConf.getAlertingSystemConfig(), newConf.getAlertingSystemConfig()) ||
			runningConf.isSequential() != newConf.isSequential() ||
			runningConf.isEnableSelfMonitoring() != newConf.isEnableSelfMonitoring() ||
			runningConf.isLogFileSourceDetails() != newConf.isLogFileSourceDetails() ||
			runningConf.isResolveHostnameToFqdn() != newConf.isResolveHostnameToFqdn() ||
			!Objects.equals(runningConf.getMonitorFilters(), newConf.getMonitorFilters()) ||
			runningConf.getJobTimeout() != newConf.getJobTimeout() ||
			runningConf.getClockOffsetPeriod() != newConf.getClockOffsetPeriod() ||
			!Objects.equals(runningConf.getOtelCollector(), newConf.getOtelCollector()) ||
			!Objects.equals(runningConf.getOtelDestinations(), newConf.getOtelDestinations()) ||
			!Objects.equals(runningConf.getAttributes(), newConf.getAttributes()) ||
			!Objects.equals(runningConf.getMetrics(), newConf.getMetrics()) ||
			!Objects.equals(runningConf.getStateSetCompression(), newConf.getStateSetCompression()) ||
			!Objects.equals(runningConf.getPatchDirectory(), newConf.getPatchDirectory()) ||
			!Objects.equals(runningConf.getCentral(), newConf.getCentral()));
	}

	/**
	 * Compares the current set of running resources with a newly loaded set of resources for a given resource group,
	 * and determines the changes that need to be applied. This includes detecting resources that were added, updated,
	 * or removed, and updating the scheduling service accordingly.
	 * <p>
	 * - Resources present in {@code runningResources} but missing in {@code newResources} are stopped and removed.<br>
	 * - Resources present in {@code newResources} but missing in {@code runningResources} are added and scheduled.<br>
	 * - Resources present in both but with differences are updated and rescheduled.
	 * </p>
	 *
	 * @param resourceGroupKey the unique key identifying the resource group (or the top-level group)
	 * @param runningResources the map of currently running resource configurations (mutable and updated by this method)
	 * @param newResources     the map of newly loaded resource configurations
	 * @return a map of resources that need to be (re)scheduled, where the key is the resource ID and the value is the updated {@link ResourceConfig}
	 */
	public Map<String, ResourceConfig> compareResources(
		final String resourceGroupKey,
		final Map<String, ResourceConfig> runningResources,
		final Map<String, ResourceConfig> newResources
	) {
		final Set<String> allResources = Stream.concat(runningResources.keySet().stream(), newResources.keySet().stream())
			.collect(Collectors.toSet());

		// Creating the map that will contain all the resources to schedule
		final Map<String, ResourceConfig> resourcesToSchedule = new HashMap<>();

		for (final String resourceKey : allResources) {
			if (!newResources.containsKey(resourceKey)) {
				// Resource removed
				log.info("Resource '{}' removed from group '{}'. Stopping and cleaning up...", resourceKey, resourceGroupKey);

				// Remove the resource configuration
				runningResources.remove(resourceKey);

				// Stop the resource schedule and delete the its Telemetry Manager
				removeResourceFromTaskSchedulingService(
					resourceGroupKey,
					resourceKey,
					METRICSHUB_RESOURCE_KEY_FORMAT.formatted(resourceGroupKey, resourceKey)
				);
			} else if (!runningResources.containsKey(resourceKey)) {
				// Resource added
				log.info("New resource '{}' detected in group '{}'. Scheduling...", resourceKey, resourceGroupKey);

				// Add the resource configuration
				runningResources.put(resourceKey, newResources.get(resourceKey));

				// Add the resource to the scheduling map
				resourcesToSchedule.put(resourceKey, newResources.get(resourceKey));
			} else {
				final ResourceConfig runningResource = runningResources.get(resourceKey);
				final ResourceConfig newResource = newResources.get(resourceKey);

				if (!Objects.equals(runningResource, newResource)) {
					// Resource modified
					log.info("Resource '{}' in group '{}' has changed. Updating...", resourceKey, resourceGroupKey);

					// Update the resource configuration
					runningResources.put(resourceKey, newResource);

					carryOverSourceCursors(resourceGroupKey, resourceKey);

					// Stop the resource schedule. Its Telemetry Manager is replaced when the resource is scheduled again:
					// the host is still found meanwhile
					cancelResourceSchedule(METRICSHUB_RESOURCE_KEY_FORMAT.formatted(resourceGroupKey, resourceKey));

					// Add the resource to the scheduling map
					resourcesToSchedule.put(resourceKey, newResource);
				}
			}
		}
		return resourcesToSchedule;
	}

	/**
	 * Carries the cursors of the incremental sources (eventLog, ipmiSel, readFile with <code>log: true</code>) of a
	 * modified resource over to its new {@link TelemetryManager} when it still polls the same hosts: the new one would
	 * start at the end of each log, losing the entries added since the last poll. A cursor never moves to another host
	 * (the hostname of the resource or of a protocol changed, or a protocol was added or removed, which may change the
	 * protocol a source uses): it would read that host's whole log as new entries.
	 *
	 * @param resourceGroupKey the key of the resource group of the resource
	 * @param resourceKey      the key of the modified resource
	 */
	void carryOverSourceCursors(final String resourceGroupKey, final String resourceKey) {
		final TelemetryManager previous = findTelemetryManager(runningAgentContext, resourceGroupKey, resourceKey);
		final TelemetryManager next = findTelemetryManager(reloadedAgentContext, resourceGroupKey, resourceKey);
		if (previous == null || next == null || !sameHosts(previous, next)) {
			return;
		}
		previous.getHostProperties()
			.getConnectorNamespaces()
			.forEach(
				(connectorId, namespace) -> next.getHostProperties()
					.getConnectorNamespace(connectorId)
					.carryOverSourceCursors(namespace)
			);
	}

	/**
	 * Whether two telemetry managers of a resource poll the same hosts: the same hostname, the same protocols, and the
	 * same hostname for each of them. A protocol added or removed may move a source to another protocol, and so to
	 * another host (a file source then reads through WinRM instead of SSH, for one).
	 *
	 * @param previous the telemetry manager before the reload
	 * @param next     the telemetry manager after the reload
	 * @return {@code true} when no source would reach another host
	 */
	private static boolean sameHosts(final TelemetryManager previous, final TelemetryManager next) {
		return Objects.equals(previous.getHostname(), next.getHostname()) && hosts(previous).equals(hosts(next));
	}

	/**
	 * The hostname of each protocol of a telemetry manager (its hostname when the protocol has none).
	 *
	 * @param telemetryManager the telemetry manager
	 * @return the hostnames by protocol
	 */
	private static Map<Class<? extends IConfiguration>, String> hosts(final TelemetryManager telemetryManager) {
		// A HashMap: a hostname may be null
		final Map<Class<? extends IConfiguration>, String> hosts = new HashMap<>();
		telemetryManager.getHostConfiguration()
			.getConfigurations()
			.keySet()
			.forEach(type -> hosts.put(type, telemetryManager.getHostname(List.of(type))));
		return hosts;
	}

	/**
	 * The telemetry manager of a resource in the given agent context.
	 *
	 * @return the telemetry manager, null if none
	 */
	private static TelemetryManager findTelemetryManager(
		final AgentContext agentContext,
		final String resourceGroupKey,
		final String resourceKey
	) {
		return Optional.ofNullable(agentContext)
			.map(AgentContext::getTaskSchedulingService)
			.map(service -> service.getTelemetryManagers())
			.map(groups -> groups.get(resourceGroupKey))
			.map(resources -> resources.get(resourceKey))
			.orElse(null);
	}

	/**
	 * Compares the current set of running resource groups with a newly loaded set of resource groups,
	 * and determines the changes that need to be applied. Each resource group is processed independently,
	 * and the necessary additions, removals, or updates are applied to the running context.
	 *
	 * @param runningResourceGroups the current resource groups in the running context (mutable and updated by this method)
	 * @param newResourceGroups     the newly loaded resource groups to compare against
	 * @return a map where each key is a resource group ID, and the value is a map of resources within that group
	 *         that need to be (re)scheduled
	 */
	public Map<String, Map<String, ResourceConfig>> compareResourceGroups(
		final Map<String, ResourceGroupConfig> runningResourceGroups,
		final Map<String, ResourceGroupConfig> newResourceGroups
	) {
		final Set<String> allResourceGroups = Stream.concat(
			runningResourceGroups.keySet().stream(),
			newResourceGroups.keySet().stream()
		).collect(Collectors.toSet());

		// Create a map of resources to schedule
		final Map<String, Map<String, ResourceConfig>> resourcesToSchedule = new HashMap<>();

		for (final String resourceGroupKey : allResourceGroups) {
			final ResourceGroupConfig runningGroup = runningResourceGroups.get(resourceGroupKey);
			final ResourceGroupConfig newGroup = newResourceGroups.get(resourceGroupKey);

			if (newGroup == null) {
				// Handle removed group
				runningResourceGroups.remove(resourceGroupKey);
				handleRemovedGroup(resourceGroupKey, runningGroup);
			} else if (runningGroup == null) {
				// Handle added group
				log.info("The Resource Group '{}' is added to the configuration.", resourceGroupKey);
				runningResourceGroups.put(resourceGroupKey, newGroup);

				// Add all the resource group resources to the scheduling map
				resourcesToSchedule.put(resourceGroupKey, newGroup.getResources());
			} else if (resourceGroupGlobalConfigHasChanged(runningGroup, newGroup)) {
				// Handle global configuration changed
				// Update all the resource group configurations
				// Cancel then remove all the related schedules and telemetry managers
				runningResourceGroups.put(resourceGroupKey, newGroup);
				handleModifiedGroup(resourceGroupKey, runningGroup, newGroup);

				// Add all the resource group resources to the scheduling map
				resourcesToSchedule.put(resourceGroupKey, newGroup.getResources());
			} else {
				// Compare resources when group exists in both and hasn't globally changed
				final Map<String, ResourceConfig> resources = new LinkedHashMap<>(runningGroup.getResources());
				resourcesToSchedule.put(
					resourceGroupKey,
					compareResources(resourceGroupKey, resources, newGroup.getResources())
				);
				runningGroup.setResources(resources);
			}
		}

		return resourcesToSchedule;
	}

	/**
	 * Handles the removal of a resource group from the running agent context.
	 * <p>
	 * This method performs the following actions:
	 * <ul>
	 *   <li>Cancels and removes the resource group-level schedule (if any).</li>
	 *   <li>Stops and removes all scheduled resources within the group and their associated telemetry managers.</li>
	 *   <li>Removes the telemetry manager entry for the resource group itself.</li>
	 * </ul>
	 * </p>
	 *
	 * @param resourceGroupKey    the unique identifier of the resource group to remove
	 * @param resourceGroupConfig the configuration of the resource group being removed
	 */
	private void handleRemovedGroup(String resourceGroupKey, ResourceGroupConfig resourceGroupConfig) {
		log.info("The Resource Group '{}' is removed from the configuration.", resourceGroupKey);

		// cancel and remove the resource group schedule
		Optional.ofNullable(
			runningAgentContext.getTaskSchedulingService()
				.getSchedules()
				.remove(METRICSHUB_RESOURCE_GROUP_KEY_FORMAT.formatted(resourceGroupKey))
		).ifPresent(s -> s.cancel(true));

		// remove all the resource group resources from the task scheduling service
		resourceGroupConfig.getResources()
			.keySet()
			.forEach(
				resourceKey -> removeResourceFromTaskSchedulingService(
					resourceGroupKey,
					resourceKey,
					METRICSHUB_RESOURCE_KEY_FORMAT.formatted(resourceGroupKey, resourceKey)
				)
			);

		// Remove the resource group telemetry managers
		runningAgentContext.getTaskSchedulingService().getTelemetryManagers().remove(resourceGroupKey);
	}

	/**
	 * Handles global configuration changes for an existing resource group.
	 * <p>
	 * This method restarts the specified resource group by:
	 * <ul>
	 *   <li>Cancelling and removing the resource group-level schedule.</li>
	 *   <li>Removing all individual resource schedules associated with the old group.</li>
	 *   <li>Removing the telemetry managers of the resources the updated group does not have. The other ones are replaced
	 *   when the resources are scheduled again: the hosts are still found meanwhile.</li>
	 * </ul>
	 * After this method, the updated group will be ready to be rescheduled.
	 * </p>
	 *
	 * @param resourceGroupKey the unique identifier of the resource group being updated
	 * @param oldGroup         the previous configuration of the resource group
	 * @param newGroup         the updated configuration of the resource group
	 */
	private void handleModifiedGroup(
		String resourceGroupKey,
		ResourceGroupConfig oldGroup,
		ResourceGroupConfig newGroup
	) {
		log.info("Resource Group '{}' has global configuration changes. Restarting group...", resourceGroupKey);

		// cancel and remove the resource group schedule
		final String resourceGroupSchedulingName = METRICSHUB_RESOURCE_GROUP_KEY_FORMAT.formatted(resourceGroupKey);
		Optional.ofNullable(
			runningAgentContext.getTaskSchedulingService().getSchedules().remove(resourceGroupSchedulingName)
		).ifPresent(s -> {
			s.cancel(true);
			log.info("Stopping and removing scheduled resource group '{}'.", resourceGroupSchedulingName);
		});

		// Stop all the resource group resources
		oldGroup.getResources().keySet().forEach(resourceKey -> {
			cancelResourceSchedule(METRICSHUB_RESOURCE_KEY_FORMAT.formatted(resourceGroupKey, resourceKey));
			if (!newGroup.getResources().containsKey(resourceKey)) {
				removeTelemetryManager(resourceGroupKey, resourceKey);
			}
		});
	}

	/**
	 * Determines if the global configuration of a resource group has changed between
	 * the running and newly loaded configurations.
	 * <p>
	 * This method compares global-level settings of the resource group such as logging level,
	 * output directory, collection intervals, filters, attributes, and other metadata.
	 * Any difference in these fields indicates that the group requires a restart.
	 * </p>
	 *
	 * @param runningResourceGroupConfig the current (running) resource group configuration
	 * @param newResourceGroupConfig     the newly loaded resource group configuration
	 * @return {@code true} if any global settings differ, otherwise {@code false}
	 */
	public boolean resourceGroupGlobalConfigHasChanged(
		final ResourceGroupConfig runningResourceGroupConfig,
		final ResourceGroupConfig newResourceGroupConfig
	) {
		return (!Objects.equals(runningResourceGroupConfig.getLoggerLevel(), newResourceGroupConfig.getLoggerLevel()) ||
			!Objects.equals(runningResourceGroupConfig.getOutputDirectory(), newResourceGroupConfig.getOutputDirectory()) ||
			!Objects.equals(runningResourceGroupConfig.getCollectPeriod(), newResourceGroupConfig.getCollectPeriod()) ||
			!Objects.equals(runningResourceGroupConfig.getDiscoveryCycle(), newResourceGroupConfig.getDiscoveryCycle()) ||
			!Objects.equals(
				runningResourceGroupConfig.getAlertingSystemConfig(),
				newResourceGroupConfig.getAlertingSystemConfig()
			) ||
			!Objects.equals(runningResourceGroupConfig.getSequential(), newResourceGroupConfig.getSequential()) ||
			!Objects.equals(
				runningResourceGroupConfig.getEnableSelfMonitoring(),
				newResourceGroupConfig.getEnableSelfMonitoring()
			) ||
			!Objects.equals(
				runningResourceGroupConfig.getLogFileSourceDetails(),
				newResourceGroupConfig.getLogFileSourceDetails()
			) ||
			!Objects.equals(
				runningResourceGroupConfig.getResolveHostnameToFqdn(),
				newResourceGroupConfig.getResolveHostnameToFqdn()
			) ||
			!Objects.equals(runningResourceGroupConfig.getMonitorFilters(), newResourceGroupConfig.getMonitorFilters()) ||
			!Objects.equals(runningResourceGroupConfig.getJobTimeout(), newResourceGroupConfig.getJobTimeout()) ||
			!Objects.equals(
				runningResourceGroupConfig.getClockOffsetPeriod(),
				newResourceGroupConfig.getClockOffsetPeriod()
			) ||
			!Objects.equals(runningResourceGroupConfig.getAttributes(), newResourceGroupConfig.getAttributes()) ||
			!Objects.equals(runningResourceGroupConfig.getMetrics(), newResourceGroupConfig.getMetrics()) ||
			!Objects.equals(
				runningResourceGroupConfig.getStateSetCompression(),
				newResourceGroupConfig.getStateSetCompression()
			));
	}

	/**
	 * Adds or updates the {@link TelemetryManager} instance for a specific resource in the
	 * running agent context, using the telemetry manager from the reloaded agent context.
	 * <p>
	 * If the resource group does not exist in the current telemetry structure,
	 * it is initialized before adding the resource's telemetry manager. A resource with an invalid
	 * configuration has none: it is left out, as it is at startup.
	 * </p>
	 *
	 * @param resourceGroupKey the key identifying the resource group the resource belongs to
	 * @param resourceKey      the unique key of the resource whose telemetry manager is to be added or updated
	 */
	public void addOrUpdateTelemetryManagerInTaskSchedulingService(
		final String resourceGroupKey,
		final String resourceKey
	) {
		final TelemetryManager telemetryManager = findTelemetryManager(reloadedAgentContext, resourceGroupKey, resourceKey);
		if (telemetryManager == null) {
			removeTelemetryManager(resourceGroupKey, resourceKey);
			return;
		}

		// Add the TelemetryManager to the resource
		runningAgentContext.getTaskSchedulingService()
			.getTelemetryManagers()
			.computeIfAbsent(resourceGroupKey, _ -> new ConcurrentHashMap<>())
			.put(resourceKey, telemetryManager);
	}

	/**
	 * Stops and removes a scheduled resource along with its associated {@link TelemetryManager}.
	 * <p>
	 * This method cancels the resource's scheduled task (if present) and removes it from
	 * the schedules map. It also removes the resource's telemetry manager from the
	 * {@link TaskSchedulingService}. If the resource group has no remaining telemetry managers,
	 * the group itself is removed from the telemetry map.
	 * </p>
	 *
	 * @param resourceGroupKey       the key identifying the resource group the resource belongs to
	 * @param resourceKey            the unique identifier of the resource to remove
	 * @param resourceSchedulingName the full internal name used to schedule the resource
	 */
	public void removeResourceFromTaskSchedulingService(
		final String resourceGroupKey,
		final String resourceKey,
		final String resourceSchedulingName
	) {
		cancelResourceSchedule(resourceSchedulingName);
		removeTelemetryManager(resourceGroupKey, resourceKey);
	}

	/**
	 * Stops and removes the schedule of a resource, if any.
	 *
	 * @param resourceSchedulingName the full internal name used to schedule the resource
	 */
	private void cancelResourceSchedule(final String resourceSchedulingName) {
		// Get the resource schedule and stop it on the running agent.
		final Map<String, ScheduledFuture<?>> schedules = runningAgentContext.getTaskSchedulingService().getSchedules();

		// retrieve the resource schedule
		final ScheduledFuture<?> resourceSchedule = schedules.get(resourceSchedulingName);

		if (resourceSchedule != null) {
			log.info("Stopping and removing scheduled resource '{}'.", resourceSchedulingName);
			resourceSchedule.cancel(true);
			// Remove the resource from the schedules map
			schedules.remove(resourceSchedulingName);
		} else {
			log.warn("Attempted to remove resource '{}', but it was not scheduled.", resourceSchedulingName);
		}
	}

	/**
	 * Removes the {@link TelemetryManager} of a resource, if any, and its resource group when it was the last one.
	 *
	 * @param resourceGroupKey the key identifying the resource group the resource belongs to
	 * @param resourceKey      the unique identifier of the resource
	 */
	private void removeTelemetryManager(final String resourceGroupKey, final String resourceKey) {
		// Remove Telemetry Manager from task scheduling service, if the map still exists
		runningAgentContext.getTaskSchedulingService()
			.getTelemetryManagers()
			.computeIfPresent(resourceGroupKey, (_, resourceMap) -> {
				resourceMap.remove(resourceKey);
				// Keep the group-level map unless empty
				return resourceMap.isEmpty() ? null : resourceMap;
			});
	}

	/**
	 * Schedules the given resources for monitoring, respecting the provided quota.
	 * <p>
	 * Each resource is either scheduled or, if the maximum number of allowed resources
	 * (quota) is reached, removed from the configuration. Resource groups with at least
	 * one scheduled resource are also scheduled, unless they already are.
	 * </p>
	 *
	 * @param resourcesToSchedule a map of resource group keys and their resources to schedule
	 * @param quota the maximum number of resources allowed; use {@link #UNLIMITED_RESOURCE_QUOTA} for no limit
	 */
	public void scheduleResources(
		final Map<String, Map<String, ResourceConfig>> resourcesToSchedule,
		final Integer quota
	) {
		// Calculate the number of Telemetry Managers in the task scheduling service. A modified resource still has its
		// previous one, and is counted when it is scheduled
		int currentQuota = 0;
		for (final var group : runningAgentContext.getTaskSchedulingService().getTelemetryManagers().entrySet()) {
			final Set<String> resourceKeys = new HashSet<>(group.getValue().keySet());
			resourceKeys.removeAll(resourcesToSchedule.getOrDefault(group.getKey(), Map.of()).keySet());
			currentQuota += resourceKeys.size();
		}

		// Store resources to delete later
		final Map<String, Set<String>> resourcesToRemove = new HashMap<>();

		// The set of resource groups that needs to be scheduled
		final Set<String> scheduledResourceGroups = new HashSet<>();

		for (Map.Entry<String, Map<String, ResourceConfig>> groupEntry : resourcesToSchedule.entrySet()) {
			// Loop over each group and delegate scheduling
			currentQuota = processResourceGroup(
				groupEntry.getKey(),
				groupEntry.getValue(),
				quota,
				currentQuota,
				resourcesToRemove,
				scheduledResourceGroups
			);
		}

		// Schedule resource groups. A group that still has its job keeps it: its own settings did not change
		final TaskSchedulingService runningService = runningAgentContext.getTaskSchedulingService();
		scheduledResourceGroups.stream()
			.filter(
				resourceGroupKey -> !runningService.getSchedules()
					.containsKey(METRICSHUB_RESOURCE_GROUP_KEY_FORMAT.formatted(resourceGroupKey))
			)
			.forEach(
				resourceGroupKey -> runningService.scheduleResourceGroup(
					resourceGroupKey,
					runningAgentContext.getAgentConfig().getResourceGroups().get(resourceGroupKey)
				)
			);

		// Now remove only the unscheduled resources
		final AgentConfig agentConfig = runningAgentContext.getAgentConfig();
		for (Map.Entry<String, Set<String>> entry : resourcesToRemove.entrySet()) {
			final String groupKey = entry.getKey();
			final Set<String> resourceKeys = entry.getValue();

			if (groupKey.equals(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY)) {
				agentConfig.setResources(without(agentConfig.getResources(), resourceKeys));
			} else {
				final ResourceGroupConfig group = agentConfig.getResourceGroups().get(groupKey);
				group.setResources(without(group.getResources(), resourceKeys));
			}
		}
	}

	/**
	 * A copy of the given resources without some of them: other threads may be reading the original.
	 *
	 * @param resources    the resources by key
	 * @param resourceKeys the keys to leave out
	 * @return the other resources, in the same order
	 */
	private static Map<String, ResourceConfig> without(
		final Map<String, ResourceConfig> resources,
		final Set<String> resourceKeys
	) {
		final Map<String, ResourceConfig> result = new LinkedHashMap<>(resources);
		result.keySet().removeAll(resourceKeys);
		return result;
	}

	/**
	 * Processes a single resource group by scheduling its resources or marking them for removal if the quota is exceeded.
	 * <p>
	 * Each resource in the group is evaluated:
	 * <ul>
	 *     <li>If the resource quota has not been reached (or quota is unlimited), the resource is scheduled, and the group's
	 *     key is added to {@code scheduledResourceGroups}.</li>
	 *     <li>If the resource quota is exceeded, the resource is marked for removal by adding it to {@code resourcesToRemove}.</li>
	 * </ul>
	 * </p>
	 *
	 * @param resourceGroupKey        the key identifying the resource group being processed
	 * @param resourceGroup           the resources belonging to the group to process
	 * @param quota                   the maximum number of resources allowed to be scheduled (use {@code UNLIMITED_RESOURCE_QUOTA} for unlimited)
	 * @param currentQuota            the current number of resources already scheduled
	 * @param resourcesToRemove       a map of resources that could not be scheduled (will be updated by this method)
	 * @param scheduledResourceGroups a set of resource groups that contain at least one successfully scheduled resource (will be updated by this method)
	 * @return the updated count of scheduled resources after processing the group
	 */
	private int processResourceGroup(
		final String resourceGroupKey,
		final Map<String, ResourceConfig> resourceGroup,
		final Integer quota,
		int currentQuota,
		final Map<String, Set<String>> resourcesToRemove,
		final Set<String> scheduledResourceGroups
	) {
		for (Map.Entry<String, ResourceConfig> resourceEntry : resourceGroup.entrySet()) {
			final String resourceKey = resourceEntry.getKey();
			final ResourceConfig resource = resourceEntry.getValue();

			// Schedule resource if the quota isn't exceeded
			if (quota == UNLIMITED_RESOURCE_QUOTA || currentQuota < quota) {
				// Scheduling the resource as the quota is respected
				// Schedule the resource and add its telemetry manager
				scheduleResource(resourceGroupKey, resourceKey, resource);

				// increment the current quota
				currentQuota++;

				// Add the resource group key to the resource group map to schedule
				if (!resourceGroupKey.equals(TOP_LEVEL_VIRTUAL_RESOURCE_GROUP_KEY)) {
					scheduledResourceGroups.add(resourceGroupKey);
				}
			} else {
				// Quota exceeded, deleting the resource configuration
				log.warn("Maximum number of resources '{}' reached. Deleting '{}' resource configuration", quota, resourceKey);

				// A modified resource still has its previous telemetry manager
				removeTelemetryManager(resourceGroupKey, resourceKey);

				// add the resource to the resourcesToRemove map.
				resourcesToRemove.computeIfAbsent(resourceGroupKey, _ -> new HashSet<>()).add(resourceKey);
			}
		}

		return currentQuota;
	}

	/**
	 * Schedules a single resource for monitoring and ensures its {@link TelemetryManager} is updated.
	 *
	 * This method performs two main tasks:
	 * <ul>
	 *     <li>Updates or adds the resource's telemetry manager in the task scheduling service.</li>
	 *     <li>Schedules the resource for periodic monitoring based on its configuration.</li>
	 * </ul>
	 *
	 * @param resourceGroupKey the key of the resource group the resource belongs to
	 * @param resourceKey      the unique identifier of the resource to schedule
	 * @param resourceConfig   the {@link ResourceConfig} containing the configuration for the resource
	 */
	public void scheduleResource(
		final String resourceGroupKey,
		final String resourceKey,
		final ResourceConfig resourceConfig
	) {
		// Add the Resource Telemetry Manager
		addOrUpdateTelemetryManagerInTaskSchedulingService(resourceGroupKey, resourceKey);

		// Schedule the Resource
		runningAgentContext.getTaskSchedulingService().scheduleResource(resourceGroupKey, resourceKey, resourceConfig);
	}
}
