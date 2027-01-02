import { compareLocale } from "../../utils/alphabetic-sort";
import { getHostNames, validateHostNameValue } from "../../utils/host-names";
import {
	buildProtocolHostnamePayload,
	splitHostnameOverrides,
} from "../../utils/host-name-overrides";

/** @typedef {'text' | 'password' | 'number' | 'boolean' | 'select' | 'radio' | 'authChoice' | 'modeChoice'} FieldType */

/**
 * @typedef {object} AuthChoiceCredentialField
 * @property {string} fieldName
 * @property {string} fieldLabel
 * @property {'text' | 'password' | 'textarea'} fieldType
 * @property {boolean} [required]
 * @property {string} [placeholder]
 */

/**
 * @typedef {object} AuthChoiceOption
 * @property {string} value toggle value (e.g. password | privateKey | skipAuth)
 * @property {string} label toggle label
 * @property {string} [fieldName] single credential field (SSH password / private key)
 * @property {string} [fieldLabel]
 * @property {'text' | 'password' | 'textarea'} [fieldType]
 * @property {string} [placeholder]
 * @property {AuthChoiceCredentialField[]} [fields] multiple credential fields (IPMI username + password)
 * @property {boolean} [skipAuth] selects IPMI skip-authentication mode (no credential fields)
 */

/**
 * @typedef {object} ProtocolField
 * @property {string} name
 * @property {string} label
 * @property {FieldType} type
 * @property {boolean} [required]
 * @property {boolean} [advanced]
 * @property {string} [helperText]
 * @property {string} [helpTooltip]
 * @property {(values: Record<string, unknown>) => boolean} [showIf]
 * @property {{ value: string | number | boolean; label: string; clears?: string[] }[]} [options]
 * @property {(value: unknown) => { value: string; label: string } | null} [extraOption] select option added for the current value only (e.g. a YAML-only setting)
 * @property {AuthChoiceOption[]} [authOptions]
 */

/** Help tooltip for IPMI authentication mode. */
export const IPMI_AUTH_TOOLTIP = `IPMI-over-LAN supports two access modes:

• BMC credentials — sign in with a BMC username and password. Add a BMC key under Advanced options for two-key authentication.

• Open BMC — connect without credentials when the BMC allows unauthenticated access.`;

/** Help tooltip for SNMPv3 context name. */
export const SNMPV3_CONTEXT_NAME_TOOLTIP = `SNMPv3 context name identifies which logical SNMP agent to query on the device.

Leave blank to use the default context. Set it only when your agent or vendor documentation requires a specific context (for example multi-VRF routers or modular chassis).`;

/** Help tooltip for protocol-level hostname override (collection vs. reported metrics). */
export const PROTOCOL_HOSTNAME_TOOLTIP =
	"The hostname used for collection can be differentiated from the hostname reported in metrics.";

/** Advanced protocol field: optional collection hostname override. */
export const PROTOCOL_HOSTNAME_FIELD = {
	name: "hostname",
	label: "Hostname",
	type: "text",
	advanced: true,
	helpTooltip: PROTOCOL_HOSTNAME_TOOLTIP,
};

/** Help tooltip for the external JDBC driver fields (resource-level driver block). */
export const JDBC_DRIVER_TOOLTIP = `MetricsHub ships with a set of built-in JDBC drivers. Use these fields to connect with a database whose driver is not bundled, by providing an external JDBC driver.

• JDBC Driver Class Name — fully-qualified java.sql.Driver implementation (for example com.ibm.as400.access.AS400JDBCDriver).

• Driver JAR Path — optional path to the driver JAR file. Placeholders such as $APP_DIR, $USER_HOME, and $WORKING_DIR are accepted. Leave empty to scan the default drivers directory ($APP_DIR/lib/extensions/jdbc).`;

/** Help tooltip for JDBC connection mode. */
export const JDBC_CONNECTION_MODE_TOOLTIP = `Choose how to reach the database:

• Connection URL — paste a full JDBC URL. Set the database type too if a connector names its own database: MetricsHub then builds the URL.

• Database endpoint — provide the database name, type and port; MetricsHub builds the connection.`;

/** The database types JdbcConfiguration.generateUrl() can build a URL for; other databases use a Connection URL. */
const JDBC_TYPES = [
	{ value: "MySQL", label: "MySQL" },
	{ value: "MariaDB", label: "MariaDB" },
	{ value: "PostgreSQL", label: "PostgreSQL" },
	{ value: "Oracle", label: "Oracle" },
	{ value: "mssql", label: "SQL Server" },
	{ value: "Informix", label: "Informix" },
	{ value: "ClickHouse", label: "ClickHouse" },
	{ value: "H2", label: "H2" },
];

/** Canonical host.type keys aligned with {@link DeviceKind} detection. */
export const HOST_TYPE_LABELS = {
	aix: "AIX",
	hpux: "HP-UX",
	ibmi: "IBM i",
	linux: "Linux",
	network: "Network",
	oob: "Management Card",
	other: "Other",
	solaris: "Solaris",
	storage: "Storage",
	tru64: "Tru64",
	vms: "OpenVMS",
	windows: "Windows",
};

/** Catch-all host.type key, always offered last in the form select. */
export const HOST_TYPE_OTHER = "other";

/**
 * Selectable host.type keys: concrete platforms A–Z, then the "other" catch-all.
 */
export const HOST_TYPES = [
	...Object.keys(HOST_TYPE_LABELS)
		.filter((hostType) => hostType !== HOST_TYPE_OTHER)
		.sort(compareLocale),
	HOST_TYPE_OTHER,
];

/** Label of a resource without host.type: MetricsHub detects the type from the protocols. */
export const HOST_TYPE_AUTOMATIC_LABEL = "Automatic";

/**
 * @param {string} [hostType]
 * @returns {string}
 */
export const formatHostTypeLabel = (hostType = "") =>
	HOST_TYPE_LABELS[String(hostType ?? "").trim()] ||
	String(hostType ?? "").trim() ||
	HOST_TYPE_AUTOMATIC_LABEL;

