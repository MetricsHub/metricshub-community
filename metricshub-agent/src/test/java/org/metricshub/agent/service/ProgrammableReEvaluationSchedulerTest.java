package org.metricshub.agent.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.agent.config.AgentConfig;
import org.metricshub.agent.context.AgentContext;
import org.metricshub.agent.service.ProgrammableReEvaluationScheduler.ReEvaluationOutcome;
import org.metricshub.agent.service.ReloadService.ReloadResult;
import org.metricshub.engine.extension.ExtensionManager;
import org.metricshub.engine.extension.IConfigurationProvider;
import org.metricshub.engine.extension.ScheduledReEvaluation;
import org.metricshub.programmable.configuration.ProgrammableConfigurationProvider;
import org.metricshub.web.AgentContextHolder;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.support.CronTrigger;

class ProgrammableReEvaluationSchedulerTest {

	/** A reload callback that counts its calls and applies resource-level changes. */
	private static ProgrammableReEvaluationScheduler.ReloadTrigger countingReload(final AtomicInteger reloadCount) {
		return () -> {
			reloadCount.incrementAndGet();
			return ReloadResult.LOCAL_ONLY;
		};
	}

	/** Builds a context holder exposing the given providers through an extension manager. */
	private static AgentContextHolder holderFor(final IConfigurationProvider... providers) {
		final ExtensionManager extensionManager = ExtensionManager.builder()
			.withConfigurationProviderExtensions(List.of(providers))
			.build();
		final AgentContext context = mock(AgentContext.class);
		when(context.getExtensionManager()).thenReturn(extensionManager);
		final AgentContextHolder holder = mock(AgentContextHolder.class);
		when(holder.getAgentContext()).thenReturn(context);
		return holder;
	}

	@Test
	void testCronFiringReevaluatesAndReloadsOnlyWhenChanged(@TempDir final Path tempDir) throws Exception {
		// A CSV-backed template scheduled as a whole, loaded through a real provider.
		final Path csv = tempDir.resolve("resources.csv");
		Files.writeString(csv, "host-a,linux,ssh,userA,passA\n");
		final String csvPath = csv.toString().replace('\\', '/');
		final String tpl = String.join(
			"\n",
			"$schedule.cron('0 0/15 * * * ?')",
			"#set($lines = $file.readAllLines(\"__CSV__\"))",
			"resources:",
			"#foreach($line in $lines)",
			"#set($fields = $collection.split($line))",
			"  $fields.get(0): {}",
			"#end"
		).replace("__CSV__", csvPath);
		Files.writeString(tempDir.resolve("hosts.vm"), tpl);

		final var provider = new ProgrammableConfigurationProvider();
		provider.load(tempDir);

		// Capture the scheduled task rather than running a real cron.
		final TaskScheduler taskScheduler = mock(TaskScheduler.class);
		final ArgumentCaptor<Runnable> taskCaptor = ArgumentCaptor.forClass(Runnable.class);
		when(taskScheduler.schedule(taskCaptor.capture(), any(Trigger.class))).thenReturn(mock(ScheduledFuture.class));

		final AtomicInteger reloadCount = new AtomicInteger();
		final var scheduler = new ProgrammableReEvaluationScheduler(
			holderFor(provider),
			taskScheduler,
			countingReload(reloadCount)
		);

		scheduler.start();
		final Runnable cronTask = taskCaptor.getValue();

		// Firing with unchanged data must not reload.
		cronTask.run();
		assertEquals(0, reloadCount.get(), "Unchanged data must not trigger a reload");

		// The CSV changes: firing now must reload exactly once.
		Files.writeString(csv, "host-a,linux,ssh,userA,passA\nhost-c,linux,ssh,userC,passC\n");
		cronTask.run();
		assertEquals(1, reloadCount.get(), "Changed data must trigger a reload");

		// Firing again with no further change must not reload again.
		cronTask.run();
		assertEquals(1, reloadCount.get(), "A subsequent unchanged re-evaluation must not reload again");

		scheduler.stop();
	}

	@Test
	void testTwoProvidersDeclaringTheSameIdWithTheSameCronAreBothScheduled() {
		// Same id, same cron: the second provider must not be mistaken for the first one, already handled.
		final IConfigurationProvider first = providerDeclaring("hosts.vm", "0 0/15 * * * ?");
		final IConfigurationProvider second = providerDeclaring("hosts.vm", "0 0/15 * * * ?");

		final TaskScheduler taskScheduler = mock(TaskScheduler.class);
		when(taskScheduler.schedule(any(Runnable.class), any(Trigger.class))).thenReturn(mock(ScheduledFuture.class));

		final var scheduler = new ProgrammableReEvaluationScheduler(
			holderFor(first, second),
			taskScheduler,
			() -> ReloadResult.LOCAL_ONLY
		);
		scheduler.start();

		verify(taskScheduler, times(2)).schedule(any(Runnable.class), any(Trigger.class));
		scheduler.stop();
	}

