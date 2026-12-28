package org.metricshub.extension.wbem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.vmware.vim25.HostServiceTicket;
import com.vmware.vim25.mo.Datacenter;
import com.vmware.vim25.mo.Folder;
import com.vmware.vim25.mo.HostSystem;
import com.vmware.vim25.mo.InventoryNavigator;
import com.vmware.vim25.mo.ManagedEntity;
import com.vmware.vim25.mo.SearchIndex;
import com.vmware.vim25.mo.ServerConnection;
import com.vmware.vim25.mo.ServiceInstance;
import java.net.MalformedURLException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;

class VCenterClientTest {

	/**
	 * Builds an ESX host registered in vCenter, whose ticket is {@code "ticket-<name>"}.
	 *
	 * @param name The name of the host in vCenter
	 * @return A mocked host
	 */
	private static HostSystem host(final String name) throws Exception {
		final HostServiceTicket ticket = new HostServiceTicket();
		ticket.setSessionId("ticket-" + name);
		final HostSystem host = mock(HostSystem.class);
		when(host.getName()).thenReturn(name);
		when(host.acquireCimServicesTicket()).thenReturn(ticket);
		return host;
	}

	/**
	 * Requests a ticket from a mocked vCenter, and checks that the session is closed in all cases.
	 *
	 * @param hostname The requested host
	 * @param hostByIp The host that vCenter finds by IP address 192.0.2.1, or {@code null}
	 * @param hosts    The hosts registered in vCenter
	 * @return The ticket
	 */
	private static String request(final String hostname, final HostSystem hostByIp, final HostSystem... hosts)
		throws Exception {
		final ServerConnection connection = mock(ServerConnection.class);
		final SearchIndex searchIndex = mock(SearchIndex.class);
		if (hostByIp != null) {
			when(searchIndex.findAllByIp(any(), eq("192.0.2.1"), eq(false))).thenReturn(new ManagedEntity[] { hostByIp });
		}
		final Folder rootFolder = mock(Folder.class);
		final ManagedEntity[] datacenters = { mock(Datacenter.class) };
		try (MockedConstruction<ServiceInstance> services = mockConstruction(ServiceInstance.class, (service, context) -> {
			assertEquals(List.of("user", "password"), context.arguments().subList(1, 3));
			when(service.getRootFolder()).thenReturn(rootFolder);
			when(service.getServerConnection()).thenReturn(connection);
			when(service.getSearchIndex()).thenReturn(searchIndex);
		});
			MockedConstruction<InventoryNavigator> navigators = mockConstruction(
				InventoryNavigator.class,
				(navigator, context) -> {
					when(navigator.searchManagedEntities("HostSystem")).thenReturn(hosts);
					when(navigator.searchManagedEntities("Datacenter")).thenReturn(datacenters);
				}
			)
		) {
			return VCenterClient.requestCertificate("vcenter", "user", "password".toCharArray(), hostname);
		} finally {
			verify(connection).logout();
		}
	}

	@Test
	void testRequestCertificateFindsTheHost() throws Exception {
		final HostSystem esx1 = host("esx1.example.com");
		final HostSystem esx2 = host("ESX2.example.com");
		final HostSystem shortEsx2 = host("esx2");

		// Exact name, case insensitive
		assertEquals("ticket-ESX2.example.com", request("esx2.EXAMPLE.com", null, esx1, esx2));

		// A short name matches the first label of the registered name, but only when no name is an exact match
		assertEquals("ticket-ESX2.example.com", request("esx2", null, esx1, esx2));
		assertEquals("ticket-esx2", request("esx2", null, esx1, esx2, shortEsx2));

		// No such name: found by IP address
		assertEquals("ticket-esx1.example.com", request("192.0.2.1", esx1, esx1, esx2));
	}

	@Test
	void testRequestCertificateHostNotFound() throws Exception {
		final HostSystem esx1 = host("esx1.example.com");
		final Exception e = assertThrows(Exception.class, () -> request("192.0.2.1", null, esx1));
		assertEquals("Unable to find host 192.0.2.1 in VCenter vcenter", e.getMessage());
	}

	@Test
	void testRequestCertificateMalformedUrl() {
		// WbemRequestExecutor counts no request for a MalformedURLException
		assertThrows(
			MalformedURLException.class,
			() -> VCenterClient.requestCertificate("vcenter:port", "user", "password".toCharArray(), "esx1")
		);
	}
}
