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

import static java.net.HttpURLConnection.HTTP_BAD_REQUEST;
import static org.metricshub.engine.common.helpers.JsonHelper.isNotNull;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.configuration.HostConfiguration;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.common.ResultContent;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.identity.criterion.HttpCriterion;
import org.metricshub.engine.connector.model.monitor.task.source.HttpSource;
import org.metricshub.engine.connector.model.monitor.task.source.Source;
import org.metricshub.engine.extension.HttpResult;
import org.metricshub.engine.extension.IHttpRequestExtension;
import org.metricshub.engine.extension.IProtocolExtension;
import org.metricshub.engine.strategy.detection.CriterionTestResult;
import org.metricshub.engine.strategy.source.SourceResult;
import org.metricshub.engine.telemetry.TelemetryManager;
import org.metricshub.engine.tool.ToolDefinition;
import org.metricshub.engine.tool.ToolParameter;
import org.metricshub.engine.tool.ToolResult;
import org.metricshub.engine.tool.ToolText;
import org.metricshub.extension.http.client.HttpClient;
import org.metricshub.extension.http.utils.HttpRequest;

/**
 * This class implements the {@link IProtocolExtension} contract, reports the supported features,
 * processes HTTP sources and criteria.
 */
@Slf4j
public class HttpExtension implements IProtocolExtension, IHttpRequestExtension {

	/**
	 * The identifier for the Http protocol.
	 */
	public static final String IDENTIFIER = "http";

	/**
	 * The <code>Date</code> line of the header of a response
	 */
	private static final Pattern DATE_HEADER = Pattern.compile("(?im)^date:(.*)$");

	/**
	 * The service root of Redfish, the management API of servers, which a client may read without credentials
	 */
	static final String REDFISH_SERVICE_ROOT = "/redfish/v1/";

	/**
	 * A Redfish service root names its version
	 */
	private static final Pattern REDFISH_SERVICE_ROOT_PATTERN = Pattern.compile("\"RedfishVersion\"\\s*:");

	/**
	 * A Swordfish service root, the Redfish of storage systems, links to its storage services or systems
	 */
	private static final Pattern SWORDFISH_PATTERN = Pattern.compile("\"Storage(Services|Systems)\"\\s*:");

	static {
		// The extensions are loaded before anything opens an HTTP connection
		HttpClient.configureJdk();
	}

	private HttpRequestExecutor httpRequestExecutor;

	/**
	 * Creates a new instance of the {@link HttpExtension} implementation.
	 */
	public HttpExtension() {
		this(new HttpRequestExecutor());
	}

	/**
	 * Creates the extension with the given request executor.
	 *
	 * @param httpRequestExecutor The executor that sends the HTTP requests.
	 */
	HttpExtension(final HttpRequestExecutor httpRequestExecutor) {
		this.httpRequestExecutor = httpRequestExecutor;
	}

	@Override
	public boolean isValidConfiguration(IConfiguration configuration) {
		return configuration instanceof HttpConfiguration;
	}

	@Override
	public Set<Class<? extends Source>> getSupportedSources() {
		return Set.of(HttpSource.class);
	}

	@Override
	public Map<Class<? extends IConfiguration>, Set<Class<? extends Source>>> getConfigurationToSourceMapping() {
		return Map.of(HttpConfiguration.class, Set.of(HttpSource.class));
	}

	@Override
	public Set<Class<? extends Criterion>> getSupportedCriteria() {
		return Set.of(HttpCriterion.class);
	}

