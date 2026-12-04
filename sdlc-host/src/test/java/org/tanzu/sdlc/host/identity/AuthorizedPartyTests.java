package org.tanzu.sdlc.host.identity;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import org.springframework.security.oauth2.jwt.Jwt;

import static org.assertj.core.api.Assertions.assertThat;

class AuthorizedPartyTests {

	private final AuthorizedParty validator = new AuthorizedParty("sdlc-agent");

	@Test
	void acceptsOnlyTokensIssuedToTheOrchestrator() {
		assertThat(this.validator.validate(token("sdlc-agent")).hasErrors()).isFalse();
		assertThat(this.validator.validate(token("someone-else")).hasErrors()).isTrue();
		assertThat(this.validator.validate(token(null)).hasErrors()).isTrue();
	}

	private static Jwt token(String azp) {
		Jwt.Builder builder = Jwt.withTokenValue("t")
			.header("alg", "RS256")
			.subject("alice")
			.issuedAt(Instant.now())
			.expiresAt(Instant.now().plusSeconds(60));
		return (azp != null) ? builder.claim("azp", azp).build() : builder.claim("aud", "x").build();
	}

}
