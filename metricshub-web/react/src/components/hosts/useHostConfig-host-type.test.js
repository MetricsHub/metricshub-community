import { beforeEach, describe, expect, it, vi } from "vitest";
import { act, renderHook, waitFor } from "@testing-library/react";
import { uiConfigApi } from "../../api/ui-config";
import { useHostConfig } from "./useHostConfig";
import { applyProtocolsForHostType, createEmptyHostFormState } from "./host-config-state";
import { hostConfigToFormState } from "./host-config-utils";

vi.mock("../../api/ui-config", () => ({
	uiConfigApi: {
		getConnectorCatalog: vi.fn().mockResolvedValue([]),
		getResourceDefaults: vi.fn(),
	},
}));

beforeEach(() => {
	vi.clearAllMocks();
	window.sessionStorage.clear();
	// The agent attributes set no host.type; the "linux-group" resource group sets linux.
	uiConfigApi.getResourceDefaults.mockImplementation(async (group) =>
		group === "linux-group" ? { hostType: "linux" } : {},
	);
});

describe("applyProtocolsForHostType", () => {
	const state = { ...createEmptyHostFormState(), selectedProtocols: ["wmi", "ssh"] };

	it("drops WMI when the own or the inherited type is not Windows", () => {
		expect(applyProtocolsForHostType(state, "linux").selectedProtocols).toEqual(["ssh"]);
		expect(
			applyProtocolsForHostType({ ...state, hostType: "linux" }, "windows").selectedProtocols,
		).toEqual(["ssh"]);
	});

	it("keeps WMI for Windows or without any type, and configures each protocol", () => {
		expect(
			applyProtocolsForHostType({ ...state, hostType: "windows" }, "linux").selectedProtocols,
		).toEqual(expect.arrayContaining(["wmi", "ssh"]));
		const next = applyProtocolsForHostType(state);
		expect(next.selectedProtocols).toEqual(expect.arrayContaining(["wmi", "ssh"]));
		expect(Object.keys(next.protocols)).toEqual(expect.arrayContaining(["wmi", "ssh"]));
	});
});

describe("host.type inherited by the resource", () => {
	it("takes the type of the agent attributes for a standalone resource", async () => {
		uiConfigApi.getResourceDefaults.mockResolvedValue({ hostType: "storage" });
		const { result } = renderHook(() => useHostConfig({ mode: "create" }));
		await waitFor(() => expect(result.current.effectiveHostType).toBe("storage"));
		expect(result.current.inheritedHostType).toBe("storage");
		expect(uiConfigApi.getResourceDefaults).toHaveBeenCalledWith(undefined);
	});

	it("drops WMI when the resource moves to a group that sets linux", async () => {
		const { result } = renderHook(() => useHostConfig({ mode: "create" }));
		act(() => result.current.patchState({ selectedProtocols: ["wmi"] }));
		expect(result.current.state.selectedProtocols).toEqual(["wmi"]);

		act(() => result.current.patchState({ targetType: "group", resourceGroup: "linux-group" }));
		await waitFor(() => expect(result.current.effectiveHostType).toBe("linux"));
		expect(result.current.state.selectedProtocols).toEqual([]);

		// Its own type still wins over the inherited one
		act(() => result.current.patchState({ hostType: "windows", selectedProtocols: ["wmi"] }));
		expect(result.current.state.selectedProtocols).toEqual(["wmi"]);
	});

	it("leaves the protocols of a loaded resource as they are", async () => {
		const initialState = hostConfigToFormState(
			"srv",
			{ attributes: { "host.name": "srv" }, protocols: { wmi: {} } },
			"linux-group",
		);
		const { result } = renderHook(() => useHostConfig({ mode: "edit", initialState }));
		await waitFor(() => expect(result.current.effectiveHostType).toBe("linux"));
		expect(result.current.state.selectedProtocols).toEqual(["wmi"]);
	});
});
