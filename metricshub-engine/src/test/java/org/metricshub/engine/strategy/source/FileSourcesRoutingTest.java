package org.metricshub.engine.strategy.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.common.ExecuteForEachEntryOf;
import org.metricshub.engine.connector.model.monitor.task.source.ListFilesSource;
import org.metricshub.engine.connector.model.monitor.task.source.ReadFileSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IFileTransportExtension;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.source.file.FileTransport;
import org.metricshub.engine.strategy.source.file.ReadResult;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * The engine reads the files of localhost itself, whatever the protocols of the host; a remote host needs an
 * extension.
 */
class FileSourcesRoutingTest {

	@TempDir
	Path directory;

	private SourceProcessor processor(final boolean localhost) {
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(HostConfiguration.builder().hostname("host").build())
			.hostProperties(HostProperties.builder().isLocalhost(localhost).build())
			.strategyTime(1000L)
			.build();
		return SourceProcessor.builder()
			.telemetryManager(telemetryManager)
			.connectorId("connector")
			.extensionManager(ExtensionManager.empty())
			.build();
	}

	@Test
	void localhostReadsItsOwnFiles() throws IOException {
		final Path file = Files.writeString(directory.resolve("app.log"), "line\n");
		final SourceProcessor processor = processor(true);

		final SourceResult listing = processor.process(
			ListFilesSource.builder().path(new LinkedHashSet<>(List.of(file.toString()))).build()
		);
		assertEquals(1, listing.getTable().size());
		assertEquals(file.toString(), listing.getTable().get(0).get(0));
		assertEquals("app.log", listing.getTable().get(0).get(1));

		assertEquals("line\n", processor.process(ReadFileSource.builder().path(file.toString()).build()).getText());

		// log: true, first poll: the file starts at its end
		final ReadFileSource log = ReadFileSource.builder().key("${source::lines}").path(file.toString()).log(true).build();
		assertEquals("", processor.process(log).getText());
		assertFalse(
			processor.getTelemetryManager()
				.getHostProperties()
				.getConnectorNamespace("connector")
				.getFileCursors("${source::lines}")
				.isEmpty()
		);
	}

	@Test
	void listFilesModifiedSinceTheLastPoll() throws IOException {
		final Path a = Files.writeString(directory.resolve("a.csv"), "a");
		Files.setLastModifiedTime(a, FileTime.from(Instant.ofEpochSecond(1_000_000)));
		final SourceProcessor processor = processor(true);
		final ListFilesSource source = ListFilesSource.builder()
			.key("${source::changes}")
			.path(new LinkedHashSet<>(List.of(directory + File.separator + "*.csv")))
			.modifiedSince(ListFilesSource.LAST_POLL)
			.build();

		// The first poll sets the mark; the next one lists the file modified since
		assertEquals(List.of(), processor.process(source).getTable());
		final Path b = Files.writeString(directory.resolve("b.csv"), "b");
		Files.setLastModifiedTime(b, FileTime.from(Instant.ofEpochSecond(1_000_001)));
		assertEquals(List.of(b.toString()), processor.process(source).getTable().stream().map(row -> row.get(0)).toList());
		assertEquals(List.of(), processor.process(source).getTable());
	}

	@Test
	void logFileNotReadDuringTheFirstPollStartsAtItsEndOnceRead() {
		final SourceProcessor processor = processor(true);
		final ReadFileSource log = ReadFileSource.builder()
			.key("${source::lines}")
			.path(directory.toString())
			.log(true)
			.build();
		assertTrue(processor.process(log).isFailed());
		assertEquals(
			Set.of(directory.toString()),
			processor.getTelemetryManager()
				.getHostProperties()
				.getConnectorNamespace("connector")
				.getFilesToStartAtEnd("${source::lines}")
		);
	}

	@Test
	void readFileForEachFileOfAListing() throws IOException {
		final Path a = Files.writeString(directory.resolve("a.log"), "old\n");
		final Path b = Files.writeString(directory.resolve("b.log"), "old\n");
		final SourceProcessor processor = processor(true);
		final TelemetryManager telemetryManager = processor.getTelemetryManager();
		final SourceResult files = processor.process(
			ListFilesSource.builder().path(new LinkedHashSet<>(List.of(directory + File.separator + "*.log"))).build()
		);
		telemetryManager.getHostProperties().getConnectorNamespace("connector").addSourceResult("${source::files}", files);

		final ReadFileSource lines = ReadFileSource.builder()
			.key("${source::lines}")
			.path("$1")
			.log(true)
			.executeForEachEntryOf(ExecuteForEachEntryOf.builder().source("${source::files}").build())
			.build();
		final SourceUpdaterProcessor updater = new SourceUpdaterProcessor(
			processor,
			telemetryManager,
			"connector",
			Map.of(),
			ExtensionManager.empty()
		);

		// The first poll starts at the end of every file, the next one returns the new lines of each file in turn
		assertEquals("", updater.process(lines).getText());
		Files.writeString(a, "a1\n", StandardOpenOption.APPEND);
		Files.writeString(b, "b1\n", StandardOpenOption.APPEND);
		telemetryManager.setStrategyTime(2000L);
		assertEquals("a1\nb1\n", updater.process(lines).getText());
		assertEquals(
			2,
			telemetryManager.getHostProperties().getConnectorNamespace("connector").getFileCursors("${source::lines}").size()
		);
	}

