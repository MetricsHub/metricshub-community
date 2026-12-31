package org.metricshub.it.job;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.InputStream;
import java.util.List;
import lombok.Data;
import lombok.NonNull;
import org.metricshub.engine.strategy.IStrategy;
import org.metricshub.engine.telemetry.Monitor;
import org.metricshub.engine.telemetry.TelemetryManager;

/**
 * Abstract implementation of an integration test job.<br>
 * This class provides common functionality for executing strategies and verifying expected telemetry data.
 */
@Data
public abstract class AbstractITJob implements ITJob {

	@NonNull
	protected final TelemetryManager telemetryManager;

	@Override
	public ITJob verifyExpected(final String expectedPath) throws Exception {
		stopServer();

		final List<String> differences;
		try (InputStream input = ITJobUtils.getItResourceAsInputStream(expectedPath)) {
			final List<Monitor> monitors = telemetryManager.getVo().getMonitors();
			differences = expectedPath.endsWith(".json")
				? ExpectedResult.verifyDump(input, monitors)
				: ExpectedResult.verify(input, monitors);
		}
		if (!differences.isEmpty()) {
			fail(expectedPath + ": " + differences.size() + " difference(s)\n" + String.join("\n", differences));
		}

		return this;
	}

	@Override
	public ITJob executeStrategies(final IStrategy... strategies) {
		assertTrue(isServerStarted(), () -> "Server not started.");

		for (IStrategy strategy : strategies) {
			telemetryManager.run(strategy);
		}

		return this;
	}
}
