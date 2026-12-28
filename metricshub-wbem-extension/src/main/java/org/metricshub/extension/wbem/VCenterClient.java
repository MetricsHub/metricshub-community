package org.metricshub.extension.wbem;

/*-
 * ╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲╱╲
 * MetricsHub WBEM Extension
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

import com.vmware.vim25.HostServiceTicket;
import com.vmware.vim25.InvalidLogin;
import com.vmware.vim25.mo.Datacenter;
import com.vmware.vim25.mo.Folder;
import com.vmware.vim25.mo.HostSystem;
import com.vmware.vim25.mo.InventoryNavigator;
import com.vmware.vim25.mo.ManagedEntity;
import com.vmware.vim25.mo.ServiceInstance;
import java.net.InetAddress;
import java.net.URL;
import lombok.extern.slf4j.Slf4j;

/**
 * VCenterClient class for interacting with VMware vCenter server.
 */
@Slf4j
final class VCenterClient {

	private static final String ENTITY_HOST_SYSTEM = "HostSystem";
	private static final String ENTITY_DATA_CENTER = "Datacenter";

	/**
	 * Private constructor to prevent instantiation of this class
	 */
	private VCenterClient() {}

	/**
	 * Request an authentication certificate for the specified hostname from the specified
	 * VMware vCenter server. <p>
	 * The specified hostname must be registered in VMware vCenter so we can get an authentication
	 * "token" for it. <p>
	 * To get this token, we first need to authenticate against VMware vCenter (using the good old
	 * username and password mechanism). Then, we will be able to connect to the specified hostname
	 * VMware ESX just using this "token"
	 *
	 * @param vCenterName The hostname of IP address of the VMware vCenter system
	 * @param username Credentials to connect to VMware vCenter
	 * @param password Associated password
	 * @param hostname The hostname or IP address of the ESX host that we need an authentication token for
	 * @return The authentication token in the form of a String
	 * @throws InvalidLogin when the specified username/password is... well, invalid
	 * @throws Exception when anything else happens
	 */
	static String requestCertificate(
		final String vCenterName,
		final String username,
		final char[] password,
		final String hostname
	) throws InvalidLogin, Exception {
		ServiceInstance serviceInstance = null;

		try {
			// Connect to VCenter
			// Not URI.create(...).toURL(): the caller relies on the MalformedURLException of an invalid vCenter name
			@SuppressWarnings("deprecation")
			URL vCenterURL = new URL("https://" + vCenterName + "/sdk");
			log.debug("Connecting to {}...", vCenterURL);
			serviceInstance = new ServiceInstance(vCenterURL, username, new String(password), true);

			// Try to find the specified host in VCenter

			HostSystem hostSystem = getHostSystemManagedEntity(serviceInstance, hostname);

			if (hostSystem == null) {
				throw new Exception("Unable to find host " + hostname + " in VCenter " + vCenterName);
			} else {
				HostServiceTicket ticket = hostSystem.acquireCimServicesTicket();
				return ticket.getSessionId();
			}
		} finally {
			if (serviceInstance != null) {
				serviceInstance.getServerConnection().logout();
			}
		}
	}

	/**
	 * Retrieve in VCenter the managed entity that corresponds to the specified systemName
	 * @param serviceInstance VCenter service instance
	 * @param systemName The host name to be found in VCenter
	 * @return The HostSystem instance that matches with specified systemName. <p>null if not found.
	 * @throws Exception
	 */
	private static HostSystem getHostSystemManagedEntity(final ServiceInstance serviceInstance, final String systemName)
		throws Exception {
		// Declarations
		String entityName;
		String shortEntityName;
		ManagedEntity[] managedEntities;

		// Get the root folder (we'll search things from there)
		Folder rootFolder = serviceInstance.getRootFolder();
		if (rootFolder == null) {
			throw new Exception("Couldn't get the root folder");
		}

		// First pass: Search for all managed entities in the root folder
		// Try an exact match of the managed entity name with the specified hostname (case insensitive, of course)
		InventoryNavigator inventoryNavigator = new InventoryNavigator(rootFolder);
		managedEntities = inventoryNavigator.searchManagedEntities(ENTITY_HOST_SYSTEM);
		if (managedEntities != null) {
			// We did get a list of managed entities, let's parse them
			for (ManagedEntity managedEntity : managedEntities) {
				entityName = managedEntity.getName();
				if (systemName.equalsIgnoreCase(entityName)) {
					// Found it! Return immediately the corresponding HostSystem object
					return (HostSystem) managedEntity;
				}
			}

			// Second pass: try again, but compare with a "shortened" version of the hostname of the managed entities (i.e. what before the first dot)
			if (systemName.indexOf('.') == -1) {
				// Of course, we do this 2nd pass only if the specified system name doesn't have a dot, i.e. is a short name
				for (ManagedEntity managedEntity : managedEntities) {
					entityName = managedEntity.getName();
					int dotIndex = entityName.indexOf('.');
					if (dotIndex > 1) {
						shortEntityName = entityName.substring(0, dotIndex);
						if (systemName.equalsIgnoreCase(shortEntityName)) {
							// Found it! Return immediately the corresponding HostSystem object
							return (HostSystem) managedEntity;
						}
					}
				}
			}

			// We're here, which means that we did get a list of managed entities, but none of them match with the specified hostname
			if (log.isDebugEnabled()) {
				StringBuilder entityList = new StringBuilder();
				for (ManagedEntity managedEntity : managedEntities) {
					entityList.append(" - ").append(managedEntity.getName()).append("\n");
				}
				log.debug(
					"VCenterClient: Couldn't find host {} in the list of managed entities in VCenter {}:\n{}",
					systemName,
					serviceInstance.getServerConnection().getUrl().getHost(),
					entityList
				);
				log.debug("VCenterClient: Will now try with the IP address of {}", systemName);
			}
		}

		// Third pass: Try to find the host in another way, through the Datacenter entities
		managedEntities = inventoryNavigator.searchManagedEntities(ENTITY_DATA_CENTER);
		if (null == managedEntities || managedEntities.length == 0) {
			throw new Exception("No Datacenter-type managed entity");
		}

		// And we will try that using the IP address instead of the host name
		InetAddress[] hostIPaddresses;
		try {
			hostIPaddresses = InetAddress.getAllByName(systemName);
		} catch (Exception e) {
			throw new Exception("Couldn't resolve " + systemName + " into a valid IP address");
		}

		// Go through each datacenter
		for (ManagedEntity datacenterEntity : managedEntities) {
			// Go through each IP address of the specified system name
			for (InetAddress hostIPaddress : hostIPaddresses) {
				// Use the index to find the managed entity we want, by IP address
				ManagedEntity[] managedEntitiesInDatacenter = serviceInstance.getSearchIndex()
					.findAllByIp((Datacenter) datacenterEntity, hostIPaddress.getHostAddress(), false);

				// If we got something, return immediately the corresponding HostSystem instance, of the first match!
				if (managedEntitiesInDatacenter != null && managedEntitiesInDatacenter.length != 0) {
					return (HostSystem) managedEntitiesInDatacenter[0];
				}
			}
		}

		return null;
	}
}
