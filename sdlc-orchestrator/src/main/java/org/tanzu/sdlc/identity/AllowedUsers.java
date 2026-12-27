package org.tanzu.sdlc.identity;

import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;

import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.util.StringUtils;

/**
 * The users who may use the app, by email ({@code sdlc.identity.allowed-emails}). Signing
 * in is not enough: the issuer lets in anyone with an account at one of its identity
 * providers.
 *
 * <p>
 * Checked on every request, page or API, not only at sign-in. Only an email the issuer
 * has verified counts, since a user may be able to type any address into their profile.
 * An empty list allows nobody.
 */
final class AllowedUsers implements AuthorizationManager<RequestAuthorizationContext> {

	private static final Log logger = LogFactory.getLog(AllowedUsers.class);

	private final Set<String> emails;

	AllowedUsers(Collection<String> emails) {
		this.emails = emails.stream()
			.filter(StringUtils::hasText)
			.map(AllowedUsers::normalize)
			.collect(Collectors.toUnmodifiableSet());
		if (this.emails.isEmpty()) {
			logger.warn("sdlc.identity.allowed-emails (SDLC_ALLOWED_EMAILS) is empty: nobody can use the app");
		}
	}

	@Override
	public AuthorizationResult authorize(Supplier<? extends @Nullable Authentication> authentication,
			RequestAuthorizationContext context) {
		return new AuthorizationDecision(allows(authentication.get()));
	}

	boolean allows(@Nullable Authentication authentication) {
		return authentication != null && authentication.isAuthenticated()
				&& authentication.getPrincipal() instanceof OidcUser user
				&& Boolean.TRUE.equals(user.getEmailVerified()) && user.getEmail() != null
				&& this.emails.contains(normalize(user.getEmail()));
	}

	private static String normalize(String email) {
		return email.strip().toLowerCase(Locale.ROOT);
	}

}
