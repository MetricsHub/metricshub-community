package org.metricshub.engine.strategy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.DEFAULT_KEYS;
import static org.metricshub.engine.common.helpers.MetricsHubConstants.MONITOR_ATTRIBUTE_ID;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.client.ClientsExecutor;
import org.metricshub.engine.common.helpers.KnownMonitorType;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.ConnectorIdentity;
import org.metricshub.engine.connector.model.monitor.task.source.SnmpTableSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.extension.TestConfiguration;
import org.metricshub.engine.strategy.collect.CollectStrategy;
import org.metricshub.engine.strategy.command.CommandRunner;
import org.metricshub.engine.strategy.discovery.DiscoveryStrategy;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.strategy.surrounding.AfterAllStrategy;
import org.metricshub.engine.strategy.surrounding.BeforeAllStrategy;
import org.metricshub.engine.telemetry.ConnectorNamespace;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.MonitorFactory;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.telemetry.metric.NumberMetric;

/**
 * The beforeAll/afterAll session of a connector whose run is interrupted, and the monitor jobs that outlive the thread
 * timeout.
 */
class ConnectorSessionTest {

	private static final Path CONNECTORS = Paths.get("src", "test", "resources", "test-files", "strategy", "session");
	private static final String A = "SessionA";
	private static final String B = "SessionB";
	private static final String C = "SessionC";
	private static final String D = "SessionD";
	private static final String NONCE = "${source::beforeAll.nonce}";
	private static final String LOGIN = "${source::beforeAll.login}";
	private static final String LOGOUT = "${source::afterAll.logout}";
	private static final String FAN_DISCOVERY = "${source::monitors.fan.discovery.sources.source(1)}";
	private static final String FAN_COLLECT = "${source::monitors.fan.collect.sources.source(1)}";
	private static final long LONG_TIMEOUT = 300;

	/**
	 * The device: answers a source of a connector.
	 */
	@FunctionalInterface
	private interface Device {
		SourceResult answer(String connectorId, String sourceKey) throws Exception;
	}

	private final IProtocolExtension extension = mock(IProtocolExtension.class);

	/**
	 * The runner of the commands of each connector when each of its sources ran, by source key
	 */
	private final Map<String, Map<String, CommandRunner>> commandRunners = new ConcurrentHashMap<>();
	private TelemetryManager lastTelemetryManager;

	@AfterEach
	void noConnectionIsLeftOpen() {
		// Whatever the way the runs of the test ended
		if (lastTelemetryManager != null) {
			lastTelemetryManager.getHostProperties()
				.getConnectorNamespaces()
				.values()
				.forEach(namespace -> assertNull(namespace.getCommandRunner().get()));
		}
	}

	/**
	 * Asserts that the sources that ran, from beforeAll to afterAll, had the same runner.
	 */
	private void assertOneCommandRunner(final String connectorId, final String... sourceKeys) {
		final Map<String, CommandRunner> runners = commandRunners.get(connectorId);
		assertTrue(runners.keySet().containsAll(Set.of(sourceKeys)), runners.toString());
		assertEquals(1, Set.copyOf(runners.values()).size());
	}

	private TelemetryManager newTelemetryManager(
		final boolean sequential,
		final long strategyTimeout,
		final Device device,
		final String... connectorIds
	) {
		final Map<String, Monitor> connectorMonitors = new HashMap<>();
		for (final String connectorId : connectorIds) {
			final Monitor connectorMonitor = Monitor.builder().type(KnownMonitorType.CONNECTOR.getKey()).build();
			connectorMonitor.addAttribute(MONITOR_ATTRIBUTE_ID, connectorId);
			connectorMonitors.put(
				String.format(AbstractStrategy.CONNECTOR_ID_FORMAT, KnownMonitorType.CONNECTOR.getKey(), connectorId),
				connectorMonitor
			);
		}
		final Monitor hostMonitor = Monitor.builder().type(KnownMonitorType.HOST.getKey()).isEndpoint(true).build();
		final TelemetryManager telemetryManager = TelemetryManager.builder()
			.monitors(
				new HashMap<>(
					Map.of(
						KnownMonitorType.HOST.getKey(),
						new HashMap<>(Map.of("host-1", hostMonitor)),
						KnownMonitorType.CONNECTOR.getKey(),
						connectorMonitors
					)
				)
			)
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId("host-1")
					.hostname("host-1")
					.hostType(DeviceKind.LINUX)
					.sequential(sequential)
					.strategyTimeout(strategyTimeout)
					.configurations(Map.of(TestConfiguration.class, TestConfiguration.builder().build()))
					.build()
			)
			.connectorStore(new ConnectorStore(CONNECTORS))
			.build();

