import * as React from "react";
import { useAppDispatch } from "./store";
import { fetchExplorerHierarchy } from "../store/thunks/explorer-thunks";

const REFRESH_INTERVAL_MS = 10_000;

/**
 * Loads the Explorer hierarchy, then keeps it current: the resources added, removed or changed in the
 * configuration, and their detected host type.
 */
export const useExplorerHierarchyRefresh = () => {
	const dispatch = useAppDispatch();

	React.useEffect(() => {
		const refresh = () => dispatch(fetchExplorerHierarchy());
		refresh();
		const interval = setInterval(refresh, REFRESH_INTERVAL_MS);
		return () => clearInterval(interval);
	}, [dispatch]);
};
