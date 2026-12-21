package org.metricshub.engine.telemetry;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Engine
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

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Builder.Default;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.NonNull;

/**
 * Represents properties related to a host, including information about IPMI, WMI, WBEM, and connector namespaces.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@EqualsAndHashCode
public class HostProperties {

	private boolean isLocalhost;

	@Default
	private Set<String> possibleWmiNamespaces = new TreeSet<>();

	@Default
	private Set<String> possibleWbemNamespaces = new TreeSet<>();

	private String vCenterTicket;
	private boolean osCommandExecutesLocally;
	private boolean osCommandExecutesRemotely;
	private boolean mustCheckSshStatus;

	/**
	 * The protocols whose credentials the last automatic detection had refused by a criterion that verifies them, while
	 * none accepted them and no connector of the host uses the protocol: the host-level
	 * <code>metricshub.host.up{protocol, check="authentication"}</code> of each is then 0. Replaced as a whole, never
	 * modified: the protocol checks read it from another thread.
	 */
	@Default
	private Set<String> credentialsRefusedProtocols = Set.of();

	/**
	 * The clock offset of the host, in seconds: its clock minus the one of the collector, null until measured.
	 */
	private Long clockOffset;

	/**
	 * When the clock offset was last measured, in milliseconds on the clock of the collector, null until then.
	 */
	private Long clockOffsetMeasuredAt;

	@Default
	private Map<String, ConnectorNamespace> connectorNamespaces = new ConcurrentHashMap<>();

	/**
	 * Converts a time on the clock of the collector to the clock of the host, with the clock offset of the host (none
	 * until measured).
	 *
	 * @param millis a time on the clock of the collector, in milliseconds since the epoch
	 * @return the same time on the clock of the host, in milliseconds since the epoch
	 */
	public long toHostTime(final long millis) {
		return clockOffset == null ? millis : millis + clockOffset * 1000;
	}

	/**
	 * Get the connector namespace defined for the given connector identifier
	 *
	 * @param connectorId the identifier of the connector namespace
	 * @return ConnectorNamespace instance
	 */
	public ConnectorNamespace getConnectorNamespace(@NonNull final String connectorId) {
		return connectorNamespaces.computeIfAbsent(connectorId, _ -> ConnectorNamespace.builder().build());
	}
}
