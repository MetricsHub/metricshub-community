package org.metricshub.engine.client;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2026 MetricsHub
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

import java.io.IOException;
import java.io.StringReader;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.TreeMap;
import javax.json.JsonArray;
import javax.json.JsonException;
import javax.json.JsonNumber;
import javax.json.JsonObject;
import javax.json.JsonReader;
import javax.json.JsonString;
import javax.json.JsonStructure;
import javax.json.JsonValue;
import javax.json.spi.JsonProvider;
import javax.json.stream.JsonLocation;
import javax.json.stream.JsonParser;
import javax.json.stream.JsonParser.Event;
import javax.json.stream.JsonParsingException;

/**
 * Flattens a JSON document into a table (see {@link #toTable(String, String[])}).
 * <p>
 * In event parsing mode (see {@link #JFlat(String, boolean)}), {@link #toTable(String, String[])} reads the document
 * again and flattens the value of the first element of the entry key one array element at a time, instead of keeping a
 * map of the whole document: the memory used is bounded by the size of one element. The result is the same as in the
 * default mode; the documents that the event parsing cannot process exactly (see {@link #toTable(String, String[])})
 * are processed as in the default mode.
 */
class JFlat {

	/**
	 * Looked up once: Json.createReader() and Json.createParser() run a ServiceLoader scan of the classpath on every call
	 */
	private static final JsonProvider JSON_PROVIDER = JsonProvider.provider();

	private TreeMap<String, String> map = new TreeMap<>(String.CASE_INSENSITIVE_ORDER); // IMPORTANT: The map is case iNsEnSiTiVe!
	private ArrayList<String> arrayPaths = new ArrayList<>();
	private ArrayList<Integer> arrayLengths = new ArrayList<>();

	private final String source;

	// Event parsing mode: the map of the whole document is only built for a document that the event parsing cannot
	// process exactly, which turns this mode off
	private boolean eventParsing;

	/**
	 * @param pJsonSource JSON source to be parsed
	 * @param pEventParsing Whether toTable() reads the document by events, one element at a time, instead of keeping a
	 *                      map of all its nodes
	 */
	JFlat(String pJsonSource, boolean pEventParsing) {
		source = pJsonSource == null ? "" : pJsonSource;
		eventParsing = pEventParsing;
	}

	/**
	 * Container of the map of one unit of a document read by events
	 */
	private JFlat() {
		this(null, false);
	}

	/**
	 * Parse the JSON document
	 * <p>
	 * This call is mandatory before doing any other operation. In event parsing mode, the document is only checked:
	 * nothing is kept.
	 *
	 * @throws ParseException when any error occurs during the parsing
	 * @throws IOException when the document cannot be read
	 */
	void parse() throws ParseException, IOException {
		if (eventParsing) {
			if (isEventParsable(source)) {
				return;
			}

			// Not a document the event parsing mode can read: parse it as usual, which throws the same exceptions
			eventParsing = false;
		}

		// Read the JSON source
		JsonReader reader = JSON_PROVIDER.createReader(new StringReader(source));
		JsonStructure root;

		try {
			root = reader.read();
		} catch (JsonParsingException e) {
			JsonLocation location = e.getLocation();
			throw new ParseException(
				"JSON syntax error in the specified source at line " +
					location.getLineNumber() +
					", column " +
					location.getColumnNumber(),
				(int) location.getStreamOffset()
			);
		} catch (JsonException e) {
			throw new IOException(e.getCause());
		} finally {
			// In any case, close the reader
			reader.close();
		}

		// Parse it and build the hash map
		navigateTree(root, "");

		// Some adjustments for the root value:
		// at this stage it is represented as the "" key, but it should be "/"
		if (map.containsKey("")) {
			map.put("/", map.get(""));
			map.remove("");
		}
	}

