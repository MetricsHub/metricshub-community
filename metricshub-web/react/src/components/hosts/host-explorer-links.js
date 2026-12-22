import { paths } from "../../paths";
import { getHostNames, isMultiHostConfig, buildMultiHostDerivedIds } from "./host-config-utils";

/**
 * Explorer entries for a guided-config resource (one per monitored host when multi-host).
 *
 * @typedef {{ label: string; path: string; resourceId: string }} ExplorerResourceLink
 */

/**
 * @param {object} options
 * @param {string | null | undefined} options.resourceGroup `null` for standalone resources
 * @param {string} options.hostId configuration resource id
 * @param {Record<string, unknown>} [options.hostConfig]
 * @returns {ExplorerResourceLink[]}
 */
export const getExplorerResourceLinks = ({ resourceGroup, hostId, hostConfig }) => {
	if (!hostId) {
		return [];
	}

	if (hostConfig && isMultiHostConfig(hostConfig)) {
		const hostNames = getHostNames(hostConfig?.attributes?.["host.name"]);
		return buildMultiHostDerivedIds(hostId, hostNames).map((resourceId, index) => ({
			label: hostNames[index] || resourceId,
			resourceId,
			path: paths.explorerResource(resourceGroup ?? null, resourceId),
		}));
	}

	return [
		{
			label: hostId,
			resourceId: hostId,
			path: paths.explorerResource(resourceGroup ?? null, hostId),
		},
	];
};
