package org.metricshub.extension.internaldb;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Internal DB Extension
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
 * ╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱
 */

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.common.SqlColumn;
import org.metricshub.engine.connector.model.common.SqlTable;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.ConnectorNamespace;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.TelemetryManager;

class SqlClientExecutorTest {

	private static final String LOWERCASE_A = "a";
	private static final String LOWERCASE_B = "b";
	private static final String LOWERCASE_C = "c";
	private static final String LOWERCASE_D = "d";
	private static final String LOWERCASE_V1 = "v1";
	private static final String LOWERCASE_V2 = "v2";
	private static final String LOWERCASE_V3 = "v3";
	private static final String LOWERCASE_V4 = "v4";
	private static final String UPPERCASE_V1 = "V1";
	private static final String UPPERCASE_V2 = "V2";
	private static final String UPPERCASE_V3 = "V3";
	private static final String UPPERCASE_V4 = "V4";
	private static final String TAB1_REF = "${source::monitors.cpu.discovery.sources.tab1}";
	private static final String TAB2_REF = "${source::monitors.cpu.discovery.sources.tab2}";
	private static final String ONE = "1";
	private static final String TWO = "2";
	private static final String THREE = "3";
	private static final String FOUR = "4";
	private static final String TRUE = "TRUE";
	private static final String FALSE = "FALSE";
	private static final String CONNECTOR_ID = "myConnector";
	private static final String TIME = "14:30:00";
	private static final String DATE = "2025-01-30";
	private static final String TIMESTAMP = "2025-01-30 14:30:00";

