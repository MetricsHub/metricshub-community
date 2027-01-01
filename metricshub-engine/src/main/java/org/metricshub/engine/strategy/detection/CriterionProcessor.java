package org.metricshub.engine.strategy.detection;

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

import static org.metricshub.engine.common.helpers.MetricsHubConstants.NEW_LINE;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.SUCCESSFUL_OS_DETECTION_MESSAGE;

import io.opentelemetry.instrumentation.annotations.SpanAttribute;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.helpers.LocalOsHandler;
import org.metricshub.engine.common.helpers.VersionHelper;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.criterion.CommandLineCriterion;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.identity.criterion.DeviceTypeCriterion;
import org.metricshub.engine.connector.model.identity.criterion.ProcessCriterion;
import org.metricshub.engine.connector.model.identity.criterion.ProductRequirementsCriterion;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.command.CommandRunner;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * Tests a detection criterion: the engine tests its own criteria (deviceType, process, productRequirements), and the
 * extensions test the others.
 */
@Slf4j
@Data
@NoArgsConstructor
public class CriterionProcessor {

	private static final String CONFIGURE_OS_TYPE_MESSAGE = "Configured OS type : ";
	private static final String DETECTED_OS_TYPE_MESSAGE = "Detected OS type : ";
	private static final String PROCESS_CRITERION_LOG_MESSAGE = "Hostname {} - Process Criterion, {}";

	private ClientsExecutor clientsExecutor;

	private ExtensionManager extensionManager;

	private TelemetryManager telemetryManager;

	private String connectorId;

	private boolean logMode;

	/**
	 * Constructor for the CriterionProcessor class.
	 *
	 * @param clientsExecutor  The ClientsExecutor instance.
	 * @param telemetryManager The TelemetryManager instance.
	 * @param connectorId      The connector ID.
	 * @param extensionManager The ExtensionManager instance.
	 * @param logMode          Whether logs should be emitted during criterion processing.
	 */
	public CriterionProcessor(
		final ClientsExecutor clientsExecutor,
		final TelemetryManager telemetryManager,
		final String connectorId,
		final ExtensionManager extensionManager,
		final boolean logMode
	) {
		this.clientsExecutor = clientsExecutor;
		this.telemetryManager = telemetryManager;
		this.connectorId = connectorId;
		this.extensionManager = extensionManager;
		this.logMode = logMode;
	}

	/**
	 * Process the given {@link DeviceTypeCriterion} and return the {@link CriterionTestResult}
	 *
	 * @param deviceTypeCriterion The DeviceTypeCriterion to process.
	 * @return New {@link CriterionTestResult} instance.
	 */
	private CriterionTestResult processDeviceType(final DeviceTypeCriterion deviceTypeCriterion) {
		final HostConfiguration hostConfiguration = telemetryManager.getHostConfiguration();

		// The declared type, or the types the host may be: the criterion passes when one of them passes it
		final Set<DeviceKind> hostTypes = hostConfiguration.getHostTypes();
		final String result = (hostConfiguration.getHostType() != null
			? CONFIGURE_OS_TYPE_MESSAGE
			: DETECTED_OS_TYPE_MESSAGE) + hostTypes.stream().map(DeviceKind::name).sorted().collect(Collectors.joining(", "));

		if (hostTypes.stream().noneMatch(hostType -> isDeviceKindIncluded(List.of(hostType), deviceTypeCriterion))) {
			return CriterionTestResult.builder()
				.message("Failed OS detection operation")
				.result(result)
				.success(false)
				.criterion(deviceTypeCriterion)
				.build();
		}

		return CriterionTestResult.builder()
			.message(SUCCESSFUL_OS_DETECTION_MESSAGE)
			.result(result)
			.success(true)
			.criterion(deviceTypeCriterion)
			.build();
	}

	/**
	 * Return true if the deviceKind in the deviceKindList is included in the DeviceTypeCriterion detection.
	 *
	 * @param deviceKindList      The list of DeviceKind values to check.
	 * @param deviceTypeCriterion The DeviceTypeCriterion for detection.
	 * @return True if the deviceKind in the deviceKindList is included; otherwise, false.
	 */
	public boolean isDeviceKindIncluded(
		final List<DeviceKind> deviceKindList,
		final DeviceTypeCriterion deviceTypeCriterion
	) {
		final Set<DeviceKind> keepOnly = deviceTypeCriterion.getKeep();
		final Set<DeviceKind> exclude = deviceTypeCriterion.getExclude();

		if (keepOnly != null && deviceKindList.stream().anyMatch(keepOnly::contains)) {
			return true;
		}

		if (exclude != null && deviceKindList.stream().anyMatch(exclude::contains)) {
			return false;
		}

		// If no osType is in KeepOnly or Exclude, then return true if KeepOnly is null or empty.
		return keepOnly == null || keepOnly.isEmpty();
	}

