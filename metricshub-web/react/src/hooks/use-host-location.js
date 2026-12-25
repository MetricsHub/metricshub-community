import * as React from "react";
import { uiConfigApi } from "../api/ui-config";
import { getHostNames, hasEnvironmentExpression } from "../utils/host-names";

/** Wait for the user to stop typing: each lookup may query the DNS. */
const LOOKUP_DELAY_MS = 400;

/**
 * Whether the hosts of a resource are the agent's own host. The agent decides, with the engine's rule.
 *
 * @param {string | string[]} hostName host.name of the resource
 * @returns {"local" | "remote" | ""} "" when not known (no hostname, lookup failed) or when only some are local
 */
export const useHostLocation = (hostName) => {
	const hostNamesKey = getHostNames(hostName).join("\n");
	const [location, setLocation] = React.useState("");

	React.useEffect(() => {
		if (!hostNamesKey || hasEnvironmentExpression(hostNamesKey)) {
			setLocation("");
			return undefined;
		}
		const controller = new AbortController();
		const timer = setTimeout(async () => {
			try {
				const result = await uiConfigApi.checkLocalhost(hostNamesKey.split("\n"), {
					signal: controller.signal,
				});
				if (controller.signal.aborted) return;
				const locals = Object.values(result);
				if (locals.every(Boolean)) {
					setLocation("local");
				} else {
					setLocation(locals.some(Boolean) ? "" : "remote");
				}
			} catch {
				if (!controller.signal.aborted) setLocation("");
			}
		}, LOOKUP_DELAY_MS);
		return () => {
			clearTimeout(timer);
			controller.abort();
		};
	}, [hostNamesKey]);

	return location;
};
