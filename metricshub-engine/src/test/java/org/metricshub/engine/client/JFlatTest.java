package org.metricshub.engine.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.StreamReadConstraints;
import java.io.IOException;
import java.lang.reflect.Field;
import java.text.ParseException;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JFlatTest {

	/** A root array */
	private static final String SIMPLE = """
		[
			{
				"attribute1": 1,
				"arrayA": [ "value1", "value2" ],
				"arrayB": [ { "id": "1", "value": "0" }, { "id": "2", "value": "0" } ]
			},
			{
				"attribute1": 2,
				"arrayA": [ "value1" ],
				"arrayB": [ { "id": "1", "value": "0" } ]
			}
		]
		""";

	/** Objects keyed by dynamic names, one of them "*" */
	private static final String OBJECT_KEYS = """
		{
			"items": {
				"beta": { "id": 3, "name": "beta", "type": { "key": "t-4", "default": "NVMe" }, "args": [ 1, 0 ] },
				"*": { "id": 1, "name": "star" },
				"alpha": { "id": 2, "name": "alpha", "type": { "key": "t-4", "default": "SSD" } }
			}
		}
		""";

	/** A list as the Kubernetes API writes it */
	private static final String POD_LIST = "{\"kind\":\"PodList\",\"items\":[" +
		"{\"metadata\":{\"name\":\"a\",\"labels\":{\"app\":\"x\"}},\"status\":{\"conditions\":[" +
		"{\"type\":\"Ready\",\"status\":\"True\"},{\"type\":\"Initialized\",\"status\":\"True\"}]}}," +
		"{\"metadata\":{\"name\":\"b\"},\"status\":{\"conditions\":[]}}," +
		"{\"metadata\":{\"name\":\"line1\\nline2;c\"},\"status\":{\"phase\":null,\"ready\":true,\"restarts\":1.50e1}}" +
		"]}";

	private static List<List<String>> table(String json, boolean eventParsing, String entryKey, String... properties)
		throws Exception {
		JFlat jFlat = new JFlat(json, eventParsing);
		jFlat.parse();
		return jFlat.toTable(entryKey, properties);
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void invalidDocuments(boolean eventParsing) {
		for (String json : new String[] { null, "", "{ this: is a wrong JSON document", "{\"items\":[{\"a\":1}" }) {
			assertThrows(ParseException.class, () -> new JFlat(json, eventParsing).parse(), json);
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void rootArray(boolean eventParsing) throws Exception {
		assertEquals(List.of(List.of("[0]"), List.of("[1]")), table(SIMPLE, eventParsing, "/"));
		assertEquals(
			List.of(List.of("[0]", "{object}", "{array}"), List.of("[1]", "{object}", "{array}")),
			table(SIMPLE, eventParsing, "/", ".", "arrayA")
		);
		for (String entryKey : List.of("/attribute1", "/*/attribute1")) {
			assertEquals(
				List.of(List.of("[0]/attribute1", "1", ""), List.of("[1]/attribute1", "2", "")),
				table(SIMPLE, eventParsing, entryKey, ".", "nonexistent")
			);
		}
		assertEquals(
			List.of(
				List.of("[0]/arrayA[0]", "value1"),
				List.of("[0]/arrayA[1]", "value2"),
				List.of("[1]/arrayA[0]", "value1")
			),
			table(SIMPLE, eventParsing, "/arrayA", ".")
		);
		for (String entryKey : List.of("/arrayB", "/*/arrayB/*")) {
			assertEquals(
				List.of(
					List.of("[0]/arrayB[0]", "1", "1"),
					List.of("[0]/arrayB[1]", "2", "1"),
					List.of("[1]/arrayB[0]", "1", "2")
				),
				table(SIMPLE, eventParsing, entryKey, "id", "../attribute1")
			);
		}
		assertEquals(List.of(), table(SIMPLE, eventParsing, "/nonexistent", "."));
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void wildcard(boolean eventParsing) throws Exception {
		// Wildcard "*" expands all children of "items", sorted
		assertEquals(
			List.of(
				List.of("/items/*", "1", "star", ""),
				List.of("/items/alpha", "2", "alpha", "SSD"),
				List.of("/items/beta", "3", "beta", "NVMe")
			),
			table(OBJECT_KEYS, eventParsing, "/items/*", "id", "name", "type/default")
		);

		// Escaped "\*" targets only the literal "*" property
		assertEquals(
			List.of(List.of("/items/*", "1", "star")),
			table(OBJECT_KEYS, eventParsing, "/items/\\*", "id", "name")
		);
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void list(boolean eventParsing) throws Exception {
		// Nested objects, missing property, a value with a line feed and a separator kept whole. The entry key and the
		// properties are case-insensitive, the IDs are written as in the document.
		for (String entryKey : List.of("/items", "ITEMS")) {
			assertEquals(
				List.of(
					List.of("/items[0]", "a", "x"),
					List.of("/items[1]", "b", ""),
					List.of("/items[2]", "line1\nline2;c", "")
				),
				table(POD_LIST, eventParsing, entryKey, "metadata/name", "METADATA/labels/app")
			);
		}

		// Arrays below the elements, ../ properties
		assertEquals(
			List.of(
				List.of("/items[0]/status/conditions[0]", "Ready", "a", "PodList"),
				List.of("/items[0]/status/conditions[1]", "Initialized", "a", "PodList"),
				List.of("/items[1]/status/conditions", "", "b", "PodList")
			),
			table(POD_LIST, eventParsing, "/items/status/conditions", "type", "../../metadata/name", "../../../kind")
		);

		// Markers, null, boolean and numbers
		assertEquals(
			List.of(
				List.of("/items[0]/status", "{object}", "", "", ""),
				List.of("/items[1]/status", "{object}", "", "", ""),
				List.of("/items[2]/status", "{object}", "NULL", "TRUE", "15.0")
			),
			table(POD_LIST, eventParsing, "/items/status", ".", "phase", "ready", "restarts")
		);
	}

	/**
	 * The parser neither rounds a number nor drops its trailing zeros, and has no limit on the length of a value
	 */
	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void exactValues(boolean eventParsing) throws Exception {
		String digits = "1".repeat(2000);
		String text = "x".repeat(StreamReadConstraints.DEFAULT_MAX_STRING_LEN + 1);
		assertEquals(
			List.of(
				List.of("/items[0]", "1.50", "0", "0.0", "1E+400", "3.14159265358979323846264338327950288", digits, text)
			),
			table(
				"{\"items\":[{\"a\":1.50,\"b\":-0,\"c\":-0.0,\"d\":1e400,\"e\":3.14159265358979323846264338327950288," +
					"\"f\":" +
					digits +
					",\"g\":\"" +
					text +
					"\"}]}",
				eventParsing,
				"/items",
				"a",
				"b",
				"c",
				"d",
				"e",
				"f",
				"g"
			)
		);
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void paths(boolean eventParsing) throws Exception {
		// Paths that differ only by case are one node: the spelling of the first one, the value of the last one
		assertEquals(
			List.of(List.of("/Items[0]", "2")),
			table("{\"Items\":[{\"a\":1}],\"items\":[{\"a\":2}]}", eventParsing, "/ITEMS", "A")
		);
		assertEquals(
			List.of(List.of("/items[0]", "2")),
			table("{\"items\":[{\"Name\":1,\"name\":2}]}", eventParsing, "/items", "NAME")
		);

		// Empty containers, nested arrays, content after the root value
		String containers = "{\"items\":[],\"a\":[[],[1,[2,3]],{}]} trailing";
		assertEquals(List.of(List.of("/items", "{array}")), table(containers, eventParsing, "/items", "."));
		assertEquals(
			List.of(
				List.of("/a[0]", "{array}"),
				List.of("/a[1][0]", "1"),
				List.of("/a[1][1]", "{array}"),
				List.of("/a[2]", "{object}")
			),
			table(containers, eventParsing, "/a/*", ".")
		);

		// A property above the root, a root value that is neither an object nor an array
		assertThrows(StringIndexOutOfBoundsException.class, () -> table(containers, eventParsing, "/items", "../../kind"));
		assertThrows(IOException.class, () -> table("42", eventParsing, "/", "."));
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void arguments(boolean eventParsing) throws Exception {
		JFlat jFlat = new JFlat(POD_LIST, eventParsing);
		jFlat.parse();
		assertThrows(IllegalArgumentException.class, () -> jFlat.toTable(null, new String[0]));
		assertThrows(IllegalArgumentException.class, () -> jFlat.toTable("/items", new String[] { "a", null }));

		// The properties are cleaned on a copy
		String[] properties = { "./kind", "/kind" };
		assertEquals(List.of(List.of("/", "PodList", "PodList")), jFlat.toTable("/", properties));
		assertEquals(List.of("./kind", "/kind"), List.of(properties));
	}

	/**
	 * In event parsing mode, the rows are written unit after unit: when a later unit makes the event parsing give up
	 * (here, a duplicate key in the second element), the rows written so far are dropped and the whole document is
	 * processed again, so no row is written twice.
	 */
	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void eventParsingFallbackWritesEachRowOnce(boolean eventParsing) throws Exception {
		assertEquals(
			List.of(List.of("/items[0]", "1"), List.of("/items[1]", "3"), List.of("/items[2]", "4")),
			table("{\"items\":[{\"a\":\"1\"},{\"a\":\"2\",\"a\":\"3\"},{\"a\":\"4\"}]}", eventParsing, "/items", "a")
		);
	}

	/**
	 * A document above {@link ClientsExecutor#JSON_EVENTS_MIN_LENGTH}, which {@link ClientsExecutor} reads by events,
	 * gives the same table as the tree
	 */
	@Test
	void largeDocument() throws Exception {
		Random random = new Random(1679);
		StringBuilder document = new StringBuilder("{\"kind\":\"List\",\"items\":[");
		int elements = 0;
		while (document.length() < 4 * ClientsExecutor.JSON_EVENTS_MIN_LENGTH) {
			document.append(elements == 0 ? "" : ",")
				.append("{\"id\":")
				.append(elements++)
				.append(",\"name\":\"line\\n;|\\u00e9\",\"skipped\":")
				.append(randomArray(random, 1))
				.append(",\"parts\":[{\"size\":1.50e1},{\"size\":null}]}");
		}
		String json = document.append("]}").toString();

		String[] itemProperties = { ".", "id", "name", "parts[1]/size", "nonexistent" };
		assertEventsMatchTree(json, elements, true, "/items", itemProperties);
		assertEventsMatchTree(json, 2 * elements, true, "/items/parts", "size", "../id");
		// A property above the elements: the whole document is read again as a tree
		assertEventsMatchTree(json, elements, false, "/items", "id", "../kind");
	}

	private static void assertEventsMatchTree(
		String json,
		int rowCount,
		boolean expectedByEvents,
		String entryKey,
		String... properties
	) throws Exception {
		List<List<String>> tree = table(json, false, entryKey, properties);
		assertEquals(rowCount, tree.size());
		assertEquals(tree, ClientsExecutor.executeJson2Table(json, entryKey, List.of(properties), "localhost"));

		boolean[] byEvents = new boolean[1];
		assertEquals(tree, run(new JFlat(json, true), entryKey, properties, byEvents));
		assertEquals(expectedByEvents, byEvents[0]);
	}

	/**
	 * The documents that the event parsing mode must process as the default mode does
	 */
	@Test
	void eventParsingEdgeCases() {
		// Key "" in an element
		assertEventParsingMatchesDefault("{\"items\":[{\"\":{\"name\":\"e\"},\"name\":\"n\"}]}", "/items", "spec/..//name");
		// Root key that contains "/" or "[", root key present twice
		assertEventParsingMatchesDefault("{\"items\":{\"x\":{\"a\":1}},\"items/x\":{\"a\":2}}", "/items/x", "a");
		assertEventParsingMatchesDefault("{\"items\":[{\"a\":1}],\"items[0]\":{\"a\":2}}", "/items", "a");
		assertEventParsingMatchesDefault("{\"items\":[{\"a\":1}],\"Items\":[{\"a\":2}]}", "/items", "a");
		// Duplicate key in an element
		assertEventParsingMatchesDefault(
			"{\"items\":[{\"a\":{\"b\":1},\"c\":3,\"a\":{\"d\":2}}]}",
			"/items",
			"a/b",
			"a/d",
			"c"
		);
		// Properties above the element and within the element
		assertEventParsingMatchesDefault("{\"kind\":\"K\",\"items\":[{\"a\":1}]}", "/items", "a", "../kind");
		assertEventParsingMatchesDefault(
			"{\"items\":[{\"name\":\"a\",\"spec\":{\"c\":[{\"x\":1},{\"x\":2}]}}]}",
			"/items/spec/c",
			"x",
			"../../name",
			"../../../../x"
		);
		// Wildcard below the value, below an element (where the default mode passes the entry through)
		assertEventParsingMatchesDefault(
			"{\"items\":{\"spec\":{\"x\":{\"name\":\"a\"},\"y\":{\"name\":\"b\"}}}}",
			"/items/spec/*",
			"name"
		);
		assertEventParsingMatchesDefault(
			"{\"items\":[{\"spec\":{\"x\":{\"name\":\"a\"},\"y\":{\"name\":\"b\"}}},[1,[2]]]}",
			"/items/spec/*",
			"name"
		);
		assertEventParsingMatchesDefault("{\"items\":[[1,2],[3],{\"a\":[4]}]}", "/items/*", ".");
		assertEventParsingMatchesDefault("{\"items\":[[1,2],[3],{\"a\":[4]}]}", "/items/*/a", ".");
		// Empty list, scalar, null, escaped wildcard
		assertEventParsingMatchesDefault("{\"items\":[]}", "/items", ".");
		assertEventParsingMatchesDefault("{\"items\":[]}", "/items/*", ".");
		assertEventParsingMatchesDefault("{\"items\":\"x\"}", "/items", ".");
		assertEventParsingMatchesDefault("{\"items\":null}", "items", ".");
		assertEventParsingMatchesDefault("{\"*\":[{\"a\":1}],\"b\":2}", "/\\*", "a", "../b");
		// Keys equal whatever the case, non-ASCII keys
		assertEventParsingMatchesDefault(
			"{\"items\":[{\"Name\":\"a\",\"name\":\"b\",\"K\":1,\"k\":2}]}",
			"/ITEMS",
			"NAME",
			"k"
		);
		assertEventParsingMatchesDefault("{\"items\":[{\"été\":{\"a\":1},\"b\":2}]}", "/items", "ÉTÉ/a", "b");
		// Numbers, trailing content, number out of range
		assertEventParsingMatchesDefault(
			"{\"items\":[{\"a\":1.50e1,\"b\":-0,\"c\":1E+2}]} trailing",
			"/items",
			"a",
			"b",
			"c"
		);
		assertEventParsingMatchesDefault("{\"items\":[{\"a\":1}],\"b\":1e99999999999}", "/items", "a");
	}

	/**
	 * Assert that the event parsing mode gives the same result as the default mode
	 *
	 * @param json The document
	 * @param entryKey The entry key
	 * @param properties The properties
	 */
	private static void assertEventParsingMatchesDefault(String json, String entryKey, String... properties) {
		boolean[] byEvents = new boolean[1];
		assertEquals(
			run(new JFlat(json, false), entryKey, properties, byEvents),
			run(new JFlat(json, true), entryKey, properties, byEvents),
			json
		);
	}

	/**
	 * The event parsing mode gives the same result as the default mode, or throws the same exception, on generated
	 * documents, entry keys and properties
	 */
	@Test
	void eventParsingMatchesDefault() {
		Random random = new Random(20261008L);
		int byEvents = 0;
		int calls = 0;
		for (int d = 0; d < 4000; d++) {
			String json = randomDocument(random);
			for (int k = 0; k < 6; k++) {
				String entryKey = randomEntryKey(random);
				String[] properties = randomProperties(random);

				boolean[] byEventsCall = new boolean[1];
				Object expected = run(new JFlat(json, false), entryKey, properties, byEventsCall);
				Object actual = run(new JFlat(json, true), entryKey, properties, byEventsCall);
				assertEquals(
					expected,
					actual,
					"Document: " + json + "\nEntry key: " + entryKey + "\nProperties: " + String.join(", ", properties)
				);

				calls++;
				if (byEventsCall[0]) {
					byEvents++;
				}
			}
		}

		// Many calls must be read by events (the others throw, or are processed as in the default mode)
		assertTrue(byEvents > calls / 3, byEvents + " calls read by events out of " + calls);
	}

	/**
	 * Parse and convert a document twice
	 *
	 * @param byEvents Set to whether the conversions were read by events (without the map of the whole document)
	 * @return The rows, or the exception
	 */
	private static Object run(JFlat jFlat, String entryKey, String[] properties, boolean[] byEvents) {
		byEvents[0] = false;
		try {
			jFlat.parse();
			List<List<String>> rows = jFlat.toTable(entryKey, properties);
			assertEquals(rows, jFlat.toTable(entryKey, properties));
			Field eventParsing = JFlat.class.getDeclaredField("eventParsing");
			eventParsing.setAccessible(true);
			byEvents[0] = eventParsing.getBoolean(jFlat);
			return rows;
		} catch (Exception e) {
			return e.getClass().getName() + ": " + e.getMessage();
		}
	}

	private static final String[] KEYS = {
		"items",
		"items",
		"items",
		"Items",
		"metadata",
		"name",
		"Name",
		"kind",
		"spec",
		"status",
		"conditions",
		"containers",
		"id",
		"*",
		"",
		"..",
		".",
		"a/b",
		"x[0]",
		"x]",
		"items/name",
		"items[0]",
		"été",
		"K",
		"K" };

	private static final String[] ROOT_KEYS = { "kind", "apiVersion", "metadata", "status" };

	private static final String[] NUMBERS = {
		"0",
		"-0",
		"1",
		"-12",
		"1.50",
		"1e3",
		"1E-2",
		"2.0e+10",
		"12345678901234567890",
		"0.000" };

	private static final String[] STRINGS = {
		"",
		"a",
		"B",
		"true",
		"{object}",
		"x;y",
		"line\\nbreak",
		"\\u00e9",
		"\\\"q\\\"" };

	private static final String[] ENTRY_ELEMENTS = {
		"items",
		"items",
		"items",
		"Items",
		"metadata",
		"name",
		"spec",
		"status",
		"conditions",
		"containers",
		"containers[0]",
		"x[0]",
		"*",
		"\\*",
		"..",
		"",
		"kind",
		"été" };

	private static final String[] PROPERTIES = {
		".",
		"name",
		"NAME",
		"id",
		"kind",
		"../kind",
		"../../kind",
		"../name",
		"../../name",
		"../../../x",
		"spec/name",
		"./name",
		"/name",
		"//name",
		"nonexistent",
		"a/b",
		"*",
		"..",
		"",
		"./",
		"spec/../name",
		"spec/..//name",
		"containers[0]/name",
		"conditions[1]",
		"x[0]",
		"metadata/name",
		"status/conditions",
		"été",
		"k" };

	private static String randomDocument(Random random) {
		switch (random.nextInt(20)) {
			case 0:
				return randomArray(random, 1);
			case 1:
				return randomValue(random, 4);
			case 2:
				return "{\"items\":[" + randomObject(random, 2) + "," + randomObject(random, 2);
			default:
				StringBuilder json = new StringBuilder("{");
				int keys = random.nextInt(5);
				for (int i = 0; i < keys; i++) {
					json.append(randomRootKey(random)).append(":").append(randomValue(random, 1)).append(",");
				}
				json.append("\"items\":");
				json.append(random.nextInt(4) == 0 ? randomValue(random, 1) : randomList(random));
				keys = random.nextInt(3);
				for (int i = 0; i < keys; i++) {
					json.append(",").append(randomRootKey(random)).append(":").append(randomValue(random, 1));
				}
				return json.append('}').append(random.nextInt(10) == 0 ? " trailing" : "").toString();
		}
	}

	private static String randomList(Random random) {
		StringBuilder json = new StringBuilder("[");
		int length = random.nextInt(5);
		for (int i = 0; i < length; i++) {
			if (i > 0) {
				json.append(',');
			}
			json.append(random.nextInt(8) == 0 ? randomValue(random, 2) : randomObject(random, 2));
		}
		return json.append(']').toString();
	}

	private static String randomKey(Random random) {
		return "\"" + KEYS[random.nextInt(KEYS.length)] + "\"";
	}

	private static String randomRootKey(Random random) {
		return random.nextInt(6) == 0 ? randomKey(random) : "\"" + ROOT_KEYS[random.nextInt(ROOT_KEYS.length)] + "\"";
	}

	private static String randomValue(Random random, int depth) {
		switch (random.nextInt(depth > 4 ? 6 : 9)) {
			case 0:
				return "\"" + STRINGS[random.nextInt(STRINGS.length)] + "\"";
			case 1:
			case 2:
				return NUMBERS[random.nextInt(NUMBERS.length)];
			case 3:
				return "true";
			case 4:
				return "false";
			case 5:
				return "null";
			case 6:
			case 7:
				return randomObject(random, depth + 1);
			default:
				return randomArray(random, depth + 1);
		}
	}

	private static String randomObject(Random random, int depth) {
		StringBuilder json = new StringBuilder("{");
		int keys = random.nextInt(6);
		for (int i = 0; i < keys; i++) {
			if (i > 0) {
				json.append(',');
			}
			json.append(randomKey(random)).append(':').append(randomValue(random, depth));
		}
		return json.append('}').toString();
	}

	private static String randomArray(Random random, int depth) {
		StringBuilder json = new StringBuilder("[");
		int length = random.nextInt(4);
		for (int i = 0; i < length; i++) {
			if (i > 0) {
				json.append(',');
			}
			json.append(randomValue(random, depth));
		}
		return json.append(']').toString();
	}

	private static String randomEntryKey(Random random) {
		StringBuilder entryKey = new StringBuilder(random.nextInt(5) == 0 ? "" : "/");
		int length = random.nextInt(20) == 0 ? 0 : 1 + random.nextInt(4);
		for (int i = 0; i < length; i++) {
			if (i > 0) {
				entryKey.append('/');
			}
			entryKey.append(
				i == 0 && random.nextInt(4) > 0 ? "items" : ENTRY_ELEMENTS[random.nextInt(ENTRY_ELEMENTS.length)]
			);
		}
		return entryKey.toString();
	}

	private static String[] randomProperties(Random random) {
		String[] properties = new String[random.nextInt(5)];
		for (int i = 0; i < properties.length; i++) {
			properties[i] = PROPERTIES[random.nextInt(PROPERTIES.length)];
		}
		return properties;
	}
}