	@Test
	void testAProviderDoesNotCancelAnotherProvidersTaskWithTheSameId() {
		// Same id, different crons: registering the second must not cancel the first one's task.
		final IConfigurationProvider first = providerDeclaring("hosts.vm", "0 0/15 * * * ?");
		final IConfigurationProvider second = providerDeclaring("hosts.vm", "0 0/5 * * * ?");

		final ScheduledFuture<?> firstTask = mock(ScheduledFuture.class);
		final ScheduledFuture<?> secondTask = mock(ScheduledFuture.class);
		final TaskScheduler taskScheduler = mock(TaskScheduler.class);
		doReturn(firstTask, secondTask).when(taskScheduler).schedule(any(Runnable.class), any(Trigger.class));

		final var scheduler = new ProgrammableReEvaluationScheduler(
			holderFor(first, second),
			taskScheduler,
			() -> ReloadResult.LOCAL_ONLY
		);
		scheduler.start();

		verify(firstTask, never()).cancel(anyBoolean());
		scheduler.stop();
	}

	/** A provider declaring a single re-evaluation with the given id and cron. */
	private static IConfigurationProvider providerDeclaring(final String id, final String cron) {
		return new IConfigurationProvider() {
			@Override
			public Collection<JsonNode> load(final Path path) {
				return Collections.emptyList();
			}

			@Override
			public Set<String> getFileExtensions() {
				return Collections.emptySet();
			}

			@Override
			public Collection<ScheduledReEvaluation> getScheduledReEvaluations() {
				return List.of(new ScheduledReEvaluation(id, cron));
			}

			@Override
			public Optional<JsonNode> reevaluate(final String reEvaluationId) {
				return Optional.of(TextNode.valueOf(reEvaluationId));
			}
		};
	}

	@Test
	void testSlowReEvaluationDoesNotBlockAnother() throws Exception {
		// "slow" blocks on a latch released by the test; "fast" must complete without waiting for it.
		final CountDownLatch slowStarted = new CountDownLatch(1);
		final CountDownLatch releaseSlow = new CountDownLatch(1);
		final IConfigurationProvider provider = new IConfigurationProvider() {
			@Override
			public Collection<JsonNode> load(final Path path) {
				return Collections.emptyList();
			}

			@Override
			public Set<String> getFileExtensions() {
				return Collections.emptySet();
			}

			@Override
			public Optional<JsonNode> reevaluate(final String reEvaluationId) {
				if ("slow".equals(reEvaluationId)) {
					slowStarted.countDown();
					try {
						// Only the slow id blocks; the test releases it after checking the fast id ran.
						if (!releaseSlow.await(5, TimeUnit.SECONDS)) {
							throw new IllegalStateException("Test did not release the slow re-evaluation in time");
						}
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
					}
				}
				return Optional.of(TextNode.valueOf(reEvaluationId));
			}
		};

		final var scheduler = new ProgrammableReEvaluationScheduler(
			holderFor(provider),
			mock(TaskScheduler.class),
			() -> ReloadResult.LOCAL_ONLY
		);

		// Fire "slow" on its own thread; it parks inside reevaluate() until the test releases it.
		final Thread slowFiring = new Thread(() -> scheduler.onReEvaluation(provider, "slow"));
		slowFiring.start();
		assertTrue(slowStarted.await(5, TimeUnit.SECONDS), "The slow re-evaluation must have started");

		// While "slow" is still rendering, another template's firing must not queue behind its I/O.
		// Only the compare-and-merge step is serialized, so this must complete promptly.
		assertTimeoutPreemptively(Duration.ofSeconds(2), () -> scheduler.onReEvaluation(provider, "fast"));

		releaseSlow.countDown();
		slowFiring.join(5000);
		assertFalse(slowFiring.isAlive(), "The slow re-evaluation must have completed");
	}

