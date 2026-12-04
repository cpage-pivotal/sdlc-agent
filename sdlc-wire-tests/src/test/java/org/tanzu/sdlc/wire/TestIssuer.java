package org.tanzu.sdlc.wire;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keycloak, as far as the apps ask it anything: an OIDC issuer on a local port that
 * serves its discovery document and its signing key, and mints signed access tokens.
 * The orchestrator discovers its sign-in registration from it, and the hosts validate
 * every forwarded token against it, issuer and {@code azp} included, with their own
 * production decoder.
 */
final class TestIssuer implements AutoCloseable {

	private static final JsonMapper json = JsonMapper.builder().build();

	private final RSAKey key;

	private final HttpServer server;

	private final String issuer;

	private TestIssuer(RSAKey key, HttpServer server) {
		this.key = key;
		this.server = server;
		this.issuer = "http://localhost:" + server.getAddress().getPort() + "/realms/sdlc";
	}

	static TestIssuer start() {
		try {
			RSAKey key = new RSAKeyGenerator(2048).keyID("wire-" + UUID.randomUUID()).generate();
			HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
			TestIssuer issuer = new TestIssuer(key, server);
			server.createContext("/realms/sdlc/.well-known/openid-configuration",
					exchange -> issuer.respond(exchange, issuer.discovery()));
			server.createContext("/realms/sdlc/protocol/openid-connect/certs",
					exchange -> issuer.respond(exchange, new JWKSet(key.toPublicJWK()).toJSONObject()));
			server.start();
			return issuer;
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		catch (JOSEException ex) {
			throw new IllegalStateException(ex);
		}
	}

	String uri() {
		return this.issuer;
	}

	/**
	 * An access token for a user, obtained by the given client: what Keycloak gives the
	 * orchestrator at sign-in when the client is the orchestrator's.
	 */
	String token(String subject, String name, String email, String authorizedParty) {
		Instant now = Instant.now();
		JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(this.issuer)
			.subject(subject)
			.claim("azp", authorizedParty)
			.claim("preferred_username", email.substring(0, email.indexOf('@')))
			.claim("name", name)
			.claim("email", email)
			.claim("scope", "openid profile email")
			.issueTime(Date.from(now))
			.expirationTime(Date.from(now.plusSeconds(3600)))
			.jwtID(UUID.randomUUID().toString())
			.build();
		try {
			SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(this.key.getKeyID()).build(),
					claims);
			jwt.sign(new RSASSASigner(this.key));
			return jwt.serialize();
		}
		catch (JOSEException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private Map<String, Object> discovery() {
		String endpoints = this.issuer + "/protocol/openid-connect";
		return Map.of("issuer", this.issuer, "authorization_endpoint", endpoints + "/auth", "token_endpoint",
				endpoints + "/token", "userinfo_endpoint", endpoints + "/userinfo", "end_session_endpoint",
				endpoints + "/logout", "jwks_uri", endpoints + "/certs", "response_types_supported", List.of("code"),
				"subject_types_supported", List.of("public"), "id_token_signing_alg_values_supported",
				List.of("RS256"), "scopes_supported", List.of("openid", "profile", "email"));
	}

	private void respond(HttpExchange exchange, Object body) throws IOException {
		byte[] bytes = json.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json");
		exchange.sendResponseHeaders(200, bytes.length);
		try (exchange) {
			exchange.getResponseBody().write(bytes);
		}
	}

	@Override
	public void close() {
		this.server.stop(0);
	}

}
