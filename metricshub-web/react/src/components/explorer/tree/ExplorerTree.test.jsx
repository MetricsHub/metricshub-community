/**
 * Component tests for ExplorerTree
 */
import { describe, it, expect, vi, beforeEach } from "vitest";
import * as React from "react";
import { act, screen, waitFor, fireEvent } from "@testing-library/react";
import ExplorerTree from "./ExplorerTree";
import { renderWithReduxAndRouter } from "../../../test/test-utils";
import { fetchExplorerHierarchy } from "../../../store/thunks/explorer-thunks";

const mockHierarchySimple = {
	name: "RootGroup",
	type: "resource-group",
	resources: [{ name: "Res-1", type: "resource" }],
	resourceGroups: [{ name: "SubGroupA", type: "resource-group", children: [] }],
};

describe("ExplorerTree", () => {
	beforeEach(() => {
		vi.clearAllMocks();
	});

	it.each(["pc-elyes", "localhost"])(
		"uses the resource ID for display and navigation when host.name is %s",
		async (hostname) => {
			const onResourceFocus = vi.fn();
			const hierarchy = {
				name: "Agent",
				type: "agent",
				resources: [
					{ name: "local-resource", type: "resource", attributes: { "host.name": hostname } },
				],
			};
			renderWithReduxAndRouter(
				<ExplorerTree
					onResourceFocus={onResourceFocus}
					selectedNodeId="root/Agent/local-resource"
				/>,
				{
					initialState: { explorer: { hierarchy, loading: false, error: null } },
				},
			);
			fireEvent.click(await screen.findByText("local-resource"));
			expect(screen.queryByText(hostname)).not.toBeInTheDocument();
			expect(onResourceFocus).toHaveBeenCalledWith(
				expect.objectContaining({ name: "local-resource", id: "root/Agent/local-resource" }),
				expect.objectContaining({ name: "Agent" }),
			);
			expect(screen.getByText("local-resource").closest("[data-selected]")).not.toBeNull();
		},
	);

	it("renders child nodes from merged collections", async () => {
		const initialState = {
			explorer: {
				hierarchy: mockHierarchySimple,
				loading: false,
				error: null,
				lastUpdatedAt: Date.now(),
			},
		};

		renderWithReduxAndRouter(<ExplorerTree />, { initialState });

		// Root label
		expect(await screen.findByText("RootGroup")).toBeInTheDocument();
		// Because all expandable nodes are expanded by default, children should be visible
		expect(await screen.findByText("Res-1")).toBeInTheDocument();
		expect(await screen.findByText("SubGroupA")).toBeInTheDocument();
	});

	it("shows loading indicator when loading and no data", async () => {
		const initialState = {
			explorer: { hierarchy: null, loading: true, error: null, lastUpdatedAt: null },
		};

		renderWithReduxAndRouter(<ExplorerTree />, { initialState });

		expect(await screen.findByText(/Loading hierarchy/i)).toBeInTheDocument();
	});

	it("renders error message when error and no data", async () => {
		const initialState = {
			explorer: { hierarchy: null, loading: false, error: "boom", lastUpdatedAt: null },
		};
		renderWithReduxAndRouter(<ExplorerTree />, { initialState });
		expect(await screen.findByText(/Failed to load hierarchy: boom/i)).toBeInTheDocument();
	});

	it("expands all expandable nodes by default", async () => {
		const initialState = {
			explorer: {
				hierarchy: mockHierarchySimple,
				loading: false,
				error: null,
				lastUpdatedAt: Date.now(),
			},
		};

		renderWithReduxAndRouter(<ExplorerTree />, { initialState });

		// Wait for tree to render
		await waitFor(() => {
			expect(screen.getByText("RootGroup")).toBeInTheDocument();
		});

		// All expandable nodes should be visible
		expect(screen.getByText("RootGroup")).toBeInTheDocument();
		expect(screen.getByText("Res-1")).toBeInTheDocument();
		expect(screen.getByText("SubGroupA")).toBeInTheDocument();
	});

	it("shows what a refresh adds, and keeps collapsed what the user collapsed", async () => {
		const group = (name, resource) => ({
			name,
			type: "resource-group",
			resources: [{ name: resource, type: "resource" }],
		});
		const hierarchy = { name: "Agent", type: "agent", resourceGroups: [group("Paris", "web")] };
		const { store } = renderWithReduxAndRouter(<ExplorerTree />, {
			initialState: { explorer: { hierarchy, loading: false, error: null } },
		});
		const paris = () => screen.getByText("Paris").closest("[role=treeitem]");
		fireEvent.click(paris().querySelector(".MuiTreeItem-iconContainer"));
		expect(paris()).toHaveAttribute("aria-expanded", "false");

		act(() => {
			store.dispatch({
				type: fetchExplorerHierarchy.fulfilled.type,
				payload: { ...hierarchy, resourceGroups: [group("Paris", "web"), group("Rome", "db")] },
			});
		});

		expect(screen.getByText("db")).toBeInTheDocument();
		expect(paris()).toHaveAttribute("aria-expanded", "false");
	});

	it("accepts selectedNodeId prop without errors", async () => {
		const initialState = {
			explorer: {
				hierarchy: mockHierarchySimple,
				loading: false,
				error: null,
				lastUpdatedAt: Date.now(),
			},
		};

		const selectedNodeId = "root/RootGroup/Res-1";

		renderWithReduxAndRouter(<ExplorerTree selectedNodeId={selectedNodeId} />, { initialState });

		// Wait for tree to render - should not throw
		await waitFor(() => {
			expect(screen.getByText("RootGroup")).toBeInTheDocument();
		});

		// Tree should render normally
		expect(screen.getByText("RootGroup")).toBeInTheDocument();
	});

	it("handles null selectedNodeId gracefully", async () => {
		const initialState = {
			explorer: {
				hierarchy: mockHierarchySimple,
				loading: false,
				error: null,
				lastUpdatedAt: Date.now(),
			},
		};

		renderWithReduxAndRouter(<ExplorerTree selectedNodeId={null} />, { initialState });

		// Wait for tree to render
		await waitFor(() => {
			expect(screen.getByText("RootGroup")).toBeInTheDocument();
		});

		// Tree should render normally without selection
		expect(screen.getByText("RootGroup")).toBeInTheDocument();
	});
});
