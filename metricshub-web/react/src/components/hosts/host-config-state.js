import { compareLocale } from "../../utils/alphabetic-sort";
import {
	PROTOCOL_DEFAULTS,
	PROTOCOL_OPTIONS,
	protocolConfigToForm,
	toProtocolId,
} from "./protocol-definitions";
import { createEmptyResourceAdvancedState } from "./resource-config-fields";
import { getOrderedSelectedProtocols } from "./host-config-sections";

export const createEmptyHostFormState = (defaultResourceGroup = null) => ({
	hostId: "",
	targetType: defaultResourceGroup ? "group" : "standalone",
	resourceGroup: defaultResourceGroup || "",
	hostName: "",
	hostType: "",
	selectedProtocols: [],
	protocols: {},
	connectors: [],
	additionalConnectors: {},
	compatibleConnectorIds: [],
	compatibleVariableConnectorIds: [],
	compatibleVariableConnectorIdsStale: false,
	selectedVariableConnectorTemplates: [],
	configureVariableConnectors: false,
	connectorDetectionMode: "automatic",
	originalHostId: "",
	furthestStep: 0,
	_editMode: false,
	resourceAdvanced: createEmptyResourceAdvancedState(),
});

/**
 * Converts the protocol ids of a draft that the browser saved with a former version.
 *
 * @param {object} state
 * @returns {object}
 */
const withCurrentProtocolIds = (state) => ({
	...state,
	...(state.protocol && { protocol: toProtocolId(state.protocol) }),
	...(Array.isArray(state.selectedProtocols) && {
		selectedProtocols: [...new Set(state.selectedProtocols.filter(Boolean).map(toProtocolId))],
	}),
	...(state.protocols &&
		typeof state.protocols === "object" && {
			protocols: Object.fromEntries(
				Object.entries(state.protocols).map(([id, form]) => [toProtocolId(id), form]),
			),
		}),
});

/**
 * @param {object} savedState
 * @returns {object}
 */
export const normalizeHostFormState = (savedState) => {
	const state = withCurrentProtocolIds(savedState);
	const base = {
		...createEmptyHostFormState(),
		...state,
		connectors: Array.isArray(state.connectors) ? state.connectors : [],
		additionalConnectors:
			state.additionalConnectors && typeof state.additionalConnectors === "object"
				? state.additionalConnectors
				: {},
		connectorDetectionMode:
			state.connectorDetectionMode === "raw"
				? "manual"
				: state.connectorDetectionMode === "manual" || state.connectorDetectionMode === "automatic"
					? state.connectorDetectionMode
					: "automatic",
		configureVariableConnectors: Boolean(state.configureVariableConnectors),
		selectedVariableConnectorTemplates: Array.isArray(state.selectedVariableConnectorTemplates)
			? state.selectedVariableConnectorTemplates.map(String).filter(Boolean)
			: [],
		furthestStep: typeof state.furthestStep === "number" ? state.furthestStep : 0,
		resourceAdvanced: {
			...createEmptyResourceAdvancedState(),
			...(state.resourceAdvanced && typeof state.resourceAdvanced === "object"
				? state.resourceAdvanced
				: {}),
		},
	};

	if (Array.isArray(state.selectedProtocols) && state.selectedProtocols.length > 0) {
		base.selectedProtocols = getOrderedSelectedProtocols(state.selectedProtocols);
	} else if (state.protocols && typeof state.protocols === "object") {
		base.selectedProtocols = getOrderedSelectedProtocols(Object.keys(state.protocols));
	} else if (state.protocol) {
		base.selectedProtocols = [state.protocol];
		base.protocols = {
			[state.protocol]:
				state.protocolConfig ||
				protocolConfigToForm(state.protocol, PROTOCOL_DEFAULTS[state.protocol] || {}),
		};
	} else {
		base.selectedProtocols = [];
	}

	// Only directives select connectors: additional connectors are added to the automatic detection
	if (base.connectors.length > 0 && base.connectorDetectionMode === "automatic") {
		base.connectorDetectionMode = "manual";
	}

	return base;
};

/**
 * @param {Record<string, unknown>} obj
 * @returns {Record<string, unknown>}
 */
const sortObjectKeys = (obj) => {
	if (!obj || typeof obj !== "object") {
		return {};
	}
	return Object.keys(obj)
		.sort(compareLocale)
		.reduce((acc, key) => {
			acc[key] = obj[key];
			return acc;
		}, {});
};

