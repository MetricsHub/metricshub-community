import { compareLocale } from "../../utils/alphabetic-sort";
import { getHostNames, normalizeHostNameValue } from "../../utils/host-names";
import { encryptFormProtocolPasswords } from "../../utils/password-encrypt";

/** Common MetricsHub protocol keys used in host filters (A–Z). */
export const KNOWN_PROTOCOLS = [
	"http",
	"ipmi",
	"jdbc",
	"jmx",
	"localcommand",
	"ping",
	"snmp",
	"snmpv3",
	"ssh",
	"wbem",
	"winrm",
	"wmi",
];

/**
 * @param {string} key protocol key of the YAML configuration, in any letter case
 * @returns {string} protocol id of the forms (osCommand is the name of localCommand up to MetricsHub 3.9.08)
 */
export const toProtocolId = (key) => {
	const id = String(key).trim().toLowerCase();
	return id === "oscommand" ? "localcommand" : id;
};

/**
 * Builds resource summary statistics from a UI configuration snapshot.
 *
 * @param {{ resources?: Record<string, unknown>; resourceGroups?: Record<string, unknown> }} snapshot
 * @returns {object}
 */
export const summarizeHostsSnapshot = (snapshot) => {
	const resourceGroups = snapshot?.resourceGroups || {};
	const standaloneResources = snapshot?.resources || {};

	const groups = Object.entries(resourceGroups)
		.map(([name, node]) => {
			const resources = getGroupResources(node);
			const hosts = Object.entries(resources);
			const protocols = collectProtocolsInGroup(resources);
			/** @type {Record<string, number>} */
			const hostTypes = {};
			hosts.forEach(([, hostConfig]) => {
				const t = String(hostConfig?.attributes?.["host.type"] || "other");
				hostTypes[t] = (hostTypes[t] || 0) + 1;
			});
			return {
				name,
				node,
				hostCount: hosts.length,
				protocols,
				hostTypes,
				attributeCount: Object.keys(node?.attributes || {}).length,
			};
		})
		.sort((a, b) => compareLocale(a.name, b.name));

	const standaloneHosts = Object.entries(standaloneResources)
		.map(([hostId, hostConfig]) => ({
			hostId,
			hostConfig,
			displayName: getHostDisplayName(hostId, hostConfig),
			protocols: getHostProtocolNames(hostConfig),
			hostType: hostConfig?.attributes?.["host.type"],
		}))
		.sort((a, b) => compareLocale(a.displayName, b.displayName));

	const groupedHostCount = groups.reduce((sum, g) => sum + g.hostCount, 0);

	return {
		groups,
		standaloneHosts,
		groupCount: groups.length,
		groupedHostCount,
		standaloneCount: standaloneHosts.length,
		totalHosts: groupedHostCount + standaloneHosts.length,
		allProtocols: collectProtocolsInGroup({
			...standaloneResources,
			...Object.fromEntries(groups.flatMap((g) => Object.entries(getGroupResources(g.node)))),
		}),
	};
};

/**
 * @param {Record<string, unknown> | undefined} groupNode
 * @returns {Record<string, { attributes?: Record<string, unknown>; protocols?: Record<string, unknown> }>}
 */
export const getGroupResources = (groupNode) => {
	const resources = groupNode?.resources;
	if (!resources || typeof resources !== "object") {
		return {};
	}
	return resources;
};

/**
 * @param {Record<string, unknown> | undefined} attributes
 * @returns {string} the trimmed host.type attribute, "" when absent
 */
export const getHostTypeAttribute = (attributes) => String(attributes?.["host.type"] ?? "").trim();

/**
 * @param {Record<string, unknown>} hostConfig
 * @returns {string[]}
 */
export const getHostProtocolNames = (hostConfig) => {
	const protocols = hostConfig?.protocols;
	if (!protocols || typeof protocols !== "object") {
		return [];
	}
	return [...new Set(Object.keys(protocols).map(toProtocolId))].sort(compareLocale);
};

export { getHostNames, normalizeHostNameValue };

/**
 * @param {Record<string, unknown>} hostConfig
 * @returns {boolean}
 */
export const isMultiHostConfig = (hostConfig) =>
	getHostNames(hostConfig?.attributes?.["host.name"]).length > 1;

/**
 * Per-(resource × hostname) derived IDs used by Explorer and protocol health:
 * `${hostId}-${index+1}-${hostname}`.
 *
 * @param {string} hostId
 * @param {string[]} hostNames
 * @returns {string[]}
 */
export const buildMultiHostDerivedIds = (hostId, hostNames) =>
	hostNames.map((name, index) => `${hostId}-${index + 1}-${name}`);

/**
 * Collects all protocol names present in a group's hosts.
 *
 * @param {Record<string, unknown>} resources
 * @returns {string[]}
 */
