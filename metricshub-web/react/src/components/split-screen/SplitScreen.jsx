import * as React from "react";
import { useRef, useState, useEffect, useCallback } from "react";
import { Box, useMediaQuery } from "@mui/material";
import { alpha } from "@mui/material/styles";

const LS_KEY = "metricshub.split-screen.leftPct"; // persist user preference
const MIN_PCT = 15; // min width for each pane (%)
const LEFT_MIN_PX = 330; // room for the toolbar and the names of the tree
const MAX_PCT = 85;
const SASH_WIDTH = 6;

const Scrollbar = (t) => {
	const base = alpha(t.palette.text.primary, 0.35);
	const hover = alpha(t.palette.text.primary, 0.55);
	const active = alpha(t.palette.text.primary, 0.75);

	return {
		overflow: "auto",
		height: "100%",
		minWidth: 0,

		// Firefox
		scrollbarWidth: "thin",
		scrollbarColor: `${base} transparent`,

		// WebKit
		"&::-webkit-scrollbar": {
			width: 10,
			height: 10,
		},
		"&::-webkit-scrollbar-thumb": {
			backgroundColor: base,
			borderRadius: 8,
			border: "2px solid transparent", // creates the slim "pill" look
			backgroundClip: "content-box",
		},
		"&::-webkit-scrollbar-thumb:hover": {
			backgroundColor: hover,
		},
		"&::-webkit-scrollbar-thumb:active": {
			backgroundColor: active,
		},
		"&::-webkit-scrollbar-track": {
			background: "transparent",
		},
		"&::-webkit-scrollbar-corner": {
			background: "transparent",
		},

		// Slightly stronger on container hover (Firefox)
		"&:hover": {
			scrollbarColor: `${hover} transparent`,
		},

		// Optional niceties
		scrollbarGutter: "stable", // avoid layout shift where supported
		overscrollBehavior: "contain",
	};
};

/**
 * Themed thin scrollbar used by the Explorer split panes (includes overflow:auto,
 * height:100%). Exported so other scroll containers (e.g. the Configuration
 * editor pane) match it exactly in both light and dark themes.
 *
 * @param {import("@mui/material").Theme} t
 */
export const scrollbarSx = Scrollbar;

/**
 * Just the thin-scrollbar visuals (thumb color, width, hover states) without the
 * overflow/height/minWidth rules — for scroll containers that already manage their
 * own layout (CSS grid areas, editor panes) but should still match the Explorer
 * scrollbar look in both themes.
 *
 * @param {import("@mui/material").Theme} t
 */
export const scrollbarThumbSx = (t) => {
	// eslint-disable-next-line no-unused-vars
	const { overflow, height, minWidth, ...visuals } = Scrollbar(t);
	return visuals;
};

/**
 * Left pane of the split screen
 *
 * @param {*} param0  children - content to render
 * @returns JSX.Element
 */
export const Left = ({ children, sx = [], ...rest }) => (
	<Box {...rest} sx={[Scrollbar, ...(Array.isArray(sx) ? sx : [sx])]}>
		{children}
	</Box>
);

/**
 * Right pane of the split screen
 *
 * @param {*} param0 children - content to render
 * @returns JSX.Element
 */
export const Right = ({ children, disableScroll = false, sx = [], ...rest }) => (
	<Box
		{...rest}
		sx={[
			{ containerType: "inline-size" },
			disableScroll
				? {
						overflow: "hidden",
						height: "100%",
						minHeight: 0,
						minWidth: 0,
						display: "flex",
						flexDirection: "column",
					}
				: Scrollbar,
			...(Array.isArray(sx) ? sx : [sx]),
		]}
	>
		{children}
	</Box>
);