	@Test
	void testSqlQuery() throws Exception {
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname("localhost")
			.hostId("localhost")
			.hostType(DeviceKind.LINUX)
			.build();

		final Map<String, SourceResult> mapSources = new HashMap<>();
		SourceResult tabl1 = SourceResult.ofTable(
			Arrays.asList(
				Arrays.asList(LOWERCASE_A, LOWERCASE_V1, TRUE, ONE),
				Arrays.asList(LOWERCASE_B, LOWERCASE_V2, TRUE, TWO),
				Arrays.asList(LOWERCASE_C, LOWERCASE_V3, FALSE, THREE),
				Arrays.asList(LOWERCASE_D, LOWERCASE_V4, FALSE, FOUR)
			)
		);
		final SourceResult tabl2 = SourceResult.ofTable(
			Arrays.asList(
				Arrays.asList(ONE, LOWERCASE_A, UPPERCASE_V1, TRUE),
				Arrays.asList(ONE, LOWERCASE_B, UPPERCASE_V2, FALSE),
				Arrays.asList(ONE, LOWERCASE_C, UPPERCASE_V3, TRUE),
				Arrays.asList(TWO, LOWERCASE_D, UPPERCASE_V4, FALSE)
			)
		);
		mapSources.put(TAB1_REF, tabl1);
		mapSources.put(TAB2_REF, tabl2);

		final ConnectorNamespace connectorNamespace = ConnectorNamespace.builder().sourceResults(mapSources).build();
		final Map<String, ConnectorNamespace> connectorNamespaces = new HashMap<>();
		connectorNamespaces.put(CONNECTOR_ID, connectorNamespace);

		final HostProperties hostProperties = HostProperties.builder()
			.connectorNamespaces(connectorNamespaces)
			.isLocalhost(true)
			.build();
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(hostConfiguration)
			.hostProperties(hostProperties)
			.build();
		final SqlClientExecutor sqlClientExecutor = SqlClientExecutor.builder()
			.telemetryManager(telemetryManager)
			.connectorId(CONNECTOR_ID)
			.build();

		// Sql tables null
		assertEquals(new ArrayList<>(), sqlClientExecutor.executeQuery(null, "SQL QUERY;"));
		assertEquals(new ArrayList<>(), sqlClientExecutor.executeQuery(new ArrayList<>(), null));

		// SqlSource with empty tables
		List<SqlColumn> columnsTable1 = new ArrayList<>();
		List<SqlColumn> columnsTable2 = new ArrayList<>();
		final SqlTable sqlTable1 = SqlTable.builder().alias("T1").columns(columnsTable1).source(TAB1_REF).build();
		final SqlTable sqlTable2 = SqlTable.builder().alias("T2").columns(columnsTable2).source(TAB2_REF).build();

		final List<SqlTable> sqlTables = Arrays.asList(sqlTable1, sqlTable2);

		// An invalid query fails
		assertThrows(SQLException.class, () -> sqlClientExecutor.executeQuery(sqlTables, "SQL QUERY;"));

		// SqlSource well formed
		SqlColumn sqlColumn1Table1 = SqlColumn.builder().name("COL1_1").number(1).type("VARCHAR(255)").build();
		SqlColumn sqlColumn2Table1 = SqlColumn.builder().name("COL2_1").number(3).type("BOOLEAN").build();
		columnsTable1.add(sqlColumn1Table1);
		columnsTable1.add(sqlColumn2Table1);

		SqlColumn sqlColumn1Table2 = SqlColumn.builder().name("COL1_2").number(2).type("VARCHAR(255)").build();
		SqlColumn sqlColumn2Table2 = SqlColumn.builder().name("COL2_2").number(4).type("BOOLEAN").build();
		columnsTable2.add(sqlColumn1Table2);
		columnsTable2.add(sqlColumn2Table2);

		List<List<String>> result = sqlClientExecutor.executeQuery(
			sqlTables,
			"SELECT COL1_1, COL2_1, COL1_2, COL2_2 FROM T1 JOIN T2 ON COL1_1 = COL1_2;"
		);

		List<List<String>> expectedResult = Arrays.asList(
			Arrays.asList(LOWERCASE_A, TRUE, LOWERCASE_A, TRUE),
			Arrays.asList(LOWERCASE_B, TRUE, LOWERCASE_B, FALSE),
			Arrays.asList(LOWERCASE_C, FALSE, LOWERCASE_C, TRUE),
			Arrays.asList(LOWERCASE_D, FALSE, LOWERCASE_D, FALSE)
		);

		assertEquals(expectedResult, result);

		sqlColumn1Table1 = SqlColumn.builder().name("COL1_1").number(1).type("VARCHAR(255)").build();
		sqlColumn2Table1 = SqlColumn.builder().name("COL2_1").number(4).type("VARCHAR(255)").build();
		columnsTable1 = Arrays.asList(sqlColumn1Table1, sqlColumn2Table1);
		sqlTable1.setColumns(columnsTable1);

		sqlColumn1Table2 = SqlColumn.builder().name("COL1_2").number(1).type("VARCHAR(255)").build();
		sqlColumn2Table2 = SqlColumn.builder().name("COL2_2").number(3).type("VARCHAR(255)").build();
		columnsTable2 = Arrays.asList(sqlColumn1Table2, sqlColumn2Table2);
		sqlTable2.setColumns(columnsTable2);

		expectedResult = Arrays.asList(
			Arrays.asList(LOWERCASE_A, ONE, ONE, UPPERCASE_V1),
			Arrays.asList(LOWERCASE_A, ONE, ONE, UPPERCASE_V2),
			Arrays.asList(LOWERCASE_A, ONE, ONE, UPPERCASE_V3),
			Arrays.asList(LOWERCASE_B, TWO, TWO, UPPERCASE_V4)
		);
		result = sqlClientExecutor.executeQuery(
			sqlTables,
			"SELECT COL1_1, COL2_1, COL1_2, COL2_2 FROM T1 JOIN T2 ON COL2_1 = COL1_2;"
		);

		assertEquals(expectedResult, result);

		expectedResult = Arrays.asList(
			Arrays.asList(LOWERCASE_A, ONE, ONE, UPPERCASE_V1),
			Arrays.asList(LOWERCASE_A, ONE, ONE, UPPERCASE_V2),
			Arrays.asList(LOWERCASE_A, ONE, ONE, UPPERCASE_V3),
			Arrays.asList(LOWERCASE_B, TWO, TWO, UPPERCASE_V4),
			Arrays.asList(LOWERCASE_C, THREE, "", ""),
			Arrays.asList(LOWERCASE_D, FOUR, "", "")
		);
		result = sqlClientExecutor.executeQuery(
			sqlTables,
			"SELECT COL1_1, COL2_1, COL1_2, COL2_2 FROM T1 LEFT OUTER JOIN T2 ON COL2_1 = COL1_2;"
		);

		assertEquals(expectedResult, result);

		expectedResult = Arrays.asList(
			Arrays.asList(LOWERCASE_B, TWO, ONE, UPPERCASE_V1),
			Arrays.asList(LOWERCASE_B, TWO, ONE, UPPERCASE_V2),
			Arrays.asList(LOWERCASE_B, TWO, ONE, UPPERCASE_V3),
			Arrays.asList(LOWERCASE_C, THREE, ONE, UPPERCASE_V1),
			Arrays.asList(LOWERCASE_C, THREE, ONE, UPPERCASE_V2),
			Arrays.asList(LOWERCASE_C, THREE, ONE, UPPERCASE_V3),
			Arrays.asList(LOWERCASE_C, THREE, TWO, UPPERCASE_V4),
			Arrays.asList(LOWERCASE_D, FOUR, ONE, UPPERCASE_V1),
			Arrays.asList(LOWERCASE_D, FOUR, ONE, UPPERCASE_V2),
			Arrays.asList(LOWERCASE_D, FOUR, ONE, UPPERCASE_V3),
			Arrays.asList(LOWERCASE_D, FOUR, TWO, UPPERCASE_V4)
		);
		result = sqlClientExecutor.executeQuery(
			sqlTables,
			"SELECT COL1_1, COL2_1, COL1_2, COL2_2 FROM T1 JOIN T2 ON COL2_1 > COL1_2;"
		);

		assertEquals(expectedResult, result);

		expectedResult = Arrays.asList(
			Arrays.asList(LOWERCASE_A, ONE, "a1"),
			Arrays.asList(LOWERCASE_B, TWO, "b2"),
			Arrays.asList(LOWERCASE_C, THREE, "c3"),
			Arrays.asList(LOWERCASE_D, FOUR, "d4")
		);
		result = sqlClientExecutor.executeQuery(sqlTables, "SELECT COL1_1, COL2_1, CONCAT(COL1_1, COL2_1) FROM T1;");

		assertEquals(expectedResult, result);

		expectedResult = Arrays.asList(
			Arrays.asList(ONE, UPPERCASE_V1, "1g1"),
			Arrays.asList(ONE, UPPERCASE_V2, "1g2"),
			Arrays.asList(ONE, UPPERCASE_V3, "1g3"),
			Arrays.asList(TWO, UPPERCASE_V4, "2g4")
		);
		result = sqlClientExecutor.executeQuery(
			sqlTables,
			"SELECT COL1_2, COL2_2, REPLACE(CONCAT(COL1_2, COL2_2), 'V', LOWER('G')) FROM T2;"
		);

		assertEquals(expectedResult, result);

		expectedResult = Arrays.asList(
			Arrays.asList(ONE, UPPERCASE_V1, "1g1"),
			Arrays.asList(ONE, UPPERCASE_V2, "1g2"),
			Arrays.asList(ONE, UPPERCASE_V3, "1g3"),
			Arrays.asList(TWO, UPPERCASE_V4, "2G4")
		);
		result = sqlClientExecutor.executeQuery(
			sqlTables,
			"SELECT COL1_2, COL2_2, REPLACE(CONCAT(COL1_2, COL2_2), 'V', CASE WHEN COL1_2 = '1' THEN LOWER('G') ELSE 'G' END) FROM T2;"
		);

		assertEquals(expectedResult, result);

		sqlColumn1Table1 = SqlColumn.builder().name("COL1_1").number(1).type("VARCHAR(255)").build();
		sqlColumn2Table1 = SqlColumn.builder().name("COL2_1").number(3).type("BOOLEAN").build();
		columnsTable1 = Arrays.asList(
			sqlColumn1Table1,
			sqlColumn2Table1,
			SqlColumn.builder().name("COL3_1").number(4).type("INTEGER").build()
		);
		sqlTable1.setColumns(columnsTable1);

		expectedResult = Arrays.asList(
			Arrays.asList(LOWERCASE_A, TRUE, LOWERCASE_A),
			Arrays.asList(LOWERCASE_B, TRUE, LOWERCASE_B),
			Arrays.asList(LOWERCASE_C, FALSE, THREE),
			Arrays.asList(LOWERCASE_D, FALSE, FOUR)
		);
		result = sqlClientExecutor.executeQuery(
			sqlTables,
			"SELECT COL1_1, COL2_1, CASE WHEN COL2_1 THEN COL1_1 ELSE CAST(COL3_1 AS VARCHAR(255)) END FROM T1;"
		);

		assertEquals(expectedResult, result);

		expectedResult = Arrays.asList(
			Arrays.asList(ONE, UPPERCASE_V1, "2"),
			Arrays.asList(ONE, UPPERCASE_V2, "2"),
			Arrays.asList(ONE, UPPERCASE_V3, "2"),
			Arrays.asList(TWO, UPPERCASE_V4, "2")
		);
		result = sqlClientExecutor.executeQuery(
			sqlTables,
			"SELECT COL1_2, COL2_2, LOCATE('V', CONCAT(COL1_2, COL2_2)) FROM T2;"
		);

		assertEquals(expectedResult, result);

		expectedResult = Arrays.asList(Arrays.asList(LOWERCASE_B, ""), Arrays.asList(LOWERCASE_D, ""));

		tabl1 = SourceResult.ofTable(
			Arrays.asList(
				Arrays.asList(LOWERCASE_A, LOWERCASE_V1, TRUE, ONE),
				Arrays.asList(LOWERCASE_B, "", TRUE, TWO),
				Arrays.asList(LOWERCASE_C, LOWERCASE_V3, FALSE, THREE),
				Arrays.asList(LOWERCASE_D, null, FALSE, FOUR)
			)
		);
		mapSources.put(TAB1_REF, tabl1);
		mapSources.put(TAB2_REF, tabl2);
		connectorNamespace.setSourceResults(mapSources);

		sqlColumn1Table1 = SqlColumn.builder().name("COL1_1").number(1).type("VARCHAR(255)").build();
		sqlColumn2Table1 = SqlColumn.builder().name("COL2_1").number(2).type("VARCHAR(255)").build();
		columnsTable1 = Arrays.asList(sqlColumn1Table1, sqlColumn2Table1);
		sqlTable1.setColumns(columnsTable1);
		result = sqlClientExecutor.executeQuery(
			Arrays.asList(sqlTable1),
			"SELECT COL1_1, COL2_1 FROM T1 WHERE COL2_1 IS NULL;"
		);
		assertEquals(expectedResult, result);
	}

