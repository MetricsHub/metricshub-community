import * as React from "react";
import { Box, Chip, Stack, Tooltip, Typography } from "@mui/material";
import { protocolChipSx } from "./protocol-chip-sx";
import { protocolStatusDisplay } from "../../utils/host-protocol-health";

/**
 * Protocol badge with the optional status of the protocol (from metricshub.host.up).
 *
 * @param {object} props
 * @param {string} props.protocol
 * @param {import("../../utils/host-protocol-health").ProtocolStatus} [props.status]
 */
const ProtocolChip = ({ protocol, status }) => (
	<Tooltip title={`${protocol}: ${protocolStatusDisplay(status).label}`}>
		<Chip
			size="small"
			label={
				<Box component="span" sx={{ display: "inline-flex", alignItems: "center", gap: 0.75 }}>
					<Box
						component="span"
						sx={{
							width: 10,
							height: 10,
							borderRadius: "50%",
							bgcolor: protocolStatusDisplay(status).color,
							flexShrink: 0,
							boxShadow: (theme) =>
								status ? `0 0 0 1px ${theme.palette.background.paper}` : "none",
						}}
					/>
					<span>{protocol}</span>
				</Box>
			}
			variant="outlined"
			sx={{
				...protocolChipSx(protocol),
				"&.MuiChip-outlined": {
					bgcolor: "transparent",
					backgroundColor: "transparent",
				},
			}}
		/>
	</Tooltip>
);

/**
 * @param {object} props
 * @param {string[]} [props.protocols]
 * @param {Record<string, import("../../utils/host-protocol-health").ProtocolStatus>} [props.healthByProtocol]
 */
export const ProtocolChips = ({ protocols, healthByProtocol }) => {
	if (!protocols?.length) {
		return null;
	}
	return (
		<>
			{protocols.map((p) => (
				<ProtocolChip key={p} protocol={p} status={healthByProtocol?.[p]} />
			))}
		</>
	);
};

/**
 * Right-aligned protocol chips with the protocol statuses (resource-level only).
 *
 * @param {object} props
 * @param {string[]} [props.protocols]
 * @param {Record<string, import("../../utils/host-protocol-health").ProtocolStatus>} [props.healthByProtocol]
 */
export const ProtocolChipsRow = ({ protocols, healthByProtocol }) => {
	if (!protocols?.length) {
		return (
			<Typography variant="caption" sx={{ color: "text.secondary", whiteSpace: "nowrap" }}>
				No protocols
			</Typography>
		);
	}
	return (
		<Box
			sx={{
				display: "flex",
				flexWrap: "wrap",
				gap: 0.5,
				justifyContent: "flex-end",
				maxWidth: "100%",
			}}
		>
			<ProtocolChips protocols={protocols} healthByProtocol={healthByProtocol} />
		</Box>
	);
};

/**
 * Compact status dots (one per protocol) for host rows.
 *
 * @param {object} props
 * @param {string[]} [props.protocols]
 * @param {Record<string, import("../../utils/host-protocol-health").ProtocolStatus>} [props.healthByProtocol]
 */
export const ProtocolHealthDots = ({ protocols, healthByProtocol }) => {
	if (!protocols?.length) {
		return null;
	}
	return (
		<Stack
			direction="row"
			spacing={0.75}
			useFlexGap
			sx={{ alignItems: "center", flexWrap: "wrap" }}
		>
			{protocols.map((protocol) => {
				const { color, label } = protocolStatusDisplay(healthByProtocol?.[protocol]);
				return (
					<Tooltip key={protocol} title={`${protocol}: ${label}`}>
						<Box
							component="span"
							aria-label={`${protocol} ${label.toLowerCase()}`}
							sx={{
								width: 10,
								height: 10,
								borderRadius: "50%",
								bgcolor: color,
								flexShrink: 0,
								display: "inline-block",
								boxShadow: (theme) => `0 0 0 1px ${theme.palette.divider}`,
							}}
						/>
					</Tooltip>
				);
			})}
		</Stack>
	);
};

export default ProtocolChip;
