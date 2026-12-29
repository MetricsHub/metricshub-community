import * as React from "react";
import { useAppSelector } from "./store";
import { selectExplorerHierarchy } from "../store/slices/explorer-slice";
import { getResourceHostType } from "../components/hosts/protocol-definitions";

/**
 * Host types of the monitored resources, declared or detected, from the Explorer hierarchy.
 *
 * @returns {(groupName: string | null | undefined, resourceName: string) => string} gives the host type of a resource, "" when not known
 */
export const useResourceHostType = () => {
	const hierarchy = useAppSelector(selectExplorerHierarchy);

	const hostTypes = React.useMemo(() => {
		const map = new Map();
		const add = (groupName, resources) =>
			(resources || []).forEach((resource) =>
				map.set(`${groupName}\n${resource.name}`, getResourceHostType(resource)),
			);
		add("", hierarchy?.resources);
		(hierarchy?.resourceGroups || []).forEach((group) => add(group.name, group.resources));
		return map;
	}, [hierarchy]);

	return React.useCallback(
		(groupName, resourceName) => hostTypes.get(`${groupName || ""}\n${resourceName}`) || "",
		[hostTypes],
	);
};
