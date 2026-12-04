package org.tanzu.sdlc.host.identity;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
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
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.Supplier;

/**
 * REST client for the Agent Credential Broker.
 * <p>
 * Delegation creation uses the RFC 8693 token exchange endpoint over mTLS: the broker derives
 * this application's workload identity from its CF instance identity certificate. When built
 * with an {@link SSLContext} supplier, the client watches the certificate file and rebuilds its
 * {@link HttpClient} after Diego rotates it, so a long-running instance keeps working.
 * <p>
 * Ported from spring-ai-acp-chat (from goose-cf-wrapper 4.1.0's {@code CredentialBrokerClient}):
 * every delegation here belongs to one user and one run.
 */
public class HttpCredentialBroker implements CredentialBroker {

	private static final Logger logger = LoggerFactory.getLogger(HttpCredentialBroker.class);

	private static final String GRANT_TYPE_TOKEN_EXCHANGE = "urn:ietf:params:oauth:grant-type:token-exchange";
	private static final String TOKEN_TYPE_JWT = "urn:ietf:params:oauth:token-type:jwt";

	private final String baseUrl;
	private final ObjectMapper objectMapper = new ObjectMapper();
	private final Supplier<SSLContext> sslContextSupplier;
	private final boolean allowHostnameMismatch;
	private final String certFilePath;
	private volatile HttpClient httpClient;
	private volatile Instant lastCertModified;

	/**
	 * @param sslContextSupplier produces a fresh SSLContext when the certificate file changes; null for plain TLS
	 */
	public HttpCredentialBroker(String baseUrl, Supplier<SSLContext> sslContextSupplier, boolean allowHostnameMismatch) {
		validateBrokerUrl(baseUrl);
		this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
		this.sslContextSupplier = sslContextSupplier;
		this.allowHostnameMismatch = allowHostnameMismatch;
		this.certFilePath = System.getenv("CF_INSTANCE_CERT");
		this.httpClient = buildHttpClient(sslContextSupplier != null ? sslContextSupplier.get() : null,
				allowHostnameMismatch);
		this.lastCertModified = readCertModifiedTime();
	}

	@Override
	public Delegation createDelegation(String userJwt, List<String> allowedSystems) {
		String form = formEncode(Map.of(
				"grant_type", GRANT_TYPE_TOKEN_EXCHANGE,
				"subject_token", userJwt,
				"subject_token_type", TOKEN_TYPE_JWT,
				"scope", String.join(" ", allowedSystems)));
		HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/delegations/token"))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(form))
				.timeout(Duration.ofSeconds(30))
				.build();
		HttpResponse<String> response = send(request, "token exchange");
		if (response.statusCode() != 200) {
			throw new BrokerException("Token exchange failed with HTTP " + response.statusCode());
		}
		TokenExchangeResponse token = objectMapper.readValue(response.body(), TokenExchangeResponse.class);
		return new Delegation(token.accessToken(), Instant.now().plusSeconds(token.expiresIn()));
	}

	@Override
	public CredentialResponse requestAccess(String targetSystem, String delegationToken) {
		if (delegationToken == null || delegationToken.isBlank()) {
			throw new IllegalArgumentException("A delegation token is required");
		}
		String body = objectMapper.writeValueAsString(Map.of("targetSystem", targetSystem));
		HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/credentials/request"))
				.header("Authorization", "Bearer " + delegationToken)
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.timeout(Duration.ofSeconds(30))
				.build();
		HttpResponse<String> response = send(request, "credential request");
		if (response.statusCode() != 200) {
			throw new BrokerException("Credential request failed with HTTP " + response.statusCode());
		}
		return objectMapper.readValue(response.body(), CredentialResponse.class);
	}

	private HttpResponse<String> send(HttpRequest request, String what) {
		try {
			return httpClient().send(request, HttpResponse.BodyHandlers.ofString());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new BrokerException("Interrupted during broker " + what, e);
		} catch (IOException e) {
			throw new BrokerException("Failed to contact the broker for " + what, e);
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

	private static HttpClient buildHttpClient(SSLContext sslContext, boolean allowHostnameMismatch) {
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

	private Instant readCertModifiedTime() {
		if (certFilePath == null) {
			return null;
		}
		try {
			return Files.getLastModifiedTime(Path.of(certFilePath)).toInstant();
		} catch (IOException e) {
			return null;
		}
	}

	/**
	 * Rebuilds the client if Diego has rotated the instance identity certificate since we last looked.
	 */
	private HttpClient httpClient() {
		if (sslContextSupplier == null || certFilePath == null) {
			return httpClient;
		}
		Instant current = readCertModifiedTime();
		if (current == null || (lastCertModified != null && !current.isAfter(lastCertModified))) {
			return httpClient;
		}
		logger.info("CF instance identity certificate rotated, rebuilding the broker HTTP client");
		this.httpClient = buildHttpClient(sslContextSupplier.get(), allowHostnameMismatch);
		this.lastCertModified = current;
		return httpClient;
	}

	private static String formEncode(Map<String, String> values) {
		StringJoiner joiner = new StringJoiner("&");
		values.forEach((key, value) -> joiner.add(URLEncoder.encode(key, StandardCharsets.UTF_8) + "="
				+ URLEncoder.encode(value, StandardCharsets.UTF_8)));
		return joiner.toString();
	}
}
