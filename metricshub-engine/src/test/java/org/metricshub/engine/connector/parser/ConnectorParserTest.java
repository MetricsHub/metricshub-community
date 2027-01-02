package org.metricshub.engine.connector.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.monitor.MonitorJob;
import org.metricshub.engine.connector.model.monitor.SimpleMonitorJob;
import org.metricshub.engine.connector.model.monitor.StandardMonitorJob;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.connector.model.monitor.task.source.TableJoinSource;
import org.metricshub.engine.connector.model.monitor.task.source.TableUnionSource;
import org.metricshub.engine.connector.model.monitor.task.source.WbemSource;
import org.metricshub.engine.connector.model.monitor.task.source.WmiSource;
import org.metricshub.engine.connector.model.tool.ConnectorTool;
import org.metricshub.engine.connector.model.tool.ToolResult;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolParameter;

class ConnectorParserTest {

	private static final Path RESOURCES_TEST_FILES_PATH = Path.of("src/test/resources/test-files");

	@Test
	void testExtendsManagementArrayObjectsDepthExtends() throws IOException {
		new ConnectorParserExtendsManagement("arrayObjectsDepthExtends").test();
	}

	@Test
	void testExtendsManagementArrayObjectsMerge() throws IOException {
		new ConnectorParserExtendsManagement("arrayObjectsMerge").test();
	}

	@Test
	void testExtendsManagementArrayObjectsMergeOneExtends() throws IOException {
		new ConnectorParserExtendsManagement("arrayObjectsMergeOneExtends").test();
	}

	/**
	 * The flag of a criterion that verifies the credentials is kept through extends
	 */
	@Test
	void testExtendsManagementAuthenticationCheck() throws IOException {
		new ConnectorParserExtendsManagement("authenticationCheck").test();
	}

	@Test
	void testExtendsManagementMergeObjects() throws IOException {
		new ConnectorParserExtendsManagement("mergeObjects").test();
	}

	@Test
	void testExtendsManagementMergeObjectsOneExtends() throws IOException {
		new ConnectorParserExtendsManagement("mergeObjectsOneExtends").test();
	}

	@Test
	void testExtendsManagementOverwriteArraysSimpleValues() throws IOException {
		new ConnectorParserExtendsManagement("overwriteArraysSimpleValues").test();
	}

	@Test
	void testExtendsManagementOverwriteArraysSimpleValuesOneExtends() throws IOException {
		new ConnectorParserExtendsManagement("overwriteArraysSimpleValuesOneExtends").test();
	}