	@Test
	void testSqlQueryWithDatesAndTimes() throws Exception {
		final HostConfiguration hostConfiguration = HostConfiguration.builder()
			.hostname("localhost")
			.hostId("localhost")
			.hostType(DeviceKind.LINUX)
			.build();

		final Map<String, SourceResult> mapSources = new HashMap<>();
		SourceResult tabl1 = SourceResult.ofTable(
			Arrays.asList(
				Arrays.asList(LOWERCASE_A, LOWERCASE_V1, TRUE, ONE, DATE, TIME, TIMESTAMP),
				Arrays.asList(LOWERCASE_B, LOWERCASE_V2, TRUE, TWO, DATE, TIME, TIMESTAMP),
				Arrays.asList(LOWERCASE_C, LOWERCASE_V3, FALSE, THREE, DATE, TIME, TIMESTAMP),
				Arrays.asList(LOWERCASE_D, LOWERCASE_V4, FALSE, FOUR, DATE, TIME, TIMESTAMP)
			)
		);
		final SourceResult tabl2 = SourceResult.ofTable(
			Arrays.asList(
				Arrays.asList(ONE, LOWERCASE_A, UPPERCASE_V1, TRUE),
				Arrays.asList(ONE, LOWERCASE_B, UPPERCASE_V2, FALSE),
				Arrays.asList(ONE, LOWERCASE_C, UPPERCASE_V3, TRUE),
				Arrays.asList(TWO, LOWERCASE_D, UPPERCASE_V4, FALSE)
			)
		);
		mapSources.put(TAB1_REF, tabl1);
		mapSources.put(TAB2_REF, tabl2);

		final ConnectorNamespace connectorNamespace = ConnectorNamespace.builder().sourceResults(mapSources).build();
		final Map<String, ConnectorNamespace> connectorNamespaces = new HashMap<>();
		connectorNamespaces.put(CONNECTOR_ID, connectorNamespace);

		final HostProperties hostProperties = HostProperties.builder()
			.connectorNamespaces(connectorNamespaces)
			.isLocalhost(true)
			.build();
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(hostConfiguration)
			.hostProperties(hostProperties)
			.build();
		final SqlClientExecutor sqlClientExecutor = SqlClientExecutor.builder()
			.telemetryManager(telemetryManager)
			.connectorId(CONNECTOR_ID)
			.build();

		// SqlSource with empty tables
		List<SqlColumn> columnsTable1 = new ArrayList<>();
		List<SqlColumn> columnsTable2 = new ArrayList<>();

		// SqlSource well formed
		SqlColumn sqlColumn1Table1 = SqlColumn.builder().name("COL1_1").number(1).type("VARCHAR(255)").build();
		SqlColumn sqlColumn2Table1 = SqlColumn.builder().name("COL2_1").number(3).type("BOOLEAN").build();
		SqlColumn sqlColumn3Table1 = SqlColumn.builder().name("COL3_1").number(5).type("DATE").build();
		SqlColumn sqlColumn4Table1 = SqlColumn.builder().name("COL4_1").number(6).type("TIME").build();
		SqlColumn sqlColumn5Table1 = SqlColumn.builder().name("COL5_1").number(7).type("TIMESTAMP").build();
		columnsTable1.add(sqlColumn1Table1);
		columnsTable1.add(sqlColumn2Table1);
		columnsTable1.add(sqlColumn3Table1);
		columnsTable1.add(sqlColumn4Table1);
		columnsTable1.add(sqlColumn5Table1);

		SqlColumn sqlColumn1Table2 = SqlColumn.builder().name("COL1_2").number(2).type("VARCHAR(255)").build();
		SqlColumn sqlColumn2Table2 = SqlColumn.builder().name("COL2_2").number(4).type("BOOLEAN").build();
		columnsTable2.add(sqlColumn1Table2);
		columnsTable2.add(sqlColumn2Table2);

		final SqlTable sqlTable1 = SqlTable.builder().alias("T1").columns(columnsTable1).source(TAB1_REF).build();
		final SqlTable sqlTable2 = SqlTable.builder().alias("T2").columns(columnsTable2).source(TAB2_REF).build();

		final List<SqlTable> sqlTables = Arrays.asList(sqlTable1, sqlTable2);

		List<List<String>> result = sqlClientExecutor.executeQuery(
			sqlTables,
			"SELECT COL1_1, COL2_1, COL1_2, COL2_2, COL3_1, COL4_1, COL5_1 FROM T1 JOIN T2 ON COL1_1 = COL1_2;"
		);

		final List<List<String>> expectedResult = Arrays.asList(
			Arrays.asList(LOWERCASE_A, TRUE, LOWERCASE_A, TRUE, DATE, TIME, TIMESTAMP),
			Arrays.asList(LOWERCASE_B, TRUE, LOWERCASE_B, FALSE, DATE, TIME, TIMESTAMP),
			Arrays.asList(LOWERCASE_C, FALSE, LOWERCASE_C, TRUE, DATE, TIME, TIMESTAMP),
			Arrays.asList(LOWERCASE_D, FALSE, LOWERCASE_D, FALSE, DATE, TIME, TIMESTAMP)
		);

		assertEquals(expectedResult, result);
	}