export const collectProtocolsInGroup = (resources) => {
	const names = new Set();
	Object.values(resources || {}).forEach((host) => {
		getHostProtocolNames(host).forEach((p) => names.add(p));
	});
	return [
		...KNOWN_PROTOCOLS.filter((p) => names.has(p)),
		...[...names].filter((p) => !KNOWN_PROTOCOLS.includes(p)),
	].sort(compareLocale);
};

/**
 * @param {string} hostId
 * @param {Record<string, unknown>} hostConfig
 * @returns {string}
 */
export const getHostDisplayName = (hostId, hostConfig) => {
	const attrs = hostConfig?.attributes;
	if (attrs && typeof attrs === "object" && attrs["host.name"]) {
		const hostNames = getHostNames(attrs["host.name"]);
		if (hostNames.length > 0) {
			return hostNames.join(", ");
		}
	}
	return hostId;
};

/**
 * @param {string} hostId
 * @param {Record<string, unknown>} hostConfig
 * @param {string} searchQuery
 * @param {string} protocolFilter
 * @returns {boolean}
 */
export const hostMatchesFilters = (hostId, hostConfig, searchQuery, protocolFilter) => {
	if (protocolFilter && protocolFilter !== "all") {
		const protocols = getHostProtocolNames(hostConfig);
		if (!protocols.includes(protocolFilter)) {
			return false;
		}
	}

	const q = searchQuery.trim().toLowerCase();
	if (!q) {
		return true;
	}

	const displayName = getHostDisplayName(hostId, hostConfig).toLowerCase();
	const hostType = String(hostConfig?.attributes?.["host.type"] || "").toLowerCase();
	const protocolStr = getHostProtocolNames(hostConfig).join(" ").toLowerCase();

	return (
		hostId.toLowerCase().includes(q) ||
		displayName.includes(q) ||
		hostType.includes(q) ||
		protocolStr.includes(q)
	);
};

/**
 * Flattens a nested object into key-value rows for display tables.
 *
 * @param {Record<string, unknown> | undefined} obj
 * @param {string} [prefix]
 * @returns {{ id: string; property: string; value: string }[]}
 */
export const flattenToRows = (obj, prefix = "") => {
	if (!obj || typeof obj !== "object") {
		return [];
	}
	const rows = [];
	Object.entries(obj).forEach(([key, value]) => {
		const path = prefix ? `${prefix}.${key}` : key;
		if (value !== null && typeof value === "object" && !Array.isArray(value)) {
			rows.push(...flattenToRows(value, path));
		} else {
			// Arrays keep their configured order: multi-valued entries (host.name,
			// protocol hostnames) are positional in the YAML.
			const displayValue = Array.isArray(value)
				? value.map(String).join(", ")
				: value === undefined || value === null
					? ""
					: String(value);
			rows.push({
				id: path,
				property: path,
				value: displayValue,
			});
		}
	});
	return rows;
};

import {
	PROTOCOL_DEFAULTS,
	buildProtocolConfigFromForm,
	protocolConfigToForm,
} from "./protocol-definitions";
import {
	buildAdditionalConnectorsPayload,
	buildConnectorsPayload,
	parseAdditionalConnectorsFromConfig,
	parseConnectorDirectivesFromConfig,
	parseForcedConnectorIdsFromConfig,
} from "./connector-utils";
import {
	parseResourceAdvancedFromConfig,
	buildResourceAdvancedPayload,
} from "./resource-config-utils";
import { createEmptyResourceAdvancedState } from "./resource-config-fields";

/**
 * Maps a host entry from snapshot data into form state.
 *
 * @param {string} hostId
 * @param {Record<string, unknown>} hostConfig
 * @param {string | null | undefined} resourceGroup
 * @returns {object}
 */
