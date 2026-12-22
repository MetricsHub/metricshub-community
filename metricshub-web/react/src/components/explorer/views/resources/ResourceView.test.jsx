import { describe, it, expect } from "vitest";
import { screen } from "@testing-library/react";
import ResourceView from "./ResourceView";
import { renderWithReduxAndRouter } from "../../../../test/test-utils";

describe("ResourceView host type", () => {
	it("shows the detected type as the icon of the resource", () => {
		renderWithReduxAndRouter(<ResourceView resourceName="server-1" isPaused />, {
			initialState: {
				explorer: {
					hierarchy: { resources: [{ name: "server-1" }] },
					currentResource: { name: "server-1", detectedHostTypes: ["linux", "oob"] },
					uiState: {},
				},
			},
		});

		expect(screen.getByRole("img", { name: "Linux" })).toHaveAttribute("title", "Linux");
		expect(screen.queryByText(/oob|Host type/)).not.toBeInTheDocument();
	});

	it("can be refreshed while the automatic refresh is paused", () => {
		renderWithReduxAndRouter(<ResourceView resourceName="server-1" isPaused />, {
			initialState: {
				explorer: {
					hierarchy: { resources: [{ name: "server-1" }] },
					currentResource: { name: "server-1" },
					uiState: {},
				},
			},
		});

		expect(screen.getByRole("button", { name: "Resume Auto-Refresh" })).toBeInTheDocument();
		expect(screen.getByRole("button", { name: "Refresh" })).toBeEnabled();
	});
});

describe("ResourceView errors", () => {
	it("shows the resource fetch error when the hierarchy is already available", () => {
		renderWithReduxAndRouter(<ResourceView resourceName="server-1" isPaused />, {
			initialState: {
				explorer: {
					hierarchy: { resources: [{ name: "server-1" }] },
					loading: false,
					error: null,
					currentResource: null,
					resourceLoading: false,
					resourceError: "Unable to fetch resource details",
				},
			},
		});

		expect(screen.getByText("Unable to fetch resource details")).toBeInTheDocument();
	});

	it("keeps the hierarchy error visible when no hierarchy is available", () => {
		renderWithReduxAndRouter(<ResourceView resourceName="server-1" isPaused />, {
			initialState: {
				explorer: {
					hierarchy: null,
					loading: false,
					error: "Unable to fetch hierarchy",
					currentResource: null,
					resourceLoading: false,
					resourceError: null,
				},
			},
		});

		expect(screen.getByText("Unable to fetch hierarchy")).toBeInTheDocument();
	});
});
