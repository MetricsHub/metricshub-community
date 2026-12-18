import { describe, expect, it } from "vitest";
import {
	AGENT_DEFAULTS,
	agentSettingsToState,
	agentStateToSettings,
	isAgentSettingsDirty,
	resetAgentField,
	resolveAgentDefaults,
	setAgentField,
} from "./agent-config-utils";

const SETTINGS = { collectPeriod: "90s", alertingSystemConfig: { disable: true } };

describe("agent settings explicit/implicit serialization", () => {
	it("shows defaults for absent keys without writing them", () => {
		const state = agentSettingsToState(SETTINGS);
		expect(state.values.loggerLevel).toBe("error");
		expect(state.values.jobTimeout).toBe("");
		expect(state.values.enableSelfMonitoring).toBe(true);
		expect(state.explicit.loggerLevel).toBeUndefined();
		expect(agentStateToSettings(state)).toEqual(SETTINGS);
		expect(isAgentSettingsDirty(state, agentSettingsToState(SETTINGS))).toBe(false);
	});

	it("shows the inherited values for the keys metricshub-ui.yaml does not define", () => {
		const defaults = resolveAgentDefaults({
			collectPeriod: 180,
			jobTimeout: 600,
			loggerLevel: "info",
		});
		expect(defaults.jobTimeout).toBe("10m");
		expect(defaults.loggerLevel).toBe("info");
		// Also defined in metricshub-ui.yaml: clearing it goes back to the inherited value.
		expect(defaults.collectPeriod).toBe("3m");
		expect(defaults.enableSelfMonitoring).toBe(AGENT_DEFAULTS.enableSelfMonitoring);
		const state = agentSettingsToState(SETTINGS, defaults);
		expect(state.values.jobTimeout).toBe("");
		expect(state.explicit.jobTimeout).toBeUndefined();
		expect(agentStateToSettings(state)).toEqual(SETTINGS);
	});

	it("shows an implicit text setting as a placeholder, not as its value", () => {
		const defaults = resolveAgentDefaults({ collectPeriod: 180, loggerLevel: "info" });
		const state = agentSettingsToState({}, defaults);
		// Text fields stay empty: the page shows the value in effect as their placeholder.
		expect(state.values.collectPeriod).toBe("");
		expect(state.values.problemTemplate).toBe("");
		// Selects and switches show the value in effect as their selection.
		expect(state.values.loggerLevel).toBe("info");
		expect(state.values.enableSelfMonitoring).toBe(true);
		const reset = resetAgentField(setAgentField(state, "jobTimeout", "1m"), "jobTimeout", defaults);
		expect(reset.values.jobTimeout).toBe("");
		expect(agentStateToSettings(reset)).toEqual({});
	});

	it("keeps existing values explicit", () => {
		const edited = setAgentField(agentSettingsToState(SETTINGS), "loggerLevel", "debug");
		expect(agentStateToSettings(edited)).toEqual({ ...SETTINGS, loggerLevel: "debug" });
	});

	it("writes a default value typed explicitly", () => {
		const state = setAgentField(agentSettingsToState(), "collectPeriod", "2m");
		expect(agentStateToSettings(state)).toEqual({ collectPeriod: "2m" });
		const switched = setAgentField(agentSettingsToState(), "enableSelfMonitoring", true);
		expect(agentStateToSettings(switched)).toEqual({ enableSelfMonitoring: true });
		expect(agentSettingsToState({ collectPeriod: "2m" }).explicit.collectPeriod).toBe(true);
	});

	it("removes a cleared or reset field", () => {
		const cleared = setAgentField(agentSettingsToState(SETTINGS), "collectPeriod", "");
		expect(agentStateToSettings(cleared)).not.toHaveProperty("collectPeriod");
		const reset = resetAgentField(agentSettingsToState(SETTINGS), "collectPeriod");
		expect(reset.values.collectPeriod).toBe("");
		expect(agentStateToSettings(reset)).not.toHaveProperty("collectPeriod");
	});

	it("converts typed values to YAML types", () => {
		let state = agentSettingsToState();
		state = setAgentField(state, "jobTimeout", "300");
		state = setAgentField(state, "discoveryCycle", "10");
		state = setAgentField(state, "monitorFilters", "a, b");
		state = setAgentField(state, "enrichments", "bmchelix");
		state = { ...state, metricRows: [{ id: "1", key: "hw.site.pue", value: "1.8" }] };
		expect(agentStateToSettings(state)).toEqual({
			discoveryCycle: 10,
			jobTimeout: 300,
			enrichments: ["bmchelix"],
			monitorFilters: ["a", "b"],
			metrics: { "hw.site.pue": 1.8 },
		});
	});

	it("edits the alerting keys and keeps the other alerting settings", () => {
		const settings = { alertingSystemConfig: { disable: true, other: "kept" } };
		const defaults = resolveAgentDefaults({
			alertingSystemConfig: { disable: true, problemTemplate: "Problem on ${FQDN}" },
			jobPoolSize: 20,
		});
		expect(defaults.problemTemplate).toBe("Problem on ${FQDN}");
		expect(defaults.jobPoolSize).toBe("20");
		let state = agentSettingsToState(settings, defaults);
		expect(state.values.alertingDisable).toBe(true);
		expect(state.explicit.problemTemplate).toBeUndefined();
		expect(agentStateToSettings(state)).toEqual(settings);

		state = setAgentField(state, "problemTemplate", "Alert ${MONITOR_NAME}");
		state = resetAgentField(state, "alertingDisable", defaults);
		state = setAgentField(state, "jobPoolSize", "8");
		state = setAgentField(state, "patchDirectory", "/opt/patches");
		expect(agentStateToSettings(state)).toEqual({
			jobPoolSize: 8,
			patchDirectory: "/opt/patches",
			alertingSystemConfig: { other: "kept", problemTemplate: "Alert ${MONITOR_NAME}" },
		});
	});

	it("writes environment-backed values back untouched", () => {
		const settings = {
			enableSelfMonitoring: "${env::SELF_MONITORING:-true}",
			collectPeriod: "${env::PERIOD}",
			metrics: { "hw.site.pue": "${env::PUE:-1.8}" },
			attributes: { site: ["Paris", "Boston"] },
		};
		let state = agentSettingsToState(settings);
		expect(state.values.enableSelfMonitoring).toBe(true);
		state = setAgentField(state, "loggerLevel", "debug");
		expect(agentStateToSettings(state)).toEqual({ ...settings, loggerLevel: "debug" });
		state = setAgentField(state, "enableSelfMonitoring", false);
		expect(agentStateToSettings(state).enableSelfMonitoring).toBe(false);
		// Editing another row keeps the untouched ones as loaded.
		state = {
			...state,
			metricRows: [...state.metricRows, { id: "new", key: "hw.other", value: "2" }],
		};
		expect(agentStateToSettings(state).metrics).toEqual({
			"hw.site.pue": "${env::PUE:-1.8}",
			"hw.other": 2,
		});
	});
});
