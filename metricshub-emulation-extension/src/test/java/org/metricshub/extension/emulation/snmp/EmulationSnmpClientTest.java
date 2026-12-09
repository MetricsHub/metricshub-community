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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for {@link EmulationSnmpClient}.
 */
class EmulationSnmpClientTest {

	@Test
	void testCompareOids() {
		// Numeric per arc
		assertTrue(EmulationSnmpClient.compareOids("1.3.6.1.2", "1.3.6.1.10") < 0);
		assertTrue(EmulationSnmpClient.compareOids("1.3.6.1.10", "1.3.6.1.2") > 0);
		assertTrue(EmulationSnmpClient.compareOids("1.3.6.1.2.9", "1.3.6.1.10.1") < 0);
		assertTrue(EmulationSnmpClient.compareOids("1.3.6.1.4", "1.3.6.1.5") < 0);

		// A prefix before a longer OID
		assertTrue(EmulationSnmpClient.compareOids("1.3.6.1", "1.3.6.1.1") < 0);
		assertTrue(EmulationSnmpClient.compareOids("1.3.6.1.1", "1.3.6.1") > 0);
		assertTrue(EmulationSnmpClient.compareOids("1.3.6.1.1", "1.3.6.1.10") < 0);

		// Equal OIDs
		assertEquals(0, EmulationSnmpClient.compareOids("1.3.6.1.2", "1.3.6.1.2"));
		assertEquals(0, EmulationSnmpClient.compareOids("", ""));
	}

	@Test
	void testWalkIsInOidOrder(@TempDir Path tempDir) throws Exception {
		Files.writeString(tempDir.resolve("device.walk"), """
			.1.3.6.1.10.1\tInteger\t10
			1.3.6.1.2.1\tInteger\t2
			1.3.6.1.2\tOctetString\troot
			1.3.6.1.9.1\tInteger\t9
			""");
		final EmulationSnmpClient client = new EmulationSnmpClient(tempDir);

		assertEquals("""
			1.3.6.1.2\tOctetString\troot
			1.3.6.1.2.1\tInteger\t2
			1.3.6.1.9.1\tInteger\t9
			1.3.6.1.10.1\tInteger\t10
			""", client.walk("1.3.6.1"));
		assertEquals("1.3.6.1.10.1\tInteger\t10", client.getNext("1.3.6.1.9.1"));
		assertEquals("(end-of-mib-view)", client.getNext("1.3.6.1.10.1"));
		assertEquals("10", client.get(".1.3.6.1.10.1"));
		assertEquals("(no-such-oid)", assertThrows(Exception.class, () -> client.get("1.3.6.1.3")).getMessage());
	}

	@Test
	void testEmptyValuesAreKept(@TempDir Path tempDir) throws Exception {
		// A present but empty value, and a value of spaces only
		Files.writeString(tempDir.resolve("device.walk"), "1.3.6.1.1\tOctetString\t\n1.3.6.1.2\tOctetString\t   \n");
		final EmulationSnmpClient client = new EmulationSnmpClient(tempDir);

		assertEquals("", client.get("1.3.6.1.1"));
		assertEquals("", client.get("1.3.6.1.2"));
		assertEquals("1.3.6.1.1\tOctetString\t\n1.3.6.1.2\tOctetString\t\n", client.walk("1.3.6.1"));
		assertEquals("1.3.6.1.2\tOctetString\t", client.getNext("1.3.6.1.1"));
	}

	@Test
	void testPaddedValuesLoseTrailingSpaces(@TempDir Path tempDir) throws Exception {
		// Fixed-width strings, as recorded from the agents (IntelBaseBrd5, DellTL2000)
		Files.writeString(
			tempDir.resolve("device.walk"),
			"1.3.6.1.1\tASN_OCTET_STR\tIntel            \n1.3.6.1.2\tASN_OCTET_STR\t  Xeon \t\n"
		);
		final EmulationSnmpClient client = new EmulationSnmpClient(tempDir);

		assertEquals("Intel", client.get("1.3.6.1.1"));
		assertEquals("  Xeon", client.get("1.3.6.1.2"));
		assertEquals("1.3.6.1.1\tASN_OCTET_STR\tIntel\n1.3.6.1.2\tASN_OCTET_STR\t  Xeon\n", client.walk("1.3.6.1"));
	}
}