	/**
	 * Check, with the event parser, that the document is an object or an array that the default mode can read
	 * (what follows the root value is ignored, as by the default mode)
	 *
	 * @param json The JSON document
	 * @return true when the document can be read by events
	 */
	private static boolean isEventParsable(String json) {
		JsonParser parser = JSON_PROVIDER.createParser(new StringReader(json));
		try {
			Event event = parser.next();
			if (event != Event.START_OBJECT && event != Event.START_ARRAY) {
				return false;
			}
			int depth = 1;
			while (depth > 0) {
				event = parser.next();
				if (event == Event.START_OBJECT || event == Event.START_ARRAY) {
					depth++;
				} else if (event == Event.END_OBJECT || event == Event.END_ARRAY) {
					depth--;
				} else if (event == Event.VALUE_NUMBER) {
					// The default mode converts every number, which fails on an out-of-range exponent
					parser.getValue();
				}
			}
			return true;
		} catch (RuntimeException e) {
			return false;
		} finally {
			parser.close();
		}
	}

	/**
	 * Build the map of the whole document of an event parsing instance
	 */
	private void buildFullMap() {
		eventParsing = false;
		try {
			parse();
		} catch (ParseException | IOException e) {
			// The document was checked by parse()
			throw new IllegalStateException("JSON document cannot be parsed again", e);
		}
	}

	/**
	 * Navigate the JSON tree and populate the hash map that will contain pairs of keys/value in the form below:
	 * obj1.propA = value
	 * obj1.propB[0] = value
	 * obj1.propB[1] = value
	 * obj1.propC.arr[0].id = value
	 * obj1.propC.arr[0].name = value
	 * obj2.propC.arr[1].id = value
	 * etc.
	 * The method is recursive.
	 * @param tree Root of the JSON object to be parsed (can be an object or an array)
	 * @param path Current path of the object (when originally called, the path is "" (root). Recursive call will specify where we are in the tree.
	 */
	private void navigateTree(JsonValue tree, String path) {
		// Depending on the type of the value where we are...
		switch (tree.getValueType()) {
			case OBJECT:
				// We have an object, we will parse all of its attributes
				JsonObject object = (JsonObject) tree;

				// Add it to the map as an object
				map.put(path, "{object}");

				// Go through each property of the object
				for (Entry<String, JsonValue> entry : object.entrySet()) {
					// The syntax of the path is object.propertyA
					navigateTree(entry.getValue(), path + "/" + entry.getKey());
				}
				break;
			case ARRAY:
				// We have an array, that's the interesting case
				JsonArray array = (JsonArray) tree;

				// Add it to the map as an array
				map.put(path, "{array}");

				// Go through each entry in the array
				int i = 0;
				for (JsonValue val : array) {
					// Go through
					navigateTree(val, path + "[" + i + "]");
					i++;
				}

				// Remember its path and length so we properly (and efficiently) parse it later
				arrayPaths.add(path);
				arrayLengths.add(i);

				break;
			case STRING:
				// We got a string
				JsonString st = (JsonString) tree;

				// If so, add it to the map
				map.put(path, st.getString());

				break;
			case NUMBER:
				JsonNumber num = (JsonNumber) tree;
				map.put(path, num.toString());
				break;
			case TRUE:
			case FALSE:
			case NULL:
				map.put(path, tree.getValueType().toString());
				break;
			default:
				break;
		}
	}

