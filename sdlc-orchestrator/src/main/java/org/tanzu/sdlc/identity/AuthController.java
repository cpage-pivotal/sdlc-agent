package org.tanzu.sdlc.identity;

import org.jspecify.annotations.Nullable;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Who is signed in, for the UI. Answers without a session too, with where to sign in.
 */
@RestController
class AuthController {

	@GetMapping("/auth/status")
	AuthStatus status(@Nullable Authentication authentication) {
		SignedInUser user = SignedInUser.ofNullable(authentication);
		return new AuthStatus(user != null, user, IdentityConfiguration.LOGIN_PATH, "/logout");
	}

	/**
	 * @param user the signed-in user, null if there is none
	 * @param loginUrl where a browser signs in
	 * @param logoutUrl where the UI posts to sign out (with the CSRF token), which also
	 * ends the issuer's session
	 */
	record AuthStatus(boolean authenticated, @Nullable SignedInUser user, String loginUrl, String logoutUrl) {
	}

}