	/**
	 * Process the given {@link ProcessCriterion} through Client and return the {@link CriterionTestResult}
	 *
	 * @param processCriterion The {@link ProcessCriterion} to process.
	 * @return {@link CriterionTestResult} instance.
	 */
	private CriterionTestResult processProcess(final ProcessCriterion processCriterion) {
		final String hostname = telemetryManager.getHostname();

		if (processCriterion.getCommandLine().isEmpty()) {
			log.debug("Hostname {} - Process Criterion, Process Command Line is empty.", hostname);
			return CriterionTestResult.builder()
				.success(true)
				.message("Process presence check: No test will be performed.")
				.result(null)
				.criterion(processCriterion)
				.build();
		}

		if (!telemetryManager.getHostProperties().isLocalhost()) {
			log.debug("Hostname {} - Process criterion, not localhost.", hostname);
			return CriterionTestResult.builder()
				.success(true)
				.message("Process presence check: No test will be performed remotely.")
				.result(null)
				.criterion(processCriterion)
				.build();
		}

		final Optional<LocalOsHandler.ILocalOs> maybeLocalOS = LocalOsHandler.getOS();
		if (maybeLocalOS.isEmpty()) {
			log.debug("Hostname {} - Process criterion, unknown local OS.", hostname);
			return CriterionTestResult.builder()
				.success(true)
				.message("Process presence check: OS unknown, no test will be performed.")
				.result(null)
				.criterion(processCriterion)
				.build();
		}

		final LocalOsHandler.ILocalOs localOs = maybeLocalOS.get();
		final CriterionTestResult result = switch (localOs) {
			case LocalOsHandler.Windows _ -> processLocalWindowsProcess(processCriterion);
			case LocalOsHandler.Linux _ -> processLocalProcesses(processCriterion, listAllLinuxProcesses());
			default ->
				processSuccess(
					String.format("Process presence check: No tests will be performed for OS: %s.", localOs.getOsTag())
				);
		};

		if (result != null) {
			result.setCriterion(processCriterion);
			return result;
		} else {
			return CriterionTestResult.error(
				processCriterion,
				"Process presence check: No result returned by the criterion processor."
			);
		}
	}

	/**
	 * Tests a process criterion on the local Windows host, through the WMI extension.
	 *
	 * @param processCriterion The process criterion
	 * @return the result of the WMI extension, <code>null</code> when there is no WMI extension
	 */
	private CriterionTestResult processLocalWindowsProcess(final ProcessCriterion processCriterion) {
		if (extensionManager == null) {
			throw new IllegalStateException("The ExtensionManager cannot be null for Local Windows Process criterion check.");
		}
		return extensionManager.findExtensionByType("wmi")
			.map(extension -> extension.processCriterion(processCriterion, connectorId, telemetryManager, logMode))
			.orElse(null);
	}

	/**
	 * List all Linux processes.
	 *
	 * @return A list containing details of all Linux processes.
	 */
	static List<List<String>> listAllLinuxProcesses() {
		return ProcessHandle.allProcesses().map(CriterionProcessor::getProcessDetails).collect(Collectors.toList()); //NOSONAR
	}

	/**
	 * Get the "ps Command" output useful information: pid;comm;ruser;ppid;args
	 *
	 * @param processHandle The process
	 * @return the details of the process
	 */
	private static List<String> getProcessDetails(final ProcessHandle processHandle) {
		return List.of(
			String.valueOf(processHandle.pid()),
			processHandle.info().command().orElse(""),
			processHandle.info().user().orElse(""),
			processHandle.parent().map(ProcessHandle::pid).map(String::valueOf).orElse(""),
			processHandle.info().commandLine().orElse("")
		);
	}

	/**
	 * Tests a process criterion against the list of the running processes.
	 *
	 * @param processCriterion The process criterion
	 * @param processes        The running processes: pid;comm;ruser;ppid;args
	 * @return a success when a process matches the command line of the criterion, a failure otherwise
	 */
	private CriterionTestResult processLocalProcesses(
		final ProcessCriterion processCriterion,
		final List<List<String>> processes
	) {
		if (processes.stream().anyMatch(line -> line.get(1).matches(processCriterion.getCommandLine()))) {
			return processSuccess(
				String.format(
					"One or more currently running processes match the following regular expression:\n- " +
						"Regexp (should match with the command-line): %s",
					processCriterion.getCommandLine()
				)
			);
		}

		final String message = String.format(
			"""
				No currently running processes match the following regular expression:
				- Regexp (should match with the command-line): %s
				- Currently running process list:
				%s""",
			processCriterion.getCommandLine(),
			processes.stream()
				.map(line -> String.join(CriterionTestResult.RESULT_SEPARATOR, line))
				.collect(Collectors.joining(NEW_LINE))
		);
		log.error(PROCESS_CRITERION_LOG_MESSAGE, telemetryManager.getHostname(), message);
		return CriterionTestResult.builder().message(message).build();
	}

