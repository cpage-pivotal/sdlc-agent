package org.tanzu.sdlc.broker;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import org.springframework.boot.ssl.pem.PemContent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The identity as a server that asks for it sees it: a loopback stand-in for the broker
 * answers with who called. Its certificate names no host, as an instance identity's
 * doesn't name the app's route.
 */
class InstanceIdentityTests {

	private static final String PASSWORD = "changeit";

	private static final List<String> TRUST_STORE = List.of("javax.net.ssl.trustStore",
			"javax.net.ssl.trustStorePassword", "javax.net.ssl.trustStoreType");

	/** As the apps read it. */
	private static final InstanceIdentity.Reader READER = (certificates, privateKey) -> new InstanceIdentity(
			PemContent.load(certificates).getCertificates(), PemContent.load(privateKey).getPrivateKey());

	@TempDir
	Path dir;

	private final List<String> trustStore = TRUST_STORE.stream().map(System::getProperty).toList();

	private HttpsServer server;

	private Path cert;

	private Path key;

	@BeforeEach
	void start() throws Exception {
		this.cert = this.dir.resolve("instance.crt");
		this.key = this.dir.resolve("instance.key");
		Path store = keyStore("broker", "RSA", "2048");
		trust(store);
		KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
		keyManagers.init(KeyStore.getInstance(store.toFile(), PASSWORD.toCharArray()), PASSWORD.toCharArray());
		SSLContext context = SSLContext.getInstance("TLS");
		context.init(keyManagers.getKeyManagers(), new TrustManager[] { new TrustsAnyone() }, null);
		this.server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		this.server.setHttpsConfigurator(new HttpsConfigurator(context) {
			@Override
			public void configure(HttpsParameters parameters) {
				SSLParameters ssl = context.getDefaultSSLParameters();
				ssl.setNeedClientAuth(true);
				parameters.setSSLParameters(ssl);
			}
		});
		this.server.createContext("/", InstanceIdentityTests::answerWithTheCaller);
		this.server.start();
	}

	@AfterEach
	void stop() {
		this.server.stop(0);
		for (int i = 0; i < TRUST_STORE.size(); i++) {
			setProperty(TRUST_STORE.get(i), this.trustStore.get(i));
		}
	}

	@ParameterizedTest
	@CsvSource({ "RSA, 2048", "EC, 256", "EC, 384" })
	void presentsTheCertificateToTheBroker(String algorithm, String size) throws Exception {
		install(keyStore("instance", algorithm, size));

		assertThat(broker(true).grants("delegation")).isEqualTo(Map.of("CN=instance", true));
	}

	/** The format Diego writes. */
	@Test
	void readsAPkcs1Key() throws Exception {
		install(keyStore("instance", "RSA", "2048"));
		byte[] pkcs8 = PemContent.load(this.key).getPrivateKey().getEncoded();
		// Of a 2048 bit key, PKCS#8 is the PKCS#1 key after 26 bytes that say it is RSA
		pem(this.key, "RSA PRIVATE KEY", Arrays.copyOfRange(pkcs8, 26, pkcs8.length));

		assertThat(broker(true).grants("delegation")).isEqualTo(Map.of("CN=instance", true));
	}

	@Test
	void checksTheHostnameUnlessToldNotTo() throws Exception {
		install(keyStore("instance", "RSA", "2048"));

		assertThatThrownBy(() -> broker(false).grants("delegation"))
			.isInstanceOf(CredentialBroker.BrokerException.class)
			.hasStackTraceContaining("No name matching localhost found");
	}

	@Test
	void refusesAServerTheJvmDoesNotTrustEvenWithoutItsHostname() throws Exception {
		install(keyStore("instance", "RSA", "2048"));
		trust(keyStore("another-broker", "RSA", "2048"));

		assertThatThrownBy(() -> broker(true).grants("delegation"))
			.isInstanceOf(CredentialBroker.BrokerException.class)
			.hasStackTraceContaining("unable to find valid certification path");
	}