	@Test
	void testExtendsReplacesTheOtherSpellingOfTheMappingTable() throws IOException {
		final ObjectMapper yaml = JsonHelper.buildYamlMapper();
		final String legacy = "monitors: { disk: { discovery: { mapping: { source: '${source::disks}', attributes: { id: $1 } } } } }";
		final String named = "monitors: { disk: { discovery: { mapping: { forEachRowOf: '${source::disks}' } } } }";

		// The extended connector writes source, the connector that extends it writes forEachRowOf
		JsonNode mapping = ExtendsProcessor.merge(yaml.readTree(legacy), yaml.readTree(named))
			.at("/monitors/disk/discovery/mapping");
		assertEquals("${source::disks}", mapping.get("forEachRowOf").asText());
		assertFalse(mapping.has("source"));
		assertEquals("$1", mapping.at("/attributes/id").asText());

		// And the reverse
		mapping = ExtendsProcessor.merge(yaml.readTree(named), yaml.readTree(legacy))
			.at("/monitors/disk/discovery/mapping");
		assertEquals("${source::disks}", mapping.get("source").asText());
		assertFalse(mapping.has("forEachRowOf"));

		// A connector that writes both keeps both: its mapping is refused later
		mapping = ExtendsProcessor.merge(
			yaml.readTree(legacy),
			yaml.readTree("monitors: { disk: { discovery: { mapping: { forEachRowOf: '${source::disks}', source: x } } } }")
		).at("/monitors/disk/discovery/mapping");
		assertTrue(mapping.has("source") && mapping.has("forEachRowOf"));

		// forEachEntryOf is a third spelling. What reads the entries of an object goes with it, the condition too
		final String entries = "monitors: { disk: { discovery: { mapping: { forEachEntryOf: x, entries: /a, entryAs: b, where: = 1 } } } }";
		mapping = ExtendsProcessor.merge(yaml.readTree(entries), yaml.readTree(named))
			.at("/monitors/disk/discovery/mapping");
		assertEquals("{\"forEachRowOf\":\"${source::disks}\"}", mapping.toString());
		mapping = ExtendsProcessor.merge(yaml.readTree(legacy), yaml.readTree(entries))
			.at("/monitors/disk/discovery/mapping");
		assertFalse(mapping.has("source"));
		assertEquals("/a", mapping.get("entries").asText());
		// The path alone changes
		mapping = ExtendsProcessor.merge(
			yaml.readTree(entries),
			yaml.readTree("monitors: { disk: { discovery: { mapping: { entries: /c } } } }")
		).at("/monitors/disk/discovery/mapping");
		assertEquals(
			"{\"forEachEntryOf\":\"x\",\"entries\":\"/c\",\"entryAs\":\"b\",\"where\":\"= 1\"}",
			mapping.toString()
		);

		// Outside a mapping they are names like any other: a source named source does not remove one named forEachRowOf
		final JsonNode sources = ExtendsProcessor.merge(
			yaml.readTree(
				"monitors: { disk: { discovery: { sources: { forEachRowOf: { type: http }, source: { type: http } } } } }"
			),
			yaml.readTree(
				"monitors: { disk: { discovery: { sources: { forEachRowOf: { path: /a }, source: { path: /b } } } } }"
			)
		).at("/monitors/disk/discovery/sources");
		assertEquals("http", sources.at("/forEachRowOf/type").asText());
		assertEquals("/a", sources.at("/forEachRowOf/path").asText());
		assertEquals("http", sources.at("/source/type").asText());
		assertEquals("/b", sources.at("/source/path").asText());
	}

	@Test
	void testConstantsManagement() throws IOException {
		new ConnectorParserConstantsManagement("management").test();
	}

