package org.tanzu.sdlc.identity;

/**
 * The user has no session here, or their tokens can no longer be refreshed: they have to
 * sign in again.
 */
public class SignInRequiredException extends RuntimeException {

	/** The failure code the UI and the API answer with. */
	public static final String CODE = "sign_in_required";

	public SignInRequiredException(String message) {
		super(message);
	}

	public SignInRequiredException(String message, Throwable cause) {
		super(message, cause);
	}

}
