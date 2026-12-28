package org.tanzu.sdlc.broker;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.Supplier;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * REST client for the Agent Credential Broker.
 * <p>
 * Delegation creation uses the RFC 8693 token exchange endpoint over mTLS: the broker
 * derives this application's workload identity from its CF instance identity
 * certificate. When built with an {@link SSLContext} supplier, the client watches the
 * certificate file and rebuilds its {@link HttpClient} after Diego rotates it, so a
 * long-running instance keeps working. Until the new certificate and key can be read, it
 * keeps the client it has, and tries again on the next call.
 * <p>
 * Ported from spring-ai-acp-chat (from goose-cf-wrapper 4.1.0's
 * {@code CredentialBrokerClient}), and shared by the orchestrator and the agent hosts.
 * Each calls the broker with its own instance identity, so each delegation names the app
 * that acts for the user.
 */
public class HttpCredentialBroker implements CredentialBroker {

	private static final Logger logger = LoggerFactory.getLogger(HttpCredentialBroker.class);

	private static final String GRANT_TYPE_TOKEN_EXCHANGE = "urn:ietf:params:oauth:grant-type:token-exchange";

	private static final String TOKEN_TYPE_JWT = "urn:ietf:params:oauth:token-type:jwt";

	private static final Duration TIMEOUT = Duration.ofSeconds(30);

	private final String baseUrl;

	private final ObjectMapper objectMapper = new ObjectMapper();

	private final @Nullable Supplier<@Nullable SSLContext> sslContextSupplier;

	private final boolean allowHostnameMismatch;

	private final @Nullable String certFilePath;

	private volatile HttpClient httpClient;

	private volatile @Nullable Instant lastCertModified;

	/**
	 * The broker at {@code baseUrl}, called over mTLS with this container's CF instance
	 * identity when there is one, and over plain TLS otherwise (the broker then refuses to
	 * create delegations). Cloud Foundry names the identity's files in
	 * {@code CF_INSTANCE_CERT} and {@code CF_INSTANCE_KEY}.
	 * @param reader reads the instance identity
	 * @param allowInternalHostnameMismatch skip hostname verification, which only a
	 * {@code .apps.internal} route may: its certificate is the CF instance identity, whose
	 * SAN is the app GUID rather than the route
	 * @throws IllegalArgumentException if the URL isn't HTTPS (HTTP only on loopback), or
	 * the hostname exception is asked for any other host
	 */
	public static HttpCredentialBroker connect(String baseUrl, InstanceIdentity.Reader reader,
			boolean allowInternalHostnameMismatch) {
		String host = URI.create(baseUrl).getHost();
		if (allowInternalHostnameMismatch
				&& (host == null || !(host.equals("apps.internal") || host.endsWith(".apps.internal")))) {
			throw new IllegalArgumentException(
					"broker.tls.allow-internal-hostname-mismatch is restricted to .apps.internal");
		}
		String cert = System.getenv("CF_INSTANCE_CERT");
		String key = System.getenv("CF_INSTANCE_KEY");
		Supplier<@Nullable SSLContext> identity = (cert != null && key != null)
				? () -> sslContext(reader, Path.of(cert), Path.of(key), allowInternalHostnameMismatch) : () -> null;
		if (identity.get() == null) {
			logger.warn("No CF instance identity: the broker cannot create delegations over mTLS from here");
			return new HttpCredentialBroker(baseUrl, null, false);
		}
		logger.info("Broker at {} over mTLS{}", host,
				allowInternalHostnameMismatch ? " (internal hostname exception)" : "");
		return new HttpCredentialBroker(baseUrl, identity, allowInternalHostnameMismatch);
	}

	/** A context for the identity in the two files, or null when they can't be read. */
	static @Nullable SSLContext sslContext(InstanceIdentity.Reader reader, Path cert, Path key,
			boolean skipHostnameVerification) {
		try {
			return reader.read(cert, key).sslContext(skipHostnameVerification);
		}
		catch (IOException | RuntimeException ex) {
			logger.warn("Failed to read the CF instance identity in {}: {}", cert, ex.getMessage());
			return null;
		}
	}

	/**
	 * @param sslContextSupplier produces a fresh SSLContext when the certificate file
	 * changes; null for plain TLS
	 */
	public HttpCredentialBroker(String baseUrl, @Nullable Supplier<@Nullable SSLContext> sslContextSupplier,
			boolean allowHostnameMismatch) {
		this(baseUrl, sslContextSupplier, allowHostnameMismatch, System.getenv("CF_INSTANCE_CERT"));
	}

	HttpCredentialBroker(String baseUrl, @Nullable Supplier<@Nullable SSLContext> sslContextSupplier,
			boolean allowHostnameMismatch, @Nullable String certFilePath) {
		validateBrokerUrl(baseUrl);
		this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
		this.sslContextSupplier = sslContextSupplier;
		this.allowHostnameMismatch = allowHostnameMismatch;
		this.certFilePath = certFilePath;
		// Read before the certificate is, so that a rotation in between is noticed
		this.lastCertModified = readCertModifiedTime();
		this.httpClient = buildHttpClient((sslContextSupplier != null) ? sslContextSupplier.get() : null,
				allowHostnameMismatch);
	}

