import { describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen, within } from "@testing-library/react";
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
