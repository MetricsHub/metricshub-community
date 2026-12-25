import { inputLabelClasses } from "@mui/material";
import { alpha, darken } from "@mui/material/styles";

/**
 * Button colors: the text, the border and the hover fill of a button all derive from its `color`,
 * in the shade that is readable on the background of the current mode. `inherit` is the neutral one,
 * and `primary` is the blue of the current mode, as everywhere else.
 *
 * @param {object} param0 - Object containing the theme and the ownerState of the button.
 * @returns {object} - The values of the CSS variables that the MUI Button variants are drawn with.
 */
const buildButtonColors = ({ theme, ownerState }) => {
	const { palette } = theme;
	const color = palette[ownerState.color];
	const readableShade = palette.mode === "dark" ? "light" : "dark";
	const foreground = color
		? color[ownerState.color === "primary" ? "main" : readableShade]
		: palette.text.primary;

	return {
		...(color && {
			"--variant-textColor": foreground,
			"--variant-outlinedColor": foreground,
		}),
		"--variant-outlinedBorder": alpha(foreground, 0.5),
		"@media (hover: hover)": {
			"&:hover": {
				...(color && { "--variant-containedBg": darken(color.main, 0.15) }),
				"--variant-textBg": alpha(foreground, 0.08),
				"--variant-outlinedBg": alpha(foreground, 0.08),
				"--variant-outlinedBorder": foreground,
			},
		},
	};
};

/**
 * Build component style overrides and default props.
 *
 * @returns component style overrides and default props.
 */
