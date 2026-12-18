import * as React from "react";
import { Box, MenuItem, Stack } from "@mui/material";
import DnsOutlinedIcon from "@mui/icons-material/DnsOutlined";
import SettingsInputHdmiIcon from "@mui/icons-material/SettingsInputHdmi";
import HostNameChipInput from "./HostNameChipInput";
import HostTypeIcon from "./HostTypeIcon";
import HostTypeDetectButton from "./HostTypeDetectButton";
import ProtocolSelectionPanel from "./ProtocolSelectionPanel";
// Revert to chip grid: import ProtocolSelectionGridLegacy as ProtocolSelectionPanel from "./ProtocolSelectionGrid.legacy";
import ResourceGroupPlacementCombobox from "./ResourceGroupPlacementCombobox";
import ResourceAdvancedOptionsSection from "./ResourceAdvancedOptionsSection";
import { createEmptyResourceAdvancedState } from "./resource-config-fields";
import { getHostNames } from "./host-config-utils";
import { useAgentOsType } from "../../hooks/use-agent-os-type";
import {
	FormSection,
	LabeledSelect,
	LabeledTextField,
	filledInputNoLabelSx,
} from "./guided-config-form-primitives";
import {
	filterSelectedProtocolsForHostType,
	formatHostTypeLabel,
	HOST_TYPE_LABELS,
	HOST_TYPE_UI,
	HOST_TYPE_UNSELECTED,
	HOST_TYPES,
} from "./protocol-definitions";

const HOST_TYPE_FIELD_ICON_SIZE = 36;

