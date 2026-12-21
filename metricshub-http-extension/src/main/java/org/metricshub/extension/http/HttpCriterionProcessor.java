package org.metricshub.extension.http;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub HTTP Extension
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

import static java.net.HttpURLConnection.HTTP_FORBIDDEN;
import static java.net.HttpURLConnection.HTTP_UNAUTHORIZED;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.connector.model.common.EmbeddedFile;
import org.metricshub.engine.connector.model.identity.criterion.HttpCriterion;
import org.metricshub.engine.extension.HttpResult;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.extension.http.utils.HttpRequest;

/**
 * This class is responsible for executing HTTP tests based on the provided
 * {@link HttpCriterion} and generating {@link CriterionTestResult} based on the
 * outcome of these tests. It utilizes an {@link HttpRequestExecutor} to perform
 * the actual HTTP requests.
 */
@Slf4j
public class HttpCriterionProcessor {

	private HttpRequestExecutor httpRequestExecutor;
	private boolean logMode;
	private Function<TelemetryManager, HttpConfiguration> httpConfigurationProvider;

	/**
	 * Default HTTP configuration provider that retrieves the {@link HttpConfiguration}
	 * from the telemetry manager's configuration map.
	 */
	private static final Function<TelemetryManager, HttpConfiguration> DEFAULT_HTTP_CONFIGURATION_PROVIDER = telemetryManager -> (HttpConfiguration) telemetryManager
		.getHostConfiguration()
		.getConfigurations()
		.get(HttpConfiguration.class);

	/**
	 * Creates a new {@link HttpCriterionProcessor} with the given executor, log mode,
	 * and the default HTTP configuration provider.
	 *
	 * @param httpRequestExecutor The executor to perform HTTP requests.
	 * @param logMode             Whether to enable debug logging.
	 */
	public HttpCriterionProcessor(final HttpRequestExecutor httpRequestExecutor, final boolean logMode) {
		this(httpRequestExecutor, logMode, DEFAULT_HTTP_CONFIGURATION_PROVIDER);
	}

	/**
	 * Creates a new {@link HttpCriterionProcessor} with the given executor, log mode,
	 * and a custom HTTP configuration provider.
	 *
	 * @param httpRequestExecutor        The executor to perform HTTP requests.
	 * @param logMode                    Whether to enable debug logging.
	 * @param httpConfigurationProvider   A function that retrieves the {@link HttpConfiguration}
	 *                                    from the given {@link TelemetryManager}.
	 */
	public HttpCriterionProcessor(
		final HttpRequestExecutor httpRequestExecutor,
		final boolean logMode,
		final Function<TelemetryManager, HttpConfiguration> httpConfigurationProvider
	) {
		this.httpRequestExecutor = httpRequestExecutor;
		this.logMode = logMode;
		this.httpConfigurationProvider = httpConfigurationProvider;
	}

	private static final String HTTP_TEST_SUCCESS = "Hostname %s - HTTP test succeeded. Returned result: %s.";

