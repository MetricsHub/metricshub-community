import * as React from "react";
import { Link as RouterLink } from "react-router-dom";
import { Button, CircularProgress, ListItemText, Menu, MenuItem, Tooltip } from "@mui/material";
import ArrowDropDownIcon from "@mui/icons-material/ArrowDropDown";
import ArrowForwardIcon from "@mui/icons-material/ArrowForward";
import { useExplorerResourceReadiness } from "../../hooks/use-explorer-resource-readiness";

/**
 * Link to the guided-config resource in MetricsHub Explorer.
 * Multi-host resources show a menu to pick which monitored host to open.
 *
 * @param {object} props
 * @param {string | null | undefined} props.resourceGroup
 * @param {string} props.hostId
 * @param {Record<string, unknown>} [props.hostConfig]
 * @param {boolean} [props.disabled]
 */
const ShowInExplorerButton = ({ resourceGroup, hostId, hostConfig, disabled = false }) => {
	const [menuAnchor, setMenuAnchor] = React.useState(null);

	const { ready, resourceLinks } = useExplorerResourceReadiness({
		resourceGroup,
		hostId,
		hostConfig,
		enabled: Boolean(hostId),
	});

	if (resourceLinks.length === 0) {
		return null;
	}

	if (!ready) {
		return (
			<Tooltip title="Waiting for the first collection cycle to populate Explorer">
				<span>
					<Button
						size="small"
						disabled
						startIcon={<CircularProgress size={16} thickness={5} color="inherit" />}
						sx={{ flexShrink: 0 }}
					>
						Collecting…
					</Button>
				</span>
			</Tooltip>
		);
	}

	const multiHost = resourceLinks.length > 1;
	const tooltip = multiHost
		? "Choose a monitored host to open in Explorer"
		: "Open this resource in Explorer";

	return (
		<>
			<Tooltip title={tooltip}>
				<span>
					<Button
						size="small"
						endIcon={multiHost ? <ArrowDropDownIcon /> : <ArrowForwardIcon />}
						disabled={disabled}
						{...(multiHost
							? { onClick: (event) => setMenuAnchor(event.currentTarget) }
							: { component: RouterLink, to: resourceLinks[0].path })}
						sx={{ flexShrink: 0 }}
					>
						Show in explorer
					</Button>
				</span>
			</Tooltip>
			{multiHost ? (
				<Menu
					anchorEl={menuAnchor}
					open={Boolean(menuAnchor)}
					onClose={() => setMenuAnchor(null)}
					anchorOrigin={{ vertical: "bottom", horizontal: "right" }}
					transformOrigin={{ vertical: "top", horizontal: "right" }}
					slotProps={{
						paper: {
							sx: { minWidth: 240, maxHeight: 360 },
						},
					}}
				>
					{resourceLinks.map((link) => (
						<MenuItem
							key={link.path}
							component={RouterLink}
							to={link.path}
							onClick={() => setMenuAnchor(null)}
						>
							<ListItemText
								primary={link.label}
								secondary={link.resourceId !== link.label ? link.resourceId : undefined}
								slotProps={{ primary: { noWrap: true }, secondary: { noWrap: true } }}
							/>
						</MenuItem>
					))}
				</Menu>
			) : null}
		</>
	);
};

export default ShowInExplorerButton;
