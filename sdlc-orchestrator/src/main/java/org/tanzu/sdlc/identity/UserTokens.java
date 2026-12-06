package org.tanzu.sdlc.identity;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;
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
 * One user's tokens are refreshed by one caller at a time. The issuer rotates refresh
 * tokens and refuses one used twice, so two callers that found the same token about to
 * expire (a run's parallel reviews, or a page's request during a run's call) would each
 * refresh it, and the second refusal would forget the user's tokens and fail the run. A
 * caller that waited finds the token the first one stored, fresh. The lock is a
 * {@link ReentrantLock}: run threads are virtual, and a refresh is a blocking call.
 *
 * <p>
 * Tokens live in memory: after a restart, a user signs in again before their runs can go
 * on.
 */
public class UserTokens {

	private final AuthorizedClientServiceOAuth2AuthorizedClientManager manager;

	private final ConcurrentMap<String, ReentrantLock> refreshing = new ConcurrentHashMap<>();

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
		ReentrantLock lock = this.refreshing.computeIfAbsent(userId, id -> new ReentrantLock());
		lock.lock();
		try {
			client = this.manager.authorize(OAuth2AuthorizeRequest.withClientRegistrationId(OidcRegistration.REGISTRATION_ID)
				.principal(userId)
				.build());
		}
		catch (OAuth2AuthorizationException ex) {
			throw new SignInRequiredException("Your session has ended: sign in again", ex);
		}
		finally {
			lock.unlock();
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