	/**
	 * Translates (flattens) a JSON structure into a table: one row per entry
	 * <p>
	 * The document is flattened into a map of the path of each node to its value. The paths are built as follows:
	 * <ul>
	 * <li>the root value is <code>/</code></li>
	 * <li>a member of an object is the path of the object, <code>/</code> and the key: <code>/kind</code>,
	 * <code>/metadata/name</code> (the keys are not escaped: a key that contains <code>/</code> or <code>[</code>
	 * gives a path that looks like a deeper one, and an empty key gives the path of the object followed by
	 * <code>/</code>: <code>/k/</code> in <code>/k</code>, and <code>/</code> at the root, the path of the root
	 * itself, so that its children are <code>//x</code>)</li>
	 * <li>an element of an array is the path of the array and its index: <code>/items[0]</code>,
	 * <code>/items[0]/name</code>, <code>/matrix[1][0]</code>; the elements of a root array have no leading
	 * <code>/</code>: <code>[0]</code>, <code>[0]/id</code></li>
	 * </ul>
	 * The values are:
	 * <ul>
	 * <li><code>{object}</code> and <code>{array}</code> for an object and an array</li>
	 * <li>the string itself for a string, unescaped and whole (line feeds included)</li>
	 * <li>the number as {@link JsonNumber#toString()} writes it (<code>1.50e1</code> gives <code>15.0</code>,
	 * <code>-0</code> gives <code>0</code>)</li>
	 * <li><code>TRUE</code>, <code>FALSE</code> and <code>NULL</code> for <code>true</code>, <code>false</code> and
	 * <code>null</code></li>
	 * </ul>
	 * The paths are compared case-insensitively ({@link String#CASE_INSENSITIVE_ORDER}): <code>/ITEMS[0]/NAME</code>
	 * finds <code>/items[0]/name</code>, and two paths that differ only by case are one node, with the spelling of the
	 * first one and the value of the last one.
	 * <p>
	 * The entries are the nodes of the entry key: <code>/items/status</code> gives one entry per element of
	 * <code>items</code> (and per element of <code>status</code> when it is an array), as
	 * <code>/items[0]/status</code>, <code>/items[1]/status</code>, etc. A <code>*</code> element of the entry key
	 * expands each child of an object, or each element of an array (<code>\*</code> refers to a key that is
	 * literally <code>*</code>). The entry key is case-insensitive, and the entries that are not in the document are
	 * skipped.
	 * <p>
	 * The first cell of a row is the path of the entry, as written in the document. Then each property gives one cell:
	 * the value of the path of the property relative to the entry, whole (line feeds and any other character
	 * included), or an empty string when there is no such node. <code>.</code> is the entry itself,
	 * <code>../</code> goes to the parent of the entry (<code>../../metadata/name</code>), and the leading
	 * <code>./</code> and <code>/</code> of a property are ignored (the specified array is left unchanged).
	 * A property that goes above the root (<code>../../kind</code> from <code>/items</code>, <code>../kind</code> from
	 * <code>/</code>) throws a {@link StringIndexOutOfBoundsException}.
	 * <p>
	 * In event parsing mode, the document is read again and the value of the first element of the entry key
	 * (<code>items</code> in <code>/items/status/conditions</code>) is flattened one array element at a time (or
	 * as a single unit when it is not a non-empty array), skipping the nodes that neither the entry key nor the
	 * properties can reach. The document is processed as in the default mode when the event parsing cannot give the
	 * exact result:
	 * root array, entry key <code>/</code>, first element of the entry key that is a wildcard or contains an index,
	 * first element of the entry key present more than once in the root object (whatever the case), root key that
	 * contains <code>/</code> or <code>[</code>, property that refers to a node above the unit
	 * (<code>../kind</code> from <code>/items</code>), or a duplicate key in an object of a unit.
	 *
	 * @param entryKey The path of the entries, one row each
	 * @param properties The paths of the cells of each row, relative to the entry
	 * @return A new list of the rows, each a new list of the path of the entry and the value of each property
	 * @throws IllegalArgumentException when the entry key or a property is null
	 * @throws StringIndexOutOfBoundsException when a property goes above the root
	 */
	List<List<String>> toTable(String entryKey, String[] properties) {
		String csvEntryKey = entryKey;
		// A copy: cleaning the properties must not change the caller's array
		String[] csvProperties = properties.clone();

		// Sanity check: If anything is null, throw an IllegalArgument exception (avoid null, which will surely trigger a NullPointerException somewhere)
		if (csvEntryKey == null) {
			throw new IllegalArgumentException("Cannot convert JSON to a table without a proper entry key (non-null)");
		}
		// Check for nullness in the array
		for (String property : csvProperties) {
			if (property == null) {
				throw new IllegalArgumentException(
					"Cannot convert JSON to a table without a proper list of properties (non-null)"
				);
			}
		}

		// Clean the properties
		for (int i = 0; i < csvProperties.length; i++) {
			if (csvProperties[i].startsWith("./")) {
				csvProperties[i] = csvProperties[i].substring(2);
			}
			while (csvProperties[i].startsWith("/")) {
				csvProperties[i] = csvProperties[i].substring(1);
			}
		}

		// Event parsing mode: process the document one unit at a time, unless the event parsing cannot give the exact result
		final List<List<String>> rows = new ArrayList<>();
		if (eventParsing) {
			try {
				eventParsingRows(csvEntryKey, csvProperties, rows);
				return rows;
			} catch (DefaultModeRequiredException e) {
				// The rows of the units read so far are built again from the whole document
				rows.clear();
				buildFullMap();
			}
		}

		// Add a "/" at the beginning of the entry key, if necessary
		if (csvEntryKey.isEmpty()) {
			csvEntryKey = "/";
		}
		if (!csvEntryKey.startsWith("/")) {
			csvEntryKey = "/" + csvEntryKey;
		}

		// Build the list of entries that will constitutes CSV records (new lines)
		ArrayList<String> entries = new ArrayList<>();

		// csvEntryKey is specified as a path (e.g. /objectA/array1/subobject)
		// We will deconstruct the specified path and check whether each "subfolder" is an array or not
		// If it's an array we will add all of the array entries to the list
		// So, we will start with the "root" object.
		// If that object is an array, we will add each entry of the array to the entries list.
		// Then, we will take each entry in the entries list and add the next "subfolder"
		// For each of these that are arrays, we will add each entries of that array
		// and so on and so on.
		// Note that the initial parsing of the JSON source already built the list of paths
		// that are arrays

		// Retrieve each element in the specified path
		String[] pathElementArray = csvEntryKey.split("/");

		// In case the JSON doc is an array, we will add its root entries
		// Note: this means that "" (empty string) is in the list of arrays found in the doc
		int arrayLength = 0;
		for (int i = 0; i < arrayPaths.size(); i++) {
			if ("".equals(arrayPaths.get(i))) {
				arrayLength = arrayLengths.get(i);
				break;
			}
		}
		if (arrayLength > 0) {
			// Start with [0], [1], etc.
			for (int i = 0; i < arrayLength; i++) {
				entries.add("[" + i + "]");
			}
		} else {
			// Start with "/"
			entries.add("/");
		}

		// Now, process each element, as described above
		entries = expandEntries(entries, pathElementArray, 0);

		// And now, build the rows
		try {
			appendRows(entries, csvProperties, null, rows);
		} catch (DefaultModeRequiredException e) {
			// Only raised for a unit of a document read by events
			throw new IllegalStateException(e);
		}
		return rows;
	}

