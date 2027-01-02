package org.metricshub.engine.connector.update;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.connector.deserializer.ConnectorDeserializer;
import org.metricshub.engine.connector.deserializer.PostDeserializeHelper;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.ContentTypeFinding;
import org.metricshub.engine.connector.model.IntermediateConnector;
import org.metricshub.engine.connector.model.RawConnector;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.common.EntryConcatMethod;
import org.metricshub.engine.connector.model.common.ExecuteForEachEntryOf;
import org.metricshub.engine.connector.model.monitor.MonitorJob;
import org.metricshub.engine.connector.model.monitor.SimpleMonitorJob;
import org.metricshub.engine.connector.model.monitor.task.Mapping;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.parser.ConnectorParser;

/**
 * The load-time content-type check: one connector per rule, loaded as the agent loads it (parser, update chain,
 * check), and a compliant connector without finding.
 */
class ContentTypeCheckTest {

	private static final String HEADER = """
		connector:
		  displayName: Test
		  detection:
		    appliesTo: [ linux ]
		    criteria:
		    - type: deviceType
		      keep: [ linux ]
		""";

	private static final String THING = "${source::monitors.thing.simple.sources.";

	@TempDir
	Path directory;

	/**
	 * The findings of a connector made of the header and the given body, parsed and updated as the agent does. The
	 * agent loads the connector only when there is none.
	 */
	private List<ContentTypeFinding> findings(final String body) throws IOException {
		final List<ContentTypeFinding> findings = ContentTypeCheck.check(parse(body), "Test");
		findings.forEach(finding -> assertEquals("Test", finding.connectorId()));
		assertEquals(
			findings.isEmpty(),
			new ConnectorStore(directory).getStore().containsKey("Test"),
			"the connector loads only without finding: " + findings
		);
		return findings;
	}

	/**
	 * A connector made of the header and the given body, parsed and updated as the agent does, not checked.
	 */
	private Connector parse(final String body) throws IOException {
		final Path file = directory.resolve("Test.yaml");
		Files.writeString(file, HEADER + body);
		final RawConnector raw = ConnectorParser.withNodeProcessorAndUpdateChain(directory).parseRaw(file.toFile());
		final ConnectorDeserializer deserializer = new ConnectorDeserializer(JsonHelper.buildYamlMapper());
		PostDeserializeHelper.addPostDeserializeSupport(deserializer.getMapper());
		final Connector connector = deserializer.deserialize(new IntermediateConnector("Test", raw).getConnectorNode());
		ConnectorParser.createUpdateChain().update(connector);
		return connector;
	}

	/**
	 * The findings as "RULE location" lines.
	 */
	private static Set<String> lines(final List<ContentTypeFinding> findings) {
		return findings.stream().map(finding -> finding.rule() + " " + finding.location()).collect(Collectors.toSet());
	}

