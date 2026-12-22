import * as React from "react";
import { Alert, Box, MenuItem, Stack } from "@mui/material";
import HostTypeIcon from "./HostTypeIcon";
import HostTypeDetectButton from "./HostTypeDetectButton";
import { COMPACT_ALERT_SX } from "./ProtocolTestButton";
import { LabeledSelect, filledInputNoLabelSx } from "./guided-config-form-primitives";
import {
	formatHostTypeLabel,
	HOST_TYPE_LABELS,
	HOST_TYPE_UI,
	HOST_TYPE_UNSELECTED,
	HOST_TYPES,
} from "./protocol-definitions";

const HOST_TYPE_FIELD_ICON_SIZE = 36;

const hostTypeSelectSx = {
	...filledInputNoLabelSx,
	width: { xs: "100%", sm: "50%" },
	flexShrink: 0,
	"& .MuiFilledInput-input": {
		...filledInputNoLabelSx["& .MuiFilledInput-input"],
		paddingTop: "16px",
		paddingBottom: "16px",
		display: "flex",
		alignItems: "center",
	},
};

/**
 * @param {object} props
 * @param {string} props.hostType "" for no host.type of its own
 * @param {string} [props.inheritedHostType] host.type of the resource group, used when hostType is ""
 */
const HostTypeOption = ({ hostType, inheritedHostType = "" }) => {
	let label = HOST_TYPE_LABELS[hostType] || hostType;
	if (!hostType) {
		label = inheritedHostType
			? `${HOST_TYPE_UI.inheritedOptionLabel}: ${formatHostTypeLabel(inheritedHostType)}`
			: HOST_TYPE_UI.automaticOptionLabel;
	}
	return (
		<Stack direction="row" spacing={1.25} sx={{ alignItems: "center" }}>
			<HostTypeIcon hostType={hostType || inheritedHostType} size={HOST_TYPE_FIELD_ICON_SIZE} />
			<span>{label}</span>
		</Stack>
	);
};

/**
 * The host.type of a resource, at the top of the Connectors step: once the protocols and their
 * credentials are set, Detect now can tell the type, which decides the connectors that match.
 *
 * @param {object} props
 * @param {object} props.values form state (hostType, hostName, selectedProtocols, protocols)
 * @param {string} [props.inheritedHostType] host.type inherited from the resource group or the agent
 * @param {(patch: object) => void} props.onChange
 */
const HostTypeField = ({ values, inheritedHostType = "", onChange }) => {
	const [detection, setDetection] = React.useState(null);
	// MetricsHub detects the type only when none is declared or inherited
	const detectable = !values.hostType && !inheritedHostType;

	return (
		<Box>
			<LabeledSelect
				id="host-config-host-type"
				label={HOST_TYPE_UI.fieldLabel}
				attributeName={HOST_TYPE_UI.attributeName}
				helperText={
					inheritedHostType ? HOST_TYPE_UI.inheritedFieldHelper : HOST_TYPE_UI.fieldHelper
				}
				selectProps={{
					value: values.hostType || HOST_TYPE_UNSELECTED,
					sx: hostTypeSelectSx,
					onChange: (e) => {
						setDetection(null);
						onChange({ hostType: e.target.value });
					},
					renderValue: (selected) => (
						<HostTypeOption
							hostType={String(selected ?? "")}
							inheritedHostType={inheritedHostType}
						/>
					),
				}}
				action={
					detectable ? (
						<HostTypeDetectButton
							hostName={values.hostName}
							selectedProtocols={values.selectedProtocols}
							protocols={values.protocols}
							onResult={setDetection}
						/>
					) : null
				}
			>
				{[HOST_TYPE_UNSELECTED, ...HOST_TYPES].map((t) => (
					<MenuItem key={t} value={t} sx={{ py: 1.5 }}>
						<HostTypeOption hostType={t} inheritedHostType={inheritedHostType} />
					</MenuItem>
				))}
			</LabeledSelect>
			{detectable && detection ? (
				<Alert
					severity={detection.severity}
					sx={{ ...COMPACT_ALERT_SX, mt: 1 }}
					onClose={() => setDetection(null)}
				>
					{detection.message}
				</Alert>
			) : null}
		</Box>
	);
};

export default HostTypeField;