	/**
	 * Process the given {@link HttpCriterion} through Client and return the {@link CriterionTestResult}
	 *
	 * @param httpCriterion    The HTTP criterion to process.
	 * @param connectorId      The Id of the connector
	 * @param telemetryManager The telemetry manager providing access to host configuration.
	 * @return New {@link CriterionTestResult} instance.
	 */
	public CriterionTestResult process(
		final HttpCriterion httpCriterion,
		final String connectorId,
		final TelemetryManager telemetryManager
	) {
		final HostConfiguration hostConfiguration = telemetryManager.getHostConfiguration();

		if (hostConfiguration == null) {
			if (logMode) {
				log.debug("There is no host configuration. Cannot process HTTP detection {}.", httpCriterion);
			}
			return CriterionTestResult.empty();
		}

		// Retrieve the hostname from the HttpConfiguration, otherwise from the telemetryManager
		final String hostname = telemetryManager.getHostname(List.of(HttpConfiguration.class));

		if (httpCriterion == null) {
			log.error(
				"Hostname {} - Malformed SNMP Get criterion {}. Cannot process SNMP Get detection. Connector ID: {}.",
				hostname,
				httpCriterion,
				connectorId
			);
			return CriterionTestResult.empty();
		}

		final HttpConfiguration httpConfiguration = httpConfigurationProvider.apply(telemetryManager);

		if (httpConfiguration == null) {
			if (logMode) {
				log.debug(
					"Hostname {} - The HTTP credentials are not configured for this host. Cannot process HTTP detection {}.",
					hostname,
					httpCriterion
				);
			}
			return CriterionTestResult.empty();
		}

		final Map<Integer, EmbeddedFile> connectorEmbeddedFiles = telemetryManager.getEmbeddedFiles(connectorId);

		try {
			final HttpRequest httpRequest = HttpRequest.builder()
				.hostname(hostname)
				.method(httpCriterion.getMethod().toString())
				.url(httpCriterion.getUrl())
				.path(httpCriterion.getPath())
				.header(httpCriterion.getHeader(), connectorEmbeddedFiles, connectorId, hostname)
				.body(httpCriterion.getBody(), connectorEmbeddedFiles, connectorId, hostname)
				.httpConfiguration(httpConfiguration)
				.resultContent(httpCriterion.getResultContent())
				.authenticationToken(httpCriterion.getAuthenticationToken())
				.build();

			if (!httpCriterion.isAuthenticationCheck()) {
				return checkHttpResult(
					hostname,
					httpRequestExecutor.executeHttp(httpRequest, logMode, telemetryManager),
					httpCriterion.getExpectedResult()
				);
			}

			// A criterion that verifies the credentials needs the status of the answer
			final HttpResult response = httpRequestExecutor.executeHttpResponse(httpRequest, logMode, telemetryManager);
			final CriterionTestResult criterionTestResult = checkHttpResult(
				hostname,
				HttpRequestExecutor.toText(response, httpCriterion.getResultContent()),
				httpCriterion.getExpectedResult()
			);
			if (response != null) {
				criterionTestResult.setCredentialsRefused(isRefused(response));
				criterionTestResult.setAuthentication(isAuthenticated(response, criterionTestResult));
				criterionTestResult.setAuthenticationProtocol(HttpExtension.IDENTIFIER);
			}
			return criterionTestResult;
		} catch (Exception e) {
			return CriterionTestResult.error(httpCriterion, e);
		}
	}

	/**
	 * The authentication verdict of a criterion that verifies the credentials and got an answer: accepted when the
	 * criterion passes, refused otherwise. A 401 or a 403 is a refusal even when its empty text matches the expected
	 * result.
	 *
	 * @param response            The answer of the server
	 * @param criterionTestResult The outcome of the criterion
	 * @return {@code true} when the credentials are accepted
	 */
	static boolean isAuthenticated(final HttpResult response, final CriterionTestResult criterionTestResult) {
		return !isRefused(response) && criterionTestResult.isSuccess();
	}

	/**
	 * @param response The answer of the server
	 * @return whether the server refused the credentials: a 401 or a 403
	 */
	static boolean isRefused(final HttpResult response) {
		final int statusCode = response.statusCode();
		return statusCode == HTTP_UNAUTHORIZED || statusCode == HTTP_FORBIDDEN;
	}

	/**
	 * @param hostname       The hostname against which the HTTP test has been carried out.
	 * @param result         The actual result of the HTTP test.
	 * @param expectedResult The expected result of the HTTP test.
	 * @return A {@link CriterionTestResult} summarizing the outcome of the HTTP test.
	 */
	private CriterionTestResult checkHttpResult(final String hostname, final String result, final String expectedResult) {
		String message;
		boolean success = false;

		if (expectedResult == null) {
			if (result == null || result.isEmpty()) {
				message = String.format("Hostname %s - HTTP test failed - The HTTP test did not return any result.", hostname);
			} else {
				message = String.format(HTTP_TEST_SUCCESS, hostname, result);
				success = true;
			}
		} else {
			final Pattern pattern = Pattern.compile(expectedResult, Pattern.CASE_INSENSITIVE);
			if (result != null && pattern.matcher(result).find()) {
				message = String.format(HTTP_TEST_SUCCESS, hostname, result);
				success = true;
			} else {
				message = String.format(
					"Hostname %s - HTTP test failed - The result (%s) returned by the HTTP test did not match the expected result (%s).",
					hostname,
					result,
					expectedResult
				);
				message += String.format("Expected value: %s - returned value %s.", expectedResult, result);
			}
		}

		if (logMode) {
			log.debug(message);
		}

		return CriterionTestResult.builder().result(result).message(message).success(success).build();
	}
}
