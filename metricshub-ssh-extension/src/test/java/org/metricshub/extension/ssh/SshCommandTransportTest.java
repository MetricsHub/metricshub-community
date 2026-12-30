package org.metricshub.extension.ssh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import org.apache.sshd.client.future.DefaultOpenFuture;
import org.apache.sshd.client.future.OpenFuture;
import org.apache.sshd.common.SshConstants;
import org.apache.sshd.common.channel.Channel;
import org.apache.sshd.common.channel.exception.SshChannelOpenException;
import org.apache.sshd.common.session.Session;
import org.apache.sshd.common.session.SessionListener;

import org.apache.sshd.common.util.buffer.Buffer;
import org.apache.sshd.server.Environment;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.channel.ChannelSession;
import org.apache.sshd.server.channel.ChannelSessionFactory;
import org.apache.sshd.server.command.AbstractCommandSupport;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metricshub.engine.common.exception.ClientException;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.strategy.command.Command;
import org.metricshub.engine.telemetry.HostProperties;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * The connection that the commands of a job share, against a real SSH server.
 */
class SshCommandTransportTest {

	private static final String LOCALHOST = "127.0.0.1";
	private static final String PASSWORD = "test-password";

	private final SshServer server = SshServer.setUpDefaultServer();

	/**
	 * What the server saw
	 */
	private final AtomicInteger connections = new AtomicInteger();
	private final AtomicInteger logins = new AtomicInteger();
	private final Set<Session> openSessions = ConcurrentHashMap.newKeySet();
	private final List<String> commands = new CopyOnWriteArrayList<>();

	private Script script = command -> {
		command.out(command.getCommand());
		return 0;
	};

	private TelemetryManager telemetryManager;
	private SshCommandTransport transport;

	@FunctionalInterface
	private interface Script {
		/**
		 * @return the exit status, null to disconnect the client instead
		 */
		Integer run(ServerCommand command) throws Exception;
	}

	private class ServerCommand extends AbstractCommandSupport {

		private ChannelSession channel;

		ServerCommand(final String command) {
			super(command, null);
		}

		@Override
		public void start(final ChannelSession channel, final Environment env) throws IOException {
			this.channel = channel;
			commands.add(getCommand());
			super.start(channel, env);
		}

		@Override
		public void run() {
			try {
				final Integer status = script.run(this);
				if (status == null) {
					channel.getSession().close(true);
				} else {
					onExit(status);
				}
			} catch (Exception e) {
				onExit(255, e.toString());
			}
		}

		void out(final String text) throws IOException {
			getOutputStream().write(text.getBytes(StandardCharsets.UTF_8));
			getOutputStream().flush();
		}
	}

	@BeforeEach
	void start() throws IOException {
		server.setHost(LOCALHOST);
		server.setKeyPairProvider(new SimpleGeneratorHostKeyProvider());
		server.setPasswordAuthenticator((_, password, _) -> {
			logins.incrementAndGet();
			return PASSWORD.equals(password);
		});
		server.setCommandFactory((_, command) -> new ServerCommand(command));
		server.addSessionListener(new SessionListener() {
			@Override
			public void sessionCreated(final Session session) {
				connections.incrementAndGet();
				openSessions.add(session);
			}

			@Override
			public void sessionClosed(final Session session) {
				openSessions.remove(session);
			}
		});
		server.start();
		connect(PASSWORD, server.getPort());
	}

