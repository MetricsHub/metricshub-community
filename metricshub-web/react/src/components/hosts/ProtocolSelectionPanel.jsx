import * as React from "react";
import CheckCircleIcon from "@mui/icons-material/CheckCircle";
import RadioButtonUncheckedIcon from "@mui/icons-material/RadioButtonUnchecked";
import { alpha, Box, Chip, FormControl, FormHelperText, Stack, Typography } from "@mui/material";
import {
	isProtocolAvailableForHostLocation,
	isProtocolAvailableOnAgentOs,
	PROTOCOL_OPTIONS,
} from "./protocol-definitions";
import { getProtocolPickerMetadata } from "./protocol-picker-metadata";
import { guidedConfigRowHoverBg } from "./guided-config-ui-tokens";
import { guidedConfigFieldLabelSx } from "./guided-config-form-primitives";

const DEFAULT_HELPER =
	"Select at least one protocol. Each choice unlocks a dedicated configuration step in this wizard.";

/**
 * @param {boolean} selected
 * @param {boolean} [error]
 */
const protocolCardSx =
	(selected, error = false) =>
	(theme) => ({
		display: "flex",
		alignItems: "flex-start",
		gap: 1.25,
		width: "100%",
		minHeight: 76,
		p: 1.5,
		textAlign: "left",
		borderRadius: 1.5,
		border: 2,
		borderColor: error
			? theme.palette.error.main
			: selected
				? theme.palette.primary.main
				: theme.palette.divider,
		bgcolor: selected ? alpha(theme.palette.primary.main, 0.08) : "transparent",
		color: "text.primary",
		cursor: "pointer",
		transition: theme.transitions.create(["border-color", "background-color", "box-shadow"], {
			duration: theme.transitions.duration.shorter,
		}),
		boxShadow: selected ? `0 0 0 1px ${alpha(theme.palette.primary.main, 0.2)}` : "none",
		"&:hover": {
			borderColor: selected ? theme.palette.primary.main : theme.palette.primary.light,
			bgcolor: selected
				? alpha(theme.palette.primary.main, 0.12)
				: guidedConfigRowHoverBg(theme, true, true),
		},
		"&:focus-visible": {
			outline: `2px solid ${theme.palette.primary.main}`,
			outlineOffset: 2,
		},
	});

const protocolIconBoxSx = (selected) => (theme) => ({
	width: 40,
	height: 40,
	borderRadius: 1.25,
	display: "flex",
	alignItems: "center",
	justifyContent: "center",
	flexShrink: 0,
	bgcolor: selected
		? alpha(theme.palette.primary.main, 0.16)
		: alpha(theme.palette.text.primary, theme.palette.mode === "dark" ? 0.08 : 0.06),
	color: selected ? "primary.main" : "text.secondary",
});

/**
 * Card-based multi-select protocol picker for resource configuration.
 *
 * @param {object} props
 * @param {string[]} props.value
 * @param {(ids: string[]) => void} props.onChange
 * @param {boolean} [props.error]
 * @param {string} [props.helperText]
 * @param {string} [props.agentOsType] os.type of the agent host; gates agent-OS-bound protocols (WMI)
 * @param {Record<string, { hostname?: string | string[] }>} [props.protocolConfigs] settings of the protocols; one with its own hostname is not judged on the resource's
 * @param {"local" | "remote" | ""} [props.hostLocation] whether the resource is the agent's own host; gates OS Command, SSH and WinRM
 */
