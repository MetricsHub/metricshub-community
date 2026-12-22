import { describe, expect, it, vi } from "vitest";
import { fireEvent, screen } from "@testing-library/react";
import ShowInExplorerButton from "./ShowInExplorerButton";
import { renderWithRouter } from "../../test/test-utils";

vi.mock("../../hooks/use-explorer-resource-readiness", async () => {
	const { getExplorerResourceLinks } = await import("./host-explorer-links");
	return {
		useExplorerResourceReadiness: (params) => ({
			ready: true,
			resourceLinks: getExplorerResourceLinks(params),
		}),
	};
});

describe("ShowInExplorerButton", () => {
	it("links to the resource in the same tab", () => {
		renderWithRouter(<ShowInExplorerButton resourceGroup={null} hostId="server-1" />);
		const link = screen.getByRole("link", { name: /Open this resource|Show in explorer/ });
		expect(link).toHaveAttribute("href", "/explorer/resources/server-1");
		expect(link).not.toHaveAttribute("target");
	});

	it("links to each host of a multi-host resource", () => {
		renderWithRouter(
			<ShowInExplorerButton
				resourceGroup="Paris"
				hostId="web"
				hostConfig={{ attributes: { "host.name": ["a", "b"] } }}
			/>,
		);
		fireEvent.click(screen.getByRole("button"));
		const links = screen.getAllByRole("menuitem");
		expect(links.map((link) => link.getAttribute("href"))).toEqual([
			"/explorer/resource-groups/Paris/resources/web-1-a",
			"/explorer/resource-groups/Paris/resources/web-2-b",
		]);
	});
});