/**
 * The host types of a monitored resource, as the Explorer gets it: the declared type, otherwise the types MetricsHub
 * detected. As in the engine, a management card found beside a system does not change the type of the system.
 *
 * @param {{ hostType?: string, detectedHostTypes?: string[] }} [resource]
 * @returns {string[]} empty when not detected yet
 */
const getResourceHostTypes = ({ hostType, detectedHostTypes } = {}) => {
	if (hostType) {
		return [hostType];
	}
	const types = detectedHostTypes || [];
	// "Network, Storage, or Other": the catch-all type reads better last
	const systems = types
		.filter((type) => type !== "oob")
		.sort((a, b) => Number(a === "other") - Number(b === "other"));
	return systems.length > 0 ? systems : types;
};

/**
 * @param {{ hostType?: string, detectedHostTypes?: string[] }} [resource]
 * @returns {string} the host type of a monitored resource, "" when not known or when several are possible
 */
export const getResourceHostType = (resource) => {
	const types = getResourceHostTypes(resource);
	return types.length === 1 ? types[0] : "";
};

const HOST_TYPE_LIST_FORMAT = new Intl.ListFormat("en", { type: "disjunction" });

/**
 * @param {{ hostType?: string, detectedHostTypes?: string[] }} [resource]
 * @returns {string} label of the host type of a monitored resource ("Linux", "Network or Storage"), "" when not detected yet
 */
export const formatResourceHostType = (resource) =>
	HOST_TYPE_LIST_FORMAT.format(getResourceHostTypes(resource).map(formatHostTypeLabel));

/** Empty host.type: automatic detection, the key is left out of the saved attributes. */
export const HOST_TYPE_UNSELECTED = "";

/** User-facing copy for the host.name field (create and edit forms). */
export const HOST_NAME_UI = {
	fieldLabel: "Hostname",
	attributeName: "host.name",
	fieldHelper: "Target hostname or IP used for collection.",
};

/** User-facing copy for the host.type field (create and edit forms). */
export const HOST_TYPE_UI = {
	fieldLabel: "Host Type",
	attributeName: "host.type",
	sectionTitle: "Resource Configuration",
	sectionDescription:
		"Pick how MetricsHub reaches this host. Protocols drive connector compatibility and add configuration steps next.",
	fieldHelper: "MetricsHub detects the type from the protocols. Choose a type to force it.",
	automaticOptionLabel: "Automatic detection",
	inheritedOptionLabel: "Inherited",
	inheritedFieldHelper:
		"The resource group or the agent attributes set the type, so MetricsHub does not detect it. Choose a type to override it.",
};

/** Protocol ids that only a Windows host answers. */
export const WINDOWS_ONLY_PROTOCOL_IDS = ["wmi", "winrm"];

/** Protocol ids whose probe may name another system than Windows, when host.type is not declared. */
export const SYSTEM_PROBE_PROTOCOL_IDS = ["ssh", "snmp", "snmpv3", "http"];

/** Protocol ids requiring the MetricsHub agent itself to run on Windows. */
export const WINDOWS_AGENT_ONLY_PROTOCOL_IDS = ["wmi"];

/**
 * Whether a protocol can run from the machine hosting the MetricsHub agent.
 * WMI is native to Windows: a Linux agent cannot use it (WinRM works from any OS).
 *
 * @param {string} protocolId
 * @param {string} [agentOsType] lowercase os.type of the agent host ("" while unknown)
 * @returns {boolean}
 */
export const isProtocolAvailableOnAgentOs = (protocolId, agentOsType = "") => {
	const os = String(agentOsType ?? "")
		.trim()
		.toLowerCase();
	if (!os) {
		return true;
	}
	return !(WINDOWS_AGENT_ONLY_PROTOCOL_IDS.includes(protocolId) && os !== "windows");
};

/** Protocol ids with no use on the agent's own host, where MetricsHub runs commands and reads files itself. */
const REMOTE_ONLY_PROTOCOL_IDS = ["ssh"];

/**
 * Whether a protocol applies to a host, depending on where the host is.
 *
 * @param {string} protocolId
 * @param {"local" | "remote" | ""} [hostLocation] "local" for the agent's own host, "" while unknown
 * @returns {boolean}
 */
export const isProtocolAvailableForHostLocation = (protocolId, hostLocation = "") =>
	!(hostLocation === "local" && REMOTE_ONLY_PROTOCOL_IDS.includes(protocolId));

/**
 * @param {string} key protocol key of the YAML configuration or of a saved draft, in any letter case
 * @returns {string} protocol id of the forms (osCommand is the name of localCommand up to MetricsHub 3.9.08)
 */
export const toProtocolId = (key) => {
	const id = String(key).trim().toLowerCase();
	return id === "oscommand" ? "localcommand" : id;
};

const PROTOCOL_OPTIONS_SOURCE = [
	{ id: "ssh", label: "SSH" },
	{ id: "wmi", label: "WMI" },
	{ id: "winrm", label: "WinRM" },
	{ id: "wbem", label: "WBEM" },
	{ id: "http", label: "HTTP / HTTPS" },
	{ id: "snmp", label: "SNMP v1 / v2" },
	{ id: "snmpv3", label: "SNMP v3" },
	{ id: "ipmi", label: "IPMI" },
	{ id: "jdbc", label: "JDBC" },
	{ id: "jmx", label: "JMX" },
	{ id: "localcommand", label: "Local Commands" },
	{ id: "ping", label: "Ping (ICMP)" },
];

/** Protocol catalog entries sorted A–Z by label. */
export const PROTOCOL_OPTIONS = [...PROTOCOL_OPTIONS_SOURCE].sort((a, b) =>
	compareLocale(a.label, b.label),
);

/** Default ports per transport for protocols where port depends on HTTP vs HTTPS. */
export const TRANSPORT_LINKED_PORT_DEFAULTS = {
	http: { HTTP: 80, HTTPS: 443 },
	wbem: { HTTP: 5988, HTTPS: 5989 },
	winrm: { HTTP: 5985, HTTPS: 5986 },
};

/**
 * @param {string} protocol
 * @returns {boolean}
 */
export const hasTransportLinkedPort = (protocol) =>
	Object.prototype.hasOwnProperty.call(TRANSPORT_LINKED_PORT_DEFAULTS, protocol);

