package org.metricshub.engine.connector.deserializer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import com.fasterxml.jackson.databind.exc.InvalidNullException;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import java.io.IOException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.metricshub.engine.connector.model.Connector;
import org.metricshub.engine.connector.model.common.DeviceKind;
import org.metricshub.engine.connector.model.identity.Detection;
import org.metricshub.engine.connector.model.identity.criterion.Criterion;
import org.metricshub.engine.connector.model.identity.criterion.SnmpGetCriterion;
import org.metricshub.engine.connector.model.identity.criterion.SnmpGetNextCriterion;

class DetectionDeserializerTest extends DeserializerTest {

	private static final String SUPERSEDES_ERROR_MSG = "The connector referenced by 'supersedes' cannot be empty.";

	@Override
	public String getResourcePath() {
		return "src/test/resources/test-files/connector/detection/";
	}

	/**
	 * Checks detection input properties
	 *
	 * @throws IOException
	 */
	@Test
	void testDeserializeDetectionValues() throws IOException {
		final Connector detection = getConnector("detection");

		// Initialization tests
		assertNotNull(detection);

		assertNotNull(detection.getConnectorIdentity().getDetection());

		// appliesTo
		final Detection expected = Detection.builder().appliesTo(Set.of(DeviceKind.values())).build();
		assertEquals(expected.getAppliesTo(), detection.getConnectorIdentity().getDetection().getAppliesTo());

		// disableAutoDetection
		assertEquals(true, detection.getConnectorIdentity().getDetection().isDisableAutoDetection());

		// onLastResort
		assertEquals(Set.of("enclosure"), detection.getConnectorIdentity().getDetection().getOnLastResort());

		// supersedes
		var expectedSupersedes = detection.getConnectorIdentity().getDetection().getSupersedes();
		assertTrue(expectedSupersedes instanceof HashSet, "supersedes are expected to be a HashSet.");
		assertEquals(new HashSet<>(List.of("Connector1", "Connector2")), expectedSupersedes);
	}

	@Test
	void testHealthChecks() throws IOException {
		final Connector connector = getConnector("healthChecks");
		final List<Criterion> healthChecks = connector.getConnectorIdentity().getHealthChecks();

		assertEquals(2, healthChecks.size());
		assertTrue(healthChecks.get(0) instanceof SnmpGetCriterion);
		assertEquals("1.3.6.1.4.1.795.10.1.1.3.1.2", ((SnmpGetCriterion) healthChecks.get(0)).getOid());
		assertTrue(healthChecks.get(1) instanceof SnmpGetNextCriterion);
		assertEquals("1.3.6.1.4.1.795.10.1.1.3.1.3", ((SnmpGetNextCriterion) healthChecks.get(1)).getOid());
	}

	@Test
	void testMissingHealthChecks() throws IOException {
		final Connector connector = getConnector("detection");

		assertNotNull(connector.getConnectorIdentity().getHealthChecks());
		assertTrue(connector.getConnectorIdentity().getHealthChecks().isEmpty());
	}

	@Test
	void testEmptyHealthChecks() throws IOException {
		final Connector connector = getConnector("healthChecksEmpty");

		assertNotNull(connector.getConnectorIdentity().getHealthChecks());
		assertTrue(connector.getConnectorIdentity().getHealthChecks().isEmpty());
	}

	@Test
	void testNullHealthChecks() throws IOException {
		final Connector connector = getConnector("healthChecksNull");

		assertNotNull(connector.getConnectorIdentity().getHealthChecks());
		assertTrue(connector.getConnectorIdentity().getHealthChecks().isEmpty());
	}

	/*
	 * appliesTo
	 */

	/**
	 * appliesTo: checks that an empty value is rejected
	 *
	 * @throws Exception
	 */
	@Test
	void testDeserializeAppliesToEmpty() throws Exception {
		try {
			getConnector("appliesToEmpty");
			fail(IO_EXCEPTION_MSG);
		} catch (Exception e) {
			final String message = "'' is not a supported device kind.";
			checkMessage(e, message);
		}
	}