	@Test
	void testConcurrentFiringsAreMergedOneAtATime() throws Exception {
		// Records whether a reload ever runs while another one is in flight.
		final AtomicInteger inFlight = new AtomicInteger();
		final AtomicInteger overlaps = new AtomicInteger();
		final AtomicInteger reloads = new AtomicInteger();

		final IConfigurationProvider provider = new IConfigurationProvider() {
			@Override
			public Collection<JsonNode> load(final Path path) {
				return Collections.emptyList();
			}

			@Override
			public Set<String> getFileExtensions() {
				return Collections.emptySet();
			}

			@Override
			public Optional<JsonNode> reevaluate(final String reEvaluationId) {
				// A distinct value per call, so every firing is seen as a change and reloads.
				return Optional.of(TextNode.valueOf(reEvaluationId + "-" + System.nanoTime()));
			}
		};

		final var scheduler = new ProgrammableReEvaluationScheduler(holderFor(provider), mock(TaskScheduler.class), () -> {
			if (inFlight.incrementAndGet() > 1) {
				overlaps.incrementAndGet();
			}
			try {
				Thread.sleep(20);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			reloads.incrementAndGet();
			inFlight.decrementAndGet();
			return ReloadResult.LOCAL_ONLY;
		});

		// Several templates fire at the same instant.
		final int templates = 6;
		final CountDownLatch startLine = new CountDownLatch(1);
		final List<Thread> threads = new ArrayList<>();
		for (int i = 0; i < templates; i++) {
			final String id = "template-" + i + ".vm";
			final Thread thread = new Thread(() -> {
				try {
					startLine.await();
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					return;
				}
				scheduler.onReEvaluation(provider, id);
			});
			threads.add(thread);
			thread.start();
		}
		startLine.countDown();
		for (final Thread thread : threads) {
			thread.join(10_000);
		}

		assertEquals(templates, reloads.get(), "Every firing must have been applied");
		assertEquals(0, overlaps.get(), "Merges must be serialized, never interleaved");
	}

	@Test
	void testRediscoverNewRegistrationsSchedulesOnlyNewOnes() {
		// A provider whose declared re-evaluations grow over time, simulating a new .vm file picked up
		// by a LOCAL_ONLY reload.
		final List<ScheduledReEvaluation> registrations = new ArrayList<>(
			List.of(new ScheduledReEvaluation("script.vm", "0 0/15 * * * ?"))
		);
		final IConfigurationProvider provider = new IConfigurationProvider() {
			@Override
			public Collection<JsonNode> load(final Path path) {
				return Collections.emptyList();
			}

			@Override
			public Set<String> getFileExtensions() {
				return Collections.emptySet();
			}

			@Override
			public Collection<ScheduledReEvaluation> getScheduledReEvaluations() {
				return List.copyOf(registrations);
			}
		};

		final TaskScheduler taskScheduler = mock(TaskScheduler.class);
		when(taskScheduler.schedule(any(Runnable.class), any(Trigger.class))).thenReturn(mock(ScheduledFuture.class));

		final var scheduler = new ProgrammableReEvaluationScheduler(
			holderFor(provider),
			taskScheduler,
			() -> ReloadResult.LOCAL_ONLY
		);

		// Initial discovery schedules the one known template.
		scheduler.start();
		verify(taskScheduler, times(1)).schedule(any(Runnable.class), any(Trigger.class));

		// Re-discovering with nothing new must not schedule anything again.
		scheduler.rediscoverNewRegistrations();
		verify(taskScheduler, times(1)).schedule(any(Runnable.class), any(Trigger.class));

		// A second template appears; rediscovering must schedule only that new one.
		registrations.add(new ScheduledReEvaluation("new-config.vm", "0/15 * * * * ?"));
		scheduler.rediscoverNewRegistrations();
		verify(taskScheduler, times(2)).schedule(any(Runnable.class), any(Trigger.class));

		scheduler.stop();
	}

	@Test
	void testDiscoverySweepPicksUpATemplateAddedLater() {
		// The reload path that notices a new .vm file is not always this scheduler's own, so discovery
		// must also run on its periodic sweep.
		final List<ScheduledReEvaluation> registrations = new ArrayList<>(
			List.of(new ScheduledReEvaluation("script.vm", "0/20 * * * * ?"))
		);
		final IConfigurationProvider provider = new IConfigurationProvider() {
			@Override
			public Collection<JsonNode> load(final Path path) {
				return Collections.emptyList();
			}

			@Override
			public Set<String> getFileExtensions() {
				return Collections.emptySet();
			}

			@Override
			public Collection<ScheduledReEvaluation> getScheduledReEvaluations() {
				return List.copyOf(registrations);
			}
		};

		final TaskScheduler taskScheduler = mock(TaskScheduler.class);
		when(taskScheduler.schedule(any(Runnable.class), any(Trigger.class))).thenReturn(mock(ScheduledFuture.class));
		final ArgumentCaptor<Runnable> sweepCaptor = ArgumentCaptor.forClass(Runnable.class);
		when(taskScheduler.scheduleAtFixedRate(sweepCaptor.capture(), any(Duration.class))).thenReturn(
			mock(ScheduledFuture.class)
		);

		final var scheduler = new ProgrammableReEvaluationScheduler(
			holderFor(provider),
			taskScheduler,
			() -> ReloadResult.LOCAL_ONLY
		);

		scheduler.start();
		verify(taskScheduler, times(1)).schedule(any(Runnable.class), any(Trigger.class));

		// start() must have registered a recurring sweep.
		final Runnable sweep = sweepCaptor.getValue();
		assertNotNull(sweep, "start() must register a periodic discovery sweep");

		// A template appears through a reload path this scheduler never sees; the sweep must catch it.
		registrations.add(new ScheduledReEvaluation("new-config-2.vm", "0/15 * * * * ?"));
		sweep.run();

		verify(taskScheduler, times(2)).schedule(any(Runnable.class), any(Trigger.class));

		// A further sweep with nothing new must stay quiet.
		sweep.run();
		verify(taskScheduler, times(2)).schedule(any(Runnable.class), any(Trigger.class));

		scheduler.stop();
	}

	@Test
	void testDeletedTemplateHasItsScheduleCancelled() {
		// A deleted template stops being declared by its provider; its cron must not keep firing.
		final List<ScheduledReEvaluation> registrations = new ArrayList<>(
			List.of(
				new ScheduledReEvaluation("script.vm", "0/20 * * * * ?"),
				new ScheduledReEvaluation("new-config2.vm", "0/15 * * * * ?")
			)
		);
		final IConfigurationProvider provider = new IConfigurationProvider() {
			@Override
			public Collection<JsonNode> load(final Path path) {
				return Collections.emptyList();
			}

			@Override
			public Set<String> getFileExtensions() {
				return Collections.emptySet();
			}

			@Override
			public Collection<ScheduledReEvaluation> getScheduledReEvaluations() {
				return List.copyOf(registrations);
			}
		};

		final TaskScheduler taskScheduler = mock(TaskScheduler.class);
		final ScheduledFuture<?> scriptTask = mock(ScheduledFuture.class);
		final ScheduledFuture<?> deletedTask = mock(ScheduledFuture.class);
		// doReturn avoids the wildcard-capture mismatch of when(...).thenReturn(...) here.
		doReturn(scriptTask, deletedTask).when(taskScheduler).schedule(any(Runnable.class), any(Trigger.class));

		final var scheduler = new ProgrammableReEvaluationScheduler(
			holderFor(provider),
			taskScheduler,
			() -> ReloadResult.LOCAL_ONLY
		);

		scheduler.start();
		verify(taskScheduler, times(2)).schedule(any(Runnable.class), any(Trigger.class));

		// The template file is deleted, so the provider stops declaring it.
		registrations.removeIf(reEvaluation -> "new-config2.vm".equals(reEvaluation.id()));
		scheduler.rediscoverNewRegistrations();

		// Its task must be cancelled, and the surviving template's must be left alone.
		verify(deletedTask, times(1)).cancel(false);
		verify(scriptTask, never()).cancel(anyBoolean());

		// It must not be re-scheduled by a later sweep either.
		scheduler.rediscoverNewRegistrations();
		verify(taskScheduler, times(2)).schedule(any(Runnable.class), any(Trigger.class));

		scheduler.stop();
	}

	@Test
	void testChangedCronIsRescheduled() {
		// The template edits its $schedule.cron(...); the id is unchanged, but the old trigger must go.
		final List<ScheduledReEvaluation> registrations = new ArrayList<>(
			List.of(new ScheduledReEvaluation("hosts.vm", "0/15 * * * * ?"))
		);
		final IConfigurationProvider provider = new IConfigurationProvider() {
			@Override
			public Collection<JsonNode> load(final Path path) {
				return Collections.emptyList();
			}

			@Override
			public Set<String> getFileExtensions() {
				return Collections.emptySet();
			}

			@Override
			public Collection<ScheduledReEvaluation> getScheduledReEvaluations() {
				return List.copyOf(registrations);
			}
		};

		final TaskScheduler taskScheduler = mock(TaskScheduler.class);
		final ScheduledFuture<?> firstTask = mock(ScheduledFuture.class);
		final ScheduledFuture<?> secondTask = mock(ScheduledFuture.class);
		doReturn(firstTask, secondTask).when(taskScheduler).schedule(any(Runnable.class), any(Trigger.class));
		final ArgumentCaptor<Trigger> triggerCaptor = ArgumentCaptor.forClass(Trigger.class);

		final var scheduler = new ProgrammableReEvaluationScheduler(
			holderFor(provider),
			taskScheduler,
			() -> ReloadResult.LOCAL_ONLY
		);

		scheduler.start();
		verify(taskScheduler, times(1)).schedule(any(Runnable.class), any(Trigger.class));

		// Rediscovering with the very same cron must change nothing.
		scheduler.rediscoverNewRegistrations();
		verify(taskScheduler, times(1)).schedule(any(Runnable.class), any(Trigger.class));
		verify(firstTask, never()).cancel(anyBoolean());

		// The cron is edited: the task firing on the old expression must be cancelled and replaced.
		registrations.set(0, new ScheduledReEvaluation("hosts.vm", "0 0/30 * * * ?"));
		scheduler.rediscoverNewRegistrations();

		verify(firstTask, times(1)).cancel(false);
		verify(taskScheduler, times(2)).schedule(any(Runnable.class), triggerCaptor.capture());
		assertEquals(
			new CronTrigger("0 0/30 * * * ?").getExpression(),
			((CronTrigger) triggerCaptor.getValue()).getExpression(),
			"The new task must fire on the new expression"
		);

		// A further sweep with the cron now stable must not reschedule again.
		scheduler.rediscoverNewRegistrations();
		verify(taskScheduler, times(2)).schedule(any(Runnable.class), any(Trigger.class));

		scheduler.stop();
	}

	@Test
	void testFailedReloadIsRetriedOnTheNextFiring() {
		// The reload fails on the first attempt: the baseline must not advance, so the same change is
		// retried instead of being silently swallowed.
		final AtomicInteger reloadAttempts = new AtomicInteger();
		final IConfigurationProvider provider = new IConfigurationProvider() {
			@Override
			public Collection<JsonNode> load(final Path path) {
				return Collections.emptyList();
			}

			@Override
			public Set<String> getFileExtensions() {
				return Collections.emptySet();
			}

			@Override
			public Optional<JsonNode> reevaluate(final String reEvaluationId) {
				// Stable value: only the failed reload can make the next firing act again.
				return Optional.of(TextNode.valueOf("changed"));
			}
		};

		final var scheduler = new ProgrammableReEvaluationScheduler(holderFor(provider), mock(TaskScheduler.class), () -> {
			if (reloadAttempts.incrementAndGet() == 1) {
				throw new IllegalStateException("reload failed");
			}
			return ReloadResult.LOCAL_ONLY;
		});

		// First firing: a change is detected, the reload throws and must not be fatal.
		assertDoesNotThrow(() -> scheduler.onReEvaluation(provider, "hosts.vm"));
		assertEquals(1, reloadAttempts.get(), "The first firing must have attempted a reload");

		// Second firing with the very same fragment must retry, since the change was never applied.
		scheduler.onReEvaluation(provider, "hosts.vm");
		assertEquals(2, reloadAttempts.get(), "A failed reload must be retried on the next firing");

		// Now that it succeeded, the baseline has moved and a third firing must stay quiet.
		scheduler.onReEvaluation(provider, "hosts.vm");
		assertEquals(2, reloadAttempts.get(), "Once applied, an unchanged fragment must not reload again");
	}

	@Test
	void testInvalidCronDoesNotPreventOtherSchedules() {
		final IConfigurationProvider provider = new IConfigurationProvider() {
			@Override
			public Collection<JsonNode> load(final Path path) {
				return Collections.emptyList();
			}

			@Override
			public Set<String> getFileExtensions() {
				return Collections.emptySet();
			}

			@Override
			public Collection<ScheduledReEvaluation> getScheduledReEvaluations() {
				// '* * * * *' has 5 fields; a Spring cron needs 6.
				return List.of(
					new ScheduledReEvaluation("bad.vm", "* * * * *"),
					new ScheduledReEvaluation("good.vm", "0/15 * * * * ?")
				);
			}
		};

		final TaskScheduler taskScheduler = mock(TaskScheduler.class);
		when(taskScheduler.schedule(any(Runnable.class), any(Trigger.class))).thenReturn(mock(ScheduledFuture.class));

		final var scheduler = new ProgrammableReEvaluationScheduler(
			holderFor(provider),
			taskScheduler,
			() -> ReloadResult.LOCAL_ONLY
		);

		scheduler.start();

		// The bad cron is logged and skipped; the valid one is still scheduled.
		verify(taskScheduler, times(1)).schedule(any(Runnable.class), any(Trigger.class));

		scheduler.stop();
	}

	/**
	 * A cron firing and an on-demand request can target the same template at the same moment. They
	 * must be processed one after the other: two renders of the same template running side by side
	 * would each publish their result to the provider's cache, and the baseline could end up recording
	 * a fragment that was never the one applied.
	 */
	@Test
	void testTheSameTemplateIsNeverReEvaluatedTwiceAtOnce() throws Exception {
		final AtomicInteger inFlight = new AtomicInteger();
		final AtomicInteger overlaps = new AtomicInteger();

		final IConfigurationProvider provider = new IConfigurationProvider() {
			@Override
			public Collection<JsonNode> load(final Path path) {
				return Collections.emptyList();
			}

			@Override
			public Set<String> getFileExtensions() {
				return Collections.emptySet();
			}

			@Override
			public Optional<JsonNode> reevaluate(final String reEvaluationId) {
				if (inFlight.incrementAndGet() > 1) {
					overlaps.incrementAndGet();
				}
				try {
					// Long enough for another thread to walk in, if nothing keeps it out.
					Thread.sleep(50);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				inFlight.decrementAndGet();
				// A distinct value per call, so every call is seen as a change and goes all the way.
				return Optional.of(TextNode.valueOf(reEvaluationId + "-" + System.nanoTime()));
			}
		};

		final var scheduler = new ProgrammableReEvaluationScheduler(
			holderFor(provider),
			mock(TaskScheduler.class),
			() -> ReloadResult.LOCAL_ONLY
		);

		final List<Thread> firings = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			firings.add(new Thread(() -> scheduler.onReEvaluation(provider, "same.vm")));
		}
		firings.forEach(Thread::start);
		for (final Thread firing : firings) {
			firing.join(10_000);
			assertFalse(firing.isAlive(), "Every re-evaluation must have completed");
		}

		assertEquals(0, overlaps.get(), "Two re-evaluations of the same template must never run at once");

		scheduler.stop();
	}

	/**
	 * A template that declares no {@code $schedule.cron(...)} is never seen by discovery, so nothing
	 * seeds its baseline &mdash; yet it can still be re-evaluated on demand. Its first request must
	 * compare against what the running configuration already holds, and report that nothing changed
	 * when the template produced the same thing, instead of rebuilding the configuration for nothing.
	 */
	@Test
	void testAnUnscheduledTemplateComparesAgainstTheLoadedFragment(@TempDir final Path tempDir) throws Exception {
		final Path csv = tempDir.resolve("hosts.csv");
		Files.writeString(csv, "host-a,linux,ssh,userA,passA\n");
		final String csvPath = csv.toString().replace('\\', '/');
		// No $schedule.cron(...): this template is loaded, but never scheduled.
		final String tpl = String.join(
			"\n",
			"#set($lines = $file.readAllLines(\"__CSV__\"))",
			"resources:",
			"#foreach($line in $lines)",
			"#set($fields = $collection.split($line))",
			"  $fields.get(0): {}",
			"#end"
		).replace("__CSV__", csvPath);
		Files.writeString(tempDir.resolve("hosts.vm"), tpl);

		final var provider = new ProgrammableConfigurationProvider();
		provider.load(tempDir);
		assertTrue(provider.getScheduledReEvaluations().isEmpty(), "The template declares no schedule");

		final AtomicInteger reloadCount = new AtomicInteger();
		final var scheduler = new ProgrammableReEvaluationScheduler(
			holderFor(provider),
			mock(TaskScheduler.class),
			countingReload(reloadCount)
		);
		scheduler.start();

		final String id = tempDir.resolve("hosts.vm").toAbsolutePath().toString();

		// The data did not move, so the first on-demand re-evaluation has nothing to apply.
		assertEquals(
			ProgrammableReEvaluationScheduler.ReEvaluationOutcome.UNCHANGED,
			scheduler.reevaluateNow(provider, id)
		);
		assertEquals(0, reloadCount.get(), "Unchanged data must not rebuild the configuration");

		// The data changes: the very next request must reload.
		Files.writeString(csv, "host-a,linux,ssh,userA,passA\nhost-c,linux,ssh,userC,passC\n");
		assertEquals(ProgrammableReEvaluationScheduler.ReEvaluationOutcome.RELOADED, scheduler.reevaluateNow(provider, id));
		assertEquals(1, reloadCount.get(), "Changed data must rebuild the configuration");

		scheduler.stop();
	}

	/**
	 * A reload started outside the scheduler (the reload endpoint, the configuration file watcher)
	 * must wait for a re-evaluation's reload that is already running, since both edit the same
	 * running context.
	 */
	@Test
	void testAnotherReloadWaitsForAReEvaluationReload() throws Exception {
		final CountDownLatch reEvaluationReloading = new CountDownLatch(1);
		final CountDownLatch releaseReEvaluation = new CountDownLatch(1);

		final IConfigurationProvider provider = new IConfigurationProvider() {
			@Override
			public Collection<JsonNode> load(final Path path) {
				return Collections.emptyList();
			}

			@Override
			public Set<String> getFileExtensions() {
				return Collections.emptySet();
			}

			@Override
			public Optional<JsonNode> reevaluate(final String reEvaluationId) {
				return Optional.of(TextNode.valueOf(reEvaluationId + "-" + System.nanoTime()));
			}
		};

		// The re-evaluation's reload parks until the test releases it.
		final var scheduler = new ProgrammableReEvaluationScheduler(holderFor(provider), mock(TaskScheduler.class), () -> {
			reEvaluationReloading.countDown();
			try {
				releaseReEvaluation.await(10, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			return ReloadResult.LOCAL_ONLY;
		});
		final Thread reEvaluation = new Thread(() -> scheduler.reevaluateNow(provider, "hosts.vm"));
		reEvaluation.start();
		assertTrue(reEvaluationReloading.await(5, TimeUnit.SECONDS), "The re-evaluation must be reloading");

		// A reload from another path starts meanwhile.
		final CountDownLatch otherReloadStarted = new CountDownLatch(1);
		final AgentContext running = mock(AgentContext.class);
		// Compared with itself, the configuration has not changed: the reload ends without touching anything.
		when(running.getAgentConfig()).thenReturn(new AgentConfig());
		final AtomicReference<ReloadResult> otherReloadResult = new AtomicReference<>();
		final Thread otherReload = new Thread(
			() -> otherReloadResult.set(
				ConfigurationReloadService.builder().withRunningAgentContext(running).withComparisonContextSupplier(() -> {
					otherReloadStarted.countDown();
					return running;
				}).withRestartContextSupplier(() -> running).withRestartRequester(supplier -> true).build().reload()
			)
		);
		otherReload.start();

		assertFalse(
			otherReloadStarted.await(300, TimeUnit.MILLISECONDS),
			"The other reload must not start while the re-evaluation's reload is running"
		);

		releaseReEvaluation.countDown();
		assertTrue(otherReloadStarted.await(5, TimeUnit.SECONDS), "The other reload must run once the first one ends");

		reEvaluation.join(5000);
		otherReload.join(5000);
		assertFalse(reEvaluation.isAlive(), "The re-evaluation must have completed");
		assertFalse(otherReload.isAlive(), "The other reload must have completed");
		assertEquals(ReloadResult.NO_CHANGE, otherReloadResult.get(), "The other reload must have ended normally");
	}

	/**
	 * Builds a provider declaring one scheduled template, whose re-evaluation always produces a new
	 * fragment.
	 */
	private static IConfigurationProvider scheduledProvider() {
		return new IConfigurationProvider() {
			@Override
			public Collection<JsonNode> load(final Path path) {
				return Collections.emptyList();
			}

			@Override
			public Set<String> getFileExtensions() {
				return Collections.emptySet();
			}

			@Override
			public Collection<ScheduledReEvaluation> getScheduledReEvaluations() {
				return List.of(new ScheduledReEvaluation("hosts.vm", "0/15 * * * * ?"));
			}

			@Override
			public Optional<JsonNode> reevaluate(final String reEvaluationId) {
				return Optional.of(TextNode.valueOf(reEvaluationId + "-" + System.nanoTime()));
			}
		};
	}

	/**
	 * A discovery pass can read the providers just before a restart stops the scheduler, and only
	 * get the lock afterwards. It must then schedule nothing: this instance is discarded after the
	 * restart, so nothing would ever cancel those tasks.
	 */
	@Test
	void testDiscoveryAfterStopSchedulesNothing() {
		final TaskScheduler taskScheduler = mock(TaskScheduler.class);
		when(taskScheduler.schedule(any(Runnable.class), any(Trigger.class))).thenReturn(mock(ScheduledFuture.class));

		final var scheduler = new ProgrammableReEvaluationScheduler(
			holderFor(scheduledProvider()),
			taskScheduler,
			() -> ReloadResult.LOCAL_ONLY
		);
		scheduler.stop();

		scheduler.rediscoverNewRegistrations();

		verify(taskScheduler, never()).schedule(any(Runnable.class), any(Trigger.class));
	}

	/**
	 * A re-evaluation that reaches a stopped scheduler must not reload, and must say why to an
	 * on-demand caller.
	 */
	@Test
	void testReEvaluationAfterStopDoesNotReload() {
		final IConfigurationProvider provider = scheduledProvider();
		final AtomicInteger reloadCount = new AtomicInteger();
		final var scheduler = new ProgrammableReEvaluationScheduler(
			holderFor(provider),
			mock(TaskScheduler.class),
			countingReload(reloadCount)
		);
		scheduler.stop();

		assertThrows(
			ProgrammableReEvaluationScheduler.SchedulerStoppedException.class,
			() -> scheduler.reevaluateNow(provider, "hosts.vm")
		);
		// A cron firing that was already running is dropped quietly.
		assertDoesNotThrow(() -> scheduler.onReEvaluation(provider, "hosts.vm"));

		assertEquals(0, reloadCount.get(), "A stopped scheduler must never reload");
	}

	/** Builds a provider whose re-evaluation always produces the same, changed fragment. */
	private static IConfigurationProvider fixedFragmentProvider() {
		return new IConfigurationProvider() {
			@Override
			public Collection<JsonNode> load(final Path path) {
				return Collections.emptyList();
			}

			@Override
			public Set<String> getFileExtensions() {
				return Collections.emptySet();
			}

			@Override
			public Optional<JsonNode> reevaluate(final String reEvaluationId) {
				return Optional.of(TextNode.valueOf("changed"));
			}
		};
	}

	/**
	 * A restart only runs later and can fail. The baseline must not move when one is requested, so a
	 * failed restart is retried by the next firing.
	 */
	@Test
	void testARequestedRestartIsRetriedWhenItIsNoLongerRunning() {
		final IConfigurationProvider fixedProvider = fixedFragmentProvider();
		final AtomicInteger restartRequests = new AtomicInteger();
		final var scheduler = new ProgrammableReEvaluationScheduler(
			holderFor(fixedProvider),
			mock(TaskScheduler.class),
			() -> {
				restartRequests.incrementAndGet();
				return ReloadResult.GLOBAL_RESTART_REQUIRED;
			},
			() -> false
		);

		assertEquals(ReEvaluationOutcome.RESTART_REQUESTED, scheduler.reevaluateNow(fixedProvider, "hosts.vm"));

		// The restart is over but this scheduler is still here, so it failed: the same result must retry.
		assertEquals(ReEvaluationOutcome.RESTART_REQUESTED, scheduler.reevaluateNow(fixedProvider, "hosts.vm"));
		assertEquals(2, restartRequests.get(), "A restart that did not happen must be requested again");
	}

	/**
	 * While the requested restart is still running, the next firings must not request it again: that
	 * would restart the agent a second time for the same change.
	 */
	@Test
	void testARunningRestartIsNotRequestedAgain() {
		final IConfigurationProvider provider = fixedFragmentProvider();
		final AtomicInteger restartRequests = new AtomicInteger();
		final AtomicBoolean restartRunning = new AtomicBoolean();
		final var scheduler = new ProgrammableReEvaluationScheduler(holderFor(provider), mock(TaskScheduler.class), () -> {
			restartRequests.incrementAndGet();
			restartRunning.set(true);
			return ReloadResult.GLOBAL_RESTART_REQUIRED;
		}, restartRunning::get);

		assertEquals(ReEvaluationOutcome.RESTART_REQUESTED, scheduler.reevaluateNow(provider, "hosts.vm"));
		assertEquals(ReEvaluationOutcome.RESTART_REQUESTED, scheduler.reevaluateNow(provider, "hosts.vm"));
		assertEquals(ReEvaluationOutcome.RESTART_REQUESTED, scheduler.reevaluateNow(provider, "hosts.vm"));

		assertEquals(1, restartRequests.get(), "The running restart must not be requested again");
	}

	/**
	 * Pausing (while a restart builds the new context) cancels the cron tasks and the discovery sweep;
	 * resuming (after the restart failed) schedules them again.
	 */
	@Test
	void testPauseCancelsTheTasksAndResumeSchedulesThemAgain() {
		final TaskScheduler taskScheduler = mock(TaskScheduler.class);
		final ScheduledFuture<?> cronFuture = mock(ScheduledFuture.class);
		doReturn(cronFuture).when(taskScheduler).schedule(any(Runnable.class), any(Trigger.class));
		final IConfigurationProvider provider = scheduledProvider();
		final var scheduler = new ProgrammableReEvaluationScheduler(
			holderFor(provider),
			taskScheduler,
			() -> ReloadResult.LOCAL_ONLY
		);

		scheduler.start();
		verify(taskScheduler, times(1)).schedule(any(Runnable.class), any(Trigger.class));

		scheduler.pause();
		verify(cronFuture).cancel(false);
		assertThrows(
			ProgrammableReEvaluationScheduler.SchedulerStoppedException.class,
			() -> scheduler.reevaluateNow(provider, "hosts.vm"),
			"A paused scheduler must not reload"
		);

		scheduler.resume();
		verify(taskScheduler, times(2)).schedule(any(Runnable.class), any(Trigger.class));
		assertDoesNotThrow(() -> scheduler.reevaluateNow(provider, "hosts.vm"));

		scheduler.stop();
	}

	/**
	 * The change that requested a failed restart is already in the provider's cache. Resuming must
	 * keep the baseline from before the pause, not take it from that cache: otherwise the change would
	 * look applied and never be retried.
	 */
	@Test
	void testAChangeWhoseRestartFailedIsRetriedAfterResume() {
		final java.util.concurrent.atomic.AtomicReference<JsonNode> cache = new java.util.concurrent.atomic.AtomicReference<>(
			TextNode.valueOf("original")
		);
		final IConfigurationProvider provider = new IConfigurationProvider() {
			@Override
			public Collection<JsonNode> load(final Path path) {
				return Collections.emptyList();
			}

			@Override
			public Set<String> getFileExtensions() {
				return Collections.emptySet();
			}

			@Override
			public Collection<ScheduledReEvaluation> getScheduledReEvaluations() {
				return List.of(new ScheduledReEvaluation("hosts.vm", "0/15 * * * * ?"));
			}

			@Override
			public Optional<JsonNode> reevaluate(final String reEvaluationId) {
				// Like the real provider, a re-evaluation publishes its result to the cache.
				cache.set(TextNode.valueOf("changed"));
				return Optional.of(cache.get());
			}

			@Override
			public Optional<JsonNode> currentFragment(final String reEvaluationId) {
				return Optional.of(cache.get());
			}
		};
		final TaskScheduler taskScheduler = mock(TaskScheduler.class);
		doReturn(mock(ScheduledFuture.class)).when(taskScheduler).schedule(any(Runnable.class), any(Trigger.class));
		final AtomicInteger restartRequests = new AtomicInteger();
		final var scheduler = new ProgrammableReEvaluationScheduler(holderFor(provider), taskScheduler, () -> {
			restartRequests.incrementAndGet();
			return ReloadResult.GLOBAL_RESTART_REQUIRED;
		}, () -> false);
		scheduler.start();

		assertEquals(ReEvaluationOutcome.RESTART_REQUESTED, scheduler.reevaluateNow(provider, "hosts.vm"));

		// The restart pauses the scheduler, fails, and the scheduler is resumed.
		scheduler.pause();
		scheduler.resume();

		assertEquals(ReEvaluationOutcome.RESTART_REQUESTED, scheduler.reevaluateNow(provider, "hosts.vm"));
		assertEquals(2, restartRequests.get(), "The change whose restart failed must be retried after resume");

		scheduler.stop();
	}

	/**
	 * A re-evaluation can produce a usable fragment that the full reload then rejects. If that render
	 * also dropped the template's schedule, the discovery sweep would cancel its cron task and the
	 * retry promised by RELOAD_FAILED could never happen. The schedule it was running on is therefore
	 * put back.
	 */
	@Test
	void testAFailedReloadPutsTheScheduleBack() {
		final List<String> restored = new ArrayList<>();
		final IConfigurationProvider provider = new IConfigurationProvider() {
			@Override
			public Collection<JsonNode> load(final Path path) {
				return Collections.emptyList();
			}

			@Override
			public Set<String> getFileExtensions() {
				return Collections.emptySet();
			}

			@Override
			public Collection<ScheduledReEvaluation> getScheduledReEvaluations() {
				return List.of(new ScheduledReEvaluation("hosts.vm", "0/15 * * * * ?"));
			}

			@Override
			public Optional<JsonNode> reevaluate(final String reEvaluationId) {
				return Optional.of(TextNode.valueOf("changed"));
			}

			@Override
			public void restoreDeclaredSchedule(final String reEvaluationId, final String cron) {
				restored.add(reEvaluationId + "=" + cron);
			}
		};
		final TaskScheduler taskScheduler = mock(TaskScheduler.class);
		doReturn(mock(ScheduledFuture.class)).when(taskScheduler).schedule(any(Runnable.class), any(Trigger.class));
		final var scheduler = new ProgrammableReEvaluationScheduler(holderFor(provider), taskScheduler, () -> {
			throw new IllegalStateException("the reloaded configuration is invalid");
		});
		scheduler.start();

		assertEquals(ReEvaluationOutcome.RELOAD_FAILED, scheduler.reevaluateNow(provider, "hosts.vm"));

		assertEquals(
			List.of("hosts.vm=0/15 * * * * ?"),
			restored,
			"The schedule the template was running on must be put back"
		);

		scheduler.stop();
	}

	/**
	 * A template can produce something new while the configuration it takes part in stays the same,
	 * because another source overrides what changed. Nothing is applied then, so the caller must not be
	 * told the configuration was reloaded.
	 */
	@Test
	void testAReloadThatChangedNothingIsNotReportedAsReloaded() {
		final IConfigurationProvider provider = fixedFragmentProvider();
		final AtomicInteger reloads = new AtomicInteger();
		final var scheduler = new ProgrammableReEvaluationScheduler(holderFor(provider), mock(TaskScheduler.class), () -> {
			reloads.incrementAndGet();
			return ReloadResult.NO_CHANGE;
		});

		assertEquals(ReEvaluationOutcome.UNCHANGED, scheduler.reevaluateNow(provider, "hosts.vm"));
		assertEquals(1, reloads.get(), "The reload still ran: only its outcome differs");

		// The baseline moved all the same: the template did produce that fragment.
		assertEquals(ReEvaluationOutcome.UNCHANGED, scheduler.reevaluateNow(provider, "hosts.vm"));
		assertEquals(1, reloads.get(), "An unchanged fragment must not reload again");
	}
}
