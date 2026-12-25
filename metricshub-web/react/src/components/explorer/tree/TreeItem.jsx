import * as React from "react";
import { TreeItem } from "@mui/x-tree-view";
import { Box, Chip, Tooltip, Typography } from "@mui/material";
import PushPinIcon from "@mui/icons-material/PushPin";
import NodeTypeIcons from "./icons/NodeTypeIcons";

/**
 * Presentational label used by explorer tree items.
 *
 * @param {object} props - Component props
 * @param {string} props.name - Display name of the node
 * @param {string} [props.type] - Backend node type
 * @param {string} [props.hostType] - Host type of a resource
 * @param {boolean} props.isFolder - Whether the node represents a folder/branch
 * @param {boolean} [props.isSelected] - Whether the node is currently selected
 * @param {string} [props.badge] - Optional badge ("draft" shows the Draft chip)
 * @param {React.ReactNode} [props.right] - Optional right-aligned adornment
 */
const ExplorerTreeItemLabel = React.memo(function ExplorerTreeItemLabel({
	name,
	type,
	hostType,
	isFolder,
	isSelected,
	badge,
	right,
	disabled = false,
	disabledTitle,
}) {
	const label = (
		<Box
			sx={{
				width: "100%",
				display: "flex",
				alignItems: "center",
				justifyContent: "space-between",
				pr: 1,
				// Read-only nodes (configured outside metricshub-ui.yaml) are dimmed and not clickable.
				...(disabled ? { opacity: 0.5, cursor: "default" } : {}),
			}}
		>
			<Box sx={{ display: "flex", alignItems: "center", minWidth: 0, gap: 1 }}>
				<NodeTypeIcons type={type} name={name} hostType={hostType} />
				<Typography
					component="span"
					noWrap
					title={name}
					sx={{
						fontWeight: isSelected ? "bold" : isFolder ? 500 : 470,
						overflow: "hidden",
						textOverflow: "ellipsis",
						...(disabled ? { color: "text.disabled" } : {}),
					}}
				>
					{name}
				</Typography>
				{badge === "draft" ? (
					<Chip
						label="Draft"
						size="small"
						color="secondary"
						icon={<PushPinIcon style={{ fontSize: 12 }} />}
						sx={{
							height: 18,
							fontSize: "0.65rem",
							flexShrink: 0,
							"& .MuiChip-label": { px: 0.75 },
						}}
					/>
				) : null}
			</Box>
			{right || null}
		</Box>
	);

	if (disabled && disabledTitle) {
		return (
			<Tooltip title={disabledTitle} placement="right">
				{label}
			</Tooltip>
		);
	}
	return label;
});

/**
 * Renders a single explorer tree item and its children.
 *
 * @param {object} props - Component props
 * @param {{ id: string, name: string, type?: string, children?: any[], isExpandable?: boolean }} props.node - Normalized explorer node
 * @param {string|null} [props.selectedNodeId] - The ID of the currently selected node
 * @param {React.ReactNode} [props.right] - Optional right-aligned adornment
 */
const ExplorerTreeItem = React.memo(function ExplorerTreeItem({ node, selectedNodeId, right }) {
	const isFolder = !!node.isExpandable;
	const isSelected = node.id === selectedNodeId;

	return (
		<TreeItem
			itemId={node.id}
			label={
				<ExplorerTreeItemLabel
					name={node.name}
					type={node.type}
					hostType={node.hostType}
					isFolder={isFolder}
					isSelected={isSelected}
					badge={node.badge}
					right={right}
					disabled={node.disabled}
					disabledTitle={node.disabledTitle}
				/>
			}
			slotProps={{ content: { sx: { width: "100%" } } }}
		>
			{isFolder &&
				Array.isArray(node.children) &&
				node.children.map((c) => (
					<ExplorerTreeItem key={c.id} node={c} selectedNodeId={selectedNodeId} />
				))}
		</TreeItem>
	);
});

export default ExplorerTreeItem;