	/**
	 * appliesTo: check a null value is rejected
	 *
	 * @throws Exception
	 */
	@Test
	void testDeserializeAppliesToNull() throws Exception {
		try {
			getConnector("appliesToNull");
			fail(INVALID_NULL_EXCEPTION_MSG);
		} catch (InvalidNullException e) {
			final String message = "Invalid `null` value encountered for property \"appliesTo\"";
			checkMessage(e, message);
		}
	}

	/**
	 * appliesTo: check an invalid value is rejected
	 *
	 * @throws Exception
	 */
	@Test
	void testDeserializeAppliesToInvalid() throws Exception {
		try {
			getConnector("appliesToInvalid");
			fail(IO_EXCEPTION_MSG);
		} catch (Exception e) {
			checkMessage(e, "'unknownValue' is not a supported device kind.");
		}
	}

	/**
	 * appliesTo: check a commented-out line is rejected
	 *
	 * @throws Exception
	 */
	@Test
	void testDeserializeAppliesToCommentedOut() throws IOException {
		try {
			getConnector("appliesToCommentedOut");
			fail(MISMATCHED_EXCEPTION_MSG);
		} catch (MismatchedInputException e) {
			final String message = "Missing required creator property 'appliesTo' (index 2)";
			checkMessage(e, message);
		}
	}

	/*
	 * connectionTypes
	 */

	/**
	 * connectionTypes: the obsolete property of older connectors is ignored, the connector still loads
	 *
	 * @throws IOException
	 */
	@Test
	void testDeserializeObsoleteConnectionTypes() throws IOException {
		final Connector connector = getConnector("connectionTypes");

		assertEquals(Set.of(DeviceKind.LINUX), connector.getConnectorIdentity().getDetection().getAppliesTo());
	}

	//
	// disableAutoDetection
	//

	/**
	 * disableAutoDetection: check that an empty value is defaulted to false
	 *
	 * @throws IOException
	 *
	 */
	@Test
	void testDeserializeDisableAutoDetectionEmpty() throws IOException {
		testDefaultDisableAutoDetection("disableAutoDetectionEmpty");
	}

	/**
	 * Check that the parsing of the given connector is defaulted to disableAutoDetection (false)
	 *
	 * @param connectorId
	 * @throws IOException
	 */
	private void testDefaultDisableAutoDetection(String connectorId) throws IOException {
		final Connector detection = getConnector(connectorId);

		assertEquals(false, detection.getConnectorIdentity().getDetection().isDisableAutoDetection());
	}

	/**
	 * disableAutoDetection: check that a null value is defaulted to false
	 *
	 * @throws IOException
	 *
	 */
	@Test
	void testDeserializeDisableAutoDetectionNull() throws IOException {
		testDefaultDisableAutoDetection("disableAutoDetectionNull");
	}

	/**
	 * disableAutoDetection: check that an commented-out value is defaulted to false
	 *
	 * @throws IOException
	 *
	 */
	@Test
	void testDeserializeDisableAutoDetectionCommentedOut() throws IOException {
		testDefaultDisableAutoDetection("disableAutoDetectionCommentedOut");
	}

	/**
	 * disableAutoDetection: check an invalid value is rejected
	 *
	 * @throws Exception
	 */
	@Test
	void testDeserializeDisableAutodetectionInvalid() throws Exception {
		try {
			getConnector("disableAutoDetectionInvalid");
			fail(INVALID_FORMAT_EXCEPTION_MSG);
		} catch (InvalidFormatException e) {
			final String message = "Cannot deserialize value of type `boolean` from String \"maybe\"";
			assertTrue(
				e.getMessage().contains(message),
				() -> "Expected exception should contain \"" +
					message +
					"\" but got the following error instead: " +
					e.getMessage()
			);
		}
	}

	//
	// supersedes
	//

