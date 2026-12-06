package org.tanzu.sdlc.identity;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2RefreshTokenGrantRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A user's access token, found by user id off any request, and refreshed when it expires:
 * what a run forwards to the hosts on every call.
 */
class UserTokensTests {

	private final ClientRegistrationRepository registrations = TestIdentity.registrations();

	private final OAuth2AuthorizedClientService clients = new InMemoryOAuth2AuthorizedClientService(
			this.registrations);

	private final List<String> refreshedWith = new CopyOnWriteArrayList<>();

	private OAuth2AccessTokenResponseClient<OAuth2RefreshTokenGrantRequest> issuer = request -> {
		this.refreshedWith.add(request.getRefreshToken().getTokenValue());
		return OAuth2AccessTokenResponse.withToken("fresh-" + this.refreshedWith.size())
			.tokenType(OAuth2AccessToken.TokenType.BEARER)
			.expiresIn(300)
			.refreshToken("refresh-u-1")
			.build();
	};

	private final UserTokens tokens = new UserTokens(this.registrations, this.clients,
			OAuth2AuthorizedClientProviderBuilder.builder()
				.refreshToken(refresh -> refresh.accessTokenResponseClient(request -> this.issuer.getTokenResponse(request)))
				.build());

	@Test
	void aValidTokenIsAnsweredAsItIs() {
		TestIdentity.signIn(this.clients, "u-1", "token-1", Duration.ofMinutes(5));

		assertThat(this.tokens.accessToken("u-1")).isEqualTo("token-1");
		assertThat(this.refreshedWith).isEmpty();
	}

	@Test
	void anExpiredTokenIsRefreshedAndKept() {
		TestIdentity.signIn(this.clients, "u-1", "token-1", Duration.ofSeconds(-10));

		assertThat(this.tokens.accessToken("u-1")).isEqualTo("fresh-1");
		assertThat(this.tokens.accessToken("u-1")).isEqualTo("fresh-1");
		assertThat(this.refreshedWith).containsExactly("refresh-u-1");
	}

	@Test
	void aTokenAboutToExpireIsRefreshedBeforeItIsSent() {
		// Within the provider's clock skew (60 s): a host would get it already expired.
		TestIdentity.signIn(this.clients, "u-1", "token-1", Duration.ofSeconds(30));

		assertThat(this.tokens.accessToken("u-1")).isEqualTo("fresh-1");
	}

	@Test
	void theBearerOfARunAsksOnEveryCall() {
		TestIdentity.signIn(this.clients, "u-1", "token-1", Duration.ofMinutes(5));
		Supplier<String> bearer = this.tokens.bearer("u-1");
		assertThat(bearer.get()).isEqualTo("token-1");

		TestIdentity.signIn(this.clients, "u-1", "token-2", Duration.ofMinutes(5));

		assertThat(bearer.get()).isEqualTo("token-2");
	}

	@Test
	void callersAtOnceShareOneRefreshOfARotatingToken() throws Exception {
		// As Keycloak with refresh token rotation: each refresh token works once
		Set<String> used = ConcurrentHashMap.newKeySet();
		this.issuer = request -> {
			String refreshToken = request.getRefreshToken().getTokenValue();
			if (!used.add(refreshToken)) {
				throw new OAuth2AuthorizationException(
						new OAuth2Error("invalid_grant", "Maximum allowed refresh token reuse exceeded", null));
			}
			this.refreshedWith.add(refreshToken);
			sleep(200);
			return OAuth2AccessTokenResponse.withToken("fresh-" + this.refreshedWith.size())
				.tokenType(OAuth2AccessToken.TokenType.BEARER)
				.expiresIn(300)
				.refreshToken("rotated-" + this.refreshedWith.size())
				.build();
		};
		TestIdentity.signIn(this.clients, "u-1", "token-1", Duration.ofSeconds(30));
		CyclicBarrier together = new CyclicBarrier(2);

		try (ExecutorService reviews = Executors.newVirtualThreadPerTaskExecutor()) {
			Future<String> security = reviews.submit(() -> {
				together.await();
				return this.tokens.accessToken("u-1");
			});
			Future<String> standards = reviews.submit(() -> {
				together.await();
				return this.tokens.accessToken("u-1");
			});

			assertThat(security.get(5, TimeUnit.SECONDS)).isEqualTo("fresh-1");
			assertThat(standards.get(5, TimeUnit.SECONDS)).isEqualTo("fresh-1");
		}
		assertThat(this.refreshedWith).containsExactly("refresh-u-1");
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	@Test
	void aUserWithoutTokensMustSignIn() {
		assertThatThrownBy(() -> this.tokens.accessToken("u-2")).isInstanceOf(SignInRequiredException.class);
	}

	@Test
	void aRefusedRefreshForgetsTheTokensAndAsksForSignIn() {
		TestIdentity.signIn(this.clients, "u-1", "token-1", Duration.ofSeconds(-10));
		this.issuer = request -> {
			throw new OAuth2AuthorizationException(new OAuth2Error("invalid_grant", "Session not active", null));
		};

		assertThatThrownBy(() -> this.tokens.accessToken("u-1")).isInstanceOf(SignInRequiredException.class)
			.hasMessageContaining("sign in again");
		assertThat(this.clients.<org.springframework.security.oauth2.client.OAuth2AuthorizedClient>loadAuthorizedClient(
				OidcRegistration.REGISTRATION_ID, "u-1"))
			.isNull();
	}

}
