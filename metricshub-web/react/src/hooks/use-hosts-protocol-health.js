import * as React from "react";
import { fetchHostsProtocolHealth } from "../utils/host-protocol-health";

/**
 * Loads the protocol statuses of a set of hosts (connectivity and authentication series of metricshub.host.up).
 *
 * @param {Array<{ hostId: string; resourceGroup?: string | null }>} hosts
 * @param {boolean} [enabled]
 * @returns {{ healthByHostId: Record<string, Record<string, import("../utils/host-protocol-health").ProtocolStatus>>; loading: boolean }}
 */
export function useHostsProtocolHealth(hosts, enabled = true) {
	const [healthByHostId, setHealthByHostId] = React.useState({});
	const [loading, setLoading] = React.useState(false);

	const hostsKey = React.useMemo(
		() =>
			hosts
				.map((h) => `${h.resourceGroup || ""}:${h.hostId}`)
				.sort()
				.join("|"),
		[hosts],
	);

	const hostsRef = React.useRef(hosts);
	hostsRef.current = hosts;

	React.useEffect(() => {
		const hostsList = hostsRef.current;
		if (!enabled || hostsList.length === 0) {
			setHealthByHostId({});
			setLoading(false);
			return undefined;
		}

		const controller = new AbortController();
		setLoading(true);

		fetchHostsProtocolHealth(hostsList, { signal: controller.signal })
			.then((map) => {
				if (!controller.signal.aborted) {
					setHealthByHostId(map);
				}
			})
			.catch(() => {
				if (!controller.signal.aborted) {
					setHealthByHostId({});
				}
			})
			.finally(() => {
				if (!controller.signal.aborted) {
					setLoading(false);
				}
			});

		return () => controller.abort();
	}, [enabled, hostsKey]);

	return { healthByHostId, loading };
}
