import { describe, expect, it, vi } from "vitest";
import { render, screen } from "@testing-library/react";
import ProtocolSelectionPanel from "./ProtocolSelectionPanel";

const renderPanel = (props) =>
	render(<ProtocolSelectionPanel onChange={vi.fn()} agentOsType="windows" {...props} />);

const offered = (label) => screen.queryByRole("checkbox", { name: new RegExp(`^${label}\\.`) });

describe("ProtocolSelectionPanel", () => {
	it.each([
		["local", ["Local Commands", "WMI", "WinRM", "IPMI", "Ping \\(ICMP\\)"], ["SSH"]],
		["remote", ["Local Commands", "SSH", "WinRM", "IPMI", "WMI"], []],
		["", ["Local Commands", "SSH", "WinRM", "IPMI", "WMI"], []],
	])(
		"offers the protocols that apply to a host with location %j",
		(hostLocation, shown, hidden) => {
			renderPanel({ hostLocation });
			shown.forEach((label) => expect(offered(label)).toBeInTheDocument());
			hidden.forEach((label) => expect(offered(label)).not.toBeInTheDocument());
		},
	);

	it("keeps a selected protocol that does not apply, and says why", () => {
		renderPanel({ hostLocation: "local", value: ["ssh"] });
		expect(offered("SSH")).toBeChecked();
		expect(screen.getByText("Not needed for the agent's own host")).toBeInTheDocument();
	});

	it("does not warn about a selected protocol that has its own hostname", () => {
		renderPanel({
			hostLocation: "local",
			value: ["ssh"],
			protocolConfigs: { ssh: { hostname: "server1-admin" } },
		});
		expect(offered("SSH")).toBeChecked();
		expect(screen.queryByText("Not needed for the agent's own host")).not.toBeInTheDocument();
	});

	it.each([
		["local", "", true],
		["local", "server1-bmc", false],
		["remote", "", false],
	])(
		"asks for the management card with location %j and IPMI hostname %j: %j",
		(hostLocation, hostname, asked) => {
			renderPanel({ hostLocation, value: ["ipmi"], protocolConfigs: { ipmi: { hostname } } });
			const note = screen.queryByText("Needs the hostname of the management card (BMC)");
			expect(Boolean(note)).toBe(asked);
		},
	);
});
