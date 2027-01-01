import { describe, expect, it } from "vitest";
import {
	annotateConnectorCatalog,
	applyAdditionalConnectorsChange,
	collectCatalogFilterOptions,
	collectConnectorVariablesErrors,
	connectorDocumentationUrl,
	connectorMatchesCatalogFilters,
	connectorMatchesCategoryTab,
	connectorMatchesListFilters,
	dedupeConnectorCatalogById,
	evaluateConnectorCompatibility,
	pruneFormConnectorsForHostContext,
	findCatalogConnectorById,
	formatInlineConnectorsText,
	getAdditionalConnectorSelectionKind,
	getConnectorDirectiveRowKey,
	hasSelectionOrForceDirectives,
	normalizeInstanceVariableValues,
	parseConnectorDirective,
	parseInlineConnectorsText,
	partitionExcludeDirectives,
	readInstanceVariableValues,
	reconcileExcludeDirectives,
	removeConnectorDirectiveByRaw,
	removeDirectivesForValue,
	upsertConnectorDirective,
} from "./connector-utils";
import {
	HOST_TYPES,
	formatHostTypeLabel,
	formatResourceHostType,
	getResourceHostType,
} from "./protocol-definitions";
import { buildHostPayloadFromForm, hostConfigToFormState } from "./host-config-utils";
import { normalizeHostFormState } from "./host-config-state";
import { hostConfigToTableRow } from "./HostsResourceTable";

const linuxSshConnector = {
	id: "Linux",
	displayName: "Linux",
	appliesToHostTypes: ["linux"],
	appliesToDisplayNames: ["Linux"],
	requiredProtocols: ["ssh"],
};

/** Tape library connectors moved from Storage to Other in Enterprise Connectors 117. */
const tapeLibrarySnmpConnector = {
	id: "DellTL2000",
	displayName: "Dell PowerVault TL2000/4000 Tape Libraries",
	appliesToHostTypes: ["other"],
	appliesToDisplayNames: ["Other"],
	requiredProtocols: ["snmp"],
	tags: ["hardware", "dell", "storage"],
	platforms: ["Dell PowerVault"],
};

const diskArraySnmpConnector = {
	id: "SomeDiskArray",
	displayName: "Some Disk Array",
	appliesToHostTypes: ["storage"],
	appliesToDisplayNames: ["Storage"],
	requiredProtocols: ["snmp"],
	tags: ["hardware", "storage"],
	platforms: ["Some Vendor"],
};

describe("evaluateConnectorCompatibility", () => {
	it("marks connector compatible when host.type and protocols match", () => {
		const result = evaluateConnectorCompatibility(linuxSshConnector, {
			hostType: "linux",
			protocols: ["ssh"],
		});
		expect(result.compatible).toBe(true);
		expect(result.incompatibilityReasons).toEqual([]);
	});

	it("marks connector incompatible when protocols do not overlap", () => {
		const result = evaluateConnectorCompatibility(linuxSshConnector, {
			hostType: "linux",
			protocols: ["snmp"],
		});
		expect(result.compatible).toBe(false);
		expect(result.incompatibilityReasons[0]).toContain("Requires at least one of these protocols");
	});

	it("runs commands over WMI and WinRM on a Windows host only", () => {
		const connector = {
			id: "HyperV",
			appliesToHostTypes: ["windows", "linux"],
			requiredProtocols: ["localcommand", "ssh"],
		};
		const compatible = (hostType, protocols) =>
			evaluateConnectorCompatibility(connector, { hostType, protocols }).compatible;
		expect(compatible("windows", ["wmi"])).toBe(true);
		expect(compatible("", ["winrm"])).toBe(true);
		expect(compatible("linux", ["wmi"])).toBe(false);
		expect(compatible("windows", ["snmp"])).toBe(false);
	});

	it("keeps the exclusions when the host context changes", () => {
		const { connectors } = pruneFormConnectorsForHostContext(
			{ connectors: ["+HyperV", "!NvidiaSmi", "!#gpu", "#hardware", "Windows"] },
			[{ id: "Windows", compatible: true }],
		);
		expect(connectors).toEqual(["!NvidiaSmi", "!#gpu", "Windows"]);
	});

	it("annotates catalog entries in memory", () => {
		const annotated = annotateConnectorCatalog([linuxSshConnector], {
			hostType: "linux",
			protocols: ["ssh", "ping"],
		});
		expect(annotated[0].compatible).toBe(true);
	});
});