	/**
	 * Reads the time of the host from the <code>Date</code> header of an anonymous <code>GET /</code>: any response
	 * has one (RFC 9110), a 401 included, and no credentials are sent.
	 */
	@Override
	public Optional<Long> getHostTime(final TelemetryManager telemetryManager) {
		final HttpConfiguration httpConfiguration = (HttpConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(HttpConfiguration.class);
		if (httpConfiguration == null) {
			return Optional.empty();
		}
		final HttpConfiguration anonymous = (HttpConfiguration) httpConfiguration.copy();
		anonymous.setUsername(null);
		anonymous.setPassword(null);
		final HttpResult result = httpRequestExecutor.executeHttpRequest(
			HttpRequest.builder()
				.hostname(telemetryManager.getHostname(List.of(HttpConfiguration.class)))
				.path("/")
				.httpConfiguration(anonymous)
				.resultContent(ResultContent.ALL)
				.build(),
			false,
			telemetryManager
		);
		return result == null ? Optional.empty() : parseDateHeader(result.header());
	}

	/**
	 * @param header the header lines of a response
	 * @return the time of its <code>Date</code> header in seconds since the epoch, empty without one
	 */
	static Optional<Long> parseDateHeader(final String header) {
		final Matcher matcher = DATE_HEADER.matcher(header == null ? "" : header);
		try {
			return matcher.find()
				? Optional.of(
					ZonedDateTime.parse(matcher.group(1).trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond()
				)
				: Optional.empty();
		} catch (DateTimeParseException e) {
			return Optional.empty();
		}
	}

	/**
	 * The service root of Redfish answers without credentials, and names a management card, or a storage system for
	 * a Swordfish service root. Any other answer tells nothing: a web server runs on any system. The probe sends no
	 * credentials: the HTTP client would answer an authentication challenge with the configured ones.
	 */
	@Override
	public Set<DeviceKind> detectHostTypes(final TelemetryManager telemetryManager) {
		final HttpConfiguration httpConfiguration = (HttpConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(HttpConfiguration.class);
		if (httpConfiguration == null) {
			return Set.of();
		}

		final String hostname = telemetryManager.getHostname(List.of(HttpConfiguration.class));
		final HttpConfiguration anonymousConfiguration = HttpConfiguration.builder()
			.https(httpConfiguration.getHttps())
			.port(httpConfiguration.getPort())
			.timeout(httpConfiguration.getTimeout())
			.hostname(httpConfiguration.getHostname())
			.build();

		final HttpResult httpResult = httpRequestExecutor.executeHttpRequest(
			HttpRequest.builder()
				.hostname(hostname)
				.httpConfiguration(anonymousConfiguration)
				.method("GET")
				.path(REDFISH_SERVICE_ROOT)
				.build(),
			false,
			telemetryManager
		);

		final String body = httpResult == null ? null : httpResult.body();
		if (body == null || !REDFISH_SERVICE_ROOT_PATTERN.matcher(body).find()) {
			return Set.of();
		}
		return SWORDFISH_PATTERN.matcher(body).find() ? Set.of(DeviceKind.STORAGE) : Set.of(DeviceKind.OOB);
	}

	/**
	 * Sends {@code GET /} without the configured credentials: any HTTP answer, 401 and 404 included, means the
	 * service answers.
	 */
	@Override
	public Optional<Boolean> checkConnectivity(final TelemetryManager telemetryManager) {
		final HttpConfiguration httpConfiguration = (HttpConfiguration) telemetryManager.getHostConfiguration()
			.getConfigurations()
			.get(HttpConfiguration.class);

		if (httpConfiguration == null) {
			return Optional.empty();
		}

		// Retrieve the hostname from the HttpConfiguration, otherwise from the telemetryManager
		final String hostname = telemetryManager.getHostname(List.of(HttpConfiguration.class));

		// No credentials: a refused password must not cost a refused login at every collect
		final HttpConfiguration anonymous = (HttpConfiguration) httpConfiguration.copy();
		anonymous.setUsername(null);
		anonymous.setPassword(null);

		log.info("Hostname {} - Checking HTTP connectivity. Sending GET request to '/' without credentials.", hostname);

		String httpResult = null;
		try {
			final HttpRequest request = HttpRequest.builder()
				.hostname(hostname)
				.path("/")
				.httpConfiguration(anonymous)
				.resultContent(ResultContent.ALL)
				.connectivityCheck(true)
				.build();

			httpResult = httpRequestExecutor.executeHttp(request, true, telemetryManager);
		} catch (Exception e) {
			log.debug(
				"Hostname {} - Checking HTTP connectivity. HTTP exception when performing a GET request to '/': ",
				hostname,
				e
			);
		}

		return Optional.of(httpResult != null);
	}

	/**
	 * A generic request cannot verify HTTP credentials: the connector's authentication criterion judges them.
	 */
	@Override
	public Optional<Boolean> checkProtocol(final TelemetryManager telemetryManager) {
		return Optional.empty();
	}

	@Override
	public HttpResult executeHttpRequest(
		final HttpSource httpSource,
		final String connectorId,
		final TelemetryManager telemetryManager
	) {
		return new HttpSourceProcessor(httpRequestExecutor).executeRequest(httpSource, connectorId, telemetryManager);
	}

	@Override
	public SourceResult processSource(Source source, String connectorId, TelemetryManager telemetryManager) {
		if (source instanceof HttpSource httpSource) {
			return new HttpSourceProcessor(httpRequestExecutor).process(httpSource, connectorId, telemetryManager);
		}
		throw new IllegalArgumentException(
			String.format(
				"Hostname %s - Cannot process source %s.",
				telemetryManager.getHostname(),
				source != null ? source.getClass().getSimpleName() : "<null>"
			)
		);
	}

	@Override
	public CriterionTestResult processCriterion(
		Criterion criterion,
		String connectorId,
		TelemetryManager telemetryManager,
		boolean logMode
	) {
		if (criterion instanceof HttpCriterion httpCriterion) {
			return new HttpCriterionProcessor(httpRequestExecutor, logMode).process(
				httpCriterion,
				connectorId,
				telemetryManager
			);
		}
		throw new IllegalArgumentException(
			String.format(
				"Hostname %s - Cannot process criterion %s.",
				telemetryManager.getHostname(),
				criterion != null ? criterion.getClass().getSimpleName() : "<null>"
			)
		);
	}

	@Override
	public boolean isSupportedConfigurationType(String configurationType) {
		return IDENTIFIER.equalsIgnoreCase(configurationType);
	}

	@Override
	public IConfiguration buildConfiguration(String configurationType, JsonNode jsonNode, UnaryOperator<char[]> decrypt)
		throws InvalidConfigurationException {
		try {
			final HttpConfiguration httpConfiguration = newObjectMapper().treeToValue(jsonNode, HttpConfiguration.class);

			if (decrypt != null) {
				final char[] password = httpConfiguration.getPassword();
				if (password != null) {
					// Decrypt the password
					httpConfiguration.setPassword(decrypt.apply(password));
				}
			}

			return httpConfiguration;
		} catch (Exception e) {
			final String errorMessage = String.format("Error while reading HTTP Configuration. Error: %s", e.getMessage());
			log.error(errorMessage);
			log.debug("Error while reading HTTP Configuration. Stack trace:", e);
			throw new InvalidConfigurationException(errorMessage, e);
		}
	}

	/**
	 * Creates and configures a new instance of the Jackson ObjectMapper for handling YAML data.
	 *
	 * @return A configured ObjectMapper instance.
	 */
	public static JsonMapper newObjectMapper() {
		return JsonMapper.builder(new YAMLFactory())
			.enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
			.enable(SerializationFeature.INDENT_OUTPUT)
			.configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false)
			.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
			.configure(DeserializationFeature.FAIL_ON_INVALID_SUBTYPE, false)
			.build();
	}

	@Override
	public String getIdentifier() {
		return IDENTIFIER;
	}

	/**
	 * Flushes and releases recorder resources at the end of a recording session.
	 *
	 * @param telemetryManager telemetry manager that carries the recording output directory
	 */
	@Override
	public void onRecordingSessionEnd(final TelemetryManager telemetryManager) {
		final String recordOutputDirectory = telemetryManager.getRecordOutputDirectory();
		if (recordOutputDirectory != null && !recordOutputDirectory.isBlank()) {
			HttpRecorder.flushAndRemoveInstance(recordOutputDirectory);
		}
	}

	@Override
	public String executeQuery(final IConfiguration configuration, final JsonNode query) {
		return httpRequestExecutor.executeHttp(
			buildRequest(configuration, query),
			false,
			buildTelemetryManager(configuration, false)
		);
	}

	/**
	 * Builds the telemetry manager of a request sent outside the monitoring.
	 *
	 * @param configuration   The HTTP configuration of the host
	 * @param destructiveTool Whether the request is the operation of a destructive tool, sent at most once
	 * @return The telemetry manager
	 */
	private static TelemetryManager buildTelemetryManager(
		final IConfiguration configuration,
		final boolean destructiveTool
	) {
		return TelemetryManager.builder()
			.hostConfiguration(
				HostConfiguration.builder().configurations(Map.of(HttpConfiguration.class, configuration)).build()
			)
			.destructiveTool(destructiveTool)
			.build();
	}

	/**
	 * Builds the request described by a query.
	 *
	 * @param configuration The HTTP configuration of the host
	 * @param query         The request: its method, URL or path, header, body and result content
	 * @return The request
	 */
	private static HttpRequest buildRequest(final IConfiguration configuration, final JsonNode query) {
		final String hostname = configuration.getHostname();
		final String method = query.get("method").asText();
		final JsonNode url = query.get("url");
		final JsonNode path = query.get("path");
		final JsonNode header = query.get("header");
		final JsonNode body = query.get("body");
		final JsonNode resultContent = query.get("resultContent");

		return HttpRequest.builder()
			.hostname(hostname)
			.httpConfiguration((HttpConfiguration) configuration)
			.method(method)
			.url(isNotNull(url) ? url.asText() : null)
			.path(isNotNull(path) ? path.asText() : null)
			.header(isNotNull(header) ? header.asText() : null, Map.of(), "", hostname)
			.body(isNotNull(body) ? body.asText() : null, Map.of(), "", hostname)
			.resultContent(
				isNotNull(resultContent) ? ResultContent.detect(resultContent.asText()) : ResultContent.ALL_WITH_STATUS
			)
			.build();
	}

	/**
	 * The HTTP methods the request tool accepts, in the order they are advertised.
	 */
	private static final List<String> TOOL_METHODS = List.of("GET", "POST", "PUT", "PATCH", "DELETE");

	@Override
	public List<ToolDefinition> getTools() {
		return List.of(
			ToolDefinition.builder(
				"get",
				"Sends an HTTP GET request to a host with the host's configured HTTP settings and credentials."
			)
				.parameter("path", ToolParameter.STRING, "The path on the host, e.g. /redfish/v1/Systems", false, "/")
				.parameter("header", "Headers as newline-separated key: value pairs")
				.parameter("resultContent", "What to return: body (default), header, http_status or all")
				.build(),
			ToolDefinition.builder(
				"request",
				"Sends an HTTP request of any method (POST, PUT, PATCH, DELETE, GET) to a host with the host's configured HTTP settings and credentials."
			)
				.requiredParameter("method", "The HTTP method: GET, POST, PUT, PATCH or DELETE")
				.parameter(
					"path",
					ToolParameter.STRING,
					"The path on the host, e.g. /redfish/v1/Systems/1/Actions/ComputerSystem.Reset",
					false,
					"/"
				)
				.parameter("header", "Headers as newline-separated key: value pairs")
				.parameter("body", "The request body")
				.parameter("resultContent", "What to return: body (default), header, http_status or all")
				.destructive()
				.build()
		);
	}

	@Override
	public ToolResult executeTool(final String toolName, final IConfiguration configuration, final JsonNode arguments)
		throws Exception {
		final ObjectNode query = JsonNodeFactory.instance.objectNode();
		if (arguments instanceof ObjectNode argumentsNode) {
			query.setAll(argumentsNode);
		}
		switch (toolName) {
			case "get" -> query.put("method", "GET");
			case "request" -> {
				// Only the advertised methods: a free string would reach the host, with its credentials, as is
				final String method = arguments.hasNonNull("method")
					? arguments.get("method").asText().trim().toUpperCase()
					: "";
				if (!TOOL_METHODS.contains(method)) {
					throw new IllegalArgumentException(
						"Unsupported HTTP method '" + method + "': expected one of " + TOOL_METHODS
					);
				}
				query.put("method", method);
			}
			default -> throw new IllegalArgumentException("Unknown HTTP tool: " + toolName);
		}
		if (!query.hasNonNull("resultContent")) {
			query.put("resultContent", "body");
		}
		final HttpRequest httpRequest = buildRequest(configuration, query);
		final HttpResult response = httpRequestExecutor.executeHttpResponse(
			httpRequest,
			false,
			buildTelemetryManager(configuration, "request".equals(toolName))
		);
		if (response == null) {
			// The executor returns nothing when the host gave no response: an error for the host, not a text
			throw new IllegalStateException("The HTTP request got no response");
		}
		final ResultContent resultContent = httpRequest.getResultContent();
		if (resultContent == ResultContent.HTTP_STATUS || resultContent == ResultContent.ALL_WITH_STATUS) {
			return new ToolText(response.toText(resultContent));
		}
		if (HttpRequestExecutor.isRedirection(response)) {
			final String method = httpRequest.getMethod();
			final String text = HttpRequestExecutor.describeRedirection(method, response);
			if (HttpRequestExecutor.mayHaveRun(method, response)) {
				// Not an error: the operation often succeeded
				return new ToolText((text + "\n" + response.toText(resultContent)).strip());
			}
			throw new IllegalStateException((text + "\n" + response.body()).strip());
		}
		if (response.statusCode() >= HTTP_BAD_REQUEST) {
			// An error for the host too, with its body: it often says what the host refused
			throw new IllegalStateException(
				("The server answered with the status " + response.statusCode() + ".\n" + response.body()).strip()
			);
		}
		return new ToolText(response.toText(resultContent));
	}
}