/**
 * Updates selected protocols for the stepper. Deselected protocol drafts stay in {@code protocols}
 * so they can be restored when the user selects the protocol again.
 *
 * @param {object} state
 * @param {string[]} selectedProtocols
 * @returns {object}
 */
export const applySelectedProtocols = (state, selectedProtocols) => ({
	...state,
	selectedProtocols: getOrderedSelectedProtocols(selectedProtocols),
});

/**
 * Orders the selected protocols and gives each one a configuration. The host type does not
 * limit them: it is chosen after the protocols, and the connectors tell which ones match.
 *
 * @param {object} state
 * @returns {object}
 */
export const applyProtocolConfigs = (state) => {
	const next = applySelectedProtocols(state, state.selectedProtocols);
	const protocols = { ...(next.protocols || {}) };
	for (const protocolId of next.selectedProtocols) {
		if (!protocols[protocolId]) {
			protocols[protocolId] = protocolConfigToForm(protocolId, PROTOCOL_DEFAULTS[protocolId] || {});
		}
	}
	return { ...next, protocols };
};

/**
 * @param {object} state
 * @returns {string}
 */
const protocolsFingerprint = (state) => {
	const selected = new Set(getOrderedSelectedProtocols(state.selectedProtocols));
	const entries = Object.entries(state.protocols ?? {}).filter(([id]) => selected.has(id));
	return sortObjectKeys(Object.fromEntries(entries));
};

const hostNameFingerprint = (hostName) => {
	const names = Array.isArray(hostName)
		? hostName
		: String(hostName ?? "")
				.split(/[;,]/)
				.map((name) => name.trim());
	return names.map(String).filter(Boolean).sort(compareLocale).join(",");
};

export const getHostFormCommittedFingerprint = (state) =>
	JSON.stringify({
		hostId: String(state.hostId ?? "").trim(),
		hostName: hostNameFingerprint(state.hostName),
		originalHostName: state.originalHostName ?? null,
		hostType: state.hostType ?? "",
		targetType: state.targetType ?? "standalone",
		resourceGroup: state.resourceGroup ?? "",
		selectedProtocols: [...(state.selectedProtocols ?? [])],
		protocols: protocolsFingerprint(state),
		connectors: [...(state.connectors ?? [])].map(String).sort(compareLocale),
		additionalConnectors: state.additionalConnectors ?? {},
		selectedVariableConnectorTemplates: [...(state.selectedVariableConnectorTemplates ?? [])]
			.map(String)
			.filter(Boolean)
			.sort(compareLocale),
		configureVariableConnectors: Boolean(state.configureVariableConnectors),
		connectorDetectionMode: state.connectorDetectionMode ?? "automatic",
		resourceAdvanced: state.resourceAdvanced ?? createEmptyResourceAdvancedState(),
	});

/**
 * @param {object} state
 * @param {string} baselineFingerprint
 * @returns {boolean}
 */
export const isHostFormDirty = (state, baselineFingerprint) =>
	getHostFormCommittedFingerprint(state) !== baselineFingerprint;

/**
 * Fingerprint for a single form section (edit-mode per-step dirty detection).
 *
 * @param {object} state
 * @param {import("./host-config-sections").FormSectionDescriptor} step
 * @returns {string}
 */
export const getFormSectionFingerprint = (state, step) => {
	switch (step.type) {
		case "basics":
			return JSON.stringify({
				hostId: String(state.hostId ?? "").trim(),
				hostName: hostNameFingerprint(state.hostName),
				originalHostName: state.originalHostName ?? null,
				targetType: state.targetType ?? "standalone",
				resourceGroup: state.resourceGroup ?? "",
				selectedProtocols: [...getOrderedSelectedProtocols(state.selectedProtocols)],
				resourceAdvanced: state.resourceAdvanced ?? createEmptyResourceAdvancedState(),
			});
		case "protocol":
			return JSON.stringify(sortObjectKeys(state.protocols?.[step.protocolId] ?? {}));
		case "connectors":
			return JSON.stringify({
				hostType: state.hostType ?? "",
				connectors: [...(state.connectors ?? [])].map(String).sort(compareLocale),
				connectorDetectionMode: state.connectorDetectionMode ?? "automatic",
				additionalConnectors: sortObjectKeys(state.additionalConnectors || {}),
			});
		default:
			return "";
	}
};
