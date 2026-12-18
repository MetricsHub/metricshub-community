import { getMetricValue } from "./metrics-helper";
import { explorerApi } from "../api/explorer";

const HOST_UP_METRIC_PREFIX = "metricshub.host.up{";

/**
 * Status of one protocol of a host, reduced from its metricshub.host.up series:
 * "up" (the service answers), "refused" (it answers but refuses the configured access),
 * "down" (it does not answer), null (unknown).
 *
 * @typedef {"up" | "refused" | "down" | null} ProtocolStatus
 */

/**
 * @param {string} metricKey
 * @param {string} name
 * @returns {string | null} the value of the attribute, wherever it appears in the key
 */
const parseAttribute = (metricKey, name) => {
	const match = metricKey.match(new RegExp(`[{,]\\s*${name}="([^"]*)"`));
	return match ? match[1] : null;
};

/**
 * @param {unknown} raw
 * @returns {boolean | null} true for 1, false for 0, null otherwise
 */
const toFlag = (raw) => {
	const value = getMetricValue(raw);
	if (value === 1) {
		return true;
	}
	if (value === 0) {
		return false;
	}
	return null;
};

/**
 * Reduces the metricshub.host.up series of a host to one status per protocol. A key without
 * a check attribute (agents before the connectivity and authentication checks) counts as connectivity.
 * One refused authentication series, such as one HTTP connector out of several, makes the protocol "refused".
 *
 * @param {Record<string, unknown>} [metrics]
 * @returns {Record<string, ProtocolStatus>}
 */
export const parseProtocolUpMetrics = (metrics = {}) => {
	/** @type {Record<string, { connectivity: boolean | null; refused: boolean }>} */
	const byProtocol = {};
	for (const [key, raw] of Object.entries(metrics || {})) {
		if (!key.startsWith(HOST_UP_METRIC_PREFIX)) {
			continue;
		}
		const protocol = parseAttribute(key, "protocol");
		if (!protocol) {
			continue;
		}
		const entry = (byProtocol[protocol] ??= { connectivity: null, refused: false });
		const flag = toFlag(raw);
		if ((parseAttribute(key, "check") ?? "connectivity") === "connectivity") {
			entry.connectivity = flag;
		} else if (flag === false) {
			entry.refused = true;
		}
	}

	/** @type {Record<string, ProtocolStatus>} */
	const result = {};
	for (const [protocol, { connectivity, refused }] of Object.entries(byProtocol)) {
		if (connectivity === false) {
			result[protocol] = "down";
		} else if (refused) {
			result[protocol] = "refused";
		} else if (connectivity === true) {
			result[protocol] = "up";
		} else {
			result[protocol] = null;
		}
	}
	return result;
};

/**
 * Color and label of a protocol status, shared by every chip and dot.
 *
 * @param {ProtocolStatus | undefined} status
 * @returns {{ color: string; label: string }}
 */
export const protocolStatusDisplay = (status) => {
	switch (status) {
		case "up":
			return { color: "success.main", label: "Answers" };
		case "refused":
			return { color: "warning.main", label: "Answers, configured access refused" };
		case "down":
			return { color: "error.main", label: "Does not answer" };
		default:
			return { color: "text.disabled", label: "Unknown" };
	}
};

/**
 * @param {string} hostId
 * @param {string | null | undefined} resourceGroup
 * @returns {Promise<Record<string, ProtocolStatus>>}
 */
export async function fetchHostProtocolHealth(hostId, resourceGroup = null) {
	try {
		const data = resourceGroup
			? await explorerApi.getGroupedResource(resourceGroup, hostId)
			: await explorerApi.getTopLevelResource(hostId);
		return parseProtocolUpMetrics(data?.metrics);
	} catch {
		return {};
	}
}

/**
 * @param {Array<{ hostId: string; resourceGroup?: string | null }>} hosts
 * @param {{ signal?: AbortSignal }} [opts]
 * @returns {Promise<Record<string, Record<string, ProtocolStatus>>>}
 */
export async function fetchHostsProtocolHealth(hosts, opts = {}) {
	const { signal } = opts;
	/** @type {Record<string, Record<string, ProtocolStatus>>} */
	const map = {};
	const unique = hosts.filter((h) => h?.hostId);

	await Promise.all(
		unique.map(async ({ hostId, resourceGroup }) => {
			if (signal?.aborted) {
				return;
			}
			map[hostId] = await fetchHostProtocolHealth(hostId, resourceGroup || null);
		}),
	);

	return map;
}