const hostTypeSelectSx = {
	...filledInputNoLabelSx,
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
 * First form section: host identity and placement.
 *
 * @param {object} props
 * @param {object} props.values
 * @param {string} [props.inheritedHostType] host.type inherited from the resource group or the agent
 * @param {object | null} [props.inheritedDefaults] defaults inherited from the placement
 * @param {(patch: object) => void} props.onChange
 * @param {Record<string, string>} [props.errors]
 * @param {string[]} props.resourceGroups
 * @param {{ groups: Record<string, string[]>; standalone: string[] }} [props.existingHostIdScopes]
 */
const HostConfigBasicsSection = ({
	values,
	inheritedHostType = "",
	inheritedDefaults = null,
	onChange,
	errors = {},
	resourceGroups,
	existingHostIdScopes,
	onCreateResourceGroup,
	onResolveHostname,
	resolvingHostname,
	resolveHostnameError,
}) => {
	const manualHostIdRef = React.useRef(false);
	const [autoSuffixMessage, setAutoSuffixMessage] = React.useState("");
	const agentOsType = useAgentOsType();

	// Windows hosts can be monitored from any agent OS (via WinRM); only the WMI
	// protocol needs the agent itself to run on Windows, handled per-protocol below.
	const hostTypeOptions = HOST_TYPES;

	// A resource ID only has to be unique within its placement scope: the selected
	// resource group, or the standalone section. The same ID in another group is fine.
	const getExistingIdsForPlacement = React.useCallback(
		(targetType, resourceGroup) => {
			const scopes = existingHostIdScopes || { groups: {}, standalone: [] };
			let ids = [];
			if (targetType === "group") {
				ids = scopes.groups?.[String(resourceGroup || "").trim()] || [];
			} else if (targetType === "standalone") {
				ids = scopes.standalone || [];
			}
			return new Set(ids.map((id) => String(id).trim()).filter(Boolean));
		},
		[existingHostIdScopes],
	);

	const buildUniqueHostId = React.useCallback(
		(rawHostName, { targetType, resourceGroup }) => {
			const hostNames = getHostNames(rawHostName);
			const base =
				hostNames.length > 1 ? "multi_resource" : hostNames[0] || String(rawHostName || "").trim();
			if (!base) {
				return "";
			}
			const existing = getExistingIdsForPlacement(targetType, resourceGroup);
			if (!existing.has(base)) {
				return base;
			}
			let i = 1;
			while (existing.has(`${base}_${i}`)) {
				i += 1;
			}
			return `${base}_${i}`;
		},
		[getExistingIdsForPlacement],
	);

	/**
	 * Regenerates the auto resource ID (and the "already exists" hint) against the
	 * given placement. Used on hostname edits and on placement changes.
	 */
	const applyGeneratedHostId = React.useCallback(
		(patch, hostName, placement) => {
			const generatedHostId = buildUniqueHostId(hostName, placement);
			const hostNames = getHostNames(hostName);
			const baseHostId =
				hostNames.length > 1 ? "multi_resource" : hostNames[0] || String(hostName || "").trim();
			const suffixed = Boolean(
				baseHostId &&
				generatedHostId &&
				generatedHostId !== baseHostId &&
				generatedHostId.startsWith(`${baseHostId}_`),
			);
			setAutoSuffixMessage(
				suffixed
					? `Resource ID "${baseHostId}" already exists in this resource group. Using "${generatedHostId}" instead.`
					: "",
			);
			onChange({ ...patch, hostId: generatedHostId });
		},
		[buildUniqueHostId, onChange],
	);

	return (
		<Stack spacing={2}>
			<FormSection
				id="resource-create-details"
				emphasized
				icon={<DnsOutlinedIcon />}
				title="Resource Information"
				description="Hostname, configuration key, and resource group — how this resource is named and placed in metricshub-ui.yaml."
			>
				<Stack spacing={2}>
					<HostNameChipInput
						staticLabel
						onResolveHostname={onResolveHostname}
						resolvingHostname={resolvingHostname}
						resolveHostnameError={resolveHostnameError}
						value={values.hostName}
						originalValue={values.originalHostName}
						onChange={(hostName) => {
							if (values._editMode || manualHostIdRef.current) {
								setAutoSuffixMessage("");
								onChange({ hostName });
								return;
							}
							applyGeneratedHostId({ hostName }, hostName, {
								targetType: values.targetType,
								resourceGroup: values.resourceGroup,
							});
						}}
						error={Boolean(errors.hostName)}
						helperText={errors.hostName}
					/>
					<Box
						sx={{
							display: "grid",
							gridTemplateColumns: { xs: "1fr", md: "1fr 1fr" },
							gap: 2,
							alignItems: "start",
						}}
					>
						<LabeledTextField
							id="resource-id"
							label="Resource ID"
							required
							placeholder="e.g. web-server-01"
							value={values.hostId}
							onChange={(e) => {
								manualHostIdRef.current = true;
								setAutoSuffixMessage("");
								onChange({ hostId: e.target.value });
							}}
							error={Boolean(errors.hostId)}
							helperText={
								errors.hostId ||
								autoSuffixMessage ||
								(values._editMode
									? "Renames the resource key in metricshub-ui.yaml"
									: "Unique key within the selected resource group")
							}
						/>
						<ResourceGroupPlacementCombobox
							labelsAbove
							resourceGroups={resourceGroups}
							targetType={values.targetType}
							resourceGroup={values.resourceGroup}
							onChange={(patch) => {
								// Moving the resource to another scope changes which IDs are
								// taken: recompute the auto-generated ID against the new scope.
								if (values._editMode || manualHostIdRef.current || !values.hostName) {
									onChange(patch);
									return;
								}
								applyGeneratedHostId(patch, values.hostName, {
									targetType: patch.targetType ?? values.targetType,
									resourceGroup: patch.resourceGroup ?? values.resourceGroup,
								});
							}}
							onCreateResourceGroup={onCreateResourceGroup}
							error={Boolean(errors.resourceGroup)}
							helperText={errors.resourceGroup}
						/>
					</Box>
				</Stack>
			</FormSection>

			<FormSection
				id="resource-create-device-protocols"
				emphasized
				icon={<SettingsInputHdmiIcon />}
				title={HOST_TYPE_UI.sectionTitle}
				description={HOST_TYPE_UI.sectionDescription}
			>
				<Stack spacing={2}>
					<Box sx={{ maxWidth: { md: "50%" } }}>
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
									const hostType = e.target.value;
									onChange({
										hostType,
										selectedProtocols: filterSelectedProtocolsForHostType(
											values.selectedProtocols,
											hostType || inheritedHostType,
										),
									});
								},
								renderValue: (selected) => (
									<HostTypeOption
										hostType={String(selected ?? "")}
										inheritedHostType={inheritedHostType}
									/>
								),
							}}
						>
							{[HOST_TYPE_UNSELECTED, ...hostTypeOptions].map((t) => (
								<MenuItem key={t} value={t} sx={{ py: 1.5 }}>
									<HostTypeOption hostType={t} inheritedHostType={inheritedHostType} />
								</MenuItem>
							))}
						</LabeledSelect>
						{/* MetricsHub detects the type only when none is declared or inherited */}
						{!values.hostType && !inheritedHostType ? (
							<Box sx={{ mt: 1 }}>
								<HostTypeDetectButton
									hostName={values.hostName}
									selectedProtocols={values.selectedProtocols}
									protocols={values.protocols}
								/>
							</Box>
						) : null}
					</Box>
					<ProtocolSelectionPanel
						hostType={values.hostType || inheritedHostType}
						agentOsType={agentOsType}
						value={values.selectedProtocols || []}
						onChange={(selectedProtocols) => onChange({ selectedProtocols })}
						error={Boolean(errors.selectedProtocols)}
						helperText={errors.selectedProtocols}
					/>
					<ResourceAdvancedOptionsSection
						values={values.resourceAdvanced || createEmptyResourceAdvancedState()}
						onChange={onChange}
						inheritedDefaults={inheritedDefaults}
						inheritLabel={
							values.targetType === "group"
								? "Apply advanced options from resource group"
								: "Apply advanced options from the Agent"
						}
					/>
				</Stack>
			</FormSection>
		</Stack>
	);
};

export default HostConfigBasicsSection;