	@Test
	void textFeedsTable() throws IOException {
		final List<ContentTypeFinding> findings = findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        text:
			          type: commandLine
			          commandLine: echo
			        table:
			          type: snmpTable
			          oid: 1.3
			          selectColumns: [ 1, 2 ]
			        computed:
			          type: commandLine
			          commandLine: echo
			          computes:
			          - type: keepColumns
			            columnNumbers: [ 1 ]
			        joined:
			          type: tableJoin
			          leftTable: ${source::text}
			          rightTable: ${source::table}
			          leftKeyColumn: 1
			          rightKeyColumn: 1
			      mapping:
			        source: ${source::text}
			        attributes:
			          id: $1
			tools:
			  list:
			    description: Lists
			    sources:
			      out:
			        type: commandLine
			        commandLine: echo
			    result:
			      source: ${source::out}
			      columns: [ a ]
			""");
		assertEquals(
			Set.of(
				"TEXT_FEEDS_TABLE keepColumns #0",
				"TEXT_FEEDS_TABLE leftTable -> " + THING + "text}",
				"TEXT_FEEDS_TABLE monitors.thing.simple.mapping",
				"TEXT_FEEDS_TABLE tools.list.result"
			),
			lines(findings)
		);
		final ContentTypeFinding compute = findings.stream()
			.filter(finding -> finding.location().equals("keepColumns #0"))
			.findFirst()
			.orElseThrow();
		assertEquals(THING + "computed}", compute.sourceKey());
		assertEquals("TABLE", compute.expected());
		assertEquals("TEXT", compute.actual());
		assertEquals("write a toTable, or output: table on an awk or snmpGet source", compute.hint());
	}

	/**
	 * An <code>snmpGet</code> source returns a text by default (#1615): read as the source of a mapping, it is a finding
	 * whose hint names <code>output: table</code> and the simple mapping; with <code>output: table</code>, it is not.
	 */
	@Test
	void snmpGetIsATextUnlessOutputTable() throws IOException {
		final String connector = """
			monitors:
			  thing:
			    simple:
			      sources:
			        value:
			          type: snmpGet
			          oid: 1.3.6.1.4.1.99999.1.0
			          %s
			      mapping:
			        source: ${source::value}
			        attributes:
			          id: $1
			""";
		final List<ContentTypeFinding> findings = findings(connector.formatted(""));
		assertEquals(Set.of("TEXT_FEEDS_TABLE monitors.thing.simple.mapping"), lines(findings));
		assertEquals(
			"write a toTable, output: table on an awk or snmpGet source, or neither forEachRowOf nor source",
			findings.get(0).hint()
		);

		assertEquals(List.of(), findings(connector.formatted("output: table")));
	}

	@Test
	void tableUnionOfTextsIsOneFinding() throws IOException {
		final List<ContentTypeFinding> findings = findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        a:
			          type: commandLine
			          commandLine: echo a
			        b:
			          type: commandLine
			          commandLine: echo b
			        union:
			          type: tableUnion
			          tables: [ "${source::a}", "${source::b}" ]
			          computes:
			          - type: awk
			            script: "{ print $1 }"
			            output: table
			      mapping:
			        source: ${source::union}
			        attributes:
			          id: $1
			""");
		assertEquals(Set.of("TABLE_UNION_OF_TEXTS tables"), lines(findings));
		assertEquals(1, findings.size());
		assertEquals(THING + "union}", findings.get(0).sourceKey());
	}

	@Test
	void mixedUnion() throws IOException {
		assertEquals(Set.of("MIXED_UNION tables", "TEXT_FEEDS_TABLE tables[0] -> " + THING + "text}"), lines(findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        text:
			          type: commandLine
			          commandLine: echo
			          computes:
			          - type: awk
			            script: "{ print $1 }"
			        table:
			          type: snmpTable
			          oid: 1.3
			          selectColumns: [ 1, 2 ]
			        union:
			          type: tableUnion
			          tables: [ "${source::text}", "${source::table}" ]
			      mapping:
			        source: ${source::union}
			        attributes:
			          id: $1
			""")));
	}

	@Test
	void tableFeedsText() throws IOException {
		assertEquals(
			Set.of("TABLE_FEEDS_TEXT json2Table #0", "TABLE_FEEDS_TEXT texts[0] -> " + THING + "table}"),
			lines(findings("""
				monitors:
				  thing:
				    simple:
				      sources:
				        table:
				          type: snmpTable
				          oid: 1.3
				          selectColumns: [ 1, 2 ]
				        parsed:
				          type: snmpTable
				          oid: 1.4
				          selectColumns: [ 1 ]
				          computes:
				          - type: json2Table
				        texts:
				          type: textUnion
				          texts: [ "${source::table}" ]
				          computes:
				          - type: awk
				            script: "{ print $1 }"
				            output: table
				      mapping:
				        source: ${source::texts}
				        attributes:
				          id: $1
				"""))
		);
	}

	/**
	 * <code>append</code>, <code>prepend</code>, <code>replace</code> and <code>substring</code> work on what they are
	 * fed: a <code>column</code> on a text and a missing <code>column</code> on a table are reported (#1577).
	 */
	@Test
	void computeWithOrWithoutColumn() throws IOException {
		assertEquals(
			// The four computes of "text" give no finding, and leave a text, which the mapping cannot read
			Set.of(
				"NO_COLUMN_ON_TABLE prepend #0",
				"COLUMN_ON_TEXT append #0",
				"TEXT_FEEDS_TABLE monitors.thing.simple.mapping"
			),
			lines(findings("""
				monitors:
				  thing:
				    simple:
				      sources:
				        text:
				          type: http
				          url: /
				          computes:
				          - type: prepend
				            value: "Bearer "
				          - type: append
				            value: x
				          - type: replace
				            existingValue: a
				            newValue: b
				          - type: substring
				            start: 1
				            length: 2
				        noColumnOnTable:
				          type: snmpTable
				          oid: 1.3
				          selectColumns: [ 1 ]
				          computes:
				          - type: prepend
				            value: x
				        columnOnText:
				          type: http
				          url: /
				          computes:
				          - type: append
				            column: 1
				            value: x
				      mapping:
				        source: ${source::text}
				        attributes:
				          id: $1
				"""))
		);
	}

	@Test
	void stringLiteralRows() throws IOException {
		assertEquals(Set.of("STRING_LITERAL_ROWS tables[0]", "STRING_LITERAL_ROWS rightTable"), lines(findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        table:
			          type: snmpTable
			          oid: 1.3
			          selectColumns: [ 1, 2 ]
			        union:
			          type: tableUnion
			          tables:
			          - "a;b;"
			          - [ [ c, d ] ]
			          - ${source::table}
			        joined:
			          type: tableJoin
			          leftTable: ${source::union}
			          rightTable: "a;x;"
			          leftKeyColumn: 1
			          rightKeyColumn: 1
			        literalJoin:
			          type: tableJoin
			          leftTable: [ [ a, b ] ]
			          rightTable: ${source::joined}
			          leftKeyColumn: 1
			          rightKeyColumn: 1
			      mapping:
			        source: ${source::literalJoin}
			        attributes:
			          id: $1
			""")));
	}

	@Test
	void notAReference() throws IOException {
		final List<ContentTypeFinding> findings = findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        copied:
			          type: copy
			          from: a;b;c
			        each:
			          type: http
			          method: get
			          path: /$1
			          executeForEachEntryOf:
			            source: a;b;c
			            concatMethod: list
			        query:
			          type: internalDbQuery
			          tables:
			          - source: a;b;c
			            alias: T1
			            columns:
			            - name: COL1
			              number: 1
			              type: VARCHAR(255)
			          query: SELECT COL1 FROM T1
			      mapping:
			        source: a;b;c
			        attributes:
			          id: $1
			tools:
			  show:
			    description: Shows a row.
			    sources:
			      row:
			        type: static
			        value: [ a, b, c ]
			    result:
			      source: a;b;c
			""");
		assertEquals(
			Set.of(
				"NOT_A_REFERENCE from",
				"NOT_A_REFERENCE executeForEachEntryOf",
				"NOT_A_REFERENCE tables[0]",
				"NOT_A_REFERENCE monitors.thing.simple.mapping.source",
				"NOT_A_REFERENCE tools.show.result.source"
			),
			lines(findings)
		);
		// A finding never holds a value of the connector
		findings.forEach(finding -> assertFalse(finding.toString().contains("a;b;c"), finding.toString()));
	}

	/**
	 * A field that must be a source reference holds exactly one, the whole value: a reference among other text is a
	 * literal (#1639).
	 */
	@Test
	void aValueThatOnlyHoldsAReferenceIsNotAReference() throws IOException {
		assertEquals(
			Set.of(
				"STRING_LITERAL_ROWS tables[0]",
				"STRING_LITERAL_ROWS tables[1]",
				"STRING_LITERAL_ROWS leftTable",
				"STRING_LITERAL_ROWS rightTable",
				"NOT_A_REFERENCE from",
				"NOT_A_REFERENCE executeForEachEntryOf",
				"NOT_A_REFERENCE tables[0]",
				"NOT_A_REFERENCE monitors.thing.simple.mapping.source",
				"NOT_A_REFERENCE tools.show.result.source"
			),
			lines(findings("""
				monitors:
				  thing:
				    simple:
				      sources:
				        raw:
				          type: snmpTable
				          oid: 1.3
				          selectColumns: [ 1, 2 ]
				        union:
				          type: tableUnion
				          tables:
				          - "a;b;${source::raw}"
				          - "${source::raw}${source::raw}"
				          - ${source::raw}
				        joined:
				          type: tableJoin
				          leftTable: "x;${source::raw}"
				          rightTable: "${source::raw};x"
				          leftKeyColumn: 1
				          rightKeyColumn: 1
				        copied:
				          type: copy
				          from: "a;b;${source::raw}"
				        each:
				          type: http
				          method: get
				          path: /$1
				          executeForEachEntryOf:
				            source: "${source::raw} ${source::raw}"
				            concatMethod: list
				        query:
				          type: internalDbQuery
				          tables:
				          - source: "a;${source::raw}"
				            alias: T1
				            columns:
				            - name: COL1
				              number: 1
				              type: VARCHAR(255)
				          query: SELECT COL1 FROM T1
				      mapping:
				        source: "a;${source::raw}"
				        attributes:
				          id: $1
				tools:
				  show:
				    description: Shows a row.
				    sources:
				      row:
				        type: static
				        value: [ a, b, c ]
				    result:
				      source: "a;${source::row}"
				"""))
		);
	}

	@Test
	void staticCellInterpolatesATextOnly() throws IOException {
		// A static source does not read a reference as a source, a copy does: its cells are interpolated
		assertEquals(Set.of("TABLE_INTERPOLATED value[0][1] -> " + THING + "table}"), lines(findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        table:
			          type: snmpTable
			          oid: 1.3
			          selectColumns: [ 1, 2 ]
			        text:
			          type: http
			          method: get
			          path: /x
			        row:
			          type: static
			          value: [ "${source::text}", "${source::table}" ]
			      mapping:
			        source: ${source::row}
			        attributes:
			          id: $1
			""")));
	}

	@Test
	void tableInterpolated() throws IOException {
		final String table = " -> " + THING + "table}";
		assertEquals(
			Set.of(
				"TABLE_INTERPOLATED header" + table,
				"TABLE_INTERPOLATED authenticationToken" + table,
				"TABLE_INTERPOLATED append #1 value" + table,
				"TABLE_INTERPOLATED input" + table,
				"TABLE_INTERPOLATED monitors.thing.simple.mapping.attributes.name" + table
			),
			lines(findings("""
				monitors:
				  thing:
				    simple:
				      sources:
				        table:
				          type: snmpTable
				          oid: 1.3
				          selectColumns: [ 1, 2 ]
				        token:
				          type: awk
				          script: "BEGIN { print \\"t\\" }"
				        request:
				          type: http
				          method: get
				          path: /x
				          header: "X-Token: ${source::token}\\nX-Id: ${source::table}"
				          authenticationToken: ${source::table}
				          computes:
				          - type: json2Table
				          - type: append
				            column: 1
				            value: ${source::table}
				        template:
				          type: awk
				          script: "{ print }"
				          input: "MODE;${source::table}"
				          output: table
				        single:
				          type: awk
				          script: "{ print $1 }"
				          input: ${source::table}
				          output: table
				      mapping:
				        source: ${source::request}
				        attributes:
				          id: $1
				          name: ${source::table}
				"""))
		);
	}

	@Test
	void tableInterpolatedInTwoFieldsWithTheSameValue() throws IOException {
		final String table = " -> " + THING + "table}";
		assertEquals(List.of("TABLE_INTERPOLATED body" + table, "TABLE_INTERPOLATED header" + table), findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        table:
			          type: snmpTable
			          oid: 1.3
			          selectColumns: [ 1, 2 ]
			        request:
			          type: http
			          method: post
			          path: /x
			          header: ${source::table}
			          body: ${source::table}
			""").stream().map(finding -> finding.rule() + " " + finding.location()).sorted().toList());
	}

	@Test
	void referencesInAVariableListOrMap() throws IOException {
		final String missing = " -> " + THING + "missing}";
		final String text = " -> " + THING + "text}";
		assertEquals(
			Set.of(
				"UNRESOLVED_REFERENCE computes[0].variables.list[1]" + missing,
				"UNRESOLVED_REFERENCE computes[0].variables.map.nested[0].key" + missing,
				// A table read of a text, however deep in the variable
				"TEXT_FEEDS_TABLE awk #0 variables.list" + text,
				"TEXT_FEEDS_TABLE awk #0 variables.map" + text
			),
			lines(findings("""
				monitors:
				  thing:
				    simple:
				      sources:
				        text:
				          type: commandLine
				          commandLine: echo a
				        request:
				          type: http
				          method: get
				          url: http://host/
				          computes:
				          - type: awk
				            script: "{ print $1 }"
				            variables:
				              list:
				              - plain
				              - ${source::missing}
				              - ${source::text}
				              map:
				                nested:
				                - key: ${source::missing}
				                - other: ${source::text}
				            output: table
				      mapping:
				        source: ${source::request}
				        attributes:
				          id: $1
				"""))
		);
	}

	/**
	 * The computes of the entries read what the source produces for one entry, and the computes of the source read what
	 * the computes of an entry end in, concatenated as a list.
	 */
	@Test
	void entryComputes() throws IOException {
		final String body = """
			monitors:
			  thing:
			    simple:
			      sources:
			        rows:
			          type: snmpTable
			          oid: 1.3
			          selectColumns: [ 1 ]
			        other:
			          type: snmpTable
			          oid: 1.4
			          selectColumns: [ 1 ]
			        perEntry:
			          type: commandLine
			          commandLine: cat $1
			          executeForEachEntryOf:
			            source: ${source::rows}
			            computes:
			            - type: awk
			              output: table
			              variables:
			                other: ${source::other}
			                missing: ${source::missing}
			              script: "{ print entry[0] }"
			          computes:
			          - type: keepColumns
			            columnNumbers: [ 1 ]
			        wrongEntry:
			          type: commandLine
			          commandLine: cat $1
			          executeForEachEntryOf:
			            source: ${source::rows}
			            computes:
			            - type: keepColumns
			              columnNumbers: [ 1 ]
			        text:
			          type: commandLine
			          commandLine: echo
			        copied:
			          type: copy
			          from: ${source::text}
			          executeForEachEntryOf:
			            source: ${source::rows}
			            computes:
			            - type: toTable
			          computes:
			          - type: keepColumns
			            columnNumbers: [ 1 ]
			      mapping:
			        source: ${source::perEntry}
			        attributes:
			          id: $1
			""";
		assertEquals(
			Set.of(
				"UNRESOLVED_REFERENCE executeForEachEntryOf.computes[0].variables.missing -> " + THING + "missing}",
				"TEXT_FEEDS_TABLE executeForEachEntryOf keepColumns #0"
			),
			lines(findings(body))
		);

		// Checked, as the agent does: the check types the copies
		final Connector connector = parse(body);
		ContentTypeCheck.check(connector, "Test");
		final Map<String, Source> sources = ((SimpleMonitorJob) connector.getMonitors().get("thing")).getSimple()
			.getSources();
		final Source perEntry = sources.get("perEntry");
		assertEquals(ContentType.TABLE, perEntry.getResultContentType());
		// A source the computes of the entries read runs before
		assertTrue(perEntry.getReferences().contains(THING + "other}"), perEntry.getReferences().toString());
		// The other concatenations give a text, whatever the computes of the entries end in
		perEntry.setExecuteForEachEntryOf(
			ExecuteForEachEntryOf.builder()
				.source(perEntry.getExecuteForEachEntryOf())
				.concatMethod(EntryConcatMethod.JSON_ARRAY)
				.computes(perEntry.getEntryComputes())
				.build()
		);
		assertEquals(ContentType.TEXT, perEntry.getResultContentType());
		// A table compute ends the chain of an entry, whatever it read
		assertEquals(ContentType.TABLE, sources.get("wrongEntry").getResultContentType());
		// An entry of a copy is what its origin produces: the text that the toTable of the entries reads (no finding)
		final Source copied = sources.get("copied");
		assertEquals(ContentType.TEXT, copied.getOutputContentType());
		assertEquals(ContentType.TABLE, copied.getResultContentType());
	}

	@Test
	void unresolvedReference() throws IOException {
		final String missing = " -> " + THING + "missing}";
		assertEquals(
			Set.of(
				"UNRESOLVED_REFERENCE url" + missing,
				"UNRESOLVED_REFERENCE computes[1].variables.rows" + missing,
				"UNRESOLVED_REFERENCE monitors.thing.simple.mapping.source" + missing,
				"UNRESOLVED_REFERENCE texts[1]" + missing,
				// A short reference the parser cannot make absolute stays short, and the engine finds no such key
				"UNRESOLVED_REFERENCE commandLine -> ${source::raw+x}"
			),
			lines(findings("""
				monitors:
				  thing:
				    simple:
				      sources:
				        raw+x:
				          type: commandLine
				          commandLine: echo
				        other:
				          type: commandLine
				          commandLine: "echo ${source::raw+x}"
				        texts:
				          type: textUnion
				          texts: [ "${source::other}", "${source::missing}" ]
				        request:
				          type: http
				          method: get
				          url: http://host/${source::missing}
				          computes:
				          - type: json2Table
				          - type: awk
				            script: "{ print $1 }"
				            variables:
				              rows: ${source::missing}
				            output: table
				      mapping:
				        source: ${source::missing}
				        attributes:
				          id: $1
				"""))
		);
	}

	@Test
	void deprecatedSyntax() throws IOException {
		final List<ContentTypeFinding> findings = findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        request:
			          type: http
			          method: get
			          path: /x
			          computes:
			          - type: json2Csv
			          - type: awk
			            script: "{ print $1 }"
			            input: table
			            output: table
			          - type: toText
			          - type: json2Table
			            parsingMode: events
			          - type: toText
			          - type: json2Table
			            properties: [ id, name ]
			            separator: ;
			        script:
			          type: awk
			          script: "{ print $1 }"
			          input: ${source::request}
			          inputFormat: table
			          output: table
			      mapping:
			        source: ${source::script}
			        attributes:
			          id: $1
			""");
		assertEquals(
			Set.of(
				"DEPRECATED_SYNTAX json2Csv #0",
				"DEPRECATED_SYNTAX awk #1 input",
				"DEPRECATED_SYNTAX json2Table #3 parsingMode",
				"DEPRECATED_SYNTAX json2Table #5 separator",
				"DEPRECATED_SYNTAX inputFormat"
			),
			lines(findings)
		);
		assertEquals(
			List.of(
				"json2Table/json2Csv",
				"no input/input",
				"no inputFormat/inputFormat",
				"no parsingMode/parsingMode",
				"no separator/separator"
			),
			findings.stream().map(finding -> finding.expected() + "/" + finding.actual()).sorted().toList()
		);
	}

	@Test
	void removedAwkOptions() throws IOException {
		final List<ContentTypeFinding> findings = findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        command:
			          type: commandLine
			          commandLine: x
			          keep: ^a
			          separators: ;
			          selectColumns: [ 1, 2 ]
			          computes:
			          - type: awk
			            script: "{ print $1 }"
			            keep: ^a
			            exclude: ^b
			            separators: ;
			            selectColumns: [ 1, 2 ]
			          - type: toTable
			            keep: ^a
			            exclude: ^b
			            selectColumns: [ 1, 2 ]
			        script:
			          type: awk
			          script: "BEGIN { print 1 }"
			          separators: ;
			          output: table
			      mapping:
			        source: ${source::command}
			        attributes:
			          id: $1
			""");
		// One finding per removed property, which names it. The same options of the other sources and computes stay
		assertEquals(
			List.of(
				"DEPRECATED_SYNTAX awk #0 exclude: lines and columns selected by the script/exclude",
				"DEPRECATED_SYNTAX awk #0 keep: lines and columns selected by the script/keep",
				"DEPRECATED_SYNTAX awk #0 selectColumns: lines and columns selected by the script/selectColumns",
				"DEPRECATED_SYNTAX awk #0 separators: lines and columns selected by the script/separators",
				"DEPRECATED_SYNTAX separators: no separators/separators"
			),
			findings.stream()
				.map(finding -> finding.rule() + " " + finding.location() + ": " + finding.expected() + "/" + finding.actual())
				.toList()
		);
	}

	@Test
	void compliantConnectorHasNoFinding() throws IOException {
		assertEquals(List.of(), findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        table:
			          type: snmpTable
			          oid: 1.3
			          selectColumns: [ 1, 2 ]
			        token:
			          type: awk
			          script: "BEGIN { print \\"t\\" }"
			        request:
			          type: http
			          method: get
			          path: /x
			          header: "X-Token: ${source::token}"
			          authenticationToken: ${source::token}
			          computes:
			          - type: json2Table
			          - type: append
			            column: 1
			            value: ${source::token}
			        a:
			          type: commandLine
			          commandLine: echo a
			        b:
			          type: commandLine
			          commandLine: echo b
			        texts:
			          type: textUnion
			          texts: [ "${source::a}", "${source::b}" ]
			          computes:
			          - type: awk
			            script: "{ print $1 }"
			            variables:
			              rows: ${source::table}
			            output: table
			        union:
			          type: tableUnion
			          tables:
			          - [ [ x, y ] ]
			          - ${source::table}
			          - ${source::texts}
			          - ${source::request}
			        joined:
			          type: tableJoin
			          leftTable: ${source::union}
			          rightTable: [ [ x, z ] ]
			          leftKeyColumn: 1
			          rightKeyColumn: 1
			        single:
			          type: awk
			          script: "{ print $1 }"
			          input: ${source::joined}
			          output: table
			      mapping:
			        source: ${source::single}
			        attributes:
			          id: $1
			          name: ${source::token}
			tools:
			  run:
			    description: Runs
			    sources:
			      out:
			        type: commandLine
			        commandLine: echo
			    result:
			      source: ${source::out}
			"""));
	}

	@Test
	void simpleMappingReadsConstantsAndTexts() throws IOException {
		assertEquals(List.of(), findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        vendor:
			          type: commandLine
			          commandLine: echo
			      mapping:
			        type: simple
			        attributes:
			          id: ${source::vendor}
			          vendor: ${source::vendor}
			        metrics:
			          thing.count: 1
			          thing.limit: ${source::vendor}
			  bare:
			    simple:
			      mapping:
			        type: simple
			        metrics:
			          bare.count: 1
			  both:
			    discovery:
			      mapping:
			        type: simple
			        attributes:
			          hw.id: both
			    collect:
			      type: multiInstance
			      mapping:
			        type: simple
			        metrics:
			          both.count: 1
			"""));
	}

	@Test
	void simpleMappingReadsNoColumnAndNoTable() throws IOException {
		final List<ContentTypeFinding> findings = findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        table:
			          type: snmpTable
			          oid: 1.3
			          selectColumns: [ 1, 2 ]
			      mapping:
			        type: simple
			        attributes:
			          id: $1
			          name: thing $2
			          serial: $0
			          vendor: ${source::table}
			        metrics:
			          thing.limit: ${awk::$3 * 2}
			  other:
			    discovery:
			      mapping:
			        type: simple
			        attributes:
			          id: $1
			    collect:
			      type: multiInstance
			      mapping:
			        type: simple
			        attributes:
			          id: other
			        metrics:
			          other.count: rate($1)
			          other.rate: rate($0)
			          other.size: ${awk::$0 * 2}
			          other.price: $$0
			""");
		assertEquals(
			Set.of(
				"COLUMN_IN_SIMPLE_MAPPING monitors.thing.simple.mapping.attributes.id",
				"COLUMN_IN_SIMPLE_MAPPING monitors.thing.simple.mapping.attributes.name",
				"COLUMN_IN_SIMPLE_MAPPING monitors.thing.simple.mapping.attributes.serial",
				"COLUMN_IN_SIMPLE_MAPPING monitors.thing.simple.mapping.metrics.thing.limit",
				"TABLE_INTERPOLATED monitors.thing.simple.mapping.attributes.vendor -> " + THING + "table}",
				"COLUMN_IN_SIMPLE_MAPPING monitors.other.discovery.mapping.attributes.id",
				"COLUMN_IN_SIMPLE_MAPPING monitors.other.collect.mapping.metrics.other.count",
				"COLUMN_IN_SIMPLE_MAPPING monitors.other.collect.mapping.metrics.other.rate",
				"COLUMN_IN_SIMPLE_MAPPING monitors.other.collect.mapping.metrics.other.size"
			),
			lines(findings)
		);
		final ContentTypeFinding column = findings.get(0);
		assertEquals("a constant or a text source", column.expected());
		assertEquals("a column", column.actual());
	}

	/**
	 * The legacy <code>type</code> only confirms what the mapping is: <code>type: table</code> without a table and
	 * <code>type: simple</code> with one are refused. The mappings of a job need not be alike.
	 */
	@Test
	void legacyMappingTypeConfirmsTheMapping() throws IOException {
		assertEquals(
			Set.of(
				"TABLE_MAPPING_WITHOUT_SOURCE monitors.nosource.simple.mapping: a source, none",
				"SOURCE_IN_SIMPLE_MAPPING monitors.sourced.simple.mapping.source: none, a source",
				"SOURCE_IN_SIMPLE_MAPPING monitors.rows.simple.mapping.forEachRowOf: none, a source",
				"KEYS_WITH_SIMPLE_MAPPING monitors.keyed.keys: none, [id]"
			),
			findings("""
				monitors:
				  nosource:
				    simple:
				      mapping:
				        type: table
				        attributes:
				          id: one
				  rows:
				    simple:
				      sources:
				        table:
				          type: snmpTable
				          oid: 1.3
				          selectColumns: [ 1, 2 ]
				      mapping:
				        type: simple
				        forEachRowOf: ${source::table}
				  typed:
				    simple:
				      sources:
				        table:
				          type: snmpTable
				          oid: 1.3
				          selectColumns: [ 1, 2 ]
				      mapping:
				        type: table
				        forEachRowOf: ${source::table}
				        attributes:
				          id: $1
				  sourced:
				    simple:
				      sources:
				        table:
				          type: snmpTable
				          oid: 1.3
				          selectColumns: [ 1, 2 ]
				      mapping:
				        type: simple
				        source: ${source::table}
				  mixed:
				    discovery:
				      sources:
				        table:
				          type: snmpTable
				          oid: 1.3
				          selectColumns: [ 1, 2 ]
				      mapping:
				        source: ${source::table}
				        attributes:
				          id: $1
				    collect:
				      type: monoInstance
				      mapping:
				        type: simple
				        metrics:
				          mixed.count: 1
				  keyed:
				    keys: [ id ]
				    simple:
				      mapping:
				        type: simple
				        attributes:
				          id: one
				""").stream()
				.map(f -> f.rule() + " " + f.location() + ": " + f.expected() + ", " + f.actual())
				.collect(Collectors.toSet())
		);
	}

	/**
	 * A job whose mapping writes the given text in <code>forEachRowOf</code>.
	 */
	private static String forEachRowOf(final String name) {
		return """
			monitors:
			  thing:
			    simple:
			      sources:
			        source(1):
			          type: snmpTable
			          oid: 1.3
			          selectColumns: [ 1, 2 ]
			        text:
			          type: commandLine
			          commandLine: echo
			      mapping:
			        forEachRowOf: %s
			        attributes:
			          id: $1
			          name: = $2
			""".formatted(name);
	}

	@Test
	void forEachRowOfReferencesATableSource() throws IOException {
		// A source of the job, whose reference the parser completes
		final String table = forEachRowOf("${source::source(1)}");
		assertEquals(List.of(), findings(table));
		final SimpleMonitorJob job = (SimpleMonitorJob) parse(table).getMonitors().get("thing");
		assertEquals(THING + "source(1)}", job.getSimple().getMapping().getForEachRowOf());
		assertEquals(THING + "source(1)}", job.getSimple().getMapping().getSource());
		assertFalse(job.isSingleton());

		// A text source
		final List<ContentTypeFinding> text = findings(forEachRowOf("${source::text}"));
		assertEquals(Set.of("TEXT_FEEDS_TABLE monitors.thing.simple.mapping"), lines(text));
		assertEquals(THING + "text}", text.get(0).sourceKey());

		// A source the job does not have
		assertEquals(
			Set.of("UNRESOLVED_REFERENCE monitors.thing.simple.mapping.forEachRowOf -> " + THING + "missing}"),
			lines(findings(forEachRowOf("${source::missing}")))
		);

		// The name of a source is not its reference, here as anywhere but in an expression
		assertEquals(
			Set.of("NOT_A_REFERENCE monitors.thing.simple.mapping.forEachRowOf"),
			lines(findings(forEachRowOf("source(1)")))
		);

		// A source of elsewhere
		final String elsewhere = """
			beforeAll:
			  rows:
			    type: snmpTable
			    oid: 1.3
			    selectColumns: [ 1, 2 ]
			  text:
			    type: commandLine
			    commandLine: echo
			""" + forEachRowOf("${source::beforeAll.rows}");
		assertEquals(List.of(), findings(elsewhere));
		assertEquals("${source::beforeAll.rows}", mappingOfThing(elsewhere).getSource());
		assertFalse(((SimpleMonitorJob) parse(elsewhere).getMonitors().get("thing")).isSingleton());
		assertEquals(
			Set.of("TEXT_FEEDS_TABLE monitors.thing.simple.mapping"),
			lines(findings(elsewhere.replace("beforeAll.rows}", "beforeAll.text}")))
		);
		assertEquals(
			Set.of("UNRESOLVED_REFERENCE monitors.thing.simple.mapping.forEachRowOf -> ${source::beforeAll.missing}"),
			lines(findings(elsewhere.replace("beforeAll.rows}", "beforeAll.missing}")))
		);

		// A reference among other text is not a reference
		assertEquals(
			Set.of("NOT_A_REFERENCE monitors.thing.simple.mapping.forEachRowOf"),
			lines(findings(forEachRowOf("rows of ${source::source(1)}")))
		);
	}

	/**
	 * @param body The body of a connector
	 * @return the mapping of the simple job of its <code>thing</code> monitor
	 */
	private Mapping mappingOfThing(final String body) throws IOException {
		return ((SimpleMonitorJob) parse(body).getMonitors().get("thing")).getSimple().getMapping();
	}

	/**
	 * The parser reads <code>forEachRowOf</code> as written, where the deserializer ignores the letter case: a
	 * <code>forEachRowOf</code> that the parser did not read leaves the mapping without a table.
	 */
	@Test
	void forEachRowOfInAnotherLetterCaseIsRefused() throws IOException {
		assertEquals(
			Set.of("UNRESOLVED_REFERENCE monitors.thing.simple.mapping.forEachRowOf"),
			lines(findings(forEachRowOf("${source::source(1)}").replace("forEachRowOf:", "foreachrowof:")))
		);
		// Nor does a legacy source next to it make it read: the mapping would read that source instead
		assertEquals(
			Set.of("UNRESOLVED_REFERENCE monitors.thing.simple.mapping.forEachRowOf"),
			lines(
				findings(
					forEachRowOf("${source::missing}").replace(
						"forEachRowOf:",
						"source: ${source::source(1)}\n        foreachrowof:"
					)
				)
			)
		);
	}

	@Test
	void mappingWithoutForEachRowOfIsSimple() throws IOException {
		final String body = """
			monitors:
			  thing:
			    simple:
			      sources:
			        vendor:
			          type: commandLine
			          commandLine: echo
			      mapping:
			        attributes:
			          id: one
			          vendor: ${source::vendor}
			          name: = vendor
			        metrics:
			          thing.count: 1
			""";
		assertEquals(List.of(), findings(body));
		final SimpleMonitorJob job = (SimpleMonitorJob) parse(body).getMonitors().get("thing");
		assertTrue(job.getSimple().getMapping().isSimple());
		assertTrue(job.isSingleton());
		assertEquals(Set.of(), job.getKeys());

		// A legacy value that reads a column tells that forEachRowOf is missing
		assertEquals(Set.of("COLUMN_IN_SIMPLE_MAPPING monitors.thing.simple.mapping.attributes.id"), lines(findings("""
			monitors:
			  thing:
			    simple:
			      mapping:
			        attributes:
			          id: $1
			""")));
	}

	/**
	 * A job whose simple mapping has the given <code>prepare</code> (YAML lines).
	 */
	private static String prepare(final String... lines) {
		return """
			monitors:
			  thing:
			    simple:
			      sources:
			        text:
			          type: commandLine
			          commandLine: echo
			        table:
			          type: snmpTable
			          oid: 1.3
			          selectColumns: [ 1, 2 ]
			      mapping:
			        prepare:
			%s
			        attributes:
			          id: one
			          name: = name
			""".formatted(Stream.of(lines).map(line -> "          " + line).collect(Collectors.joining("\n")));
	}

	@Test
	void prepareInputReferencesASource() throws IOException {
		// A source of the job, whose reference the parser completes
		final String text = prepare("input: ${source::text}", "script: '{ name = $1 }'");
		assertEquals(List.of(), findings(text));
		final SimpleMonitorJob job = (SimpleMonitorJob) parse(text).getMonitors().get("thing");
		assertEquals(
			new Mapping.Prepare(THING + "text}", "{ name = $1 }", false),
			job.getSimple().getMapping().getPrepare()
		);
		assertTrue(job.isSingleton());

		// No input: the script reads nothing
		assertEquals(List.of(), findings(prepare("script: 'BEGIN { name = 1 }'")));

		// A table, read row by row, as an awk source reads it
		assertEquals(List.of(), findings(prepare("input: ${source::table}", "script: '{ name = $1 }'")));

		assertEquals(
			Set.of("UNRESOLVED_REFERENCE monitors.thing.simple.mapping.prepare.input -> " + THING + "missing}"),
			lines(findings(prepare("input: ${source::missing}", "script: '{ name = $1 }'")))
		);

		// The name of a source is not its reference
		assertEquals(
			Set.of("NOT_A_REFERENCE monitors.thing.simple.mapping.prepare.input"),
			lines(findings(prepare("input: text", "script: '{ name = $1 }'")))
		);

		// A source of elsewhere
		final String elsewhere = """
			beforeAll:
			  motd:
			    type: commandLine
			    commandLine: echo
			""" + prepare("input: ${source::beforeAll.motd}", "script: '{ name = $1 }'");
		assertEquals(List.of(), findings(elsewhere));
		assertEquals("${source::beforeAll.motd}", mappingOfThing(elsewhere).getPrepare().input());

		// A reference among other text is not a reference
		assertEquals(
			Set.of("NOT_A_REFERENCE monitors.thing.simple.mapping.prepare.input"),
			lines(findings(prepare("input: see ${source::text}", "script: '{ name = $1 }'")))
		);
	}

	/**
	 * The script of <code>prepare</code> is AWK: its fields are not columns of the mapping, and what looks like a
	 * source reference in it is not one.
	 */
	@Test
	void prepareScriptIsNotRead() throws IOException {
		assertEquals(
			List.of(),
			findings(
				prepare("input: ${source::text}", "script: '{ name = $2; other = \"${source::missing} ${source::table} $0\" }'")
			)
		);
	}

	/**
	 * The mapping that creates the monitors decides whether the job is a singleton: a discovery per row with a simple
	 * collect is not one, and has keys; a simple discovery is one, whatever its collect reads.
	 */
	@Test
	void theCreatingMappingDecidesTheSingletonAndTheKeys() throws IOException {
		final String body = """
			monitors:
			  rows:
			    keys: [ id ]
			    discovery:
			      sources:
			        table:
			          type: snmpTable
			          oid: 1.3
			          selectColumns: [ 1, 2 ]
			      mapping:
			        forEachRowOf: ${source::table}
			        attributes:
			          id: = $1
			    collect:
			      type: monoInstance
			      sources:
			        text:
			          type: commandLine
			          commandLine: echo
			      mapping:
			        prepare:
			          input: ${source::text}
			          script: '{ count = $1 }'
			        metrics:
			          rows.count: = count
			  one:
			    %s
			    discovery:
			      mapping:
			        attributes:
			          id: one
			    collect:
			      type: multiInstance
			      sources:
			        table:
			          type: snmpTable
			          oid: 1.3
			          selectColumns: [ 1, 2 ]
			      mapping:
			        forEachRowOf: ${source::table}
			        metrics:
			          one.count: = $2
			""";
		assertEquals(List.of(), findings(body.formatted("")));
		final Map<String, MonitorJob> jobs = parse(body.formatted("")).getMonitors();
		assertFalse(jobs.get("rows").isSingleton());
		assertEquals(Set.of("id"), jobs.get("rows").getKeys());
		assertTrue(jobs.get("one").isSingleton());
		assertEquals(Set.of(), jobs.get("one").getKeys());

		assertEquals(Set.of("KEYS_WITH_SIMPLE_MAPPING monitors.one.keys"), lines(findings(body.formatted("keys: [ id ]"))));
	}

	@Test
	void unknownMappingTypeFailsToLoad() throws IOException {
		final String body = """
			monitors:
			  thing:
			    simple:
			      mapping:
			        type: keyValue
			""";
		assertThrows(IOException.class, () -> parse(body));
		assertFalse(new ConnectorStore(directory).getStore().containsKey("Test"));
	}

	@Test
	void findingsAreALoadError() throws IOException {
		final Connector connector = parse("""
			tools:
			  run:
			    description: Runs
			    sources:
			      out:
			        type: commandLine
			        commandLine: echo
			    result:
			      source: ${source::missing}
			""");
		final IOException error = assertThrows(IOException.class, () -> ContentTypeCheck.validate(connector, "Test"));
		assertEquals(
			"Connector Test breaks the strict content types: UNRESOLVED_REFERENCE ${source::tools.run.sources.missing} at tools.run.result: " +
				"expected an existing source, actual none (reference an existing source)",
			error.getMessage()
		);
	}

	/**
	 * <code>listFiles</code> is a table that <code>executeForEachEntryOf</code> iterates, <code>readFile</code> a text
	 * that a mapping reads only once converted (an awk with <code>output: table</code>).
	 */
	@Test
	void listFilesIsATableReadFileIsAText() throws IOException {
		final String files = """
			monitors:
			  thing:
			    simple:
			      sources:
			        files:
			          type: listFiles
			          path: /var/log/*.log
			        lines:
			          type: readFile
			          path: $1
			          log: true
			          executeForEachEntryOf:
			            source: ${source::files}
			""";
		assertEquals(Set.of(), lines(findings(files + """
			          computes:
			          - type: awk
			            script: "END { print NR }"
			            output: table
			      mapping:
			        source: ${source::lines}
			        attributes:
			          id: $1
			""")));
		assertEquals(Set.of("TEXT_FEEDS_TABLE monitors.thing.simple.mapping"), lines(findings(files + """
			      mapping:
			        source: ${source::lines}
			        attributes:
			          id: $1
			""")));
		assertEquals(Set.of(), lines(findings(files + """
			      mapping:
			        source: ${source::files}
			        attributes:
			          id: $1
			""")));
	}

	@Test
	void aFailingCheckIsALoadError() {
		final Connector connector = mock(Connector.class);
		when(connector.getMonitors()).thenThrow(new IllegalStateException());
		assertThrows(IOException.class, () -> ContentTypeCheck.validate(connector, "broken"));
	}

	@Test
	void keyColumnsKeyATable() throws IOException {
		final String connector = """
			monitors:
			  thing:
			    simple:
			      sources:
			        status:
			          type: commandLine
			          commandLine: echo
			          keyColumns: [ 1 ]
			          %s
			      mapping:
			        attributes:
			          id: = status["Uptime"]
			""";
		// The key columns read the table the computes end in
		assertEquals(Set.of("TEXT_FEEDS_TABLE keyColumns"), lines(findings(connector.formatted(""))));
		assertEquals(List.of(), findings(connector.formatted("computes: [ { type: toTable } ]")));

		// Column numbers start at 1
		final IOException error = assertThrows(
			IOException.class,
			() -> parse(connector.replace("[ 1 ]", "[ 1, 0 ]").formatted(""))
		);
		assertTrue(error.getMessage().contains("keyColumns: the column numbers start at 1."), error.getMessage());
	}

	/**
	 * An object where a table or a text is read (#1367): each finding names the conversion.
	 */
	@Test
	void objectFeedsTableOrText() throws IOException {
		final List<ContentTypeFinding> findings = findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        doc:
			          type: http
			          url: /
			          output: object
			        table:
			          type: static
			          value: [ a, b ]
			        columns:
			          type: copy
			          from: ${source::doc}
			          computes:
			          - type: keepColumns
			            columnNumbers: [ 1 ]
			        rows:
			          type: copy
			          from: ${source::doc}
			          computes:
			          - type: toTable
			        xml:
			          type: copy
			          from: ${source::doc}
			          computes:
			          - type: xml2Csv
			            recordTag: /a
			            properties: [ b ]
			        sub:
			          type: copy
			          from: ${source::doc}
			          computes:
			          - type: replace
			            value: a
			            replacement: b
			        joined:
			          type: tableJoin
			          leftTable: ${source::doc}
			          rightTable: ${source::table}
			          leftKeyColumn: 1
			          rightKeyColumn: 1
			        union:
			          type: tableUnion
			          tables: [ "${source::table}", "${source::doc}" ]
			        texts:
			          type: textUnion
			          texts: [ "${source::doc}" ]
			        next:
			          type: http
			          url: /${source::doc}
			        each:
			          type: http
			          url: /$1
			          executeForEachEntryOf:
			            source: ${source::doc}
			        keyed:
			          type: copy
			          from: ${source::doc}
			          keyColumns: [ 1 ]
			        script:
			          type: awk
			          input: ${source::doc}
			          script: BEGIN { print 1 }
			          output: object
			      mapping:
			        forEachRowOf: ${source::doc}
			        attributes:
			          id: $1
			          text: ${source::doc}
			""");
		assertEquals(
			Set.of(
				"OBJECT_FEEDS_TABLE keepColumns #0",
				"OBJECT_FEEDS_TEXT toTable #0",
				"OBJECT_FEEDS_TEXT xml2Csv #0",
				"OBJECT_FEEDS_TEXT replace #0",
				"OBJECT_FEEDS_TABLE leftTable -> " + THING + "doc}",
				"OBJECT_FEEDS_TABLE tables[1] -> " + THING + "doc}",
				"OBJECT_FEEDS_TEXT texts[0] -> " + THING + "doc}",
				"OBJECT_INTERPOLATED url -> " + THING + "doc}",
				"OBJECT_FEEDS_TABLE executeForEachEntryOf -> " + THING + "doc}",
				"OBJECT_FEEDS_TABLE keyColumns",
				"OBJECT_INTERPOLATED input -> " + THING + "doc}",
				"UNSUPPORTED_OUTPUT output",
				"OBJECT_FEEDS_TABLE monitors.thing.simple.mapping",
				"OBJECT_INTERPOLATED monitors.thing.simple.mapping.attributes.text -> " + THING + "doc}"
			),
			lines(findings)
		);
	}

	/**
	 * A text or a table where an object is read, the fields that read the entries, and the outputs that do not exist.
	 */
	@Test
	void objectExpected() throws IOException {
		final List<ContentTypeFinding> findings = findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        text:
			          type: http
			          url: /
			        table:
			          type: http
			          url: /
			          output: table
			        status:
			          type: http
			          url: /
			          resultContent: httpStatus
			          output: object
			        map:
			          type: copy
			          from: ${source::text}
			          computes:
			          - type: toMap
			            entries: a
			            key: entry
			        again:
			          type: http
			          url: /
			          output: object
			          computes:
			          - type: toObject
			      mapping:
			        forEachEntryOf: ${source::text}
			        entries: /a//b
			        entryAs: NR
			        where: = (
			        attributes:
			          id: $1
			          ok: = entry["id"]
			  other:
			    simple:
			      sources:
			        text:
			          type: http
			          url: /
			      mapping:
			        entryAs: parents
			        where: '= 1 # comment'
			        attributes:
			          id: constant
			""");
		assertEquals(
			Set.of(
				"UNSUPPORTED_OUTPUT output",
				"OBJECT_EXPECTED toMap #0",
				"INVALID_ENTRIES toMap #0.entries",
				"INVALID_EXPRESSION toMap #0.key",
				"OBJECT_FEEDS_TEXT toObject #0",
				"OBJECT_EXPECTED monitors.thing.simple.mapping",
				"INVALID_ENTRIES monitors.thing.simple.mapping.entries",
				"INVALID_ENTRIES monitors.thing.simple.mapping.entryAs",
				"INVALID_EXPRESSION monitors.thing.simple.mapping.where",
				"COLUMN_IN_ENTRY_MAPPING monitors.thing.simple.mapping.attributes.id",
				"INVALID_ENTRIES monitors.other.simple.mapping",
				"INVALID_ENTRIES monitors.other.simple.mapping.entryAs",
				"INVALID_ENTRIES monitors.other.simple.mapping.where",
				"INVALID_EXPRESSION monitors.other.simple.mapping.where"
			),
			lines(findings)
		);
	}

	/**
	 * The <code>forEach</code> of a source (#1784).
	 */
	@Test
	void forEach() throws IOException {
		final List<ContentTypeFinding> findings = findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        text:
			          type: http
			          url: /
			        table:
			          type: static
			          value: [ a, b ]
			        overText:
			          type: http
			          url: /${= entry[0]}
			          forEach:
			            in: ${source::text}
			        overNothing:
			          type: http
			          url: /${= entry[0] }
			          forEach:
			            in: ${source::nope}
			            where: entry
			            entryAs: entryKey
			        badPath:
			          type: http
			          url: "/${= entry["
			          body: = (
			          forEach:
			            in: ${source::table}
			            entries: /a
			        objects:
			          type: http
			          url: /${= entry[0]}
			          output: object
			          forEach:
			            in: ${source::table}
			            concatMethod: jsonArray
			        extended:
			          type: http
			          url: /${= entry["id"]}
			          forEach:
			            in: ${source::good}
			            concatMethod: jsonArrayExtended
			            computes:
			            - type: keepColumns
			              columnNumbers: [ 1 ]
			        none:
			          type: http
			          url: /${= 1 }
			        good:
			          type: http
			          url: /${= node[0]}
			          output: object
			          forEach:
			            in: ${source::table}
			            entryAs: node
			            where: = $1 != ""
			            maxParallel: 2
			      mapping:
			        forEachEntryOf: ${source::good}
			        attributes:
			          id: = entry["value"]["id"]
			""");
		assertEquals(
			Set.of(
				"TEXT_FEEDS_TABLE forEach.in -> " + THING + "text}",
				"UNRESOLVED_REFERENCE forEach.in -> " + THING + "nope}",
				"INVALID_EXPRESSION forEach.where",
				"INVALID_ENTRIES forEach.entryAs",
				"INVALID_ENTRIES forEach.entries",
				"INVALID_EXPRESSION forEach",
				"INVALID_ENTRIES forEach.concatMethod",
				"TEXT_FEEDS_TABLE forEach keepColumns #0",
				"INVALID_ENTRIES url"
			),
			lines(findings)
		);
	}

	@Test
	void forEachAndExecuteForEachEntryOfAreExclusive() {
		final IOException error = assertThrows(IOException.class, () -> parse("""
			monitors:
			  thing:
			    simple:
			      sources:
			        table:
			          type: static
			          value: [ a, b ]
			        both:
			          type: http
			          url: /$1
			          forEach:
			            in: ${source::table}
			          executeForEachEntryOf:
			            source: ${source::table}
			      mapping:
			        attributes:
			          id: a
			"""));
		assertTrue(error.getMessage().contains("write forEach alone"), error.getMessage());
	}

	/**
	 * The expressions that nothing evaluates, and the references that nothing replaces.
	 */
	@Test
	void expressionsOutOfPlace() throws IOException {
		final List<ContentTypeFinding> findings = findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        table:
			          type: static
			          value: [ [ a, b ] ]
			        script:
			          type: awk
			          script: 'BEGIN { print "${= ok }" }'
			          variables:
			            v: = entry[0]
			          forEach:
			            in: ${source::table}
			        query:
			          type: sql
			          database: ${= entry[0]}
			          query: SELECT ${= entry[0]}
			          forEach:
			            in: ${source::table}
			            computes:
			            - type: append
			              column: 1
			              value: ${= entry[0]}
			            - type: append
			              column: 1
			              value: = entry[0]
			          computes:
			          - type: prepend
			            column: 1
			            value: = entry[0]
			          - type: toMap
			            keyColumns: [ 1 ]
			        alone:
			          type: http
			          url: = "/" length(table)
			          body: a = b
			        legacy:
			          type: http
			          url: /$1
			          path: /${= $1}/$2
			          body: $1
			          forEach:
			            in: ${source::table}
			            where: = "${source::table}" != "%{HOSTNAME}"
			      mapping:
			        forEachRowOf: ${source::table}
			        where: = $1 != "${source::table}"
			        attributes:
			          id: $1
			""");
		assertEquals(
			Set.of(
				"INVALID_ENTRIES variables.v",
				"INVALID_ENTRIES database",
				"INVALID_ENTRIES forEach.computes[0].value",
				"INVALID_ENTRIES forEach.computes[1].value",
				"INVALID_ENTRIES computes[0].value",
				"INVALID_ENTRIES url",
				"INVALID_ENTRIES path",
				"INVALID_EXPRESSION forEach.where",
				"INVALID_EXPRESSION monitors.thing.simple.mapping.where"
			),
			lines(findings)
		);
	}

	/**
	 * A text that starts with an equals sign and is no expression: a separator, a regular expression, a cell.
	 */
	@Test
	void equalsSignsThatAreNoExpression() throws IOException {
		final List<ContentTypeFinding> findings = findings("""
			monitors:
			  thing:
			    simple:
			      sources:
			        table:
			          type: static
			          value: [ [ "=", "= a" ] ]
			        counters:
			          type: commandLine
			          commandLine: counters
			          exclude: '= 0$'
			          keep: = a
			          separators: "="
			        each:
			          type: commandLine
			          commandLine: show ${= $1}
			          separators: "="
			          forEach:
			            in: ${source::table}
			            computes:
			            - type: toTable
			              separator: "="
			            - type: prepend
			              column: 1
			              value: "="
			          computes:
			          - type: replace
			            column: 1
			            existingValue: = a
			            newValue: b
			        script:
			          type: awk
			          script: '{ print $1 s }'
			          input: ${= $1}
			          output: table
			          variables:
			            s: "="
			          forEach:
			            in: ${source::table}
			      mapping:
			        forEachRowOf: ${source::table}
			        attributes:
			          id: $1
			""");
		assertEquals(Set.of(), lines(findings));
	}
}
