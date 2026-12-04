package org.tanzu.sdlc.host.deploy;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One-time URLs for builds: cloud-foundry-mcp fetches a build once, with the token in its
 * URL as its only credential (it sends no bearer). A token is good for one fetch, until
 * it expires or is revoked.
 */
final class BitsTokens {

	private final SecureRandom random = new SecureRandom();

	private final Map<String, Grant> grants = new ConcurrentHashMap<>();

	private final Clock clock;

	BitsTokens(Clock clock) {
		this.clock = clock;
	}

	/**
	 * A new token for the file.
	 */
	String issue(Path file, Duration ttl) {
		byte[] bytes = new byte[32];
		this.random.nextBytes(bytes);
		String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		this.grants.put(token, new Grant(file, this.clock.instant().plus(ttl)));
		this.grants.values().removeIf(grant -> grant.expired(this.clock.instant()));
		return token;
	}

	/**
	 * The file of a valid token, which is used up.
	 */
	Optional<Path> claim(String token) {
		Grant grant = this.grants.remove(token);
		return Optional.ofNullable(grant).filter(g -> !g.expired(this.clock.instant())).map(Grant::file);
	}

	void revoke(String token) {
		this.grants.remove(token);
	}

	private record Grant(Path file, Instant expiresAt) {

		boolean expired(Instant now) {
			return !now.isBefore(this.expiresAt);
		}

	}

}