/**
 * @param {string} protocol
 * @param {unknown} transport
 * @returns {number | null}
 */
export const getDefaultPortForTransport = (protocol, transport) => {
	const map = TRANSPORT_LINKED_PORT_DEFAULTS[protocol];
	if (!map) {
		return null;
	}
	const normalized = String(transport || "")
		.trim()
		.toUpperCase();
	if (normalized === "HTTP") {
		return map.HTTP;
	}
	if (normalized === "HTTPS") {
		return map.HTTPS;
	}
	return map.HTTPS ?? map.HTTP ?? null;
};

/**
 * @param {string} protocol
 * @param {unknown} transport
 * @returns {string | undefined}
 */
export const portDescriptionForTransport = (protocol, transport) => {
	const defaultPort = getDefaultPortForTransport(protocol, transport);
	if (defaultPort == null) {
		return undefined;
	}
	const normalized = String(transport || "")
		.trim()
		.toUpperCase();
	const transportLabel = normalized === "HTTP" ? "HTTP" : "HTTPS";
	return `Default for ${transportLabel}: ${defaultPort}. Change only for a custom port.`;
};

/**
 * Inline hint for protocol ports with a fixed engine default (JMX, SNMP, …).
 *
 * @param {string} protocol
 * @returns {string | undefined}
 */
export const portDescriptionForProtocol = (protocol) => {
	const defaultPort = PROTOCOL_DEFAULTS[protocol]?.port;
	if (defaultPort === undefined || defaultPort === null || defaultPort === "") {
		return undefined;
	}
	return `Default: ${defaultPort}.`;
};

/**
 * Whether switching transport should replace the port with the new transport default.
 * Updates when the port is blank or still matches the previous transport default.
 * Custom ports are left unchanged.
 *
 * @param {string} protocol
 * @param {unknown} previousTransport
 * @param {unknown} port
 * @returns {boolean}
 */
export const shouldAutoUpdatePortForTransport = (protocol, previousTransport, port) => {
	const portStr = String(port ?? "").trim();
	if (portStr === "") {
		return true;
	}
	const previousDefault = getDefaultPortForTransport(protocol, previousTransport);
	return previousDefault != null && portStr === String(previousDefault);
};

/**
 * @param {string} protocolId
 * @param {string} [hostType]
 * @returns {boolean}
 */
export const isProtocolAvailableForHostType = (protocolId, hostType = "") => {
	const type = String(hostType ?? "").trim();
	if (!type || type === HOST_TYPE_UNSELECTED) {
		return true;
	}
	if (WINDOWS_ONLY_PROTOCOL_IDS.includes(protocolId) && type !== "windows") {
		return false;
	}
	return true;
};

/**
 * @param {string} [hostType]
 * @returns {typeof PROTOCOL_OPTIONS}
 */
export const getProtocolOptionsForHostType = (hostType = "") =>
	PROTOCOL_OPTIONS.filter((p) => isProtocolAvailableForHostType(p.id, hostType));

/** @type {Record<string, Record<string, unknown>>} */
export const PROTOCOL_DEFAULTS = {
	ssh: {
		port: 22,
		username: "",
		password: "",
		privateKey: "",
		timeout: "2m",
		useSudo: false,
		sudoCommand: "sudo",
		useSudoCommands: "",
		hostname: "",
	},
	wmi: { username: "", password: "", timeout: 30, namespace: "", hostname: "" },
	winrm: {
		username: "",
		password: "",
		protocol: "HTTP",
		port: "",
		timeout: 30,
		namespace: "",
		authentications: "NTLM",
		trustAllCertificates: true,
		hostname: "",
	},
	wbem: {
		username: "",
		password: "",
		protocol: "HTTPS",
		port: "",
		timeout: 30,
		namespace: "",
		vcenter: "",
		hostname: "",
	},
	http: { username: "", password: "", protocol: "HTTPS", port: "", timeout: 120, hostname: "" },
	snmp: {
		version: "2",
		community: "public",
		port: 161,
		timeout: 30,
		retryIntervals: "",
		hostname: "",
	},
	snmpv3: {
		username: "",
		password: "",
		privacy: "",
		privacyPassword: "",
		authType: "SHA",
		contextName: "",
		port: 161,
		timeout: 30,
		retryIntervals: "",
		hostname: "",
	},
	ipmi: {
		username: "",
		password: "",
		bmcKey: "",
		skipAuth: false,
		_authMethod: "credentials",
		timeout: 120,
		hostname: "",
	},
	jdbc: {
		_jdbcMode: "manual",
		url: "",
		type: "",
		database: "",
		port: "",
		username: "",
		password: "",
		timeout: 30,
		driverClassName: "",
		driverJarPath: "",
		hostname: "",
	},
	jmx: { username: "", password: "", port: 1099, timeout: 30, hostname: "" },
	localcommand: {
		username: "",
		password: "",
		useSudo: false,
		sudoCommand: "sudo",
		useSudoCommands: "",
		timeout: 30,
		hostname: "",
	},
	ping: { timeout: 5, hostname: "" },
};

/**
 * Engine default transport (WBEM: HTTPS, WinRM: HTTP).
 *
 * @param {string} protocol
 * @returns {"HTTP" | "HTTPS" | null}
 */
export const getDefaultTransportForProtocol = (protocol) => {
	const transport = PROTOCOL_DEFAULTS[protocol]?.protocol;
	if (!transport) {
		return null;
	}
	const normalized = String(transport).trim().toUpperCase();
	if (normalized === "HTTP" || normalized === "HTTPS") {
		return normalized;
	}
	return null;
};

/**
 * @param {string} protocol
 * @returns {string | undefined}
 */
export const transportDescriptionForProtocol = (protocol) => {
	const defaultTransport = getDefaultTransportForProtocol(protocol);
	if (!defaultTransport) {
		return undefined;
	}
	return `Default is ${defaultTransport}.`;
};

/** @type {ProtocolField} */
export const TIMEOUT_FIELD = {
	name: "timeout",
	label: "Timeout",
	advanced: true,
	type: "text",
	required: true,
};