describe("other host.type", () => {
	it("offers Other in the guided form host type options", () => {
		expect(HOST_TYPES).toContain("other");
	});

	it("offers Other last, after the concrete host types sorted A–Z", () => {
		expect(HOST_TYPES[HOST_TYPES.length - 1]).toBe("other");
		const concrete = HOST_TYPES.slice(0, -1);
		expect(concrete).not.toContain("other");
		expect(concrete).toEqual([...concrete].sort((a, b) => a.localeCompare(b)));
	});

	it("labels the other key instead of falling back to the raw value", () => {
		expect(formatHostTypeLabel("other")).toBe("Other");
	});

	it("marks an other connector compatible on an other host", () => {
		const result = evaluateConnectorCompatibility(tapeLibrarySnmpConnector, {
			hostType: "other",
			protocols: ["snmp"],
		});
		expect(result.compatible).toBe(true);
		expect(result.incompatibilityReasons).toEqual([]);
	});

	it("does not reject other as an invalid host.type", () => {
		const result = evaluateConnectorCompatibility(diskArraySnmpConnector, {
			hostType: "other",
			protocols: ["snmp"],
		});
		expect(result.compatible).toBe(false);
		expect(result.incompatibilityReasons[0]).not.toContain("Invalid or missing host.type");
		expect(result.incompatibilityReasons[0]).toContain("Requires host.type Storage (storage)");
	});

	it("keeps non-other connectors out of the compatible list on an other host", () => {
		const annotated = annotateConnectorCatalog(
			[tapeLibrarySnmpConnector, diskArraySnmpConnector, linuxSshConnector],
			{ hostType: "other", protocols: ["snmp", "ssh"] },
		);
		expect(annotated.filter((item) => item.compatible).map((item) => item.id)).toEqual([
			"DellTL2000",
		]);
	});

	it("exposes other as a catalog host type filter and narrows the popup to it", () => {
		const catalog = [tapeLibrarySnmpConnector, diskArraySnmpConnector];
		expect(collectCatalogFilterOptions(catalog).hostTypes).toContain("other");
		const filters = { hostTypes: new Set(["other"]) };
		expect(
			catalog.filter((item) => connectorMatchesCatalogFilters(item, "", filters)).map((i) => i.id),
		).toEqual(["DellTL2000"]);
	});
});

describe("connector directive parsing", () => {
	it("parses plain connector names as selection", () => {
		expect(parseConnectorDirective("HPUXSystem")).toEqual({
			kind: "select",
			value: "HPUXSystem",
			raw: "HPUXSystem",
		});
	});

	it("parses force and exclude prefixes", () => {
		expect(parseConnectorDirective("+HPUXSystem").kind).toBe("force");
		expect(parseConnectorDirective("!HPUXSystem").kind).toBe("exclude");
	});

	it("detects when exclusions should be disabled", () => {
		expect(hasSelectionOrForceDirectives(["HPUXSystem", "!Linux"])).toBe(true);
		expect(hasSelectionOrForceDirectives(["#Windows"])).toBe(true);
		expect(hasSelectionOrForceDirectives(["!Linux", "!#Windows"])).toBe(false);
	});
});

describe("getAdditionalConnectorSelectionKind", () => {
	it("defaults to force when force is true or omitted", () => {
		expect(getAdditionalConnectorSelectionKind({ force: true })).toBe("force");
		expect(getAdditionalConnectorSelectionKind({ uses: "PureStorageREST" })).toBe("force");
	});

	it("maps force false to select", () => {
		expect(getAdditionalConnectorSelectionKind({ force: false })).toBe("select");
	});
});

