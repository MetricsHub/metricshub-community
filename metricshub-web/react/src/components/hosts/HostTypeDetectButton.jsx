import * as React from "react";
import { Button, CircularProgress, Stack } from "@mui/material";
import TravelExploreIcon from "@mui/icons-material/TravelExplore";
import { getHostNames } from "./host-config-utils";
import { runHostTypeDetection } from "./protocol-test";

/**
 * "Detect now" button of the host type field: runs the host type detection with the protocols of the form, so the
 * user sees how MetricsHub will consider the host.
 *
 * @param {object} props
 * @param {string | string[]} [props.hostName] host.name form value
 * @param {string[]} [props.selectedProtocols] protocol ids selected in the form
 * @param {Record<string, Record<string, unknown>>} [props.protocols] protocol form values by protocol id
 * @param {(result: { severity: string; message: string } | null) => void} props.onResult gets what the detection says,
 * null when a new one starts or is cancelled
 */
const HostTypeDetectButton = ({ hostName, selectedProtocols, protocols, onResult }) => {
	const [detecting, setDetecting] = React.useState(false);
	const abortControllerRef = React.useRef(/** @type {AbortController | null} */ (null));

	React.useEffect(
		() => () => {
			abortControllerRef.current?.abort();
		},
		[],
	);

	const cancel = React.useCallback(() => {
		abortControllerRef.current?.abort();
		abortControllerRef.current = null;
		setDetecting(false);
		onResult(null);
	}, [onResult]);

	const detect = React.useCallback(async () => {
		abortControllerRef.current?.abort();
		const controller = new AbortController();
		abortControllerRef.current = controller;
		setDetecting(true);
		onResult(null);

		// Each host.name is a host of its own: the first one tells the type of the others
		const hostNames = getHostNames(hostName);
		const detection = await runHostTypeDetection({
			hostname: hostNames[0] || "",
			hostName,
			selectedProtocols,
			protocols,
			signal: controller.signal,
		});
		if (abortControllerRef.current === controller) {
			abortControllerRef.current = null;
		}
		if (controller.signal.aborted) {
			return;
		}
		setDetecting(false);
		if (detection) {
			onResult(
				hostNames.length > 1
					? { ...detection, message: `${hostNames[0]}: ${detection.message}` }
					: detection,
			);
		}
	}, [hostName, selectedProtocols, protocols, onResult]);

	return (
		<Stack direction="row" spacing={1} sx={{ alignItems: "center", flexShrink: 0 }}>
			<Button
				variant="outlined"
				size="small"
				startIcon={
					detecting ? <CircularProgress size={16} color="inherit" /> : <TravelExploreIcon />
				}
				onClick={() => void detect()}
				disabled={detecting || !selectedProtocols?.length}
				sx={{ flexShrink: 0 }}
			>
				{detecting ? "Detecting…" : "Detect now"}
			</Button>
			{detecting ? (
				<Button size="small" variant="text" onClick={cancel} sx={{ flexShrink: 0 }}>
					Cancel
				</Button>
			) : null}
		</Stack>
	);
};

export default HostTypeDetectButton;
