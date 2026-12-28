package org.tanzu.sdlc.identity;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Objects;

import jakarta.servlet.DispatcherType;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.broker.CredentialBroker;
import org.tanzu.sdlc.broker.HttpCredentialBroker;
import org.tanzu.sdlc.broker.InstanceIdentity;
import org.tanzu.sdlc.contract.Role;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.pem.PemContent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.AuthenticatedPrincipalOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.util.StringUtils;

/**
 * Sign-in, the users' tokens, and the credential broker.
 *
 * <p>
 * Every page needs a signed-in user; a browser without one is sent to the issuer. The API
 * ({@code /api/**}) answers 401 instead, and {@code /auth/status} tells the UI who is
 * signed in. A signed-in user who isn't on the allow list ({@link AllowedUsers}) gets 403
 * from both. The UI's state-changing calls carry the CSRF token from the
 * {@code XSRF-TOKEN} cookie, as Angular's HTTP client sends it.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ IdentityProperties.class, BrokerProperties.class })
class IdentityConfiguration {

	/** Where a browser starts signing in. */
	static final String LOGIN_PATH = "/oauth2/authorization/" + OidcRegistration.REGISTRATION_ID;

	private static final Log logger = LogFactory.getLog(IdentityConfiguration.class);

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, ClientRegistrationRepository registrations,
			IdentityProperties properties) throws Exception {
		AllowedUsers allowedUsers = new AllowedUsers(properties.allowedEmails());
		OidcClientInitiatedLogoutSuccessHandler logout = new OidcClientInitiatedLogoutSuccessHandler(registrations);
		logout.setPostLogoutRedirectUri("{baseUrl}/");
		return http
			.authorizeHttpRequests(requests -> requests
				// The dispatches that end a streamed response, and error pages
				.dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR)
				.permitAll()
				.requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info", "/auth/status",
						"/favicon.ico")
				.permitAll()
				.anyRequest()
				.access(allowedUsers))
			// The API answers 401; anything else is a page, whatever the browser accepts.
			.exceptionHandling(exceptions -> exceptions
				.defaultAuthenticationEntryPointFor(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
						PathPatternRequestMatcher.pathPattern("/api/**"))
				.defaultAuthenticationEntryPointFor(new LoginUrlAuthenticationEntryPoint(LOGIN_PATH),
						AnyRequestMatcher.INSTANCE)
				.accessDeniedHandler(new NotAllowedPage(allowedUsers)))
			// Explicit: the registration is discovered lazily, so Spring can't list it on a
			// generated login page.
			.oauth2Login(login -> login.loginPage(LOGIN_PATH).defaultSuccessUrl("/", true))
			.logout(out -> out.logoutSuccessHandler(logout))
			.csrf(csrf -> csrf.spa())
			.build();
	}

	@Bean
	ClientRegistrationRepository clientRegistrations(IdentityProperties properties) {
		return OidcRegistration.discover(properties);
	}

	@Bean
	OAuth2AuthorizedClientService authorizedClientService(ClientRegistrationRepository registrations) {
		return new InMemoryOAuth2AuthorizedClientService(registrations);
	}

	/**
	 * Where sign-in stores a user's tokens: by principal name, so that {@link UserTokens}
	 * finds them outside the request. Each sign-in logs whether offline access was granted.
	 */
	@Bean
	OAuth2AuthorizedClientRepository authorizedClientRepository(OAuth2AuthorizedClientService clients) {
		return new OfflineAccessCheck(new AuthenticatedPrincipalOAuth2AuthorizedClientRepository(clients));
	}

	@Bean
	UserTokens userTokens(ClientRegistrationRepository registrations, OAuth2AuthorizedClientService clients) {
		return new UserTokens(registrations, clients,
				OAuth2AuthorizedClientProviderBuilder.builder().refreshToken().build());
	}

	@Bean
	@Conditional(BrokerConfigured.class)
	CredentialBroker credentialBroker(BrokerProperties properties) {
		return HttpCredentialBroker.connect(Objects.requireNonNull(properties.baseUrl()),
				IdentityConfiguration::instanceIdentity, properties.tls().allowInternalHostnameMismatch());
	}

	/** Reads the app's CF instance identity, whose key may be in PKCS#1, SEC 1 or PKCS#8. */
	static InstanceIdentity instanceIdentity(Path certificates, Path privateKey) throws IOException {
		return new InstanceIdentity(PemContent.load(certificates).getCertificates(),
				Objects.requireNonNull(PemContent.load(privateKey).getPrivateKey()));
	}

	@Bean
	UserCredentials userCredentials(ObjectProvider<CredentialBroker> broker, UserTokens tokens,
			IdentityProperties identity, BrokerProperties properties) {
		CredentialBroker available = broker.getIfAvailable();
		if (available == null) {
			logger.warn("broker.base-url (BROKER_BASE_URL) is not set: GitHub is called anonymously, "
					+ "and no grants are checked before a run");
		}
		return new UserCredentials(available, delegations(available, tokens), identity.brokerSystems(),
				properties.urlForBrowser());
	}

	@Bean
	GrantCheck grantCheck(ObjectProvider<CredentialBroker> broker, UserTokens tokens, BrokerProperties properties) {
		CredentialBroker available = broker.getIfAvailable();
		return new GrantCheck(tokens, available, delegations(available, tokens), Role.allBrokerSystems(),
				properties.urlForBrowser());
	}

	private static @Nullable Delegations delegations(@Nullable CredentialBroker broker, UserTokens tokens) {
		return (broker != null) ? new Delegations(broker, tokens, Clock.systemUTC()) : null;
	}

	/**
	 * {@code @ConditionalOnProperty} treats an empty value as present, and the app sets
	 * {@code broker.base-url=${BROKER_BASE_URL:}}, so require text instead.
	 */
	static final class BrokerConfigured implements Condition {

		@Override
		public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
			return StringUtils.hasText(context.getEnvironment().getProperty("broker.base-url"));
		}

	}

}
