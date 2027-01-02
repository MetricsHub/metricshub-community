package org.metricshub.engine.awk;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
 * ჻჻჻჻჻჻
 * Copyright (C) 2023 - 2025 MetricsHub
 * ჻჻჻჻჻჻
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 * ╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱
 */

import io.jawk.ext.AbstractExtension;
import io.jawk.ext.JawkExtension;
import io.jawk.ext.annotations.JawkFunction;
import io.jawk.jrt.GawkBool;
import io.jawk.jrt.JRT;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import org.metricshub.engine.common.helpers.EscapeType;
import org.metricshub.engine.telemetry.HostProperties;

/**
 * This class implements the {@link JawkExtension} contract
 */
@Builder
@EqualsAndHashCode(callSuper = false)
@AllArgsConstructor
@NoArgsConstructor(force = true)
public class UtilityExtensionForJawk extends AbstractExtension {

	/**
	 * The extension of the scripts that run for no host: <code>hostTime()</code> is the time of the collector.
	 */
	public static final UtilityExtensionForJawk INSTANCE = new UtilityExtensionForJawk();

	/**
	 * The properties of the host whose AWK scripts this extension runs, which hold its clock offset, or
	 * <code>null</code> for none.
	 */
	private final HostProperties host;

	/**
	 * The current time of the host: <code>systime()</code> on the clock of the host, with its clock offset (none until
	 * measured). It is the time to compare with the dates that the host writes, in its logs for example.
	 *
	 * @return the time of the host, in seconds since the epoch
	 */
	@JawkFunction("hostTime")
	public Long hostTime() {
		final long now = System.currentTimeMillis();
		return TimeUnit.MILLISECONDS.toSeconds(host == null ? now : host.toHostTime(now));
	}

	/**
	 * The longest pause of one <code>sleep()</code> call, in seconds.
	 */
	static final int MAX_SLEEP_SECONDS = 60;

	@Override
	public String getExtensionName() {
		return "MetricsHub";
	}

	/**
	 * Converts a byte count (base-2) given as a string to a human-readable form using
	 * IEC units (B, KiB, MiB, GiB, TiB, PiB, EiB).
	 * <p>
	 * If {@code o} cannot be parsed as a number: returns zero.
	 *
	 * @param o byte count as a String or Number
	 * @return human-readable string (e.g., {@code "1.00 KiB"}), {@code "0 B"} for non-numeric, empty string {@code ""}
	 *         for null or blank
	 */
	@JawkFunction("bytes2HumanFormatBase2")
	public String bytes2HumanFormatBase2(Object o) {
		if (o == null || String.valueOf(o).isBlank()) {
			return "";
		}
		Double value = JRT.toDouble(o);
		String[] units = { "B", "KiB", "MiB", "GiB", "TiB", "PiB", "EiB" };
		return humanFormat(value, 1024.0, units);
	}

	/**
	 * Converts a byte count (base-10) given as a string to a human-readable form using
	 * SI units (B, KB, MB, GB, TB, PB, EB).
	 *
	 * @param o byte count as a String or Number
	 * @return human-readable string (e.g., {@code "1.00 MB"}), {@code "0 B"} for non-numeric, empty string {@code ""}
	 *         for null or blank
	 */
	@JawkFunction("bytes2HumanFormatBase10")
	public String bytes2HumanFormatBase10(Object o) {
		if (o == null || String.valueOf(o).isBlank()) {
			return "";
		}
		Double value = JRT.toDouble(o);
		String[] units = { "B", "KB", "MB", "GB", "TB", "PB", "EB" };
		return humanFormat(value, 1000.0, units);
	}

	/**
	 * Converts a quantity in mebibytes (MiB) given as a string to a human-readable form
	 * using IEC units (MiB, GiB, TiB, PiB, EiB).
	 *
	 * @param o size in MiB as a String or Number
	 * @return human-readable string (e.g., {@code "2.00 GiB"}), {@code "0 B"} for non-numeric, empty string {@code ""}
	 *         for null or blank
	 */
	@JawkFunction("mebiBytes2HumanFormat")
	public String mebiBytes2HumanFormat(Object o) {
		if (o == null || String.valueOf(o).isBlank()) {
			return "";
		}
		Double value = JRT.toDouble(o);
		String[] units = { "MiB", "GiB", "TiB", "PiB", "EiB" };
		return humanFormat(value, 1024.0, units);
	}

	/**
	 * Converts a frequency in megahertz (MHz) given as a string to a human-readable form
	 * using SI units (MHz, GHz, THz, PHz, EHz).
	 *
	 * @param o frequency in MHz as a String or Number
	 * @return human-readable string (e.g., {@code "3.20 GHz"}), {@code "0 B"} for non-numeric, empty string {@code ""}
	 *         for null or blank
	 */
	@JawkFunction("megaHertz2HumanFormat")
	public String megaHertz2HumanFormat(Object o) {
		if (o == null || String.valueOf(o).isBlank()) {
			return "";
		}
		Double value = JRT.toDouble(o);
		String[] units = { "MHz", "GHz", "THz", "PHz", "EHz" };
		return humanFormat(value, 1000.0, units);
	}

