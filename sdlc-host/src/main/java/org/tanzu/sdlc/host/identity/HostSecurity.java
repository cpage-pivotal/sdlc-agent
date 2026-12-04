package org.tanzu.sdlc.host.identity;

import jakarta.servlet.DispatcherType;
import org.tanzu.agent.a2a.server.A2aJsonRpcController;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.SupplierJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

/**
 * The host as an OAuth2 resource server. Every call carries the user's token, forwarded
 * by the orchestrator, except:
 * <ul>
 * <li>the agent card, which the orchestrator reads before it has a user;</li>
 * <li>the bits a dev deployment is pushed from, which cloud-foundry-mcp fetches with the
 * one-time token in their URL (deployer only);</li>
 * <li>health;</li>
 * <li>the {@code ASYNC} and {@code ERROR} dispatches that end a streamed A2A
 * response.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(IdentityProperties.class)
class HostSecurity {

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
		return http
			.authorizeHttpRequests(requests -> requests.dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR)
				.permitAll()
				.requestMatchers(A2aJsonRpcController.AGENT_CARD_PATH, "/bits/*", "/actuator/health/**",
						"/actuator/health")
				.permitAll()
				.anyRequest()
				.authenticated())
			.oauth2ResourceServer(server -> server.jwt(Customizer.withDefaults()))
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.csrf(csrf -> csrf.disable())
			.build();
	}

	/**
	 * Keycloak's tokens, checked for the issuer and for the orchestrator as their
	 * authorized party. The issuer's keys are looked up on the first call, so the host
	 * starts without the issuer being reachable.
	 */
	@Bean
	JwtDecoder jwtDecoder(IdentityProperties properties) {
		return new SupplierJwtDecoder(() -> {
			String issuer = properties.issuerUri();
			Assert.state(StringUtils.hasText(issuer), "sdlc.identity.issuer-uri (OIDC_ISSUER_URI) is not set");
			NimbusJwtDecoder decoder = NimbusJwtDecoder.withIssuerLocation(issuer).build();
			decoder.setJwtValidator(validator(issuer, properties.orchestratorClientId()));
			return decoder;
		});
	}

	/**
	 * The checks every token passes: the default ones (expiry, not before), the issuer and
	 * the authorized party.
	 */
	static OAuth2TokenValidator<Jwt> validator(String issuer, String orchestratorClientId) {
		return new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer),
				new AuthorizedParty(orchestratorClientId));
	}

}