	/**
	 * supersedes: check an empty value is rejected
	 *
	 * @throws Exception
	 */
	@Test
	void testDeserializeSupersedesEmpty() {
		try {
			getConnector("supersedesEmpty");
			fail(IO_EXCEPTION_MSG);
		} catch (Exception e) {
			String message = SUPERSEDES_ERROR_MSG;
			assertTrue(
				e.getMessage().contains(message),
				() -> "Expected exception should contain: " +
					message +
					" but got the following error instead: " +
					e.getMessage()
			);
		}
	}

	/**
	 * supersedes: check a null value is just ignored and returns an empty value
	 *
	 * @throws Exception
	 */
	@Test
	void testDeserializeSupersedesNull() throws IOException {
		final Connector detection = getConnector("supersedesNull");

		var supersedes = detection.getConnectorIdentity().getDetection().getSupersedes();

		assertTrue(supersedes instanceof HashSet, "supersedes are expected to be a HashSet.");
		assertEquals(Collections.emptySet(), supersedes);
	}

	/**
	 * supersedes: check a commented-out line is just ignored and returns an empty value
	 *
	 * @throws Exception
	 */
	@Test
	void testDeserializeSupersedesCommentedOut() throws IOException {
		final Connector detection = getConnector("supersedesCommentedOut");

		var supersedes = detection.getConnectorIdentity().getDetection().getSupersedes();

		assertTrue(supersedes instanceof HashSet, "supersedes are expected to be a HashSet.");
		assertEquals(Collections.emptySet(), supersedes);
	}

	/**
	 * supersedes: check a null value in a list is rejected
	 *
	 * @throws Exception
	 */
	@Test
	void testDeserializeSupersedesNullList() {
		try {
			getConnector("supersedesNullList");
			fail(IO_EXCEPTION_MSG);
		} catch (Exception e) {
			checkMessage(e, SUPERSEDES_ERROR_MSG);
		}
	}

	/**
	 * supersedes: check a empty value in a list is rejected
	 *
	 * @throws Exception
	 */
	@Test
	void testDeserializeSupersedesEmptyList() {
		try {
			getConnector("supersedesEmptyList");
			fail(IO_EXCEPTION_MSG);
		} catch (Exception e) {
			checkMessage(e, SUPERSEDES_ERROR_MSG);
		}
	}

	//
	// onLastResort
	//
	/**
	 * onLastResort: check a commented-out line is ignored and returns an empty set
	 *
	 * @throws IOException
	 *
	 */
	@Test
	void testDeserializeonLastResortCommentedOut() throws IOException {
		final Connector detection = getConnector("onLastResortCommentedOut");

		assertTrue(detection.getConnectorIdentity().getDetection().getOnLastResort().isEmpty());
	}

	/**
	 * onLastResort: check an empty value triggers an error
	 *
	 * @throws IOException
	 *
	 */
	@Test
	void testDeserializeonLastResortEmpty() throws IOException {
		try {
			getConnector("onLastResortEmpty");

			fail(IO_EXCEPTION_MSG);
		} catch (Exception e) {
			checkMessage(e, "The value referenced in the collection cannot be empty.");
		}
	}

	/**
	 * onLastResort: check a list of monitor types is read in its order
	 *
	 * @throws IOException
	 *
	 */
	@Test
	void testDeserializeOnLastResortList() throws IOException {
		final Connector detection = getConnector("onLastResortList");

		assertEquals(
			List.of("network", "enclosure"),
			List.copyOf(detection.getConnectorIdentity().getDetection().getOnLastResort())
		);

		// A comma-separated value too
		assertEquals(
			List.of("network", "enclosure"),
			List.copyOf(getConnector("onLastResortCommaList").getConnectorIdentity().getDetection().getOnLastResort())
		);
	}

	/**
	 * onLastResort: check a null value returns an empty set
	 *
	 * @throws IOException
	 *
	 */
	@Test
	void testDeserializeonLastResortNull() throws IOException {
		final Connector detection = getConnector("onLastResortNull");

		assertTrue(detection.getConnectorIdentity().getDetection().getOnLastResort().isEmpty());
	}
}
