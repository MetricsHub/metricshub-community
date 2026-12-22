import { beforeEach, describe, expect, it, vi } from "vitest";
import { uiConfigApi } from "../../api/ui-config";
import { runHostTypeDetection } from "./protocol-test";
import { PROTOCOL_DEFAULTS } from "./protocol-definitions";

vi.mock("../../api/ui-config", () => ({
	uiConfigApi: {
		detectHostType: vi.fn(),
	},
}));

const detect = (overrides = {}) =>
	runHostTypeDetection({
		hostname: "server1",
		hostName: "server1",
		selectedProtocols: ["wmi"],
		protocols: { wmi: PROTOCOL_DEFAULTS.wmi },
		...overrides,
	});

beforeEach(() => {
	vi.clearAllMocks();
});

describe("runHostTypeDetection", () => {
	it("posts the selected protocols with the hostname", async () => {
		uiConfigApi.detectHostType.mockResolvedValue({ hostTypes: ["windows"], hostType: "windows" });
		const result = await detect();
		expect(result).toEqual({ severity: "success", message: "Detected: Windows" });
		expect(uiConfigApi.detectHostType).toHaveBeenCalledWith(
			{
				hostname: "server1",
				protocolConfig: { wmi: expect.objectContaining({ hostname: "server1" }) },
			},
			expect.anything(),
		);
	});

	it("probes each protocol at its own hostname, when it has one", async () => {
		uiConfigApi.detectHostType.mockResolvedValue({ hostTypes: ["oob"], hostType: "oob" });
		await detect({
			selectedProtocols: ["wmi", "ipmi"],
			protocols: {
				wmi: PROTOCOL_DEFAULTS.wmi,
				ipmi: { ...PROTOCOL_DEFAULTS.ipmi, hostname: "server1-ilo" },
			},
		});
		expect(uiConfigApi.detectHostType.mock.calls[0][0].protocolConfig).toEqual({
			wmi: expect.objectContaining({ hostname: "server1" }),
			ipmi: expect.objectContaining({ hostname: "server1-ilo" }),
		});
	});

	it("tells a management card beside the system", async () => {
		uiConfigApi.detectHostType.mockResolvedValue({
			hostTypes: ["linux", "oob"],
			hostType: "linux",
		});
		expect((await detect()).message).toBe("Detected: Linux, with a management card");
	});

	it("lists the candidates when the protocols leave several types", async () => {
		uiConfigApi.detectHostType.mockResolvedValue({
			hostTypes: ["linux", "network", "storage"],
			hostType: null,
		});
		const result = await detect();
		expect(result.severity).toBe("info");
		expect(result.message).toMatch(/^Could be: Linux, Network, Storage\./);
	});

	it("tells why the agent refuses a protocol", async () => {
		uiConfigApi.detectHostType.mockResolvedValue({
			hostTypes: [],
			errorMessage: "No username configured for protocol SSH.",
		});
		expect(await detect()).toEqual({
			severity: "warning",
			message: "No username configured for protocol SSH.",
		});
	});

	it("warns when the protocols cannot tell", async () => {
		uiConfigApi.detectHostType.mockResolvedValue({ hostTypes: [], hostType: null });
		expect((await detect()).severity).toBe("warning");
	});

	it("does not detect with an incomplete protocol", async () => {
		const result = await detect({
			selectedProtocols: ["wmi", "ssh"],
			protocols: {
				wmi: PROTOCOL_DEFAULTS.wmi,
				ssh: { ...PROTOCOL_DEFAULTS.ssh, port: "not a port" },
			},
		});
		expect(result.severity).toBe("warning");
		expect(result.message).toMatch(/^SSH: /);
		expect(uiConfigApi.detectHostType).not.toHaveBeenCalled();
	});

	it("does not detect without a protocol", async () => {
		expect((await detect({ selectedProtocols: [] })).severity).toBe("warning");
		expect(uiConfigApi.detectHostType).not.toHaveBeenCalled();
	});
});
