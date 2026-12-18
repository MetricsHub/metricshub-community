package org.metricshub.extension.jmx;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub JMX Extension
 * ჻჻჻჻჻჻
 * Copyright 2023 - 2025 MetricsHub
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
 * ╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱
 */

import static org.metricshub.engine.common.helpers.MetricsHubConstants.EMPTY;

import io.opentelemetry.instrumentation.annotations.SpanAttribute;
import io.opentelemetry.instrumentation.annotations.WithSpan;
import java.io.IOException;
import java.net.MalformedURLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import javax.management.MalformedObjectNameException;
import javax.management.ObjectName;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.helpers.ThreadHelper;
import org.metricshub.engine.extension.recorder.AbstractRecorder;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.RequestOutcome;
import org.metricshub.engine.telemetry.RequestStats;

/**
 * Helper that connects to JMX, resolves exactly one MBean, and reads zero or more attributes in one call.
 */
@Slf4j
public class JmxRequestExecutor {

	/**
	 * The result of one request attempt, computed by the worker thread, and its outcome, recorded by the thread
	 * that waits for it.
	 *
	 * @param <T>     the type of the result
	 * @param value   the result returned to the caller
	 * @param outcome the outcome of the attempt, or {@code null} when nothing was sent
	 * @param error   the exception the caller receives when the request got no answer, {@code null} otherwise
	 */
	private record JmxAttempt<T>(T value, RequestOutcome outcome, Exception error) {
		private JmxAttempt(final T value, final RequestOutcome outcome) {
			this(value, outcome, null);
		}
	}

	/**
	 * Fetches information about JMX beans matching the specified object name pattern and attributes.<br>
	 * This entry point is used to run JMX requests in a separate thread, allowing for timeout handling.
	 *
	 * @param jmxConfiguration      the JMX configuration containing hostname, port, username, and password
	 * @param objectNamePattern     the pattern for matching MBean object names
	 * @param attributes            the list of attributes to fetch from the MBeans
	 * @param keyProperties         the list of key properties to include in the result set, used for identifying MBeans uniquely
	 * @param requestStats          the request counters of the monitored resource, or {@code null} to record nothing
	 * @param recordOutputDirectory the output directory for recording (nullable; when set, the exchange is recorded)
	 * @return a list of lists, where each inner list contains the values of the key attributes followed by the requested attributes
	 * @throws Exception if the object name pattern is invalid (nothing is sent), or if an error occurs while connecting
	 *                   to the JMX server or querying the MBeans (nothing is recorded)
	 */
	@WithSpan("JMX Fetch MBean")
	public List<List<String>> fetchMBean(
		@SpanAttribute("jmx.config") final JmxConfiguration jmxConfiguration,
		@SpanAttribute("jmx.objectName") final String objectNamePattern,
		@SpanAttribute("jmx.attributes") final Iterable<String> attributes,
		@SpanAttribute("jmx.keyProperties") final Collection<String> keyProperties,
		final RequestStats requestStats,
		final String recordOutputDirectory
	) throws Exception {
		final long timeout = jmxConfiguration.getTimeout();
		final ObjectName objectName = parseObjectName(objectNamePattern);
		final List<List<String>> result = executeAndRecord(
			() -> runJmxRequest(jmxConfiguration, objectName, attributes, keyProperties),
			timeout,
			requestStats
		);

		// Record the JMX exchange if recording is enabled
		if (recordOutputDirectory != null && !recordOutputDirectory.isBlank()) {
			final List<String> attrList = new ArrayList<>();
			if (attributes != null) {
				attributes.forEach(attrList::add);
			}
			final List<String> keyPropList = keyProperties != null ? new ArrayList<>(keyProperties) : List.of();
			final String csv = SourceResult.tableToCsv(result, AbstractRecorder.CSV_SEPARATOR, true);
			JmxRecorder.getInstance(recordOutputDirectory).record(objectNamePattern, attrList, keyPropList, csv);
		}

		return result;
	}

	/**
	 * Parses the object name pattern locally, before anything is sent.
	 *
	 * @param objectNamePattern the pattern for matching MBean object names
	 * @return the {@link ObjectName}
	 * @throws IllegalArgumentException when the pattern is missing or malformed
	 */
	private static ObjectName parseObjectName(final String objectNamePattern) {
		if (objectNamePattern == null) {
			throw new IllegalArgumentException("No JMX object name pattern.");
		}
		try {
			return new ObjectName(objectNamePattern);
		} catch (MalformedObjectNameException e) {
			throw new IllegalArgumentException("Invalid JMX object name pattern " + objectNamePattern, e);
		}
	}

