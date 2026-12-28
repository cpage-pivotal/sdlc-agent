package org.tanzu.sdlc.broker;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.net.Socket;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Builds an {@link SSLContext} from Cloud Foundry container instance identity
 * certificates, enabling mTLS for outbound connections.
 * <p>
 * CF provides the cert and key paths via {@code CF_INSTANCE_CERT} and
 * {@code CF_INSTANCE_KEY} environment variables. Both are PEM-encoded files.
 * <p>
 * Ported from spring-ai-acp-chat, which ported it from goose-cf-wrapper 4.1.0.
 */
final class InstanceIdentitySSLContextFactory {

	private static final Logger logger = LoggerFactory.getLogger(InstanceIdentitySSLContextFactory.class);

	private InstanceIdentitySSLContextFactory() {}

	/**
	 * Create an SSLContext from CF instance identity certs if the environment
	 * variables are present; returns {@code null} otherwise.
	 */
	public static @Nullable SSLContext createIfAvailable() {
		return createIfAvailable(false);
	}

	/**
	 * Create an SSLContext from CF instance identity certs if available.
	 *
	 * @param skipHostnameVerify if true, skip hostname verification for C2C connections
	 *                           where Instance Identity certs lack internal route SANs
	 */
	public static @Nullable SSLContext createIfAvailable(boolean skipHostnameVerify) {
		String certPath = System.getenv("CF_INSTANCE_CERT");
		String keyPath = System.getenv("CF_INSTANCE_KEY");
		if (certPath == null || keyPath == null) {
			logger.debug("CF_INSTANCE_CERT/CF_INSTANCE_KEY not set, mTLS SSLContext not available");
			return null;
		}
		try {
			return create(Path.of(certPath), Path.of(keyPath), skipHostnameVerify);
		} catch (Exception e) {
			logger.warn("Failed to create mTLS SSLContext from CF instance identity, " +
					"delegation tokens cannot be created: {}", e.getMessage());
			return null;
		}
	}

	/**
	 * Create an SSLContext from the given PEM cert and key files.
	 * Uses the JVM's default trust store for server certificate validation.
	 */
	public static SSLContext create(Path certPem, Path keyPem) {
		return create(certPem, keyPem, false);
	}

	/**
	 * Create an SSLContext from the given PEM cert and key files.
	 *
	 * @param certPem               path to the PEM-encoded certificate chain
	 * @param keyPem                path to the PEM-encoded private key
	 * @param skipHostnameVerify    if true, the trust manager will validate the
	 *                              certificate chain but skip hostname matching.
	 *                              Use for C2C connections where CF Instance Identity
	 *                              certs don't include internal route hostnames in SAN.
	 */
	public static SSLContext create(Path certPem, Path keyPem, boolean skipHostnameVerify) {
		try {
			List<X509Certificate> certs = readCertificateChain(certPem);
			PrivateKey privateKey = readPrivateKey(keyPem);
			requirePair(certs.getFirst(), privateKey);

			KeyStore keyStore = KeyStore.getInstance("PKCS12");
			keyStore.load(null, null);
			keyStore.setKeyEntry("instance-identity", privateKey, new char[0],
					certs.toArray(new X509Certificate[0]));

			KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
			kmf.init(keyStore, new char[0]);

			TrustManager[] trustManagers = null;
			if (skipHostnameVerify) {
				TrustManagerFactory tmf = TrustManagerFactory.getInstance(
						TrustManagerFactory.getDefaultAlgorithm());
				tmf.init((KeyStore) null);
				for (TrustManager tm : tmf.getTrustManagers()) {
					if (tm instanceof X509TrustManager defaultTm) {
						trustManagers = new TrustManager[]{
								new HostnameSkippingTrustManager(defaultTm)};
						logger.info("Using hostname-skipping trust manager for C2C mTLS");
						break;
					}
				}
			}

			SSLContext sslContext = SSLContext.getInstance("TLS");
			sslContext.init(kmf.getKeyManagers(), trustManagers, null);

			logger.info("Created mTLS SSLContext from CF instance identity (cert={})", certPem);
			return sslContext;
		} catch (Exception e) {
			throw new IllegalStateException("Failed to create SSLContext from instance identity", e);
		}
	}

