package org.tanzu.sdlc.broker;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.List;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * A container's Cloud Foundry instance identity: what the app presents to a server that
 * asks who is calling (mTLS).
 *
 * @param certificates the certificate, then its issuers
 * @param privateKey the certificate's key
 */
public record InstanceIdentity(List<X509Certificate> certificates, PrivateKey privateKey) {

	/**
	 * @throws IllegalArgumentException if there is no certificate, or the key isn't the
	 * certificate's. Diego replaces the two files one after the other, and a new
	 * certificate with the old key would only fail in the handshake.
	 */
	public InstanceIdentity {
		if (certificates.isEmpty()) {
			throw new IllegalArgumentException("There is no certificate");
		}
		if (!isPair(certificates.getFirst(), privateKey)) {
			throw new IllegalArgumentException("The private key is not the certificate's");
		}
		certificates = List.copyOf(certificates);
	}

	/**
	 * Reads an identity from its two PEM files. The apps read them with Spring Boot, which
	 * this module doesn't depend on.
	 */
	@FunctionalInterface
	public interface Reader {

		InstanceIdentity read(Path certificates, Path privateKey) throws IOException;

	}

	/**
	 * A TLS context that presents this identity, and trusts the servers the JVM does.
	 * @param skipHostnameVerification check a server's certificate chain, but not that the
	 * certificate names the host. For container-to-container calls: an instance identity
	 * doesn't name the app's internal route.
	 */
	SSLContext sslContext(boolean skipHostnameVerification) {
		try {
			KeyStore keyStore = KeyStore.getInstance("PKCS12");
			keyStore.load(null, null);
			keyStore.setKeyEntry("instance-identity", this.privateKey, new char[0],
					this.certificates.toArray(X509Certificate[]::new));
			KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
			keyManagers.init(keyStore, new char[0]);
			SSLContext context = SSLContext.getInstance("TLS");
			context.init(keyManagers.getKeyManagers(),
					skipHostnameVerification ? new TrustManager[] { new HostnameSkippingTrustManager() } : null, null);
			return context;
		}
		catch (GeneralSecurityException | IOException ex) {
			throw new IllegalStateException("Failed to create a TLS context from the instance identity", ex);
		}
	}

	/** Without the key. */
	@Override
	public String toString() {
		return "InstanceIdentity[" + this.certificates.getFirst().getSubjectX500Principal() + "]";
	}

	private static boolean isPair(X509Certificate certificate, PrivateKey key) {
		String algorithm = switch (key.getAlgorithm()) {
			case "EC" -> "SHA256withECDSA";
			case "RSA" -> "SHA256withRSA";
			default -> key.getAlgorithm();
		};
		byte[] sample = "instance-identity".getBytes(StandardCharsets.UTF_8);
		try {
			Signature signer = Signature.getInstance(algorithm);
			signer.initSign(key);
			signer.update(sample);
			Signature verifier = Signature.getInstance(algorithm);
			verifier.initVerify(certificate.getPublicKey());
			verifier.update(sample);
			return verifier.verify(signer.sign());
		}
		catch (GeneralSecurityException ex) {
			// Such as keys of two kinds
			return false;
		}
	}

	/**
	 * Checks certificate chains as the JVM's trust manager does, without the hostname.
	 * Extends X509ExtendedTrustManager so that JSSE calls the overloads here, which leave
	 * the hostname out, instead of wrapping this in one that checks it.
	 *
	 * <p>
	 * Safe for container-to-container calls, where network policies restrict which apps can
	 * connect and the client certificate says which app it is.
	 */
	private static final class HostnameSkippingTrustManager extends X509ExtendedTrustManager {

		private final X509TrustManager delegate;

		HostnameSkippingTrustManager() throws GeneralSecurityException {
			TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
			factory.init((KeyStore) null);
			this.delegate = Arrays.stream(factory.getTrustManagers())
				.filter(X509TrustManager.class::isInstance)
				.map(X509TrustManager.class::cast)
				.findFirst()
				.orElseThrow(() -> new GeneralSecurityException("The JVM has no X.509 trust manager"));
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
			this.delegate.checkClientTrusted(chain, authType);
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
			this.delegate.checkServerTrusted(chain, authType);
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket)
				throws CertificateException {
			this.delegate.checkClientTrusted(chain, authType);
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket)
				throws CertificateException {
			this.delegate.checkServerTrusted(chain, authType);
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
				throws CertificateException {
			this.delegate.checkClientTrusted(chain, authType);
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
				throws CertificateException {
			this.delegate.checkServerTrusted(chain, authType);
		}

		@Override
		public X509Certificate[] getAcceptedIssuers() {
			return this.delegate.getAcceptedIssuers();
		}

	}

}
