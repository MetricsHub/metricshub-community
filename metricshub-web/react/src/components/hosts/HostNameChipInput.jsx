import * as React from "react";
import Autocomplete from "@mui/material/Autocomplete";
import { Box, Button, Chip, Stack, TextField, Typography } from "@mui/material";
import {
	getEnvironmentExpressionNames,
	hasEnvironmentExpression,
	isSingleEnvironmentExpression,
	validateHostNameValue,
} from "../../utils/host-names";
import { getHostNames } from "./host-config-utils";
import { filledInputNoLabelSx, guidedConfigFieldLabelSx } from "./guided-config-form-primitives";
import FieldHelpTooltip from "./FieldHelpTooltip";
import { HOST_NAME_UI } from "./protocol-definitions";

const HOST_NAME_CHIP_SX = (theme) => ({
	bgcolor: theme.palette.secondary.main,
	color: theme.palette.common.white,
	borderColor: theme.palette.secondary.main,
	height: 34,
	"& .MuiChip-label": {
		px: 1.25,
		fontSize: "0.875rem",
		fontWeight: 500,
	},
	"&:hover": {
		bgcolor: theme.palette.secondary.dark,
	},
	"& .MuiChip-deleteIcon": {
		color: theme.palette.common.white,
		fontSize: 18,
		"&:hover": { color: theme.palette.common.white },
	},
});

/**
 * Generic chip input for hostname values. Single values remain a plain string;
 * multiple values are emitted as an array in entry order (order is positional in
 * the configuration). Chips render inside the text field. Presentation (label,
 * variant, required) is left to the caller.
 *
 * @param {object} props
 * @param {string | string[]} props.value
 * @param {(value: string | string[]) => void} props.onChange
 * @param {boolean} [props.error]
 * @param {React.ReactNode} [props.helperText]
 * @param {object} [props.textFieldProps] extra props forwarded to the underlying {@link TextField}
 */
export const HostnamesChipField = ({
	value,
	onChange,
	error = false,
	helperText,
	textFieldProps = {},
}) => {
	const committedNames = React.useMemo(() => {
		if (Array.isArray(value)) {
			return getHostNames(value);
		}
		const text = String(value ?? "");
		return /[;,]/.test(text) ? getHostNames(text) : [];
	}, [value]);

	const isChipMode = committedNames.length > 0;
	const [inputValue, setInputValue] = React.useState("");

	React.useEffect(() => {
		if (isChipMode) {
			setInputValue("");
			return;
		}
		setInputValue(String(value ?? ""));
	}, [isChipMode, value]);

	const emitNames = React.useCallback(
		(names, asTags = false) => {
			const nextNames = getHostNames(names);
			onChange(asTags ? nextNames : nextNames.length > 1 ? nextNames : nextNames[0] || "");
		},
		[onChange],
	);

	const commitInput = React.useCallback(() => {
		const next = inputValue.trim();
		if (!next) {
			return false;
		}
		emitNames([...committedNames, ...getHostNames(next)], true);
		setInputValue("");
		return true;
	}, [committedNames, emitNames, inputValue]);

	const handleAutocompleteChange = React.useCallback(
		(_event, newValue) => {
			const next = getHostNames(newValue);
			if (next.length === 0) {
				onChange("");
				setInputValue("");
				return;
			}
			emitNames(next, true);
		},
		[emitNames, onChange],
	);

	const handleInputChange = React.useCallback(
		(_event, newInputValue, reason) => {
			if (reason === "reset") {
				return;
			}
			if (!isChipMode && !/[;,]/.test(newInputValue)) {
				onChange(newInputValue);
				setInputValue(newInputValue);
				return;
			}
			if (/[;,]/.test(newInputValue)) {
				emitNames([...committedNames, ...getHostNames(newInputValue)], true);
				setInputValue("");
				return;
			}
			setInputValue(newInputValue);
		},
		[committedNames, emitNames, isChipMode, onChange],
	);

	const handlePaste = React.useCallback(
		(event) => {
			const pasted = event.clipboardData.getData("text");
			if (!/[;,]/.test(pasted) && !isChipMode) {
				return;
			}
			event.preventDefault();
			const pastedNames = getHostNames(pasted);
			if (pastedNames.length === 0) {
				return;
			}
			emitNames([...committedNames, ...pastedNames], true);
			setInputValue("");
		},
		[committedNames, emitNames, isChipMode],
	);

	const handleKeyDown = React.useCallback(
		(event) => {
			if (event.key === "Enter" || event.key === "," || event.key === ";") {
				if (!isChipMode && event.key === "Enter" && !inputValue.trim()) {
					return;
				}
				event.preventDefault();
				commitInput();
			}
		},
		[commitInput, inputValue, isChipMode],
	);

	const placeholder = isChipMode
		? "Add another host name and press Enter, comma, or semicolon"
		: "Type a host name";

	return (
		<Autocomplete
			multiple
			disabled={textFieldProps.disabled}
			freeSolo
			disableClearable
			filterOptions={(options) => options}
			options={[]}
			value={committedNames}
			inputValue={isChipMode ? inputValue : String(value ?? "")}
			onChange={handleAutocompleteChange}
			onInputChange={handleInputChange}
			renderValue={(items, getItemProps) =>
				items.map((option, index) => {
					const { key, ...itemProps } = getItemProps({ index });
					return (
						<Chip
							key={key}
							label={option}
							size="medium"
							color={hasEnvironmentExpression(option) ? "warning" : "secondary"}
							variant="filled"
							{...itemProps}
							sx={HOST_NAME_CHIP_SX}
						/>
					);
				})
			}
			renderInput={(params) => (
				<TextField
					{...params}
					size="small"
					placeholder={placeholder}
					error={error}
					helperText={helperText}
					onPaste={handlePaste}
					onKeyDown={handleKeyDown}
					onBlur={() => {
						if (isChipMode) {
							commitInput();
						}
					}}
					{...textFieldProps}
				/>
			)}
			slotProps={{
				popper: {
					sx: { display: "none" },
				},
			}}
			sx={{
				"& .MuiAutocomplete-inputRoot": {
					flexWrap: "wrap",
					gap: 0.75,
					alignItems: "center",
					...(isChipMode ? { py: 0.875 } : {}),
				},
				"& .MuiAutocomplete-input": {
					minWidth: 80,
					flexGrow: 1,
				},
			}}
		/>
	);
};