	/**
	 * Trust manager that delegates certificate chain validation to the default
	 * trust manager but skips hostname verification. Extends X509ExtendedTrustManager
	 * so the JSSE engine uses our overloads (which omit hostname checks) instead of
	 * wrapping us in an AbstractTrustManagerWrapper that enforces hostname verification.
	 * <p>
	 * Safe for CF C2C connections where network policies restrict which apps can connect
	 * and the client certificate provides workload identity.
	 */
	private static final class HostnameSkippingTrustManager extends X509ExtendedTrustManager {
		private final X509TrustManager delegate;

		HostnameSkippingTrustManager(X509TrustManager delegate) {
			this.delegate = delegate;
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType)
				throws CertificateException {
			delegate.checkClientTrusted(chain, authType);
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType)
				throws CertificateException {
			delegate.checkServerTrusted(chain, authType);
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket)
				throws CertificateException {
			delegate.checkClientTrusted(chain, authType);
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket)
				throws CertificateException {
			delegate.checkServerTrusted(chain, authType);
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
				throws CertificateException {
			delegate.checkClientTrusted(chain, authType);
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
				throws CertificateException {
			delegate.checkServerTrusted(chain, authType);
		}

		@Override
		public X509Certificate[] getAcceptedIssuers() {
			return delegate.getAcceptedIssuers();
		}
	}

	/**
	 * Checks that the key is the certificate's. The two files are replaced one after the
	 * other, and a new certificate with the old key would only fail in the handshake.
	 */
	private static void requirePair(X509Certificate cert, PrivateKey key) throws Exception {
		String algorithm = "EC".equals(key.getAlgorithm()) ? "SHA256withECDSA" : "SHA256withRSA";
		byte[] sample = "instance-identity".getBytes(StandardCharsets.UTF_8);
		Signature signer = Signature.getInstance(algorithm);
		signer.initSign(key);
		signer.update(sample);
		Signature verifier = Signature.getInstance(algorithm);
		verifier.initVerify(cert.getPublicKey());
		verifier.update(sample);
		if (!verifier.verify(signer.sign())) {
			throw new IllegalStateException("The private key is not the certificate's");
		}
	}

	private static List<X509Certificate> readCertificateChain(Path pemPath) throws Exception {
		String pem = Files.readString(pemPath);
		CertificateFactory cf = CertificateFactory.getInstance("X.509");
		List<X509Certificate> certs = new ArrayList<>();

		String[] blocks = pem.split("-----END CERTIFICATE-----");
		for (String block : blocks) {
			int begin = block.indexOf("-----BEGIN CERTIFICATE-----");
			if (begin < 0) continue;
			String base64 = block.substring(begin + "-----BEGIN CERTIFICATE-----".length())
					.replaceAll("\\s", "");
			byte[] der = Base64.getDecoder().decode(base64);
			certs.add((X509Certificate) cf.generateCertificate(new ByteArrayInputStream(der)));
		}

		if (certs.isEmpty()) {
			throw new IOException("No certificates found in " + pemPath);
		}
		return certs;
	}

	private static PrivateKey readPrivateKey(Path pemPath) throws Exception {
		String pem = Files.readString(pemPath);

		if (pem.contains("-----BEGIN RSA PRIVATE KEY-----")) {
			// PKCS#1 format -- wrap in PKCS#8 envelope
			byte[] pkcs1Der = Base64.getDecoder().decode(extractBase64(pem, "RSA PRIVATE KEY"));
			byte[] pkcs8Der = wrapPkcs1InPkcs8(pkcs1Der);
			return KeyFactory.getInstance("RSA")
					.generatePrivate(new PKCS8EncodedKeySpec(pkcs8Der));
		} else if (pem.contains("-----BEGIN EC PRIVATE KEY-----")) {
			// SEC 1 EC format -- wrap in PKCS#8 envelope
			byte[] ecDer = Base64.getDecoder().decode(extractBase64(pem, "EC PRIVATE KEY"));
			byte[] pkcs8Der = wrapEcInPkcs8(ecDer);
			return KeyFactory.getInstance("EC")
					.generatePrivate(new PKCS8EncodedKeySpec(pkcs8Der));
		} else {
			// Already PKCS#8 format
			byte[] der = Base64.getDecoder().decode(extractBase64(pem, "PRIVATE KEY"));
			return KeyFactory.getInstance("RSA")
					.generatePrivate(new PKCS8EncodedKeySpec(der));
		}
	}

	/**
	 * Wraps a PKCS#1 RSA private key in a PKCS#8 PrivateKeyInfo envelope.
	 * PKCS#8 = SEQUENCE { version, AlgorithmIdentifier(rsaEncryption, NULL), OCTET STRING(pkcs1Key) }
	 */
	private static byte[] wrapPkcs1InPkcs8(byte[] pkcs1Key) {
		// RSA AlgorithmIdentifier: OID 1.2.840.113549.1.1.1 + NULL
		byte[] rsaOid = {
				0x30, 0x0d,
				0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x01,
				0x05, 0x00
		};
		return buildPkcs8(rsaOid, pkcs1Key);
	}

	/**
	 * Wraps a SEC 1 EC private key in a PKCS#8 PrivateKeyInfo envelope.
	 * Uses the ecPublicKey OID with an unspecified curve (the curve is inside the SEC 1 structure).
	 */
	private static byte[] wrapEcInPkcs8(byte[] ecKey) {
		// EC AlgorithmIdentifier: OID 1.2.840.10045.2.1 (ecPublicKey)
		// The curve OID is embedded in the SEC 1 key itself, so we use a minimal AlgId.
		// However, Java's EC KeyFactory expects the curve in the AlgId. We'll try
		// parsing the SEC 1 structure to extract the curve OID.
		// For simplicity, use the PKCS#8 wrapping that Java accepts:
		byte[] ecOidPrefix = {
				0x30, 0x13,
				0x06, 0x07, 0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 0x02, 0x01,
				// prime256v1 OID (most common for CF instance identity)
				0x06, 0x08, 0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 0x03, 0x01, 0x07
		};
		return buildPkcs8(ecOidPrefix, ecKey);
	}

	private static byte[] buildPkcs8(byte[] algorithmId, byte[] privateKey) {
		// version INTEGER 0
		byte[] version = {0x02, 0x01, 0x00};
		// OCTET STRING wrapping the private key
		byte[] keyOctetString = wrapInTag((byte) 0x04, privateKey);
		// SEQUENCE { version, algorithmId, keyOctetString }
		byte[] inner = concat(version, algorithmId, keyOctetString);
		return wrapInTag((byte) 0x30, inner);
	}

	private static byte[] wrapInTag(byte tag, byte[] content) {
		byte[] length = derLength(content.length);
		byte[] result = new byte[1 + length.length + content.length];
		result[0] = tag;
		System.arraycopy(length, 0, result, 1, length.length);
		System.arraycopy(content, 0, result, 1 + length.length, content.length);
		return result;
	}

	private static byte[] derLength(int length) {
		if (length < 128) {
			return new byte[]{(byte) length};
		} else if (length < 256) {
			return new byte[]{(byte) 0x81, (byte) length};
		} else {
			return new byte[]{(byte) 0x82, (byte) (length >> 8), (byte) (length & 0xff)};
		}
	}

	private static byte[] concat(byte[]... arrays) {
		int total = 0;
		for (byte[] a : arrays) total += a.length;
		byte[] result = new byte[total];
		int pos = 0;
		for (byte[] a : arrays) {
			System.arraycopy(a, 0, result, pos, a.length);
			pos += a.length;
		}
		return result;
	}

	private static String extractBase64(String pem, String label) {
		String beginMarker = "-----BEGIN " + label + "-----";
		String endMarker = "-----END " + label + "-----";
		int start = pem.indexOf(beginMarker) + beginMarker.length();
		int end = pem.indexOf(endMarker);
		return pem.substring(start, end).replaceAll("\\s", "");
	}
}