	/**
	 * Expand the entries with the elements of the entry key path
	 *
	 * @param entries The entries at the start
	 * @param pathElementArray The elements of the entry key path
	 * @param start The index of the first element to process
	 * @return The expanded entries
	 */
	private ArrayList<String> expandEntries(ArrayList<String> entries, String[] pathElementArray, int start) {
		int arrayLength;

		// Now, process each element, as described above
		for (int e = start; e < pathElementArray.length; e++) {
			String pathElement = pathElementArray[e];

			// Empty pathElement? Skip.
			if (pathElement == null || pathElement.isEmpty()) {
				continue;
			}

			// Wildcard handling:
			// "*" in the path means "expand all direct children of the current object".
			// This is useful for JSON structures where objects are keyed by dynamic names
			// (e.g. UIDs, hashes) rather than stored in arrays.
			// Example: /members/* expands to /members/key1, /members/key2, etc.
			//
			// Escaping: if a JSON property is literally named "*", use "\*" in the path
			// to refer to it without triggering wildcard expansion.
			boolean isWildcard = "*".equals(pathElement);
			if ("\\*".equals(pathElement)) {
				// Strip the escape backslash and treat "*" as a literal property name
				pathElement = "*";
				isWildcard = false;
			}

			// Temporary list where we will store the new entries
			ArrayList<String> newEntries = new ArrayList<>();
			// Set of lower-cased paths already added, used for O(1) case-insensitive dedup
			Set<String> seenLowercasePaths = new HashSet<>();

			for (String existingEntry : entries) {
				if (isWildcard) {
					// Case 1: Check if existingEntry is itself an array path.
					// If so, expand its indices just like the non-wildcard array logic.
					int entryArrayLength = 0;
					for (int i = 0; i < arrayPaths.size(); i++) {
						if (existingEntry.equalsIgnoreCase(arrayPaths.get(i))) {
							entryArrayLength = arrayLengths.get(i);
							break;
						}
					}

					if (entryArrayLength > 0) {
						// existingEntry is an array, expand its indices
						for (int i = 0; i < entryArrayLength; i++) {
							newEntries.add(existingEntry + "[" + i + "]");
						}
					} else {
						// Case 2: Check if this entry was produced by a previous array expansion
						// (i.e. it ends with [n] and the parent path is in arrayPaths).
						// In that case, the wildcard is redundant — just pass through.
						boolean fromArrayExpansion = false;
						int lastBracket = existingEntry.lastIndexOf('[');
						if (lastBracket >= 0) {
							String parentPath = existingEntry.substring(0, lastBracket);
							for (int i = 0; i < arrayPaths.size(); i++) {
								if (parentPath.equalsIgnoreCase(arrayPaths.get(i))) {
									fromArrayExpansion = true;
									break;
								}
							}
						}

						if (fromArrayExpansion) {
							// Already expanded from an array, pass through unchanged
							newEntries.add(existingEntry);
						} else {
							// Case 3: Expand all direct object children.
							// We iterate over keys in the map that are at or after the current entry's
							// prefix (e.g. "/members/") and stop once keys no longer match that prefix.
							// From each matching key, we extract the immediate child name by looking for
							// the next "/" or "[" delimiter, which marks a deeper level or an array index.
							// Duplicates are skipped (case-insensitive) to ensure each child appears once.
							String prefix = existingEntry.equals("/") ? "/" : existingEntry + "/";
							for (String key : map.tailMap(prefix, true).keySet()) {
								// Stop once keys are no longer under the prefix
								if (!key.regionMatches(true, 0, prefix, 0, prefix.length())) {
									break;
								}
								// Only consider keys that are strictly under the prefix
								if (key.length() > prefix.length()) {
									// Extract the portion after the prefix, e.g. "abc123/name" from "/members/abc123/name"
									String remainder = key.substring(prefix.length());

									// Find the boundary of the immediate child name:
									// - "/" indicates a deeper nested property
									// - "[" indicates an array index
									// The child name is everything before the first such delimiter.
									int slashPos = remainder.indexOf('/');
									int bracketPos = remainder.indexOf('[');
									String childName;
									if (slashPos == -1 && bracketPos == -1) {
										// No delimiter: the remainder itself is the child name (leaf key)
										childName = remainder;
									} else if (slashPos == -1) {
										// Only "[" found: child has array children (e.g. "args[0]")
										childName = remainder.substring(0, bracketPos);
									} else if (bracketPos == -1) {
										// Only "/" found: child has nested properties (e.g. "abc123/name")
										childName = remainder.substring(0, slashPos);
									} else {
										// Both found: take the earlier delimiter
										childName = remainder.substring(0, Math.min(slashPos, bracketPos));
									}

									// Add the child path if it's valid and not already seen (case-insensitive)
									if (!childName.isEmpty()) {
										String childPath = prefix + childName;
										if (seenLowercasePaths.add(childPath.toLowerCase(Locale.ROOT))) {
											newEntries.add(childPath);
										}
									}
								}
							}
						}
					}
				} else {
					String path;
					if (existingEntry.equals("/")) {
						path = "/" + pathElement;
					} else {
						path = existingEntry + "/" + pathElement;
					}

					// Check whether path is listed in arrayPaths
					arrayLength = 0;
					for (int i = 0; i < arrayPaths.size(); i++) {
						if (path.equalsIgnoreCase(arrayPaths.get(i))) {
							arrayLength = arrayLengths.get(i);
							break;
						}
					}

					if (arrayLength > 0) {
						// So, path is an array
						// Then add each entry of the array to the newEntries list
						for (int i = 0; i < arrayLength; i++) {
							newEntries.add(path + "[" + i + "]");
						}
					} else {
						// This is not an array, simply add path to the newEntries list
						newEntries.add(path);
					}
				}
			}

			// Now, transfer newEntries to entries
			entries = newEntries;
		}

		return entries;
	}

