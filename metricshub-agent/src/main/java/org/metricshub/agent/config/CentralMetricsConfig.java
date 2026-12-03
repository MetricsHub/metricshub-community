package org.metricshub.agent.config;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Agent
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
 * ╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱
 */

import static com.fasterxml.jackson.annotation.Nulls.SKIP;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.util.HashMap;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Builder.Default;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.metricshub.engine.deserialization.TimeDeserializer;

/**
 * The agent's MetricsHub Central metrics destination: once enrolled, the agent sends its metrics to Central itself,
 * over OTLP HTTP/Protobuf with its own token, to the metrics URL Central answered at the enrollment. Nothing needs to
 * be written for it; these settings only override or tune it, beside {@code central.opamp} and
 * {@code central.tunnel}.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class CentralMetricsConfig {

	/**
	 * Default timeout in seconds of one export request.
	 */
	public static final long DEFAULT_TIMEOUT = 10;

	/**
	 * Default number of exports that run in parallel.
	 */
	public static final int DEFAULT_POOL_SIZE = 20;

	/**
	 * Whether the agent sends its metrics to Central itself, which {@code central.enabled} and {@code central.auth}
	 * still have to allow. {@code false} lets the embedded OpenTelemetry Collector export them instead, with the token
	 * file; OpAMP and the tunnel are not affected.
	 */
	@Default
	private boolean enabled = true;

	/**
	 * A complete endpoint, which overrides the metrics URL of {@code security/bootstrap.json}: {@code https://}, or
	 * {@code http://} on a loopback address.
	 */
	@JsonSetter(nulls = SKIP)
	private String endpoint;

	/**
	 * Headers sent with each export, never {@code Authorization} (the agent's token). Values may be encrypted with the
	 * MetricsHub keystore.
	 */
	@Default
	@JsonSetter(nulls = SKIP)
	private Map<String, String> headers = new HashMap<>();

	/**
	 * A trusted certificate for this destination alone, overriding {@code central.certificateFile}.
	 */
	@JsonSetter(nulls = SKIP)
	private String certificateFile;

	/**
	 * Timeout in seconds of one export request, at least one second.
	 */
	@Default
	@JsonSetter(nulls = SKIP)
	@JsonDeserialize(using = TimeDeserializer.class)
	private long timeout = DEFAULT_TIMEOUT;

	/**
	 * How many exports run in parallel; {@code null} for {@value #DEFAULT_POOL_SIZE}.
	 */
	@JsonSetter(nulls = SKIP)
	private Integer poolSize;
}
