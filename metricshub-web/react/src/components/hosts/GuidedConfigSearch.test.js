import { describe, expect, it, vi } from "vitest";
import { buildOptions } from "./GuidedConfigSearch";

const hostTypeName = (options, id) => options.find((option) => option.id === id)?.name;

describe("GuidedConfigSearch host type entries", () => {
	const options = buildOptions(
		{
			resources: {
				auto1: { attributes: { "host.name": "a" } },
				lin1: { attributes: { "host.name": "b", "host.type": "linux" } },
			},
			resourceGroups: {
				g: { attributes: { "host.type": "windows" }, resources: { w1: { attributes: {} } } },
				g2: { resources: { u1: { attributes: {} } } },
			},
		},
		vi.fn(),
		vi.fn(),
	);

	it("shows Automatic for a resource without host.type", () => {
		expect(hostTypeName(options, "host-type:standalone:auto1")).toBe("Automatic (auto1)");
		expect(hostTypeName(options, "host-type:g2:u1")).toBe("Automatic (u1)");
	});

	it("shows the declared or inherited host.type", () => {
		expect(hostTypeName(options, "host-type:standalone:lin1")).toBe("linux (lin1)");
		expect(hostTypeName(options, "host-type:g:w1")).toBe("windows (w1)");
	});

	it("shows the host.type of the agent, inherited by the resources", () => {
		const inherited = buildOptions(
			{
				agentHostType: "linux",
				resources: { r1: { attributes: {} } },
				resourceGroups: { g: { resources: { r2: { attributes: {} } } } },
			},
			vi.fn(),
			vi.fn(),
		);
		expect(hostTypeName(inherited, "host-type:standalone:r1")).toBe("linux (r1)");
		expect(hostTypeName(inherited, "host-type:g:r2")).toBe("linux (r2)");
	});

	it("finds an automatic resource by Automatic", () => {
		const entry = options.find((option) => option.id === "host-type:standalone:auto1");
		expect(entry.tokens).toContain("Automatic");
	});
});