		doReturn(true).when(extension).isValidConfiguration(any());
		doReturn(Set.of(SnmpTableSource.class)).when(extension).getSupportedSources();
		doAnswer(invocation -> {
			final String connectorId = invocation.getArgument(1);
			final String key = invocation.<Source>getArgument(0).getKey();
			final CommandRunner runner = telemetryManager.getHostProperties()
				.getConnectorNamespace(connectorId)
				.getCommandRunner()
				.get();
			if (runner != null) {
				commandRunners.computeIfAbsent(connectorId, _ -> new ConcurrentHashMap<>()).put(key, runner);
			}
			return device.answer(connectorId, key);
		}).when(extension).processSource(any(), anyString(), any());
		lastTelemetryManager = telemetryManager;
		return telemetryManager;
	}

	private DiscoveryStrategy discovery(final TelemetryManager telemetryManager) {
		return DiscoveryStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(System.currentTimeMillis())
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();
	}

	private CollectStrategy collect(final TelemetryManager telemetryManager) {
		return CollectStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(System.currentTimeMillis())
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();
	}

	private static SourceResult table(final String csv) {
		return SourceResult.ofTable(SourceResult.csvToTable(csv, ";"));
	}

	/**
	 * A request the way a protocol extension sends it: an interrupted caller stops waiting and gets nothing.
	 */
	private static SourceResult request(final Callable<SourceResult> io) throws ExecutionException {
		try {
			return ThreadHelper.executeInterruptibly(io);
		} catch (InterruptedException e) {
			return SourceResult.empty();
		}
	}

	/**
	 * Waits for the latch like a request that ignores interrupts, and tells whether it was interrupted.
	 */
	private static boolean awaitIgnoringInterrupts(final CountDownLatch latch) {
		boolean interrupted = false;
		while (true) {
			try {
				latch.await();
				return interrupted;
			} catch (InterruptedException e) {
				interrupted = true;
			}
		}
	}

	private static Set<String> fanIds(final TelemetryManager telemetryManager) {
		final Map<String, Monitor> fans = telemetryManager.findMonitorsByType("fan");
		return fans == null
			? Set.of()
			: fans.values().stream().map(fan -> fan.getAttribute(MONITOR_ATTRIBUTE_ID)).collect(Collectors.toSet());
	}

	private static Monitor createFan(final TelemetryManager telemetryManager, final String connectorId, final String id) {
		return MonitorFactory.builder()
			.monitorType("fan")
			.telemetryManager(telemetryManager)
			.connectorId(connectorId)
			.attributes(new HashMap<>(Map.of(MONITOR_ATTRIBUTE_ID, id)))
			.discoveryTime(System.currentTimeMillis())
			.keys(DEFAULT_KEYS)
			.build()
			.createOrUpdateMonitor();
	}

	@Test
	void testLogoutSentOnAClearThreadAfterAnInterruptDuringAMonitorJob() {
		final AtomicReference<Thread> logoutThread = new AtomicReference<>();
		final AtomicBoolean logoutInterrupted = new AtomicBoolean(true);
		final TelemetryManager telemetryManager = newTelemetryManager(true, LONG_TIMEOUT, (_, key) -> switch (key) {
			case FAN_DISCOVERY -> {
				// The job deadline expires during the monitor job
				Thread.currentThread().interrupt();
				yield table("fan-1");
			}
			case LOGOUT -> {
				logoutThread.set(Thread.currentThread());
				logoutInterrupted.set(Thread.currentThread().isInterrupted());
				yield table("bye");
			}
			default -> table("token-1");
		}, A);

		try {
			discovery(telemetryManager).run();
			assertTrue(Thread.currentThread().isInterrupted(), "The interrupt of the strategy thread is restored");
		} finally {
			Thread.interrupted();
		}

		assertNotNull(logoutThread.get(), "The logout is sent");
		assertNotSame(Thread.currentThread(), logoutThread.get());
		assertFalse(logoutInterrupted.get());
		// The job cut short is not mapped
		assertEquals(Set.of(), fanIds(telemetryManager));
	}

	@Test
	void testCommandsShareOneRunnerFromBeforeAllToAfterAll() {
		for (final boolean sequential : new boolean[] { true, false }) {
			final TelemetryManager telemetryManager = newTelemetryManager(
				sequential,
				LONG_TIMEOUT,
				(_, _) -> table("fan-1;7"),
				A,
				B
			);
			commandRunners.clear();
			discovery(telemetryManager).run();
			assertOneCommandRunner(A, LOGIN, FAN_DISCOVERY, LOGOUT);
			assertOneCommandRunner(B, LOGIN, FAN_DISCOVERY, LOGOUT);
			assertNotSame(commandRunners.get(A).get(LOGIN), commandRunners.get(B).get(LOGIN));

			final CommandRunner ofTheDiscovery = commandRunners.get(A).get(LOGIN);
			commandRunners.clear();
			collect(telemetryManager).run();
			assertOneCommandRunner(A, LOGIN, FAN_COLLECT, LOGOUT);
			assertNotSame(ofTheDiscovery, commandRunners.get(A).get(LOGIN));
		}
	}

	@Test
	void testLogoutSentAfterAnInterruptDuringACollectJob() {
		final AtomicBoolean logoutInterrupted = new AtomicBoolean(true);
		final AtomicInteger logouts = new AtomicInteger();
		final TelemetryManager telemetryManager = newTelemetryManager(true, LONG_TIMEOUT, (_, key) -> switch (key) {
			case FAN_COLLECT -> {
				Thread.currentThread().interrupt();
				yield table("fan-1;7");
			}
			case LOGOUT -> {
				logouts.incrementAndGet();
				logoutInterrupted.set(Thread.currentThread().isInterrupted());
				yield table("bye");
			}
			default -> table("token-1");
		}, A);
		final Monitor fan = createFan(telemetryManager, A, "fan-1");

		try {
			collect(telemetryManager).run();
			assertTrue(Thread.currentThread().isInterrupted(), "The interrupt of the strategy thread is restored");
		} finally {
			Thread.interrupted();
		}

		assertEquals(1, logouts.get());
		assertFalse(logoutInterrupted.get());
		// The job cut short is not collected
		assertNull(fan.getMetric("hw.fan.speed"));
	}

	@Test
	void testLoginAnsweringAfterTheInterruptKeepsItsTokenForTheLogout() throws InterruptedException {
		final CountDownLatch loginSent = new CountDownLatch(1);
		final AtomicReference<TelemetryManager> telemetryManagerRef = new AtomicReference<>();
		final AtomicReference<SourceResult> tokenAtLogout = new AtomicReference<>();
		final TelemetryManager telemetryManager = newTelemetryManager(true, LONG_TIMEOUT, (_, key) -> switch (key) {
			case LOGIN -> request(() -> {
				loginSent.countDown();
				Thread.sleep(500);
				return table("token-1");
			});
			case LOGOUT -> {
				tokenAtLogout.set(
					telemetryManagerRef.get().getHostProperties().getConnectorNamespace(A).getSourceResult(LOGIN)
				);
				yield table("bye");
			}
			default -> table("fan-1");
		}, A);
		telemetryManagerRef.set(telemetryManager);

		// The job deadline expires while the login is on the wire
		final Thread strategyThread = Thread.currentThread();
		final Thread deadline = new Thread(() -> {
			try {
				if (loginSent.await(5, TimeUnit.SECONDS)) {
					strategyThread.interrupt();
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		});
		deadline.start();
		try {
			discovery(telemetryManager).run();
		} finally {
			deadline.join();
			Thread.interrupted();
		}

		assertNotNull(tokenAtLogout.get(), "The logout is sent");
		assertEquals(List.of(List.of("token-1")), tokenAtLogout.get().getTable());
	}

	@Test
	void testRunInterruptedBeforeTheBeforeAllRunsNeitherBeforeAllNorAfterAll() {
		final AtomicInteger surroundingRequests = new AtomicInteger();
		final TelemetryManager telemetryManager = newTelemetryManager(true, LONG_TIMEOUT, (_, key) -> switch (key) {
			case LOGIN, LOGOUT -> {
				surroundingRequests.incrementAndGet();
				yield table("x");
			}
			default -> table("fan-1");
		}, A);

		Thread.currentThread().interrupt();
		try {
			discovery(telemetryManager).run();
		} finally {
			Thread.interrupted();
		}

		assertEquals(0, surroundingRequests.get());
	}

	@Test
	void testAfterAllOfAnInterruptedRunOnlyWithinTheCleanupWindowOfAnOpenedSession() {
		final AtomicInteger logouts = new AtomicInteger();
		final TelemetryManager telemetryManager = newTelemetryManager(true, LONG_TIMEOUT, (_, key) -> {
			if (LOGOUT.equals(key)) {
				logouts.incrementAndGet();
			}
			return table("x");
		}, A);
		final DiscoveryStrategy strategy = discovery(telemetryManager);
		final long now = System.nanoTime();
		final long pastTheWindow = now -
			TimeUnit.SECONDS.toNanos(LONG_TIMEOUT + 1) -
			TimeUnit.MILLISECONDS.toNanos(AbstractStrategy.CLEANUP_WINDOW_MILLIS);

		Thread.currentThread().interrupt();
		try {
			strategy.runAfterAll(telemetryManager.getConnectorStore().getStore().get(A), true, pastTheWindow);
			assertEquals(0, logouts.get(), "Outside the cleanup window");
			strategy.runAfterAll(telemetryManager.getConnectorStore().getStore().get(A), false, now);
			assertEquals(0, logouts.get(), "No session opened by this run");
			strategy.runAfterAll(telemetryManager.getConnectorStore().getStore().get(A), true, now);
			assertEquals(1, logouts.get(), "Within the cleanup window");
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
		}

		// Not interrupted: the afterAll always runs
		strategy.runAfterAll(telemetryManager.getConnectorStore().getStore().get(A), false, pastTheWindow);
		assertEquals(2, logouts.get());
	}

	@Test
	void testLoginAnsweredLateInItsGraceIsStillLoggedOut() {
		final AtomicInteger logouts = new AtomicInteger();
		final TelemetryManager telemetryManager = newTelemetryManager(true, LONG_TIMEOUT, (_, key) -> {
			if (LOGOUT.equals(key)) {
				logouts.incrementAndGet();
			}
			return table("x");
		}, A);
		final DiscoveryStrategy strategy = discovery(telemetryManager);
		// The deadline cut a login, answered 4.5 s later, within the 5 s grace of the beforeAll
		final long runStartTime = System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(LONG_TIMEOUT * 1000 + 4500);

		Thread.currentThread().interrupt();
		try {
			strategy.runAfterAll(telemetryManager.getConnectorStore().getStore().get(A), true, runStartTime);
		} finally {
			Thread.interrupted();
		}

		assertEquals(1, logouts.get());
	}

	@Test
	void testLogoutWaitsForTheJobsOfACancelledPool() {
		assertLogoutAfterTheCutJobsStop(false, false);
	}

	@Test
	void testCollectLogoutWaitsForTheJobsOfACancelledPool() {
		assertLogoutAfterTheCutJobsStop(true, false);
	}

	@Test
	void testLogoutWaitsForTheJobsOfADeferredPoolCutAtTheDeadline() {
		assertLogoutAfterTheCutJobsStop(false, true);
	}

	@Test
	void testCollectLogoutWaitsForTheJobsOfADeferredPoolCutAtTheDeadline() {
		assertLogoutAfterTheCutJobsStop(true, true);
	}

	/**
	 * The monitor job of connector A ignores its interrupt for 300 ms once its pool is cut: when a reload cancels the run
	 * while the strategy waits for the pool, or, for a pool deferred past the thread timeout, at the strategy deadline.
	 * The logout of A, which closes the session the job uses, must come after the job stopped.
	 *
	 * @param collect  Whether to run the collect strategy rather than the discovery
	 * @param deferred Whether the pool is deferred and cut at the strategy deadline rather than cancelled
	 */
	private void assertLogoutAfterTheCutJobsStop(final boolean collect, final boolean deferred) {
		final Thread strategyThread = Thread.currentThread();
		final AtomicLong jobEnd = new AtomicLong();
		final AtomicInteger logouts = new AtomicInteger();
		final AtomicBoolean jobStoppedAtLogout = new AtomicBoolean();
		final String job = collect ? FAN_COLLECT : FAN_DISCOVERY;
		final TelemetryManager telemetryManager = newTelemetryManager(false, deferred ? 3 : LONG_TIMEOUT, (_, key) -> {
			if (job.equals(key)) {
				if (deferred) {
					// Until the strategy deadline cuts the pool
					final long cut = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
					while (!Thread.currentThread().isInterrupted() && System.nanoTime() - cut < 0) {
						Thread.onSpinWait();
					}
				} else {
					strategyThread.interrupt();
				}
				// A job that ignores its interrupt for a while, then ends
				final long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(300);
				while (System.nanoTime() - end < 0) {
					Thread.onSpinWait();
				}
				jobEnd.set(System.nanoTime());
				return table("fan-1;7");
			}
			if (LOGOUT.equals(key)) {
				logouts.incrementAndGet();
				jobStoppedAtLogout.set(jobEnd.get() != 0);
			}
			return table("token");
		}, A);
		createFan(telemetryManager, A, "fan-1");
		final AbstractStrategy strategy = spy(collect ? collect(telemetryManager) : discovery(telemetryManager));
		doReturn(1L).when(strategy).getThreadTimeout();

		try {
			strategy.run();
		} finally {
			Thread.interrupted();
		}

		assertEquals(1, logouts.get(), "The logout is sent");
		assertTrue(jobStoppedAtLogout.get(), "The logout comes after the job stopped");
		assertOneCommandRunner(A, LOGIN, job, LOGOUT);
	}

	@Test
	void testOnlyOneAfterAllOfAnInterruptedRunUsesTheCleanupGrace() {
		final AtomicInteger logouts = new AtomicInteger();
		final TelemetryManager telemetryManager = newTelemetryManager(true, LONG_TIMEOUT, (_, key) -> {
			if (LOGOUT.equals(key)) {
				logouts.incrementAndGet();
			}
			return table("x");
		}, A, B);
		final DiscoveryStrategy strategy = discovery(telemetryManager);
		final long now = System.nanoTime();

		// A reload cancels the run long before its timeout, and two connectors whose session it opened end afterwards
		Thread.currentThread().interrupt();
		try {
			strategy.runAfterAll(telemetryManager.getConnectorStore().getStore().get(A), true, now);
			strategy.runAfterAll(telemetryManager.getConnectorStore().getStore().get(B), true, now);
		} finally {
			Thread.interrupted();
		}

		// Each graced afterAll may last 3 s: one only, so that the run ends before ContextExecutor abandons it
		assertEquals(1, logouts.get());
	}

	@Test
	void testConnectorWithoutAfterAllLeavesTheCleanupGraceToTheNextOne() {
		final AtomicInteger logouts = new AtomicInteger();
		final TelemetryManager telemetryManager = newTelemetryManager(true, LONG_TIMEOUT, (_, key) -> {
			if (LOGOUT.equals(key)) {
				logouts.incrementAndGet();
			}
			return table("x");
		}, A);
		final DiscoveryStrategy strategy = discovery(telemetryManager);
		final long now = System.nanoTime();
		final Connector withoutAfterAll = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().compiledFilename("WithoutAfterAll").build())
			.build();

		// A cancelled run ends a connector that closes nothing, then the one whose session it opened
		Thread.currentThread().interrupt();
		try {
			strategy.runAfterAll(withoutAfterAll, true, now);
			strategy.runAfterAll(telemetryManager.getConnectorStore().getStore().get(A), true, now);
		} finally {
			Thread.interrupted();
		}

		assertEquals(1, logouts.get());
	}

	private BeforeAllStrategy beforeAll(final TelemetryManager telemetryManager, final String connectorId) {
		return BeforeAllStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(System.currentTimeMillis())
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.connector(telemetryManager.getConnectorStore().getStore().get(connectorId))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();
	}

	@Test
	void testBeforeAllCancelledDuringASourceEndsItAndStartsNoOther() {
		final Thread strategyThread = Thread.currentThread();
		final AtomicInteger beforeAllRequests = new AtomicInteger();
		final AtomicReference<String> firstSource = new AtomicReference<>();
		final AtomicBoolean stoppingSeen = new AtomicBoolean();
		final TelemetryManager telemetryManager = newTelemetryManager(true, LONG_TIMEOUT, (_, key) -> {
			if (key.startsWith("${source::beforeAll.") && beforeAllRequests.getAndIncrement() == 0) {
				firstSource.set(key);
				// The cancel of a reload while the first source runs, which answers within the grace
				strategyThread.interrupt();
				final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
				while (!ThreadHelper.isStopping() && System.nanoTime() - end < 0) {
					Thread.onSpinWait();
				}
				stoppingSeen.set(ThreadHelper.isStopping());
			}
			return table("token");
		}, C);
		final BeforeAllStrategy beforeAllStrategy = beforeAll(telemetryManager, C);

		try {
			beforeAllStrategy.run();
			assertTrue(Thread.currentThread().isInterrupted());
		} finally {
			Thread.interrupted();
		}

		// The source that ran keeps its answer, for the logout, and no other source starts
		assertTrue(stoppingSeen.get());
		assertEquals(1, beforeAllRequests.get());
		assertTrue(beforeAllStrategy.isOpened());
		assertNotNull(telemetryManager.getHostProperties().getConnectorNamespace(C).getSourceResult(firstSource.get()));
	}

	@Test
	void testBeforeAllThatThrowsAfterItsLoginStillNeedsItsLogout() {
		final IllegalStateException failure = new IllegalStateException("profile parser bug");
		final TelemetryManager telemetryManager = newTelemetryManager(true, LONG_TIMEOUT, (_, key) -> {
			if ("${source::beforeAll.profile}".equals(key)) {
				throw failure;
			}
			return table("token");
		}, C);
		final BeforeAllStrategy beforeAllStrategy = beforeAll(telemetryManager, C);

		// The login answers, then the next source throws: a tool runs its afterAll in a finally
		assertSame(failure, assertThrows(IllegalStateException.class, beforeAllStrategy::run));
		assertTrue(beforeAllStrategy.isOpened());
	}

	@Test
	void testBeforeAllTellsWhetherItMayHaveOpenedASession() {
		final AtomicInteger requests = new AtomicInteger();
		final TelemetryManager telemetryManager = newTelemetryManager(true, LONG_TIMEOUT, (_, _) -> {
			requests.incrementAndGet();
			return table("token");
		}, A);
		final Connector withoutBeforeAll = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().compiledFilename("WithoutBeforeAll").build())
			.build();
		telemetryManager.getConnectorStore().getStore().put("WithoutBeforeAll", withoutBeforeAll);

		// Skipped by an interrupt: nothing sent, nothing to close
		final BeforeAllStrategy skipped = beforeAll(telemetryManager, A);
		final BeforeAllStrategy noSourceInterrupted = beforeAll(telemetryManager, "WithoutBeforeAll");
		Thread.currentThread().interrupt();
		try {
			skipped.run();
			noSourceInterrupted.run();
		} finally {
			Thread.interrupted();
		}
		assertEquals(0, requests.get());
		assertFalse(skipped.isOpened());
		assertFalse(noSourceInterrupted.isOpened());

		// Started: its session must be closed. A connector without beforeAll keeps its afterAll as before
		final BeforeAllStrategy started = beforeAll(telemetryManager, A);
		final BeforeAllStrategy noSource = beforeAll(telemetryManager, "WithoutBeforeAll");
		started.run();
		noSource.run();
		assertEquals(1, requests.get());
		assertTrue(started.isOpened());
		assertTrue(noSource.isOpened());

		// Its login failed: the failed table it stored opened nothing, so an interrupted run sends no logout
		final TelemetryManager refused = newTelemetryManager(
			true,
			LONG_TIMEOUT,
			(_, _) -> SourceResult.failed("refused"),
			A
		);
		final BeforeAllStrategy failed = beforeAll(refused, A);
		failed.run();
		assertFalse(failed.isOpened());
	}

	@Test
	void testDiscoveryStoppedByAFailedSourceIsAnUntrustedRun() {
		final AtomicBoolean refuse = new AtomicBoolean();
		final TelemetryManager telemetryManager = newTelemetryManager(
			true,
			LONG_TIMEOUT,
			(_, key) -> FAN_DISCOVERY.equals(key) && refuse.get() ? SourceResult.failed("timeout") : table("fan-1"),
			A
		);
		discovery(telemetryManager).run();
		assertEquals(Set.of("fan-1"), fanIds(telemetryManager));
		final Long firstDiscoveryTime = telemetryManager.findMonitorsByType("fan")
			.values()
			.iterator()
			.next()
			.getDiscoveryTime();

		refuse.set(true);
		final DiscoveryStrategy failed = discovery(telemetryManager);
		failed.run();

		// Kept as they are, discovery time included: the hardware post discovery leaves their present status alone
		assertEquals(Set.of("fan-1"), fanIds(telemetryManager));
		assertEquals(
			firstDiscoveryTime,
			telemetryManager.findMonitorsByType("fan").values().iterator().next().getDiscoveryTime()
		);
		assertEquals(
			failed.getStrategyTime(),
			telemetryManager.getHostProperties().getConnectorNamespace(A).getUntrustedRuns().get("fan")
		);
	}

	@Test
	void testFailedAfterAllPutsBackItsEarlierTable() {
		final AtomicBoolean refuse = new AtomicBoolean();
		final TelemetryManager telemetryManager = newTelemetryManager(
			true,
			LONG_TIMEOUT,
			(_, _) -> refuse.get() ? SourceResult.failed("refused") : table("bye"),
			A
		);
		final Supplier<AfterAllStrategy> afterAll = () -> AfterAllStrategy.builder()
			.telemetryManager(telemetryManager)
			.strategyTime(System.currentTimeMillis())
			.clientsExecutor(new ClientsExecutor(telemetryManager))
			.connector(telemetryManager.getConnectorStore().getStore().get(A))
			.extensionManager(ExtensionManager.builder().withProtocolExtensions(List.of(extension)).build())
			.build();
		afterAll.get().run();
		refuse.set(true);
		afterAll.get().run();

		// The afterAll ends the run: a job of the next run reading its table must not fail for good, nor fail the afterAll
		// in turn when the afterAll reads it
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(A);
		assertEquals(table("bye"), namespace.getSourceResult(LOGOUT));
		assertTrue(namespace.getUnansweredSourceKeys().contains(LOGOUT));
	}

	/**
	 * Runs the beforeAll of connector D (a nonce, then a login that uses it) with the given answer of its sources, on a
	 * namespace that holds the login token of an earlier run, then the afterAll of an interrupted run in its cleanup
	 * window. Returns the tokens the logout sent.
	 *
	 * @param answer The answer of the beforeAll sources, which may interrupt the strategy thread
	 * @return The tokens sent by the logout, empty when no logout is sent
	 */
	private List<String> logoutTokensAfterTheBeforeAll(final Device answer) {
		final List<String> logoutTokens = Collections.synchronizedList(new ArrayList<>());
		final AtomicReference<TelemetryManager> holder = new AtomicReference<>();
		final TelemetryManager telemetryManager = newTelemetryManager(true, LONG_TIMEOUT, (connectorId, key) -> {
			if (LOGOUT.equals(key)) {
				final ConnectorNamespace namespace = holder.get().getHostProperties().getConnectorNamespace(connectorId);
				logoutTokens.add(String.valueOf(namespace.getSourceResult(LOGIN).getTable()));
				return table("bye");
			}
			return answer.answer(connectorId, key);
		}, D);
		holder.set(telemetryManager);
		// The logout sends the token of the login, as the reference of an HTTP header would
		telemetryManager.getConnectorStore().getStore().get(D).getAfterAll().get("logout").setReferences(Set.of(LOGIN));
		telemetryManager.getHostProperties()
			.getConnectorNamespace(D)
			.addSourceResult(LOGIN, table("token-of-an-earlier-run"));
		final BeforeAllStrategy beforeAllStrategy = beforeAll(telemetryManager, D);
		final long runStartTime = System.nanoTime();

		try {
			beforeAllStrategy.run();
			discovery(telemetryManager).runAfterAll(
				telemetryManager.getConnectorStore().getStore().get(D),
				beforeAllStrategy.isOpened(),
				runStartTime
			);
		} finally {
			Thread.interrupted();
		}
		return logoutTokens;
	}

	/**
	 * The answer of a beforeAll source that interrupts the strategy thread, then waits for the shelter to see it.
	 *
	 * @param strategyThread The strategy thread
	 * @return the token
	 */
	private static SourceResult interruptAndAnswer(final Thread strategyThread) {
		strategyThread.interrupt();
		final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
		while (!ThreadHelper.isStopping() && System.nanoTime() - end < 0) {
			Thread.onSpinWait();
		}
		return table("token-of-this-run");
	}

	@Test
	void testBeforeAllCutBeforeItsLoginSendsNoLogoutWithAnEarlierToken() {
		final Thread strategyThread = Thread.currentThread();
		final AtomicInteger logins = new AtomicInteger();
		// The cancel arrives during the nonce: the login is not sent
		final List<String> logoutTokens = logoutTokensAfterTheBeforeAll((_, key) -> {
			if (LOGIN.equals(key)) {
				logins.incrementAndGet();
			}
			return NONCE.equals(key) ? interruptAndAnswer(strategyThread) : table("token-of-this-run");
		});

		assertEquals(0, logins.get());
		assertEquals(List.of(), logoutTokens);
	}

	@Test
	void testLoginAnsweredWithinItsGraceIsLoggedOutWithItsToken() {
		final Thread strategyThread = Thread.currentThread();
		// The cancel arrives during the login, which answers within its grace
		final List<String> logoutTokens = logoutTokensAfterTheBeforeAll(
			(_, key) -> LOGIN.equals(key) ? interruptAndAnswer(strategyThread) : table("nonce")
		);

		assertEquals(List.of("[[token-of-this-run]]"), logoutTokens);
	}

	@Test
	void testLoginCutAtTheEndOfItsGraceSendsNoLogoutWithAnEarlierToken() {
		final Thread strategyThread = Thread.currentThread();
		final CountDownLatch never = new CountDownLatch(1);
		// The cancel arrives during the login, which never answers: the shelter gives up on it after its grace
		final List<String> logoutTokens;
		try {
			logoutTokens = logoutTokensAfterTheBeforeAll((_, key) -> {
				if (LOGIN.equals(key)) {
					strategyThread.interrupt();
					return request(() -> {
						never.await();
						return table("token-of-this-run");
					});
				}
				return table("nonce");
			});
		} finally {
			never.countDown();
		}

		assertEquals(List.of(), logoutTokens);
	}

	@Test
	void testDeferredConnectorStillEndsWhenALaterConnectorFails() {
		final CountDownLatch release = new CountDownLatch(1);
		final AtomicInteger logouts = new AtomicInteger();
		final TelemetryManager telemetryManager = newTelemetryManager(false, LONG_TIMEOUT, (connectorId, key) -> {
			if (FAN_DISCOVERY.equals(key) && A.equals(connectorId)) {
				awaitIgnoringInterrupts(release);
				return table("fan-1");
			}
			if (LOGOUT.equals(key) && A.equals(connectorId)) {
				logouts.incrementAndGet();
			}
			return table("token");
		}, A, B);
		final DiscoveryStrategy strategy = spy(discovery(telemetryManager));
		doReturn(1L).when(strategy).getThreadTimeout();
		final IllegalStateException failure = new IllegalStateException("connector B failed");
		doAnswer(invocation -> {
			if (B.equals(invocation.<Connector>getArgument(0).getCompiledFilename())) {
				// The jobs of A, deferred past the thread timeout, end a little later
				Thread.ofVirtual().start(() -> {
					try {
						Thread.sleep(300);
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					}
					release.countDown();
				});
				throw failure;
			}
			return invocation.callRealMethod();
		}).when(strategy).validateConnectorDetectionCriteria(any(), anyString(), anyString());

		try {
			assertSame(failure, assertThrows(IllegalStateException.class, strategy::run));
		} finally {
			release.countDown();
		}

		// A ends as without the failure of B: its jobs are waited for and its session is closed
		assertEquals(1, logouts.get());
		assertEquals(Set.of("fan-1"), fanIds(telemetryManager));
	}

	@Test
	void testDeferredConnectorWhoseJobsEndInTimeIsNotHeldBackByAnEarlierOne() throws InterruptedException {
		final CountDownLatch never = new CountDownLatch(1);
		final Map<String, AtomicInteger> logouts = Map.of(A, new AtomicInteger(), B, new AtomicInteger());
		final TelemetryManager telemetryManager = newTelemetryManager(false, LONG_TIMEOUT, (connectorId, key) -> {
			if (FAN_DISCOVERY.equals(key)) {
				if (A.equals(connectorId)) {
					// The jobs of A never end before the deadline
					return request(() -> {
						never.await();
						return table("fan-1");
					});
				}
				// The jobs of B end shortly after the thread timeout
				final long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500);
				while (System.nanoTime() - end < 0) {
					Thread.onSpinWait();
				}
				return table("fan-2");
			}
			if (LOGOUT.equals(key)) {
				logouts.get(connectorId).incrementAndGet();
			}
			return table("token");
		}, A, B);
		final DiscoveryStrategy strategy = spy(discovery(telemetryManager));
		doReturn(1L).when(strategy).getThreadTimeout();
		final CountDownLatch bEnded = new CountDownLatch(1);
		doAnswer(invocation -> {
			invocation.callRealMethod();
			if (B.equals(invocation.<Connector>getArgument(0).getCompiledFilename())) {
				bEnded.countDown();
			}
			return null;
		}).when(strategy).runAfterAll(any(), anyBoolean(), anyLong());
		// ContextExecutor interrupts the strategy thread at its timeout, while the strategy waits for the jobs of A: once
		// B ended, or after 10 s if B is held back. The strategy deadline is far away, so only this interrupt cuts A.
		final Thread strategyThread = Thread.currentThread();
		final Thread timeout = Thread.ofVirtual().start(() -> {
			try {
				bEnded.await(10, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				return;
			}
			strategyThread.interrupt();
		});

		try {
			strategy.run();
		} finally {
			timeout.join();
			Thread.interrupted();
			never.countDown();
		}

		// B logged out once its jobs ended, before the timeout: the cleanup grace of the interrupted run is left to A
		assertEquals(1, logouts.get(B).get());
		assertEquals(1, logouts.get(A).get());
	}

	@Test
	void testPoolStopBudgetStartsWhenThePoolIsCut() throws InterruptedException {
		final TelemetryManager telemetryManager = newTelemetryManager(true, LONG_TIMEOUT, (_, _) -> table("x"), A);
		final DiscoveryStrategy strategy = discovery(telemetryManager);
		final CountDownLatch release = new CountDownLatch(1);
		final ExecutorService pool = Executors.newSingleThreadExecutor();
		// A job that ignores its interrupt
		pool.execute(() -> awaitIgnoringInterrupts(release));
		pool.shutdown();

		try {
			strategy.cutPool(pool);
			// The budget was spent while the strategy was busy elsewhere
			Thread.sleep(TimeUnit.SECONDS.toMillis(AbstractStrategy.POOL_STOP_SECONDS) + 200);
			final long start = System.nanoTime();
			strategy.awaitPoolStop(pool, "host-1");
			assertTrue(System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(500), "No new wait after the budget");
		} finally {
			release.countDown();
		}
	}

	@Test
	void testAfterAllGivenUpOnSendsNothingMoreWhenItsInterruptIsSwallowed() throws InterruptedException {
		final CountDownLatch givenUp = new CountDownLatch(1);
		final AtomicInteger afterAllRequests = new AtomicInteger();
		final AtomicReference<Thread> afterAllThread = new AtomicReference<>();
		final TelemetryManager telemetryManager = newTelemetryManager(true, LONG_TIMEOUT, (_, key) -> {
			if (key.startsWith("${source::afterAll.") && afterAllRequests.getAndIncrement() == 0) {
				afterAllThread.set(Thread.currentThread());
				// A request that swallows every interrupt, the cancel of the shelter included
				awaitIgnoringInterrupts(givenUp);
				Thread.interrupted();
			}
			return table("x");
		}, C);
		final DiscoveryStrategy strategy = discovery(telemetryManager);

		// The afterAll of a cancelled run outlives its grace: the shelter gives up on it
		Thread.currentThread().interrupt();
		try {
			strategy.runAfterAll(telemetryManager.getConnectorStore().getStore().get(C), true, System.nanoTime());
		} finally {
			Thread.interrupted();
		}
		givenUp.countDown();
		afterAllThread.get().join(5000);

		// It resumes with a clear interrupt status, yet sends no other afterAll source and stores nothing
		assertFalse(afterAllThread.get().isAlive());
		assertEquals(1, afterAllRequests.get());
		final ConnectorNamespace namespace = telemetryManager.getHostProperties().getConnectorNamespace(C);
		assertNull(namespace.getSourceResult(LOGOUT));
		assertNull(namespace.getSourceResult("${source::afterAll.audit}"));
	}

	@Test
	void testDeferredPoolIsCutWhenAShelteredBeforeAllSeesTheCancel() {
		assertDeferredPoolCutDuringTheBeforeAllOfTheNextConnector(false);
	}

	@Test
	void testDeferredCollectPoolIsCutWhenAShelteredBeforeAllSeesTheCancel() {
		assertDeferredPoolCutDuringTheBeforeAllOfTheNextConnector(true);
	}

	/**
	 * The monitor job of connector A outlives the thread timeout, then the run is cancelled while the strategy thread
	 * waits for the sheltered beforeAll of connector B, which clears its interrupt. The job of A must be interrupted
	 * without waiting for that beforeAll to end.
	 *
	 * @param collect Whether to run the collect strategy rather than the discovery
	 */
	private void assertDeferredPoolCutDuringTheBeforeAllOfTheNextConnector(final boolean collect) {
		final CountDownLatch never = new CountDownLatch(1);
		final CountDownLatch jobCut = new CountDownLatch(1);
		final AtomicBoolean cutDuringTheLogin = new AtomicBoolean();
		final Thread strategyThread = Thread.currentThread();
		final String job = collect ? FAN_COLLECT : FAN_DISCOVERY;
		final TelemetryManager telemetryManager = newTelemetryManager(false, LONG_TIMEOUT, (connectorId, key) -> {
			if (job.equals(key) && A.equals(connectorId)) {
				final SourceResult answer = request(() -> {
					never.await();
					return table("fan-1;7");
				});
				jobCut.countDown();
				return answer;
			}
			if (LOGIN.equals(key) && B.equals(connectorId)) {
				// The cancel of a reload, while the login of B runs on its sheltered thread
				strategyThread.interrupt();
				boolean cut = false;
				final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
				while (!cut && System.nanoTime() - end < 0) {
					try {
						cut = jobCut.await(end - System.nanoTime(), TimeUnit.NANOSECONDS);
					} catch (InterruptedException e) {
						// A login that ignores interrupts
					}
				}
				cutDuringTheLogin.set(cut);
			}
			return table("token");
		}, A, B);
		createFan(telemetryManager, A, "fan-1");
		final AbstractStrategy strategy = spy(collect ? collect(telemetryManager) : discovery(telemetryManager));
		doReturn(1L).when(strategy).getThreadTimeout();

		try {
			strategy.run();
		} finally {
			Thread.interrupted();
			never.countDown();
		}

		assertTrue(cutDuringTheLogin.get());
	}

	@Test
	void testDeferredPoolIsCutOnceTheStrategyThreadIsInterrupted() {
		assertDeferredPoolCutWhileTheNextConnectorRuns(false);
	}

	@Test
	void testDeferredCollectPoolIsCutOnceTheStrategyThreadIsInterrupted() {
		assertDeferredPoolCutWhileTheNextConnectorRuns(true);
	}

	/**
	 * The monitor job of connector A outlives the thread timeout, then the run is cancelled while the strategy thread is
	 * busy with connector B, in code that ignores interrupts. The job of A must be interrupted without waiting for the
	 * strategy thread.
	 *
	 * @param collect Whether to run the collect strategy rather than the discovery
	 */
	private void assertDeferredPoolCutWhileTheNextConnectorRuns(final boolean collect) {
		final CountDownLatch never = new CountDownLatch(1);
		final CountDownLatch jobCut = new CountDownLatch(1);
		final String job = collect ? FAN_COLLECT : FAN_DISCOVERY;
		final TelemetryManager telemetryManager = newTelemetryManager(false, LONG_TIMEOUT, (connectorId, key) -> {
			if (job.equals(key) && A.equals(connectorId)) {
				final SourceResult answer = request(() -> {
					never.await();
					return table("fan-1;7");
				});
				jobCut.countDown();
				return answer;
			}
			return table("token");
		}, A, B);
		createFan(telemetryManager, A, "fan-1");
		final AbstractStrategy strategy = spy(collect ? collect(telemetryManager) : discovery(telemetryManager));
		doReturn(1L).when(strategy).getThreadTimeout();
		final AtomicBoolean cutWhileBusy = new AtomicBoolean();
		doAnswer(invocation -> {
			if (B.equals(invocation.<Connector>getArgument(0).getCompiledFilename())) {
				Thread.currentThread().interrupt();
				final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
				while (jobCut.getCount() > 0 && System.nanoTime() - end < 0) {
					Thread.onSpinWait();
				}
				cutWhileBusy.set(jobCut.getCount() == 0);
			}
			return invocation.callRealMethod();
		}).when(strategy).validateConnectorDetectionCriteria(any(), anyString(), anyString());

		try {
			strategy.run();
		} finally {
			Thread.interrupted();
			never.countDown();
		}

		assertTrue(cutWhileBusy.get());
	}

	@Test
	void testBlockingLogoutOfAnInterruptedRunIsBounded() throws InterruptedException {
		final CountDownLatch release = new CountDownLatch(1);
		final AtomicBoolean logoutCancelled = new AtomicBoolean();
		final CountDownLatch logoutEnded = new CountDownLatch(1);
		final TelemetryManager telemetryManager = newTelemetryManager(true, LONG_TIMEOUT, (_, key) -> switch (key) {
			case FAN_DISCOVERY -> {
				Thread.currentThread().interrupt();
				yield table("fan-1");
			}
			case LOGOUT -> {
				logoutCancelled.set(awaitIgnoringInterrupts(release));
				logoutEnded.countDown();
				yield table("bye");
			}
			default -> table("token-1");
		}, A);

		final long start = System.nanoTime();
		try {
			discovery(telemetryManager).run();
		} finally {
			Thread.interrupted();
		}
		final long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
		release.countDown();

		// The 2 s grace of the afterAll, then 1 s for the cancelled logout, which blocks until released: any return far
		// below the 300 s strategy timeout proves the bound, the rest is room for a loaded host
		assertTrue(elapsedMillis >= 2_900, "Returned after " + elapsedMillis + " ms");
		assertTrue(elapsedMillis < 10_000, "Returned after " + elapsedMillis + " ms");
		// The logout tells whether it was cancelled on its own thread, once released
		assertTrue(logoutEnded.await(5, TimeUnit.SECONDS));
		assertTrue(logoutCancelled.get());
	}

	@Test
	void testPoolPastTheThreadTimeoutIsJoinedAfterTheNextConnectors() {
		final CountDownLatch nextConnectorStarted = new CountDownLatch(1);
		final List<String> events = Collections.synchronizedList(new ArrayList<>());
		final TelemetryManager telemetryManager = newTelemetryManager(
			false,
			LONG_TIMEOUT,
			(connectorId, key) -> switch (key) {
				case LOGIN -> {
					if (B.equals(connectorId)) {
						nextConnectorStarted.countDown();
					}
					yield table("token");
				}
				case FAN_DISCOVERY -> A.equals(connectorId) ? request(() -> {
					// Answers once the next connector started, after the thread timeout of this one
					events.add(nextConnectorStarted.await(5, TimeUnit.SECONDS) ? "job A" : "job A alone");
					return table("fanA");
				}) : table("fanB");
				case LOGOUT -> {
					events.add("logout " + connectorId);
					yield table("bye");
				}
				default -> SourceResult.empty();
			},
			A,
			B
		);
		final DiscoveryStrategy strategy = spy(discovery(telemetryManager));
		doReturn(1L).when(strategy).getThreadTimeout();

		strategy.run();

		// The next connector started while the job of the first one was still running, and the job was still mapped
		assertTrue(events.contains("job A"), events::toString);
		assertEquals(Set.of("fanA", "fanB"), fanIds(telemetryManager));
		// The first connector logs out only once its job is done, after the next connector
		assertEquals("logout " + A, events.get(events.size() - 1), events::toString);
		assertTrue(events.indexOf("logout " + B) < events.indexOf("logout " + A), events::toString);
	}

	@Test
	void testPoolPastTheStrategyDeadlineIsCutAndAbandoned() throws InterruptedException {
		final CountDownLatch never = new CountDownLatch(1);
		final CountDownLatch jobCut = new CountDownLatch(1);
		final AtomicInteger logouts = new AtomicInteger();
		final TelemetryManager telemetryManager = newTelemetryManager(false, 2, (_, key) -> switch (key) {
			case FAN_DISCOVERY -> {
				final SourceResult answer = request(() -> {
					never.await();
					return table("fan-1");
				});
				if (Thread.currentThread().isInterrupted()) {
					jobCut.countDown();
				}
				yield answer;
			}
			case LOGOUT -> {
				logouts.incrementAndGet();
				yield table("bye");
			}
			default -> table("token");
		}, A);
		createFan(telemetryManager, A, "fan-old");
		final DiscoveryStrategy strategy = spy(discovery(telemetryManager));
		doReturn(1L).when(strategy).getThreadTimeout();

		final long start = System.nanoTime();
		strategy.run();
		final long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

		// Waited past the 1 s thread timeout, until the 2 s strategy deadline, then cut the job
		assertTrue(elapsedMillis >= 1_900, "Returned after " + elapsedMillis + " ms");
		assertTrue(elapsedMillis < 3_500, "Returned after " + elapsedMillis + " ms");
		assertTrue(jobCut.await(1, TimeUnit.SECONDS));
		never.countDown();
		// Abandoned: nothing mapped, nothing removed, and the session closed
		assertEquals(Set.of("fan-old"), fanIds(telemetryManager));
		assertEquals(1, logouts.get());
	}

	@Test
	void testCollectPoolPastTheThreadTimeoutIsCollectedBeforeTheDeadline() {
		final List<String> events = Collections.synchronizedList(new ArrayList<>());
		final TelemetryManager telemetryManager = newTelemetryManager(false, LONG_TIMEOUT, (_, key) -> switch (key) {
			case FAN_COLLECT -> request(() -> {
				Thread.sleep(1_500);
				events.add("job");
				return table("fan-1;7");
			});
			case LOGOUT -> {
				events.add("logout");
				yield table("bye");
			}
			default -> table("token");
		}, A);
		final Monitor fan = createFan(telemetryManager, A, "fan-1");
		final CollectStrategy strategy = spy(collect(telemetryManager));
		doReturn(1L).when(strategy).getThreadTimeout();

		strategy.run();

		final NumberMetric speed = fan.getMetric("hw.fan.speed", NumberMetric.class);
		assertNotNull(speed, "The job past the thread timeout is collected");
		assertEquals(7.0, speed.getValue());
		assertEquals(List.of("job", "logout"), events);
	}

	@Test
	void testStrategyStuckInARequestEndsRightAfterItsTimeout() {
		final CountDownLatch release = new CountDownLatch(1);
		final AtomicInteger logouts = new AtomicInteger();
		final TelemetryManager telemetryManager = newTelemetryManager(true, 1, (_, key) -> switch (key) {
			case FAN_DISCOVERY -> request(() -> {
				awaitIgnoringInterrupts(release);
				return table("fan-1");
			});
			case LOGOUT -> {
				logouts.incrementAndGet();
				yield table("bye");
			}
			default -> table("token");
		}, A);

		final long start = System.nanoTime();
		try {
			assertThrows(TimeoutException.class, () -> new ContextExecutor(discovery(telemetryManager)).execute());
		} finally {
			release.countDown();
		}
		final long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

		// The strategy thread ended right after the interrupt: ContextExecutor did not wait its 10 s grace
		assertTrue(elapsedMillis < 4_000, "Returned after " + elapsedMillis + " ms");
		assertEquals(1, logouts.get());
		assertEquals(Set.of(), fanIds(telemetryManager));
	}
}
