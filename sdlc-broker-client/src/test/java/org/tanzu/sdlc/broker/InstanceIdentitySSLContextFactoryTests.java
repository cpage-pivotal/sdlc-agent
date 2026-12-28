package org.tanzu.sdlc.broker;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class InstanceIdentitySSLContextFactoryTests {

	private static final char[] PASSWORD = "changeit".toCharArray();

	@TempDir
	Path dir;

	@Test
	void aCertificateWithItsKeyMakesAContext() throws Exception {
		Identity identity = identity("one");

		assertThat(InstanceIdentitySSLContextFactory.create(identity.cert(), identity.key())).isNotNull();
	}

	/** What a rotation leaves for a moment: the new certificate, and the old key. */
	@Test
	void aCertificateWithAnotherKeyIsRefused() throws Exception {
		Identity before = identity("before");
		Identity after = identity("after");

		assertThatIllegalStateException()
			.isThrownBy(() -> InstanceIdentitySSLContextFactory.create(after.cert(), before.key()))
			.withStackTraceContaining("not the certificate's");
	}

	@Test
	void anUnfinishedKeyIsRefused() throws Exception {
		Identity identity = identity("one");
		Files.writeString(identity.key(), "");

		assertThatIllegalStateException()
			.isThrownBy(() -> InstanceIdentitySSLContextFactory.create(identity.cert(), identity.key()));
	}

	/** A self-signed certificate and its key, made by the JDK's keytool, as PEM files. */
	private Identity identity(String name) throws Exception {
		Path store = this.dir.resolve(name + ".p12");
		Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
				"-genkeypair", "-alias", name, "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=" + name,
				"-storetype", "PKCS12", "-keystore", store.toString(), "-storepass", new String(PASSWORD))
			.redirectErrorStream(true)
			.start();
		String output = new String(keytool.getInputStream().readAllBytes());
		assertThat(keytool.waitFor()).as(output).isZero();
		KeyStore keyStore = KeyStore.getInstance(store.toFile(), PASSWORD);
		return new Identity(
				pem(name + ".crt", "CERTIFICATE", keyStore.getCertificate(name).getEncoded()),
				pem(name + ".key", "PRIVATE KEY", keyStore.getKey(name, PASSWORD).getEncoded()));
	}

	private Path pem(String file, String label, byte[] der) throws Exception {
		return Files.writeString(this.dir.resolve(file), "-----BEGIN " + label + "-----\n"
				+ Base64.getMimeEncoder().encodeToString(der) + "\n-----END " + label + "-----\n");
	}

	private record Identity(Path cert, Path key) {
	}

}
