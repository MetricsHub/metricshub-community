package org.metricshub.engine.strategy.detection;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.metricshub.engine.connector.model.identity.criterion.HttpCriterion;

class CriterionTestResultTest {

	private static final String TOKEN = "0a1b2c3d-token";

	/**
	 * The answer of a login is a session token: it is hidden when the criterion that verifies the credentials passes, in
	 * the message too. A failure, or a criterion that verifies nothing, still shows its answer.
	 */
	@Test
	void testDisplayHidesTheAnswerOfAPassedAuthenticationCheck() {
		final String passedLogin = display(true, true);
		assertFalse(passedLogin.contains(TOKEN), passedLogin);
		assertTrue(passedLogin.contains(CriterionTestResult.HIDDEN_ANSWER), passedLogin);
		assertTrue(passedLogin.contains("- Path: /login"), passedLogin);

		assertTrue(display(true, false).contains(TOKEN));
		assertTrue(display(false, true).contains(TOKEN));
	}

	private static String display(final boolean authenticationCheck, final boolean success) {
		return CriterionTestResult.builder()
			.criterion(HttpCriterion.builder().type("http").path("/login").authenticationCheck(authenticationCheck).build())
			.success(success)
			.result(TOKEN)
			.message("HTTP test ended. Returned result: " + TOKEN)
			.build()
			.displayCriterionMessage();
	}
}
