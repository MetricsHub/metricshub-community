import * as React from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { act, render, screen } from "@testing-library/react";
import { uiConfigApi } from "../../api/ui-config";
import HostsHostEditPanel from "./HostsHostEditPanel";

vi.mock("../../api/ui-config", () => ({
	uiConfigApi: { addHost: vi.fn(), deleteGroupedHost: vi.fn(), deleteStandaloneHost: vi.fn() },
}));
vi.mock("../../hooks/use-snackbar", () => ({ useSnackbar: () => ({ show: vi.fn() }) }));
vi.mock("../../hooks/use-hosts-protocol-health", () => ({
	useHostsProtocolHealth: () => ({ healthByHostId: {} }),
}));
vi.mock("./ShowInExplorerButton", () => ({ default: () => null }));
// The form itself is not under test: keep what the panel gives it
let form;
vi.mock("./HostConfigPage", () => ({
	default: (props) => {
		form = props;
		return null;
	},
}));

const resource = { attributes: { "host.name": "server1" }, protocols: {} };
const snapshot = {
	resources: { alone: resource },
	resourceGroups: { paris: { resources: { server1: resource } }, lyon: { resources: {} } },
};
const added = { from: "add" };
const deleted = { from: "delete" };
const onSnapshotChange = vi.fn();

const open = (view) =>
	render(
		<HostsHostEditPanel
			snapshot={snapshot}
			view={view}
			busy={false}
			onBusyChange={vi.fn()}
			onSnapshotChange={onSnapshotChange}
			onNavigate={vi.fn()}
			onDeleteGroupedHost={vi.fn()}
			onDeleteStandaloneHost={vi.fn()}
		/>,
	);
const openGrouped = () => open({ type: "groupedHost", groupName: "paris", hostId: "server1" });
const save = (patch) => act(() => form.onSubmit({ ...form.initialState, ...patch }));

describe("HostsHostEditPanel", () => {
	beforeEach(() => {
		vi.clearAllMocks();
		uiConfigApi.addHost.mockResolvedValue(added);
		uiConfigApi.deleteGroupedHost.mockResolvedValue(deleted);
		uiConfigApi.deleteStandaloneHost.mockResolvedValue(deleted);
	});

	it("keeps the resource when the edit is refused", async () => {
		uiConfigApi.addHost.mockRejectedValue(new Error("Invalid collect period"));
		openGrouped();
		await act(async () => {
			await expect(form.onSubmit({ ...form.initialState, hostId: "renamed" })).rejects.toThrow();
		});
		expect(screen.getByText("Invalid collect period")).toBeTruthy();
		expect(uiConfigApi.deleteGroupedHost).not.toHaveBeenCalled();
		expect(onSnapshotChange).not.toHaveBeenCalled();
	});

	it.each([
		["a group", { type: "groupedHost", groupName: "paris", hostId: "server1" }],
		["no group", { type: "standaloneHost", hostId: "alone" }],
	])("replaces a resource of %s without deleting it", async (_, view) => {
		open(view);
		await save({ hostType: "linux" });
		expect(uiConfigApi.deleteGroupedHost).not.toHaveBeenCalled();
		expect(uiConfigApi.deleteStandaloneHost).not.toHaveBeenCalled();
		expect(onSnapshotChange).toHaveBeenCalledExactlyOnceWith(added);
	});

	it.each([
		["renamed", { hostId: "renamed" }],
		["moved to another group", { resourceGroup: "lyon" }],
		["moved out of its group", { targetType: "standalone", resourceGroup: "" }],
	])("deletes the previous entry of a resource that is %s, once added", async (_, patch) => {
		openGrouped();
		await save(patch);
		expect(uiConfigApi.deleteGroupedHost).toHaveBeenCalledExactlyOnceWith("paris", "server1");
		expect(uiConfigApi.addHost.mock.invocationCallOrder[0]).toBeLessThan(
			uiConfigApi.deleteGroupedHost.mock.invocationCallOrder[0],
		);
		expect(onSnapshotChange).toHaveBeenCalledExactlyOnceWith(deleted);
	});

	it("deletes the previous entry of a resource that is moved into a group", async () => {
		open({ type: "standaloneHost", hostId: "alone" });
		await save({ targetType: "group", resourceGroup: "paris" });
		expect(uiConfigApi.deleteStandaloneHost).toHaveBeenCalledExactlyOnceWith("alone");
		expect(onSnapshotChange).toHaveBeenCalledExactlyOnceWith(deleted);
	});
});
