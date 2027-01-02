package org.metricshub.engine.common.helpers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.helpers.ObjectPath.Entry;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.telemetry.TelemetryManager;

class ObjectPathTest {

	private static final String DOCUMENT = """
		{
			"name": "cluster",
			"nodes": [
				{"id": 1, "disks": [{"sn": "a"}, null, {"sn": "b"}], "tags": ["x", "y"]},
				{"id": 2, "disks": {"sn": "c"}, "tags": []},
				{"id": 3, "disks": null}
			],
			"ports": {"p1": {"up": true}, "p2": {"up": false}, "count": 2},
			"points": [[1, 10], [2, 20]],
			"a/b": {"~c": {"d": 1}},
			"scalar": "text"
		}
		""";

	private static List<Entry> entries(final String path) throws Exception {
		return ObjectPath.of(path).entriesOf(ObjectHelper.parse(DOCUMENT, null));
	}

	private static String paths(final String path) throws Exception {
		return entries(path).stream().map(e -> e.path() + "=" + e.key()).collect(Collectors.joining(" "));
	}

	@ParameterizedTest
	@CsvSource(
		delimiter = '|',
		value = {
			"/nodes | /nodes[0]=0 /nodes[1]=1 /nodes[2]=2",
			"/nodes/disks | /nodes[0]/disks[0]=0 /nodes[0]/disks[2]=2 /nodes[1]/disks=disks",
			"/nodes/*/sn | /nodes[0]/disks[0]/sn=sn /nodes[0]/disks[2]/sn=sn /nodes[1]/disks/sn=sn",
			"/nodes/*/up | ''",
			"/ports/*/up | /ports/p1/up=up /ports/p2/up=up",
			"/*/disks/* | /nodes[0]/disks[0]/sn=sn /nodes[0]/disks[2]/sn=sn /nodes[1]/disks/sn=sn",
			"/nodes/tags | /nodes[0]/tags[0]=0 /nodes[0]/tags[1]=1",
			"/ports/* | /ports/p1=p1 /ports/p2=p2 /ports/count=count",
			"/points | /points[0]=0 /points[1]=1",
			"/points/* | ''",
			"/a~1b/~0c | /a/b/~c=~c",
			"/ | /=''",
			"/scalar | /scalar=scalar",
			"/missing/path | ''",
			"/scalar/path | ''" }
	)
	void testPaths(final String path, final String expected) throws Exception {
		assertEquals(expected.replace("''", ""), paths(path));
	}

	@Test
	void testRoot() throws Exception {
		assertEquals(1, entries(null).size());
		assertEquals(1, entries(" ").size());
		final List<Entry> list = ObjectPath.of("/").entriesOf(ObjectHelper.parse("[{\"a\": 1}, {\"a\": 2}]", null));
		assertEquals(List.of("[0]", "[1]"), list.stream().map(Entry::path).toList());
		assertEquals(List.of(), ObjectPath.of("/").entriesOf(List.of()));
	}

	/**
	 * The parents are those that <code>../</code> reads in a json2Table.
	 */
	@Test
	void testParents() throws Exception {
		final List<Entry> disks = entries("/nodes/disks");
		assertEquals(1, disks.get(0).parents().get(0).get("id"));
		assertEquals("cluster", disks.get(0).parents().get(1).get("name"));
		assertEquals(false, disks.get(0).parents().get(0).containsKey("disks"), "A parent does not hold its entries");
		assertSame(disks.get(0).parents(), disks.get(1).parents(), "The entries of a list share their parents");
		assertEquals(2, disks.get(2).parents().get(0).get("id"));
		assertEquals(List.of(), entries("/").get(0).parents());
		// What a * goes through keeps its scalars
		assertEquals(Map.of("count", 2), entries("/ports/*").get(0).parents().get(0));
		assertEquals(Map.of("sn", "c"), entries("/nodes/disks/*").get(2).parents().get(0));
		assertEquals(2, entries("/nodes/disks/*").get(2).parents().get(1).get("id"));
	}

	/**
	 * The path of an entry is the first column that json2Table gives for the same entry key: a connector that
	 * identifies its monitors by that column keeps their ids.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "/nodes", "/nodes/disks", "/", "/points" })
	void testPathsAreThoseOfJson2Table(final String path) throws Exception {
		final String json = "{\"points\": [{\"v\": 1}], \"nodes\": [{\"disks\": [{\"v\": 1}, {\"v\": 2}]}, {\"disks\": [{\"v\": 3}]}]}";
		final List<String> expected = new ClientsExecutor(
			TelemetryManager.builder().hostConfiguration(HostConfiguration.builder().build()).build()
		).executeJson2Table(json, path, List.of("v")).stream().map(row -> row.get(0)).toList();
		assertEquals(
			expected,
			ObjectPath.of(path).entriesOf(ObjectHelper.parse(json, null)).stream().map(Entry::path).toList()
		);
	}

	@ParameterizedTest
	@ValueSource(strings = { "nodes", "//", "/nodes//disks", "/nodes/" })
	void testInvalid(final String path) {
		assertThrows(IllegalArgumentException.class, () -> ObjectPath.of(path));
	}
}