	/**
	 * Append the rows of the entries
	 *
	 * @param entries The entries
	 * @param csvProperties The properties of each entry
	 * @param unitPath The path of the unit read by events that holds the entries, null for the map of the whole document
	 * @param rows Receives the rows
	 * @throws DefaultModeRequiredException when a property refers to a node above the unit
	 */
	private void appendRows(List<String> entries, String[] csvProperties, String unitPath, List<List<String>> rows)
		throws DefaultModeRequiredException {
		// And now, build the rows
		for (String entry : entries) {
			// Check that the entry actually exists (in case, the user has put an invalid entryKey)
			if (!map.containsKey(entry)) {
				continue;
			}

			// First, add the "ID" of the entry
			List<String> row = new ArrayList<>(csvProperties.length + 1);
			row.add(map.floorKey(entry));

			// If it's the root ("/"), replace it with "", so that future concatenation with the property name will work properly
			if (entry.equals("/")) {
				entry = "";
			}

			// Then add the value of each column (empty string for null)
			for (String property : csvProperties) {
				// Path of the property to get
				// If property is just ".", then it's the entryKey itself that we want,
				// like when the entry key is just a simple array of integers or strings
				String path;
				if (property.equals(".")) {
					path = entry;
				} else {
					path = entry + "/" + property;
				}

				// Process ../ (reference to the parent)
				while (path.contains("/../")) {
					int pos2 = path.indexOf("/../");
					int pos1 = path.lastIndexOf("/", pos2 - 1);
					// A unit read by events only holds its own nodes
					if (unitPath != null && pos1 < unitPath.length()) {
						throw new DefaultModeRequiredException();
					}
					path = path.substring(0, pos1) + path.substring(pos2 + 3);
				}

				// Get the value
				String value = map.get(path);
				if (value == null) {
					value = "";
				}

				// Append to the row
				row.add(value);
			}

			// New record!
			rows.add(row);
		}
	}

