import { kvRowsToNumericObject, kvRowsToObject, objectToKvRows } from "../hosts/KeyValueRowsEditor";
import { formatDurationSeconds } from "../hosts/use-resource-defaults";

/**
 * Engine built-in defaults of the agent settings (AgentConfig.java,
 * MetricsHubConstants.DEFAULT_JOB_TIMEOUT), in form representation. Used when the agent
 * reports no inherited value for a key.
 */
export const AGENT_DEFAULTS = {
	loggerLevel: "error",
	outputDirectory: "",
	logFileSourceDetails: false,
	collectPeriod: "2m",
	discoveryCycle: "30",
	jobTimeout: "5m",
	jobPoolSize: "20",
	enableSelfMonitoring: true,
	stateSetCompression: "suppressZeros",
	enrichments: "none",
	monitorFilters: "",
	patchDirectory: "",
	sequential: false,
	resolveHostnameToFqdn: false,
	alertingDisable: false,
	problemTemplate: "",
};

/** Form keys stored under alertingSystemConfig in the YAML, with their name there. */
const ALERTING_KEYS = { alertingDisable: "disable", problemTemplate: "problemTemplate" };

/** Value of a form key in a GET /agent-settings map (settings or inherited). */
const rawValue = (source, key) =>
	ALERTING_KEYS[key] ? source?.alertingSystemConfig?.[ALERTING_KEYS[key]] : source?.[key];

const splitList = (value) =>
	String(value ?? "")
		.split(",")
		.map((entry) => entry.trim())
		.filter(Boolean);

const toDuration = (value) => {
	const text = String(value).trim();
	return /^\d+$/.test(text) ? Number(text) : text;
};

/** YAML value → form value, per key (default: boolean or string). */
const TO_FORM = {
	monitorFilters: (raw) => (Array.isArray(raw) ? raw.map(String) : splitList(raw)).join(", "),
	enrichments: (raw) =>
		(Array.isArray(raw) ? raw : splitList(raw))
			.map((entry) => String(entry).trim().toLowerCase())
			.includes("bmchelix")
			? "bmchelix"
			: "none",
};

/** Form value → YAML value, per key (default: boolean or trimmed string). */
const TO_YAML = {
	collectPeriod: toDuration,
	jobTimeout: toDuration,
	discoveryCycle: (value) => Number.parseInt(value, 10),
	jobPoolSize: (value) => Number.parseInt(value, 10),
	monitorFilters: splitList,
	enrichments: (value) => (value === "bmchelix" ? ["bmchelix"] : []),
};

/** `${env::NAME:-default}` → its default; the agent resolves the variable itself. */
const ENV_DEFAULT = /^\$\{env::[\w-]+:-([^}]*)\}$/;

const toForm = (key, raw) => {
	if (TO_FORM[key]) {
		return TO_FORM[key](raw);
	}
	if (typeof AGENT_DEFAULTS[key] === "boolean") {
		// ponytail: shows the default of an environment-backed boolean, not the variable's value.
		const text = String(raw).trim();
		return raw === true || (ENV_DEFAULT.exec(text)?.[1] ?? text).trim().toLowerCase() === "true";
	}
	return String(raw);
};

const toYaml = (key, value) => {
	if (TO_YAML[key]) {
		return TO_YAML[key](value);
	}
	return typeof value === "boolean" ? value : String(value).trim();
};

const isAbsent = (raw) => raw == null || raw === "";

/** Settings edited with a select: the other non-boolean settings are text fields. */
const SELECT_KEYS = new Set(["loggerLevel", "stateSetCompression", "enrichments"]);

/**
 * Form value of an implicit setting: a select or a switch shows the value in effect, a text
 * field stays empty and shows it as its placeholder, as in the resource Advanced options.
 */
const implicitValue = (key, defaults) =>
	SELECT_KEYS.has(key) || typeof AGENT_DEFAULTS[key] === "boolean"
		? (defaults[key] ?? AGENT_DEFAULTS[key])
		: "";

/**
 * Value of each setting when metricshub-ui.yaml does not define it: what the other config
 * files set (then MetricsHub defaults; durations in seconds), else the built-in default.
 *
 * @param {Record<string, unknown>} [inherited] GET /agent-settings `inherited`
 * @returns {Record<string, string | boolean>}
 */