	/**
	 * Builds an executor whose telemetry manager exposes a single source table under {@code TAB1_REF}.
	 */
	private static SqlClientExecutor executorWithSource(final List<List<String>> rows) {
		final Map<String, SourceResult> mapSources = new HashMap<>();
		mapSources.put(TAB1_REF, SourceResult.ofTable(rows));

		final Map<String, ConnectorNamespace> connectorNamespaces = new HashMap<>();
		connectorNamespaces.put(CONNECTOR_ID, ConnectorNamespace.builder().sourceResults(mapSources).build());

		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder().hostname("localhost").hostId("localhost").hostType(DeviceKind.LINUX).build()
			)
			.hostProperties(HostProperties.builder().connectorNamespaces(connectorNamespaces).isLocalhost(true).build())
			.build();

		return SqlClientExecutor.builder().telemetryManager(telemetryManager).connectorId(CONNECTOR_ID).build();
	}

	private static SqlTable table(final String alias, final String source, final SqlColumn... columns) {
		return SqlTable.builder().alias(alias).columns(Arrays.asList(columns)).source(source).build();
	}

	private static SqlColumn column(final String name, final int number, final String type) {
		return SqlColumn.builder().name(name).number(number).type(type).build();
	}

	@Test
	void testCreateTableQueryRejectsInvalidDefinitions() throws Exception {
		final SqlClientExecutor executor = executorWithSource(List.of(List.of(LOWERCASE_A)));
		final SqlColumn valid = column("COL1", 1, "VARCHAR(255)");
		final String query = "SELECT COL1 FROM T1;";

		// Invalid aliases: blank, embedded space, quote, semicolon. The table is not created: the query fails
		for (final String alias : new String[] { " ", "T 1", "T\"1", "T1;" }) {
			assertThrows(SQLException.class, () -> executor.executeQuery(List.of(table(alias, TAB1_REF, valid)), query));
		}

		// Invalid column name (blank), invalid type (blank) and invalid number (< 1).
		assertThrows(
			SQLException.class,
			() -> executor.executeQuery(List.of(table("T1", TAB1_REF, column(" ", 1, "VARCHAR(255)"))), query)
		);
		assertThrows(
			SQLException.class,
			() -> executor.executeQuery(List.of(table("T1", TAB1_REF, column("COL1", 1, " "))), query)
		);
		assertThrows(
			SQLException.class,
			() -> executor.executeQuery(List.of(table("T1", TAB1_REF, column("COL1", 0, "VARCHAR(255)"))), query)
		);
	}

	@Test
	void testInsertSkipsMissingOrEmptySource() throws Exception {
		final SqlTable sqlTable = table("T1", TAB1_REF, column("COL1", 1, "VARCHAR(255)"));
		final String query = "SELECT COL1 FROM T1;";

		// Source reference not found in the namespace: the table is created but stays empty.
		final SqlClientExecutor noSource = executorWithSource(List.of(List.of(LOWERCASE_A)));
		assertEquals(
			new ArrayList<>(),
			noSource.executeQuery(
				List.of(table("T1", "${source::monitors.cpu.discovery.sources.missing}", column("COL1", 1, "VARCHAR(255)"))),
				query
			)
		);

		// Empty source table: INSERT is skipped, SELECT returns no rows.
		final SqlClientExecutor emptySource = executorWithSource(new ArrayList<>());
		assertEquals(new ArrayList<>(), emptySource.executeQuery(List.of(sqlTable), query));
	}

	/**
	 * Inserts the rows in a table with a VARCHAR column and a column of the given type, then reads them back.
	 * A SQL null is read back as an empty string.
	 */
	private static List<List<String>> insertAndSelect(final String type, final List<List<String>> rows)
		throws SQLException {
		return executorWithSource(rows).executeQuery(
			List.of(table("T1", TAB1_REF, column("COL1", 1, "VARCHAR(255)"), column("COL2", 2, type))),
			"SELECT COL1, COL2 FROM T1 ORDER BY COL1;"
		);
	}

	@Test
	void testInsertSetsNullWhenValueCannotBeConverted() throws Exception {
		// The rows must not take the value of the previous row
		assertEquals(
			List.of(List.of(LOWERCASE_A, "5281"), List.of(LOWERCASE_B, ""), List.of(LOWERCASE_C, "")),
			insertAndSelect(
				"BIGINT",
				List.of(List.of(LOWERCASE_A, "5281"), List.of(LOWERCASE_B, "11.5"), List.of(LOWERCASE_C, "NULL"))
			)
		);

		// In the first row, the value must not prevent the insertion of the rows
		assertEquals(
			List.of(List.of(LOWERCASE_A, ""), List.of(LOWERCASE_B, "5281")),
			insertAndSelect("BIGINT", List.of(List.of(LOWERCASE_A, "NULL"), List.of(LOWERCASE_B, "5281")))
		);
	}

	@ParameterizedTest
	@CsvSource(
		{
			"TINYINT, 1",
			"SMALLINT, 1",
			"INTEGER, 1",
			"NUMERIC, 1",
			"REAL, 1.5",
			"DOUBLE, 1.5",
			"DATE, " + DATE,
			"TIME, " + TIME,
			"TIMESTAMP, " + TIMESTAMP }
	)
	void testInsertSetsNullForEachConvertedType(final String type, final String value) throws Exception {
		assertEquals(
			List.of(List.of(LOWERCASE_A, value), List.of(LOWERCASE_B, ""), List.of(LOWERCASE_C, value)),
			insertAndSelect(
				type,
				List.of(List.of(LOWERCASE_A, value), List.of(LOWERCASE_B, "invalid"), List.of(LOWERCASE_C, value))
			)
		);
	}

	@Test
	void testInsertRejectsRowWhenNotNullValueCannotBeConverted() throws Exception {
		// The column does not accept null: the row is rejected, like a row with an empty value
		for (final String value : new String[] { "invalid", "" }) {
			assertEquals(
				List.of(List.of(LOWERCASE_A, ONE), List.of(LOWERCASE_C, THREE)),
				insertAndSelect(
					"BIGINT NOT NULL",
					List.of(List.of(LOWERCASE_A, ONE), List.of(LOWERCASE_B, value), List.of(LOWERCASE_C, THREE))
				)
			);
		}
	}

	@Test
	void testLargeSourceResultTriggersIntermediateBatches() throws Exception {
		// 1000 rows hit the periodic batch execution boundary (batchSize = 1000).
		final List<List<String>> rows = new ArrayList<>();
		for (int i = 0; i < 1000; i++) {
			rows.add(List.of(Integer.toString(i)));
		}
		final SqlClientExecutor executor = executorWithSource(rows);

		final List<List<String>> result = executor.executeQuery(
			List.of(table("T1", TAB1_REF, column("COL1", 1, "INT"))),
			"SELECT COUNT(*) FROM T1;"
		);
		assertEquals(List.of(List.of("1000")), result);
	}

	@ParameterizedTest
	@CsvSource(
		{
			"VARCHAR(5), too long",
			"SMALLINT, 99999",
			"'DECIMAL(5,0)', 12345678",
			"INTEGER NOT NULL, ''",
			"INTEGER PRIMARY KEY, ''" }
	)
	void testRejectedRowDoesNotStopTheNextBatches(final String type, final String rejectedValue) throws Exception {
		// 2500 rows: two full batches and a partial one. Each of the three has a rejected row.
		final List<Integer> rejectedRows = List.of(1, 1500, 2400);
		final List<List<String>> rows = new ArrayList<>();
		final List<List<String>> expected = new ArrayList<>();
		for (int i = 0; i < 2500; i++) {
			final String id = Integer.toString(i);
			if (rejectedRows.contains(i)) {
				rows.add(List.of(id, rejectedValue));
			} else {
				rows.add(List.of(id, id));
				expected.add(List.of(id, id));
			}
		}

		assertEquals(
			expected,
			executorWithSource(rows).executeQuery(
				List.of(table("T1", TAB1_REF, column("ID", 1, "INTEGER"), column("COL1", 2, type))),
				"SELECT ID, COL1 FROM T1 ORDER BY ID;"
			)
		);
	}

	@Test
	void testShortRowIsCompletedWithNulls() throws Exception {
		final SqlClientExecutor executor = executorWithSource(
			List.of(List.of(LOWERCASE_A, ONE), List.of(LOWERCASE_B), List.of(LOWERCASE_C, THREE))
		);

		// The missing cell is a null, not the value of the previous row
		assertEquals(
			List.of(List.of(LOWERCASE_A, ONE), List.of(LOWERCASE_B, ""), List.of(LOWERCASE_C, THREE)),
			executor.executeQuery(
				List.of(table("T1", TAB1_REF, column("COL1", 1, "VARCHAR(255)"), column("COL2", 2, "INTEGER"))),
				"SELECT COL1, COL2 FROM T1 ORDER BY COL1;"
			)
		);

		// The column does not accept null: only the short row is rejected
		assertEquals(
			List.of(List.of(LOWERCASE_A, ONE), List.of(LOWERCASE_C, THREE)),
			executor.executeQuery(
				List.of(table("T1", TAB1_REF, column("COL1", 1, "VARCHAR(255)"), column("COL2", 2, "INTEGER NOT NULL"))),
				"SELECT COL1, COL2 FROM T1 ORDER BY COL1;"
			)
		);
	}
}
