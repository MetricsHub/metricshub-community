package org.metricshub.extension.emulation;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub Emulation Extension
 * ჻჻჻჻჻჻
 * Copyright (C) 2023 - 2026 MetricsHub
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

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.util.StringJoiner;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.metricshub.engine.common.exception.InvalidConfigurationException;
import org.metricshub.engine.configuration.IConfiguration;
import org.metricshub.engine.configuration.IProtocolScopedPropertyAccessor;
import org.metricshub.engine.deserialization.MultiValueDeserializer;
import org.metricshub.extension.emulation.command.LocalCommandEmulationConfig;
import org.metricshub.extension.emulation.command.SshEmulationConfig;
import org.metricshub.extension.emulation.http.HttpEmulationConfig;
import org.metricshub.extension.emulation.ipmi.IpmiEmulationConfig;
import org.metricshub.extension.emulation.jdbc.JdbcEmulationConfig;
import org.metricshub.extension.emulation.jmx.JmxEmulationConfig;
import org.metricshub.extension.emulation.snmp.SnmpEmulationConfig;
import org.metricshub.extension.emulation.wbem.WbemEmulationConfig;
import org.metricshub.extension.emulation.wmi.WmiEmulationConfig;
import org.metricshub.extension.http.HttpConfiguration;
import org.metricshub.extension.ipmi.IpmiConfiguration;
import org.metricshub.extension.jdbc.JdbcConfiguration;
import org.metricshub.extension.jmx.JmxConfiguration;
import org.metricshub.extension.localcommand.LocalCommandConfiguration;
import org.metricshub.extension.snmp.SnmpConfiguration;
import org.metricshub.extension.wbem.WbemConfiguration;
import org.metricshub.extension.wmi.WmiConfiguration;

/**
 * Configuration for the emulation protocol.
 *
 * <p>This marker configuration enables file-based protocol emulation for offline
 * testing and development.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class EmulationConfiguration implements IConfiguration, IProtocolScopedPropertyAccessor {

	@JsonDeserialize(using = MultiValueDeserializer.class)
	private String hostname;

	private HttpEmulationConfig http;

	private SnmpEmulationConfig snmp;

	private LocalCommandEmulationConfig localcommand;

	private SshEmulationConfig ssh;

	private WbemEmulationConfig wbem;

	private JdbcEmulationConfig jdbc;

	private IpmiEmulationConfig ipmi;

	private JmxEmulationConfig jmx;

	private WmiEmulationConfig wmi;

	@Override
	public void validateConfiguration(final String resourceKey) throws InvalidConfigurationException {
		// No specific validation needed for the emulation configuration
	}

	@Override
	public String toString() {
		final StringJoiner protocols = new StringJoiner(", ");
		if (http != null) {
			protocols.add("HTTP");
		}
		if (snmp != null) {
			protocols.add("SNMP");
		}
		if (localcommand != null) {
			protocols.add("LocalCommand");
		}
		if (ssh != null) {
			protocols.add("SSH");
		}
		if (wbem != null) {
			protocols.add("WBEM");
		}
		if (jdbc != null) {
			protocols.add("JDBC");
		}
		if (ipmi != null) {
			protocols.add("IPMI");
		}
		if (jmx != null) {
			protocols.add("JMX");
		}
		if (wmi != null) {
			protocols.add("WMI");
		}
		return "Emulation(" + (protocols.length() > 0 ? protocols : "none") + ")";
	}

	@Override
	public void setTimeout(final Long timeout) {
		// No timeout needed for emulation
	}

	@Override
	public IConfiguration copy() {
		return EmulationConfiguration.builder()
			.hostname(hostname)
			.http(http != null ? new HttpEmulationConfig((HttpConfiguration) http.copy(), http.getDirectory()) : null)
			.snmp(snmp != null ? new SnmpEmulationConfig((SnmpConfiguration) snmp.copy(), snmp.getDirectory()) : null)
			.localcommand(
				localcommand != null
					? new LocalCommandEmulationConfig(
						(LocalCommandConfiguration) localcommand.copy(),
						localcommand.getDirectory()
					)
					: null
			)
			.ssh(ssh != null ? new SshEmulationConfig(ssh.copy(), ssh.getDirectory()) : null)
			.wbem(wbem != null ? new WbemEmulationConfig((WbemConfiguration) wbem.copy(), wbem.getDirectory()) : null)
			.jdbc(jdbc != null ? new JdbcEmulationConfig((JdbcConfiguration) jdbc.copy(), jdbc.getDirectory()) : null)
			.ipmi(ipmi != null ? new IpmiEmulationConfig((IpmiConfiguration) ipmi.copy(), ipmi.getDirectory()) : null)
			.jmx(jmx != null ? new JmxEmulationConfig((JmxConfiguration) jmx.copy(), jmx.getDirectory()) : null)
			.wmi(wmi != null ? new WmiEmulationConfig((WmiConfiguration) wmi.copy(), wmi.getDirectory()) : null)
			.build();
	}

	/**
	 * Retrieves a configuration property without protocol context.
	 *
	 * <p>This method is intentionally unsupported for emulation because multiple protocol
	 * configurations can coexist in the same {@link EmulationConfiguration}. Callers must use
	 * {@link #getProperty(String, String)} to specify the target protocol.</p>
	 *
	 * @param property property name
	 * @return never returns; always throws
	 * @throws UnsupportedOperationException always, to enforce protocol-scoped access
	 */
	@Override
	public String getProperty(final String property) {
		throw new UnsupportedOperationException("Use getProperty with protocol parameter for EmulationConfiguration");
	}

	@Override
	public String getProperty(final String protocol, final String property) {
		if (protocol == null || protocol.isBlank() || property == null || property.isBlank()) {
			return null;
		}

		if ("hostname".equalsIgnoreCase(property)) {
			return getHostname();
		}

		switch (protocol.toLowerCase()) {
			case "http":
				return http != null ? http.getProperty(property) : null;
			case "snmp":
				return snmp != null ? snmp.getProperty(property) : null;
			case "localcommand":
				return localcommand != null ? localcommand.getProperty(property) : null;
			case "ssh":
				return ssh != null ? ssh.getProperty(property) : null;
			case "wbem":
				return wbem != null ? wbem.getProperty(property) : null;
			case "jdbc":
				return jdbc != null ? jdbc.getProperty(property) : null;
			case "ipmi":
				return ipmi != null ? ipmi.getProperty(property) : null;
			case "jmx":
				return jmx != null ? jmx.getProperty(property) : null;
			case "wmi":
				return wmi != null ? wmi.getProperty(property) : null;
			default:
				return null;
		}
	}

	/**
	 * An emulation replays recorded responses and never contacts the host, so its name is not resolved: an
	 * unresolvable name would otherwise block the detection until the DNS lookup fails.
	 *
	 * @return {@code false}
	 */
	@Override
	public boolean resolvesHostname() {
		return false;
	}

	@Override
	public boolean isCorrespondingProtocol(final String protocol) {
		if (protocol == null) {
			return false;
		}
		return EmulationExtension.EMULATED_PROTOCOLS.contains(protocol);
	}
}
