import { beforeEach, describe, expect, it, vi } from "vitest";
import { act, renderHook, waitFor } from "@testing-library/react";
import { uiConfigApi } from "../../api/ui-config";
import { useHostConfig } from "./useHostConfig";
import {
	applyProtocolConfigs,
	createEmptyHostFormState,
	getFormSectionFingerprint,
} from "./host-config-state";
import { hostConfigToFormState } from "./host-config-utils";
import { buildFormSections } from "./host-config-sections";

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

describe("applyProtocolConfigs", () => {
	it("keeps every protocol, whatever the type, and configures each one", () => {
		// The host type comes after the protocols: it never removes one
		const next = applyProtocolConfigs({
			...createEmptyHostFormState(),
			hostType: "linux",
			selectedProtocols: ["wmi", "ssh"],
		});
		expect(next.selectedProtocols).toEqual(expect.arrayContaining(["wmi", "ssh"]));
		expect(Object.keys(next.protocols)).toEqual(expect.arrayContaining(["wmi", "ssh"]));
	});
});

describe("buildFormSections", () => {
	const lastStep = (selectedProtocols) => buildFormSections({ selectedProtocols }).at(-1);

	it("ends with Host Type and Connectors", () => {
		expect(lastStep(["ssh", "ping"])).toMatchObject({
			label: "Host Type and Connectors",
			hostTypeOnly: false,
		});
	});

	it("keeps the host type of a Ping-only resource, without connectors", () => {
		expect(lastStep(["ping"])).toMatchObject({
			type: "connectors",
			label: "Host Type",
			hostTypeOnly: true,
		});
	});

	it("has no such step before a protocol is selected", () => {
		expect(lastStep([]).type).toBe("basics");
	});
});

describe("Ping-only resource", () => {
	it("does not check a connector selection it does not show", () => {
		const { result } = renderHook(() => useHostConfig({ mode: "create" }));
		act(() =>
			result.current.patchState({
				hostName: "srv",
				hostId: "srv",
				selectedProtocols: ["ping"],
				connectorDetectionMode: "manual",
			}),
		);
		const index = result.current.steps.findIndex((step) => step.type === "connectors");
		let valid;
		act(() => {
			valid = result.current.validateStepIndex(index);
		});
		expect(valid).toBe(true);
	});
});

describe("getFormSectionFingerprint", () => {
	it("counts the host type in the step that shows it: Host Type and Connectors", () => {
		const state = createEmptyHostFormState();
		const typed = { ...state, hostType: "linux" };
		const basics = { type: "basics" };
		const connectors = { type: "connectors" };
		expect(getFormSectionFingerprint(typed, basics)).toBe(getFormSectionFingerprint(state, basics));
		expect(getFormSectionFingerprint(typed, connectors)).not.toBe(
			getFormSectionFingerprint(state, connectors),
		);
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

	it("keeps the protocols when the resource moves to a group that sets linux", async () => {
		const { result } = renderHook(() => useHostConfig({ mode: "create" }));
		act(() => result.current.patchState({ selectedProtocols: ["wmi"] }));

		act(() => result.current.patchState({ targetType: "group", resourceGroup: "linux-group" }));
		await waitFor(() => expect(result.current.effectiveHostType).toBe("linux"));
		expect(result.current.state.selectedProtocols).toEqual(["wmi"]);

		// Nor does a type of its own remove them
		act(() => result.current.patchState({ hostType: "storage" }));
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
