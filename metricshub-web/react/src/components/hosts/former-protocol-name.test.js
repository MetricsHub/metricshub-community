import { describe, expect, it } from "vitest";
import { normalizeHostFormState } from "./host-config-state";
import {
	buildHostPayloadFromForm,
	getHostProtocolNames,
	hostConfigToFormState,
} from "./host-config-utils";

const host = (protocols) => ({ attributes: { "host.name": "localhost" }, protocols });
const save = (config) =>
	buildHostPayloadFromForm(normalizeHostFormState(hostConfigToFormState("host", config, null)))
		.protocols;

describe("former name of the localCommand protocol", () => {
	it.each(["osCommand", "localCommand", "oscommand"])("keeps %s when the host is saved", (key) => {
		const config = host({ [key]: { timeout: 42 } });
		expect(getHostProtocolNames(config)).toEqual(["localcommand"]);
		expect(save(config)).toMatchObject({ localcommand: { timeout: 42 } });
	});

	it("keeps the protocol of a draft saved with the former name", () => {
		const draft = {
			selectedProtocols: ["oscommand", "ssh"],
			protocols: { oscommand: { timeout: 42 } },
		};
		const state = normalizeHostFormState(draft);
		expect(state.selectedProtocols).toEqual(["localcommand", "ssh"]);
		expect(state.protocols).toEqual({ localcommand: { timeout: 42 } });
	});

	it("prefers localCommand when a host has both names, as the agent does", () => {
		const former = { osCommand: { timeout: 1 } };
		const current = { localCommand: { timeout: 2 } };
		expect(save(host({ ...former, ...current }))).toMatchObject({ localcommand: { timeout: 2 } });
		expect(save(host({ ...current, ...former }))).toMatchObject({ localcommand: { timeout: 2 } });
	});
});