	@Test
	void testCompiledFilenameUpdate() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement("connector").parse("connector");
		assertEquals("connector", connector.getConnectorIdentity().getCompiledFilename());
	}

	@Test
	void testAvailableSourceUpdate() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement("connector/management/availableUpdate").parse(
			"availableSources"
		);
		assertEquals(
			Set.of(WmiSource.class, WbemSource.class, TableJoinSource.class, TableUnionSource.class),
			connector.getSourceTypes()
		);
	}

	@Test
	void testMonitorTaskSourceDepUpdateUseCase1() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement(
			"connector/management/monitorTaskSourceDep/useCase1"
		).parse("sourceDep");

		final StandardMonitorJob monitorJob = (StandardMonitorJob) connector.getMonitors().get("enclosure");

		final List<Set<String>> expected = buildUseCase1Dependency();

		assertEquals(expected, monitorJob.getDiscovery().getSourceDep());

		assertEquals(List.of(Set.of("source(1)")), monitorJob.getCollect().getSourceDep());
	}

	@Test
	void testToolsParsing() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement("connector/management/tools").parse("tools");

		final ConnectorTool reboot = connector.getTools().get("reboot");
		assertNotNull(reboot);
		assertEquals("Reboots the server.", reboot.getDescription());
		assertTrue(reboot.isDestructive());
		assertEquals(
			new ToolParameter(
				"string",
				"GracefulRestart or ForceRestart",
				false,
				"GracefulRestart",
				null,
				List.of("GracefulRestart", "ForceRestart")
			),
			reboot.getParameters().get("mode")
		);

		// Source keys, relative references and dependencies are resolved like a monitor job's
		assertEquals("${source::tools.reboot.sources.reset}", reboot.getSources().get("reset").getKey());
		assertEquals(
			List.of("${source::tools.reboot.sources.reset}"),
			((TableUnionSource) reboot.getSources().get("status")).getTables()
		);
		assertEquals(new ToolResult("${source::tools.reboot.sources.status}", List.of("status")), reboot.getResult());
		assertEquals(List.of(Set.of("reset"), Set.of("status")), reboot.getSourceDep());

		// The argument placeholders are left for the invocation, the escaped one included
		assertEquals(
			"{\"ResetType\": \"${param::mode}\", \"Comment\": \"${esc(json)::param::comment}\"}",
			((HttpSource) reboot.getSources().get("reset")).getBody()
		);

		// The plain string parameters take the default pattern
		final ToolDefinition definition = reboot.toDefinition("reboot", Map.of());
		assertEquals(new ToolDefinition("reboot", "Reboots the server.", definition.parameters(), true), definition);
		assertEquals(reboot.getParameters().get("mode"), definition.parameters().get("mode"));
		assertEquals(ToolParameter.DEFAULT_PATTERN, definition.parameters().get("comment").pattern());
	}

	@Test
	void testMonitorTaskSourceDepUpdateUseCase2() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement(
			"connector/management/monitorTaskSourceDep/useCase2"
		).parse("sourceDep");

		final StandardMonitorJob monitorJob = (StandardMonitorJob) connector.getMonitors().get("enclosure");

		final List<Set<String>> expected = buildUseCase2Dependency();

		assertEquals(expected, monitorJob.getDiscovery().getSourceDep());
	}

	@Test
	void testMonitorTaskSourceDepUpdateUseCase3() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement(
			"connector/management/monitorTaskSourceDep/useCase3"
		).parse("sourceDep");

		final StandardMonitorJob monitorJob = (StandardMonitorJob) connector.getMonitors().get("enclosure");

		final List<Set<String>> expected = buildUseCase3Dependency();

		assertEquals(expected, monitorJob.getDiscovery().getSourceDep());
	}

	@Test
	void testMonitorTaskSourceDepUpdateUseCase4() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement(
			"connector/management/monitorTaskSourceDep/useCase4"
		).parse("sourceDep");

		final StandardMonitorJob monitorJob = (StandardMonitorJob) connector.getMonitors().get("enclosure");

		final List<Set<String>> expected = buildUseCase4Dependency();

		assertEquals(expected, monitorJob.getDiscovery().getSourceDep());
	}

	@Test
	void testMonitorTaskSourceDepUpdateUseCase5() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement(
			"connector/management/monitorTaskSourceDep/useCase5"
		).parse("sourceDep");

		final StandardMonitorJob monitorJob = (StandardMonitorJob) connector.getMonitors().get("enclosure");

		final List<Set<String>> expected = buildUseCase5MultiCollectDependency();

		assertEquals(expected, monitorJob.getCollect().getSourceDep());
	}

	@Test
	void testMonitorTaskSourceDepUpdateUseCase6() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement(
			"connector/management/monitorTaskSourceDep/useCase6"
		).parse("sourceDep");

		final SimpleMonitorJob monitorJob = (SimpleMonitorJob) connector.getMonitors().get("enclosure");

		final List<Set<String>> expected = buildUseCase6Dependency();

		assertEquals(expected, monitorJob.getSimple().getSourceDep());
	}

	@Test
	void testMonitorTaskSourceDepUpdateUseCase7() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement(
			"connector/management/monitorTaskSourceDep/useCase7"
		).parse("sourceDep");

		final StandardMonitorJob monitorJob = (StandardMonitorJob) connector.getMonitors().get("enclosure");

		final List<Set<String>> expected = buildUseCase7MultiCollectDependency();

		assertEquals(expected, monitorJob.getCollect().getSourceDep());
	}

	@Test
	void testMonitorTaskSourceDepUpdateUseCase8() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement(
			"connector/management/monitorTaskSourceDep/useCase8"
		).parse("sourceDep");

		final StandardMonitorJob monitorJob = (StandardMonitorJob) connector.getMonitors().get("enclosure");

		final List<Set<String>> expected = buildUseCase8MultiCollectDependency();

		assertEquals(expected, monitorJob.getCollect().getSourceDep());
	}

	@Test
	void testMonitorTaskSourceDepUpdateUseCase9() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement(
			"connector/management/monitorTaskSourceDep/useCase9"
		).parse("sourceDep");

		final StandardMonitorJob monitorJob = (StandardMonitorJob) connector.getMonitors().get("enclosure");

		final List<Set<String>> expected = buildUseCase9MultiCollectDependency();

		assertEquals(expected, monitorJob.getCollect().getSourceDep());
	}

	@Test
	void testMonitorTaskSourceDepUpdateUseCase10() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement(
			"connector/management/monitorTaskSourceDep/useCase10"
		).parse("sourceDep");

		final StandardMonitorJob monitorJob = (StandardMonitorJob) connector.getMonitors().get("enclosure");

		final List<Set<String>> expected = buildUseCase10MultiCollectDependency();

		assertEquals(expected, monitorJob.getCollect().getSourceDep());
	}

	@Test
	void testMonitorTaskSourceDepUpdateUseCase11() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement(
			"connector/management/monitorTaskSourceDep/useCase11"
		).parse("sourceDep");

		final StandardMonitorJob monitorJob = (StandardMonitorJob) connector.getMonitors().get("enclosure");

		final List<Set<String>> expected = buildUseCase11MultiCollectDependency();

		assertEquals(expected, monitorJob.getCollect().getSourceDep());
	}

	@Test
	void testMonitorTaskSourceDepUpdateUseCase12() {
		// A copy of a source the connector does not have: the connector does not load
		final IOException error = assertThrows(
			IOException.class,
			() -> new ConnectorParserUpdateManagement("connector/management/monitorTaskSourceDep/useCase12").parse(
				"sourceDep"
			)
		);
		assertTrue(error.getMessage().contains("UNRESOLVED_REFERENCE"), error.getMessage());
	}

	@Test
	void testMonitorTaskSourceDepUpdateUseCase13() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement(
			"connector/management/monitorTaskSourceDep/useCase13"
		).parse("sourceDep");

		final StandardMonitorJob monitorJob = (StandardMonitorJob) connector.getMonitors().get("enclosure");

		final List<Set<String>> expected = buildUseCase13Dependency();

		assertEquals(expected, monitorJob.getDiscovery().getSourceDep());
	}

	@Test
	void testBeforeAllSourceDepUpdateUseCase1() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement("connector/management/beforeAllSourceDep/useCase1")
			.parse("sourceDep");

		final List<Set<String>> expected = buildUseCase1Dependency();

		assertEquals(expected, connector.getBeforeAllSourceDep());
	}

	@Test
	void testBeforeAllSourceDepUpdateUseCase2() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement("connector/management/beforeAllSourceDep/useCase2")
			.parse("sourceDep");

		final List<Set<String>> expected = buildUseCase2Dependency();

		assertEquals(expected, connector.getBeforeAllSourceDep());
	}

	@Test
	void testBeforeAllSourceDepUpdateUseCase3() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement("connector/management/beforeAllSourceDep/useCase3")
			.parse("sourceDep");

		final List<Set<String>> expected = buildUseCase3Dependency();
		assertEquals(expected, connector.getBeforeAllSourceDep());
	}

	@Test
	void testBeforeAllSourceDepUpdateUseCase4() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement("connector/management/beforeAllSourceDep/useCase4")
			.parse("sourceDep");

		final List<Set<String>> expected = new ArrayList<>();
		final Set<String> level1 = new HashSet<>();
		// WMI query
		level1.add("source(1)");

		final Set<String> level2 = new HashSet<>();
		// WMI query with executeForEachEntryOf source(1)
		level2.add("source(2)");

		expected.add(level1);
		expected.add(level2);

		assertEquals(expected, connector.getBeforeAllSourceDep());
	}

	@Test
	void testAfterAllSourceDepUpdateUseCase1() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement("connector/management/afterAllSourceDep/useCase1")
			.parse("sourceDep");

		final List<Set<String>> expected = buildUseCase1Dependency();

		assertEquals(expected, connector.getAfterAllSourceDep());
	}

	@Test
	void testAfterAllSourceDepUpdateUseCase2() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement("connector/management/afterAllSourceDep/useCase2")
			.parse("sourceDep");

		final List<Set<String>> expected = buildUseCase2Dependency();

		assertEquals(expected, connector.getAfterAllSourceDep());
	}

	@Test
	void testAfterAllSourceDepUpdateUseCase3() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement("connector/management/afterAllSourceDep/useCase3")
			.parse("sourceDep");

		final List<Set<String>> expected = buildUseCase3Dependency();
		assertEquals(expected, connector.getAfterAllSourceDep());
	}

	@Test
	void testAfterAllSourceDepUpdateUseCase4() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement("connector/management/afterAllSourceDep/useCase4")
			.parse("sourceDep");

		final List<Set<String>> expected = new ArrayList<>();
		final Set<String> level1 = new HashSet<>();
		// WMI query
		level1.add("source(1)");

		final Set<String> level2 = new HashSet<>();
		// WMI query with executeForEachEntryOf source(1)
		level2.add("source(2)");

		expected.add(level1);
		expected.add(level2);

		assertEquals(expected, connector.getAfterAllSourceDep());
	}

	@Test
	void testSourceDepUpdateWithBeforeAllAndAfterAll() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement("connector/management/surroundingSourceDep").parse(
			"sourceDep"
		);

		final List<Set<String>> expectedAfterAllSourceDeps = buildUseCase1Dependency();

		assertEquals(expectedAfterAllSourceDeps, connector.getAfterAllSourceDep());

		final List<Set<String>> expectedBeforeAllSourceDeps = new ArrayList<>();
		final Set<String> levelOne = new HashSet<>();
		levelOne.add("source(10)");
		expectedBeforeAllSourceDeps.add(levelOne);
		assertEquals(expectedBeforeAllSourceDeps, connector.getBeforeAllSourceDep());
	}

	private List<Set<String>> buildUseCase1Dependency() {
		final List<Set<String>> expected = new ArrayList<>();
		final Set<String> level1 = new HashSet<>();
		// WBEM queries
		level1.add("source(1)");
		level1.add("source(2)");
		level1.add("source(3)");
		level1.add("source(5)");

		final Set<String> level2 = new HashSet<>();
		// TableUnion of source(2) and source(3)
		level2.add("source(4)");

		final Set<String> level3 = new HashSet<>();
		// tableJoin of source(1) and source(4)
		level3.add("source(6)");

		final Set<String> level4 = new HashSet<>();
		// tableJoin of source(6) and source(7)
		level4.add("source(7)");

		expected.add(level1);
		expected.add(level2);
		expected.add(level3);
		expected.add(level4);

		return expected;
	}

	private List<Set<String>> buildUseCase2Dependency() {
		final List<Set<String>> expected = new ArrayList<>();
		final Set<String> level1 = new HashSet<>();
		// WBEM queries
		level1.add("source(1)");
		level1.add("source(2)");
		level1.add("source(3)");
		level1.add("source(6)");

		final Set<String> level2 = new HashSet<>();
		// Copy of  source(3)
		level2.add("source(4)");

		final Set<String> level3 = new HashSet<>();
		// tableUnion of source(2) and source(4)
		level3.add("source(5)");

		final Set<String> level4 = new HashSet<>();
		// tableJoin of source(1) and source(5)
		level4.add("source(7)");

		final Set<String> level5 = new HashSet<>();
		// tableJoin of source(6) and source(7)
		level5.add("source(8)");

		expected.add(level1);
		expected.add(level2);
		expected.add(level3);
		expected.add(level4);
		expected.add(level5);

		return expected;
	}

	private List<Set<String>> buildUseCase3Dependency() {
		final List<Set<String>> expected = new ArrayList<>();
		final Set<String> level1 = new HashSet<>();
		// WBEM queries
		level1.add("source(1)");
		level1.add("source(2)");
		level1.add("source(3)");
		level1.add("source(6)");
		level1.add("source(9)");

		final Set<String> level2 = new HashSet<>();
		// Copy of source(3)
		level2.add("source(4)");
		// TableUnion of source(2) and source(3)
		level2.add("source(5)");

		final Set<String> level3 = new HashSet<>();
		// TableJoin of source(1) and source(5)
		level3.add("source(7)");
		// TableJoin of source(1) and source(4)
		level3.add("source(10)");

		final Set<String> level4 = new HashSet<>();
		// TableJoin of source(7) and source(6)
		level4.add("source(8)");
		// TableJoin of source(10) and source(9)
		level4.add("source(11)");

		final Set<String> level5 = new HashSet<>();
		// TableUnion of source(11) and source(8)
		level5.add("source(12)");

		expected.add(level1);
		expected.add(level2);
		expected.add(level3);
		expected.add(level4);
		expected.add(level5);

		return expected;
	}

	private List<Set<String>> buildUseCase4Dependency() {
		final List<Set<String>> expected = new ArrayList<>();
		final Set<String> level1 = new HashSet<>();
		// WMI query
		level1.add("source(1)");

		final Set<String> level2 = new HashSet<>();
		// WMI query with executeForEachEntryOf source(1)
		level2.add("source(2)");

		expected.add(level1);
		expected.add(level2);

		return expected;
	}

	private List<Set<String>> buildUseCase5MultiCollectDependency() {
		final List<Set<String>> expected = new ArrayList<>();
		final Set<String> level1 = new HashSet<>();
		// WBEM query
		level1.add("source(1)");
		// Copy of discovery source(6)
		level1.add("source(2)");

		final Set<String> level2 = new HashSet<>();
		// TableJoin of source(1) and source(2)
		level2.add("source(3)");

		expected.add(level1);
		expected.add(level2);

		return expected;
	}

	private List<Set<String>> buildUseCase6Dependency() {
		return buildUseCase1Dependency();
	}

	private List<Set<String>> buildUseCase7MultiCollectDependency() {
		return buildUseCase5MultiCollectDependency();
	}

	private List<Set<String>> buildUseCase8MultiCollectDependency() {
		final List<Set<String>> expected = new ArrayList<>();
		final Set<String> level1 = new HashSet<>();
		// Copy from a host job source(6)
		level1.add("myExternalSource");
		// Copy of discovery source(6)
		level1.add("source(2)");
		// WBEM query
		level1.add("source(1)");

		final Set<String> level2 = new HashSet<>();
		// TableJoin of source(1) and source(2)
		level2.add("source(3)");

		final Set<String> level3 = new HashSet<>();
		// TableUnion of myExternalSource and source(2) and source(3)
		level3.add("myUnionSource");

		expected.add(level1);
		expected.add(level2);
		expected.add(level3);

		return expected;
	}

	private List<Set<String>> buildUseCase9MultiCollectDependency() {
		final List<Set<String>> expected = new ArrayList<>();
		final Set<String> level1 = new HashSet<>();
		// TableUnion from foreign discovery sources
		level1.add("myUnionSource2");
		// Copy from a host job source(6)
		level1.add("myExternalSource");
		// Copy of discovery source(6)
		level1.add("source(2)");
		// WBEM query
		level1.add("source(1)");

		final Set<String> level2 = new HashSet<>();
		// TableJoin of source(1) and source(2)
		level2.add("source(3)");

		final Set<String> level3 = new HashSet<>();
		// TableUnion of myExternalSource and source(2) and source(3)
		level3.add("myUnionSource1");

		expected.add(level1);
		expected.add(level2);
		expected.add(level3);

		return expected;
	}

	private List<Set<String>> buildUseCase10MultiCollectDependency() {
		final List<Set<String>> expected = new ArrayList<>();
		final Set<String> level1 = new HashSet<>();
		// TableJoin from foreign discovery sources
		level1.add("tableJoin");
		// Copy from a host job source(6)
		level1.add("myExternalSource");
		// Copy of discovery source(6)
		level1.add("source(2)");
		// WBEM query
		level1.add("source(1)");

		final Set<String> level2 = new HashSet<>();
		// TableJoin of source(1) and source(2)
		level2.add("source(3)");

		final Set<String> level3 = new HashSet<>();
		// TableUnion of myExternalSource and source(2) and source(3)
		level3.add("myUnionSource");

		expected.add(level1);
		expected.add(level2);
		expected.add(level3);

		return expected;
	}

	private List<Set<String>> buildUseCase11MultiCollectDependency() {
		final List<Set<String>> expected = new ArrayList<>();
		final Set<String> level1 = new HashSet<>();
		// Copy from a host job source(6)
		level1.add("myExternalSource");
		// Copy of discovery source(6)
		level1.add("source(2)");
		// WBEM query
		level1.add("source(1)");

		final Set<String> level2 = new HashSet<>();
		// TableJoin of source(1) and source(2)
		level2.add("source(3)");

		final Set<String> level3 = new HashSet<>();
		// TableJoin on foreign discovery source and internal  source(3)
		level3.add("tableJoin");
		// TableUnion of myExternalSource and source(2) and source(3)
		level3.add("myUnionSource");

		expected.add(level1);
		expected.add(level2);
		expected.add(level3);

		return expected;
	}

	private List<Set<String>> buildUseCase13Dependency() {
		// Sources are concatenated manually in source(4) tableUnion
		return buildUseCase1Dependency();
	}

	/**
	 * A source reference declared in the <code>variables</code> of an Awk source must create a dependency, exactly like
	 * one declared in <code>input</code>, so that the referenced source is executed first.
	 */
	@Test
	void testMonitorTaskSourceDepUpdateUseCase14() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement(
			"connector/management/monitorTaskSourceDep/useCase14"
		).parse("sourceDep");

		final StandardMonitorJob monitorJob = (StandardMonitorJob) connector.getMonitors().get("enclosure");

		assertEquals(
			List.of(Set.of("source(1)"), Set.of("source(2)"), Set.of("source(3)")),
			monitorJob.getDiscovery().getSourceDep()
		);
	}

	/**
	 * The sources of a level are listed in the order of the YAML, also a source that references a source declared
	 * after it (coolingDevices). The hash order of these names differs: temperatures, voltages, fans, then sensors,
	 * coolingDevices.
	 */
	@Test
	void testMonitorTaskSourceDepUpdateUseCase15() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement(
			"connector/management/monitorTaskSourceDep/useCase15"
		).parse("sourceDep");

		final StandardMonitorJob monitorJob = (StandardMonitorJob) connector.getMonitors().get("enclosure");

		assertEquals(
			List.of(List.of("voltages", "temperatures", "fans"), List.of("coolingDevices", "sensors")),
			monitorJob.getDiscovery().getSourceDep().stream().map(List::copyOf).toList()
		);
	}

	@Test
	void withNodeProcessorExtendsAndConstantsProcessorTest() {
		final AbstractNodeProcessor processor = ConnectorParser.withNodeProcessor(RESOURCES_TEST_FILES_PATH).getProcessor();
		assertNotNull(
			processor,
			() -> "Context: Extends, reference resolver and constants node processors creation. First processor shouldn't be null"
		);
		assertTrue(
			processor instanceof ExtendsProcessor,
			() -> "Context: Extends, reference resolver and constants node processors creation. First processor should be: " +
				ExtendsProcessor.class.getSimpleName()
		);

		AbstractNodeProcessor next = processor.getNext();
		assertNotNull(
			next,
			() -> "Context: Extends, reference resolver and constants node processors creation. Second processor shouldn't be null"
		);
		assertTrue(
			next instanceof ReferenceResolverProcessor,
			() -> "Context: Extends, reference resolver and constants node processors creation. Second processor should be: " +
				ReferenceResolverProcessor.class.getSimpleName()
		);
		next = next.next;
		assertNotNull(
			next,
			() -> "Context: Extends, reference resolver and constants node processors creation. Third processor shouldn't be null"
		);
		assertTrue(
			next instanceof ConstantsProcessor,
			() -> "Context: Extends, reference resolver and constants node processors creation. Third processor should be: " +
				ConstantsProcessor.class.getSimpleName()
		);
	}

	@Test
	void withExtendsAndTemplateVariableProcessorTest() {
		final AbstractNodeProcessor processor = ConnectorParser.withNodeProcessor(
			RESOURCES_TEST_FILES_PATH,
			Collections.emptyMap()
		).getProcessor();
		assertNotNull(
			processor,
			() -> "Context: Extends, configuration variable, reference resolver and constants node processors creation. First processor shouldn't be null"
		);
		assertTrue(
			processor instanceof ExtendsProcessor,
			() -> "Context: Extends, configuration variable, reference resolver and constants node processors creation. First processor should be: " +
				ExtendsProcessor.class.getSimpleName()
		);

		AbstractNodeProcessor next = processor.getNext();
		assertNotNull(
			next,
			() -> "Context: Extends, configuration variable, reference resolver and constants node processors creation. Second processor shouldn't be null"
		);
		assertTrue(
			next instanceof ConnectorVariableProcessor,
			() -> "Context: Extends, configuration variable, reference resolver and constants node processors creation. Second processor should be: " +
				ConnectorVariableProcessor.class.getSimpleName()
		);

		next = next.getNext();
		assertNotNull(
			next,
			() -> "Context: Extends, configuration variable, reference resolver and constants node processors creation. Third processor shouldn't be null"
		);
		assertTrue(
			next instanceof ReferenceResolverProcessor,
			() -> "Context: Extends, configuration variable, reference resolver and constants node processors creation. Third processor should be: " +
				ReferenceResolverProcessor.class.getSimpleName()
		);
		next = next.getNext();
		assertNotNull(
			next,
			() -> "Context: Extends, configuration variable, reference resolver and constants node processors creation. Fourth processor shouldn't be null"
		);
		assertTrue(
			next instanceof ConstantsProcessor,
			() -> "Context: Extends, configuration variable, reference resolver and constants node processors creation. Fourth processor should be: " +
				ConstantsProcessor.class.getSimpleName()
		);
	}

	@Test
	void testMonitorKeys() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement("connector/management/keys").parse("monitorKeys");

		// Check enclosure keys
		final StandardMonitorJob enclosureJob = (StandardMonitorJob) connector.getMonitors().get("enclosure");
		assertEquals(List.of("id", "model"), new ArrayList<>(enclosureJob.getKeys()));

		// Check disk controller keys
		final StandardMonitorJob diskControllerJob = (StandardMonitorJob) connector.getMonitors().get("disk_controller");
		assertEquals(List.of("id", "model", "controller_number"), new ArrayList<>(diskControllerJob.getKeys()));

		// Check physical disk keys
		final StandardMonitorJob physicalDiskJob = (StandardMonitorJob) connector.getMonitors().get("physical_disk");
		assertEquals(List.of("id"), new ArrayList<>(physicalDiskJob.getKeys()));
	}

	@Test
	void testMonitorRemovalDelay() throws IOException {
		final Connector connector = new ConnectorParserUpdateManagement("connector/management/removalDelay").parse(
			"monitorRemovalDelay"
		);
		final Map<String, MonitorJob> monitors = connector.getMonitors();

		// Duration inherited from the extended connector
		assertEquals(3600L, monitors.get("inherited").getRemovalDelay());
		// Duration of the extended connector overridden by the connector
		assertEquals(30L, monitors.get("overridden").getRemovalDelay());
		// A plain number is a number of seconds
		assertEquals(90L, monitors.get("plain_number").getRemovalDelay());
		// Absent or null: 0
		assertEquals(0L, monitors.get("absent").getRemovalDelay());
		assertEquals(0L, monitors.get("null_value").getRemovalDelay());
	}

	@Test
	void testNegativeMonitorRemovalDelayRejected() {
		final ConnectorParserUpdateManagement parser = new ConnectorParserUpdateManagement(
			"connector/management/removalDelay"
		);

		// A negative delay is rejected like an invalid duration, -1 included
		assertThrows(Exception.class, () -> parser.parse("negativeRemovalDelay"));
		assertThrows(Exception.class, () -> parser.parse("minusOneRemovalDelay"));
	}

	/**
	 * The <code>forEach</code> and the <code>executeForEachEntryOf</code> of a source replace each other.
	 */
	@Test
	void testExtendsReplacesWhatASourceRunsFor() throws IOException {
		final ObjectMapper yaml = JsonHelper.buildYamlMapper();
		final String legacy = "beforeAll: { x: { type: http, executeForEachEntryOf: { source: a } } }";
		final String forEach = "beforeAll: { x: { type: http, forEach: { in: a, entries: /e, where: = 1, sleep: 1 } } }";

		assertEquals(
			"{\"type\":\"http\",\"forEach\":{\"in\":\"a\",\"entries\":\"/e\",\"where\":\"= 1\",\"sleep\":1}}",
			ExtendsProcessor.merge(yaml.readTree(legacy), yaml.readTree(forEach)).at("/beforeAll/x").toString()
		);
		assertEquals(
			"{\"type\":\"http\",\"executeForEachEntryOf\":{\"source\":\"a\"}}",
			ExtendsProcessor.merge(yaml.readTree(forEach), yaml.readTree(legacy)).at("/beforeAll/x").toString()
		);
		// Another source has other entries; the same one keeps them
		assertEquals(
			"{\"in\":\"b\",\"sleep\":1}",
			ExtendsProcessor.merge(yaml.readTree(forEach), yaml.readTree("beforeAll: { x: { forEach: { in: b } } }"))
				.at("/beforeAll/x/forEach")
				.toString()
		);
		assertEquals(
			"/e",
			ExtendsProcessor.merge(yaml.readTree(forEach), yaml.readTree("beforeAll: { x: { forEach: { sleep: 2 } } }"))
				.at("/beforeAll/x/forEach/entries")
				.asText()
		);
	}
}
