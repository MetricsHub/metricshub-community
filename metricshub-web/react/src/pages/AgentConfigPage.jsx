import * as React from "react";
import { useBlocker, useLocation, useNavigate } from "react-router-dom";
import {
	Alert,
	Box,
	Button,
	CircularProgress,
	Dialog,
	DialogActions,
	DialogContent,
	DialogContentText,
	DialogTitle,
	FormControlLabel,
	MenuItem,
	Paper,
	Stack,
	Switch,
	Typography,
} from "@mui/material";
import ArrowBackIcon from "@mui/icons-material/ArrowBack";
import SaveIcon from "@mui/icons-material/Save";
import { uiConfigApi } from "../api/ui-config";
import { useAuth } from "../hooks/use-auth";
import { useSnackbar } from "../hooks/use-snackbar";
import { paths } from "../paths";
import NodeTypeIcons from "../components/explorer/tree/icons/NodeTypeIcons";
import HostConfigSectionHeader from "../components/hosts/HostConfigSectionHeader";
import HostConfigSectionNav from "../components/hosts/HostConfigSectionNav";
import KeyValueRowsEditor from "../components/hosts/KeyValueRowsEditor";
import { useHostConfigSectionScrollSpy } from "../components/hosts/useHostConfigSectionScrollSpy";
import {
	LabeledSelect,
	LabeledTextField,
	guidedConfigBorderedPanelSx,
	guidedConfigFieldLabelSx,
	guidedConfigSaveButtonSx,
	guidedConfigSectionFlashSx,
} from "../components/hosts/guided-config-form-primitives";
import {
	HOST_CONFIG_CREATE_FORM_CONTENT_PR,
	HOST_CONFIG_CREATE_FORM_STEPPER_GAP,
	HOST_CONFIG_FORM_CONTENT_MAX_WIDTH,
	HOST_CONFIG_STEP_RAIL_WIDTH,
	hostConfigSectionId,
} from "../components/hosts/host-config-form-layout";
import {
	ENRICHMENT_OPTIONS,
	LOGGER_LEVEL_OPTIONS,
	STATE_SET_COMPRESSION_OPTIONS,
} from "../components/hosts/resource-config-fields";
import { scrollbarThumbSx } from "../components/split-screen/SplitScreen";
import {
	AGENT_DEFAULTS,
	agentSettingsToState,
	agentStateToSettings,
	isAgentSettingsDirty,
	resetAgentField,
	resolveAgentDefaults,
	setAgentField,
} from "../components/agent/agent-config-utils";

const STEPS = [
	{ id: "log", label: "Log", description: "Logger level and log files location" },
	{ id: "scheduling", label: "Scheduling", description: "Collect, discovery and job timing" },
	{ id: "monitoring", label: "Monitoring", description: "Self-monitoring, filters and enrichment" },
	{ id: "network", label: "Network", description: "Network calls and hostname resolution" },
	{ id: "alerting", label: "Alerting", description: "Alerts raised when a problem is detected" },
	{ id: "attributes", label: "Attributes", description: "Attributes added to every resource" },
	{ id: "metrics", label: "Metrics", description: "Metrics added to every resource" },
];

/** Legacy anchors (Guided config search, old global settings URLs) → step id. */
const HASH_ALIASES = {
	"logging-level": "log",
	"job-duration": "scheduling",
	"job-timeout": "scheduling",
};

const twoColumnGridSx = {
	display: "grid",
	gridTemplateColumns: { xs: "1fr", md: "1fr 1fr" },
	gap: 2,
	alignItems: "start",
};

/**
 * Agent configuration page (/agent/config). Same layout as the resource editor: titled
 * sections on the left, section stepper on the right. Settings absent from
 * metricshub-ui.yaml show the values in effect (MetricsHub defaults) and are written only
 * once set explicitly.
 */