export const SplitScreen = ({
	children,
	initialLeftPct = 40,
	smallScreenHeader,
	sx = [],
	...rest
}) => {
	const isSmall = useMediaQuery("(max-width:900px)");

	const leftChild = React.Children.toArray(children).find(
		(c) => React.isValidElement(c) && c.type === Left,
	);
	const rightChild = React.Children.toArray(children).find(
		(c) => React.isValidElement(c) && c.type === Right,
	);

	const [leftPct, setLeftPct] = useState(() => {
		const saved = Number(localStorage.getItem(LS_KEY));
		if (Number.isFinite(saved) && saved >= MIN_PCT && saved <= MAX_PCT) return saved;
		return Math.max(MIN_PCT, Math.min(MAX_PCT, initialLeftPct));
	});

	useEffect(() => {
		if (!isSmall) localStorage.setItem(LS_KEY, String(leftPct));
	}, [leftPct, isSmall]);

	const wrapRef = useRef(null);
	const clampPct = useCallback((pct) => {
		const width = wrapRef.current?.getBoundingClientRect().width;
		const leftMinPct = width ? (LEFT_MIN_PX / width) * 100 : 0;
		return Math.min(MAX_PCT, Math.max(MIN_PCT, leftMinPct, pct));
	}, []);
	const draggingRef = useRef(false);
	const previousCursorRef = useRef("");

	const onPointerDown = useCallback(
		(e) => {
			if (isSmall || draggingRef.current) return;
			previousCursorRef.current = document.body.style.cursor;
			draggingRef.current = true;
			e.currentTarget.setPointerCapture?.(e.pointerId);
			document.body.style.cursor = "col-resize";
		},
		[isSmall],
	);

	const onPointerMove = useCallback(
		(e) => {
			if (!draggingRef.current || !wrapRef.current) return;
			const rect = wrapRef.current.getBoundingClientRect();
			const x = e.clientX - rect.left;
			setLeftPct(clampPct((x / rect.width) * 100));
		},
		[clampPct],
	);

	const endDrag = useCallback(() => {
		if (!draggingRef.current) return;
		draggingRef.current = false;
		document.body.style.cursor = previousCursorRef.current;
	}, []);

	const onKeyDown = useCallback(
		(event) => {
			const delta = event.key === "ArrowLeft" ? -5 : event.key === "ArrowRight" ? 5 : 0;
			if (!delta) return;
			event.preventDefault();
			// The pane may show wider than the stored percentage: move from what shows
			setLeftPct((current) => clampPct(clampPct(current) + delta));
		},
		[clampPct],
	);

	useEffect(() => {
		const move = (ev) => onPointerMove(ev);
		const up = () => endDrag();

		window.addEventListener("pointermove", move, { passive: true });
		window.addEventListener("pointerup", up, { passive: true });
		window.addEventListener("pointercancel", up, { passive: true });

		return () => {
			window.removeEventListener("pointermove", move);
			window.removeEventListener("pointerup", up);
			window.removeEventListener("pointercancel", up);
			endDrag();
		};
	}, [onPointerMove, endDrag]);

	if (isSmall) {
		return (
			<Box
				{...rest}
				sx={[
					{
						display: "flex",
						flexDirection: "column",
						gap: 1,
						minHeight: 0,
						height: "calc(100vh - 64px)",
						overflow: "hidden",
						pt: 1,
					},
					...(Array.isArray(sx) ? sx : [sx]),
				]}
			>
				{smallScreenHeader && <Box sx={{ flexShrink: 0, px: 1 }}>{smallScreenHeader}</Box>}
				<Box sx={{ flex: 1, minHeight: 0, overflow: "auto", px: 1 }}>{rightChild}</Box>
			</Box>
		);
	}

	return (
		<Box
			ref={wrapRef}
			{...rest}
			sx={[
				{
					position: "relative",
					display: "grid",
					// Use fr across to avoid overflow
					gridTemplateColumns: `minmax(${LEFT_MIN_PX}px, ${leftPct}fr) ${SASH_WIDTH}px minmax(0, ${100 - leftPct}fr)`,
					gridTemplateRows: "minmax(0, 1fr)",
					alignItems: "stretch",
					minHeight: 0,
					height: "calc(100vh - 76px)",
					border: 1,
					borderColor: "divider",
					overflow: "hidden",
					transition: "border-color 0.4s ease",
				},
				...(Array.isArray(sx) ? sx : [sx]),
			]}
		>
			{leftChild
				? React.cloneElement(leftChild, {
						sx: [
							{ gridColumn: 1, gridRow: 1 },
							...(Array.isArray(leftChild.props.sx)
								? leftChild.props.sx
								: leftChild.props.sx
									? [leftChild.props.sx]
									: []),
						],
					})
				: null}

			{/* Sash */}
			<Box
				onPointerDown={onPointerDown}
				onKeyDown={onKeyDown}
				tabIndex={0}
				role="separator"
				aria-orientation="vertical"
				aria-label="Resize panels"
				aria-valuemin={MIN_PCT}
				aria-valuemax={MAX_PCT}
				aria-valuenow={Math.round(leftPct)}
				sx={{
					gridColumn: 2,
					gridRow: 1,
					cursor: "ew-resize",
					position: "relative",
					"&::after": {
						content: '""',
						position: "absolute",
						top: 0,
						bottom: 0,
						left: "calc(50% - 1px)",
						width: "2px",
						bgcolor: "grey.500",
						opacity: 0.5,
						transition: "background-color 0.4s ease",
					},
				}}
			/>

			{rightChild
				? React.cloneElement(rightChild, {
						sx: [
							{ gridColumn: 3, gridRow: 1 },
							...(Array.isArray(rightChild.props.sx)
								? rightChild.props.sx
								: rightChild.props.sx
									? [rightChild.props.sx]
									: []),
						],
					})
				: null}
		</Box>
	);
};