/** Inline hint shown next to the Timeout label. */
export const TIMEOUT_FIELD_DESCRIPTION = "Seconds when no unit is given.";

/** Validation error when the value is empty, zero, or not a supported duration. */
export const TIMEOUT_FORMAT_HINT = "Enter a duration greater than 0.";

/**
 * Help tooltip for timeout fields (aligned with engine {@code TimeDeserializer}).
 * Plain numbers are seconds; units are combined largest to smallest: h, m, s, ms.
 */
export const TIMEOUT_FORMAT_TOOLTIP = `Plain numbers are treated as seconds.

Combine units from largest to smallest:
h (hour) · m (minute) · s (second) · ms (millisecond)

Examples: 30, 30s, 1m, 1m20s, 2h, 8000ms`;

/** Same pattern as {@code TimeDeserializer} in the engine (case-insensitive). */
const TIME_DURATION_PATTERN =
	/^\s*(?:(\d+)\s*(?:years?|yrs?|y))?\s*(?:(\d+)\s*(?:weeks?|wks?|w))?\s*(?:(\d+)\s*(?:days?|d))?\s*(?:(\d+)\s*(?:hours?|hrs?|h))?\s*(?:(\d+)\s*(?:minutes?|mins?|m))?\s*(?:(\d+)\s*(?:seconds?|secs?|s))?\s*(?:(\d+)\s*(?:milliseconds?|millisecs?|ms))?\s*$/i;

/** WinRM authentication select values (form); maps to YAML array via {@link winRmAuthenticationsFromForm}. */
export const WINRM_AUTH_NTLM = "NTLM";
export const WINRM_AUTH_KERBEROS = "KERBEROS";
export const WINRM_AUTH_BOTH = "NTLM,KERBEROS";

/**
 * Basic is not offered by the form (insecure, disabled by default on the WinRM service),
 * but a list containing it (set in YAML) is kept as-is so saving does not rewrite it.
 * @param {unknown} value form select value
 * @returns {boolean}
 */
export const isWinRmYamlOnlyAuthentications = (value) =>
	String(value ?? "")
		.toUpperCase()
		.split(",")
		.some((part) => part.trim() === "BASIC");

/**
 * @param {unknown} value YAML array or comma-separated string
 * @returns {string}
 */
export const winRmAuthenticationsToForm = (value) => {
	const parts = (Array.isArray(value) ? value : parseStringList(value) || [])
		.map((entry) => String(entry).trim().toUpperCase())
		.filter(Boolean);
	if (parts.length === 0) {
		return WINRM_AUTH_NTLM;
	}
	if (parts.includes("BASIC")) {
		return parts.join(",");
	}
	const hasNtlm = parts.includes("NTLM");
	const hasKerberos = parts.includes("KERBEROS");
	if (hasNtlm && hasKerberos) {
		return WINRM_AUTH_BOTH;
	}
	if (hasKerberos) {
		return WINRM_AUTH_KERBEROS;
	}
	return WINRM_AUTH_NTLM;
};

/**
 * @param {unknown} value form select value
 * @returns {string[]}
 */
export const winRmAuthenticationsFromForm = (value) => {
	const normalized = String(value ?? "")
		.trim()
		.toUpperCase()
		.replace(/\s+/g, "");
	if (isWinRmYamlOnlyAuthentications(normalized)) {
		return normalized.split(",").filter(Boolean);
	}
	if (normalized === WINRM_AUTH_BOTH || normalized === "NTLM,KERBEROS") {
		return ["NTLM", "KERBEROS"];
	}
	if (normalized === WINRM_AUTH_KERBEROS) {
		return ["KERBEROS"];
	}
	return ["NTLM"];
};