const AgentConfigPage = () => {
	const navigate = useNavigate();
	const location = useLocation();
	const { show: showSnackbar } = useSnackbar();
	const { user } = useAuth();
	const isReadOnly = user?.role === "ro";
	const [saving, setSaving] = React.useState(false);
	// No edits while a save is pending: its response replaces the form state.
	const locked = isReadOnly || saving;

	const [saved, setSaved] = React.useState(null);
	const [defaults, setDefaults] = React.useState(AGENT_DEFAULTS);
	const [state, setState] = React.useState(null);
	const [loading, setLoading] = React.useState(true);
	const [error, setError] = React.useState(null);
	const allowNavigationRef = React.useRef(false);
	const formRootRef = React.useRef(/** @type {HTMLDivElement | null} */ (null));
	const [scrollAnchorReady, setScrollAnchorReady] = React.useState(false);
	const bindFormRootRef = React.useCallback((node) => {
		formRootRef.current = node;
		setScrollAnchorReady(node instanceof HTMLElement);
	}, []);

	/** Applies a GET/PUT /agent-settings response as the saved baseline and the form state. */
	const applyAgentSettings = React.useCallback((data) => {
		const loadedDefaults = resolveAgentDefaults(data?.inherited);
		const loaded = agentSettingsToState(data?.settings, loadedDefaults);
		setDefaults(loadedDefaults);
		setSaved(loaded);
		setState(loaded);
	}, []);

	React.useEffect(() => {
		let cancelled = false;
		(async () => {
			try {
				const data = await uiConfigApi.getAgentSettings();
				if (!cancelled) {
					applyAgentSettings(data);
				}
			} catch (e) {
				if (!cancelled) {
					setError(e?.message || "Failed to load the agent configuration");
				}
			} finally {
				if (!cancelled) {
					setLoading(false);
				}
			}
		})();
		return () => {
			cancelled = true;
		};
	}, [applyAgentSettings]);

	const dirty = React.useMemo(
		() => Boolean(saved && state) && isAgentSettingsDirty(saved, state),
		[saved, state],
	);

	const { activeStep, scrollToStepIndex } = useHostConfigSectionScrollSpy({
		enabled: Boolean(state),
		steps: STEPS,
		formRootRef,
		scrollAnchorReady,
	});

	// Jump to the section named in the URL hash (Guided config search, legacy links).
	React.useEffect(() => {
		const hash = decodeURIComponent(location.hash?.replace(/^#/, "") || "");
		const index = STEPS.findIndex((step) => step.id === (HASH_ALIASES[hash] || hash));
		if (!state || !scrollAnchorReady || index < 0) {
			return undefined;
		}
		const timer = window.setTimeout(() => scrollToStepIndex(index), 50);
		return () => window.clearTimeout(timer);
		// eslint-disable-next-line react-hooks/exhaustive-deps
	}, [location.hash, Boolean(state), scrollAnchorReady]);

	const navigationBlocker = useBlocker(
		React.useCallback(
			({ currentLocation, nextLocation }) =>
				!allowNavigationRef.current && dirty && currentLocation.pathname !== nextLocation.pathname,
			[dirty],
		),
	);

	const goBack = () => navigate(paths.agent);

	const set = (key, value) => setState((current) => setAgentField(current, key, value));
	// Selects and switches cannot be emptied: as in the resource Advanced options, choosing
	// the default value makes the setting implicit again.
	const choose = (key, value) =>
		setState((current) =>
			value === defaults[key]
				? resetAgentField(current, key, defaults)
				: setAgentField(current, key, value),
		);

	const handleCancel = () => setState(saved);

	/** @returns {Promise<boolean>} */
	const handleSave = async () => {
		setSaving(true);
		setError(null);
		try {
			applyAgentSettings(await uiConfigApi.updateAgentSettings(agentStateToSettings(state)));
			showSnackbar("Agent configuration saved.", { severity: "success" });
			return true;
		} catch (e) {
			setError(e?.message || "Failed to save the agent configuration");
			return false;
		} finally {
			setSaving(false);
		}
	};

	const handleGuardSave = async () => {
		if (await handleSave()) {
			allowNavigationRef.current = true;
			navigationBlocker.proceed?.();
		} else {
			navigationBlocker.reset?.();
		}
	};

	const textField = (key, label, extra = {}) => (
		<LabeledTextField
			id={`agent-${key}`}
			label={label}
			value={state.values[key]}
			onChange={(e) =>
				set(key, extra.digitsOnly ? e.target.value.replace(/\D/g, "") : e.target.value)
			}
			// A cleared field is implicit: the value in effect shows as placeholder, as for resources.
			placeholder={defaults[key] || extra.placeholder}
			helperText={extra.helperText}
			multiline={extra.multiline}
			minRows={extra.multiline ? 3 : undefined}
			disabled={locked}
		/>
	);

	const selectField = (key, label, options) => (
		<LabeledSelect
			id={`agent-${key}`}
			label={label}
			selectProps={{
				value: state.values[key],
				disabled: locked,
				onChange: (e) => choose(key, e.target.value),
			}}
		>
			{options.map((option) => (
				<MenuItem key={option.value} value={option.value}>
					{option.label}
				</MenuItem>
			))}
		</LabeledSelect>
	);

	const switchField = (key, label) => (
		<FormControlLabel
			control={
				<Switch
					checked={Boolean(state.values[key])}
					disabled={locked}
					onChange={(e) => choose(key, e.target.checked)}
				/>
			}
			label={label}
			slotProps={{ typography: { sx: guidedConfigFieldLabelSx } }}
		/>
	);

	const sectionContent = state && {
		log: (
			<Stack spacing={2}>
				<Box sx={twoColumnGridSx}>
					{selectField("loggerLevel", "Logger level", LOGGER_LEVEL_OPTIONS)}
					{textField("outputDirectory", "Output directory", {
						placeholder: "e.g. /opt/metricshub/logs",
					})}
				</Box>
				{switchField("logFileSourceDetails", "Log source details")}
			</Stack>
		),
		scheduling: (
			<Box sx={twoColumnGridSx}>
				{textField("collectPeriod", "Collect period", {
					placeholder: "e.g. 2m",
					helperText: "Plain numbers are seconds.",
				})}
				{textField("discoveryCycle", "Discovery cycle", {
					placeholder: "e.g. 30",
					helperText: "Number of collects between discovery runs.",
					digitsOnly: true,
				})}
				{textField("jobTimeout", "Job timeout", {
					placeholder: "e.g. 5m",
					helperText: "Plain numbers are seconds.",
				})}
				{textField("jobPoolSize", "Job pool size", {
					placeholder: "e.g. 20",
					helperText: "Maximum number of jobs running in parallel.",
					digitsOnly: true,
				})}
			</Box>
		),
		monitoring: (
			<Stack spacing={2}>
				{switchField("enableSelfMonitoring", "Self monitoring")}
				<Box sx={twoColumnGridSx}>
					{selectField(
						"stateSetCompression",
						"State set compression",
						STATE_SET_COMPRESSION_OPTIONS,
					)}
					{selectField("enrichments", "Enrichment", ENRICHMENT_OPTIONS)}
				</Box>
				{textField("monitorFilters", "Monitor filters", {
					placeholder: "Comma-separated monitor names",
				})}
				{textField("patchDirectory", "Patch directory", {
					placeholder: "e.g. /opt/metricshub/patches",
					helperText: "Custom connectors. One with the ID of a built-in connector replaces it.",
				})}
			</Stack>
		),
		network: (
			<Stack spacing={1}>
				{switchField("sequential", "Sequential network calls")}
				{switchField("resolveHostnameToFqdn", "Resolve hostname to FQDN")}
			</Stack>
		),
		alerting: (
			<Stack spacing={2}>
				{switchField("alertingDisable", "Disable alerts")}
				{textField("problemTemplate", "Problem template", { multiline: true })}
			</Stack>
		),
		attributes: (
			<KeyValueRowsEditor
				rows={state.attributeRows}
				onRowsChange={(attributeRows) => setState((current) => ({ ...current, attributeRows }))}
				addLabel="Add attribute"
				keyLabel="Key"
				valueLabel="Value"
				labelsAbove
				disabled={locked}
			/>
		),
		metrics: (
			<KeyValueRowsEditor
				rows={state.metricRows}
				onRowsChange={(metricRows) => setState((current) => ({ ...current, metricRows }))}
				addLabel="Add metric"
				keyLabel="Key"
				valueLabel="Value"
				labelsAbove
				disabled={locked}
				monospaceKeys
				valueInputMode="decimal"
			/>
		),
	};

	const backButton = (
		<Button
			size="small"
			startIcon={<ArrowBackIcon />}
			onClick={goBack}
			sx={{ alignSelf: "flex-start" }}
		>
			Back to Agent
		</Button>
	);

	return (
		<Box
			sx={{
				height: "calc(100vh - 76px)",
				display: "flex",
				flexDirection: "column",
				gap: 1,
				p: { xs: 2, sm: 3 },
				pb: { xs: 1, sm: 1 },
				maxWidth: HOST_CONFIG_FORM_CONTENT_MAX_WIDTH,
				mx: "auto",
				width: "100%",
				boxSizing: "border-box",
				overflow: "hidden",
			}}
		>
			{backButton}
			{loading ? (
				<Box sx={{ display: "flex", justifyContent: "center", p: 6 }}>
					<CircularProgress />
				</Box>
			) : !state ? (
				<Alert severity="error">{error}</Alert>
			) : (
				<Box
					sx={{
						flex: 1,
						minHeight: 0,
						display: "grid",
						gridTemplateColumns: {
							xs: "minmax(0, 1fr)",
							md: `minmax(0, 1fr) ${HOST_CONFIG_STEP_RAIL_WIDTH}px`,
						},
						gridTemplateRows: "auto minmax(0, 1fr)",
						columnGap: { xs: 2.5, md: HOST_CONFIG_CREATE_FORM_STEPPER_GAP },
						rowGap: 2.5,
						overflow: "hidden",
					}}
				>
					<Box
						sx={{
							gridColumn: 1,
							gridRow: 1,
							minWidth: 0,
							pr: { md: HOST_CONFIG_CREATE_FORM_CONTENT_PR },
						}}
					>
						<Stack
							direction="row"
							spacing={2}
							useFlexGap
							sx={{ alignItems: "flex-start", justifyContent: "space-between", flexWrap: "wrap" }}
						>
							<Box sx={{ minWidth: 0, flex: "1 1 320px" }}>
								<Stack direction="row" spacing={1} sx={{ alignItems: "center" }}>
									<NodeTypeIcons type="agent" fontSize="large" />
									<Typography variant="h4" sx={{ fontWeight: 700, lineHeight: 1.2 }}>
										Agent configuration
									</Typography>
								</Stack>
								<Typography variant="body2" sx={{ color: "text.secondary", mt: 0.5 }}>
									Step {activeStep + 1} of {STEPS.length} — {STEPS[activeStep]?.description}
								</Typography>
							</Box>
							<Stack direction="row" spacing={1} sx={{ alignItems: "center", pt: 0.25 }}>
								<Button size="small" onClick={handleCancel} disabled={saving || !dirty}>
									Cancel
								</Button>
								<Button
									size="small"
									variant="contained"
									startIcon={<SaveIcon />}
									onClick={() => void handleSave()}
									disabled={saving || !dirty || isReadOnly}
									sx={guidedConfigSaveButtonSx}
								>
									{saving ? "Saving..." : "Save"}
								</Button>
							</Stack>
						</Stack>
						{error && (
							<Alert severity="error" sx={{ mt: 2 }} onClose={() => setError(null)}>
								{error}
							</Alert>
						)}
					</Box>

					<Box
						ref={bindFormRootRef}
						sx={(t) => ({
							gridColumn: 1,
							gridRow: 2,
							minHeight: 0,
							minWidth: 0,
							overflowY: "auto",
							overflowX: "hidden",
							pr: { xs: 0.5, md: HOST_CONFIG_CREATE_FORM_CONTENT_PR },
							...scrollbarThumbSx(t),
							...guidedConfigSectionFlashSx(t),
						})}
					>
						<Stack spacing={4}>
							{STEPS.map((step, index) => (
								<Box key={step.id} id={hostConfigSectionId(step)} sx={{ scrollMarginTop: 88 }}>
									<Box component="section" sx={guidedConfigBorderedPanelSx}>
										<HostConfigSectionHeader
											step={step}
											stepNumber={index + 1}
											description={step.description}
										/>
										{sectionContent[step.id]}
									</Box>
								</Box>
							))}
						</Stack>
					</Box>

					<Box
						sx={(t) => ({
							gridColumn: { xs: 1, md: 2 },
							gridRow: { xs: "auto", md: 2 },
							display: { xs: "none", md: "flex" },
							flexDirection: "column",
							minHeight: 0,
							overflowY: "auto",
							alignSelf: "start",
							pb: 1,
							...scrollbarThumbSx(t),
						})}
					>
						<Paper elevation={0} sx={guidedConfigBorderedPanelSx}>
							<HostConfigSectionNav
								steps={STEPS}
								activeStep={activeStep}
								onStepClick={scrollToStepIndex}
							/>
						</Paper>
					</Box>
				</Box>
			)}

			<Dialog
				open={navigationBlocker.state === "blocked"}
				onClose={() => navigationBlocker.reset?.()}
				fullWidth
				maxWidth="xs"
			>
				<DialogTitle>Leave without saving?</DialogTitle>
				<DialogContent>
					<DialogContentText>The changes will be lost if you quit.</DialogContentText>
				</DialogContent>
				<DialogActions>
					<Button onClick={() => navigationBlocker.reset?.()} autoFocus disabled={saving}>
						Keep editing
					</Button>
					<Button color="error" onClick={() => navigationBlocker.proceed?.()} disabled={saving}>
						Quit
					</Button>
					{!isReadOnly && (
						<Button
							variant="contained"
							startIcon={<SaveIcon />}
							onClick={() => void handleGuardSave()}
							disabled={saving}
							sx={guidedConfigSaveButtonSx}
						>
							{saving ? "Saving..." : "Save"}
						</Button>
					)}
				</DialogActions>
			</Dialog>
		</Box>
	);
};

export default AgentConfigPage;
