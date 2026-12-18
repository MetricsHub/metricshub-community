package org.metricshub.extension.jawk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.metricshub.engine.awk.AwkException;
import org.metricshub.engine.awk.AwkExecutor;
import org.metricshub.engine.awk.MetricsHubExtensionForJawk;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.ContentType;
import org.metricshub.engine.connector.model.identity.ConnectorDefaultVariable;
import org.metricshub.engine.connector.model.identity.ConnectorIdentity;
import org.metricshub.engine.connector.model.common.HttpMethod;
import org.metricshub.engine.connector.model.common.ResultContent;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.connector.model.monitor.task.source.IpmiSource;
import org.metricshub.engine.connector.model.monitor.task.source.JawkSource;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpGetSource;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpTableSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.WbemSource;
import org.metricshub.engine.connector.model.monitor.task.source.WmiSource;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Awk;
import org.metricshub.engine.strategy.source.SourceProcessor;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.source.compute.ComputeProcessor;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class JawkSourceExtensionTest {

	private static final String RAW_DATA_RESULT_1 = "{\"myResult\": \"rawData result 1\"}";
	private static final String RAW_DATA_RESULT_2 = "{\"myResult\": \"rawData result 2\"}";
	private static final String RAW_DATA_RESULT_3 = "{\"myResult\": \"rawData result 3\"}";
	private static final String DATA_RESULT_1 = "rawData result 1";
	private static final String DATA_RESULT_2 = "rawData result 2";
	private static final String DATA_RESULT_3 = "rawData result 3";
	private static final String CONNECTOR_ID = "connectorId";

	@Mock
	private SourceProcessor sourceProcessorMock;

	@Test
	void testProcessSource() {
		// The connector variable reaches the script by its name
		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.getStore()
			.put(
				CONNECTOR_ID,
				Connector.builder()
					.connectorIdentity(
						ConnectorIdentity.builder()
							.variables(Map.of("myVariable", ConnectorDefaultVariable.builder().description("A variable").build()))
							.build()
					)
					.variableValues(Map.of("myVariable", "myVariableValue"))
					.build()
			);
		final JawkSourceExtension jawkExtension = new JawkSourceExtension();
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(HostConfiguration.builder().hostname("test-host").hostId("test-host").build())
			.connectorStore(connectorStore)
			.build();

		final List<String> line1 = Arrays.asList("FOO", "1", "2", "3");
		final List<String> line2 = Arrays.asList("BAR", "10", "20", "30");
		final List<String> line3 = Arrays.asList("BAZ", "100", "200", "300");
		final List<List<String>> tableOne = Arrays.asList(line1, line2, line3);
		final SourceResult sourceResultOne = SourceResult.ofTable(tableOne);

		final HostProperties hostProperties = HostProperties.builder().build();

		hostProperties.getConnectorNamespace(CONNECTOR_ID)
			.addSourceResult("${source::monitors.system.discovery.sources.source_one}", sourceResultOne);

		telemetryManager.setHostProperties(hostProperties);

		// Http request & json2Table.
		// The input arrives already resolved: SourceUpdaterProcessor replaces its source references before the source
		// reaches this extension, so the test passes the content that ${source::...source_one} resolves to.
		final Source source = JawkSource.builder()
			.type("Awk")
			.input(SourceResult.tableToCsv(tableOne, ";", false))
			.script("""
					BEGIN {
					    FS=";"
					    OFS=";"
				    }

				    {
					    requestArguments["method"] = "get"
					    requestArguments["path"] = "/ConfigurationManager/v1/objects/storages/" $1
					    requestArguments["resultContent"] = "body"
					    requestArguments["header"] = myVariable
					    json2Table(executeHttpRequest(requestArguments), "/", "myResult", rows)
					    print rows[0][0], rows[0][1], ""
					}
				""")
			.build();

		final SourceResult sourceResult1 = SourceResult.ofText(RAW_DATA_RESULT_1);
		final SourceResult sourceResult2 = SourceResult.ofText(RAW_DATA_RESULT_2);
		final SourceResult sourceResult3 = SourceResult.ofText(RAW_DATA_RESULT_3);

		final HttpSource httpSourceFoo = HttpSource.builder()
			.type("http")
			.method(HttpMethod.GET)
			.path("/ConfigurationManager/v1/objects/storages/FOO")
			.resultContent(ResultContent.BODY)
			.header("myVariableValue")
			.build();
		final HttpSource httpSourceBar = HttpSource.builder()
			.type("http")
			.method(HttpMethod.GET)
			.path("/ConfigurationManager/v1/objects/storages/BAR")
			.resultContent(ResultContent.BODY)
			.header("myVariableValue")
			.build();
		final HttpSource httpSourceBaz = HttpSource.builder()
			.type("http")
			.method(HttpMethod.GET)
			.path("/ConfigurationManager/v1/objects/storages/BAZ")
			.resultContent(ResultContent.BODY)
			.header("myVariableValue")
			.build();

		when(sourceProcessorMock.process(any(HttpSource.class))).thenReturn(sourceResult1, sourceResult2, sourceResult3);

		// Create an ArgumentCaptor for capturing HttpSource arguments
		final ArgumentCaptor<HttpSource> httpCaptor = ArgumentCaptor.forClass(HttpSource.class);

		assertEquals(
			SourceResult.ofText("/;" + DATA_RESULT_1 + ";\n/;" + DATA_RESULT_2 + ";\n/;" + DATA_RESULT_3 + ";\n"),
			jawkExtension.processSource(source, CONNECTOR_ID, telemetryManager, sourceProcessorMock)
		);

		// Verify and capture the arguments
		verify(sourceProcessorMock, times(3)).process(httpCaptor.capture());

		// Retrieve the captured arguments
		final List<HttpSource> capturedHttpSources = httpCaptor.getAllValues();

		assertNotNull(capturedHttpSources);
		assertEquals(3, capturedHttpSources.size());

		assertEquals(httpSourceFoo.getMethod(), capturedHttpSources.get(0).getMethod());
		assertEquals(httpSourceFoo.getPath(), capturedHttpSources.get(0).getPath());
		assertEquals(httpSourceFoo.getHeader(), capturedHttpSources.get(0).getHeader());
		assertEquals(httpSourceFoo.getResultContent(), capturedHttpSources.get(0).getResultContent());

		assertEquals(httpSourceBar.getMethod(), capturedHttpSources.get(1).getMethod());
		assertEquals(httpSourceBar.getPath(), capturedHttpSources.get(1).getPath());
		assertEquals(httpSourceBar.getHeader(), capturedHttpSources.get(1).getHeader());
		assertEquals(httpSourceBar.getResultContent(), capturedHttpSources.get(1).getResultContent());

		assertEquals(httpSourceBaz.getMethod(), capturedHttpSources.get(2).getMethod());
		assertEquals(httpSourceBaz.getPath(), capturedHttpSources.get(2).getPath());
		assertEquals(httpSourceBaz.getHeader(), capturedHttpSources.get(2).getHeader());
		assertEquals(httpSourceBaz.getResultContent(), capturedHttpSources.get(2).getResultContent());

		// WBEM Request
		((JawkSource) source).setScript("""
				BEGIN {
				    FS=";"
				    OFS=";"
			    }

			    {
			    	requestArguments["query"] = "myQuery"
			    	requestArguments["namespace"] = "myNamespace"
				    print executeWbemRequest(requestArguments)
				}
			""");
		((JawkSource) source).setInput("input test");
		doReturn(SourceResult.ofTable(List.of(List.of("result1", "result2")))).when(sourceProcessorMock)
			.process(any(WbemSource.class));

		// Create an ArgumentCaptor for capturing HttpSource arguments
		final ArgumentCaptor<WbemSource> wbemCaptor = ArgumentCaptor.forClass(WbemSource.class);

		assertEquals(
			SourceResult.ofText("result1;result2;\n"),
			jawkExtension.processSource(source, CONNECTOR_ID, telemetryManager, sourceProcessorMock)
		);

		// Verify and capture the arguments
		verify(sourceProcessorMock).process(wbemCaptor.capture());

		// Retrieve the captured arguments
		final List<WbemSource> capturedWbemSources = wbemCaptor.getAllValues();

		assertNotNull(capturedWbemSources);
		assertEquals(1, capturedWbemSources.size());

		assertEquals("myQuery", wbemCaptor.getValue().getQuery());
		assertEquals("myNamespace", wbemCaptor.getValue().getNamespace());

		// WMI Request
		((JawkSource) source).setScript("""
				BEGIN {
				    FS=";"
				    OFS=";"
			    }

			    {
			    	requestArguments["query"] = "myQuery"
			    	requestArguments["namespace"] = "myNamespace"
				    print executeWmiRequest(requestArguments)
				}
			""");
		doReturn(SourceResult.ofTable(List.of(List.of("result1", "result2")))).when(sourceProcessorMock)
			.process(any(WmiSource.class));

		// Create an ArgumentCaptor for capturing HttpSource arguments
		final ArgumentCaptor<WmiSource> wmiCaptor = ArgumentCaptor.forClass(WmiSource.class);

		assertEquals(
			SourceResult.ofText("result1;result2;\n"),
			jawkExtension.processSource(source, CONNECTOR_ID, telemetryManager, sourceProcessorMock)
		);

		// Verify and capture the arguments
		verify(sourceProcessorMock).process(wmiCaptor.capture());

		// Retrieve the captured arguments
		final List<WmiSource> capturedWmiSources = wmiCaptor.getAllValues();

		assertNotNull(capturedWmiSources);
		assertEquals(1, capturedWmiSources.size());

		assertEquals("myQuery", wmiCaptor.getValue().getQuery());
		assertEquals("myNamespace", wmiCaptor.getValue().getNamespace());

		// SNMP Get Request
		((JawkSource) source).setScript("""
				BEGIN {
				    FS=";"
				    OFS=";"
			    }

			    {
			    	requestArguments["oid"] = "1.2.3.4.5.6"
				    print executeSnmpGet(requestArguments)
				}
			""");

		// The value comes back as it is, without a separator after it
		doReturn(SourceResult.ofText("result1;result2")).when(sourceProcessorMock).process(any(SnmpGetSource.class));

		// Create an ArgumentCaptor for capturing HttpSource arguments
		final ArgumentCaptor<SnmpGetSource> snmpGetCaptor = ArgumentCaptor.forClass(SnmpGetSource.class);

		assertEquals(
			SourceResult.ofText("result1;result2\n"),
			jawkExtension.processSource(source, CONNECTOR_ID, telemetryManager, sourceProcessorMock)
		);

		// Verify and capture the arguments
		verify(sourceProcessorMock).process(snmpGetCaptor.capture());

		// Retrieve the captured arguments
		final List<SnmpGetSource> capturedSnmpGetSources = snmpGetCaptor.getAllValues();

		assertNotNull(capturedSnmpGetSources);
		assertEquals(1, capturedSnmpGetSources.size());

		assertEquals("1.2.3.4.5.6", snmpGetCaptor.getValue().getOid());

		// SNMP Table Request
		((JawkSource) source).setScript("""
				BEGIN {
				    FS=";"
				    OFS=";"
			    }

			    {
			    	requestArguments["oid"] = "1.2.3.4.5.6"
			    	requestArguments["selectColumns"] = "1"
				    print executeSnmpTable(requestArguments)
				}
			""");
		doReturn(SourceResult.ofTable(List.of(List.of("result1", "result2")))).when(sourceProcessorMock)
			.process(any(SnmpTableSource.class));

		// Create an ArgumentCaptor for capturing HttpSource arguments
		final ArgumentCaptor<SnmpTableSource> snmpTableCaptor = ArgumentCaptor.forClass(SnmpTableSource.class);

		assertEquals(
			SourceResult.ofText("result1;result2;\n"),
			jawkExtension.processSource(source, CONNECTOR_ID, telemetryManager, sourceProcessorMock)
		);

		// Verify and capture the arguments
		verify(sourceProcessorMock).process(snmpTableCaptor.capture());

		// Retrieve the captured arguments
		final List<SnmpTableSource> capturedSnmpTableSources = snmpTableCaptor.getAllValues();

		assertNotNull(capturedSnmpTableSources);
		assertEquals(1, capturedSnmpTableSources.size());

		assertEquals("1.2.3.4.5.6", snmpTableCaptor.getValue().getOid());
		assertEquals(List.of("1"), snmpTableCaptor.getValue().getSelectColumns());

		// getVariable() is gone: a script that calls it does not compile
		assertThrows(
			AwkException.class,
			() -> AwkExecutor.compile(
				"BEGIN { print getVariable(\"x\") }",
				AwkExecutor.newAwk(null, MetricsHubExtensionForJawk.builder().build())
			)
		);
	}

	/**
	 * <code>hostTime()</code> is <code>systime()</code> on the clock of the host whose source runs.
	 */
	@Test
	void testHostTimeIsOnTheClockOfTheHost() {
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(HostConfiguration.builder().hostname("test-host").hostId("test-host").build())
			.hostProperties(HostProperties.builder().clockOffset(7200L).build())
			.build();
		final JawkSource source = JawkSource.builder().script("BEGIN { printf \"%d\", hostTime() - systime() }").build();

		// systime() is read last, maybe in the next second
		final String difference = new JawkSourceExtension().processSource(
			source,
			CONNECTOR_ID,
			telemetryManager,
			sourceProcessorMock
		).getText();
		assertTrue(difference.equals("7200") || difference.equals("7199"), difference);
	}

	/**
	 * An input that is a single source reference is read as that source is (#1559): a table structured (a ";"
	 * inside a cell stays in its field), a text the traditional way; with <code>output: table</code> each print is a
	 * row (#1511). The deprecated <code>inputFormat</code> is ignored.
	 */
	@Test
	void testProcessSourceWithTableInputAndOutput() throws Exception {
		final String inputRef = "${source::monitors.enclosure.discovery.sources.raw}";
		final String textRef = "${source::monitors.enclosure.discovery.sources.text}";
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(HostConfiguration.builder().hostname("test-host").hostId("test-host").build())
			.hostProperties(HostProperties.builder().build())
			.build();
		telemetryManager.getHostProperties()
			.getConnectorNamespace(CONNECTOR_ID)
			.addSourceResult(
				inputRef,
				SourceResult.ofTable(List.of(List.of("fan1", "x;y", "3000"), List.of("fan2", "z", "0")))
			);
		telemetryManager.getHostProperties()
			.getConnectorNamespace(CONNECTOR_ID)
			.addSourceResult(textRef, SourceResult.ofText("fan1 x;y 3000\nfan2 z 0\n"));

		final JawkSource source = JawkSource.builder()
			.input(inputRef)
			.output(ContentType.TABLE)
			.script("$3 > 0 { print $1, $2, $3 / 60, NF }")
			.build();
		// The substitutions, such as the row of an executeForEachEntryOf, apply to the input reference (the source
		// updater skips the expansion of the reference into the source's text: the extension resolves it)
		final JawkSource perEntry = JawkSource.builder()
			.input("${source::monitors.enclosure.discovery.sources.$1}")
			.script("{ print }")
			.build();
		perEntry.update(value -> value == null ? null : value.replace("$1", "raw"));
		assertEquals(inputRef, perEntry.getInput());

		final SourceResult result = new JawkSourceExtension().processSource(
			source,
			CONNECTOR_ID,
			telemetryManager,
			sourceProcessorMock
		);
		assertEquals(SourceResult.ofTable(List.of(List.of("fan1", "x;y", "50", "3"))), result);

		// A text source, read the traditional way, whatever the deprecated inputFormat says
		final JawkSource fromText = JsonHelper.buildYamlMapper()
			.readValue(
				"type: awk\ninputFormat: table\noutput: table\ninput: '" + textRef + "'\nscript: '$3 > 0 { print $1, $2, NF }'",
				JawkSource.class
			);
		assertEquals(
			SourceResult.ofTable(List.of(List.of("fan1", "x;y", "3"))),
			new JawkSourceExtension().processSource(fromText, CONNECTOR_ID, telemetryManager, sourceProcessorMock)
		);

		// Text output of a table input: the printed lines
		final JawkSource textOutput = JawkSource.builder().input(inputRef).script("{ print $1 \";\" NF }").build();
		assertEquals(
			SourceResult.ofText("fan1;3\nfan2;3\n"),
			new JawkSourceExtension().processSource(textOutput, CONNECTOR_ID, telemetryManager, sourceProcessorMock)
		);

		// With output: table, a bare print writes the cells (#1566), print $0 one cell: the cells joined with FS
		final JawkSource barePrint = JawkSource.builder()
			.input(inputRef)
			.output(ContentType.TABLE)
			.script("{ print; print $0 }")
			.build();
		assertEquals(
			SourceResult.ofTable(
				List.of(
					List.of("fan1", "x;y", "3000"),
					List.of("fan1 x;y 3000"),
					List.of("fan2", "z", "0"),
					List.of("fan2 z 0")
				)
			),
			new JawkSourceExtension().processSource(barePrint, CONNECTOR_ID, telemetryManager, sourceProcessorMock)
		);

		// With output: text, a bare print writes $0, as the awk compute reads the same table
		final JawkSource barePrintText = JawkSource.builder().input(inputRef).script("{ print }").build();
		assertEquals(
			SourceResult.ofText("fan1 x;y 3000\nfan2 z 0\n"),
			new JawkSourceExtension().processSource(barePrintText, CONNECTOR_ID, telemetryManager, sourceProcessorMock)
		);
		final SourceResult computed = SourceResult.ofTable(
			List.of(List.of("fan1", "x;y", "3000"), List.of("fan2", "z", "0"))
		);
		ComputeProcessor.builder()
			.hostname(telemetryManager.getHostname())
			.sourceResult(computed)
			.build()
			.process(Awk.builder().script("{ print }").build());
		assertEquals(SourceResult.ofText("fan1 x;y 3000\nfan2 z 0\n"), computed);

		// The text written from a table input never holds CRLF
		final JawkSource crlf = JawkSource.builder().input(inputRef).script("BEGIN { print \"a\\r\\nb\" }").build();
		final SourceResult crlfResult = new JawkSourceExtension().processSource(
			crlf,
			CONNECTOR_ID,
			telemetryManager,
			sourceProcessorMock
		);
		assertEquals(SourceResult.ofText("a\nb\n"), crlfResult);

		// An unknown input source gives no record
		final JawkSource unknown = JawkSource.builder()
			.input("${source::monitors.enclosure.discovery.sources.missing}")
			.output(ContentType.TABLE)
			.script("{ print $1 } END { print \"end\" }")
			.build();
		assertEquals(
			SourceResult.ofTable(List.of(List.of("end"))),
			new JawkSourceExtension().processSource(unknown, CONNECTOR_ID, telemetryManager, sourceProcessorMock)
		);

		// A table output prints its numbers with 15 significant digits (#1649), a text output with 6
		final JawkSource ofmtTable = JawkSource.builder()
			.input(inputRef)
			.output(ContentType.TABLE)
			.script("$3 > 0 { print $3 / 9000, 2.5, $3 }")
			.build();
		assertEquals(
			SourceResult.ofTable(List.of(List.of("0.333333333333333", "2.5", "3000"))),
			new JawkSourceExtension().processSource(ofmtTable, CONNECTOR_ID, telemetryManager, sourceProcessorMock)
		);
		final JawkSource ofmtText = JawkSource.builder().input(inputRef).script("$3 > 0 { print $3 / 9000 }").build();
		assertEquals(
			SourceResult.ofText("0.333333\n"),
			new JawkSourceExtension().processSource(ofmtText, CONNECTOR_ID, telemetryManager, sourceProcessorMock)
		);

		// An empty table output stays a table
		final JawkSource empty = JawkSource.builder().input(inputRef).output(ContentType.TABLE).script("BEGIN { }").build();
		final SourceResult emptyResult = new JawkSourceExtension().processSource(
			empty,
			CONNECTOR_ID,
			telemetryManager,
			sourceProcessorMock
		);
		assertEquals(SourceResult.ofTable(List.of()), emptyResult);
	}

	/**
	 * The text of a host that answers with CRLF is read with LF line endings: no field ends with a carriage return.
	 */
	@Test
	void testProcessSourceWithCrlfTextInput() {
		final TelemetryManager telemetryManager = buildTelemetryManager(SourceResult.ofText("a b\r\nc d\r\n"));

		final Source source = JawkSource.builder()
			.type("awk")
			.input("${source::monitors.system.discovery.sources.source_one}")
			.script("{ print $NF \";\" $1 }")
			.build();

		final SourceResult result = new JawkSourceExtension().processSource(
			source,
			CONNECTOR_ID,
			telemetryManager,
			sourceProcessorMock
		);

		assertEquals("b;a\nd;c\n", result.getText());
	}

	/**
	 * A persistent awk source keeps its globals from one run to the next, on its host, for each monitor; the copy that
	 * runs keeps the flag.
	 */
	@Test
	void testProcessPersistentSource() {
		final TelemetryManager telemetryManager = buildTelemetryManager(SourceResult.ofText("a\nb\n"));
		final Source source = JawkSource.builder()
			.type("awk")
			.key("${source::monitors.system.collect.sources.counter}")
			.input("${source::monitors.system.discovery.sources.source_one}")
			.script("{ n++ } END { print n }")
			.persistent(true)
			.build()
			.copy();
		final JawkSourceExtension extension = new JawkSourceExtension();

		assertEquals("2\n", extension.processSource(source, CONNECTOR_ID, telemetryManager, sourceProcessorMock).getText());
		assertEquals("4\n", extension.processSource(source, CONNECTOR_ID, telemetryManager, sourceProcessorMock).getText());

		// Another monitor of a job that runs once per monitor
		when(sourceProcessorMock.getMonitorId()).thenReturn("m1");
		assertEquals("2\n", extension.processSource(source, CONNECTOR_ID, telemetryManager, sourceProcessorMock).getText());

		// Another host
		final TelemetryManager other = buildTelemetryManager(SourceResult.ofText("a\nb\n"));
		assertEquals("2\n", extension.processSource(source, CONNECTOR_ID, other, sourceProcessorMock).getText());

		// Not persistent: every run starts with no variable
		((JawkSource) source).setPersistent(false);
		assertEquals("2\n", extension.processSource(source, CONNECTOR_ID, telemetryManager, sourceProcessorMock).getText());
		assertEquals("2\n", extension.processSource(source, CONNECTOR_ID, telemetryManager, sourceProcessorMock).getText());
	}

	@Test
	void testIsValidSource() {
		final JawkSourceExtension jawkExtension = new JawkSourceExtension();
		assertFalse(jawkExtension.isValidSource(new IpmiSource()));
		assertTrue(jawkExtension.isValidSource(new JawkSource()));
	}

	/**
	 * A variable whose value is a source reference is exposed to the script as an array of rows, addressed as
	 * <code>myVariable[row][column]</code> with zero-based indexes.
	 */
	@Test
	void testProcessSourceWithSourceResultVariable() {
		final List<List<String>> table = Arrays.asList(Arrays.asList("FOO", "1", "2"), Arrays.asList("BAR", "10", "20"));
		final TelemetryManager telemetryManager = buildTelemetryManager(SourceResult.ofTable(table));

		final Source source = JawkSource.builder()
			.type("awk")
			// No input: the script reads everything from the variable
			.variables(Map.of("aTable", "${source::monitors.system.discovery.sources.source_one}"))
			.script("""
					BEGIN {
					    for (row = 0; row < length(aTable); row++) {
					        print aTable[row][0] ";" aTable[row][2] ";"
					    }
					}
				""")
			.build();

		final SourceResult result = new JawkSourceExtension().processSource(
			source,
			CONNECTOR_ID,
			telemetryManager,
			sourceProcessorMock
		);

		assertEquals(SourceResult.ofText("FOO;2;\nBAR;20;\n"), result);
	}

	/**
	 * A variable whose value is not a source reference is exposed as a scalar, which also covers the AWK special
	 * variables such as FS.
	 */
	@Test
	void testProcessSourceWithScalarVariables() {
		final TelemetryManager telemetryManager = buildTelemetryManager(SourceResult.ofText("unused"));

		final Source source = JawkSource.builder()
			.type("awk")
			.input("a|b|c")
			.variables(Map.of("FS", "|", "someConstant", "365.25"))
			.script("{ print $2 \";\" someConstant * 2 \";\" }")
			.build();

		final SourceResult result = new JawkSourceExtension().processSource(
			source,
			CONNECTOR_ID,
			telemetryManager,
			sourceProcessorMock
		);

		assertEquals(SourceResult.ofText("b;730.5;\n"), result);
	}

	/**
	 * The awk source fails with the error of a request of its script that failed, and with what its
	 * <code>exitCodes</code> say of the code of a script that exits with a code other than 0 (#1672).
	 */
	@Test
	void testProcessSourceFailsWithItsScript() {
		final TelemetryManager telemetryManager = buildTelemetryManager(SourceResult.ofText("unused"));
		when(sourceProcessorMock.process(any(HttpSource.class))).thenReturn(
			SourceResult.failed("HTTP GET /a: Connection refused")
		);
		final JawkSource source = JawkSource.builder()
			.type("awk")
			.script("BEGIN { args[\"method\"] = \"get\"; args[\"path\"] = \"/a\"; print executeHttpRequest(args) }")
			.build();

		assertEquals(
			SourceResult.failed("Awk script: HTTP GET /a: Connection refused"),
			new JawkSourceExtension().processSource(source, CONNECTOR_ID, telemetryManager, sourceProcessorMock)
		);

		source.setScript("BEGIN { print \"partial\"; exit 3 }");
		assertEquals(
			SourceResult.failed("Awk script: Unspecified error (exit code 3)"),
			new JawkSourceExtension().processSource(source, CONNECTOR_ID, telemetryManager, sourceProcessorMock)
		);

		source.setExitCodes(Map.of(3, "Login refused"));
		assertEquals(
			SourceResult.failed("Awk script: Login refused (exit code 3)"),
			new JawkSourceExtension().processSource(source, CONNECTOR_ID, telemetryManager, sourceProcessorMock)
		);
	}

	/**
	 * The awk source runs in the Jawk sandbox: a script that runs a command is rejected and gives an empty result.
	 */
	@Test
	void testProcessSourceInSandbox() {
		final TelemetryManager telemetryManager = buildTelemetryManager(SourceResult.ofText("unused"));

		final Source source = JawkSource.builder()
			.type("awk")
			.script("BEGIN { system(\"echo x\"); print \"done\" }")
			.build();

		assertTrue(
			(new JawkSourceExtension().processSource(source, CONNECTOR_ID, telemetryManager, sourceProcessorMock)).isFailed()
		);
	}

	/**
	 * An awk source can call the gawk functions (Jawk's GawkExtension) next to the MetricsHub ones.
	 */
	@Test
	void testProcessSourceWithGawkFunctions() {
		final TelemetryManager telemetryManager = buildTelemetryManager(SourceResult.ofText("unused"));

		final Source source = JawkSource.builder()
			.type("awk")
			.input("b a")
			.script(
				"{ h[$1]; h[$2]; n = asorti(h, sorted); print n \";\" sorted[1] \";\" gensub(/a/, \"x\", \"g\", $0) \";\" " +
					"strtonum(\"0x1F\") \";\" join(\"-\", $1, $2) }"
			)
			.build();

		final SourceResult result = new JawkSourceExtension().processSource(
			source,
			CONNECTOR_ID,
			telemetryManager,
			sourceProcessorMock
		);

		assertEquals(SourceResult.ofText("2;a;b x;31;b-a\n"), result);
	}

	/**
	 * A variable referencing a source that was never computed must not fail the whole source: the variable is exposed
	 * as an empty array.
	 */
	@Test
	void testProcessSourceWithUnknownSourceVariable() {
		final TelemetryManager telemetryManager = buildTelemetryManager(SourceResult.ofText("unused"));

		final Source source = JawkSource.builder()
			.type("awk")
			.variables(Map.of("aTable", "${source::monitors.system.discovery.sources.unknown}"))
			.script("BEGIN { print \"rows=\" length(aTable) \";\" }")
			.build();

		final SourceResult result = new JawkSourceExtension().processSource(
			source,
			CONNECTOR_ID,
			telemetryManager,
			sourceProcessorMock
		);

		assertEquals(SourceResult.ofText("rows=0;\n"), result);
	}

	/**
	 * A text source is exposed as its table: the text split on semicolons (asTable).
	 */
	@Test
	void testProcessSourceWithTextVariable() {
		final TelemetryManager telemetryManager = buildTelemetryManager(SourceResult.ofText("alpha;beta;gamma"));

		final Source source = JawkSource.builder()
			.type("awk")
			.variables(Map.of("aTable", "${source::monitors.system.discovery.sources.source_one}"))
			.script("BEGIN { print length(aTable) \";\" aTable[0][1] \";\" }")
			.build();

		final SourceResult result = new JawkSourceExtension().processSource(
			source,
			CONNECTOR_ID,
			telemetryManager,
			sourceProcessorMock
		);

		assertEquals(SourceResult.ofText("1;beta;\n"), result);
	}

	/**
	 * Every reference kind resolves inside a variable, in the one pass AwkVariableHelper performs: the resource
	 * attribute, the mono-instance monitor attribute, and the source reference that becomes an array.
	 */
	@Test
	void testProcessSourceResolvesEveryReferenceKindInVariables() {
		final List<List<String>> table = Arrays.asList(Arrays.asList("FOO", "1"), Arrays.asList("BAR", "2"));

		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname("test-host")
					.hostId("test-host")
					.attributes(Map.of("host.name", "my-host"))
					.build()
			)
			.build();

		final HostProperties hostProperties = HostProperties.builder().build();
		hostProperties.getConnectorNamespace(CONNECTOR_ID)
			.addSourceResult("${source::monitors.system.discovery.sources.source_one}", SourceResult.ofTable(table));
		telemetryManager.setHostProperties(hostProperties);

		// The mono-instance attributes travel on the SourceProcessor
		doReturn(Map.of("id", "monitor-42")).when(sourceProcessorMock).getAttributes();

		final Map<String, String> variables = new LinkedHashMap<>();
		variables.put("resourceAttr", "${resource.attribute::host.name}");
		variables.put("monoInstance", "${attribute::id}");
		variables.put("aTable", "${source::monitors.system.discovery.sources.source_one}");

		final Source source = JawkSource.builder().type("awk").variables(variables).script("""
				BEGIN {
				    print resourceAttr ";" monoInstance ";" aTable[1][0] ";"
				}
			""").build();

		final SourceResult result = new JawkSourceExtension().processSource(
			source,
			CONNECTOR_ID,
			telemetryManager,
			sourceProcessorMock
		);

		assertEquals(
			SourceResult.ofText("my-host;monitor-42;BAR;\n"),
			result,
			"The resource attribute, the mono-instance attribute and the source table must all resolve"
		);
	}

	/**
	 * Build a {@link TelemetryManager} exposing the given source table under the <code>source_one</code> reference.
	 *
	 * @param sourceResult The source table to register in the connector namespace.
	 * @return A new {@link TelemetryManager} instance.
	 */
	private static TelemetryManager buildTelemetryManager(final SourceResult sourceResult) {
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(HostConfiguration.builder().hostname("test-host").hostId("test-host").build())
			.build();

		final HostProperties hostProperties = HostProperties.builder().build();

		hostProperties.getConnectorNamespace(CONNECTOR_ID)
			.addSourceResult("${source::monitors.system.discovery.sources.source_one}", sourceResult);

		telemetryManager.setHostProperties(hostProperties);

		return telemetryManager;
	}
}