/** @type {Record<string, ProtocolField[]>} */
export const PROTOCOL_FIELDS = {
	ssh: [
		{
			name: "username",
			label: "Username",
			type: "text",
		},
		{
			name: "password",
			label: "Password",
			type: "password",
			helperText: "Or the passphrase of the private key, if the key is encrypted",
		},
		{
			name: "privateKey",
			label: "Private Key Path",
			type: "text",
			placeholder: "/path/to/private/key",
			helperText: "Authenticates with this key file; the password above then only decrypts the key",
		},
		{
			name: "port",
			label: "Port",
			type: "text",
			required: true,
			advanced: true,
			helperText: "SSH port",
		},
		TIMEOUT_FIELD,
		{
			name: "useSudo",
			label: "Use sudo",
			type: "boolean",
			advanced: true,
			helperText: "Run commands with sudo privileges",
		},
		{
			name: "sudoCommand",
			label: "Sudo command",
			type: "text",
			advanced: true,
			helperText: "Sudo command (default: sudo)",
			showIf: (values) => Boolean(values.useSudo),
		},
		{
			name: "useSudoCommands",
			label: "Sudo commands (comma-separated)",
			type: "text",
			advanced: true,
			helperText: "Commands that require sudo",
			showIf: (values) => Boolean(values.useSudo),
		},
		PROTOCOL_HOSTNAME_FIELD,
	],
	wmi: [
		{
			name: "username",
			label: "Username",
			type: "text",
			helperText: "Leave empty for the agent's own host, where Windows accepts no credentials",
		},
		{ name: "password", label: "Password", type: "password" },
		TIMEOUT_FIELD,
		PROTOCOL_HOSTNAME_FIELD,
		{ name: "namespace", label: "Force namespace", type: "text", advanced: true },
	],
	winrm: [
		{ name: "username", label: "Username", type: "text" },
		{ name: "password", label: "Password", type: "password" },
		{
			name: "protocol",
			label: "Transport",
			type: "select",
			required: true,
			options: [
				{ value: "HTTP", label: "HTTP (Encrypted)" },
				{ value: "HTTPS", label: "HTTPS" },
			],
		},
		{
			name: "port",
			label: "Port",
			type: "text",
			advanced: true,
		},
		TIMEOUT_FIELD,
		PROTOCOL_HOSTNAME_FIELD,
		{
			name: "authentications",
			label: "Authentication schemes",
			type: "select",
			advanced: true,
			helperText: "Default: NTLM.",
			options: [
				{ value: WINRM_AUTH_NTLM, label: "NTLM" },
				{ value: WINRM_AUTH_KERBEROS, label: "Kerberos" },
				{ value: WINRM_AUTH_BOTH, label: "NTLM and Kerberos" },
			],
			// Only shown for a host whose YAML already uses Basic, never offered otherwise.
			extraOption: (value) =>
				isWinRmYamlOnlyAuthentications(value)
					? {
							value,
							label: value
								.split(",")
								.map((auth) => ({ BASIC: "Basic", KERBEROS: "Kerberos" })[auth] || auth)
								.join(" and "),
						}
					: null,
		},
		{
			name: "trustAllCertificates",
			label: "Trust all certificates",
			type: "boolean",
			advanced: true,
			helperText: "Trusts all server certificates and skips hostname verification over HTTPS",
			showIf: (values) =>
				String(values.protocol ?? "")
					.trim()
					.toUpperCase() === "HTTPS",
		},
		{ name: "namespace", label: "Force namespace", type: "text", advanced: true },
	],
	wbem: [
		{ name: "username", label: "Username", type: "text" },
		{ name: "password", label: "Password", type: "password" },
		{
			name: "protocol",
			label: "Transport",
			type: "select",
			required: true,
			advanced: true,
			options: [
				{ value: "HTTP", label: "HTTP" },
				{ value: "HTTPS", label: "HTTPS" },
			],
		},
		{
			name: "port",
			label: "Port",
			type: "text",
			advanced: true,
		},
		TIMEOUT_FIELD,
		{ name: "namespace", label: "Force namespace", type: "text", advanced: true },
		{ name: "vcenter", label: "vCenter hostname", type: "text", advanced: true },
		PROTOCOL_HOSTNAME_FIELD,
	],
	http: [
		{ name: "username", label: "Username", type: "text" },
		{ name: "password", label: "Password", type: "password" },
		{
			name: "protocol",
			label: "Transport",
			type: "select",
			required: true,
			advanced: true,
			options: [
				{ value: "HTTP", label: "HTTP" },
				{ value: "HTTPS", label: "HTTPS" },
			],
		},
		{
			name: "port",
			label: "Port",
			type: "text",
			advanced: true,
		},
		TIMEOUT_FIELD,
		PROTOCOL_HOSTNAME_FIELD,
	],
	snmp: [
		{
			name: "version",
			label: "SNMP version",
			type: "select",
			required: true,
			options: [
				{ value: "1", label: "v1" },
				{ value: "2", label: "v2c" },
			],
		},
		{ name: "community", label: "Community", type: "password" },
		{ name: "port", label: "Port", type: "text", required: true, advanced: true },
		TIMEOUT_FIELD,
		{
			name: "retryIntervals",
			label: "Retry intervals (ms, comma-separated)",
			advanced: true,
			type: "text",
		},
		PROTOCOL_HOSTNAME_FIELD,
	],
	snmpv3: [
		{ name: "username", label: "Username", type: "text" },
		{ name: "password", label: "Password", type: "password" },
		{
			name: "authType",
			label: "Authentication",
			type: "select",
			options: [
				{ value: "SHA", label: "SHA" },
				{ value: "SHA256", label: "SHA256" },
				{ value: "SHA512", label: "SHA512" },
				{ value: "SHA384", label: "SHA384" },
				{ value: "SHA224", label: "SHA224" },
				{ value: "MD5", label: "MD5" },
				{ value: "NO_AUTH", label: "No auth" },
			],
		},
		{
			name: "privacy",
			label: "Privacy",
			type: "radio",
			options: [
				{ value: "", label: "None", clears: ["privacyPassword"] },
				{ value: "DES", label: "DES" },
				{ value: "AES", label: "AES" },
				{ value: "AES192", label: "AES192" },
				{ value: "AES256", label: "AES256" },
			],
		},
		{
			name: "privacyPassword",
			label: "Privacy password",
			type: "password",
			showIf: (values) => Boolean(String(values.privacy ?? "").trim()),
		},
		{ name: "port", label: "Port", type: "text", required: true, advanced: true },
		TIMEOUT_FIELD,
		{
			name: "contextName",
			label: "Context name",
			type: "text",
			helperText: "Optional. Leave blank for the default SNMP context.",
			helpTooltip: SNMPV3_CONTEXT_NAME_TOOLTIP,
			advanced: true,
		},
		{
			name: "retryIntervals",
			label: "Retry intervals (ms, comma-separated)",
			advanced: true,
			type: "text",
		},
		PROTOCOL_HOSTNAME_FIELD,
	],
	ipmi: [
		{
			name: "authentication",
			label: "Access",
			type: "authChoice",
			helpTooltip: IPMI_AUTH_TOOLTIP,
			authOptions: [
				{
					value: "credentials",
					label: "BMC credentials",
					fields: [
						{
							fieldName: "username",
							fieldLabel: "Username",
							fieldType: "text",
						},
						{
							fieldName: "password",
							fieldLabel: "Password",
							fieldType: "password",
						},
					],
				},
				{
					value: "skipAuth",
					label: "Open BMC",
					skipAuth: true,
				},
			],
		},
		TIMEOUT_FIELD,
		{
			name: "bmcKey",
			label: "BMC key (hex)",
			type: "text",
			advanced: true,
			helperText: "Two-key authentication (hexadecimal)",
			showIf: (values) => !values.skipAuth,
		},
		PROTOCOL_HOSTNAME_FIELD,
	],
	jdbc: [
		{
			name: "_jdbcMode",
			label: "Connection",
			type: "modeChoice",
			helpTooltip: JDBC_CONNECTION_MODE_TOOLTIP,
			options: [
				{ value: "manual", label: "Database endpoint", clears: ["url"] },
				{ value: "url", label: "Connection URL", clears: ["database", "port"] },
			],
		},
		// URL mode fields
		{
			name: "url",
			label: "JDBC URL",
			type: "text",
			helperText: "Full JDBC connection URL",
			showIf: (v) => (v._jdbcMode || "manual") === "url",
		},
		// Manual mode fields
		{
			name: "database",
			label: "Database name",
			type: "text",
			helperText: "Optional, except for H2. For Oracle, the name of the service.",
			showIf: (v) => (v._jdbcMode || "manual") === "manual",
		},
		{
			name: "type",
			label: "Database type",
			type: "select",
			helperText:
				"Required for a Database endpoint. With a Connection URL, only for connectors that name a database.",
			options: [{ value: "", label: "— None —" }, ...JDBC_TYPES],
			// Keep showing a type saved by an older version (e.g. DB2) instead of a blank select.
			extraOption: (v) =>
				v && !JDBC_TYPES.some(({ value }) => value === v) ? { value: v, label: v } : null,
		},
		{
			name: "port",
			label: "Port",
			type: "text",
			showIf: (v) => (v._jdbcMode || "manual") === "manual",
		},
		// Common fields
		{ name: "username", label: "Username", type: "text" },
		{ name: "password", label: "Password", type: "password" },
		TIMEOUT_FIELD,
		// External JDBC driver, written as protocols.jdbc.driver in metricshub-ui.yaml
		{
			name: "driverClassName",
			label: "JDBC Driver Class Name",
			type: "text",
			advanced: true,
			helperText: "Fully-qualified java.sql.Driver implementation",
			helpTooltip: JDBC_DRIVER_TOOLTIP,
		},
		{
			name: "driverJarPath",
			label: "Driver JAR Path",
			type: "text",
			advanced: true,
			helperText: "Path to the driver JAR; $APP_DIR, $USER_HOME, and $WORKING_DIR allowed",
			helpTooltip: JDBC_DRIVER_TOOLTIP,
		},
		PROTOCOL_HOSTNAME_FIELD,
	],
	jmx: [
		{ name: "username", label: "Username", type: "text" },
		{ name: "password", label: "Password", type: "password" },
		{ name: "port", label: "Port", type: "text", required: true, advanced: true },
		TIMEOUT_FIELD,
		PROTOCOL_HOSTNAME_FIELD,
	],
	localcommand: [
		{
			name: "username",
			label: "Username",
			type: "text",
			helperText: "Sent to the device by the commands that sign in to it, not used to run them",
		},
		{ name: "password", label: "Password", type: "password" },
		TIMEOUT_FIELD,
		{
			name: "useSudo",
			label: "Use sudo",
			type: "boolean",
			advanced: true,
			helperText: "Run commands with sudo privileges",
		},
		{
			name: "sudoCommand",
			label: "Sudo command",
			type: "text",
			advanced: true,
			showIf: (values) => Boolean(values.useSudo),
		},
		{
			name: "useSudoCommands",
			label: "Sudo commands (comma-separated)",
			type: "text",
			advanced: true,
			showIf: (values) => Boolean(values.useSudo),
		},
		PROTOCOL_HOSTNAME_FIELD,
	],
	ping: [TIMEOUT_FIELD, PROTOCOL_HOSTNAME_FIELD],
};