describe("connector directive removal", () => {
	it("removes connector directives when deselecting force, exclude, or select", () => {
		const directives = ["+Linux", "!Windows", "HPUXSystem", "#hardware"];
		expect(removeDirectivesForValue(directives, "Linux", ["force", "exclude", "select"])).toEqual([
			"!Windows",
			"#hardware",
			"HPUXSystem",
		]);
	});

	it("removes tag directives when deselecting include or exclude tag", () => {
		const directives = ["+Linux", "#Windows", "!#MIB2"];
		expect(removeDirectivesForValue(directives, "Windows", ["include-tag", "exclude-tag"])).toEqual(
			["!#MIB2", "+Linux"],
		);
	});

	it("removes a single directive chip by raw value", () => {
		const directives = ["+Linux", "+Windows"];
		expect(removeConnectorDirectiveByRaw(directives, "+Linux")).toEqual(["+Windows"]);
	});

	it("replaces an existing connector directive when toggling selection", () => {
		expect(upsertConnectorDirective(["Linux"], "force", "Linux")).toEqual(["+Linux"]);
		expect(upsertConnectorDirective(["+Linux"], "exclude", "Linux")).toEqual(["!Linux"]);
		expect(upsertConnectorDirective(["+Linux"], "select", "Linux")).toEqual(["Linux"]);
	});
});

describe("reconcileExcludeDirectives", () => {
	it("stashes exclude directives when a connector is selected or forced", () => {
		const result = reconcileExcludeDirectives(["!Linux", "!Windows", "+HPUX"], []);
		expect(result.active).toEqual(["+HPUX"]);
		expect(result.stashedExcludes).toEqual(["!Linux", "!Windows"]);
	});

	it("restores stashed exclude directives when nothing is selected or forced", () => {
		const result = reconcileExcludeDirectives([], ["!Linux", "!#Windows"]);
		expect(result.active).toEqual(["!#Windows", "!Linux"]);
		expect(result.stashedExcludes).toEqual([]);
	});

	it("partitions exclude connector and tag directives", () => {
		expect(partitionExcludeDirectives(["+Linux", "!Windows", "!#HPE"])).toEqual({
			excludes: ["!#HPE", "!Windows"],
			rest: ["+Linux"],
		});
	});
});

describe("inline connector directives text", () => {
	it("formats directives as a comma-separated line", () => {
		expect(formatInlineConnectorsText(["+Linux", "Windows", "#HPE"])).toBe(
			"#HPE , +Linux , Windows",
		);
	});

	it("parses comma-separated directives", () => {
		expect(parseInlineConnectorsText("Linux , +Windows , #HPE , !Solaris")).toEqual([
			"!Solaris",
			"#HPE",
			"+Windows",
			"Linux",
		]);
	});
});

