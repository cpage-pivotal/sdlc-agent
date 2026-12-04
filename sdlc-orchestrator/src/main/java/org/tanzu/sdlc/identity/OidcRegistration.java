package org.tanzu.sdlc.identity;

import java.util.function.Supplier;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;

import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ClientRegistrations;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.oidc.IdTokenClaimNames;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

/**
 * The one sign-in registration, {@value #REGISTRATION_ID}, discovered from the issuer on
 * first use rather than at startup: the orchestrator starts, and serves health, while the
 * issuer is unreachable, as the hosts do with their lazy JWT decoder. A failed discovery
 * is retried on the next sign-in.
 *
 * <p>
 * The principal name is the token's {@code sub}: the id the hosts and the broker know the
 * user by, and the key of the user's tokens and runs here.
 */
public final class OidcRegistration implements ClientRegistrationRepository {

	/** The registration id, which names the login path {@code /oauth2/authorization/sso}. */
	public static final String REGISTRATION_ID = "sso";

	private static final Log logger = LogFactory.getLog(OidcRegistration.class);

	private final Supplier<ClientRegistration> discovery;

	private volatile @Nullable ClientRegistration registration;

	OidcRegistration(Supplier<ClientRegistration> discovery) {
		this.discovery = discovery;
	}

	/**
	 * The registration from the issuer's {@code openid-configuration}.
	 */
	static OidcRegistration discover(IdentityProperties properties) {
		return new OidcRegistration(() -> {
			Assert.state(StringUtils.hasText(properties.issuerUri()), "sdlc.identity.issuer-uri (OIDC_ISSUER_URI) is not set");
			Assert.state(StringUtils.hasText(properties.clientId()), "sdlc.identity.client-id (OIDC_CLIENT_ID) is not set");
			ClientRegistration registration = ClientRegistrations.fromIssuerLocation(properties.issuerUri())
				.registrationId(REGISTRATION_ID)
				.clientId(properties.clientId())
				.clientSecret(properties.clientSecret())
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
				.scope(properties.scopes())
				.userNameAttributeName(IdTokenClaimNames.SUB)
				.build();
			logger.info("Sign-in registered with " + properties.issuerUri() + " as client " + properties.clientId());
			return registration;
		});
	}

	@Override
	public @Nullable ClientRegistration findByRegistrationId(String registrationId) {
		if (!REGISTRATION_ID.equals(registrationId)) {
			return null;
		}
		ClientRegistration current = this.registration;
		if (current == null) {
			synchronized (this) {
				current = this.registration;
				if (current == null) {
					current = this.discovery.get();
					this.registration = current;
				}
			}
		}
		return current;
	}

}
