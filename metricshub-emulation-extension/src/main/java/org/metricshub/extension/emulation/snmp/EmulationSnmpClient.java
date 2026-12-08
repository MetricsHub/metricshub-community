package org.metricshub.extension.emulation.snmp;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Emulation Extension
 * ჻჻჻჻჻჻
 * Copyright (C) 2023 - 2026 MetricsHub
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

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import org.metricshub.snmp.client.ISnmpClient;

/**
 * An {@link ISnmpClient} that answers from the {@code .walk} files of a directory, read once when it is created.
 * Each line of a walk file is {@code OID<TAB>TYPE<TAB>VALUE}, where the value may be empty. The client is read-only
 * after its creation, so one instance serves concurrent requests.
 */
public final class EmulationSnmpClient implements ISnmpClient {

	/**
	 * The most rows a table reads.
	 */
	private static final int MAX_TABLE_ROWS = 10000;

	/**
	 * Type and value of an OID.
	 *
	 * @param type  The SNMP type of the value, as written in the walk file.
	 * @param value The value.
	 */
	private record SnmpValue(String type, String value) {}

	/**
	 * The OIDs of the walk files, in OID order.
	 */
	private final NavigableMap<String, SnmpValue> oidValues = new TreeMap<>(EmulationSnmpClient::compareOids);

	/**
	 * Reads the OID values of all the {@code .walk} files in the specified directory.
	 *
	 * @param directory The directory of the {@code .walk} files.
	 * @throws IOException If the directory or a walk file cannot be read.
	 */
	public EmulationSnmpClient(final Path directory) throws IOException {
		try (DirectoryStream<Path> walkFiles = Files.newDirectoryStream(directory, "*.walk")) {
			for (final Path walkFile : walkFiles) {
				try (BufferedReader reader = Files.newBufferedReader(walkFile, StandardCharsets.UTF_8)) {
					String line;
					while ((line = reader.readLine()) != null) {
						// Split before trimming, so that an empty value keeps its record. The value loses its trailing
						// spaces, as in the replays recorded with snmp-java's OfflineSnmpClient
						final String[] parts = line.split("\t", 3);
						if (parts.length == 3) {
							oidValues.put(stripDot(parts[0].trim()), new SnmpValue(parts[1].trim(), parts[2].stripTrailing()));
						}
					}
				}
			}
		}
	}

	/**
	 * Compares OIDs arc by arc, numerically: {@code 1.2} &lt; {@code 1.2.1} &lt; {@code 1.10}. An arc compares by
	 * length first, then by digits, which avoids parsing arcs larger than an int. Nothing is allocated, as the
	 * {@link TreeMap} of the walk compares OIDs at each lookup.
	 *
	 * @param a An OID, without leading dot.
	 * @param b Another OID, without leading dot.
	 * @return A negative number, zero or a positive number as {@code a} sorts before, with or after {@code b}.
	 */
	static int compareOids(final String a, final String b) {
		final int aLength = a.length();
		final int bLength = b.length();
		int aStart = 0;
		int bStart = 0;
		while (aStart < aLength && bStart < bLength) {
			int aEnd = a.indexOf('.', aStart);
			if (aEnd < 0) {
				aEnd = aLength;
			}
			int bEnd = b.indexOf('.', bStart);
			if (bEnd < 0) {
				bEnd = bLength;
			}
			final int arcLength = aEnd - aStart;
			int result = Integer.compare(arcLength, bEnd - bStart);
			for (int i = 0; result == 0 && i < arcLength; i++) {
				result = Character.compare(a.charAt(aStart + i), b.charAt(bStart + i));
			}
			if (result != 0) {
				return result;
			}
			aStart = aEnd + 1;
			bStart = bEnd + 1;
		}
		// A prefix sorts before a longer OID
		return Boolean.compare(aStart < aLength, bStart < bLength);
	}

	@Override
	public String get(final String oid) throws Exception {
		final SnmpValue value = oidValues.get(stripDot(oid));
		if (value == null) {
			throw new Exception("(no-such-oid)");
		}
		return value.value();
	}

	@Override
	public String getNext(final String oid) {
		final Map.Entry<String, SnmpValue> next = oidValues.higherEntry(stripDot(oid));
		if (next == null) {
			return "(end-of-mib-view)";
		}
		return next.getKey() + "\t" + next.getValue().type() + "\t" + next.getValue().value();
	}

	@Override
	public List<List<String>> table(final String rootOID, final String[] selectColumns) {
		if (rootOID == null || rootOID.length() < 3) {
			throw new IllegalArgumentException("Invalid SNMP Table OID: " + rootOID);
		}
		if (selectColumns == null || selectColumns.length < 1) {
			throw new IllegalArgumentException("Invalid SNMP Table columns");
		}

		final String base = stripDot(rootOID);

		// The first column under the root gives the row IDs
		final Map.Entry<String, SnmpValue> firstEntry = oidValues.higherEntry(base);
		if (firstEntry == null || !firstEntry.getKey().startsWith(base + ".")) {
			return new ArrayList<>();
		}
		final String firstKey = firstEntry.getKey();
		final int dotAfter = firstKey.indexOf('.', base.length() + 1);
		if (dotAfter < 0) {
			return new ArrayList<>();
		}
		final String firstColumnPrefix = firstKey.substring(0, dotAfter + 1);

		final List<String> ids = new ArrayList<>();
		for (Map.Entry<String, SnmpValue> entry = firstEntry; entry != null &&
			entry.getKey().startsWith(firstColumnPrefix) &&
			ids.size() <= MAX_TABLE_ROWS; entry = oidValues.higherEntry(entry.getKey())) {
			ids.add(entry.getKey().substring(firstColumnPrefix.length()));
		}

		final List<List<String>> rows = new ArrayList<>(ids.size());
		for (final String id : ids) {
			final List<String> row = new ArrayList<>(selectColumns.length);
			for (final String column : selectColumns) {
				if ("ID".equals(column)) {
					row.add(id);
				} else {
					final SnmpValue value = oidValues.get(base + "." + column + "." + id);
					row.add(value == null ? "" : value.value());
				}
			}
			rows.add(row);
		}
		return rows;
	}

	@Override
	public String walk(final String oid) {
		final String base = stripDot(oid);
		final String subtreePrefix = base + ".";
		final StringBuilder walkResult = new StringBuilder();
		for (Map.Entry<String, SnmpValue> entry = oidValues.ceilingEntry(base); entry != null &&
			(entry.getKey().startsWith(subtreePrefix) || entry.getKey().equals(base)); entry = oidValues.higherEntry(
				entry.getKey()
			)) {
			walkResult.append(entry.getKey())
				.append('\t')
				.append(entry.getValue().type())
				.append('\t')
				.append(entry.getValue().value())
				.append('\n');
		}
		return walkResult.toString();
	}

	/**
	 * Frees nothing: the walk is kept for the next requests.
	 */
	@Override
	public void freeResources() {
		// The walk is read once and shared by all requests
	}
}
