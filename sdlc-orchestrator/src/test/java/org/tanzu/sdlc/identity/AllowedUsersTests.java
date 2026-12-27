package org.tanzu.sdlc.identity;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Who the allow list lets in.
 */
class AllowedUsersTests {

	private final AllowedUsers users = new AllowedUsers(List.of(" Ada@Example.com ", ""));

	@Test
	void aListedVerifiedEmailIsAllowedWhateverItsCase() {
		assertThat(this.users.allows(user("ada@example.com", true))).isTrue();
		assertThat(this.users.allows(user("ADA@example.COM", true))).isTrue();
	}

	@Test
	void anyOtherEmailIsRefused() {
		assertThat(this.users.allows(user("grace@example.com", true))).isFalse();
		assertThat(this.users.allows(user("ada@example.com.evil.test", true))).isFalse();
		assertThat(this.users.allows(user("", true))).isFalse();
		assertThat(this.users.allows(user(null, true))).isFalse();
	}

	@Test
	void aListedEmailThatIsNotVerifiedIsRefused() {
		assertThat(this.users.allows(user("ada@example.com", false))).isFalse();
		assertThat(this.users.allows(user("ada@example.com", null))).isFalse();
	}

	@Test
	void nobodyWithoutASignInIsAllowed() {
		assertThat(this.users.allows(null)).isFalse();
		assertThat(this.users.allows(new AnonymousAuthenticationToken("key", "ada@example.com",
				AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"))))
			.isFalse();
	}

	@Test
	void anEmptyListAllowsNobody() {
		assertThat(new AllowedUsers(List.of()).allows(user("ada@example.com", true))).isFalse();
	}

	private static Authentication user(@Nullable String email, @Nullable Boolean verified) {
		Instant now = Instant.now();
		OidcIdToken.Builder token = OidcIdToken.withTokenValue("token")
			.issuedAt(now)
			.expiresAt(now.plusSeconds(60))
			.claims(claims -> claims.putAll(Map.of("sub", "u-ada")));
		if (email != null) {
			token.claim("email", email);
		}
		if (verified != null) {
			token.claim("email_verified", verified);
		}
		return new OAuth2AuthenticationToken(new DefaultOidcUser(List.of(), token.build()), List.of(), "sso");
	}

}