const parseTimeoutToSeconds = (value) => {
	if (value === "" || value === null || value === undefined) {
		return undefined;
	}
	const str = String(value).trim();
	if (str === "") {
		return undefined;
	}
	if (/^\d+$/.test(str)) {
		const n = parseInt(str, 10);
		return Number.isFinite(n) && n > 0 ? n : undefined;
	}
	const match = str.match(TIME_DURATION_PATTERN);
	if (!match) {
		return undefined;
	}
	const years = match[1] ? parseInt(match[1], 10) : 0;
	const weeks = match[2] ? parseInt(match[2], 10) : 0;
	const days = match[3] ? parseInt(match[3], 10) : 0;
	const hours = match[4] ? parseInt(match[4], 10) : 0;
	const minutes = match[5] ? parseInt(match[5], 10) : 0;
	const seconds = match[6] ? parseInt(match[6], 10) : 0;
	const milliseconds = match[7] ? parseInt(match[7], 10) : 0;
	const total =
		years * 60 * 60 * 24 * 365 +
		weeks * 60 * 60 * 24 * 7 +
		days * 60 * 60 * 24 +
		hours * 60 * 60 +
		minutes * 60 +
		seconds +
		Math.floor(milliseconds / 1000);
	return total > 0 ? total : undefined;
};

export { parseTimeoutToSeconds };

const parseNumber = (value) => {
	if (value === "" || value === null || value === undefined) {
		return undefined;
	}
	const n = Number(value);
	return Number.isFinite(n) ? n : undefined;
};

const parseRetryIntervals = (value) => {
	if (!value || !String(value).trim()) {
		return undefined;
	}
	const parts = String(value)
		.split(",")
		.map((s) => parseInt(s.trim(), 10))
		.filter((n) => Number.isFinite(n));
	return parts.length ? parts : undefined;
};

const parseStringList = (value) => {
	if (!value || !String(value).trim()) {
		return undefined;
	}
	const parts = String(value)
		.split(",")
		.map((s) => s.trim())
		.filter(Boolean);
	return parts.length ? parts : undefined;
};

/**
 * @param {string} protocol
 * @param {Record<string, unknown>} values
 * @param {{ hostNames?: string[] }} [options] resource host.name entries, in resource
 *   order, so a multi-host hostname override is emitted index-aligned and blank-filled
 * @returns {Record<string, unknown>}
 */
