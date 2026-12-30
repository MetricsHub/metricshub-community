package org.metricshub.agent.config;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Agent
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

import static com.fasterxml.jackson.annotation.Nulls.SKIP;
import static org.metricshub.agent.helper.AgentConstants.APPLICATION_YAML_FILE_NAME;
import static org.metricshub.agent.helper.AgentConstants.OBJECT_MAPPER;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Builder.Default;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.metricshub.agent.config.otel.OtelCollectorConfig;
import org.metricshub.agent.deserialization.AttributesDeserializer;
import org.metricshub.agent.helper.AgentConstants;
import org.metricshub.agent.opentelemetry.OtelConfigConstants;
import org.metricshub.agent.opentelemetry.client.AbstractOtelClient;
import org.metricshub.engine.common.helpers.JsonHelper;
import org.metricshub.engine.common.helpers.MetricsHubConstants;
import org.metricshub.engine.deserialization.TimeDeserializer;
import org.springframework.core.io.ClassPathResource;

/**
 * AgentConfig represents the configuration for the MetricsHub agent. It includes settings for
 * job pool size, logger level, output directory, collect period, discovery cycle, alerting system configuration,
 * sequential mode, hostname resolution, job timeout, OpenTelemetry (OTel) collector configuration,
 * exporter configuration, custom attributes, custom metrics, and resource group configurations.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class AgentConfig {

	/**
	 * Default problem template for alerts
	 */
	public static final String PROBLEM_DEFAULT_TEMPLATE = "Problem on ${FQDN} with ${MONITOR_NAME}.${NEWLINE}${NEWLINE}${ALERT_DETAILS}${NEWLINE}${NEWLINE}${FULLREPORT}";
	/**
	 * Default job pool size
	 */
	public static final int DEFAULT_JOB_POOL_SIZE = 20;
	/**
	 * Default job collect period in seconds
	 */
	public static final long DEFAULT_COLLECT_PERIOD = 120;
	/**
	 * Default discovery cycle, in collects: the detection and the discovery run once every 30 collects
	 */
	public static final int DEFAULT_DISCOVERY_CYCLE = 30;

	/** The key of {@code otel:}, in the configuration and in {@link #otelDestinations}. */
	public static final String OTEL = "otel";

	/** The key of a named metrics destination is {@code otel/<id>}. */
	private static final String OTEL_DESTINATION_PREFIX = "otel/";

	private static final Pattern OTEL_DESTINATION_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,63}");

	/**
	 * A header name both protocols send: an RFC 9110 token that gRPC metadata accepts as text, never ending with
	 * {@code -bin}, which gRPC sends as binary.
	 */
	private static final Pattern HEADER_NAME = Pattern.compile("(?i)(?![0-9A-Za-z._-]*-bin$)[0-9A-Za-z._-]+");

	/**
	 * The headers of the transport itself, in lower case: the HTTP client refuses them (the JDK's restricted header
	 * names), gRPC sends no such metadata.
	 */
	private static final Set<String> TRANSPORT_HEADERS = Set.of(
		"connection",
		"content-length",
		"expect",
		"host",
		"upgrade"
	);

	/** A header value both protocols send: printable ASCII, from the space to the tilde. */
	private static final Pattern HEADER_VALUE = Pattern.compile("[ -~]*");

	/**
	 * An endpoint without a scheme: a host (RFC 3986 reg-name, or bracketed IPv6), an optional port, an optional path. Anything else, {@code file:/tmp} or {@code mailto:1@example.com}, has a scheme the
	 * client would read as a host.
	 */
	private static final Pattern SCHEME_LESS_ENDPOINT = Pattern.compile(
		"(\\[[0-9A-Fa-f:.]+]|[A-Za-z0-9._~%!$&'()*+,;=-]+)(:\\d+)?([/?#].*)?"
	);

	private static final List<String> OTEL_DESTINATION_KEYS = List.of(
		OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL,
		OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT,
		OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_HEADERS,
		OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_CERTIFICATE,
		OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_TIMEOUT,
		OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_POOL_SIZE,
		OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_APPEND_RESOURCE_ATTRIBUTES
	);

	private static final Set<String> OTEL_DESTINATION_PROTOCOLS = Set.of(
		OtelConfigConstants.GRPC,
		OtelConfigConstants.HTTP_PROTOBUF,
		OtelConfigConstants.NOOP
	);

	@Default
	private int jobPoolSize = DEFAULT_JOB_POOL_SIZE;

	@Default
	@JsonSetter(nulls = SKIP)
	private String loggerLevel = "error";

	@Default
	@JsonSetter(nulls = SKIP)
	private String outputDirectory = AgentConstants.DEFAULT_OUTPUT_DIRECTORY.toString();

	@Default
	@JsonDeserialize(using = TimeDeserializer.class)
	private long collectPeriod = DEFAULT_COLLECT_PERIOD;

	@Default
	private int discoveryCycle = DEFAULT_DISCOVERY_CYCLE;

	@Default
	@JsonSetter(nulls = SKIP)
	private AlertingSystemConfig alertingSystemConfig = AlertingSystemConfig.builder().build();

	private boolean sequential;

	@Default
	private boolean enableSelfMonitoring = true;

	@Default
	private boolean logFileSourceDetails = false;

	private boolean resolveHostnameToFqdn;

	@JsonSetter(nulls = SKIP)
	private Set<String> monitorFilters;

	@Default
	@JsonSetter(nulls = SKIP)
	@JsonDeserialize(using = TimeDeserializer.class)
	private long jobTimeout = MetricsHubConstants.DEFAULT_JOB_TIMEOUT;

	@Default
	@JsonSetter(nulls = SKIP)
	@JsonDeserialize(using = TimeDeserializer.class)
	private long clockOffsetPeriod = MetricsHubConstants.DEFAULT_CLOCK_OFFSET_PERIOD;

	@Default
	@JsonSetter(nulls = SKIP)
	private OtelCollectorConfig otelCollector = OtelCollectorConfig.builder().build();

	/**
	 * The customer's metrics destinations by key, in their order: {@code otel:} under {@value #OTEL} when it is written,
	 * filled by {@link #setOtel(Map)}, and each top-level {@code otel/<id>:} block, with the keys of {@code otel:},
	 * filled by {@link #setOtherKey(String, JsonNode)}.
	 */
	@Default
	@JsonIgnore
	private Map<String, Map<String, String>> otelDestinations = new LinkedHashMap<>();

	@Default
	@JsonSetter(nulls = SKIP)
	@JsonDeserialize(using = AttributesDeserializer.class)
	private Map<String, String> attributes = new HashMap<>();

	@Default
	@JsonSetter(nulls = SKIP)
	private Map<String, Double> metrics = new HashMap<>();

	/**
	 * Replaced, never modified, by a configuration reload: other threads read it meanwhile.
	 */
	@Default
	@JsonSetter(nulls = SKIP)
	private volatile Map<String, ResourceConfig> resources = new HashMap<>();

	/**
	 * Replaced, never modified, by a configuration reload: other threads read it meanwhile.
	 */
	@Default
	@JsonSetter(nulls = SKIP)
	private volatile Map<String, ResourceGroupConfig> resourceGroups = new HashMap<>();

	@Default
	@JsonSetter(nulls = SKIP)
	private List<String> enrichments = new ArrayList<>();

	@Default
	@JsonSetter(nulls = SKIP)
	private String stateSetCompression = StateSetMetricCompression.SUPPRESS_ZEROS;

	@JsonSetter(nulls = SKIP)
	private String patchDirectory;

	@Default
	@JsonSetter(nulls = SKIP)
	@JsonProperty("web")
	private Map<String, String> webConfig = loadWebConfig();

	@Default
	@JsonSetter(nulls = SKIP)
	private CentralConfig central = CentralConfig.builder().build();

	/**
	 * Build a new empty instance
	 *
	 * @return {@link AgentConfig} object
	 */
	public static AgentConfig empty() {
		return AgentConfig.builder().build();
	}

	/**
	 * Takes {@code otel:}, kept in {@link #otelDestinations} as written. Never checked, unlike an {@code otel/<id>}
	 * block: an unknown protocol, a missing endpoint or a client that cannot be built still fall back, as before.
	 *
	 * @param otel the keys of {@code otel:}, or {@code null} when it holds none
	 */
	@JsonProperty(OTEL)
	public void setOtel(final Map<String, String> otel) {
		if (otel != null) {
			otelDestinations.put(OTEL, otel);
		}
	}

	/**
	 * Takes the top-level keys no field maps: an {@code otel/<id>} block is checked and kept in
	 * {@link #otelDestinations}, any other key is ignored, as before. Checked here, so that the validation of a single
	 * file reports it: the id, the block's shape, its keys and their values. Whether a block has an endpoint is checked
	 * when its destination is built, since a block may be split over several files.
	 *
	 * @param key   the top-level key
	 * @param value its value
	 * @throws IllegalArgumentException naming the block and the key when an {@code otel/<id>} block is refused
	 */
	@JsonAnySetter
	public void setOtherKey(final String key, final JsonNode value) {
		if (!key.startsWith(OTEL_DESTINATION_PREFIX)) {
			return;
		}
		if (!OTEL_DESTINATION_ID.matcher(key.substring(OTEL_DESTINATION_PREFIX.length())).matches()) {
			throw new IllegalArgumentException(
				"%s: the id after otel/ must be 1 to 64 letters, digits, '_' or '-', starting with a letter or a digit."
					.formatted(key)
			);
		}
		if (value == null || !value.isObject() || value.isEmpty()) {
			throw new IllegalArgumentException("%s must hold the keys of its destination.".formatted(key));
		}
		final Map<String, String> settings = new LinkedHashMap<>();
		value.properties()
			.forEach(entry -> settings.put(entry.getKey(), checkSetting(key, entry.getKey(), entry.getValue())));
		otelDestinations.put(key, settings);
	}

	/**
	 * @param block the {@code otel/<id>} key
	 * @param key   a key of the block
	 * @param value its value
	 * @return the value as text
	 * @throws IllegalArgumentException naming the block and the key when it is refused
	 */
	private static String checkSetting(final String block, final String key, final JsonNode value) {
		if (!OTEL_DESTINATION_KEYS.contains(key)) {
			throw new IllegalArgumentException(
				"%s.%s is not a key of a metrics destination. Known keys: %s.".formatted(
					block,
					key,
					String.join(", ", OTEL_DESTINATION_KEYS)
				)
			);
		}
		if (value == null || !value.isValueNode() || value.isNull()) {
			throw new IllegalArgumentException("%s.%s must be a value.".formatted(block, key));
		}
		// Already substituted by the caller, once: the startup and the web UI's validation of a file
		final String text = value.asText().trim();
		final boolean valid = switch (key) {
			case OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_PROTOCOL -> OTEL_DESTINATION_PROTOCOLS.contains(text);
			// http(s), or no scheme: the client prepends https://. Schemes ignore case.
			// Empty: whether the merged block needs one is checked once the files are merged
			case OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_ENDPOINT -> {
				final String lowerCase = text.toLowerCase(Locale.ROOT);
				yield text.isEmpty() ||
					((lowerCase.startsWith("http://") ||
						lowerCase.startsWith("https://") ||
						SCHEME_LESS_ENDPOINT.matcher(text).matches()) && isValidEndpoint(text));
			}
			// name=value pairs separated by commas, each name a valid header name: a pair without '=' or an empty one (",",
			// a trailing comma) is never dropped. Each name once, ignoring case: the HTTP client would join two values in
			// one header. Never a header of the transport itself. Empty: no headers
			case OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_HEADERS -> {
				final List<String> pairs = text.isEmpty()
					? List.of()
					: Arrays.stream(text.split(",", -1)).map(String::trim).toList();
				yield pairs.stream()
					.allMatch(
						pair -> pair.indexOf('=') > 0 &&
							HEADER_NAME.matcher(pair.substring(0, pair.indexOf('=')).trim()).matches() &&
							!TRANSPORT_HEADERS.contains(pair.substring(0, pair.indexOf('=')).trim().toLowerCase(Locale.ROOT)) &&
							HEADER_VALUE.matcher(pair.substring(pair.indexOf('=') + 1).trim()).matches()
					) &&
					pairs.stream()
						.map(pair -> pair.substring(0, pair.indexOf('=')).trim().toLowerCase(Locale.ROOT))
						.distinct()
						.count() == pairs.size();
			}
			case OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_TIMEOUT ->
				isAtLeastOne(() -> TimeDeserializer.interpretValueOf(text));
			case OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_POOL_SIZE -> isAtLeastOne(() -> Integer.parseInt(text));
			case OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_APPEND_RESOURCE_ATTRIBUTES ->
				"true".equals(text) || "false".equals(text);
			default -> true;
		};
		if (!valid) {
			// Never the value: it may hold a credential, or an environment variable's value the file does not show
			throw new IllegalArgumentException(
				OtelConfigConstants.OTEL_EXPORTER_OTLP_METRICS_HEADERS.equals(key)
					? "%s.%s: invalid value, expected name=value pairs separated by commas, each name once and none of Connection, Content-Length, Expect, Host or Upgrade."
						.formatted(block, key)
					: "%s.%s: invalid value.".formatted(block, key)
			);
		}
		return text;
	}

	/**
	 * @param parser parses a value
	 * @return whether it parses to at least 1
	 */
	private static boolean isAtLeastOne(final LongSupplier parser) {
		try {
			return parser.getAsLong() >= 1;
		} catch (RuntimeException e) {
			return false;
		}
	}

	/**
	 * @param endpoint an endpoint
	 * @return whether the client would send requests to it, as written: never with user information or a fragment,
	 *         which neither client sends, nor a percent-encoded host, an IPv6 zone ({@code [fe80::1%25eth0]}) included,
	 *         which neither client decodes before resolving it
	 */
	private static boolean isValidEndpoint(final String endpoint) {
		try {
			final URL url = AbstractOtelClient.toUrl(endpoint);
			return url.getUserInfo() == null && url.getRef() == null && !url.getHost().contains("%");
		} catch (IllegalStateException e) {
			return false;
		}
	}

	/**
	 * Load the web configuration from the application.yaml file.
	 *
	 * @return Map containing the web configuration properties.
	 */
	private static Map<String, String> loadWebConfig() {
		// Read the application.yaml file
		final var classPathResource = new ClassPathResource(APPLICATION_YAML_FILE_NAME);
		try {
			return JsonHelper.deserialize(OBJECT_MAPPER, classPathResource.getInputStream(), WebConfig.class).web();
		} catch (Exception e) {
			throw new IllegalStateException("Cannot read application.yaml file.", e);
		}
	}

	/**
	 * Record representing the web configuration section of the {@value APPLICATION_YAML_FILE_NAME}
	 */
	private record WebConfig(Map<String, String> web) {}
}
