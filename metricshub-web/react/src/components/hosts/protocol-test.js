import { uiConfigApi } from "../../api/ui-config";
import { getHostNames, validateHostNameValue } from "../../utils/host-names";
import { alignHostnameOverrides } from "../../utils/host-name-overrides";
import {
	buildProtocolConfigFromForm,
	collectProtocolConfigErrors,
	formatHostTypeLabel,
	PROTOCOL_OPTIONS,
} from "./protocol-definitions";

/**
 * @param {unknown} error
 * @returns {boolean}
 */
export const isAbortError = (error) =>
	error?.code === "ERR_CANCELED" || error?.name === "CanceledError" || error?.name === "AbortError";

/**
 * Runs an on-demand protocol connection check for a single hostname.
 *
 * Validates the protocol form values first, then posts the check with the chosen
 * hostname pinned in the protocol config (a multi-host config lists one hostname
 * per host.name entry; the test targets a single host).
 *
 * @param {object} options
 * @param {string} options.protocol protocol id (e.g. ssh)
 * @param {Record<string, unknown>} options.protocolValues current protocol form values
 * @param {string} options.hostname hostname to contact
 * @param {string | string[]} [options.hostName] resource host.name form value
 * @param {AbortSignal} [options.signal]
 * @returns {Promise<{ severity: "success" | "error" | "warning", message: string } | null>}
 *          the display result, or {@code null} when the request was aborted
 */
export const runProtocolCheck = async ({
	protocol,
	protocolValues,
	hostname,
	hostName,
	signal,
}) => {
	const hostnameError = validateHostNameValue(hostname, { required: true });
	if (hostnameError) return { severity: "warning", message: hostnameError };
	const validationErrors = collectProtocolConfigErrors(protocol, protocolValues, {
		hostName,
	});
	const firstError = Object.values(validationErrors)[0];
	if (firstError) {
		return { severity: "warning", message: firstError };
	}

	try {
		const response = await uiConfigApi.checkProtocol(
			{
				hostname,
				protocol,
				protocolConfig: {
					[protocol]: { ...buildProtocolConfigFromForm(protocol, protocolValues), hostname },
				},
			},
			{ signal },
		);

		if (signal?.aborted) {
			return null;
		}

		if (response.timedOut) {
			return { severity: "warning", message: "Connection timed out." };
		}

		if (response.errorMessage) {
			return { severity: "error", message: response.errorMessage };
		}

		if (response.hostUp === 1 && response.authentication === 0) {
			return {
				severity: "error",
				message: "The service answers, but the credentials were refused.",
			};
		}

		if (response.hostUp === 1 && response.authentication == null && protocol === "http") {
			return {
				severity: "success",
				message:
					"The service answers. HTTP credentials are verified by the connectors during detection.",
			};
		}

		if (response.hostUp === 1 && protocol === "localcommand") {
			return {
				severity: "success",
				message:
					"The agent can run commands. The username and password are verified by the connectors during detection.",
			};
		}

		if (response.hostUp === 1) {
			const suffix =
				response.responseTimeMs != null ? ` (${Math.round(response.responseTimeMs)} ms)` : "";
			return { severity: "success", message: `Connection successful${suffix}` };
		}

		return { severity: "error", message: "Protocol test failed." };
	} catch (error) {
		if (signal?.aborted || isAbortError(error)) {
			return null;
		}
		return { severity: "error", message: error?.message || "Protocol test failed." };
	}
};

/**
 * Detects the type of a host with the protocols of the resource form, as MetricsHub does when the resource
 * declares no host.type.
 *
 * Every selected protocol is validated first: a protocol whose configuration is incomplete would be left out of
 * the detection, which would then answer from the other protocols only.
 *
 * @param {object} options
 * @param {string} options.hostname hostname to contact
 * @param {string | string[]} [options.hostName] resource host.name form value
 * @param {string[]} options.selectedProtocols protocol ids selected in the form
 * @param {Record<string, Record<string, unknown>>} options.protocols protocol form values by protocol id
 * @param {AbortSignal} [options.signal]
 * @returns {Promise<{ severity: "success" | "info" | "error" | "warning", message: string } | null>}
 *          the display result, or {@code null} when the request was aborted
 */
export const runHostTypeDetection = async ({
	hostname,
	hostName,
	selectedProtocols,
	protocols,
	signal,
}) => {
	const hostnameError = validateHostNameValue(hostname, { required: true });
	if (hostnameError) return { severity: "warning", message: hostnameError };
	if (!selectedProtocols?.length) {
		return { severity: "warning", message: "Select the protocols of this host first." };
	}

	const protocolConfig = {};
	const hostCount = Math.max(1, getHostNames(hostName).length);
	for (const protocol of selectedProtocols) {
		const protocolValues = protocols?.[protocol] || {};
		const firstError = Object.values(
			collectProtocolConfigErrors(protocol, protocolValues, { hostName }),
		)[0];
		if (firstError) {
			const label = PROTOCOL_OPTIONS.find((option) => option.id === protocol)?.label || protocol;
			return { severity: "warning", message: `${label}: ${firstError}` };
		}
		// The hostname of the protocol overrides the resource's, as in the running agent (a management card, for example)
		const override = alignHostnameOverrides(protocolValues.hostname, hostCount)[0];
		protocolConfig[protocol] = {
			...buildProtocolConfigFromForm(protocol, protocolValues),
			hostname: override || hostname,
		};
	}

	try {
		const response = await uiConfigApi.detectHostType({ hostname, protocolConfig }, { signal });
		if (signal?.aborted) {
			return null;
		}
		if (response?.errorMessage) {
			return { severity: "warning", message: response.errorMessage };
		}

		const hostTypes = response?.hostTypes || [];
		if (response?.hostType) {
			const managementCard =
				response.hostType !== "oob" && hostTypes.includes("oob") ? ", with a management card" : "";
			return {
				severity: "success",
				message: `Detected: ${formatHostTypeLabel(response.hostType)}${managementCard}`,
			};
		}
		if (hostTypes.length > 0) {
			return {
				severity: "info",
				message: `Could be: ${hostTypes.map(formatHostTypeLabel).join(", ")}. The connectors that match will tell at the first discovery.`,
			};
		}
		return {
			severity: "warning",
			message:
				"These protocols cannot tell the type of this host (or did not answer): the connectors of every type will be tested.",
		};
	} catch (error) {
		if (signal?.aborted || isAbortError(error)) {
			return null;
		}
		return { severity: "error", message: error?.message || "Host type detection failed." };
	}
};