/**
 * Chip input for host.name with its label and help tooltip.
 *
 * @param {object} props
 * @param {string | string[]} props.value
 * @param {string | string[]} [props.originalValue] unchanged YAML value, if it uses an expression
 * @param {(value: string | string[]) => void} props.onChange
 * @param {boolean} [props.error]
 * @param {React.ReactNode} [props.helperText]
 * @param {boolean} [props.staticLabel] render the label above the field instead of a floating label
 * @param {() => string | Promise<string | null>} [props.onResolveHostname] get the agent's hostname
 * @param {boolean} [props.resolvingHostname] hostname request in progress
 * @param {string | null} [props.resolveHostnameError] error from the hostname request
 */
const HostNameChipInput = ({
	value,
	originalValue,
	onChange,
	error = false,
	helperText,
	staticLabel = false,
	onResolveHostname,
	resolvingHostname = false,
	resolveHostnameError,
}) => {
	const hostNameCount = getHostNames(value).length;
	const hostnameError = validateHostNameValue(value);
	// Blank the field only for a lone expression; in a list, keep every chip visible so
	// editing never drops the other host names.
	const unresolved = originalValue != null && isSingleEnvironmentExpression(value);
	const unresolvedNames = getEnvironmentExpressionNames(value);
	const unresolvedHelper = unresolved
		? "Unresolved YAML hostname. Leave unchanged to preserve it, or enter a replacement."
		: unresolvedNames.length > 0
			? `Unresolved YAML hostname kept as-is: ${unresolvedNames.join(", ")}`
			: undefined;
	return (
		<Stack spacing={staticLabel ? 0 : 1}>
			{staticLabel ? (
				<Stack direction="row" spacing={0.25} useFlexGap sx={{ mb: 0.75, alignItems: "center" }}>
					<Typography component="label" htmlFor="host-name-input" sx={guidedConfigFieldLabelSx}>
						{HOST_NAME_UI.fieldLabel}
						<Box component="span" sx={{ color: "error.main", ml: 0.25 }}>
							*
						</Box>
					</Typography>
					<FieldHelpTooltip
						title={`MetricsHub attribute: ${HOST_NAME_UI.attributeName}\n\n${HOST_NAME_UI.fieldHelper}`}
					/>
					{hostNameCount > 1 ? (
						<Chip
							size="small"
							color="primary"
							variant="outlined"
							label={`${hostNameCount} hostnames`}
							sx={{ ml: "auto", fontWeight: 600 }}
						/>
					) : null}
				</Stack>
			) : null}
			<HostnamesChipField
				value={unresolved ? "" : value}
				onChange={onChange}
				error={error || Boolean(hostnameError)}
				helperText={hostnameError || helperText || resolveHostnameError || unresolvedHelper}
				textFieldProps={{
					...(unresolved ? { placeholder: "Unresolved hostname" } : {}),
					id: "host-name-input",
					disabled: resolvingHostname,
					label: staticLabel ? undefined : HOST_NAME_UI.fieldLabel,
					hiddenLabel: staticLabel,
					variant: staticLabel ? "filled" : "outlined",
					required: !unresolved,
					sx: staticLabel ? filledInputNoLabelSx : undefined,
				}}
			/>
			{staticLabel && onResolveHostname ? (
				<Stack
					direction="row"
					spacing={0.5}
					useFlexGap
					sx={{ pt: 0.5, flexWrap: "wrap", color: "text.secondary", alignItems: "center" }}
				>
					<Button
						type="button"
						size="small"
						color="inherit"
						loading={resolvingHostname}
						sx={{
							typography: "caption",
							minWidth: 0,
							p: 0,
							textTransform: "none",
							textDecoration: "underline",
							"&:hover:not(.Mui-disabled)": {
								bgcolor: "transparent",
								color: "inherit",
								textDecoration: "underline",
							},
						}}
						onClick={async () => {
							const hostname = await onResolveHostname();
							if (hostname) onChange(hostname);
						}}
					>
						Use agent hostname
					</Button>
					<FieldHelpTooltip title="For the agent's host only. Uses its hostname, or localhost if unavailable." />
				</Stack>
			) : null}
		</Stack>
	);
};

export default React.memo(HostNameChipInput);