describe("applyAdditionalConnectorsChange", () => {
	it("adds a forced instance without a directive, in automatic mode", () => {
		const patch = applyAdditionalConnectorsChange(
			{
				connectors: [],
				additionalConnectors: {},
				connectorDetectionMode: "automatic",
			},
			{
				MyPure: { uses: "PureStorageREST", force: true, variables: { restQueryPath: "/api" } },
			},
		);
		expect(patch.additionalConnectors).toEqual({
			MyPure: { uses: "PureStorageREST", force: true, variables: { restQueryPath: "/api" } },
		});
		expect(patch).not.toHaveProperty("connectors");
		expect(patch).not.toHaveProperty("connectorDetectionMode");
	});

	it("adds an instance that is not forced without a directive, and keeps existing ones", () => {
		const patch = applyAdditionalConnectorsChange(
			{
				connectors: ["!Linux", "+OldInstance"],
				additionalConnectors: {
					OldInstance: { uses: "PureStorageREST", force: true, variables: {} },
				},
				connectorDetectionMode: "manual",
			},
			{
				OldInstance: { uses: "PureStorageREST", force: true, variables: {} },
				MyPure: { uses: "PureStorageREST", force: false, variables: {} },
			},
		);
		expect(patch).not.toHaveProperty("connectors");
	});

	it("changes the directive of an instance with it, between Force and Select", () => {
		const forced = { MyPure: { uses: "PureStorageREST", force: true, variables: {} } };
		const selected = { MyPure: { uses: "PureStorageREST", force: false, variables: {} } };
		// The resource stays restricted to what its directives name
		expect(
			applyAdditionalConnectorsChange(
				{ connectors: ["+mypure", "+Other"], additionalConnectors: forced },
				selected,
			).connectors,
		).toEqual(["+Other", "MyPure"]);
		expect(
			applyAdditionalConnectorsChange(
				{ connectors: ["MyPure"], additionalConnectors: selected },
				forced,
			).connectors,
		).toEqual(["+MyPure"]);
		expect(
			applyAdditionalConnectorsChange(
				{ connectors: ["!MyPure"], additionalConnectors: forced },
				selected,
			),
		).not.toHaveProperty("connectors");
	});

	it("gives the directives of a renamed instance its new ID", () => {
		const entry = { uses: "LogFiles", force: true, variables: {} };
		const rename = (connectors, to) =>
			applyAdditionalConnectorsChange(
				{ connectors, additionalConnectors: { appErrors: entry } },
				{ [to]: entry },
				{ from: "appErrors", to },
			);
		expect(rename(["+appErrors"], "newErrors").connectors).toEqual(["+newErrors"]);
		expect(rename(["+APPERRORS", "Linux"], "newErrors").connectors).toEqual([
			"+newErrors",
			"Linux",
		]);
		expect(rename(["!appErrors"], "newErrors").connectors).toEqual(["!newErrors"]);
		expect(rename(["+appErrors"], "AppErrors").connectors).toEqual(["+AppErrors"]);
		expect(rename([], "newErrors")).not.toHaveProperty("connectors");
	});

	it("sends the additional connectors in automatic mode", () => {
		const state = hostConfigToFormState("srv", {
			attributes: { "host.name": "srv" },
			protocols: { ssh: { username: "user" } },
		});
		const additionalConnectors = { lfTest: { uses: "LogFiles", force: true, variables: {} } };
		const payload = buildHostPayloadFromForm({
			...state,
			connectorDetectionMode: "automatic",
			additionalConnectors,
		});
		expect(payload).not.toHaveProperty("connectors");
		expect(Object.keys(payload.additionalConnectors)).toEqual(["lfTest"]);
	});

	it("loads a resource with additional connectors and no directive in automatic mode", () => {
		const config = {
			attributes: { "host.name": "srv" },
			protocols: { ssh: { username: "user" } },
			additionalConnectors: { lfTest: { uses: "LogFiles", variables: {} } },
		};
		const state = hostConfigToFormState("srv", config);
		expect(state.connectorDetectionMode).toBe("automatic");
		expect(normalizeHostFormState(state).connectorDetectionMode).toBe("automatic");
		expect(
			hostConfigToFormState("srv", { ...config, connectors: ["+lfTest"] }).connectorDetectionMode,
		).toBe("manual");
	});

	it("removes force directive when an instance is deleted", () => {
		const patch = applyAdditionalConnectorsChange(
			{
				connectors: ["+OldInstance", "Linux"],
				additionalConnectors: {
					OldInstance: { uses: "PureStorageREST", force: true, variables: {} },
				},
				connectorDetectionMode: "manual",
			},
			{},
		);
		expect(patch.connectors).toEqual(["Linux"]);
		expect(patch.additionalConnectors).toEqual({});
	});
});

