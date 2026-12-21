import * as React from "react";
import { Stack } from "@mui/material";
import HostConfigBasicsSection from "./HostConfigBasicsSection";
import HostConfigConnectorsSection from "./HostConfigConnectorsSection";
import HostProtocolConfigStep from "./HostProtocolConfigStep";
import HostTypeField from "./HostTypeField";

/**
 * Renders a single form step panel (basics, protocol, or connectors).
 *
 * @param {object} props
 * @param {import("./host-config-sections").FormSectionDescriptor | undefined} props.step
 * @param {object} props.form return value of useHostConfig
 * @param {string[]} props.resourceGroups
 * @param {{ groups: Record<string, string[]>; standalone: string[] }} [props.existingHostIdScopes]
 * @param {boolean} [props.showProtocolStepHeader] show protocol title inside the step (create form)
 * @param {() => void} [props.onScrollToConnectorsStep]
 */
const HostConfigSectionContent = ({
	step,
	form,
	resourceGroups,
	existingHostIdScopes,
	showProtocolStepHeader = false,
	onScrollToConnectorsStep,
	onCreateResourceGroup,
}) => {
	if (!step) {
		return null;
	}

	switch (step.type) {
		case "basics":
			return (
				<HostConfigBasicsSection
					values={form.state}
					inheritedDefaults={form.resourceDefaults}
					onResolveHostname={form.fetchAgentHostname}
					resolvingHostname={form.agentHostnameLoading}
					resolveHostnameError={form.agentHostnameError}
					onChange={form.patchState}
					errors={form.errors}
					resourceGroups={resourceGroups}
					existingHostIdScopes={existingHostIdScopes}
					onCreateResourceGroup={onCreateResourceGroup}
				/>
			);
		case "protocol":
			return (
				<HostProtocolConfigStep
					protocol={step.protocolId}
					values={form.state.protocols?.[step.protocolId] || {}}
					savedValues={form.baselineState?.protocols?.[step.protocolId]}
					onChange={(name, value) => form.patchProtocolField(step.protocolId, name, value)}
					errors={form.errors}
					hostName={form.state.hostName}
					allowPasswordReveal={form.allowPasswordReveal}
					deferEncryptUntilSave={form.deferEncryptUntilSave}
					showHeader={showProtocolStepHeader}
					borderedContainer={false}
				/>
			);
		case "connectors":
			return (
				<Stack spacing={3}>
					<HostTypeField
						values={form.state}
						inheritedHostType={form.inheritedHostType}
						onChange={form.patchState}
					/>
					{step.hostTypeOnly ? null : (
						<HostConfigConnectorsSection
							selectedDirectives={form.state.connectors}
							onChange={(connectors) => form.patchState({ connectors })}
							detectionMode={form.state.connectorDetectionMode}
							onDetectionModeChange={(connectorDetectionMode) =>
								form.patchState({ connectorDetectionMode })
							}
							onScrollToConnectorsStep={onScrollToConnectorsStep}
							connectorError={form.errors._connectors || form.errors._connectorVariables}
							hostType={form.effectiveHostType}
							protocols={form.orderedProtocols}
							catalog={form.connectorCatalog}
							annotatedCatalog={form.annotatedConnectorCatalog}
							catalogLoading={form.connectorCatalogLoading}
							catalogError={form.connectorCatalogError}
							additionalConnectors={form.state.additionalConnectors}
							onConnectorsStatePatch={(patch) => form.patchState(patch)}
							onAdditionalConnectorsChange={(patch) =>
								form.patchState(form.applyAdditionalConnectorsPatch(patch))
							}
							configurationValidationAttempt={form.connectorVariablesValidationAttempt}
							configurationDialogErrors={form.errors}
							highlightConfigurationId={form.highlightConnectorInstanceId}
							onHighlightConfigurationIdConsumed={form.clearHighlightConnectorInstance}
						/>
					)}
				</Stack>
			);
		default:
			return null;
	}
};

export default HostConfigSectionContent;
