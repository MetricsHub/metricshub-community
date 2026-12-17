// src/utils/formatters.js
import dayjs from "dayjs";
import relativeTime from "dayjs/plugin/relativeTime";
import "dayjs/locale/en";
dayjs.extend(relativeTime);

export const formatBytes = (n) => {
	if (n === 0) return "0 B";
	const k = 1024;
	const sizes = ["B", "KB", "MB", "GB", "TB", "PB", "EB", "ZB", "YB"];
	const i = Math.floor(Math.log(n) / Math.log(k));
	return parseFloat((n / Math.pow(k, i)).toFixed(2)) + " " + sizes[i];
};

export const formatSI = (n, unit) => {
	if (n === 0) return `0 ${unit}`;
	const k = 1000;
	const sizes = ["", "K", "M", "G", "T", "P", "E", "Z", "Y"];
	const i = Math.floor(Math.log(Math.abs(n)) / Math.log(k));

	// Handle very small numbers or numbers < 1000
	if (i < 0) return n.toFixed(2) + (unit ? ` ${unit}` : "");
	if (i === 0) return n.toFixed(2) + (unit ? ` ${unit}` : "");

	const value = parseFloat((n / Math.pow(k, i)).toFixed(2));
	const prefix = sizes[i];

	// If unit is provided, attach prefix to unit (e.g. kJ).
	// If no unit, just return value + prefix (e.g. 10K)
	return unit ? `${value} ${prefix}${unit}` : `${value} ${prefix}`;
};

/**
 * Removes curly braces from unit strings.
 * @param {string} unit - The unit string, potentially with curly braces.
 * @returns {string} The cleaned unit string without curly braces.
 */
export const cleanUnit = (unit) => (unit ? unit.replace(/[{}]/g, "") : "");

// File times (system.file.mtime...) are epoch seconds with unit "s": a date, not a duration.
const TIMESTAMP_METRIC = /\.[acm]time($|\{)/;

export const formatMetricValue = (value, unit, name) => {
	if (value == null) return "";
	if (typeof value !== "number") return String(value);

	if (name && TIMESTAMP_METRIC.test(name)) {
		return dayjs.unix(value).format("YYYY-MM-DD HH:mm:ss");
	}

	const cleanUnitValue = cleanUnit(unit);
	const u = cleanUnitValue.toLowerCase();

	// Handle bytes
	if (u === "by" || u === "b" || u === "byte" || u === "bytes") {
		return formatBytes(value);
	}

	// Handle seconds as human-readable time
	if (u === "s" || u === "sec" || u === "second" || u === "seconds") {
		if (value < 1) return `${value} s`;
		const totalSeconds = Math.floor(value);
		const days = Math.floor(totalSeconds / 86400);
		const hours = Math.floor((totalSeconds % 86400) / 3600);
		const minutes = Math.floor((totalSeconds % 3600) / 60);
		const seconds = totalSeconds % 60;
		let parts = [];
		if (days > 0) parts.push(`${days}d`);
		if (hours > 0) parts.push(`${hours}h`);
		if (minutes > 0) parts.push(`${minutes}m`);
		if (seconds > 0 || parts.length === 0) parts.push(`${seconds}s`);
		return parts.join(" ");
	}

	// Handle unit "1" as percentage
	if (cleanUnitValue === "1") {
		return formatSI(value * 100, "%");
	}

	// Use generic SI formatter for everything else
	return formatSI(value, cleanUnitValue);
};

export const formatRelativeTime = (isoString) => {
	const d = dayjs(isoString);
	if (!d.isValid()) return isoString;
	const diff = dayjs().diff(d);
	if (diff >= 0 && diff < 5000) return "now";
	return d.fromNow();
};

/**
 * Format reasoning duration to a human-readable string.
 * @param {number} ms - Duration in milliseconds
 * @returns {string} Formatted duration (e.g. "2.3s", "1m 15s")
 */
export const formatReasoningDuration = (ms) => {
	if (ms < 1000) return `${ms}ms`;
	const totalSeconds = Math.round(ms / 100) / 10; // one decimal
	if (totalSeconds < 60) return `${totalSeconds}s`;
	// Round to integer seconds first to avoid invalid combinations like "1m 60s"
	const totalSecondsInt = Math.round(totalSeconds);
	const minutes = Math.floor(totalSecondsInt / 60);
	const seconds = totalSecondsInt % 60;
	return seconds > 0 ? `${minutes}m ${seconds}s` : `${minutes}m`;
};