describe("collectConnectorVariablesErrors", () => {
	it("requires at least one instance per selected template", () => {
		const result = collectConnectorVariablesErrors({
			additionalConnectors: {},
			selectedVariableConnectorTemplates: ["PureStorageREST"],
		});
		expect(result.valid).toBe(false);
		expect(result.errors._connectorVariables).toMatch(/at least one instance/i);
	});

	it("flags an empty in-progress connector ID edit", () => {
		const result = collectConnectorVariablesErrors({
			additionalConnectors: {
				MyPure: { uses: "PureStorageREST", force: true, variables: {} },
			},
			selectedVariableConnectorTemplates: ["PureStorageREST"],
			editDraft: { instanceKey: "MyPure", instanceId: "" },
		});
		expect(result.valid).toBe(false);
		expect(result.errors["additionalConnectors.MyPure.id"]).toMatch(/required/i);
		expect(result.highlightInstanceId).toBe("MyPure");
	});

	it("flags duplicate connector IDs in the active edit", () => {
		const result = collectConnectorVariablesErrors({
			additionalConnectors: {
				MyPure: { uses: "PureStorageREST", force: true, variables: {} },
				Other: { uses: "PureStorageREST", force: true, variables: {} },
			},
			selectedVariableConnectorTemplates: ["PureStorageREST"],
			editDraft: { instanceKey: "Other", instanceId: "MyPure" },
		});
		expect(result.valid).toBe(false);
		expect(result.errors["additionalConnectors.Other.id"]).toMatch(/already in use/i);
		expect(result.highlightInstanceId).toBe("Other");
	});
});

describe("instance variable values", () => {
	const defs = [{ name: "restQueryPath", defaultValue: "/api" }];

	it("preserves explicit empty strings when reading stored values", () => {
		expect(readInstanceVariableValues({ restQueryPath: "" }, defs)).toEqual({ restQueryPath: "" });
	});

	it("falls back to defaults only for keys missing from stored values", () => {
		expect(readInstanceVariableValues({}, defs)).toEqual({ restQueryPath: "/api" });
	});

	it("keeps cleared values when normalizing for persistence", () => {
		expect(normalizeInstanceVariableValues({ restQueryPath: "" }, defs)).toEqual({
			restQueryPath: "",
		});
	});
});

describe("connector category tabs", () => {
	it("finds catalog connectors by id with case-insensitive fallback", () => {
		const catalog = [{ id: "LinuxProcess", tags: ["System"] }];
		expect(findCatalogConnectorById(catalog, "LinuxProcess")?.id).toBe("LinuxProcess");
		expect(findCatalogConnectorById(catalog, "linuxprocess")?.id).toBe("LinuxProcess");
		expect(getConnectorDirectiveRowKey("LinuxProcess")).toBe("connector:LinuxProcess");
	});

	it("dedupes catalog entries by connector id", () => {
		const linux = { id: "LinuxProcess", displayName: "Linux Process", tags: ["System"] };
		const deduped = dedupeConnectorCatalogById([linux, { ...linux, information: "dup" }]);
		expect(deduped).toHaveLength(1);
		expect(deduped[0].information).toBeUndefined();
	});

	it("filters connectors by category tag", () => {
		const systemConnector = { id: "LinuxProcess", tags: ["System"] };
		const storageConnector = { id: "Pure", tags: ["Storage"] };
		expect(connectorMatchesCategoryTab(systemConnector, "system")).toBe(true);
		expect(connectorMatchesCategoryTab(systemConnector, "storage")).toBe(false);
		expect(connectorMatchesListFilters(storageConnector, "", new Set(), "system")).toBe(false);
	});
});

describe("connectorDocumentationUrl", () => {
	it("builds the connector documentation URL from the connector id in lowercase", () => {
		expect(connectorDocumentationUrl("Linux")).toBe(
			"https://metricshub.com/docs/latest/connectors/linux",
		);
	});

	it("encodes special characters in connector ids", () => {
		expect(connectorDocumentationUrl("my connector")).toBe(
			"https://metricshub.com/docs/latest/connectors/my%20connector",
		);
	});
});

