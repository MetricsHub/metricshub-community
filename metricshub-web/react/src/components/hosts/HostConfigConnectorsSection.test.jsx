import { describe, expect, it, vi } from "vitest";
import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import HostConfigConnectorsSection from "./HostConfigConnectorsSection";

// Keep the real cells, but render every row: the grid shows none in Happy DOM, which has no layout.
vi.mock("@mui/x-data-grid", async (importOriginal) => ({
	...(await importOriginal()),
	DataGrid: ({ rows, columns }) =>
		rows.map((row) => (
			<div key={row.id} data-testid={row.directiveRowKey}>
				{columns.map((column) => (
					<div key={column.field}>{column.renderCell?.({ row, id: row.id })}</div>
				))}
			</div>
		)),
}));

const connector = (id, hasVariables) => ({
	id,
	displayName: id,
	hasVariables,
	compatible: true,
	tags: ["system"],
	appliesToHostTypes: ["linux"],
	requiredProtocols: ["ssh"],
});

const renderSection = (props) => {
	const catalog = [connector("Linux", false), connector("LogFiles", true)];
	render(
		<HostConfigConnectorsSection
			detectionMode="manual"
			hostType="linux"
			protocols={["ssh"]}
			catalog={catalog}
			annotatedCatalog={catalog}
			additionalConnectors={{ appErrors: { uses: "LogFiles", force: false, variables: {} } }}
			onChange={vi.fn()}
			{...props}
		/>,
	);
	return (rowKey, name) =>
		within(screen.getByTestId(rowKey)).getByRole("button", { name, exact: true });
};

describe("Exclude button", () => {
	it("is disabled for the additional connector instances only", () => {
		const onChange = vi.fn();
		const button = renderSection({ onChange });
		expect(button("configuration:appErrors", "Exclude").disabled).toBe(true);
		expect(button("configuration:appErrors", "Select").disabled).toBe(false);
		expect(button("configuration:appErrors", "Force").disabled).toBe(false);

		expect(button("connector:Linux", "Exclude").disabled).toBe(false);
		fireEvent.click(button("connector:Linux", "Exclude"));
		expect(onChange).toHaveBeenCalledWith(["!Linux"]);
	});

	it("switches an instance between Select and Force", () => {
		const onConnectorsStatePatch = vi.fn();
		const button = renderSection({ onConnectorsStatePatch });
		fireEvent.click(button("configuration:appErrors", "Force"));
		expect(onConnectorsStatePatch.mock.calls[0][0].additionalConnectors.appErrors.force).toBe(true);
	});
});

describe("Additional connector instances in manual selection", () => {
	it("tells that the other connectors are still detected, until a directive selects some", () => {
		const alert = () => screen.queryByText(/still detected automatically/);
		renderSection({ additionalConnectors: { logs: { uses: "LogFiles" } } });
		expect(alert().textContent).toContain("+logs");
		cleanup();
		renderSection({ selectedDirectives: ["!Linux"] });
		expect(alert()).not.toBeNull();
		cleanup();
		renderSection({ selectedDirectives: ["appErrors"] });
		expect(alert()).toBeNull();
		cleanup();
		renderSection({ additionalConnectors: {} });
		expect(alert()).toBeNull();
	});

	it("shows an instance whose uses has another case than the connector", () => {
		const button = renderSection({ additionalConnectors: { logs: { uses: "logfiles" } } });
		expect(button("configuration:logs", "Force")).toBeTruthy();
	});

	it("keeps the directive of an instance renamed in the dialog", () => {
		const onConnectorsStatePatch = vi.fn();
		renderSection({ onConnectorsStatePatch, selectedDirectives: ["appErrors"] });
		fireEvent.click(
			within(screen.getByTestId("configuration:appErrors")).getByRole("button", { name: /edit/i }),
		);
		fireEvent.change(screen.getByDisplayValue("appErrors"), { target: { value: "newErrors" } });
		fireEvent.click(screen.getByRole("button", { name: "Save" }));
		const patch = onConnectorsStatePatch.mock.calls[0][0];
		expect(patch.connectors).toEqual(["newErrors"]);
		expect(Object.keys(patch.additionalConnectors)).toEqual(["newErrors"]);
	});
});
