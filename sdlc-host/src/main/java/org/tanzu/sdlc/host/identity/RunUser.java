package org.tanzu.sdlc.host.identity;

import java.util.Objects;

import org.springaicommunity.acp.harness.session.SessionPrincipal;
import org.tanzu.agent.a2a.server.A2aCaller;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * The user a run is for: who the orchestrator forwarded the token of.
 *
 * @param id the user's stable id, the token's {@code sub}
 * @param accessToken the token itself, which the broker takes as the subject of a
 * delegation
 * @param displayName the user's name, for the commits made as them
 * @param email the user's email, for the commits made as them
 */
public record RunUser(String id, String accessToken, String displayName, String email) {

	/**
	 * The caller of an A2A task, authenticated by the resource server.
	 * @throws IllegalStateException if the caller wasn't authenticated with a JWT
	 */
	public static RunUser of(A2aCaller caller) {
		return caller.principal(JwtAuthenticationToken.class)
			.map(RunUser::of)
			.orElseThrow(() -> new IllegalStateException("The A2A caller was not authenticated with a JWT"));
	}

	/**
	 * The caller of a REST request, authenticated by the resource server.
	 * @throws IllegalStateException if the caller wasn't authenticated with a JWT
	 */
	public static RunUser of(Authentication authentication) {
		if (authentication instanceof JwtAuthenticationToken jwt) {
			return of(jwt);
		}
		throw new IllegalStateException("The caller was not authenticated with a JWT");
	}

	private static RunUser of(JwtAuthenticationToken authentication) {
		Jwt jwt = authentication.getToken();
		String id = jwt.getSubject();
		String username = Objects.requireNonNullElse(jwt.getClaimAsString("preferred_username"), id);
		String name = Objects.requireNonNullElse(jwt.getClaimAsString("name"), username);
		String email = Objects.requireNonNullElse(jwt.getClaimAsString("email"), username + "@users.noreply.sdlc");
		return new RunUser(id, jwt.getTokenValue(), name, email);
	}

	/**
	 * Who the run's ACP sessions belong to, and whose MCP credentials they get.
	 */
	public SessionPrincipal principal() {
		return SessionPrincipal.of(this.id);
	}

	/**
	 * Never the token.
	 */
	@Override
	public String toString() {
		return "RunUser[id=" + this.id + "]";
	}

}