const windowsWmiConnector = {
	id: "WindowsOS",
	displayName: "Windows",
	appliesToHostTypes: ["windows"],
	requiredProtocols: ["wmi", "winrm"],
};

describe("automatic host.type detection (no host.type)", () => {
	it("labels an empty host.type as Automatic", () => {
		expect(formatHostTypeLabel("")).toBe("Automatic");
	});

	it.each([
		[{ hostType: "windows" }, "windows", "Windows"],
		[{ hostType: "oob" }, "oob", "Management Card"],
		[{ detectedHostTypes: ["linux", "oob"] }, "linux", "Linux"],
		[{ detectedHostTypes: ["oob"] }, "oob", "Management Card"],
		[{ detectedHostTypes: ["network", "oob", "storage"] }, "", "Network or Storage"],
		[{ detectedHostTypes: ["network", "other", "storage"] }, "", "Network, Storage, or Other"],
		[{ detectedHostTypes: [] }, "", ""],
		[undefined, "", ""],
	])("gives the host type of the monitored resource %j", (resource, hostType, label) => {
		expect(getResourceHostType(resource)).toBe(hostType);
		expect(formatResourceHostType(resource)).toBe(label);
	});

	it("offers vms and tru64, accepted by the engine", () => {
		expect(HOST_TYPES).toEqual(expect.arrayContaining(["vms", "tru64"]));
	});

	it("treats every connector as type-compatible, protocols still apply", () => {
		const annotated = annotateConnectorCatalog(
			[tapeLibrarySnmpConnector, diskArraySnmpConnector, linuxSshConnector],
			{ hostType: "", protocols: ["snmp"] },
		);
		expect(annotated.filter((item) => item.compatible).map((item) => item.id)).toEqual([
			"DellTL2000",
			"SomeDiskArray",
		]);
	});

	it("takes the host as Windows when WMI or WinRM is configured", () => {
		const annotated = annotateConnectorCatalog(
			[windowsWmiConnector, linuxSshConnector, diskArraySnmpConnector],
			{ hostType: "", protocols: ["winrm", "ipmi"] },
		);
		expect(annotated.filter((item) => item.compatible).map((item) => item.id)).toEqual([
			"WindowsOS",
		]);
	});

	it("keeps every type when another protocol may contradict WMI or WinRM", () => {
		// SSH or SNMP may name another system: the engine then tests the connectors of both
		const annotated = annotateConnectorCatalog(
			[windowsWmiConnector, linuxSshConnector, diskArraySnmpConnector],
			{ hostType: "", protocols: ["winrm", "ssh", "snmp"] },
		);
		expect(annotated.filter((item) => item.compatible).map((item) => item.id)).toEqual([
			"WindowsOS",
			"Linux",
			"SomeDiskArray",
		]);
	});

	it("rejects an unknown declared host.type", () => {
		const result = evaluateConnectorCompatibility(linuxSshConnector, {
			hostType: "nope",
			protocols: ["ssh"],
		});
		expect(result.compatible).toBe(false);
		expect(result.incompatibilityReasons[0]).toContain("Invalid host.type: nope");
	});

	it("shows the host.type inherited from the resource group, Automatic otherwise", () => {
		const resource = { attributes: { "host.name": "srv" } };
		expect(hostConfigToTableRow("srv", resource, "storage").hostType).toBe("storage");
		expect(hostConfigToTableRow("srv", resource).hostType).toBe("Automatic");
		expect(
			hostConfigToTableRow("srv", { attributes: { "host.type": "linux" } }, "storage").hostType,
		).toBe("linux");
	});

	it("omits host.type from the payload, and removes an existing one", () => {
		const state = hostConfigToFormState("srv", {
			attributes: { "host.name": "srv", "host.type": "linux" },
		});
		expect(state.hostType).toBe("linux");
		expect(buildHostPayloadFromForm(state).attributes["host.type"]).toBe("linux");
		expect(buildHostPayloadFromForm({ ...state, hostType: "" }).attributes).not.toHaveProperty(
			"host.type",
		);
	});
});