export const resolveAgentDefaults = (inherited = {}) => {
	const defaults = { ...AGENT_DEFAULTS };
	for (const key of Object.keys(AGENT_DEFAULTS)) {
		const raw = rawValue(inherited, key);
		if (isAbsent(raw)) {
			continue;
		}
		if (key === "collectPeriod" || key === "jobTimeout") {
			defaults[key] = formatDurationSeconds(raw) || AGENT_DEFAULTS[key];
		} else {
			defaults[key] = toForm(key, raw);
		}
	}
	return defaults;
};

/**
 * Builds the form state from GET /agent-settings. A key defined in metricshub-ui.yaml is
 * explicit; an absent key shows its default and stays implicit (never written back).
 *
 * @param {Record<string, unknown>} [settings]
 * @param {Record<string, unknown>} [defaults]
 */
export const agentSettingsToState = (settings = {}, defaults = AGENT_DEFAULTS) => {
	const values = {};
	const explicit = {};
	for (const key of Object.keys(AGENT_DEFAULTS)) {
		const raw = rawValue(settings, key);
		if (isAbsent(raw)) {
			values[key] = implicitValue(key, defaults);
		} else {
			values[key] = toForm(key, raw);
			explicit[key] = true;
		}
	}
	return {
		values,
		explicit,
		attributeRows: objectToKvRows(settings.attributes),
		metricRows: objectToKvRows(settings.metrics),
		// Keeps the alerting keys this page does not edit: PUT /agent-settings removes what it is not sent.
		alertingSystemConfig: settings.alertingSystemConfig,
		// YAML values as loaded, written back as is while their field is untouched (e.g. ${env::...}).
		raw: settings,
		loaded: { ...values },
	};
};

/**
 * Sets a field from user input: it becomes explicit, even when equal to the default.
 * An empty value (cleared field) makes it implicit again.
 */
export const setAgentField = (state, key, value) => {
	const explicit = { ...state.explicit };
	if (value === "") {
		delete explicit[key];
	} else {
		explicit[key] = true;
	}
	return { ...state, values: { ...state.values, [key]: value }, explicit };
};

/** Makes a field implicit again and shows its default. */
export const resetAgentField = (state, key, defaults = AGENT_DEFAULTS) => {
	const explicit = { ...state.explicit };
	delete explicit[key];
	return { ...state, values: { ...state.values, [key]: implicitValue(key, defaults) }, explicit };
};

/** YAML value of an explicit key: the loaded one while the field is untouched, else the form value. */
const yamlValue = (state, key) => {
	const raw = rawValue(state.raw, key);
	return !isAbsent(raw) && state.loaded?.[key] === state.values[key]
		? raw
		: toYaml(key, state.values[key]);
};

/**
 * Writes back as loaded the rows still showing their loaded value: the editor shows a list
 * attribute or a ${env::...} metric as text, which is not what the YAML holds.
 */
const keepLoadedRows = (converted, rows, raw) => {
	for (const row of rows || []) {
		const key = row?.key?.trim();
		if (key && raw?.[key] != null && String(raw[key]) === row.value) {
			converted[key] = raw[key];
		}
	}
	return converted;
};

/**
 * Builds the PUT /agent-settings payload: explicit keys only. Implicit keys are left out, so
 * the backend removes them from metricshub-ui.yaml.
 *
 * @param {ReturnType<typeof agentSettingsToState>} state
 * @returns {Record<string, unknown>}
 */
export const agentStateToSettings = (state) => {
	/** @type {Record<string, unknown>} */
	const out = {};
	const alerting = { ...state.alertingSystemConfig };
	for (const key of Object.keys(AGENT_DEFAULTS)) {
		if (ALERTING_KEYS[key]) {
			delete alerting[ALERTING_KEYS[key]];
			if (state.explicit[key]) alerting[ALERTING_KEYS[key]] = yamlValue(state, key);
		} else if (state.explicit[key]) {
			out[key] = yamlValue(state, key);
		}
	}
	const attributes = keepLoadedRows(
		kvRowsToObject(state.attributeRows),
		state.attributeRows,
		state.raw?.attributes,
	);
	if (Object.keys(attributes).length > 0) out.attributes = attributes;
	const metrics = keepLoadedRows(
		kvRowsToNumericObject(state.metricRows),
		state.metricRows,
		state.raw?.metrics,
	);
	if (Object.keys(metrics).length > 0) out.metrics = metrics;
	if (Object.keys(alerting).length > 0) out.alertingSystemConfig = alerting;
	return out;
};

/** True when saving the form state would change metricshub-ui.yaml. */
export const isAgentSettingsDirty = (saved, state) =>
	JSON.stringify(agentStateToSettings(saved)) !== JSON.stringify(agentStateToSettings(state));
