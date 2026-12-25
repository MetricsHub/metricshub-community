import * as React from "react";
import { Box, Button, Stack, Typography } from "@mui/material";

/**
 * Button of the header of a form. Only its icon shows when the header is narrow.
 *
 * @param {object} props
 * @param {string} props.label
 * @param {React.ReactNode} props.icon
 * @param {object} [props.sx]
 */
export const FormHeaderButton = ({ label, icon, sx, ...props }) => (
	<Button
		size="small"
		startIcon={icon}
		aria-label={label}
		title={label}
		{...props}
		sx={{
			...sx,
			flexShrink: 0,
			whiteSpace: "nowrap",
			"@container (max-width:700px)": {
				minWidth: 0,
				px: 1,
				"& .MuiButton-startIcon": { m: 0 },
				"& .form-header-button-label": { display: "none" },
			},
		}}
	>
		<span className="form-header-button-label">{label}</span>
	</Button>
);

/**
 * Title and buttons at the top of a form page. The buttons always stay to the right of the title.
 *
 * @param {object} props
 * @param {React.ReactNode} props.icon
 * @param {string} props.title
 * @param {string} props.subtitle
 * @param {React.ReactNode} [props.link] secondary link, before the buttons; hidden when the header is not wide
 * @param {React.ReactNode} props.children the buttons
 */
const FormPageHeader = ({ icon, title, subtitle, link, children }) => (
	<Box sx={{ containerType: "inline-size" }}>
		<Stack
			direction="row"
			spacing={2}
			sx={{ alignItems: "flex-start", justifyContent: "space-between" }}
		>
			<Box sx={{ minWidth: 0, flex: 1 }}>
				<Stack direction="row" spacing={0.5} sx={{ alignItems: "center" }}>
					{icon}
					<Typography
						variant="h4"
						sx={{
							fontWeight: 700,
							lineHeight: 1.2,
							minWidth: 0,
							flex: 1,
							overflowWrap: "anywhere",
						}}
					>
						{title}
					</Typography>
				</Stack>
				{/* One line whatever the step: a header that grows would shrink the scrolled form, move
				    the active step, and change this line again, in a loop */}
				<Typography
					variant="body2"
					noWrap
					title={subtitle}
					sx={{ color: "text.secondary", mt: 0.5 }}
				>
					{subtitle}
				</Typography>
			</Box>
			<Stack direction="row" spacing={1} sx={{ alignItems: "center", flexShrink: 0, pt: 0.25 }}>
				{link ? (
					<Box sx={{ display: "none", "@container (min-width:760px)": { display: "block" } }}>
						{link}
					</Box>
				) : null}
				{children}
			</Stack>
		</Stack>
	</Box>
);

export default FormPageHeader;
