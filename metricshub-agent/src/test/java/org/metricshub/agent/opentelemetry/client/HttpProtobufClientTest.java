package org.metricshub.agent.opentelemetry.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HttpProtobufClientTest {

	@Test
	void testTrustStoreHoldsEveryCertificateOfABundle(@TempDir final Path directory) throws Exception {
		final Path bundle = directory.resolve("bundle.crt");
		Files.writeString(
			bundle,
			Files.readString(Path.of("src/test/resources/security/otel.crt")) +
				"\n" +
				Files.readString(Path.of("src/test/resources/upgrade/test-repository.pem"))
		);

		assertEquals(2, HttpProtobufClient.trustStore(bundle.toString()).size());
	}

	@Test
	void testTrustStoreRefusesAFileWithoutCertificate(@TempDir final Path directory) throws Exception {
		final Path empty = Files.createFile(directory.resolve("empty.crt"));

		assertThrows(CertificateException.class, () -> HttpProtobufClient.trustStore(empty.toString()));
	}
}