	/**
	 * Runs one request attempt with a timeout and records its outcome in the calling thread, so that an attempt
	 * that completes after its timeout records nothing more.
	 *
	 * @param <T>          the type of the result
	 * @param request      the attempt, run in a worker thread
	 * @param timeout      the timeout of the attempt, in seconds
	 * @param requestStats the request counters of the monitored resource, or {@code null} to record nothing
	 * @return the result of the attempt
	 * @throws Exception the {@link ThreadHelper} exception when the attempt timed out, was interrupted or crashed, or
	 *                   the error of an attempt that got no answer
	 */
	private static <T> T executeAndRecord(
		final Callable<JmxAttempt<T>> request,
		final long timeout,
		final RequestStats requestStats
	) throws Exception {
		final JmxAttempt<T> attempt;
		try {
			attempt = ThreadHelper.execute(request, timeout);
		} catch (Exception e) {
			// TimeoutException and InterruptedException count as timeout, an ExecutionException as failed, and a request
			// cancelled before it started (an expired deadline of its job) sent nothing
			if (!ThreadHelper.neverStarted(e)) {
				record(requestStats, RequestOutcome.of(e));
			}
			throw e;
		}
		record(requestStats, attempt.outcome());
		if (attempt.error() != null) {
			throw attempt.error();
		}
		return attempt.value();
	}

	/**
	 * Records the outcome of an attempt under the {@link JmxExtension#IDENTIFIER} label.
	 *
	 * @param requestStats the request counters, or {@code null} to record nothing
	 * @param outcome      the outcome, or {@code null} when nothing was sent
	 */
	private static void record(final RequestStats requestStats, final RequestOutcome outcome) {
		if (requestStats != null && outcome != null) {
			requestStats.record(JmxExtension.IDENTIFIER, outcome);
		}
	}

	/**
	 * Classifies the exception of an attempt.
	 *
	 * @param e the exception thrown while connecting, querying or closing
	 * @return {@code null} for an invalid service URL (nothing was sent), the {@link RequestOutcome} of the exception
	 *         otherwise
	 */
	private static RequestOutcome outcomeOf(final Exception e) {
		if (e instanceof MalformedURLException) {
			return null;
		}
		return RequestOutcome.of(e);
	}

	/**
	 * Executes a JMX request to fetch information about MBeans matching the specified object name pattern and attributes.
	 * @param jmxConfiguration the JMX configuration containing hostname, port, username, and password
	 * @param objectName       the pattern for matching MBean object names
	 * @param attributes       the list of attributes to fetch from the MBeans
	 * @param keyProperties    the list of key properties to include in the result set, used for identifying MBeans uniquely
	 * @return the rows (a list of lists, where each inner list contains the values of the key attributes followed by
	 *         the requested attributes, partial on error) and the outcome of the attempt
	 */
	private JmxAttempt<List<List<String>>> runJmxRequest(
		final JmxConfiguration jmxConfiguration,
		final ObjectName objectName,
		final Iterable<String> attributes,
		final Collection<String> keyProperties
	) {
		final List<List<String>> results = new ArrayList<>();
		RequestOutcome outcome = RequestOutcome.COMPLETED;
		boolean answered = false;

		final String hostname = jmxConfiguration.getHostname();

		final String url = buildJmxRmiUrl(hostname, jmxConfiguration.getPort());
		log.debug("Hostname {} - Fetching JMX bean info for {} at {}", hostname, objectName, url);
		try (var jmxConnector = connect(hostname, url, jmxConfiguration.getUsername(), jmxConfiguration.getPassword())) {
			final var mBeanServerConnection = jmxConnector.getMBeanServerConnection();

			final Set<ObjectName> matches = mBeanServerConnection.queryNames(objectName, null);
			answered = true;

			for (ObjectName matchedObjectName : matches) {
				final List<String> keyPropertyValues = keyProperties.stream()
					.map(matchedObjectName::getKeyProperty)
					.map(value -> value == null ? EMPTY : value)
					.toList();

				final List<String> row = new ArrayList<>(keyPropertyValues);

				// Build the row with the requested attributes
				for (final String requestedAttribute : attributes) {
					Object value = EMPTY;
					try {
						value = mBeanServerConnection.getAttribute(matchedObjectName, requestedAttribute);
					} catch (Exception e) {
						log.debug(
							"Hostname {} - Error fetching attribute {} for MBean {}. Exception: ",
							hostname,
							requestedAttribute,
							matchedObjectName,
							e
						);
						// The server answered the other errors; a communication error fails the attempt, a timeout is kept
						if (e instanceof IOException && outcome != RequestOutcome.TIMEOUT) {
							outcome = RequestOutcome.of(e);
						}
					}
					row.add(value.toString());
				}

				results.add(row);
			}
		} catch (Exception e) {
			log.debug("Hostname {} - Error connecting to JMX. {} → ", hostname, url, e);
			// An error while closing does not hide the timeout of a read, nor drop the rows read. An error while connecting
			// or querying the MBeans is the error of the request
			return new JmxAttempt<>(results, outcome == RequestOutcome.TIMEOUT ? outcome : outcomeOf(e), answered ? null : e);
		}
		return new JmxAttempt<>(results, outcome);
	}

