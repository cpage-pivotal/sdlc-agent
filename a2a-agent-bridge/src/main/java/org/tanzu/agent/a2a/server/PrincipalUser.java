package org.tanzu.agent.a2a.server;

import java.security.Principal;

import org.a2aproject.sdk.server.auth.User;
import org.jspecify.annotations.Nullable;

/**
 * The SDK's view of an authenticated HTTP caller. The servlet request's principal is the
 * one Spring Security authenticated, so the bridge needs no Spring Security API of its
 * own.
 *
 * @param principal the request's principal
 */
record PrincipalUser(Principal principal) implements User {

	/** The attribute under which {@link #getAttribute(String)} answers the principal. */
	static final String PRINCIPAL = "principal";

	@Override
	public boolean isAuthenticated() {
		return true;
	}

	@Override
	public String getUsername() {
		return this.principal.getName();
	}

	@Override
	public @Nullable Object getAttribute(String key) {
		return PRINCIPAL.equals(key) ? this.principal : null;
	}

}