	/** Diego replaces the certificate and the key one after the other. */
	@Test
	void presentsARotatedCertificateOnceItsKeyIsThere() throws Exception {
		install(keyStore("before", "RSA", "2048"));
		HttpCredentialBroker broker = broker(true);
		assertThat(broker.grants("delegation")).containsOnlyKeys("CN=before");

		String oldKey = Files.readString(this.key);
		install(keyStore("after", "RSA", "2048"));
		Files.setLastModifiedTime(this.cert, FileTime.from(Instant.now().plusSeconds(60)));
		String newKey = Files.readString(this.key);
		for (String unfinished : List.of(oldKey, "", newKey.substring(0, newKey.length() / 2))) {
			Files.writeString(this.key, unfinished);
			assertThat(broker.grants("delegation")).containsOnlyKeys("CN=before");
		}

		Files.writeString(this.key, newKey);
		assertThat(broker.grants("delegation")).containsOnlyKeys("CN=after");
	}

	@Test
	void doesNotPrintItsKey() throws Exception {
		install(keyStore("instance", "RSA", "2048"));

		assertThat(READER.read(this.cert, this.key)).hasToString("InstanceIdentity[CN=instance]");
	}

	private HttpCredentialBroker broker(boolean skipHostnameVerification) {
		return new HttpCredentialBroker("https://localhost:" + this.server.getAddress().getPort(),
				() -> HttpCredentialBroker.sslContext(READER, this.cert, this.key, skipHostnameVerification),
				skipHostnameVerification, this.cert.toString());
	}

	private static void answerWithTheCaller(HttpExchange exchange) throws IOException {
		String caller = ((HttpsExchange) exchange).getSSLSession().getPeerPrincipal().getName();
		byte[] answer = ("{\"" + caller + "\": \"connected\"}").getBytes(StandardCharsets.UTF_8);
		exchange.sendResponseHeaders(200, answer.length);
		exchange.getResponseBody().write(answer);
		exchange.close();
	}

	/** Makes the JVM trust the store's certificate, and no other. */
	private static void trust(Path store) {
		setProperty(TRUST_STORE.get(0), store.toString());
		setProperty(TRUST_STORE.get(1), PASSWORD);
		setProperty(TRUST_STORE.get(2), "PKCS12");
	}

	private static void setProperty(String name, String value) {
		if (value == null) {
			System.clearProperty(name);
		}
		else {
			System.setProperty(name, value);
		}
	}

	/** Writes the store's certificate and key where the instance's are. */
	private void install(Path store) throws Exception {
		KeyStore keyStore = KeyStore.getInstance(store.toFile(), PASSWORD.toCharArray());
		String alias = keyStore.aliases().nextElement();
		pem(this.cert, "CERTIFICATE", keyStore.getCertificate(alias).getEncoded());
		pem(this.key, "PRIVATE KEY", keyStore.getKey(alias, PASSWORD.toCharArray()).getEncoded());
	}

	private static void pem(Path file, String label, byte[] der) throws IOException {
		Files.writeString(file, "-----BEGIN " + label + "-----\n" + Base64.getMimeEncoder().encodeToString(der)
				+ "\n-----END " + label + "-----\n");
	}

	/** A self-signed certificate and its key, made by the JDK's keytool. */
	private Path keyStore(String name, String algorithm, String size) throws Exception {
		Path store = this.dir.resolve(name + ".p12");
		Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
				"-genkeypair", "-alias", name, "-keyalg", algorithm, "-keysize", size, "-dname", "CN=" + name,
				"-storetype", "PKCS12", "-keystore", store.toString(), "-storepass", PASSWORD)
			.redirectErrorStream(true)
			.start();
		String output = new String(keytool.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
		assertThat(keytool.waitFor()).as(output).isZero();
		return store;
	}

	/** The stand-in only reports who called. */
	private static final class TrustsAnyone extends X509ExtendedTrustManager {

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) {
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType) {
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType) {
		}

		@Override
		public X509Certificate[] getAcceptedIssuers() {
			return new X509Certificate[0];
		}

	}

}
