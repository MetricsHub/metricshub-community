import { httpRequest } from "../../utils/axios-request";
import { normalizeAxiosError } from "../../utils/http-errors";

const BASE = "/api/ui-config";

class UiConfigApi {
	/** Returns the agent machine's resolved hostname (or localhost). */
	async getAgentHostname({ signal } = {}) {
		try {
			const { data } = await httpRequest({
				url: `${BASE}/agent-hostname`,
				method: "GET",
				headers: { Accept: "application/json" },
				signal,
			});
			return data.hostname;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}

	/**
	 * Tells which hostnames are the agent's own host.
	 *
	 * @param {string[]} hostnames
	 * @param {{ signal?: AbortSignal }} [options]
	 * @returns {Promise<Record<string, boolean>>}
	 */
	async checkLocalhost(hostnames, { signal } = {}) {
		try {
			const { data } = await httpRequest({
				url: `${BASE}/localhost-check`,
				method: "POST",
				headers: { "Content-Type": "application/json" },
				data: hostnames,
				signal,
			});
			return data;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}

	/**
	 * @param {object} [options]
	 * @param {string} [options.hostType]
	 * @param {string[]} [options.protocols]
	 * @param {boolean} [options.includeAll]
	 */
	async listConnectors({ hostType, protocols = [], includeAll = false } = {}) {
		try {
			const params = new URLSearchParams();
			if (hostType) {
				params.set("hostType", hostType);
			}
			for (const protocol of protocols) {
				if (protocol) {
					params.append("protocols", protocol);
				}
			}
			if (includeAll) {
				params.set("includeAll", "true");
			}
			const query = params.toString();
			const { data } = await httpRequest({
				url: `${BASE}/connectors${query ? `?${query}` : ""}`,
				method: "GET",
				headers: { Accept: "application/json" },
			});
			return data;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}

	async getConnectorCatalog() {
		try {
			const { data } = await httpRequest({
				url: `${BASE}/connectors/catalog`,
				method: "GET",
				headers: { Accept: "application/json" },
			});
			return data;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}

	/**
	 * Effective default values a new resource inherits (agent settings overridden
	 * by the resource group when provided). Durations are in seconds.
	 *
	 * @param {string} [resourceGroup]
	 */
	async getResourceDefaults(resourceGroup) {
		try {
			const params = new URLSearchParams();
			if (resourceGroup) {
				params.set("resourceGroup", resourceGroup);
			}
			const query = params.toString();
			const { data } = await httpRequest({
				url: `${BASE}/resource-defaults${query ? `?${query}` : ""}`,
				method: "GET",
				headers: { Accept: "application/json" },
			});
			return data;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}

	async getHosts() {
		try {
			const { data } = await httpRequest({
				url: `${BASE}/hosts`,
				method: "GET",
				headers: { Accept: "application/json" },
			});
			return data;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}

	/**
	 * Agent-level settings: `settings` (defined in metricshub-ui.yaml) and `inherited`
	 * (set by the other config files or MetricsHub defaults, durations in seconds).
	 */
	async getAgentSettings() {
		try {
			const { data } = await httpRequest({
				url: `${BASE}/agent-settings`,
				method: "GET",
				headers: { Accept: "application/json" },
			});
			return data;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}

	/** Replaces the agent-level settings in metricshub-ui.yaml; omitted keys are removed. */
	async updateAgentSettings(settings) {
		try {
			const { data } = await httpRequest({
				url: `${BASE}/agent-settings`,
				method: "PUT",
				headers: { "Content-Type": "application/json" },
				data: settings,
			});
			return data;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}

	async createResourceGroup(payload) {
		try {
			const { data } = await httpRequest({
				url: `${BASE}/resource-groups`,
				method: "POST",
				headers: { "Content-Type": "application/json" },
				data: payload,
			});
			return data;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}

	async updateResourceGroup(groupName, payload) {
		try {
			const { data } = await httpRequest({
				url: `${BASE}/resource-groups/${encodeURIComponent(groupName)}`,
				method: "PUT",
				headers: { "Content-Type": "application/json" },
				data: payload,
			});
			return data;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}

	async addHost(payload) {
		try {
			const { data } = await httpRequest({
				url: `${BASE}/hosts`,
				method: "POST",
				headers: { "Content-Type": "application/json" },
				data: payload,
			});
			return data;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}

	async deleteResourceGroup(groupName) {
		try {
			const { data } = await httpRequest({
				url: `${BASE}/resource-groups/${encodeURIComponent(groupName)}`,
				method: "DELETE",
				headers: { Accept: "application/json" },
			});
			return data;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}

	async deleteGroupedHost(groupName, hostId) {
		try {
			const { data } = await httpRequest({
				url: `${BASE}/resource-groups/${encodeURIComponent(groupName)}/hosts/${encodeURIComponent(hostId)}`,
				method: "DELETE",
				headers: { Accept: "application/json" },
			});
			return data;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}

	async deleteStandaloneHost(hostId) {
		try {
			const { data } = await httpRequest({
				url: `${BASE}/hosts/${encodeURIComponent(hostId)}`,
				method: "DELETE",
				headers: { Accept: "application/json" },
			});
			return data;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}

	/**
	 * Run on-demand connectivity and authentication checks (metricshub.host.up).
	 * hostUp: 1 when the service answers; authentication: 1 when the credentials are accepted,
	 * 0 when they are refused, absent when they were not checked.
	 *
	 * @param {{ hostname: string; protocol: string; protocolConfig?: Record<string, unknown> }} payload
	 * @param {{ signal?: AbortSignal }} [options]
	 * @returns {Promise<{ hostUp?: number; authentication?: number; timedOut?: boolean; errorMessage?: string; responseTimeMs?: number }>}
	 */
	async checkProtocol(payload, { signal } = {}) {
		try {
			const { data } = await httpRequest({
				url: `${BASE}/protocol-check`,
				method: "POST",
				headers: { "Content-Type": "application/json" },
				data: payload,
				signal,
			});
			return data;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}

	/**
	 * Detect the type of a host with the protocols of the resource form.
	 *
	 * @param {{ hostname: string; protocolConfig: Record<string, unknown> }} payload
	 * @param {{ signal?: AbortSignal }} [options]
	 * @returns {Promise<{ hostTypes: string[]; hostType?: string | null }>}
	 */
	async detectHostType(payload, { signal } = {}) {
		try {
			const { data } = await httpRequest({
				url: `${BASE}/host-type-detection`,
				method: "POST",
				headers: { "Content-Type": "application/json" },
				data: payload,
				signal,
			});
			return data;
		} catch (e) {
			throw normalizeAxiosError(e);
		}
	}
}

export const uiConfigApi = new UiConfigApi();
