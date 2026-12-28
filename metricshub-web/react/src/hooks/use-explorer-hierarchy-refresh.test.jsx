import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { act } from "@testing-library/react";
import { useExplorerHierarchyRefresh } from "./use-explorer-hierarchy-refresh";
import { explorerApi } from "../api/explorer";
import { renderWithRedux } from "../test/test-utils";

vi.mock("../api/explorer", () => ({ explorerApi: { getHierarchy: vi.fn() } }));

const Probe = () => {
	useExplorerHierarchyRefresh();
	return null;
};

describe("useExplorerHierarchyRefresh", () => {
	beforeEach(() => vi.useFakeTimers());
	afterEach(() => vi.useRealTimers());

	it("loads the hierarchy, refreshes it also after a failure, and stops with the page", async () => {
		explorerApi.getHierarchy
			.mockResolvedValueOnce({ name: "first" })
			.mockRejectedValueOnce(new Error("down"))
			.mockResolvedValue({ name: "last" });
		const { store, unmount } = renderWithRedux(<Probe />);
		await act(() => vi.advanceTimersByTimeAsync(0));
		expect(store.getState().explorer.hierarchy).toEqual({ name: "first" });

		await act(() => vi.advanceTimersByTimeAsync(10_000));
		expect(store.getState().explorer.hierarchy).toEqual({ name: "first" });

		await act(() => vi.advanceTimersByTimeAsync(10_000));
		expect(store.getState().explorer.hierarchy).toEqual({ name: "last" });

		unmount();
		await vi.advanceTimersByTimeAsync(60_000);
		expect(explorerApi.getHierarchy).toHaveBeenCalledTimes(3);
	});
});
