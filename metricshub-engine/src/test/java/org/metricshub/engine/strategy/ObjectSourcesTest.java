package org.metricshub.engine.strategy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.KnownMonitorType.CONNECTOR;
import static org.metricshub.engine.common.helpers.KnownMonitorType.HOST;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.IS_ENDPOINT;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.MONITOR_ATTRIBUTE_ID;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.ICompositeSourceScriptExtension;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.extension.TestConfiguration;
import org.metricshub.engine.strategy.collect.CollectStrategy;
import org.metricshub.engine.strategy.collect.PrepareCollectStrategy;
import org.metricshub.engine.strategy.discovery.DiscoveryStrategy;
import org.metricshub.engine.strategy.simple.SimpleStrategy;
import org.metricshub.engine.strategy.source.SourceProcessor;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.NumberMetric;

/**
 * The sources that are objects (#1367), from the YAML of a connector to its monitors: <code>output: object</code>,
 * <code>toObject</code>, <code>toMap</code> (#1785), <code>forEach</code> (#1784), <code>forEachEntryOf</code> and
 * <code>translate()</code>. The connector is loaded and checked as the agent does.
 */
class ObjectSourcesTest {

	private static final String CONNECTOR_ID = "Objects";
	private static final String FAILURE = "failure";

	private static final String HEADER = """
		connector:
		  displayName: Objects
		  detection:
		    appliesTo: [ linux ]
		    criteria:
		    - type: deviceType
		      keep: [ linux ]
		translations:
		  Status:
		    Online: ok
		    warning: degraded
		    "true": ok
		    default: failed
		  Strict:
		    a: ok
		monitors:
		  disk:
		""";

	private static final String NODES = """
		{ "cluster": "C1", "nodes": [
		  { "id": "n1", "disks": [
		    { "sn": "d1", "state": "online", "size": 10.50, "spare": true, "tags": [ "x", "y" ] },
		    { "sn": "d2", "state": "WARNING", "size": 20, "spare": false } ] },
		  { "id": "n2", "disks": [ { "sn": "d3", "state": "gone", "size": null } ] },
		  { "id": "n3" } ] }
		""";

	@TempDir
	private Path directory;

	/**
	 * The answers by path of the request. A missing one is a failure.
	 */
	private final Map<String, String> answers = new HashMap<>();

	/**
	 * The requests, as "method url body"
	 */
	private final List<String> requests = Collections.synchronizedList(new ArrayList<>());

	private TelemetryManager telemetryManager;
	private ExtensionManager extensionManager;

