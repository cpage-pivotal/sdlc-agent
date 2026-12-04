package org.tanzu.sdlc.identity;

import java.util.function.Supplier;

import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProvider;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.util.Assert;

/**
 * Each signed-in user's access token, refreshed when it is about to expire.
 *
 * <p>
 * The tokens are the ones the user's sign-in stored, looked up by user id rather than
 * from a request: a run calls the hosts from its own threads, long after the request that
 * started it. Every call asks again, so a run that outlives one access token sends the
 * next. A refresh the issuer refuses (the user's session ended, or was revoked) forgets
 * the user's tokens, and the user has to sign in again.
 *
 * <p>
 * Tokens live in memory: after a restart, a user signs in again before their runs can go
 * on.
 */
public class UserTokens {

	private final AuthorizedClientServiceOAuth2AuthorizedClientManager manager;

	public UserTokens(ClientRegistrationRepository registrations, OAuth2AuthorizedClientService clients,
			OAuth2AuthorizedClientProvider provider) {
		this.manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, clients);
		this.manager.setAuthorizedClientProvider(provider);
	}

	/**
	 * The user's current access token, refreshed first if it is about to expire.
	 * @param userId the user's id, their principal name
	 * @throws SignInRequiredException if the user has no tokens here, or they could not be
	 * refreshed
	 */
	public String accessToken(String userId) {
		Assert.hasText(userId, "userId must not be empty");
		OAuth2AuthorizedClient client;
		try {
			client = this.manager.authorize(OAuth2AuthorizeRequest.withClientRegistrationId(OidcRegistration.REGISTRATION_ID)
				.principal(userId)
				.build());
		}
		catch (OAuth2AuthorizationException ex) {
			throw new SignInRequiredException("Your session has ended: sign in again", ex);
		}
		if (client == null) {
			throw new SignInRequiredException("Sign in again: there is no session for you here");
		}
		return client.getAccessToken().getTokenValue();
	}

	/**
	 * The user's token for every call of a run, asked for on each call: what the A2A
	 * clients forward to the hosts as the bearer.
	 */
	public Supplier<String> bearer(String userId) {
		Assert.hasText(userId, "userId must not be empty");
		return () -> accessToken(userId);
	}

}
