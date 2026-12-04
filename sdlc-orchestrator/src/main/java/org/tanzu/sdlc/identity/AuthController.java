package org.tanzu.sdlc.identity;

import org.jspecify.annotations.Nullable;

import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Who is signed in, for the UI. Answers without a session too, with where to sign in.
 */
@RestController
class AuthController {

	@GetMapping("/auth/status")
	AuthStatus status(@Nullable Authentication authentication, @Nullable CsrfToken csrf) {
		SignedInUser user = SignedInUser.ofNullable(authentication);
		LogoutForm logout = (user != null && csrf != null)
				? new LogoutForm(csrf.getParameterName(), csrf.getToken()) : null;
		return new AuthStatus(user != null, user, IdentityConfiguration.LOGIN_PATH, "/logout", logout);
	}

	/**
	 * @param user the signed-in user, null if there is none
	 * @param loginUrl where a browser signs in
	 * @param logoutUrl where the UI posts to sign out (with the CSRF token), which also
	 * ends the issuer's session
	 * @param logoutForm what the sign-out form posts, null without a user
	 */
	record AuthStatus(boolean authenticated, @Nullable SignedInUser user, String loginUrl, String logoutUrl,
			@Nullable LogoutForm logoutForm) {
	}

	/**
	 * The CSRF token of a sign-out form. Sign-out is a form the browser submits, not a call
	 * of the UI's HTTP client: it ends with redirects to the issuer and back. A form
	 * carries the token as a parameter, which must be the masked token, not the cookie's.
	 *
	 * @param parameter the parameter's name, {@code _csrf}
	 * @param token its value
	 */
	record LogoutForm(String parameter, String token) {
	}

}
