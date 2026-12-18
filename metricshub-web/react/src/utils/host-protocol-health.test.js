import { describe, expect, it } from "vitest";
import { parseProtocolUpMetrics, protocolStatusDisplay } from "./host-protocol-health";
import { aggregateMultiHostHealth } from "../components/hosts/HostsResourceTable";

describe("parseProtocolUpMetrics", () => {
	it("reads a key without check as the connectivity", () => {
		expect(
			parseProtocolUpMetrics({
				'metricshub.host.up{protocol="snmp"}': 1,
				'metricshub.host.up{protocol="wmi"}': { value: 0 },
			}),
		).toEqual({ snmp: "up", wmi: "down" });
	});

	it("reports refused when the service answers and the authentication is 0", () => {
		expect(
			parseProtocolUpMetrics({
				'metricshub.host.up{protocol="wbem", check="connectivity"}': 1,
				'metricshub.host.up{protocol="wbem", check="authentication"}': 0,
			}),
		).toEqual({ wbem: "refused" });
	});

	it("reports refused when one HTTP connector out of two refuses the credentials", () => {
		expect(
			parseProtocolUpMetrics({
				'metricshub.host.up{protocol="http", check="connectivity"}': 1,
				'metricshub.host.up{protocol="http", check="authentication", connector_id="a"}': 0,
				'metricshub.host.up{protocol="http", check="authentication", connector_id="b"}': 1,
			}),
		).toEqual({ http: "refused" });
	});

	it("reports down when the service does not answer, even with an earlier refused authentication", () => {
		expect(
			parseProtocolUpMetrics({
				'metricshub.host.up{protocol="wbem", check="authentication"}': 0,
				'metricshub.host.up{protocol="wbem", check="connectivity"}': 0,
			}),
		).toEqual({ wbem: "down" });
	});

	it("reports up when the authentication is accepted, and down when the service does not answer", () => {
		expect(
			parseProtocolUpMetrics({
				'metricshub.host.up{protocol="ssh", check="connectivity"}': 1,
				'metricshub.host.up{protocol="ssh", check="authentication"}': 1,
				'metricshub.host.up{protocol="winrm", check="connectivity"}': 0,
			}),
		).toEqual({ ssh: "up", winrm: "down" });
	});

	it("does not depend on the order of the attributes", () => {
		expect(
			parseProtocolUpMetrics({
				'metricshub.host.up{check="connectivity", protocol="ipmi"}': 1,
				'metricshub.host.up{check="authentication", protocol="ipmi"}': 0,
			}),
		).toEqual({ ipmi: "refused" });
	});

	it("ignores other metrics and reports an unknown value as null", () => {
		expect(
			parseProtocolUpMetrics({
				'metricshub.host.up{protocol="jdbc", check="connectivity"}': "n/a",
				'metricshub.host.response_time{protocol="jdbc", check="connectivity"}': 0.2,
				'metricshub.host.response_time{protocol="jdbc", check="authentication"}': 0,
				"metricshub.host.observed": 1,
			}),
		).toEqual({ jdbc: null });
	});
});

describe("protocolStatusDisplay", () => {
	it("maps every status to a color and a label", () => {
		expect(protocolStatusDisplay("up")).toEqual({ color: "success.main", label: "Answers" });
		expect(protocolStatusDisplay("refused")).toEqual({
			color: "warning.main",
			label: "Answers, configured access refused",
		});
		expect(protocolStatusDisplay("down")).toEqual({
			color: "error.main",
			label: "Does not answer",
		});
		expect(protocolStatusDisplay(undefined)).toEqual({ color: "text.disabled", label: "Unknown" });
	});
});

describe("aggregateMultiHostHealth", () => {
	it("counts the refused hosts apart", () => {
		expect(
			aggregateMultiHostHealth("cfg", ["a", "b", "c", "d"], ["wbem"], {
				"cfg-1-a": { wbem: "up" },
				"cfg-2-b": { wbem: "refused" },
				"cfg-3-c": { wbem: "down" },
			}),
		).toEqual({ wbem: { up: 1, refused: 1, down: 1, unknown: 1 } });
	});
});
