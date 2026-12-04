package org.tanzu.agent.a2a.server;

import java.security.Principal;
import java.util.Optional;

import org.a2aproject.sdk.server.auth.User;
import org.jspecify.annotations.Nullable;

/**
 * Who called an A2A agent: the authenticated principal of the HTTP request, as Spring
 * Security left it (a {@code JwtAuthenticationToken} for a resource server).
 *
 * @param name the principal's name ({@code sub} for a JWT)
 * @param principal the principal, absent for a caller the server didn't authenticate
 */
public record A2aCaller(String name, @Nullable Principal principal) {

	/**
	 * The principal, as the given type if it is one.
	 */
	public <P extends Principal> Optional<P> principal(Class<P> type) {
		return Optional.ofNullable(this.principal).filter(type::isInstance).map(type::cast);
	}

	static A2aCaller of(User user) {
		if (user instanceof PrincipalUser(Principal principal)) {
			return new A2aCaller(principal.getName(), principal);
		}
		return new A2aCaller(user.getUsername(), null);
	}

}