const ProtocolSelectionPanel = ({
	value = [],
	onChange,
	error = false,
	helperText,
	agentOsType = "",
	hostLocation = "",
	protocolConfigs = {},
}) => {
	const selectedSet = React.useMemo(() => new Set(value || []), [value]);
	// Protocols the agent OS cannot run (WMI on a non-Windows agent) and those that do not
	// apply to the host (SSH on the agent's own host) are not offered at all; one already
	// selected stays visible so the user can deselect it.
	const protocolOptions = React.useMemo(
		() =>
			PROTOCOL_OPTIONS.filter(
				(protocol) =>
					(isProtocolAvailableOnAgentOs(protocol.id, agentOsType) &&
						isProtocolAvailableForHostLocation(protocol.id, hostLocation)) ||
					selectedSet.has(protocol.id),
			),
		[agentOsType, hostLocation, selectedSet],
	);

	const toggle = (protocolId) => {
		const next = new Set(selectedSet);
		if (next.has(protocolId)) {
			next.delete(protocolId);
		} else {
			next.add(protocolId);
		}
		onChange([...next]);
	};

	const selectedCount = selectedSet.size;

	return (
		<FormControl component="fieldset" variant="standard" fullWidth error={error} required>
			<Box>
				<Stack
					direction={{ xs: "column", sm: "row" }}
					spacing={1}
					sx={{
						alignItems: { xs: "flex-start", sm: "center" },
						justifyContent: "space-between",
						mb: 1.25,
					}}
				>
					<Box>
						<Typography component="legend" sx={guidedConfigFieldLabelSx}>
							Protocols
							<Box component="span" sx={{ color: "error.main", ml: 0.25 }}>
								*
							</Box>
						</Typography>
						<Typography variant="body2" sx={{ color: "text.secondary", mt: 0.25 }}>
							{DEFAULT_HELPER}
						</Typography>
					</Box>
					{selectedCount > 0 ? (
						<Chip
							size="small"
							color="primary"
							variant="outlined"
							label={`${selectedCount} selected`}
							sx={{ fontWeight: 600 }}
						/>
					) : null}
				</Stack>

				<Box
					role="group"
					aria-label="Protocols"
					sx={{
						display: "grid",
						// As many columns as the panel has room for
						gridTemplateColumns: "repeat(auto-fill, minmax(min(210px, 100%), 1fr))",
						gap: 1.25,
					}}
				>
					{protocolOptions.map((protocol) => {
						const selected = selectedSet.has(protocol.id);
						const metadata = getProtocolPickerMetadata(protocol.id);
						const { Icon } = metadata;
						const hasOwnHostname = [].concat(protocolConfigs[protocol.id]?.hostname).some(Boolean);
						const applicable =
							isProtocolAvailableForHostLocation(protocol.id, hostLocation) || hasOwnHostname;
						// The agent reaches its own management card at another address than the host's
						const needsCardHostname =
							protocol.id === "ipmi" && hostLocation === "local" && !hasOwnHostname;
						const notApplicable =
							hostLocation === "local"
								? "Not needed for the agent's own host"
								: "Runs commands on the agent, not on this host";
						const applicableSummary = needsCardHostname
							? "Needs the hostname of the management card (BMC)"
							: metadata.summary;
						const summary = applicable ? applicableSummary : notApplicable;
						return (
							<Box
								key={protocol.id}
								component="button"
								type="button"
								role="checkbox"
								aria-checked={selected}
								aria-label={`${protocol.label}. ${summary}`}
								onClick={() => toggle(protocol.id)}
								sx={protocolCardSx(selected, error && !selected && selectedCount === 0)}
							>
								<Box sx={protocolIconBoxSx(selected)}>
									<Icon sx={{ fontSize: 22 }} />
								</Box>
								<Box sx={{ flex: 1, minWidth: 0, pt: 0.25 }}>
									<Stack direction="row" spacing={0.75} sx={{ alignItems: "flex-start" }}>
										<Typography
											variant="body2"
											sx={{ fontWeight: selected ? 700 : 600, flex: 1, lineHeight: 1.3 }}
										>
											{protocol.label}
										</Typography>
										{selected ? (
											<CheckCircleIcon color="primary" sx={{ fontSize: 20, mt: "-1px" }} />
										) : (
											<RadioButtonUncheckedIcon
												sx={{ fontSize: 20, mt: "-1px", color: "action.disabled" }}
											/>
										)}
									</Stack>
									<Typography
										variant="caption"
										sx={{
											color: applicable ? "text.secondary" : "warning.main",
											display: "block",
											mt: 0.5,
											lineHeight: 1.35,
										}}
									>
										{summary}
									</Typography>
								</Box>
							</Box>
						);
					})}
				</Box>
			</Box>
			{error && helperText ? <FormHelperText sx={{ mt: 1 }}>{helperText}</FormHelperText> : null}
		</FormControl>
	);
};

export default ProtocolSelectionPanel;
