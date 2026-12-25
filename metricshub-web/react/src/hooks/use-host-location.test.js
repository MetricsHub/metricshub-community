import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { act, renderHook } from "@testing-library/react";
import { uiConfigApi } from "../api/ui-config";
import { useHostLocation } from "./use-host-location";

vi.mock("../api/ui-config", () => ({ uiConfigApi: { checkLocalhost: vi.fn() } }));

const lookup = async (hostName) => {
	const hook = renderHook(({ value }) => useHostLocation(value), {
		initialProps: { value: hostName },
	});
	await act(() => vi.advanceTimersByTimeAsync(1000));
	return hook;
};

describe("useHostLocation", () => {
	beforeEach(() => {
		vi.useFakeTimers();
		uiConfigApi.checkLocalhost.mockReset();
	});
	afterEach(() => vi.useRealTimers());

	it.each([
		["localhost", { localhost: true }, "local"],
		["server1", { server1: false }, "remote"],
		[["server1", "server2"], { server1: false, server2: false }, "remote"],
		[["localhost", "server1"], { localhost: true, server1: false }, ""],
	])("gives the location of %j", async (hostName, answer, expected) => {
		uiConfigApi.checkLocalhost.mockResolvedValue(answer);
		const { result } = await lookup(hostName);
		expect(result.current).toBe(expected);
	});

	it.each(["", "${env::HOSTNAME}"])("does not look %j up", async (hostName) => {
		const { result } = await lookup(hostName);
		expect(result.current).toBe("");
		expect(uiConfigApi.checkLocalhost).not.toHaveBeenCalled();
	});

	it("is unknown when the lookup fails", async () => {
		uiConfigApi.checkLocalhost.mockResolvedValueOnce({ server1: false });
		const { result, rerender } = await lookup("server1");
		expect(result.current).toBe("remote");

		uiConfigApi.checkLocalhost.mockRejectedValue(new Error("Offline"));
		rerender({ value: "server2" });
		await act(() => vi.advanceTimersByTimeAsync(1000));
		expect(result.current).toBe("");
	});

	it("looks up only the last hostname typed", async () => {
		uiConfigApi.checkLocalhost.mockResolvedValue({ server: false });
		const { rerender } = renderHook(({ value }) => useHostLocation(value), {
			initialProps: { value: "ser" },
		});
		rerender({ value: "serve" });
		rerender({ value: "server" });
		await act(() => vi.advanceTimersByTimeAsync(1000));
		expect(uiConfigApi.checkLocalhost).toHaveBeenCalledTimes(1);
		expect(uiConfigApi.checkLocalhost.mock.calls[0][0]).toEqual(["server"]);
	});
});
