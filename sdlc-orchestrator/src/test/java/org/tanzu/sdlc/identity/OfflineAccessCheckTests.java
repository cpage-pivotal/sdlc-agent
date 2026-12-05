package org.tanzu.sdlc.identity;

import java.time.Instant;
import java.util.Set;

import org.junit.jupiter.api.Test;

import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.OAuth2AccessToken;

import static org.assertj.core.api.Assertions.assertThat;

class OfflineAccessCheckTests {

	@Test
	void grantedWhenTheTokenCarriesTheScope() {
		assertThat(OfflineAccessCheck.offlineAccessGranted(
				client(Set.of("openid", "offline_access"), Set.of("openid", "profile", "offline_access"))))
			.isTrue();
	}

	@Test
	void notGrantedWhenAskedForButMissing() {
		assertThat(OfflineAccessCheck
			.offlineAccessGranted(client(Set.of("openid", "offline_access"), Set.of("openid", "profile"))))
			.isFalse();
	}

	@Test
	void nothingToSayWhenNotAskedFor() {
		assertThat(OfflineAccessCheck.offlineAccessGranted(client(Set.of("openid"), Set.of("openid")))).isNull();
	}

	private static OAuth2AuthorizedClient client(Set<String> asked, Set<String> granted) {
		ClientRegistration registration = ClientRegistration.withClientRegistration(TestIdentity.registration())
			.scope(asked)
			.build();
		Instant now = Instant.now();
		return new OAuth2AuthorizedClient(registration, "u-ada",
				new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "token", now, now.plusSeconds(300), granted));
	}

}