	@Override
	public Delegation createDelegation(String userJwt, List<String> allowedSystems) {
		String form = formEncode(Map.of("grant_type", GRANT_TYPE_TOKEN_EXCHANGE, "subject_token", userJwt,
				"subject_token_type", TOKEN_TYPE_JWT, "scope", String.join(" ", allowedSystems)));
		HttpRequest request = HttpRequest.newBuilder(URI.create(this.baseUrl + "/api/delegations/token"))
			.header("Content-Type", "application/x-www-form-urlencoded")
			.POST(HttpRequest.BodyPublishers.ofString(form))
			.timeout(TIMEOUT)
			.build();
		HttpResponse<String> response = send(request, "token exchange");
		if (response.statusCode() != 200) {
			throw new BrokerException("Token exchange failed with HTTP " + response.statusCode());
		}
		TokenExchangeResponse token = this.objectMapper.readValue(response.body(), TokenExchangeResponse.class);
		return new Delegation(token.accessToken(), Instant.now().plusSeconds(token.expiresIn()));
	}

	@Override
	public CredentialResponse requestAccess(String targetSystem, String delegationToken) {
		requireToken(delegationToken);
		String body = this.objectMapper.writeValueAsString(Map.of("targetSystem", targetSystem));
		HttpRequest request = HttpRequest.newBuilder(URI.create(this.baseUrl + "/api/credentials/request"))
			.header("Authorization", "Bearer " + delegationToken)
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(body))
			.timeout(TIMEOUT)
			.build();
		HttpResponse<String> response = send(request, "credential request");
		if (response.statusCode() != 200) {
			throw new BrokerException("Credential request failed with HTTP " + response.statusCode());
		}
		return this.objectMapper.readValue(response.body(), CredentialResponse.class);
	}

	@Override
	public Map<String, Boolean> grants(String delegationToken) {
		requireToken(delegationToken);
		HttpRequest request = HttpRequest.newBuilder(URI.create(this.baseUrl + "/api/credentials/status"))
			.header("Authorization", "Bearer " + delegationToken)
			.header("Accept", "application/json")
			.GET()
			.timeout(TIMEOUT)
			.build();
		HttpResponse<String> response = send(request, "grant status");
		if (response.statusCode() != 200) {
			throw new BrokerException("Grant status request failed with HTTP " + response.statusCode());
		}
		Map<String, String> statuses = this.objectMapper.readValue(response.body(), new TypeReference<>() {
		});
		Map<String, Boolean> grants = new LinkedHashMap<>();
		statuses.forEach((system, status) -> grants.put(system, "connected".equals(status)));
		return grants;
	}

	private static void requireToken(@Nullable String delegationToken) {
		if (delegationToken == null || delegationToken.isBlank()) {
			throw new IllegalArgumentException("A delegation token is required");
		}
	}

	private HttpResponse<String> send(HttpRequest request, String what) {
		try {
			return httpClient().send(request, HttpResponse.BodyHandlers.ofString());
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new BrokerException("Interrupted during broker " + what, ex);
		}
		catch (IOException ex) {
			throw new BrokerException("Failed to contact the broker for " + what, ex);
		}
	}

	private static void validateBrokerUrl(String brokerBaseUrl) {
		URI uri = URI.create(brokerBaseUrl);
		String host = uri.getHost();
		boolean loopback = "localhost".equals(host) || "127.0.0.1".equals(host) || "::1".equals(host);
		if (uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null || host == null
				|| (!"https".equalsIgnoreCase(uri.getScheme())
						&& !("http".equalsIgnoreCase(uri.getScheme()) && loopback))) {
			throw new IllegalArgumentException("Broker URL must use HTTPS; HTTP is permitted only for loopback tests");
		}
	}

	private static HttpClient buildHttpClient(@Nullable SSLContext sslContext, boolean allowHostnameMismatch) {
		HttpClient.Builder builder = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10));
		if (sslContext != null) {
			builder.sslContext(sslContext);
			if (allowHostnameMismatch) {
				SSLParameters parameters = new SSLParameters();
				parameters.setEndpointIdentificationAlgorithm("");
				builder.sslParameters(parameters);
			}
		}
		return builder.build();
	}

	private @Nullable Instant readCertModifiedTime() {
		String path = this.certFilePath;
		if (path == null) {
			return null;
		}
		try {
			return Files.getLastModifiedTime(Path.of(path)).toInstant();
		}
		catch (IOException ex) {
			return null;
		}
	}

	/**
	 * Rebuilds the client if Diego has rotated the instance identity certificate since we
	 * last looked. The files may be read while they are being replaced: without a context
	 * for them, a new client would call the broker with no identity, so the present one
	 * stays, and the next call looks again.
	 */
	HttpClient httpClient() {
		Supplier<@Nullable SSLContext> supplier = this.sslContextSupplier;
		if (supplier == null || this.certFilePath == null) {
			return this.httpClient;
		}
		Instant current = readCertModifiedTime();
		Instant last = this.lastCertModified;
		if (current == null || (last != null && !current.isAfter(last))) {
			return this.httpClient;
		}
		SSLContext sslContext = supplier.get();
		if (sslContext == null) {
			logger.warn("CF instance identity certificate rotated but not readable yet, "
					+ "keeping the broker HTTP client until it is");
			return this.httpClient;
		}
		logger.info("CF instance identity certificate rotated, rebuilding the broker HTTP client");
		this.httpClient = buildHttpClient(sslContext, this.allowHostnameMismatch);
		this.lastCertModified = current;
		return this.httpClient;
	}

	private static String formEncode(Map<String, String> values) {
		StringJoiner joiner = new StringJoiner("&");
		values.forEach((key, value) -> joiner.add(URLEncoder.encode(key, StandardCharsets.UTF_8) + "="
				+ URLEncoder.encode(value, StandardCharsets.UTF_8)));
		return joiner.toString();
	}

}