	/**
	 * Raised when a document must be processed as in the default mode
	 */
	private static final class DefaultModeRequiredException extends Exception {

		private static final long serialVersionUID = 1L;

		DefaultModeRequiredException() {
			super(null, null, false, false);
		}
	}

	/**
	 * Translates the source into rows in event parsing mode
	 *
	 * @param csvEntryKey The entry key (as specified)
	 * @param csvProperties The cleaned properties
	 * @param rows Receives the rows, unit after unit
	 * @throws DefaultModeRequiredException when the event parsing cannot give the exact result
	 */
	private void eventParsingRows(String csvEntryKey, String[] csvProperties, List<List<String>> rows)
		throws DefaultModeRequiredException {
		// Same entry key as the default mode
		String entryKey = csvEntryKey.isEmpty() ? "/" : csvEntryKey;
		if (!entryKey.startsWith("/")) {
			entryKey = "/" + entryKey;
		}
		String[] pathElementArray = entryKey.split("/");

		// The first element selects the value of the root object that is read by events
		int first = 0;
		while (first < pathElementArray.length && pathElementArray[first].isEmpty()) {
			first++;
		}
		if (first == pathElementArray.length) {
			throw new DefaultModeRequiredException();
		}
		String firstElement = pathElementArray[first];
		if ("*".equals(firstElement) || firstElement.indexOf('[') >= 0 || firstElement.indexOf(']') >= 0) {
			throw new DefaultModeRequiredException();
		}
		if ("\\*".equals(firstElement)) {
			firstElement = "*";
		}

		// What the units must keep, null to keep everything
		PathNode needed = neededPaths(pathElementArray, first + 1, csvProperties);

		JsonParser parser = JSON_PROVIDER.createParser(new StringReader(source));
		try {
			if (parser.next() != Event.START_OBJECT) {
				throw new DefaultModeRequiredException();
			}

			boolean found = false;
			Event event;
			while ((event = parser.next()) != Event.END_OBJECT) {
				String key = parser.getString();
				if (key.indexOf('/') >= 0 || key.indexOf('[') >= 0) {
					throw new DefaultModeRequiredException();
				}
				event = parser.next();
				if (!key.equalsIgnoreCase(firstElement)) {
					skipValue(parser, event);
					continue;
				}

				// The default mode merges the keys that differ only by case and keeps the last duplicate
				if (found) {
					throw new DefaultModeRequiredException();
				}
				found = true;

				String documentPath = "/" + key;
				String entryPath = "/" + firstElement;
				if (event == Event.START_ARRAY) {
					event = parser.next();
					if (event == Event.END_ARRAY) {
						// An empty array is its own unit, as in the default mode
						JFlat unit = new JFlat();
						unit.map.put(documentPath, "{array}");
						unit.arrayPaths.add(documentPath);
						unit.arrayLengths.add(0);
						unit.appendUnitRows(entryPath, entryPath, pathElementArray, first, csvProperties, rows);
						continue;
					}

					// One unit per element of the array
					int index = 0;
					while (event != Event.END_ARRAY) {
						JFlat unit = new JFlat();
						unit.flatten(parser, event, documentPath + "[" + index + "]", needed);
						// The parent array, for the wildcard that follows an array expansion
						unit.arrayPaths.add(documentPath);
						unit.arrayLengths.add(0);
						String unitEntry = entryPath + "[" + index + "]";
						unit.appendUnitRows(unitEntry, unitEntry, pathElementArray, first, csvProperties, rows);
						index++;
						event = parser.next();
					}
				} else {
					// Any other value is a single unit
					JFlat unit = new JFlat();
					unit.flatten(parser, event, documentPath, needed);
					unit.appendUnitRows(entryPath, entryPath, pathElementArray, first, csvProperties, rows);
				}
			}
		} finally {
			parser.close();
		}
	}

