import * as React from "react";
import { describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen } from "@testing-library/react";
import { uiConfigApi } from "../../api/ui-config";
import HostTypeField from "./HostTypeField";
import { PROTOCOL_DEFAULTS } from "./protocol-definitions";

vi.mock("../../api/ui-config", () => ({ uiConfigApi: { detectHostType: vi.fn() } }));

const Field = () => {
	const [values, setValues] = React.useState({
		hostType: "",
		hostName: "server1",
		selectedProtocols: ["wmi"],
		protocols: { wmi: PROTOCOL_DEFAULTS.wmi },
	});
	return (
		<HostTypeField
			values={values}
			onChange={(patch) => setValues((prev) => ({ ...prev, ...patch }))}
		/>
	);
};

const chooseType = (name) => {
	fireEvent.mouseDown(screen.getByRole("combobox"));
	fireEvent.click(screen.getByRole("option", { name }));
};

describe("HostTypeField", () => {
	it("shows what Detect now says, until a type is chosen", async () => {
		uiConfigApi.detectHostType.mockResolvedValue({ hostTypes: ["windows"], hostType: "windows" });
		render(<Field />);
		fireEvent.click(screen.getByRole("button", { name: "Detect now" }));
		expect(await screen.findByText("Detected: Windows")).toBeTruthy();

		chooseType(/Storage/);
		expect(screen.queryByText("Detected: Windows")).toBeNull();
		expect(screen.queryByRole("button", { name: "Detect now" })).toBeNull();

		// Back on automatic, the former result does not come back
		chooseType(/Automatic detection/);
		expect(screen.getByRole("button", { name: "Detect now" })).toBeTruthy();
		expect(screen.queryByText("Detected: Windows")).toBeNull();
	});
});
