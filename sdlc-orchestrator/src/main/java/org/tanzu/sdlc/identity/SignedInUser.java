package org.tanzu.sdlc.identity;

import java.util.Objects;

import org.jspecify.annotations.Nullable;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.user.OAuth2User;

/**
 * The user behind a request.
 *
 * @param id the stable id, the token's {@code sub}: the principal name, and the id the
 * hosts and the broker know the user by
 * @param username the user's login name ({@code preferred_username})
 * @param displayName the name to show
 * @param email the user's email, empty if the issuer gave none
 */
public record SignedInUser(String id, String username, String displayName, String email) {

	/**
	 * The signed-in user of a request.
	 * @throws SignInRequiredException if the request has no signed-in user
	 */
	public static SignedInUser of(@Nullable Authentication authentication) {
		SignedInUser user = ofNullable(authentication);
		if (user == null) {
			throw new SignInRequiredException("Sign in first");
		}
		return user;
	}

	/**
	 * The signed-in user of a request, or null.
	 */
	static @Nullable SignedInUser ofNullable(@Nullable Authentication authentication) {
		if (authentication == null || !authentication.isAuthenticated()
				|| authentication instanceof AnonymousAuthenticationToken) {
			return null;
		}
		String id = authentication.getName();
		if (authentication.getPrincipal() instanceof OAuth2User user) {
			String username = Objects.requireNonNullElse(user.<String>getAttribute("preferred_username"), id);
			String name = Objects.requireNonNullElse(user.<String>getAttribute("name"), username);
			String email = Objects.requireNonNullElse(user.<String>getAttribute("email"), "");
			return new SignedInUser(id, username, name, email);
		}
		return new SignedInUser(id, id, id, "");
	}

}