	@Test
	void theEntriesOfARemoteSourceShareOneTransport() throws IOException {
		final IProtocolExtension extension = mock(
			IProtocolExtension.class,
			withSettings().extraInterfaces(IFileTransportExtension.class)
		);
		when(extension.getIdentifier()).thenReturn("files");
		when(extension.isValidConfiguration(any())).thenReturn(true);
		when(extension.getSupportedSources()).thenReturn(Set.of(ReadFileSource.class));
		final FileTransport transport = mock(FileTransport.class);
		when(transport.hostType()).thenReturn(DeviceKind.LINUX);
		// Each file contains its own path
		when(transport.read(anyString(), anyLong(), anyInt())).thenAnswer(invocation -> {
			final byte[] content = (invocation.getArgument(0) + "\n").getBytes(StandardCharsets.UTF_8);
			final int offset = (int) Math.min(content.length, (long) invocation.getArgument(1));
			final int end = Math.min(content.length, offset + (int) invocation.getArgument(2));
			return Optional.of(new ReadResult(Arrays.copyOfRange(content, offset, end), content.length));
		});
		final IFileTransportExtension files = (IFileTransportExtension) extension;
		when(files.openFileTransport(any())).thenThrow(new IOException("No SSH connection to host.")).thenReturn(transport);

		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostname("host")
					.configurations(Map.of(IConfiguration.class, mock(IConfiguration.class)))
					.build()
			)
			.hostProperties(HostProperties.builder().isLocalhost(false).build())
			.strategyTime(1000L)
			.build();
		final SourceProcessor processor = SourceProcessor.builder()
			.telemetryManager(telemetryManager)
			.connectorId("connector")
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();
		telemetryManager.getHostProperties()
			.getConnectorNamespace("connector")
			.addSourceResult("${source::files}", SourceResult.ofTable(List.of(List.of("/a.log"), List.of("/b.log"))));
		final ReadFileSource read = ReadFileSource.builder()
			.key("${source::read}")
			.path("$1")
			.executeForEachEntryOf(ExecuteForEachEntryOf.builder().source("${source::files}").build())
			.build();
		final SourceUpdaterProcessor updater = new SourceUpdaterProcessor(
			processor,
			telemetryManager,
			"connector",
			Map.of(),
			ExtensionManager.empty()
		);

		// A transport that cannot be opened fails the source, and is not kept: the next run tries again
		assertEquals(
			"Entry [/a.log]: Source ${source::read}: No SSH connection to host.",
			updater.process(read).getError()
		);

		// The entries share the one transport, closed with the processor
		assertEquals("/a.log\n/b.log\n", updater.process(read).getText());
		verify(files, times(2)).openFileTransport(telemetryManager);
		verify(transport, never()).close();
		processor.close();
		verify(transport).close();
	}

	@Test
	void emulatedLocalhostNeverReadsItsOwnFiles() throws IOException {
		final Path file = Files.writeString(directory.resolve("app.log"), "line\n");
		// An emulation: a configuration that never contacts the host
		final IConfiguration emulation = mock(IConfiguration.class);
		when(emulation.resolvesHostname()).thenReturn(false);
		final SourceProcessor processor = processor(true);
		processor.getTelemetryManager().getHostConfiguration().setConfigurations(Map.of(IConfiguration.class, emulation));

		assertTrue(processor.process(ReadFileSource.builder().path(file.toString()).build()).isFailed());
		assertTrue(
			processor.process(ListFilesSource.builder().path(new LinkedHashSet<>(List.of(file.toString()))).build())
				.isFailed()
		);
	}

	@Test
	void remoteHostNeedsAnExtension() {
		final SourceProcessor processor = processor(false);
		assertEquals(
			"Not executed: no extension for the ReadFileSource source, or no configuration for its protocol on the host.",
			processor.process(ReadFileSource.builder().path("/var/log/app.log").build()).getError()
		);
		assertTrue(
			processor.process(ListFilesSource.builder().path(new LinkedHashSet<>(List.of("/var/log/*.log"))).build())
				.isFailed()
		);
	}

	@Test
	void localhostAcceptsTheFileSources() {
		final HostConfiguration hostConfiguration = HostConfiguration.builder().build();
		final Set<Class<? extends Source>> local = hostConfiguration.determineAcceptedSources(
			true,
			ExtensionManager.empty()
		);
		assertTrue(local.contains(ListFilesSource.class));
		assertTrue(local.contains(ReadFileSource.class));
		assertFalse(
			hostConfiguration.determineAcceptedSources(false, ExtensionManager.empty()).contains(ReadFileSource.class)
		);
	}
}
