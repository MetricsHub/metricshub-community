import { afterEach, describe, expect, it, vi } from "vitest";
import { act, cleanup, renderHook, waitFor } from "@testing-library/react";
import { uiConfigApi } from "../../api/ui-config";
import { useHostConfig } from "./useHostConfig";
import { buildHostPayloadFromForm, hostConfigToFormState } from "./host-config-utils";

vi.mock("../../api/ui-config", () => ({
	uiConfigApi: {
		getConnectorCatalog: vi.fn(),
		getResourceDefaults: vi.fn().mockResolvedValue({}),
	},
}));

const connector = (id, hasVariables, tags = []) => ({
	id,
	tags,
	hasVariables,
	appliesToHostTypes: ["linux"],
	requiredProtocols: ["ssh"],
});

const CATALOG = [
	connector("Linux", false, ["system"]),
	connector("LogFiles", true, ["logs"]),
	connector("vLLM", true, ["ai"]),
	{ ...connector("WindowsApp", true), appliesToHostTypes: ["windows"] },
];

const hostConfig = (connectors, additionalConnectors) => ({
	attributes: { "host.name": "srv", "host.type": "linux" },
	protocols: { ssh: { username: "user" } },
	connectors,
	additionalConnectors,
});

afterEach(() => {
	cleanup();
	window.sessionStorage.clear();
});

/** Loads a resource in the form, waits for the catalog, changes the hostname only, and builds what is saved. */
const saveWithNewHostname = async (config) => {
	const initialState = hostConfigToFormState("srv", config);
	const { result } = renderHook(() => useHostConfig({ mode: "edit", initialState }));
	await waitFor(() => expect(result.current.connectorCatalogLoading).toBe(false));
	act(() => result.current.patchState({ hostName: "srv2" }));
	expect(result.current.state.hostName).toContain("srv2");
	return { payload: buildHostPayloadFromForm(result.current.state), result };
};

describe("connector directives of a saved resource", () => {
	// First: the catalog is fetched once per page, only a failure is fetched again
	it("keeps everything when the connector catalog cannot be loaded", async () => {
		uiConfigApi.getConnectorCatalog.mockRejectedValueOnce(new Error("down"));
		const { payload, result } = await saveWithNewHostname(
			hostConfig(["+vLLM", "Linux"], { vLLM: { uses: "vLLM", variables: { gpuUuids: "GPU-1" } } }),
		);
		expect(result.current.connectorCatalogError).toBeTruthy();
		expect([...payload.connectors].sort()).toEqual(["+vLLM", "Linux"]);
		expect(Object.keys(payload.additionalConnectors)).toEqual(["vLLM"]);
	});

	it.each([
		["an instance named after its connector", ["+vLLM"], { vLLM: { uses: "vLLM" } }],
		["an instance with its own ID", ["+appErrors"], { appErrors: { uses: "LogFiles" } }],
		["a connector with variables and no instance", ["!LogFiles", "!vLLM"], undefined],
		["a tag that only connectors with variables have", ["!#ai"], undefined],
		["a connector without variables", ["+Linux"], undefined],
		["an instance in another case", ["+APPERRORS"], { appErrors: { uses: "LogFiles" } }],
		["an instance using its connector in another case", ["+a"], { a: { uses: "logfiles" } }],
		["a connector in another case", ["+LINUX"], undefined],
	])("keeps the directive of %s", async (_, connectors, additionalConnectors) => {
		uiConfigApi.getConnectorCatalog.mockResolvedValue(CATALOG);
		const { payload, result } = await saveWithNewHostname(
			hostConfig(connectors, additionalConnectors),
		);
		expect(result.current.connectorCatalog.length).toBe(3);
		expect([...payload.connectors].sort()).toEqual(connectors);
		expect(Object.keys(payload.additionalConnectors ?? {})).toEqual(
			Object.keys(additionalConnectors ?? {}),
		);
	});

	it("still removes the directive of an instance whose connector does not match the host", async () => {
		uiConfigApi.getConnectorCatalog.mockResolvedValue(CATALOG);
		const { payload } = await saveWithNewHostname(
			hostConfig(["+Linux", "+winApp"], { winApp: { uses: "WindowsApp" } }),
		);
		expect(payload.connectors).toEqual(["+Linux"]);
		expect(payload).not.toHaveProperty("additionalConnectors");
	});
});