	/**
	 * Checks whether the JMX server answers, by connecting without credentials.
	 *
	 * @param configuration the JMX configuration containing hostname and port
	 * @param requestStats  the request counters of the monitored resource, or {@code null} to record nothing
	 * @return true when the connection succeeds or is refused for its missing credentials, false otherwise
	 * @throws Exception if the connection times out
	 */
	@WithSpan("JMX Connectivity Check")
	public boolean checkConnectivity(
		@SpanAttribute("jmx.config") final JmxConfiguration configuration,
		final RequestStats requestStats
	) throws Exception {
		return executeAndRecord(() -> runConnectionCheck(configuration, false), configuration.getTimeout(), requestStats);
	}

	/**
	 * Checks whether the JMX server accepts the configured credentials, by connecting with them.
	 *
	 * @param configuration the JMX configuration containing hostname, port, username, and password
	 * @param requestStats  the request counters of the monitored resource, or {@code null} to record nothing
	 * @return true when the connection succeeds, false when the server refuses the credentials
	 * @throws Exception if the connection fails for any other reason or times out
	 */
	@WithSpan("JMX Connection Check")
	public boolean checkConnection(
		@SpanAttribute("jmx.config") final JmxConfiguration configuration,
		final RequestStats requestStats
	) throws Exception {
		return executeAndRecord(() -> runConnectionCheck(configuration, true), configuration.getTimeout(), requestStats);
	}

	/**
	 * Connects to the JMX server, with or without the configured credentials, then closes the connection.
	 * <p>
	 * A {@link SecurityException} thrown while connecting is the server refusing the credentials: the server
	 * answered. Without credentials, any other error gives false; with credentials, it is returned as the error of
	 * the attempt.
	 *
	 * @param configuration   the JMX configuration containing hostname, port, username, and password
	 * @param withCredentials whether the configured username and password are sent
	 * @return the verdict and the outcome of the attempt
	 */
	private JmxAttempt<Boolean> runConnectionCheck(final JmxConfiguration configuration, final boolean withCredentials) {
		final String hostname = configuration.getHostname();
		final var url = buildJmxRmiUrl(hostname, configuration.getPort());
		final String username = withCredentials ? configuration.getUsername() : null;
		final char[] password = withCredentials ? configuration.getPassword() : null;

		try (var _ = connect(hostname, url, username, password)) {
			return new JmxAttempt<>(true, RequestOutcome.COMPLETED);
		} catch (SecurityException e) {
			log.debug("Hostname {} - JMX connection refused. {} → ", hostname, url, e);
			// Without credentials, nothing was refused: the server answered
			return withCredentials ? new JmxAttempt<>(false, outcomeOf(e)) : new JmxAttempt<>(true, RequestOutcome.COMPLETED);
		} catch (Exception e) {
			log.debug("Hostname {} - JMX connection failed. {} → ", hostname, url, e);
			return withCredentials ? new JmxAttempt<>(null, outcomeOf(e), e) : new JmxAttempt<>(false, outcomeOf(e));
		}
	}

	/**
	 * Builds the JMX RMI URL based on the hostname and port.
	 *
	 * @param hostname the hostname of the JMX server
	 * @param port     the port on which the JMX server is listening
	 * @return the formatted JMX RMI URL
	 */
	String buildJmxRmiUrl(final String hostname, final int port) {
		return String.format("service:jmx:rmi:///jndi/rmi://%s:%d/jmxrmi", hostname, port);
	}

	/**
	 * Connects to the JMX server using the provided hostname, URL, username, and password.
	 *
	 * @param hostname the hostname of the JMX server
	 * @param url      the JMX service URL
	 * @param username the username for authentication (can be null)
	 * @param password the password for authentication (can be null)
	 * @return a JMXConnector instance if the connection is successful
	 * @throws Exception if an error occurs while connecting to the JMX server
	 */
	JMXConnector connect(final String hostname, final String url, final String username, final char[] password)
		throws Exception {
		log.debug("Hostname {} - Connecting to JMX at {}.", hostname, url);

		final Map<String, String[]> env = new HashMap<>();

		if (username != null && password != null) {
			env.put(JMXConnector.CREDENTIALS, new String[] { username, String.valueOf(password) });
		}

		return JMXConnectorFactory.connect(new JMXServiceURL(url), env);
	}
}