	/**
	 * Append the rows of a unit
	 *
	 * @param unitEntry The entry of the unit, as built from the entry key
	 * @param unitPath The path of the unit
	 * @param pathElementArray The elements of the entry key path
	 * @param first The index of the element that selected the unit
	 * @param csvProperties The cleaned properties
	 * @param rows Receives the rows
	 * @throws DefaultModeRequiredException when a property refers to a node above the unit
	 */
	private void appendUnitRows(
		String unitEntry,
		String unitPath,
		String[] pathElementArray,
		int first,
		String[] csvProperties,
		List<List<String>> rows
	) throws DefaultModeRequiredException {
		ArrayList<String> entries = new ArrayList<>();
		entries.add(unitEntry);
		entries = expandEntries(entries, pathElementArray, first + 1);
		appendRows(entries, csvProperties, unitPath, rows);
	}

	/**
	 * Skip the value that starts with the specified event
	 *
	 * @param parser The parser
	 * @param event The first event of the value
	 */
	private static void skipValue(JsonParser parser, Event event) {
		if (event == Event.START_OBJECT) {
			parser.skipObject();
		} else if (event == Event.START_ARRAY) {
			parser.skipArray();
		}
	}

	/**
	 * Node of the tree of the paths that a unit must keep, relative to the unit, case-insensitive, without array
	 * indexes: a node of the unit is kept when its path is a prefix of a needed path
	 */
	private static final class PathNode {

		private final Map<String, PathNode> children = new HashMap<>();
	}

	/**
	 * Build the tree of the paths that the units must keep for the entry key and the properties
	 *
	 * @param pathElementArray The elements of the entry key path
	 * @param start The index of the first element below the unit
	 * @param csvProperties The cleaned properties
	 * @return The root of the tree, or null when every node must be kept
	 */
	private static PathNode neededPaths(String[] pathElementArray, int start, String[] csvProperties) {
		StringBuilder entry = new StringBuilder();
		for (int e = start; e < pathElementArray.length; e++) {
			String pathElement = pathElementArray[e];
			if (pathElement.isEmpty()) {
				continue;
			}
			// A wildcard expands the children of the map: keep everything
			if ("*".equals(pathElement)) {
				return null;
			}
			entry.append('/').append("\\*".equals(pathElement) ? "*" : pathElement);
		}

		PathNode root = new PathNode();
		if (!addNeededPath(root, entry.toString())) {
			return null;
		}
		for (String property : csvProperties) {
			String path = property.equals(".") ? entry.toString() : entry + "/" + property;
			// Same resolution of ../ as for the rows; a reference above the unit is detected by appendRows()
			while (path.contains("/../")) {
				int pos2 = path.indexOf("/../");
				int pos1 = path.lastIndexOf("/", pos2 - 1);
				if (pos1 < 0) {
					return null;
				}
				path = path.substring(0, pos1) + path.substring(pos2 + 3);
			}
			if (!addNeededPath(root, path)) {
				return null;
			}
		}
		return root;
	}