	/**
	 * Formats {@code value} with the best-fitting unit from {@code units}, dividing by {@code base}
	 * while {@code value >= base}. Uses two decimals.
	 *
	 * @param value numeric value to scale
	 * @param base 1000 (SI) or 1024 (IEC)
	 * @param units ordered units from smallest to largest
	 * @return formatted value with unit (e.g., "1.23 GiB")
	 */
	private String humanFormat(double value, double base, String[] units) {
		int i = 0;
		while (value >= base && i < units.length - 1) {
			value /= base;
			i++;
		}
		return String.format(getSettings().getLocale(), "%.2f %s", value, units[i]);
	}

	/**
	 * Joins strings with a separator.
	 * <p>
	 * Parameters are declared as {@link Object} because Jawk hands scalars over as its own runtime types, not
	 * necessarily as {@link String}: a field such as <code>$1</code> arrives as a numeric string instance.
	 *
	 * @param sep separator to place between parts
	 * @param parts elements to be joined
	 * @return All parts joined with separator
	 */
	@JawkFunction("join")
	public String join(Object sep, Object... parts) {
		if (parts == null || parts.length == 0) {
			return "";
		}
		final String actualSep = sep == null ? "" : textOf(sep);
		final StringBuilder result = new StringBuilder(parts[0] == null ? "" : textOf(parts[0]));
		for (int i = 1; i < parts.length; i++) {
			result.append(actualSep).append(parts[i] == null ? "" : textOf(parts[i]));
		}
		return result.toString();
	}

	/**
	 * Escapes a value for the place where it is written: the same rules as <code>${esc(url)::...}</code> and
	 * <code>%{esc(url)::...}</code>.
	 *
	 * @param type  the kind of text it is written in, one of {@link EscapeType}, in any letter case: <code>url</code>,
	 *              <code>json</code>, <code>xml</code>, <code>sql</code>, <code>bash</code>...
	 * @param value the value
	 * @return the escaped value, empty for a value that is not set. A boolean is <code>true</code> or <code>false</code>
	 * @throws IllegalArgumentException when the type is unknown
	 */
	@JawkFunction("esc")
	public String esc(final Object type, final Object value) {
		final EscapeType escapeType = type == null ? null : EscapeType.fromString(textOf(type));
		if (escapeType == null) {
			throw new IllegalArgumentException("esc: unknown type, expected one of " + List.of(EscapeType.values()));
		}
		if (value == null) {
			return "";
		}
		return escapeType.escape(value instanceof GawkBool bool ? String.valueOf(bool.booleanValue()) : textOf(value));
	}

	/**
	 * Encodes the given input string to its Base64 representation.
	 * If the input is null, it returns an empty string.
	 * <p>
	 * The parameter is declared as {@link Object} because Jawk hands scalars over as its own runtime types, not
	 * necessarily as {@link String}: a field such as <code>$1</code> arrives as a numeric string instance.
	 *
	 * @param input the input to be encoded
	 * @return the Base64 encoded string, or an empty string if the input is null
	 */
	@JawkFunction("base64Encode")
	public String base64Encode(final Object input) {
		if (input == null) {
			return "";
		}
		return Base64.getEncoder().encodeToString(textOf(input).getBytes(StandardCharsets.UTF_8));
	}

	/**
	 * Pauses the script, as the <code>sleep()</code> of gawk's time extension does. A script runs in the Jawk sandbox
	 * and cannot run <code>system("sleep 1")</code>: this is how it waits between two requests.
	 * <p>
	 * One call pauses for {@value #MAX_SLEEP_SECONDS} seconds at most, so that a script cannot hold a collect thread
	 * for hours with a single call.
	 *
	 * @param seconds the duration in seconds, which may have a fractional part (<code>0.1</code> is 100 ms)
	 * @return 0, or -1 when the duration is not a positive number or when the thread is interrupted
	 */
	@JawkFunction("sleep")
	public int sleep(final Object seconds) {
		final double duration = JRT.toDouble(seconds);
		if (Double.isNaN(duration) || duration < 0) {
			return -1;
		}
		try {
			TimeUnit.NANOSECONDS.sleep((long) (Math.min(duration, MAX_SLEEP_SECONDS) * 1_000_000_000L));
			return 0;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return -1;
		}
	}

	/**
	 * The text of an argument: a number of an object keeps the digits of the document, as in the AWK code.
	 */
	private String textOf(final Object value) {
		return value instanceof BigDecimal number ? MappingExpression.numberText(number) : toAwkString(value);
	}
}