export const hostConfigToFormState = (hostId, hostConfig, resourceGroup) => {
	const attrs = hostConfig?.attributes || {};
	const yamlProtocols = hostConfig?.protocols || {};
	const inGroup = Boolean(resourceGroup);

	/** @type {Record<string, Record<string, unknown>>} */
	const protocols = {};
	for (const [key, config] of Object.entries(yamlProtocols)) {
		const protocolId = toProtocolId(key);
		if (protocols[protocolId] && key.toLowerCase() !== protocolId) {
			// Both names of localCommand: the agent ignores the former one
			continue;
		}
		protocols[protocolId] = protocolConfigToForm(
			protocolId,
			config && typeof config === "object" ? config : PROTOCOL_DEFAULTS[protocolId] || {},
		);
		protocols[protocolId]._originalHostname = hostConfig?.originalHostnames?.protocols?.[key];
	}
	const selectedProtocols = Object.keys(protocols);
	const additionalConnectors = parseAdditionalConnectorsFromConfig(
		hostConfig?.additionalConnectors,
	);
	const selectedVariableConnectorTemplates = [
		...new Set(
			Object.values(additionalConnectors)
				.map((entry) => String(entry?.uses ?? "").trim())
				.filter(Boolean),
		),
	].sort(compareLocale);

	return {
		hostId,
		originalHostId: hostId,
		targetType: inGroup ? "group" : "standalone",
		resourceGroup: inGroup ? resourceGroup : "",
		originalTargetType: inGroup ? "group" : "standalone",
		originalResourceGroup: inGroup ? resourceGroup : "",
		hostName: normalizeHostNameValue(attrs["host.name"] || ""),
		originalHostName: hostConfig?.originalHostnames?.hostName,
		hostType: attrs["host.type"] ? String(attrs["host.type"]) : "",
		selectedProtocols,
		protocols,
		connectors: parseConnectorDirectivesFromConfig(hostConfig?.connectors),
		additionalConnectors,
		selectedVariableConnectorTemplates,
		configureVariableConnectors: selectedVariableConnectorTemplates.length > 0,
		compatibleConnectorIds: parseForcedConnectorIdsFromConfig(hostConfig?.connectors),
		connectorDetectionMode:
			parseConnectorDirectivesFromConfig(hostConfig?.connectors).length > 0
				? "manual"
				: "automatic",
		furthestStep: 0,
		resourceAdvanced: parseResourceAdvancedFromConfig(hostConfig),
	};
};

/**
 * Builds the API payload from form state (only currently selected protocols).
 *
 * @param {object} formState
 * @returns {object}
 */
export const buildHostPayloadFromForm = (formState) => {
	const {
		hostId,
		targetType,
		resourceGroup,
		hostName,
		hostType,
		protocols: protocolsForm,
		selectedProtocols,
		connectors: connectorIds,
		additionalConnectors,
		connectorDetectionMode,
	} = formState;

	const selectedSet = new Set(
		Array.isArray(selectedProtocols) && selectedProtocols.length > 0
			? selectedProtocols.map(String)
			: Object.keys(protocolsForm || {}),
	);

	/** @type {Record<string, unknown>} */
	const protocols = {};
	const hostNames = getHostNames(hostName);
	for (const [protocolId, formValues] of Object.entries(protocolsForm || {})) {
		if (!selectedSet.has(protocolId)) {
			continue;
		}
		protocols[protocolId] = buildProtocolConfigFromForm(protocolId, formValues, { hostNames });
		if (formValues._originalHostname != null) {
			// After host.name edits, new hosts get a blank slot: fill it like the regular path does.
			protocols[protocolId].hostname = Array.isArray(formValues._originalHostname)
				? formValues._originalHostname.map((slot, index) => slot || hostNames[index] || "")
				: formValues._originalHostname;
		}
	}

	const payload = {
		hostId,
		resourceGroup: targetType === "group" ? resourceGroup : null,
		attributes: {
			"host.name": formState.originalHostName ?? normalizeHostNameValue(hostName),
			// No host.type: MetricsHub detects the type of the host.
			...(hostType ? { "host.type": hostType } : {}),
		},
		protocols,
	};

	const resourceAdvancedPayload = buildResourceAdvancedPayload(
		formState.resourceAdvanced || createEmptyResourceAdvancedState(),
	);
	const { customAttributes, metrics, ...resourceOptions } = resourceAdvancedPayload;
	if (customAttributes && typeof customAttributes === "object") {
		Object.assign(payload.attributes, customAttributes);
	}
	if (metrics && typeof metrics === "object" && Object.keys(metrics).length > 0) {
		payload.metrics = metrics;
	}
	Object.assign(payload, resourceOptions);

	if (connectorDetectionMode === "manual" || connectorDetectionMode === "raw") {
		const connectors = buildConnectorsPayload(connectorIds);
		if (connectors.length > 0) {
			payload.connectors = connectors;
		}
	}
	// Added to what the connectors select, in every mode
	const additional = buildAdditionalConnectorsPayload(additionalConnectors);
	if (Object.keys(additional).length > 0) {
		payload.additionalConnectors = additional;
	}
	return payload;
};

/**
 * Builds the API payload, optionally encrypting plain-text protocol passwords first (on save).
 *
 * @param {object} formState
 * @param {{ encryptPasswords?: boolean }} [options]
 * @returns {Promise<object>}
 */
export const buildHostPayloadFromFormAsync = async (formState, options = {}) => {
	const { encryptPasswords = false } = options;
	const state = encryptPasswords ? await encryptFormProtocolPasswords(formState) : formState;
	return buildHostPayloadFromForm(state);
};
