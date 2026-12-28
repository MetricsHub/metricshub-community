import CableIcon from "@mui/icons-material/Cable";
import CodeIcon from "@mui/icons-material/Code";
import HttpIcon from "@mui/icons-material/Http";
import HubIcon from "@mui/icons-material/Hub";
import MemoryIcon from "@mui/icons-material/Memory";
import NetworkPingIcon from "@mui/icons-material/NetworkPing";
import RouterIcon from "@mui/icons-material/Router";
import SensorsIcon from "@mui/icons-material/Sensors";
import TerminalIcon from "@mui/icons-material/Terminal";
import WindowIcon from "@mui/icons-material/Window";
import DatabaseIcon from "./DatabaseIcon";

/** @type {Record<string, { Icon: import("@mui/material").SvgIconComponent; summary: string }>} */
export const PROTOCOL_PICKER_METADATA = {
	http: {
		Icon: HttpIcon,
		summary: "REST APIs and web services",
	},
	ipmi: {
		Icon: SensorsIcon,
		summary: "Hardware health from the management card (BMC)",
	},
	jdbc: {
		Icon: DatabaseIcon,
		summary: "SQL queries on a database",
	},
	jmx: {
		Icon: MemoryIcon,
		summary: "MBeans of a Java application",
	},
	oscommand: {
		Icon: CodeIcon,
		summary: "Commands run on the agent's own host",
	},
	ping: {
		Icon: NetworkPingIcon,
		summary: "Reachability check",
	},
	snmp: {
		Icon: RouterIcon,
		summary: "SNMP queries with a community string",
	},
	snmpv3: {
		Icon: RouterIcon,
		summary: "SNMP queries with authentication and encryption",
	},
	ssh: {
		Icon: TerminalIcon,
		summary: "Commands and files on a remote host",
	},
	wbem: {
		Icon: HubIcon,
		summary: "CIM queries to a WBEM server",
	},
	winrm: {
		Icon: WindowIcon,
		summary: "WMI queries and commands on a remote Windows host",
	},
	wmi: {
		Icon: WindowIcon,
		summary: "WMI queries on a Windows host, from a Windows agent",
	},
};

/**
 * @param {string} protocolId
 * @returns {{ Icon: import("@mui/material").SvgIconComponent; summary: string }}
 */
export const getProtocolPickerMetadata = (protocolId) =>
	PROTOCOL_PICKER_METADATA[protocolId] || {
		Icon: CableIcon,
		summary: "Protocol configuration",
	};