export const buildProtocolConfigFromForm = (protocol, values, options = {}) => {
	const raw = { ...values };
	/** @type {Record<string, unknown>} */
	const config = {};

	const setIfPresent = (key, val) => {
		if (val !== undefined && val !== null && val !== "") {
			config[key] = val;
		}
	};

	switch (protocol) {
		case "ssh": {
			setIfPresent("username", raw.username);
			setIfPresent("password", raw.password);
			setIfPresent("privateKey", raw.privateKey);
			setIfPresent("port", parseNumber(raw.port));
			setIfPresent("timeout", parseTimeoutToSeconds(raw.timeout));
			if (raw.useSudo) {
				config.useSudo = true;
				setIfPresent("sudoCommand", raw.sudoCommand);
				{
					const cmds = parseStringList(raw.useSudoCommands);
					if (cmds) {
						config.useSudoCommands = cmds;
					}
				}
			}
			break;
		}
		case "wmi":
			setIfPresent("username", raw.username);
			setIfPresent("password", raw.password);
			setIfPresent("timeout", parseTimeoutToSeconds(raw.timeout));
			setIfPresent("namespace", raw.namespace);
			break;
		case "winrm":
			setIfPresent("username", raw.username);
			setIfPresent("password", raw.password);
			setIfPresent("protocol", raw.protocol);
			setIfPresent("port", parseNumber(raw.port));
			setIfPresent("timeout", parseTimeoutToSeconds(raw.timeout));
			setIfPresent("namespace", raw.namespace);
			{
				const auths = winRmAuthenticationsFromForm(raw.authentications);
				const isDefaultNtlm = auths.length === 1 && auths[0] === "NTLM";
				if (!isDefaultNtlm) {
					config.authentications = auths;
				}
			}
			// The engine trusts all certificates by default: only an explicit opt-out is written.
			if (raw.trustAllCertificates === false || raw.trustAllCertificates === "false") {
				config.trustAllCertificates = false;
			}
			break;
		case "wbem":
			setIfPresent("username", raw.username);
			setIfPresent("password", raw.password);
			setIfPresent("protocol", raw.protocol);
			setIfPresent("port", parseNumber(raw.port));
			setIfPresent("timeout", parseTimeoutToSeconds(raw.timeout));
			setIfPresent("namespace", raw.namespace);
			setIfPresent("vcenter", raw.vcenter);
			break;
		case "http": {
			const transport = String(raw.protocol ?? "HTTPS")
				.trim()
				.toUpperCase();
			config.https = transport !== "HTTP";
			setIfPresent("port", parseNumber(raw.port));
			setIfPresent("username", raw.username);
			setIfPresent("password", raw.password);
			setIfPresent("timeout", parseTimeoutToSeconds(raw.timeout));
			break;
		}
		case "snmp":
			setIfPresent("version", raw.version);
			setIfPresent("community", raw.community);
			setIfPresent("port", parseNumber(raw.port));
			setIfPresent("timeout", parseTimeoutToSeconds(raw.timeout));
			{
				const retries = parseRetryIntervals(raw.retryIntervals);
				if (retries) {
					config.retryIntervals = retries;
				}
			}
			break;
		case "snmpv3":
			setIfPresent("username", raw.username);
			setIfPresent("password", raw.password);
			setIfPresent("privacy", raw.privacy);
			if (String(raw.privacy ?? "").trim()) {
				setIfPresent("privacyPassword", raw.privacyPassword);
			}
			setIfPresent("authType", raw.authType);
			setIfPresent("contextName", raw.contextName);
			setIfPresent("port", parseNumber(raw.port));
			setIfPresent("timeout", parseTimeoutToSeconds(raw.timeout));
			{
				const retries = parseRetryIntervals(raw.retryIntervals);
				if (retries) {
					config.retryIntervals = retries;
				}
			}
			break;
		case "ipmi":
			if (raw.skipAuth) {
				config.skipAuth = true;
			} else {
				setIfPresent("username", raw.username);
				setIfPresent("password", raw.password);
				setIfPresent("bmcKey", raw.bmcKey);
			}
			setIfPresent("timeout", parseTimeoutToSeconds(raw.timeout));
			break;
		case "jdbc":
			setIfPresent("url", raw.url);
			setIfPresent("username", raw.username);
			setIfPresent("password", raw.password);
			setIfPresent("type", raw.type);
			setIfPresent("database", raw.database);
			setIfPresent("port", parseNumber(raw.port));
			setIfPresent("timeout", parseTimeoutToSeconds(raw.timeout));
			{
				// External JDBC driver: className is required by the backend parser,
				// so an orphan jarPath is never written.
				const driverClassName = String(raw.driverClassName ?? "").trim();
				const driverJarPath = String(raw.driverJarPath ?? "").trim();
				if (driverClassName) {
					config.driver = driverJarPath
						? { className: driverClassName, jarPath: driverJarPath }
						: { className: driverClassName };
				}
			}
			break;
		case "jmx":
			setIfPresent("port", parseNumber(raw.port));
			setIfPresent("username", raw.username);
			setIfPresent("password", raw.password);
			setIfPresent("timeout", parseTimeoutToSeconds(raw.timeout));
			break;
		case "localcommand":
			setIfPresent("username", raw.username);
			setIfPresent("password", raw.password);
			if (raw.useSudo) {
				config.useSudo = true;
				setIfPresent("sudoCommand", raw.sudoCommand);
				{
					const cmds = parseStringList(raw.useSudoCommands);
					if (cmds) {
						config.useSudoCommands = cmds;
					}
				}
			}
			setIfPresent("timeout", parseTimeoutToSeconds(raw.timeout));
			break;
		case "ping":
			setIfPresent("timeout", parseTimeoutToSeconds(raw.timeout));
			break;
		default:
			break;
	}

	// Multi-host resources get a full-length array (one entry per host.name entry, in
	// order, blanks replaced by the host.name entry itself); duplicates are preserved.
	setIfPresent("hostname", buildProtocolHostnamePayload(raw.hostname, options.hostNames || []));

	return config;
};

/**
 * @param {string} protocol
 * @param {Record<string, unknown>} config
 * @returns {Record<string, unknown>}
 */
export const protocolConfigToForm = (protocol, config = {}) => {
	const defaults = PROTOCOL_DEFAULTS[protocol] || {};
	/** @type {Record<string, unknown>} */
	const form = { ...defaults };

	if (protocol === "jdbc") {
		// Infer UI mode from which fields are configured in YAML.
		const cfg = config || {};
		// A URL without database name or port means URL mode; the database type is shown in both modes.
		form._jdbcMode = cfg.url && !cfg.database && !cfg.port ? "url" : "manual";
		// Flatten the driver block into the form fields.
		form.driverClassName = String(cfg.driver?.className ?? "");
		form.driverJarPath = String(cfg.driver?.jarPath ?? "");
	}

	if (protocol === "ipmi") {
		form._authMethod = config?.skipAuth ? "skipAuth" : "credentials";
	}

	Object.entries(config || {}).forEach(([key, value]) => {
		if (value === undefined || value === null) {
			return;
		}
		if (key === "driver") {
			// Already flattened into driverClassName / driverJarPath above.
			return;
		}
		if (key === "useSudoCommands" || key === "retryIntervals") {
			form[key] = Array.isArray(value) ? value.join(", ") : String(value);
		} else if (key === "authentications" && protocol === "winrm") {
			form[key] = winRmAuthenticationsToForm(value);
		} else if (key === "authentications") {
			form[key] = Array.isArray(value) ? value.join(", ") : String(value);
		} else if (typeof value === "boolean") {
			form[key] = value;
		} else {
			form[key] = value;
		}
	});

	if (protocol === "http") {
		if (config.https !== undefined) {
			form.protocol = config.https === false ? "HTTP" : "HTTPS";
		}
	}

	return form;
};