export const buildComponents = () => {
	return {
		MuiLink: {
			styleOverrides: {
				root: {
					transition: "color 0.4s ease, background-color 0.4s ease",
				},
			},
		},
		MuiBreadcrumbs: {
			styleOverrides: {
				root: {
					transition: "color 0.4s ease",
				},
				separator: {
					transition: "color 0.4s ease",
				},
			},
		},
		MuiDivider: {
			styleOverrides: {
				root: {
					transition: "border-color 0.4s ease, background-color 0.4s ease",
				},
			},
		},
		MuiAccordion: {
			styleOverrides: {
				root: {
					transition: "background-color 0.4s ease, border-color 0.4s ease",
					"&:before": {
						transition: "background-color 0.4s ease",
					},
				},
			},
		},
		MuiAccordionSummary: {
			styleOverrides: {
				root: {
					transition: "background-color 0.4s ease, color 0.4s ease",
				},
				expandIconWrapper: {
					transition: "color 0.4s ease",
				},
			},
		},
		MuiTextField: {
			defaultProps: {
				variant: "filled",
			},
		},
		MuiButton: {
			styleOverrides: {
				root: (props) => ({
					borderRadius: "1.625em",
					textTransform: "none",
					fontWeight: 500,
					padding: ".5em .85em",
					transition:
						"background-color 0.4s ease, box-shadow 0.4s ease, border-color 0.4s ease, color 0.4s ease",
					...buildButtonColors(props),
				}),
				outlined: {
					borderColor: "var(--variant-outlinedBorder)",
				},
				sizeSmall: {
					fontSize: "0.8125rem",
					padding: "0.5em 1.2em",
				},
				sizeMedium: {
					fontSize: "0.875rem",
					padding: "0.6em 1.35em",
				},
				sizeLarge: {
					fontSize: "0.9375rem",
					padding: "0.75em 1.7em",
				},
			},
		},
		MuiIconButton: {
			defaultProps: {
				size: "medium",
			},
			styleOverrides: {
				root: {
					borderRadius: "0.5em",
					padding: "0.25em",
					transition: "background-color 0.4s ease, color 0.4s ease, transform 0.2s ease-in-out",
					"&:hover": {
						backgroundColor: "rgba(0,0,0,0.05)",
					},
					"&:active": {
						transform: "scale(0.92)",
					},
				},
			},
		},
		MuiInputBase: {
			styleOverrides: {
				root: {
					transition: "background-color 0.4s ease, color 0.4s ease, border-color 0.4s ease",
				},
				input: {
					transition: "color 0.4s ease",
					"&::placeholder": {
						opacity: 1,
					},
				},
			},
		},
		MuiInput: {
			styleOverrides: {
				input: {
					fontSize: "0.875rem",
					fontWeight: 500,
					lineHeight: "1.7em",
					transition: "color 0.4s ease",
				},
			},
		},
		MuiFilledInput: {
			styleOverrides: {
				root: {
					backgroundColor: "transparent",
					borderRadius: 8,
					borderStyle: "solid",
					borderWidth: 1,
					overflow: "hidden",
					transition: "background-color 0.4s ease, color 0.4s ease, border-color 0.4s ease",
					"&:before": {
						display: "none",
					},
					"&:after": {
						display: "none",
					},
				},
				input: {
					fontSize: "0.875rem",
					fontWeight: 500,
					lineHeight: "1.7em",
				},
			},
		},
		MuiOutlinedInput: {
			styleOverrides: {
				root: {
					transition: "background-color 0.4s ease, color 0.4s ease",
				},
				notchedOutline: {
					transition: "border-color 0.4s ease",
				},
			},
		},
		MuiInputLabel: {
			styleOverrides: {
				root: {
					transition: "color 0.4s ease",
				},
			},
		},
		MuiFormLabel: {
			styleOverrides: {
				root: {
					fontSize: "0.875rem",
					fontWeight: 500,
					[`&.${inputLabelClasses.filled}`]: {
						transform: "translate(12px, 18px) scale(1)",
					},
					[`&.${inputLabelClasses.shrink}`]: {
						[`&.${inputLabelClasses.standard}`]: {
							transform: "translate(0, -1.5px) scale(0.85)",
						},
						[`&.${inputLabelClasses.filled}`]: {
							transform: "translate(12px, 6px) scale(0.85)",
						},
						[`&.${inputLabelClasses.outlined}`]: {
							transform: "translate(14px, -9px) scale(0.85)",
						},
					},
				},
			},
		},
		MuiListItem: {
			styleOverrides: {
				root: {
					transition: "background-color 0.4s ease, color 0.4s ease",
				},
			},
		},
		MuiListItemText: {
			styleOverrides: {
				root: {
					transition: "color 0.4s ease",
				},
			},
		},
		MuiListItemIcon: {
			styleOverrides: {
				root: {
					transition: "color 0.4s ease",
				},
			},
		},
		MuiPaper: {
			styleOverrides: {
				root: {
					backgroundImage: "none",
					transition:
						"background-color 0.4s ease, color 0.4s ease, box-shadow 0.4s ease, border-color 0.4s ease",
				},
			},
		},
		MuiTableCell: {
			styleOverrides: {
				root: {
					transition: "background-color 0.4s ease, color 0.4s ease, border-bottom-color 0.4s ease",
				},
			},
		},
		MuiTableHead: {
			styleOverrides: {
				root: {
					transition: "background-color 0.4s ease",
				},
			},
		},
		MuiTableRow: {
			styleOverrides: {
				root: {
					transition: "background-color 0.4s ease",
				},
			},
		},
		MuiSvgIcon: {
			styleOverrides: {
				root: {
					transition: "color 0.4s ease, fill 0.4s ease",
				},
			},
		},
		MuiTreeItem: {
			styleOverrides: {
				content: {
					transition: "background-color 0.4s ease, color 0.4s ease",
				},
				iconContainer: {
					transition: "color 0.4s ease",
				},
			},
		},
		MuiDataGrid: {
			styleOverrides: {
				columnHeaders: ({ theme }) => ({
					backgroundColor:
						theme.palette.mode === "dark" ? theme.palette.neutral[800] : theme.palette.neutral[100],
				}),
			},
		},
	};
};