	/**
	 * Loads the connector.
	 */
	private void load(final String body) throws IOException {
		Files.writeString(directory.resolve(CONNECTOR_ID + ".yaml"), HEADER + body.indent(4));
		final ConnectorStore store = new ConnectorStore(directory);
		assertNotNull(store.getStore().get(CONNECTOR_ID), "the connector must load");

		final IProtocolExtension extension = mock(IProtocolExtension.class);
		doReturn(true).when(extension).isValidConfiguration(any());
		doReturn(Set.of(HttpSource.class)).when(extension).getSupportedSources();
		doAnswer(invocation -> {
			final HttpSource http = invocation.getArgument(0);
			requests.add((http.getMethod() + " " + http.getUrl() + " " + http.getBody()).replace(" null", ""));
			final String answer = answers.get(http.getUrl());
			return answer == null ? SourceResult.failed("no answer") : SourceResult.ofText(answer);
		}).when(extension).processSource(any(), anyString(), any());
		extensionManager = ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build();

		final Monitor host = Monitor.builder().type(HOST.getKey()).isEndpoint(true).build();
		host.getAttributes().put(IS_ENDPOINT, "true");
		final Monitor connector = Monitor.builder().type(CONNECTOR.getKey()).build();
		connector.getAttributes().put(MONITOR_ATTRIBUTE_ID, CONNECTOR_ID);
		telemetryManager = TelemetryManager.builder()
			.monitors(
				new HashMap<>(
					Map.of(
						HOST.getKey(),
						new HashMap<>(Map.of("host", host)),
						CONNECTOR.getKey(),
						new HashMap<>(
							Map.of(AbstractStrategy.CONNECTOR_ID_FORMAT.formatted(CONNECTOR.getKey(), CONNECTOR_ID), connector)
						)
					)
				)
			)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId("h")
					.hostname("h")
					.hostType(DeviceKind.LINUX)
					.configurations(Map.of(TestConfiguration.class, TestConfiguration.builder().build()))
					.build()
			)
			.connectorStore(store)
			.strategyTime(1000L)
			.build();
		telemetryManager.getHostProperties().getConnectorNamespace(CONNECTOR_ID).setStatusOk(true);
	}

	private void simple() {
		simple(1000L);
	}

	private void simple(final long time) {
		telemetryManager.setStrategyTime(time);
		new PrepareCollectStrategy(telemetryManager, time, new ClientsExecutor(telemetryManager), extensionManager).run();
		SimpleStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(time)
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(extensionManager)
			.build()
			.run();
	}

	/**
	 * The attributes of the disks by id, without those the engine adds.
	 */
	private Map<String, Map<String, String>> disks() {
		final Map<String, Map<String, String>> disks = new TreeMap<>();
		final Map<String, Monitor> monitors = telemetryManager.findMonitorsByType("disk");
		if (monitors != null) {
			monitors.values().forEach(monitor -> {
				final Map<String, String> attributes = new TreeMap<>(monitor.getAttributes());
				attributes.keySet().removeIf(name -> name.startsWith("hw.parent") || name.startsWith("connector"));
				disks.put(attributes.remove("id"), attributes);
			});
		}
		return disks;
	}

	private Double metric(final String id, final String name) {
		return telemetryManager.findMonitorsByType("disk")
			.values()
			.stream()
			.filter(monitor -> id.equals(monitor.getAttributes().get("id")))
			.findFirst()
			.map(monitor -> monitor.getMetric(name, NumberMetric.class))
			.map(NumberMetric::getValue)
			.orElse(null);
	}

	@Test
	void mappingOfTheEntriesOfAnObject() throws IOException {
		load("""
			simple:
			  sources:
			    cluster:
			      type: http
			      url: /nodes
			      output: object
			  mapping:
			    forEachEntryOf: ${source::cluster}
			    entries: /nodes/disks
			    entryAs: disk
			    attributes:
			      id: = disk["sn"]
			      node: = parents[0]["id"]
			      cluster: = parents[1]["cluster"] "/" cluster["cluster"]
			      path: = entryPath
			      index: = entryKey
			      size: = disk["size"]
			      digits: = disk["size"] ""
			      tag: = disk["tags"][1]
			      tags: = length(disk["tags"])
			      missing: = disk["nope"] "-" disk["nope2"]["deep"]
			      spare: = disk["spare"]
			      legacy: constant
			    metrics:
			      hw.status{hw.type="disk"}: = translate("Status", disk["state"])
			      hw.size: = disk["size"] * 2
			""");
		answers.put("/nodes", NODES);
		simple();

		final Map<String, Map<String, String>> disks = disks();
		assertEquals(Set.of("d1", "d2", "d3"), disks.keySet());
		assertEquals(
			"{cluster=C1/C1, digits=10.50, index=0, legacy=constant, missing=-, node=n1, path=/nodes[0]/disks[0], " +
				"size=10.50, spare=1, tag=y, tags=2}",
			disks.get("d1").toString()
		);
		assertEquals("0", disks.get("d2").get("spare"));
		assertEquals("n2", disks.get("d3").get("node"));
		assertEquals("/nodes[1]/disks[0]", disks.get("d3").get("path"));
		// A number keeps the digits of the document, null is an empty text
		assertEquals("", disks.get("d3").getOrDefault("size", ""));
		assertEquals(21D, metric("d1", "hw.size"));
		assertNull(metric("d3", "hw.size"));
	}

	@Test
	void mappingWhereXmlAndScalars() throws IOException {
		load("""
			simple:
			  sources:
			    doc:
			      type: http
			      url: /xml
			      computes:
			      - type: toObject
			  mapping:
			    forEachEntryOf: ${source::doc}
			    entries: /aaa/outConfigs/psu
			    where: = entry["@presence"] != "missing"
			    attributes:
			      id: = entry["@dn"]
			      text: = entry["note"]
			""");
		answers.put(
			"/xml",
			"<aaa cookie='c'><outConfigs><psu dn='p1' presence='equipped'><note>n &amp; m</note></psu>" +
				"<psu dn='p2' presence='missing'/><psu dn='p3' presence='equipped'/></outConfigs></aaa>"
		);
		simple();
		assertEquals(Map.of("p1", Map.of("text", "n & m"), "p3", Map.of("text", "")), disks());

		// One element is one entry too
		answers.put("/xml", "<aaa><outConfigs><psu dn='p4' presence='equipped'/></outConfigs></aaa>");
		load(Files.readString(directory.resolve(CONNECTOR_ID + ".yaml")).substring(HEADER.length()).indent(-4));
		simple();
		assertEquals(Set.of("p4"), disks().keySet());
	}

	@Test
	void whereOnTheRowsOfATable() throws IOException {
		load("""
			simple:
			  sources:
			    rows:
			      type: static
			      value: [ [ "a", "1" ], [ "b", "0" ], [ "c", "" ], [ "d", "x" ] ]
			  mapping:
			    forEachRowOf: ${source::rows}
			    where: = $2
			    attributes:
			      id: $1
			""");
		simple();
		// As in an AWK "if": neither 0 nor the empty text
		assertEquals(Set.of("a", "d"), disks().keySet());
	}

	@Test
	void forEachOverAnObject() throws IOException {
		load("""
			simple:
			  sources:
			    nodes:
			      type: http
			      url: /nodes
			      output: object
			    details:
			      type: http
			      method: POST
			      url: /disk/${= disk["sn"]}?n=${= parents[0]["id"] "}"}
			      body: = "{\\"k\\":\\"" entryKey "\\"}"
			      output: object
			      continueOnFailure: true
			      forEach:
			        in: ${source::nodes}
			        entries: /nodes/disks
			        entryAs: disk
			        where: = disk["sn"] != "d3"
			        maxParallel: 3
			  mapping:
			    forEachEntryOf: ${source::details}
			    attributes:
			      id: = entry["entry"]["sn"]
			      model: = entry["value"]["model"]
			      fetched: = ("value" in entry) entry["parents"][0]["id"] entry["parents"][1]["cluster"]
			""");
		answers.put("/nodes", NODES);
		answers.put("/disk/d2?n=n1}", "{ \"model\": \"M2\" }");
		simple();
		// The entry whose request failed stays, without a value
		assertEquals(
			Map.of("d1", Map.of("model", "", "fetched", "0n1C1"), "d2", Map.of("model", "M2", "fetched", "1n1C1")),
			disks()
		);
		assertEquals(
			Set.of("GET /nodes", "POST /disk/d1?n=n1} {\"k\":\"0\"}", "POST /disk/d2?n=n1} {\"k\":\"1\"}"),
			new TreeSet<>(requests.stream().map(request -> request.replaceFirst("^null", "GET")).toList())
		);
	}

	@Test
	void forEachOverATable() throws IOException {
		load("""
			simple:
			  sources:
			    names:
			      type: static
			      value: [ [ "a", "1" ], [ "b", "2" ] ]
			    token:
			      type: http
			      url: /token
			    details:
			      type: http
			      url: /d/${= entry[0] "-" $2}/${source::token}
			      body: $1/$$2
			      forEach:
			        in: ${source::names}
			        concatMethod: list
			        computes:
			        - type: awk
			          script: |
			            { print entry[0] ";" $0 ";" entryKey }
			      computes:
			      - type: toTable
			        separators: ";"
			  mapping:
			    forEachRowOf: ${source::details}
			    attributes:
			      id: $1
			      text: $2
			      key: $3
			""");
		// A token that looks like an expression or a column is a text
		answers.put("/token", "${= 1 + 1}$1");
		answers.put("/d/a-1/${= 1 + 1}$1", "A");
		answers.put("/d/b-2/${= 1 + 1}$1", "B");
		simple();
		assertEquals(Map.of("a", Map.of("text", "A", "key", "0"), "b", Map.of("text", "B", "key", "1")), disks());
		assertEquals(List.of("$1/$$2", "$1/$$2"), requests.stream().skip(1).map(r -> r.split(" ")[5]).toList());
	}

	/**
	 * The value of an expression comes from the device: whatever it looks like, it is never replaced, and one that would
	 * become a macro of the configuration fails its entry.
	 */
	@Test
	void valuesAreNeverReferences() throws IOException {
		load("""
			simple:
			  sources:
			    secret:
			      type: static
			      value: [ hidden ]
			    names:
			      type: http
			      url: /names
			      output: object
			    details:
			      type: http
			      url: /d/${= entry["n"]}/${= entry["m"]}
			      continueOnFailure: true
			      output: object
			      forEach:
			        in: ${source::names}
			  mapping:
			    forEachEntryOf: ${source::details}
			    attributes:
			      id: = entry["entry"]["n"]
			      fetched: = entry["value"]["ok"]
			""");
		answers.put("/names", """
			[ { "n": "$1", "m": "$$" }, { "n": "%{PASSWORD}", "m": "x" }, { "n": "${source::secret}", "m": "x" },
			  { "n": "$", "m": "{x}" }, { "n": "50%", "m": "\\\\$0" } ]
			""");
		answers.put("/d/$1/$$", "{ \"ok\": \"yes\" }");
		answers.put("/d/$/{x}", "{ \"ok\": \"yes\" }");
		answers.put("/d/50%/\\$0", "{ \"ok\": \"yes\" }");
		simple();
		assertEquals(
			Map.of(
				"$1",
				Map.of("fetched", "yes"),
				"%{PASSWORD}",
				Map.of("fetched", ""),
				"${source::secret}",
				Map.of("fetched", ""),
				"$",
				Map.of("fetched", "yes"),
				"50%",
				Map.of("fetched", "yes")
			),
			disks()
		);
		assertTrue(requests.stream().noneMatch(request -> request.contains("PASSWORD") || request.contains("hidden")));
	}

	@Test
	void forEachStopsAtTheFirstFailure() throws IOException {
		load("""
			simple:
			  sources:
			    names:
			      type: static
			      value: [ [ "a" ], [ "b" ], [ "c" ] ]
			    details:
			      type: http
			      url: /d/${= entry[0]}
			      output: object
			      forEach:
			        in: ${source::names}
			  mapping:
			    forEachEntryOf: ${source::details}
			    attributes:
			      id: = entry["entry"][0]
			""");
		answers.put("/d/a", "{}");
		answers.put("/d/c", "{}");
		simple();
		assertEquals(Map.of(), disks());
		assertEquals(2, requests.size());

		// An answer that is not JSON fails too
		requests.clear();
		answers.put("/d/b", "{} trailing");
		simple();
		assertEquals(Map.of(), disks());

		answers.put("/d/b", "[ 1 ]");
		simple();
		assertEquals(Set.of("a", "b", "c"), disks().keySet());
	}

	@Test
	void mapsByKey() throws IOException {
		load("""
			simple:
			  sources:
			    rows:
			      type: static
			      value: [ [ "d1", "red" ], [ "d2", "blue" ] ]
			      computes:
			      - type: toMap
			        keyColumns: [ 1 ]
			    pairs:
			      type: static
			      value: [ [ "d1", "x", "10", "20" ], [ "d2", "y", "30", "40" ] ]
			      computes:
			      - type: toMap
			        keyColumns: [ 1, 2 ]
			    nodes:
			      type: http
			      url: /nodes
			      output: object
			    bySerial:
			      type: copy
			      from: ${source::nodes}
			      computes:
			      - type: toMap
			        entries: /nodes/disks
			        key: = entry["sn"]
			  mapping:
			    forEachEntryOf: ${source::bySerial}
			    entries: /*
			    attributes:
			      id: = entryKey
			      color: = rows[entryKey]
			      pair: = pairs[entryKey, "x"][3]
			      state: = bySerial[entryKey]["state"]
			""");
		answers.put("/nodes", NODES);
		simple();
		final Map<String, Map<String, String>> disks = disks();
		assertEquals(Set.of("d1", "d2", "d3"), disks.keySet());
		assertEquals("red", disks.get("d1").get("color"));
		assertEquals("20", disks.get("d1").get("pair"));
		assertEquals("", disks.get("d2").getOrDefault("pair", ""));
		assertEquals("WARNING", disks.get("d2").get("state"));
	}

	@Test
	void awkAndConversionsOfAnObject() throws IOException {
		load("""
			simple:
			  sources:
			    nodes:
			      type: http
			      url: /nodes
			      output: object
			    begin:
			      type: copy
			      from: ${source::nodes}
			      computes:
			      - type: awk
			        script: BEGIN { print input["cluster"] }
			    rule:
			      type: copy
			      from: ${source::nodes}
			      computes:
			      - type: awk
			        script: |
			          { for (i = 0; i < length(input["nodes"]); i++) print input["nodes"][i]["id"] }
			    numbers:
			      type: copy
			      from: ${source::nodes}
			      computes:
			      - type: awk
			        script: |
			          { s = input["nodes"][0]["disks"][0]["size"]; x = s ""; print s, x, s + 0, s "" }
			    json:
			      type: copy
			      from: ${source::nodes}
			      computes:
			      - type: toText
			    table:
			      type: copy
			      from: ${source::nodes}
			      computes:
			      - type: json2Table
			        entryKey: /nodes/disks
			        properties: [ sn ]
			  mapping:
			    forEachRowOf: ${source::table}
			    attributes:
			      id: $2
			      cluster: ${source::begin}
			      nodes: = gensub("\\n", ",", "g", rule)
			      json: = substr(json, 1, 24)
			      numbers: ${source::numbers}
			""");
		answers.put("/nodes", NODES);
		simple();
		assertEquals(Set.of("d1", "d2", "d3"), disks().keySet());
		assertEquals(
			Map.of(
				"cluster",
				"C1",
				"nodes",
				"n1,n2,n3",
				"json",
				"{\"cluster\":\"C1\",\"nodes\":",
				"numbers",
				"10.50 10.50 10.5 10.50"
			),
			disks().get("d1")
		);
	}

	@Test
	void missingTranslationHasNoValue() throws IOException {
		load("""
			simple:
			  sources:
			    nodes:
			      type: http
			      url: /nodes
			      output: object
			  mapping:
			    forEachEntryOf: ${source::nodes}
			    attributes:
			      id: = entry["id"]
			      strict: = translate("Strict", entry["s"])
			      yes: = translate("Status", entry["b"])
			      no: = translate("Status", !entry["b"])
			      unknown: = translate("Nope", entry["s"])
			""");
		answers.put("/nodes", "[ { \"id\": \"1\", \"s\": \"A\", \"b\": true }, { \"id\": \"2\", \"s\": \"b\" } ]");
		simple();
		assertEquals("ok", disks().get("1").get("strict"));
		assertEquals("ok", disks().get("1").get("yes"));
		assertEquals("failed", disks().get("1").get("no"));
		assertNull(disks().get("2").get("strict"));
		assertNull(disks().get("1").get("unknown"));
	}

	@Test
	void emptyAndInvalidDocumentsGiveNoMonitor() throws IOException {
		load("""
			simple:
			  sources:
			    nodes:
			      type: http
			      url: /nodes
			      output: object
			      continueOnFailure: true
			  mapping:
			    forEachEntryOf: ${source::nodes}
			    attributes:
			      id: = entry["id"] "x"
			""");
		for (final String document : new String[] { "", "  \n", "[]", "{}", "[ null ]", "{", "3", "<a", FAILURE }) {
			if (FAILURE.equals(document)) {
				answers.remove("/nodes");
			} else {
				answers.put("/nodes", document);
			}
			simple();
			assertEquals(Map.of(), disks(), document);
		}
	}

	/**
	 * A <code>discovery</code> and a <code>collect</code> of one instance: the first entry that the condition keeps.
	 */
	@Test
	void discoveryAndCollect() throws IOException {
		load("""
			discovery:
			  sources:
			    nodes:
			      type: http
			      url: /nodes
			      output: object
			  mapping:
			    forEachEntryOf: ${source::nodes}
			    entries: /nodes/disks
			    attributes:
			      id: = entry["sn"]
			collect:
			  type: monoInstance
			  sources:
			    nodes:
			      type: http
			      url: /nodes
			      output: object
			  mapping:
			    forEachEntryOf: ${source::nodes}
			    entries: /nodes/disks
			    where: = entry["state"] == "WARNING"
			    metrics:
			      hw.size: = entry["size"]
			""");
		answers.put("/nodes", NODES);
		DiscoveryStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(1000L)
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(extensionManager)
			.build()
			.run();
		assertEquals(Set.of("d1", "d2", "d3"), disks().keySet());
		CollectStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(1000L)
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(extensionManager)
			.build()
			.run();
		assertEquals(20D, metric("d1", "hw.size"));
		assertEquals(20D, metric("d3", "hw.size"));
		assertFalse(requests.isEmpty());
	}

	/**
	 * A script that sums the members of a map, and a mapping that reads its table by key: with two columns, the map gives
	 * the second one, not the row.
	 */
	@Test
	void sumOfAMap() throws IOException {
		load("""
			simple:
			  sources:
			    doc:
			      type: http
			      url: /doc
			      output: object
			      computes:
			      - type: toMap
			        entries: /r/*
			        key: = entry["@dn"]
			    sums:
			      type: copy
			      from: ${source::doc}
			      computes:
			      - type: awk
			        output: table
			        script: |
			          BEGIN {
			            for (dn in input) {
			              if (dn ~ /^p/ && input[dn]["@v"] ~ /^[0-9]/) {
			                split(dn, path, "/")
			                sum[path[1] "/" path[2]] += input[dn]["@v"]
			              }
			            }
			            for (id in sum) print id, sum[id]
			          }
			      - type: toMap
			        keyColumns: [ 1 ]
			  mapping:
			    forEachEntryOf: ${source::doc}
			    entries: /*
			    where: = entry["@dn"] ~ /^e/
			    attributes:
			      id: = entry["@dn"]
			      direct: = sums["p/1"]
			      sum: '= (entry["@dn"] "/x" in doc) ? "no" : sums[entry["@p"]]'
			""");
		answers.put(
			"/doc",
			"<r><a dn='p/1/a' v='1.5'/><a dn='p/1/b' v='2'/><a dn='p/1/c' v='n/a'/><b dn='e1' p='p/1'/></r>"
		);
		simple();
		assertEquals(Map.of("e1", Map.of("direct", "3.5", "sum", "3.5")), disks());
	}

	/**
	 * A list that holds texts, numbers and objects: each one is an entry, and none stops the others.
	 */
	@Test
	void entriesOfEveryKind() throws IOException {
		final String mapping = """
			simple:
			  sources:
			    doc:
			      type: http
			      url: /doc
			      output: object
			    answers:
			      type: http
			      url: /d/${= entry}
			      output: object
			      forEach:
			        in: ${source::doc}
			        entries: /tags
			        where: = !isarray(entry)
			      computes:
			      - type: toMap
			        key: = entry["entry"]
			  mapping:
			    forEachEntryOf: ${source::doc}
			    entries: /tags
			    attributes:
			      id: = entryKey
			      length: = length(entry)
			      member: = entry["id"]
			      kind: = isarray(entry)
			""";
		answers.put("/doc", "{ \"tags\": [ \"a\", { \"id\": \"b\" }, \"cd\", 7 ] }");
		for (final String request : List.of("a", "cd", "7")) {
			answers.put("/d/" + request, "{}");
		}
		load(mapping);
		simple();
		assertEquals(Set.of("GET /doc", "GET /d/a", "GET /d/cd", "GET /d/7"), sent());
		final Map<String, Map<String, String>> disks = disks();
		assertEquals(Set.of("0", "1", "2", "3"), disks.keySet());
		assertEquals(Map.of("length", "1", "member", "", "kind", "0"), disks.get("0"));
		assertEquals(Map.of("length", "1", "member", "b", "kind", "1"), disks.get("1"));
		assertEquals(Map.of("length", "2", "member", "", "kind", "0"), disks.get("2"));
		assertEquals(Map.of("length", "1", "member", "", "kind", "0"), disks.get("3"));

		// The usual condition
		load(mapping + "    where: = isarray(entry)\n");
		simple();
		assertEquals(Set.of("1"), disks().keySet());
	}

	private Set<String> sent() {
		return new TreeSet<>(requests.stream().map(request -> request.replaceFirst("^null", "GET")).toList());
	}

	/**
	 * Reading a missing member creates it in AWK: the next values must not see it, and the parents stay right from one
	 * entry to the next.
	 */
	@Test
	void valuesDoNotDependOnTheirOrder() throws IOException {
		load("""
			simple:
			  sources:
			    nodes:
			      type: http
			      url: /nodes
			      output: object
			  mapping:
			    forEachEntryOf: ${source::nodes}
			    entries: /nodes/disks
			    attributes:
			      a: = entry["value"]["model"] parents[0]["nope"]
			      b: = ("value" in entry) ("nope" in parents[0]) length(parents)
			      id: = entry["sn"]
			      node: = parents[0]["id"] parents[1]["cluster"]
			""");
		answers.put("/nodes", NODES);
		simple();
		final Map<String, Map<String, String>> disks = disks();
		for (final String id : List.of("d1", "d2", "d3")) {
			assertEquals("002", disks.get(id).get("b"), id);
			assertEquals("d3".equals(id) ? "n2C1" : "n1C1", disks.get(id).get("node"));
		}
	}

	/**
	 * XML: one element reads as several, and an empty element as the element without children that it is.
	 */
	@Test
	void xmlElements() throws IOException {
		load("""
			simple:
			  sources:
			    doc:
			      type: http
			      url: /doc
			      output: object
			    ips:
			      type: copy
			      from: ${source::doc}
			      computes:
			      - type: toMap
			        entries: /r/ip
			        key: = entry
			  mapping:
			    forEachEntryOf: ${source::doc}
			    entries: /r/disk
			    where: = entry["s"]["state"] != "Absent"
			    attributes:
			      id: = entry["@n"]
			      ips: = length(ips)
			""");
		answers.put(
			"/doc",
			"<r><ip>1.1.1.1</ip><disk n='1'><s/></disk><disk n='2'><s><state>OK</state></s></disk><disk n='3'/><disk/>" +
				"<disk n='4'><s><state>Absent</state></s></disk><disk>text</disk></r>"
		);
		simple();
		// The disk without attribute and the text have no id
		assertEquals(Map.of("1", Map.of("ips", "1"), "2", Map.of("ips", "1"), "3", Map.of("ips", "1")), disks());
	}

	/**
	 * What an expression of a request reads and is not there fails the entry, rather than sends another request.
	 */
	@Test
	void missingMembersAndTypesInRequests() throws IOException {
		load(
			"""
				simple:
				  sources:
				    doc:
				      type: http
				      url: /doc
				      output: object
				    answers:
				      type: http
				      url: /d/${= esc("url", entry["id"])}/${= entry["v"]}/${= entry["b"]}-${= esc("json", entry["b"])}${= "-" esc("url", entry["v"]) "-" join(",", entry["v"])}-${= "" esc("json", entry["b"])}${= entry["nope"] ""}
				      output: object
				      continueOnFailure: true
				      forEach:
				        in: ${source::doc}
				  mapping:
				    forEachEntryOf: ${source::answers}
				    where: = "value" in entry
				    attributes:
				      id: = entry["entry"]["id"]
				"""
		);
		answers.put("/doc", """
			[ { "id": "a b", "v": 7.10, "b": true }, { "id": "c", "b": false }, { "id": "d", "v": null, "b": false } ]
			""");
		answers.put("/d/a+b/7.10/true-true-7.10-7.10-true", "{}");
		answers.put("/d/a%20b/7.10/true-true-7.10-7.10-true", "{}");
		simple();
		assertEquals(Set.of("a b"), disks().keySet());
		assertEquals(2, requests.size());
	}

	/**
	 * A source that an expression reads by its name runs before, wherever it is declared.
	 */
	@Test
	void expressionsOrderTheSources() throws IOException {
		load("""
			simple:
			  sources:
			    answers:
			      type: http
			      url: /d/${= byId[entry["id"]]["v"]}
			      output: object
			      forEach:
			        in: ${source::doc}
			    byId:
			      type: copy
			      from: ${source::nodes}
			      computes:
			      - type: toMap
			        key: = prefix entry["id"]
			    nodes:
			      type: copy
			      from: ${source::doc}
			    prefix:
			      type: copy
			      from: ${source::empty}
			    empty:
			      type: http
			      url: /empty
			    doc:
			      type: http
			      url: /doc
			      output: object
			  mapping:
			    forEachEntryOf: ${source::answers}
			    attributes:
			      id: = entry["entry"]["id"]
			""");
		answers.put("/empty", "");
		answers.put("/doc", "[ { \"id\": 1.0, \"v\": \"A\" }, { \"id\": true, \"v\": \"B\" } ]");
		answers.put("/d/A", "{}");
		answers.put("/d/B", "{}");
		simple();
		assertEquals(Set.of("1.0", "1"), disks().keySet());
	}

	/**
	 * A text around the answers may hold a macro, which nothing replaces; a wrong entry never stops the others.
	 */
	@Test
	void concatenationOfAnyValue() throws IOException {
		load("""
			simple:
			  sources:
			    doc:
			      type: static
			      value: [ [ "50%{x}" ], [ "b" ] ]
			    answers:
			      type: http
			      url: /d
			      forEach:
			        in: ${source::doc}
			        maxParallel: 2
			        concatMethod:
			          concatStart: '${= entry[0]};'
			          concatEnd: "\\n"
			      computes:
			      - type: toTable
			  mapping:
			    forEachRowOf: ${source::answers}
			    attributes:
			      id: $1
			      text: $2
			""");
		answers.put("/d", "x");
		simple();
		assertEquals(Map.of("50%{x}", Map.of("text", "x"), "b", Map.of("text", "x")), disks());
	}

	/**
	 * A condition that has no value is not a false one: no monitor is removed.
	 */
	@Test
	void aConditionWithoutValueRemovesNoMonitor() throws IOException {
		load("""
			simple:
			  sources:
			    doc:
			      type: http
			      url: /doc
			      output: object
			  mapping:
			    forEachEntryOf: ${source::doc}
			    where: = entry["s"] * 1 > 1
			    attributes:
			      id: = entry["id"]
			""");
		answers.put("/doc", "[ { \"id\": 1, \"s\": 2 }, { \"id\": 2, \"s\": 2 }, { \"id\": 3, \"s\": 2 } ]");
		simple();
		assertEquals(Set.of("1", "2", "3"), disks().keySet());
		answers.put("/doc", "[ { \"id\": 1, \"s\": 2 }, { \"id\": 2, \"s\": \"?\" }, { \"id\": 3, \"s\": 1 } ]");
		simple(2000L);
		assertEquals(Set.of("1", "2", "3"), disks().keySet());
		answers.put("/doc", "[ { \"id\": 1, \"s\": 2 }, { \"id\": 2, \"s\": 1 }, { \"id\": 3, \"s\": 1 } ]");
		simple(3000L);
		assertEquals(Set.of("1"), disks().keySet());
	}

	/**
	 * A blank body and the error page of a busy device are not an answer: the monitors stay.
	 */
	@Test
	void anAnswerThatIsNoDocumentRemovesNoMonitor() throws IOException {
		load("""
			simple:
			  sources:
			    nodes:
			      type: http
			      url: /doc
			      output: object
			      continueOnFailure: true
			  mapping:
			    forEachEntryOf: ${source::nodes}
			    attributes:
			      id: = entry["id"]
			""");
		answers.put("/doc", "[ { \"id\": 1 }, { \"id\": 2 } ]");
		long time = 1000L;
		simple(time);
		for (final String body : List.of("", " \n", "<html><body>Busy</body></html>")) {
			answers.put("/doc", body);
			time += 1000L;
			simple(time);
			assertEquals(Set.of("1", "2"), disks().keySet(), body);
		}
		answers.put("/doc", "[ { \"id\": 2 } ]");
		simple(time + 1000L);
		assertEquals(Set.of("2"), disks().keySet());
	}

	/**
	 * A script that fails on an object does not hand it to the next compute, and an object that failed gives no row.
	 */
	@Test
	void computesOfAFailedObject() throws IOException {
		load("""
			simple:
			  sources:
			    doc:
			      type: http
			      url: /doc
			      output: object
			      continueOnFailure: true
			    script:
			      type: copy
			      from: ${source::doc}
			      continueOnFailure: true
			      computes:
			      - type: awk
			        script: BEGIN { for (i in input["r"]) print input["r"][i]["id"] }
			      - type: toTable
			    rows:
			      type: copy
			      from: ${source::doc}
			      continueOnFailure: true
			      computes:
			      - type: json2Table
			        entryKey: /
			        properties: [ id ]
			    both:
			      type: tableUnion
			      tables: [ "${source::script}", "${source::rows}" ]
			  mapping:
			    forEachRowOf: ${source::script}
			    attributes:
			      id: $1
			      rows: = length(rows)
			""");
		answers.put("/doc", "{ \"r\": [ \"secret;a\" ] }");
		simple();
		assertEquals(Map.of(), disks());
		answers.put("/doc", "{ \"r\": [ { \"id\": \"1\" } ] }");
		simple();
		assertEquals(Map.of("1", Map.of("rows", "1")), disks());
	}

	/**
	 * The script of an awk source reads the entry by its name.
	 */
	@Test
	void awkSourceOfAnEntry() throws IOException {
		load("""
			simple:
			  sources:
			    doc:
			      type: http
			      url: /doc
			      output: object
			    lines:
			      type: awk
			      output: table
			      script: BEGIN { print disk["id"] ";" entryKey }
			      forEach:
			        in: ${source::doc}
			        entryAs: disk
			  mapping:
			    forEachRowOf: ${source::lines}
			    attributes:
			      id: $1
			""");
		answers.put("/doc", "[ { \"id\": \"a\" }, { \"id\": \"b\" } ]");
		final List<Object> read = Collections.synchronizedList(new ArrayList<>());
		final ICompositeSourceScriptExtension scripts = mock(ICompositeSourceScriptExtension.class);
		doReturn(true).when(scripts).isValidSource(any());
		doAnswer(invocation -> {
			final Map<String, Object> names = ((SourceProcessor) invocation.getArgument(3)).getNamedSources();
			read.add(
				((Map<?, ?>) names.get("disk")).get("id") + "/" + names.get("entryKey") + "/" + names.containsKey("doc")
			);
			return SourceResult.empty();
		}).when(scripts).processSource(any(), anyString(), any(), any());
		extensionManager.setCompositeSourceScriptExtensions(List.of(scripts));
		simple();
		assertEquals(List.of("a/0/true", "b/1/true"), read);
	}

	/**
	 * When no entry answers, the source is run again, as when a request fails.
	 */
	@Test
	void retryWhenNoEntryAnswers() throws IOException {
		load("""
			simple:
			  sources:
			    doc:
			      type: static
			      value: [ [ a ], [ b ] ]
			    answers:
			      type: http
			      url: /d/${= entry[0]}
			      output: object
			      continueOnFailure: true
			      forEach:
			        in: ${source::doc}
			  mapping:
			    forEachEntryOf: ${source::answers}
			    attributes:
			      id: = entry["entry"][0]
			""");
		telemetryManager.getHostConfiguration().setRetryDelay(0);
		answers.put("/d/a", "{}");
		simple();
		assertEquals(2, requests.size());
		answers.clear();
		simple(2000L);
		assertEquals(6, requests.size());
		assertEquals(Set.of("a", "b"), disks().keySet());
	}

	/**
	 * What an expression changes, or creates when it reads a missing member, is not there for the next one.
	 */
	@Test
	void whatAnExpressionChangesIsNotKept() throws IOException {
		load("""
			simple:
			  sources:
			    doc:
			      type: http
			      url: /doc
			      output: object
			  mapping:
			    forEachEntryOf: ${source::doc}
			    entries: /nodes/disks
			    attributes:
			      id: = entry["id"]
			      a: '= sub(/^[^-]*-/, "", parents[0]["id"]) ? parents[0]["id"] : ""'
			      b: = (parents[1]["r"] = parents[1]["r"] "+")
			      c: = sub(/^/, "x", entry["id"]) entry["id"]
			      d: = entry["id"] " in " parents[0]["id"] parents[0]["no"] parents[1]["r"]
			      e: '= ("no" in parents[0]) ("id" in parents[0]) ("no" in parents[1]) length(parents)'
			      f: '= parents[1]["no"] (("no" in parents[1]) ? "read" : "")'
			      g: = length(parents[1])
			      h: = parents[2]["id"] parents[3]["id"]
			      i: = length(parents) ("id" in parents[2])
			      i2: = entry["nope"]
			      j: '= (entry["id"] ~  /[/"]/ || ("nope" in entry) ? "has" : "no")'
			      j2: = entry["nope"]
			      k: = asorti(entry)
			""");
		answers.put("/doc", """
			{ "r": "R", "nodes": [ { "id": "a-b-c", "disks": [ { "id": 1 }, { "id": 2 } ] },
			  { "id": "x-y", "disks": [ { "id": 3 } ] } ] }""");
		simple();
		final Map<String, Map<String, String>> disks = disks();
		assertEquals(Set.of("1", "2", "3"), disks.keySet());
		disks.forEach((id, disk) -> {
			final String node = "3".equals(id) ? "x-y" : "a-b-c";
			assertEquals(node.substring(2), disk.get("a"), id);
			assertEquals("R+", disk.get("b"), id);
			assertEquals("1x" + id, disk.get("c"), id);
			assertEquals(id + " in " + node + "R", disk.get("d"), id);
			assertEquals("0102", disk.get("e"), id);
			assertEquals("1", disk.get("g"), id);
			assertEquals("20", disk.get("i"), id);
			assertEquals("no", disk.get("j"), id);
			assertEquals("1", disk.get("k"), id);
		});
	}

	/**
	 * A prepare script that reads the source that the entry hides, in a list of maps and texts.
	 */
	@Test
	void prepareReadsTheSourceThatTheEntryHides() throws IOException {
		load("""
			simple:
			  sources:
			    disk:
			      type: http
			      url: /doc
			      output: object
			  mapping:
			    forEachEntryOf: ${source::disk}
			    entryAs: disk
			    where: = isarray(disk)
			    prepare:
			      persistent: true
			      script: 'BEGIN { polls++; n = polls ":" length(disk) }'
			    attributes:
			      id: = disk["id"]
			      n: = n
			""");
		answers.put("/doc", "[ { \"id\": 1 }, \"t\", { \"id\": 2 }, { \"id\": 3 } ]");
		simple();
		assertEquals(Map.of("1", Map.of("n", "1:4"), "2", Map.of("n", "1:4"), "3", Map.of("n", "1:4")), disks());
		// The source of the last poll is not kept with the state of the script
		answers.put("/doc", "[ { \"id\": 1 } ]");
		simple(2000L);
		assertEquals("2:1", disks().get("1").get("n"));
	}

	/**
	 * Every request fails at every poll: as for a table, nothing is retried once a poll gave nothing.
	 */
	@Test
	void noRetryForever() throws IOException {
		load("""
			simple:
			  sources:
			    doc:
			      type: static
			      value: [ [ a ], [ b ] ]
			    each:
			      type: http
			      url: /d/${= $1}
			      output: object
			      continueOnFailure: true
			      forEach:
			        in: ${source::doc}
			  mapping:
			    forEachEntryOf: ${source::each}
			    attributes:
			      id: = entry["value"]["id"]
			""");
		for (int poll = 1; poll < 4; poll++) {
			requests.clear();
			simple(1000L * poll);
			assertEquals(2, requests.size(), "poll " + poll);
		}
		answers.put("/d/a", "{ \"id\": 1 }");
		simple(5000L);
		answers.remove("/d/a");
		requests.clear();
		simple(6000L);
		assertEquals(4, requests.size());
		assertEquals(Set.of("1"), disks().keySet());
	}
}
