import * as React from "react";
import { Box, Stack, Tooltip, Typography } from "@mui/material";
import CheckIcon from "@mui/icons-material/Check";
import { protocolStatusDisplay } from "../../utils/host-protocol-health";

/**
 * Prominent section heading for the host config form scroll sections.
 *
 * @param {object} props
 * @param {import("./host-config-sections").FormSectionDescriptor} props.step
 * @param {number} props.stepNumber 1-based index matching the stepper
 * @param {boolean} [props.isCompleted]
 * @param {boolean} [props.isInvalid]
 * @param {boolean} [props.isEdited]
 * @param {string} [props.description]
 * @param {import("../../utils/host-protocol-health").ProtocolStatus} [props.protocolStatus] live status of the protocol, from host.up (single-host edit)
 * @param {React.ReactNode} [props.endAction] optional control aligned with the title row (e.g. delete)
 */
const HostConfigSectionHeader = ({
	step,
	stepNumber,
	isCompleted = false,
	isInvalid = false,
	isEdited = false,
	description,
	protocolStatus,
	endAction,
}) => (
	<Box sx={{ mb: 2.5 }}>
		<Stack direction="row" spacing={1.5} sx={{ alignItems: "flex-start" }}>
			<Box
				sx={{
					width: 34,
					height: 34,
					borderRadius: "50%",
					display: "flex",
					alignItems: "center",
					justifyContent: "center",
					flexShrink: 0,
					fontWeight: 700,
					fontSize: "0.9375rem",
					...(isCompleted && {
						bgcolor: "success.main",
						color: (t) =>
							t.palette.mode === "light" ? t.palette.common.white : t.palette.success.contrastText,
					}),
					...(isEdited &&
						!isCompleted &&
						!isInvalid && {
							bgcolor: "transparent",
							color: "text.secondary",
							border: 1,
							borderColor: "divider",
						}),
					...(!isCompleted &&
						!isInvalid &&
						!isEdited && {
							bgcolor: "transparent",
							color: "text.secondary",
							border: 1,
							borderColor: "divider",
						}),
					...(isInvalid && {
						bgcolor: "error.main",
						color: "error.contrastText",
					}),
				}}
			>
				{isCompleted ? <CheckIcon sx={{ fontSize: 20 }} /> : stepNumber}
			</Box>
			<Box sx={{ minWidth: 0, flex: 1 }}>
				<Stack
					direction="row"
					spacing={1}
					useFlexGap
					sx={{ alignItems: "center", flexWrap: "wrap" }}
				>
					<Typography
						variant="h5"
						sx={{
							fontWeight: 700,
							color: isInvalid ? undefined : isEdited ? "text.secondary" : "text.primary",
							lineHeight: 1.25,
						}}
					>
						{step.label}
					</Typography>
					{protocolStatus !== undefined ? (
						<Tooltip title={protocolStatusDisplay(protocolStatus).label}>
							<Box
								component="span"
								sx={{
									display: "inline-flex",
									alignItems: "center",
									gap: 0.5,
									px: 0.75,
									py: 0.15,
									borderRadius: 1,
									border: 1,
									borderColor: "divider",
								}}
							>
								<Box
									component="span"
									sx={{
										width: 8,
										height: 8,
										borderRadius: "50%",
										bgcolor: protocolStatusDisplay(protocolStatus).color,
										flexShrink: 0,
									}}
								/>
								<Typography variant="caption" sx={{ color: "text.secondary", lineHeight: 1.2 }}>
									host.up
								</Typography>
							</Box>
						</Tooltip>
					) : null}
				</Stack>
				{description ? (
					<Typography variant="body2" sx={{ color: "text.secondary", mt: 0.35, lineHeight: 1.35 }}>
						{description}
					</Typography>
				) : null}
			</Box>
			{endAction ? <Box sx={{ flexShrink: 0, pt: 0.25 }}>{endAction}</Box> : null}
		</Stack>
	</Box>
);

export default HostConfigSectionHeader;
