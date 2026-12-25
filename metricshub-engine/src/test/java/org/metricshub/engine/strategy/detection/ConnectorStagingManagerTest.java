package org.metricshub.engine.strategy.detection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.metricshub.engine.constants.Constants.LOCALHOST;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.configuration.AdditionalConnector;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.ConnectorStore;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.ConnectorIdentity;
import org.metricshub.engine.connector.model.identity.Detection;
import org.metricshub.engine.strategy.detection.ConnectorStagingManager.StagedConnectorIdentifiers;

class ConnectorStagingManagerTest {

	@Test
	void testStagingUseCase1() {
		// We force connector1
		final Set<String> connectorsConfig = Set.of("+connector1");

		final Connector connector1 = Connector.builder().connectorIdentity(ConnectorIdentity.builder().build()).build();

		final Connector connector2 = Connector.builder().connectorIdentity(ConnectorIdentity.builder().build()).build();

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(Map.of("connector1", connector1, "connector2", connector2));

		final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager(LOCALHOST);

		final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
			connectorStore,
			connectorsConfig
		);
		assertEquals(Collections.emptySet(), stagedConnectorIdentifiers.getAutoDetectionConnectorIds());
		assertEquals(Set.of("connector1"), stagedConnectorIdentifiers.getForcedConnectorIds());
		assertTrue(stagedConnectorIdentifiers.isForcedStaging());
		assertFalse(stagedConnectorIdentifiers.isAutoDetectionStaged());
	}

	@Test
	void testStagingUseCase2() {
		// We force connector1
		// We stage hardware connectors for the automatic detection
		final Set<String> connectorsConfig = Set.of("+connector1", "#hardware");

		final Connector connector1 = Connector.builder().connectorIdentity(ConnectorIdentity.builder().build()).build();

		final Connector hardwareConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware")).build())
					.build()
			)
			.build();

		final Connector storageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("storage")).build())
					.build()
			)
			.build();

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(
			Map.of("connector1", connector1, "hardwareConnector", hardwareConnector, "storageConnector", storageConnector)
		);

		final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager(LOCALHOST);

		final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
			connectorStore,
			connectorsConfig
		);
		assertEquals(Set.of("hardwareConnector"), stagedConnectorIdentifiers.getAutoDetectionConnectorIds());
		assertEquals(Set.of("connector1"), stagedConnectorIdentifiers.getForcedConnectorIds());
		assertTrue(stagedConnectorIdentifiers.isForcedStaging());
		assertTrue(stagedConnectorIdentifiers.isAutoDetectionStaged());
	}

	@Test
	void testStagingUseCase3() {
		// We force connector1
		// We exclude storageConnector1 from the automatic detection
		// We stage storage connectors for the automatic detection
		final Set<String> connectorsConfig = Set.of("+connector1", "!storageConnector1", "#storage");

		final Connector connector1 = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().compiledFilename("connector1").build())
			.build();

		final Connector storageConnector1 = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("storage")).build())
					.build()
			)
			.build();

		final Connector storageConnector2 = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("storage")).build())
					.build()
			)
			.build();

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(
			Map.of("connector1", connector1, "storageConnector1", storageConnector1, "storageConnector2", storageConnector2)
		);

		final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager(LOCALHOST);

		final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
			connectorStore,
			connectorsConfig
		);
		assertEquals(Set.of("storageConnector2"), stagedConnectorIdentifiers.getAutoDetectionConnectorIds());
		assertEquals(Set.of("connector1"), stagedConnectorIdentifiers.getForcedConnectorIds());
		assertTrue(stagedConnectorIdentifiers.isForcedStaging());
		assertTrue(stagedConnectorIdentifiers.isAutoDetectionStaged());
	}

	@Test
	void testStagingUseCase4() {
		// We select connector1 to be executed by the automatic detection
		// We exclude storage connectors from the automatic detection
		// We stage hardware connectors for the automatic detection
		final Set<String> connectorsConfig = Set.of("connector1", "!#storage", "#hardware");

		final Connector connector1 = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().compiledFilename("connector1").build())
			.build();

		final Connector hardwareConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware")).build())
					.build()
			)
			.build();

		final Connector storageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("storage")).build())
					.build()
			)
			.build();

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(
			Map.of("connector1", connector1, "hardwareConnector", hardwareConnector, "storageConnector", storageConnector)
		);

		final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager(LOCALHOST);

		final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
			connectorStore,
			connectorsConfig
		);
		assertEquals(Set.of("connector1", "hardwareConnector"), stagedConnectorIdentifiers.getAutoDetectionConnectorIds());
		assertEquals(Collections.emptySet(), stagedConnectorIdentifiers.getForcedConnectorIds());
		assertFalse(stagedConnectorIdentifiers.isForcedStaging());
		assertTrue(stagedConnectorIdentifiers.isAutoDetectionStaged());
	}

	@Test
	void testStagingUseCase5() {
		// We select connector1 to be executed by the automatic detection
		// We exclude storage connectors from the automatic detection
		// We stage hardware connectors for the automatic detection
		// The hardwareAndStorageConnector will be excluded
		final Set<String> connectorsConfig = Set.of("connector1", "#hardware", "!#storage");

		final Connector connector1 = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().compiledFilename("connector1").build())
			.build();

		final Connector hardwareConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware")).build())
					.build()
			)
			.build();

		final Connector hardwareAndStorageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(
						Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware", "storage")).build()
					)
					.build()
			)
			.build();

		final Connector storageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("storage")).build())
					.build()
			)
			.build();

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(
			Map.of(
				"connector1",
				connector1,
				"hardwareConnector",
				hardwareConnector,
				"hardwareAndStorageConnector",
				hardwareAndStorageConnector,
				"storageConnector",
				storageConnector
			)
		);

		final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager();

		final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
			connectorStore,
			connectorsConfig
		);
		assertEquals(Set.of("connector1", "hardwareConnector"), stagedConnectorIdentifiers.getAutoDetectionConnectorIds());
		assertEquals(Collections.emptySet(), stagedConnectorIdentifiers.getForcedConnectorIds());
		assertFalse(stagedConnectorIdentifiers.isForcedStaging());
		assertTrue(stagedConnectorIdentifiers.isAutoDetectionStaged());
	}

	@Test
	void testStagingUseCase6() {
		// We select connector1 to be executed by the automatic detection
		// We stage storage connectors for the automatic detection
		// We stage hardware connectors for the automatic detection
		final Set<String> connectorsConfig = Set.of("connector1", "#hardware", "#storage");

		final Connector connector1 = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().compiledFilename("connector1").build())
			.build();

		final Connector hardwareConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware")).build())
					.build()
			)
			.build();

		final Connector hardwareAndStorageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(
						Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware", "storage")).build()
					)
					.build()
			)
			.build();

		final Connector storageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("storage")).build())
					.build()
			)
			.build();

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(
			Map.of(
				"connector1",
				connector1,
				"hardwareConnector",
				hardwareConnector,
				"hardwareAndStorageConnector",
				hardwareAndStorageConnector,
				"storageConnector",
				storageConnector
			)
		);

		final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager(LOCALHOST);

		final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
			connectorStore,
			connectorsConfig
		);
		assertEquals(
			Set.of("connector1", "hardwareConnector", "hardwareAndStorageConnector", "storageConnector"),
			stagedConnectorIdentifiers.getAutoDetectionConnectorIds()
		);
		assertEquals(Collections.emptySet(), stagedConnectorIdentifiers.getForcedConnectorIds());
		assertFalse(stagedConnectorIdentifiers.isForcedStaging());
		assertTrue(stagedConnectorIdentifiers.isAutoDetectionStaged());
	}

	@Test
	void testStagingUseCase7() {
		// We stage all the connectors except the storage ones
		final Set<String> connectorsConfig = Set.of("!#storage");

		final Connector connector1 = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().compiledFilename("connector1").build())
			.build();

		final Connector hardwareConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware")).build())
					.build()
			)
			.build();

		final Connector hardwareAndStorageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(
						Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware", "storage")).build()
					)
					.build()
			)
			.build();

		final Connector storageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("storage")).build())
					.build()
			)
			.build();

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(
			Map.of(
				"connector1",
				connector1,
				"hardwareConnector",
				hardwareConnector,
				"hardwareAndStorageConnector",
				hardwareAndStorageConnector,
				"storageConnector",
				storageConnector
			)
		);

		final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager(LOCALHOST);

		final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
			connectorStore,
			connectorsConfig
		);
		assertEquals(Set.of("connector1", "hardwareConnector"), stagedConnectorIdentifiers.getAutoDetectionConnectorIds());
		assertEquals(Collections.emptySet(), stagedConnectorIdentifiers.getForcedConnectorIds());
		assertFalse(stagedConnectorIdentifiers.isForcedStaging());
		assertTrue(stagedConnectorIdentifiers.isAutoDetectionStaged());
	}

	@Test
	void testStagingUseCase8() {
		// We select connector1 to be executed by the automatic detection
		// We select unknownConnector to be executed by the automatic detection but
		// it will be discarded as it doesn't belong to the connector store
		final Set<String> connectorsConfig = Set.of("connector1", "unknownConnector");

		final Connector connector1 = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().compiledFilename("connector1").build())
			.build();

		final Connector hardwareConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware")).build())
					.build()
			)
			.build();

		final Connector hardwareAndStorageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(
						Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware", "storage")).build()
					)
					.build()
			)
			.build();

		final Connector storageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("storage")).build())
					.build()
			)
			.build();

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(
			Map.of(
				"connector1",
				connector1,
				"hardwareConnector",
				hardwareConnector,
				"hardwareAndStorageConnector",
				hardwareAndStorageConnector,
				"storageConnector",
				storageConnector
			)
		);

		{
			final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager(LOCALHOST);

			final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
				connectorStore,
				connectorsConfig
			);
			assertEquals(Set.of("connector1"), stagedConnectorIdentifiers.getAutoDetectionConnectorIds());
			assertEquals(Collections.emptySet(), stagedConnectorIdentifiers.getForcedConnectorIds());
			assertFalse(stagedConnectorIdentifiers.isForcedStaging());
			assertTrue(stagedConnectorIdentifiers.isAutoDetectionStaged());
		}
		{
			// Make sure the same result is produced using the default constructor
			final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager();

			final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
				connectorStore,
				connectorsConfig
			);
			assertEquals(Set.of("connector1"), stagedConnectorIdentifiers.getAutoDetectionConnectorIds());
			assertEquals(Collections.emptySet(), stagedConnectorIdentifiers.getForcedConnectorIds());
			assertFalse(stagedConnectorIdentifiers.isForcedStaging());
			assertTrue(stagedConnectorIdentifiers.isAutoDetectionStaged());
		}
	}

	@Test
	void testStagingUseCase9() {
		// We don't configure connector directives
		// The staging manager will stage all the connectors
		final Set<String> connectorsConfig = Collections.emptySet();

		final Connector connector1 = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().compiledFilename("connector1").build())
			.build();

		final Connector hardwareConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware")).build())
					.build()
			)
			.build();

		final Connector hardwareAndStorageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(
						Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware", "storage")).build()
					)
					.build()
			)
			.build();

		final Connector storageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("storage")).build())
					.build()
			)
			.build();

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(
			Map.of(
				"connector1",
				connector1,
				"hardwareConnector",
				hardwareConnector,
				"hardwareAndStorageConnector",
				hardwareAndStorageConnector,
				"storageConnector",
				storageConnector
			)
		);

		final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager(LOCALHOST);

		final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
			connectorStore,
			connectorsConfig
		);
		assertEquals(
			Set.of("connector1", "hardwareAndStorageConnector", "hardwareConnector", "storageConnector"),
			stagedConnectorIdentifiers.getAutoDetectionConnectorIds()
		);
		assertEquals(Collections.emptySet(), stagedConnectorIdentifiers.getForcedConnectorIds());
		assertFalse(stagedConnectorIdentifiers.isForcedStaging());
		assertTrue(stagedConnectorIdentifiers.isAutoDetectionStaged());
	}

	@Test
	void testStagingUseCase10() {
		// We don't configure connector directives
		// The staging manager will stage all the connectors
		final Set<String> connectorsConfig = null;

		final Connector connector1 = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().compiledFilename("connector1").build())
			.build();

		final Connector hardwareConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware")).build())
					.build()
			)
			.build();

		final Connector hardwareAndStorageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(
						Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware", "storage")).build()
					)
					.build()
			)
			.build();

		final Connector storageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("storage")).build())
					.build()
			)
			.build();

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(
			Map.of(
				"connector1",
				connector1,
				"hardwareConnector",
				hardwareConnector,
				"hardwareAndStorageConnector",
				hardwareAndStorageConnector,
				"storageConnector",
				storageConnector
			)
		);

		{
			final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager(LOCALHOST);

			final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
				connectorStore,
				connectorsConfig
			);
			assertEquals(
				Set.of("connector1", "hardwareAndStorageConnector", "hardwareConnector", "storageConnector"),
				stagedConnectorIdentifiers.getAutoDetectionConnectorIds()
			);
			assertEquals(Collections.emptySet(), stagedConnectorIdentifiers.getForcedConnectorIds());
			assertFalse(stagedConnectorIdentifiers.isForcedStaging());
			assertTrue(stagedConnectorIdentifiers.isAutoDetectionStaged());
		}
		{
			// Make sure the same result is reported using the default constructor
			final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager();

			final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
				connectorStore,
				connectorsConfig
			);
			assertEquals(
				Set.of("connector1", "hardwareAndStorageConnector", "hardwareConnector", "storageConnector"),
				stagedConnectorIdentifiers.getAutoDetectionConnectorIds()
			);
			assertEquals(Collections.emptySet(), stagedConnectorIdentifiers.getForcedConnectorIds());
			assertFalse(stagedConnectorIdentifiers.isForcedStaging());
			assertTrue(stagedConnectorIdentifiers.isAutoDetectionStaged());
		}
	}

	@Test
	void testStagingUseCase11() {
		// We stage all the connectors except hardwareAndStorageConnector
		final Set<String> connectorsConfig = Set.of("!hardwareAndStorageConnector");

		final Connector connector1 = Connector.builder()
			.connectorIdentity(ConnectorIdentity.builder().compiledFilename("connector1").build())
			.build();

		final Connector hardwareConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware")).build())
					.build()
			)
			.build();

		final Connector hardwareAndStorageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(
						Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("hardware", "storage")).build()
					)
					.build()
			)
			.build();

		final Connector storageConnector = Connector.builder()
			.connectorIdentity(
				ConnectorIdentity.builder()
					.detection(Detection.builder().appliesTo(Set.of(DeviceKind.LINUX)).tags(Set.of("storage")).build())
					.build()
			)
			.build();

		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(
			Map.of(
				"connector1",
				connector1,
				"hardwareConnector",
				hardwareConnector,
				"hardwareAndStorageConnector",
				hardwareAndStorageConnector,
				"storageConnector",
				storageConnector
			)
		);

		final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager(LOCALHOST);

		final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
			connectorStore,
			connectorsConfig
		);
		assertEquals(
			Set.of("connector1", "hardwareConnector", "storageConnector"),
			stagedConnectorIdentifiers.getAutoDetectionConnectorIds()
		);
		assertEquals(Collections.emptySet(), stagedConnectorIdentifiers.getForcedConnectorIds());
		assertFalse(stagedConnectorIdentifiers.isForcedStaging());
		assertTrue(stagedConnectorIdentifiers.isAutoDetectionStaged());
	}

	@Test
	void testStagingEdgeCases() {
		final Set<String> connectorsConfig = Set.of("+connector1");
		{
			// No connector store at all
			final ConnectorStore connectorStore = null;
			ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager();

			assertThrows(IllegalArgumentException.class, () -> {
				connectorStagingManager.stage(connectorStore, connectorsConfig);
			});
		}
		{
			// Null connector store
			final ConnectorStore connectorStore = new ConnectorStore();
			connectorStore.setStore(null);
			final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager(LOCALHOST);

			final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
				connectorStore,
				connectorsConfig
			);

			assertEquals(Collections.emptySet(), stagedConnectorIdentifiers.getAutoDetectionConnectorIds());
			assertEquals(Collections.emptySet(), stagedConnectorIdentifiers.getForcedConnectorIds());
			assertFalse(stagedConnectorIdentifiers.isForcedStaging());
			assertFalse(stagedConnectorIdentifiers.isAutoDetectionStaged());
		}
		{
			// Empty connector store
			final ConnectorStore connectorStore = new ConnectorStore();
			connectorStore.setStore(Collections.emptyMap());
			final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager();

			final StagedConnectorIdentifiers stagedConnectorIdentifiers = connectorStagingManager.stage(
				connectorStore,
				connectorsConfig
			);

			assertEquals(Collections.emptySet(), stagedConnectorIdentifiers.getAutoDetectionConnectorIds());
			assertEquals(Collections.emptySet(), stagedConnectorIdentifiers.getForcedConnectorIds());
			assertFalse(stagedConnectorIdentifiers.isForcedStaging());
			assertFalse(stagedConnectorIdentifiers.isAutoDetectionStaged());
		}
	}

	/**
	 * Builds a store of connectors: IpmiTool is tagged hardware, the others system.
	 *
	 * @return The connector store
	 */
	private static ConnectorStore additionalConnectorsStore() {
		final Map<String, Connector> store = new HashMap<>();
		for (final String id : List.of("Linux", "LogFiles", "lfTest", "vLLM", "Q", "q1", "Y", "IpmiTool")) {
			store.put(
				id,
				Connector.builder()
					.connectorIdentity(
						ConnectorIdentity.builder()
							.detection(
								Detection.builder()
									.appliesTo(Set.of(DeviceKind.LINUX))
									.tags(Set.of("IpmiTool".equals(id) ? "hardware" : "system"))
									.build()
							)
							.build()
					)
					.build()
			);
		}
		final ConnectorStore connectorStore = new ConnectorStore();
		connectorStore.setStore(store);
		return connectorStore;
	}

	/**
	 * Gives the identifiers of the store, without those specified.
	 *
	 * @param connectorStore The connector store
	 * @param removed        The identifiers to remove
	 * @return The other identifiers
	 */
	private static Set<String> storeWithout(final ConnectorStore connectorStore, final String... removed) {
		final Set<String> ids = new HashSet<>(connectorStore.getStore().keySet());
		List.of(removed).forEach(ids::remove);
		return ids;
	}

	@Test
	void testStagingAdditionalConnectorsWithoutDirectives() {
		final ConnectorStore connectorStore = additionalConnectorsStore();
		final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager(LOCALHOST);

		// A forced instance of LogFiles: the whole store is detected, except that instance and the LogFiles it replaces
		final Map<String, AdditionalConnector> lfTest = Map.of(
			"lfTest",
			AdditionalConnector.builder().uses("LogFiles").build()
		);
		for (final Set<String> directives : Arrays.asList(null, Set.<String>of())) {
			final StagedConnectorIdentifiers staged = connectorStagingManager.stage(connectorStore, directives, lfTest);
			assertEquals(storeWithout(connectorStore, "lfTest", "LogFiles"), staged.getAutoDetectionConnectorIds());
			assertEquals(Set.of("lfTest"), staged.getForcedConnectorIds());
		}

		// An instance configured under the identifier it uses replaces nothing else
		final StagedConnectorIdentifiers vllm = connectorStagingManager.stage(
			connectorStore,
			Set.of(),
			Map.of("vLLM", AdditionalConnector.builder().uses("vLLM").build())
		);
		assertEquals(storeWithout(connectorStore, "vLLM"), vllm.getAutoDetectionConnectorIds());
		assertEquals(Set.of("vLLM"), vllm.getForcedConnectorIds());

		// Not forced: the instance is detected, instead of the connector it uses
		final StagedConnectorIdentifiers q1 = connectorStagingManager.stage(
			connectorStore,
			Set.of(),
			Map.of("q1", AdditionalConnector.builder().uses("Q").force(false).build())
		);
		assertEquals(storeWithout(connectorStore, "Q"), q1.getAutoDetectionConnectorIds());
		assertEquals(Set.of(), q1.getForcedConnectorIds());

		// The connector used is itself configured: it stays
		final StagedConnectorIdentifiers qAndQ1 = connectorStagingManager.stage(
			connectorStore,
			Set.of(),
			Map.of(
				"Q",
				AdditionalConnector.builder().uses("Q").force(false).build(),
				"q1",
				AdditionalConnector.builder().uses("Q").build()
			)
		);
		assertEquals(storeWithout(connectorStore, "q1"), qAndQ1.getAutoDetectionConnectorIds());
		assertEquals(Set.of("q1"), qAndQ1.getForcedConnectorIds());
	}

	@Test
	void testStagingAdditionalConnectorsWithDirectives() {
		final ConnectorStore connectorStore = additionalConnectorsStore();
		final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager(LOCALHOST);
		final Map<String, AdditionalConnector> lfTest = Map.of(
			"lfTest",
			AdditionalConnector.builder().uses("LogFiles").build()
		);
		final Map<String, AdditionalConnector> q1 = Map.of(
			"q1",
			AdditionalConnector.builder().uses("Q").force(false).build()
		);

		// +Linux keeps meaning Linux only, with the additional connectors
		final StagedConnectorIdentifiers linux = connectorStagingManager.stage(connectorStore, Set.of("+Linux"), lfTest);
		assertEquals(Set.of(), linux.getAutoDetectionConnectorIds());
		assertEquals(Set.of("Linux", "lfTest"), linux.getForcedConnectorIds());

		// An exclusion keeps the rest of the store, and the connector an instance uses
		final StagedConnectorIdentifiers notY = connectorStagingManager.stage(connectorStore, Set.of("!Y"), q1);
		assertEquals(storeWithout(connectorStore, "Y"), notY.getAutoDetectionConnectorIds());
		assertEquals(Set.of(), notY.getForcedConnectorIds());

		// A tag: as the directive +lfTest
		final StagedConnectorIdentifiers hardware = connectorStagingManager.stage(
			connectorStore,
			Set.of("#hardware"),
			lfTest
		);
		assertEquals(connectorStagingManager.stage(connectorStore, Set.of("#hardware", "+lfTest")), hardware);
		assertEquals(Set.of("IpmiTool"), hardware.getAutoDetectionConnectorIds());

		// A directive forcing an instance that is not forced wins
		final StagedConnectorIdentifiers forcedQ1 = connectorStagingManager.stage(connectorStore, Set.of("+q1"), q1);
		assertEquals(Set.of(), forcedQ1.getAutoDetectionConnectorIds());
		assertEquals(Set.of("q1"), forcedQ1.getForcedConnectorIds());
	}

	@Test
	void testStagingAdditionalConnectorsWithExclusions() {
		final ConnectorStore connectorStore = additionalConnectorsStore();
		final ConnectorStagingManager connectorStagingManager = new ConnectorStagingManager(LOCALHOST);
		final Map<String, AdditionalConnector> detected = Map.of(
			"q1",
			AdditionalConnector.builder().uses("Q").force(false).build(),
			"IpmiTool",
			AdditionalConnector.builder().uses("IpmiTool").force(false).build()
		);

		// An instance that is not forced is excluded by its identifier, whatever the case
		final StagedConnectorIdentifiers notQ1 = connectorStagingManager.stage(connectorStore, Set.of("!Q1"), detected);
		assertEquals(storeWithout(connectorStore, "q1"), notQ1.getAutoDetectionConnectorIds());
		assertEquals(Set.of(), notQ1.getForcedConnectorIds());

		// ... and by its tag, also next to a connector to detect
		final StagedConnectorIdentifiers notHardware = connectorStagingManager.stage(
			connectorStore,
			Set.of("Linux", "!#hardware"),
			detected
		);
		assertEquals(Set.of("Linux", "q1"), notHardware.getAutoDetectionConnectorIds());
		assertEquals(Set.of(), notHardware.getForcedConnectorIds());

		// Excluding the connector it uses excludes the default instance only
		final StagedConnectorIdentifiers notQ = connectorStagingManager.stage(connectorStore, Set.of("!Q"), detected);
		assertEquals(storeWithout(connectorStore, "Q"), notQ.getAutoDetectionConnectorIds());

		// A forced instance overrides the exclusions
		final StagedConnectorIdentifiers forced = connectorStagingManager.stage(
			connectorStore,
			Set.of("!q1", "!#hardware"),
			Map.of(
				"q1",
				AdditionalConnector.builder().uses("Q").build(),
				"IpmiTool",
				AdditionalConnector.builder().uses("IpmiTool").build()
			)
		);
		assertEquals(Set.of("q1", "IpmiTool"), forced.getForcedConnectorIds());
		assertEquals(storeWithout(connectorStore, "q1", "IpmiTool"), forced.getAutoDetectionConnectorIds());
	}
}