	/**
	 * Creates a successful result of a process criterion.
	 *
	 * @param message The message of the result
	 * @return the successful result
	 */
	private CriterionTestResult processSuccess(final String message) {
		log.debug(PROCESS_CRITERION_LOG_MESSAGE, telemetryManager.getHostname(), message);
		return CriterionTestResult.builder().success(true).message(message).build();
	}

	/**
	 * Process the given {@link ProductRequirementsCriterion} and return the {@link CriterionTestResult}.
	 *
	 * @param productRequirementsCriterion The {@link ProductRequirementsCriterion} to process.
	 * @return {@link CriterionTestResult} instance.
	 */
	private CriterionTestResult processProductRequirements(
		final ProductRequirementsCriterion productRequirementsCriterion
	) {
		// If there is no requirement, then no check is needed
		if (
			productRequirementsCriterion.getEngineVersion() == null ||
				productRequirementsCriterion.getEngineVersion().isBlank()
		) {
			return CriterionTestResult.builder().success(true).criterion(productRequirementsCriterion).build();
		}

		return CriterionTestResult.builder()
			.success(
				VersionHelper.isVersionLessThanOtherVersion(
					productRequirementsCriterion.getEngineVersion(),
					VersionHelper.getClassVersion()
				)
			)
			.criterion(productRequirementsCriterion)
			.build();
	}

	/**
	 * Runs the command of a criterion, over the connection that the commands of the job share, if any.
	 *
	 * @param commandLineCriterion The criterion
	 * @return The result of the test, empty when no extension runs commands on the host
	 */
	private CriterionTestResult processCommandLine(final CommandLineCriterion commandLineCriterion) {
		final CriterionTestResult result = CommandRunner.with(
			telemetryManager,
			extensionManager,
			connectorId,
			runner -> runner.test(commandLineCriterion)
		);
		result.setCriterion(commandLineCriterion);
		return result;
	}

	/**
	 * Processes the given {@link Criterion} by attempting to find a suitable {@link IProtocolExtension} via the
	 * {@link ExtensionManager}. If an extension is found, it processes the criterion accordingly; otherwise,
	 * it returns an empty {@link CriterionTestResult}.
	 *
	 * @param criterion The criterion to be evaluated.
	 * @return A {@link CriterionTestResult} containing the outcome of the criterion processing, or an empty result if no suitable extension is found.
	 */
	@WithSpan("Criterion Exec Through Extension")
	private CriterionTestResult processCriterionThroughExtension(
		@SpanAttribute("criterion.definition") Criterion criterion
	) {
		final Optional<IProtocolExtension> maybeExtension = extensionManager.findCriterionExtension(
			criterion,
			telemetryManager
		);
		return maybeExtension.map(extension -> {
			CriterionTestResult result = extension.processCriterion(criterion, connectorId, telemetryManager, logMode);
			if (result != null) {
				result.setCriterion(criterion);
			}
			return result;
		}).orElseGet(CriterionTestResult::empty);
	}

	/**
	 * Tests a criterion: the engine tests its own criteria (deviceType, process, productRequirements, commandLine), the extension
	 * that supports the criterion tests the others.
	 *
	 * @param criterion The criterion to test.
	 * @return The result of the criterion test, empty when no extension tests it.
	 */
	public CriterionTestResult test(final Criterion criterion) {
		return test(criterion.getClass().getSimpleName(), criterion);
	}

	/**
	 * Tests a criterion in the span of a criterion execution.
	 *
	 * @param type      The type of the criterion, an attribute of the span
	 * @param criterion The criterion
	 * @return The result of the criterion test.
	 */
	@WithSpan("Criterion Exec")
	private CriterionTestResult test(
		@SpanAttribute("criterion.type") final String type,
		@SpanAttribute("criterion.definition") final Criterion criterion
	) {
		return switch (criterion) {
			case DeviceTypeCriterion deviceTypeCriterion -> processDeviceType(deviceTypeCriterion);
			case ProcessCriterion processCriterion -> processProcess(processCriterion);
			case ProductRequirementsCriterion productRequirementsCriterion ->
				processProductRequirements(productRequirementsCriterion);
			case CommandLineCriterion commandLineCriterion -> processCommandLine(commandLineCriterion);
			default -> processCriterionThroughExtension(criterion);
		};
	}
}