/**
 * Active authentication mode for protocols with an auth-choice UI.
 *
 * @param {string} protocol
 * @param {Record<string, unknown>} protocolConfig
 * @returns {string | null}
 */
export const resolveProtocolAuthMethod = (protocol, protocolConfig) => {
	if (protocol === "ipmi") {
		if (protocolConfig.skipAuth) {
			return "skipAuth";
		}
		const explicit = String(protocolConfig._authMethod ?? "").trim();
		return explicit || "credentials";
	}
	return null;
};

/**
 * @param {unknown} value
 * @param {{ required?: boolean; label?: string }} [options]
 * @returns {string | null}
 */
export const validateTimeoutValue = (value, { required = false, label = "Timeout" } = {}) => {
	const timeoutStr = String(value ?? "").trim();
	if (timeoutStr === "") {
		return required ? `${label} is required` : null;
	}
	const seconds = parseTimeoutToSeconds(timeoutStr);
	if (seconds === undefined || seconds <= 0) {
		return TIMEOUT_FORMAT_HINT;
	}
	return null;
};

export const MIN_PORT = 1;
export const MAX_PORT = 65535;
export const PORT_RANGE_HINT = `Must be between ${MIN_PORT} and ${MAX_PORT}.`;

/**
 * @param {unknown} value
 * @returns {string}
 */
export const sanitizePortInput = (value) => String(value ?? "").replace(/\D/g, "");

/**
 * @param {unknown} value
 * @param {{ required?: boolean; label?: string }} [options]
 * @returns {string | null}
 */
export const validatePortValue = (value, { required = false, label = "Port" } = {}) => {
	const portStr = String(value ?? "").trim();
	if (portStr === "") {
		return required ? `${label} is required` : null;
	}
	if (!/^\d+$/.test(portStr)) {
		return PORT_RANGE_HINT;
	}
	const portNum = Number(portStr);
	if (!Number.isInteger(portNum) || portNum < MIN_PORT || portNum > MAX_PORT) {
		return PORT_RANGE_HINT;
	}
	return null;
};

/**
 * Collects all validation errors for a protocol configuration form.
 *
 * @param {string} protocol
 * @param {Record<string, unknown>} protocolConfig
 * @param {{ hostName?: string | string[] }} [options]
 * @returns {Record<string, string>}
 */
export const collectProtocolConfigErrors = (protocol, protocolConfig, options = {}) => {
	const fields = PROTOCOL_FIELDS[protocol] || [];
	/** @type {Record<string, string>} */
	const errors = {};
	const hostnameError = validateHostNameValue(options.hostName);
	if (hostnameError) errors.hostName = hostnameError;
	const protocolHostnameError = validateHostNameValue(protocolConfig.hostname);
	if (protocolHostnameError) errors.hostname = protocolHostnameError;

	for (const field of fields) {
		if (field.showIf && !field.showIf(protocolConfig)) {
			continue;
		}
		if (field.type === "authChoice" || field.type === "modeChoice") {
			continue;
		}

		const val = protocolConfig[field.name];
		const isEmpty = val === undefined || val === null || String(val).trim() === "";

		if (field.name === "port") {
			const portError = validatePortValue(val, {
				required: Boolean(field.required),
				label: field.label,
			});
			if (portError) {
				errors.port = portError;
			}
			continue;
		}

		if (field.name === "timeout") {
			const timeoutError = validateTimeoutValue(val, {
				required: Boolean(field.required),
				label: field.label,
			});
			if (timeoutError) {
				errors.timeout = timeoutError;
			}
			continue;
		}

		if (!field.required) {
			continue;
		}
		if (isEmpty) {
			errors[field.name] = `${field.label} is required`;
		}
	}

	if (protocol === "jdbc") {
		const hasUrl = String(protocolConfig.url || "").trim();
		const hasType = String(protocolConfig.type || "").trim();
		if (!hasUrl && !hasType) {
			const message = "Provide a JDBC URL or a database type";
			errors.url = message;
			errors.type = message;
		}
		if (
			!hasUrl &&
			hasType.toLowerCase() === "h2" &&
			!String(protocolConfig.database || "").trim()
		) {
			// The database field is hidden with a Connection URL
			if (protocolConfig._jdbcMode === "url") {
				errors.url = "JDBC URL is required";
			} else {
				errors.database = "Database name is required for H2";
			}
		}
		// The backend driver block requires className; jarPath alone is rejected.
		const hasDriverClassName = String(protocolConfig.driverClassName || "").trim();
		const hasDriverJarPath = String(protocolConfig.driverJarPath || "").trim();
		if (hasDriverJarPath && !hasDriverClassName) {
			errors.driverClassName = "JDBC Driver Class Name is required when a driver JAR path is set";
		}
	}

	// No count check on the multi-host hostname override: the mapping table emits
	// full-length arrays, blank slots fall back to the host.name entry at payload
	// build, and legacy shorter lists keep the agent's clamp-to-last semantics.
	// A single-host resource, however, takes exactly one override value — the
	// payload builder would otherwise silently keep only the first entry.
	{
		const resourceHostnameCount = getHostNames(options.hostName).length;
		const overrideCount = splitHostnameOverrides(protocolConfig.hostname).filter(Boolean).length;
		if (resourceHostnameCount <= 1 && overrideCount > 1) {
			errors.hostname = "Define a single hostname (this resource has one host.name entry)";
		}
	}

	return errors;
};