	/**
	 * Add a path, relative to the unit, to the tree of the needed paths
	 *
	 * @param root The root of the tree
	 * @param path The path, starting with "/" (or empty for the unit itself)
	 * @return false when the path cannot be compared safely (non-ASCII characters)
	 */
	private static boolean addNeededPath(PathNode root, String path) {
		PathNode node = root;
		String[] segments = path.split("/", -1);
		// The first segment is the empty string before the leading "/"
		for (int s = 1; s < segments.length; s++) {
			String name = indexFree(segments[s]);
			if (name == null) {
				return false;
			}
			PathNode child = node.children.get(name);
			if (child == null) {
				child = new PathNode();
				node.children.put(name, child);
			}
			node = child;
		}
		return true;
	}

	/**
	 * Lower-cased path segment without its trailing array indexes
	 *
	 * @param segment The segment
	 * @return The normalized segment, null when it contains non-ASCII characters
	 */
	private static String indexFree(String segment) {
		for (int i = 0; i < segment.length(); i++) {
			if (segment.charAt(i) > 127) {
				return null;
			}
		}
		String name = segment;
		while (name.endsWith("]") && name.lastIndexOf('[') >= 0) {
			String index = name.substring(name.lastIndexOf('[') + 1, name.length() - 1);
			if (index.isEmpty() || !index.chars().allMatch(Character::isDigit)) {
				break;
			}
			name = name.substring(0, name.lastIndexOf('['));
		}
		return name.toLowerCase(Locale.ROOT);
	}

	/**
	 * Flatten the value that starts with the specified event into the map of this unit, as navigateTree() does
	 * for a value of a parsed document
	 *
	 * @param parser The parser, positioned on the first event of the value
	 * @param event The first event of the value
	 * @param path The path of the value
	 * @param needed The node of the needed paths that matches the value, null to keep everything
	 * @throws DefaultModeRequiredException when an object has a duplicate key
	 */
	private void flatten(JsonParser parser, Event event, String path, PathNode needed)
		throws DefaultModeRequiredException {
		switch (event) {
			case START_OBJECT:
				map.put(path, "{object}");
				Set<String> keys = new HashSet<>();
				Event child;
				while ((child = parser.next()) != Event.END_OBJECT) {
					String key = parser.getString();
					// The default mode keeps the last value of a duplicate key
					if (!keys.add(key)) {
						throw new DefaultModeRequiredException();
					}
					child = parser.next();
					PathNode childNeeded = null;
					if (needed != null) {
						// A key with a "/" or an index, or with non-ASCII characters, is kept entirely
						String name = key.indexOf('/') >= 0 || key.indexOf('[') >= 0 || key.indexOf(']') >= 0
							? null
							: indexFree(key);
						if (name != null) {
							childNeeded = needed.children.get(name);
							if (childNeeded == null) {
								skipValue(parser, child);
								continue;
							}
						}
					}
					flatten(parser, child, path + "/" + key, childNeeded);
				}
				break;
			case START_ARRAY:
				map.put(path, "{array}");
				int i = 0;
				Event element;
				while ((element = parser.next()) != Event.END_ARRAY) {
					// The elements of an array have the path of the array, without index
					flatten(parser, element, path + "[" + i + "]", needed);
					i++;
				}
				arrayPaths.add(path);
				arrayLengths.add(i);
				break;
			case VALUE_STRING:
				map.put(path, parser.getString());
				break;
			case VALUE_NUMBER:
				// Same JsonNumber, hence the same string, as in the parsed document
				map.put(path, parser.getValue().toString());
				break;
			case VALUE_TRUE:
				map.put(path, JsonValue.ValueType.TRUE.toString());
				break;
			case VALUE_FALSE:
				map.put(path, JsonValue.ValueType.FALSE.toString());
				break;
			case VALUE_NULL:
				map.put(path, JsonValue.ValueType.NULL.toString());
				break;
			default:
				break;
		}
	}
}
