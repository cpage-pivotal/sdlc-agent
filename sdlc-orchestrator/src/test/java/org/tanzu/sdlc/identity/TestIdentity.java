package org.tanzu.sdlc.identity;

import java.time.Duration;
import java.time.Instant;

import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;

/**
 * A sign-in registration that needs no issuer, and users signed in to it.
 */
public final class TestIdentity {

	public static final String ISSUER = "https://issuer.example.com/realms/test";

	private TestIdentity() {
	}

	public static ClientRegistration registration() {
		return ClientRegistration.withRegistrationId(OidcRegistration.REGISTRATION_ID)
			.clientId("sdlc-agent")
			.clientSecret("secret")
			.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
			.redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
			.scope("openid", "profile", "email")
			.authorizationUri(ISSUER + "/protocol/openid-connect/auth")
			.tokenUri(ISSUER + "/protocol/openid-connect/token")
			.jwkSetUri(ISSUER + "/protocol/openid-connect/certs")
			.issuerUri(ISSUER)
			.userNameAttributeName(IdTokenClaimNames.SUB)
			.build();
	}

	public static ClientRegistrationRepository registrations() {
		return new InMemoryClientRegistrationRepository(registration());
	}

	/**
	 * A request's signed-in user, with a verified email: {@code u-ada} is
	 * {@code ada@example.com}. The test profile allows Ada and Grace.
	 */
	public static SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor user(String subject) {
		return SecurityMockMvcRequestPostProcessors.oidcLogin()
			.clientRegistration(registration())
			.idToken(token -> token.subject(subject)
				.claim("email", subject.replaceFirst("^u-", "") + "@example.com")
				.claim("email_verified", true));
	}

	/**
	 * Stores the user's tokens as their sign-in would.
	 * @param expiresIn negative for a token that has expired
	 */
	public static void signIn(OAuth2AuthorizedClientService clients, String userId, String accessToken,
			Duration expiresIn) {
		Instant now = Instant.now();
		Instant issued = expiresIn.isNegative() ? now.plus(expiresIn).minusSeconds(300) : now;
		OAuth2AccessToken token = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, accessToken, issued,
				now.plus(expiresIn));
		clients.saveAuthorizedClient(new OAuth2AuthorizedClient(registration(), userId, token,
				new OAuth2RefreshToken("refresh-" + userId, issued)), new TestingAuthenticationToken(userId, null));
	}

	/**
	 * Tokens for one user, signed in now, that need no refresh.
	 */
	public static UserTokens tokensOf(String userId, String accessToken) {
		ClientRegistrationRepository registrations = registrations();
		OAuth2AuthorizedClientService clients = new InMemoryOAuth2AuthorizedClientService(registrations);
		signIn(clients, userId, accessToken, Duration.ofMinutes(5));
		return new UserTokens(registrations, clients, OAuth2AuthorizedClientProviderBuilder.builder().refreshToken().build());
	}

}
