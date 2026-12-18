package org.metricshub.engine.connector.model.tool;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.connector.model.common.EmbeddedFile;
import org.metricshub.engine.connector.model.monitor.task.source.CommandLineSource;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.connector.model.monitor.task.source.compute.Append;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolParameter;

class ConnectorToolTest {

	private static final Map<String, ToolParameter> PARAMETERS = Map.of(
		"service",
		new ToolParameter(null, "A systemd unit", true, null),
		"lines",
		new ToolParameter("integer", "How many lines", false, "100"),
		"signal",
		new ToolParameter(null, "A signal", true, null, null, List.of("TERM", "KILL")),
		"path",
		new ToolParameter(null, "A log file", true, null, "/var/log/[a-z]+\\.log", null)
	);

	private static ConnectorTool tool(final Source source) {
		return ConnectorTool.builder()
			.sources(Map.of("logs", source))
			.parameters(PARAMETERS)
			.result(new ToolResult("${source::logs}", null))
			.build();
	}

	private static ToolDefinition definition(final String commandLine) {
		return tool(CommandLineSource.builder().commandLine(commandLine).build()).toDefinition("logs", Map.of());
	}

	@Test
	void testPlainStringsTakeTheDefaultPattern() {
		final ToolDefinition definition = definition("journalctl -u ${param::service} -n ${param::lines}");
		assertEquals(ToolParameter.DEFAULT_PATTERN, definition.parameters().get("service").pattern());
		// A type, an enum or a pattern of the connector is left as is
		assertNull(definition.parameters().get("lines").pattern());
		assertNull(definition.parameters().get("signal").pattern());
		assertEquals("/var/log/[a-z]+\\.log", definition.parameters().get("path").pattern());

		// An argument breaking out of the command is refused before anything runs
		final Map<String, String> arguments = Map.of("signal", "TERM", "path", "/var/log/messages.log");
		final Map<String, String> breaking = new HashMap<>(arguments);
		breaking.put("service", "sshd; reboot");
		assertThrows(IllegalArgumentException.class, () -> definition.resolveArguments(breaking));
		final Map<String, String> unit = new HashMap<>(arguments);
		unit.put("service", "sshd.service");
		assertEquals("sshd.service", definition.resolveArguments(unit).get("service"));
	}

	@Test
	void testWherePlacedIsLeftToTheReview() {
		// Escaped or not, in a command, a request or a compute: what the connector does with a value is reviewed
		assertDoesNotThrow(() -> definition("kill -${param::signal} $(pgrep ${param::service})"));
		assertDoesNotThrow(
			() -> tool(HttpSource.builder().body("{\"unit\": \"${esc(json)::param::service}\"}").build()).toDefinition(
				"logs",
				Map.of()
			)
		);
		final CommandLineSource source = CommandLineSource.builder().commandLine("tail ${param::path}").build();
		source.setComputes(List.of(Append.builder().column(1).value(";${attribute::service}").build()));
		assertDoesNotThrow(() -> tool(source).toDefinition("logs", Map.of()));
	}

	@Test
	void testReferencesMustNameDeclaredParameters() {
		// A misspelled reference would stay in the source as is, a compute's included
		final IllegalArgumentException undeclared = assertThrows(
			IllegalArgumentException.class,
			() -> definition("journalctl -u ${param::servce}")
		);
		assertTrue(undeclared.getMessage().contains("servce"), undeclared.getMessage());
		final CommandLineSource source = CommandLineSource.builder().commandLine("ls").build();
		source.setComputes(List.of(Append.builder().column(1).value("${attribute::nope}").build()));
		assertThrows(IllegalArgumentException.class, () -> tool(source).toDefinition("logs", Map.of()));
		// So would an optional one without default, absent from an invocation
		final ConnectorTool optional = ConnectorTool.builder()
			.sources(Map.of("logs", CommandLineSource.builder().commandLine("echo ${param::note}").build()))
			.parameters(Map.of("note", new ToolParameter(null, "A note", false, null)))
			.build();
		assertThrows(IllegalArgumentException.class, () -> optional.toDefinition("logs", Map.of()));
		// And one escaped with an unknown type
		assertThrows(IllegalArgumentException.class, () -> definition("echo ${esc(power-shell)::param::service}"));
	}

	@Test
	void testSudoCommandsAddTheUseSudoParameter() {
		// A tool without sudo commands has none
		assertFalse(definition("journalctl -u ${param::service}").parameters().containsKey(ConnectorTool.USE_SUDO));

		// One with sudo commands, whatever the case of the macro, runs them without sudo unless the call asks for it
		final ToolDefinition definition = definition("${SUDO::journalctl} -u ${param::service}");
		final ToolParameter useSudo = definition.parameters().get(ConnectorTool.USE_SUDO);
		assertEquals("boolean", useSudo.type());
		assertEquals("false", useSudo.defaultValue());
		assertFalse(useSudo.required());
		final Map<String, String> arguments = Map.of("service", "sshd", "signal", "TERM", "path", "/var/log/a.log");
		assertEquals("false", definition.resolveArguments(arguments).get(ConnectorTool.USE_SUDO));

		// So does a tool whose sudo commands are in an embedded file it runs
		final ConnectorTool script = tool(CommandLineSource.builder().commandLine("/bin/sh ${file::1}").build());
		final Map<Integer, EmbeddedFile> files = Map.of(
			1,
			EmbeddedFile.builder().id(1).content("${sudo::du} -s /var".getBytes(StandardCharsets.UTF_8)).build()
		);
		assertTrue(script.toDefinition("logs", files).parameters().containsKey(ConnectorTool.USE_SUDO));
		assertFalse(script.toDefinition("logs", Map.of()).parameters().containsKey(ConnectorTool.USE_SUDO));

		// A connector may not declare it: MetricsHub decides what it means
		final ConnectorTool declaring = ConnectorTool.builder()
			.sources(Map.of("logs", CommandLineSource.builder().commandLine("${sudo::du}").build()))
			.parameters(Map.of(ConnectorTool.USE_SUDO, new ToolParameter("boolean", "mine", false, "true")))
			.build();
		assertThrows(IllegalArgumentException.class, () -> declaring.toDefinition("logs", Map.of()));
	}
}