	private void connect(final String password, final int port) {
		telemetryManager = TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder()
					.hostId("host")
					.hostname(LOCALHOST)
					.hostType(DeviceKind.LINUX)
					.configurations(
						Map.of(
							SshConfiguration.class,
							SshConfiguration.sshConfigurationBuilder()
								.username("user")
								.password(password.toCharArray())
								.port(port)
								.timeout(10L)
								.build()
						)
					)
					.build()
			)
			.hostProperties(HostProperties.builder().build())
			.build();
		transport = new SshCommandTransport(new SshService(), telemetryManager);
	}

	@AfterEach
	void stop() throws IOException {
		Thread.interrupted();
		transport.close();
		server.stop(true);
	}

	private static Command command(final String line, final long timeout) {
		return new Command(line, line, List.of(), timeout);
	}

	/**
	 * The server only accepts the first channel of a connection.
	 *
	 * @param answers Whether it refuses the other ones, or never answers
	 */
	private void acceptOneChannelPerConnection(final boolean answers) {
		final Set<Session> used = ConcurrentHashMap.newKeySet();
		server.setChannelFactories(List.of(new ChannelSessionFactory() {
			@Override
			public Channel createChannel(final Session session) {
				final boolean accepted = used.add(session);
				return new ChannelSession() {
					@Override
					public OpenFuture open(
						final long recipient,
						final long windowSize,
						final long packetSize,
						final Buffer buffer
					) {
						if (accepted) {
							return super.open(recipient, windowSize, packetSize, buffer);
						}
						final OpenFuture refusal = new DefaultOpenFuture(this, this);
						if (answers) {
							refusal.setException(
								new SshChannelOpenException(recipient, SshConstants.SSH_OPEN_ADMINISTRATIVELY_PROHIBITED, "Refused")
							);
						}
						return refusal;
					}
				};
			}
		}));
	}

	private String execute(final String line) throws Exception {
		return transport.execute(command(line, 10));
	}

	/**
	 * Runs commands at the same time.
	 *
	 * @return their output, or the exception, in the same order
	 */
	private List<Object> executeInParallel(final List<String> lines) throws InterruptedException {
		final List<Object> results = new ArrayList<>();
		try (ExecutorService executor = Executors.newFixedThreadPool(lines.size())) {
			final List<Future<String>> futures = lines.stream().map(line -> executor.submit(() -> execute(line))).toList();
			for (final Future<String> future : futures) {
				try {
					results.add(future.get());
				} catch (ExecutionException e) {
					results.add(e.getCause());
				}
			}
		}
		return results;
	}

	private static void await(final BooleanSupplier condition) throws InterruptedException {
		final long giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (!condition.getAsBoolean() && System.nanoTime() < giveUp) {
			Thread.sleep(10);
		}
		assertTrue(condition.getAsBoolean());
	}

	private void assertRequests(final long completed, final long timeout, final long failed) {
		assertEquals(
			Map.of(RequestOutcome.COMPLETED, completed, RequestOutcome.TIMEOUT, timeout, RequestOutcome.FAILED, failed),
			telemetryManager.getRequestStats().snapshot().get("ssh")
		);
	}

	@Test
	void theCommandsShareOneConnectionUntilTheTransportIsClosed() throws Exception {
		assertEquals(0, connections.get());
		for (final String line : List.of("a", "b", "c")) {
			assertEquals(line, execute(line));
		}
		assertEquals(1, connections.get());
		assertEquals(1, logins.get());
		assertEquals(1, openSessions.size());
		assertRequests(3, 0, 0);

		transport.close();
		await(openSessions::isEmpty);
	}

	@Test
	void theFirstCommandsInParallelWaitForOneConnection() throws Exception {
		// They run together: the server answers once it has them all
		final CyclicBarrier barrier = new CyclicBarrier(8);
		script = command -> {
			barrier.await(8, TimeUnit.SECONDS);
			command.out(command.getCommand());
			return 0;
		};
		final List<String> lines = List.of("1", "2", "3", "4", "5", "6", "7", "8");
		assertEquals(lines, executeInParallel(lines));
		assertEquals(1, connections.get());
		assertEquals(1, logins.get());
		assertRequests(8, 0, 0);
	}

	@Test
	void refusedCredentialsAreSentOnceForTheCommandsThatWaitForThem() throws Exception {
		connect("wrong", server.getPort());
		final CountDownLatch waiting = new CountDownLatch(1);
		server.setPasswordAuthenticator((_, _, _) -> {
			logins.incrementAndGet();
			try {
				waiting.await(1, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			return false;
		});
		for (final Object result : executeInParallel(List.of("a", "b", "c"))) {
			assertInstanceOf(SshAuthenticationException.class, result);
		}
		assertEquals(1, logins.get());
		assertRequests(0, 0, 3);

		// The next command tries again
		assertThrows(SshAuthenticationException.class, () -> execute("d"));
		assertEquals(2, logins.get());
	}

	@Test
	void aLostConnectionIsReplaced() throws Exception {
		execute("a");
		openSessions.forEach(session -> session.close(true));
		await(openSessions::isEmpty);
		assertEquals("b", execute("b"));
		assertEquals("c", execute("c"));
		assertEquals(2, connections.get());
		assertRequests(3, 0, 0);
	}

	@Test
	void aServerThatDisconnectsAfterEachCommandAnswersAll() throws Exception {
		script = command -> {
			command.out(command.getCommand());
			return null;
		};
		for (final String line : List.of("a", "b", "c")) {
			execute(line);
		}
		// Whether the client already knows that the connection is lost or not, each command was run once
		assertEquals(List.of("a", "b", "c"), commands);
		assertRequests(3, 0, 0);
	}

	@Test
	void aServerThatDisconnectsSoonAfterEachCommandAnswersAll() throws Exception {
		// The next command may take the connection right before it is lost, at any step
		final AtomicInteger delay = new AtomicInteger();
		script = command -> {
			command.out(command.getCommand());
			final Session session = command.channel.getSession();
			// Once the client has everything
			command.channel.addCloseFutureListener(_ -> Thread.startVirtualThread(() -> {
				LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(delay.getAndIncrement() % 15));
				session.close(true);
			}));
			return 0;
		};
		for (int i = 0; i < 30; i++) {
			// Never a timeout, an error or a cut output
			assertEquals("command " + i, execute("command " + i));
		}
	}

	@Test
	void aServerThatRunsOneCommandPerConnectionRunsAll() throws Exception {
		final Set<Session> used = ConcurrentHashMap.newKeySet();
		server.setCommandFactory((channel, command) -> {
			if (!used.add(channel.getSession())) {
				throw new IOException("Refused");
			}
			return new ServerCommand(command);
		});
		for (final String line : List.of("a", "b", "c")) {
			assertEquals(line, execute(line));
		}
		assertRequests(3, 0, 0);
	}

	@Test
	void aCommandWaitsForTheConnectionWithinItsOwnTimeout() throws Exception {
		// It accepts the connections and says nothing
		try (ServerSocket silent = new ServerSocket(0)) {
			connect(PASSWORD, silent.getLocalPort());
			for (int i = 0; i < 2; i++) {
				final long start = System.nanoTime();
				final ClientException exception = assertThrows(ClientException.class, () -> transport.execute(command("a", 1)));
				assertInstanceOf(SocketTimeoutException.class, exception.getCause());
				// Not the 10 seconds of the configuration
				assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(8));
			}
		}
	}

	@Test
	void anInterruptedThreadDoesNotSendItsCommand() throws Exception {
		try (SshClient client = transport.connect(LOCALHOST, SshExtension.sshConfiguration(telemetryManager), 10)) {
			Thread.currentThread().interrupt();
			assertThrows(InterruptedIOException.class, () -> client.executeCommand("a", 10_000));
			Thread.interrupted();
			// Not CommandNotSentException, which would send it again on another connection
			assertTrue(commands.isEmpty());
		}
	}

	@Test
	void aHostThatStopsAnsweringTimesOutOneCommand(@TempDir final Path directory) throws Exception {
		acceptOneChannelPerConnection(false);
		assertEquals("a", execute("a"));
		final Path file = Files.writeString(directory.resolve("script.sh"), "test");
		final Command withFile = new Command(file.toString(), "script", List.of(file.toFile()), 1);
		assertThrows(ClientException.class, () -> transport.execute(withFile));
		assertRequests(1, 1, 0);
		// On a new connection
		assertEquals("c", execute("c"));
		assertEquals(2, connections.get());
	}

	@Test
	void aCommandWhoseChannelIsRefusedRunsOnItsOwnConnection() throws Exception {
		acceptOneChannelPerConnection(true);
		final CountDownLatch both = new CountDownLatch(2);
		script = command -> {
			both.countDown();
			both.await(8, TimeUnit.SECONDS);
			command.out(command.getCommand());
			return 0;
		};
		assertEquals(List.of("a", "b"), executeInParallel(List.of("a", "b")));
		assertEquals(0, both.getCount());
		assertEquals(2, connections.get());
		assertEquals(2, commands.size());
		// Its own connection is closed, the shared one stays
		await(() -> openSessions.size() == 1);
		assertEquals("c", execute("c"));
		assertRequests(3, 0, 0);
	}

	@Test
	void theCommandsOfADestructiveToolHaveTheirOwnConnection() throws Exception {
		assertEquals("beforeAll", execute("beforeAll"));
		final Script shared = script;
		// A reboot: the connection is lost, without any exit status
		script = command -> {
			command.out(command.getCommand());
			return null;
		};
		telemetryManager.setDestructiveTool(true);
		execute("reboot");
		assertEquals(List.of("beforeAll", "reboot"), commands);
		assertEquals(2, connections.get());

		telemetryManager.setDestructiveTool(false);
		script = shared;
		assertEquals("afterAll", execute("afterAll"));
		assertEquals(2, connections.get());
		assertRequests(3, 0, 0);
	}

	/**
	 * The server disconnects at the end of "first", while "second" runs on the same connection.
	 */
	private void disconnectAtTheEndOfTheFirst() {
		final CountDownLatch secondStarted = new CountDownLatch(1);
		final CountDownLatch disconnected = new CountDownLatch(1);
		final AtomicInteger seconds = new AtomicInteger();
		script = command -> {
			if ("first".equals(command.getCommand())) {
				secondStarted.await(8, TimeUnit.SECONDS);
				command.out("first");
				disconnected.countDown();
				return null;
			}
			command.out("sec");
			if (seconds.getAndIncrement() == 0) {
				secondStarted.countDown();
				disconnected.await(8, TimeUnit.SECONDS);
				// The end of the connection interrupts it
				Thread.sleep(8000);
			}
			command.out("ond");
			return 0;
		};
	}

	@Test
	void aCommandCutByTheEndOfAnotherRunsAgainAlone() throws Exception {
		disconnectAtTheEndOfTheFirst();
		final List<Object> results = executeInParallel(List.of("first", "second"));
		// Never a truncated output
		assertEquals("second", results.get(1));
		// Neither gave its exit status: both sent twice, counted twice
		assertRequests(2, 0, 2);

		// Nothing is shared anymore in this job
		script = _ -> 0;
		final int before = connections.get();
		execute("a");
		execute("b");
		assertEquals(before + 2, connections.get());
		await(openSessions::isEmpty);
	}

	@Test
	void theCommandsAfterATimeoutUseAnotherConnection() throws Exception {
		final CountDownLatch end = new CountDownLatch(1);
		script = command -> {
			if ("slow".equals(command.getCommand())) {
				end.await(8, TimeUnit.SECONDS);
			}
			command.out(command.getCommand());
			return 0;
		};
		final ClientException exception = assertThrows(ClientException.class, () -> transport.execute(command("slow", 1)));
		assertInstanceOf(TimeoutException.class, exception.getCause());
		assertEquals("next", execute("next"));
		assertEquals(2, connections.get());
		assertRequests(1, 1, 0);
		end.countDown();
	}

	@Test
	void anInterruptedCommandEndsAndRemovesItsFilesAfterTheJob(@TempDir final Path directory) throws Exception {
		final Path file = Files.writeString(directory.resolve("script.sh"), "echo");
		final CountDownLatch started = new CountDownLatch(1);
		final CountDownLatch end = new CountDownLatch(1);
		final AtomicInteger removals = new AtomicInteger();
		script = command -> {
			if (command.getCommand().startsWith("scp ")) {
				// The acknowledgments of the SCP protocol
				for (int i = 0; i < 3; i++) {
					command.out("\0");
				}
				// Until the client closes the channel
				Thread.sleep(8000);
			} else if (command.getCommand().contains("rm -f ")) {
				removals.incrementAndGet();
			} else {
				started.countDown();
				end.await(8, TimeUnit.SECONDS);
			}
			return 0;
		};
		final Thread caller = Thread.currentThread();
		final Thread deadline = Thread.startVirtualThread(() -> {
			try {
				started.await();
				caller.interrupt();
			} catch (InterruptedException e) {
				// Not reached
			}
		});
		assertThrows(
			ClientException.class,
			() -> transport.execute(new Command("sh " + file, "sh", List.of(file.toFile()), 10))
		);
		assertTrue(Thread.interrupted());
		deadline.join();

		// The job ends: nobody waits for the command, which still uses the connection
		transport.close();
		assertFalse(openSessions.isEmpty());
		assertEquals(0, removals.get());
		end.countDown();
		await(openSessions::isEmpty);
		assertEquals(1, removals.get());
		assertRequests(0, 1, 0);
	}

	@Test
	void aServerThatDoesNotAnswerFailsEveryCommand() throws Exception {
		final int port = server.getPort();
		server.stop(true);
		connect(PASSWORD, port);
		for (final Object result : executeInParallel(List.of("a", "b"))) {
			assertInstanceOf(ClientException.class, result);
			assertTrue(((ClientException) result).getMessage().startsWith("Failed to run SSH command '"));
		}
		assertRequests(0, 0, 2);
	}
}
