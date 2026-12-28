package org.tanzu.sdlc.host.identity;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.tanzu.sdlc.broker.InstanceIdentity;

import static org.assertj.core.api.Assertions.assertThat;

class BrokerConfigurationTests {

	@Test
	void readsTheInstanceIdentityFromItsTwoFiles(@TempDir Path dir) throws Exception {
		KeyStore store = keyStore(dir.resolve("instance.p12"));
		Path cert = pem(dir.resolve("instance.crt"), "CERTIFICATE", store.getCertificate("instance").getEncoded());
		Path key = pem(dir.resolve("instance.key"), "PRIVATE KEY",
				store.getKey("instance", "changeit".toCharArray()).getEncoded());

		InstanceIdentity identity = BrokerConfiguration.instanceIdentity(cert, key);

		assertThat(identity.certificates()).singleElement().isEqualTo(store.getCertificate("instance"));
		assertThat(identity.privateKey()).isEqualTo(store.getKey("instance", "changeit".toCharArray()));
	}

	/** A self-signed certificate and its key, made by the JDK's keytool. */
	private static KeyStore keyStore(Path file) throws Exception {
		Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
				"-genkeypair", "-alias", "instance", "-keyalg", "RSA", "-dname", "CN=instance", "-storetype", "PKCS12",
				"-keystore", file.toString(), "-storepass", "changeit")
			.redirectErrorStream(true)
			.start();
		String output = new String(keytool.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		assertThat(keytool.waitFor()).as(output).isZero();
		return KeyStore.getInstance(file.toFile(), "changeit".toCharArray());
	}

	private static Path pem(Path file, String label, byte[] der) throws Exception {
		return Files.writeString(file, "-----BEGIN " + label + "-----\n"
				+ Base64.getMimeEncoder().encodeToString(der) + "\n-----END " + label + "-----\n");
	}

}
