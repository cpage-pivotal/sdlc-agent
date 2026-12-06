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
 * Short-lived URLs for builds: cloud-foundry-mcp fetches a build for each push, with the
 * token in its URL as its only credential (it sends no bearer). A token is good for a
 * few fetches, until it expires or is revoked: the deployer's turn revokes it when it
 * ends.
 *
 * <p>
 * A token used to be good for one fetch, and cloud-foundry-mcp downloads the build
 * before Cloud Foundry checks the push: a push it refused (a buildpack the foundation
 * doesn't have, in run {@code xh53pmgpdohz}) spent the URL, and the agent's corrected
 * push got a 404.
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
	 * @param fetches how many times it may be claimed
	 */
	String issue(Path file, Duration ttl, int fetches) {
		byte[] bytes = new byte[32];
		this.random.nextBytes(bytes);
		String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		this.grants.put(token, new Grant(file, this.clock.instant().plus(ttl), Math.max(1, fetches)));
		this.grants.values().removeIf(grant -> grant.expired(this.clock.instant()));
		return token;
	}

	/**
	 * The file of a valid token, which has one fetch fewer left.
	 */
	Optional<Path> claim(String token) {
		Instant now = this.clock.instant();
		Grant[] claimed = new Grant[1];
		this.grants.computeIfPresent(token, (t, grant) -> {
			if (grant.expired(now)) {
				return null;
			}
			claimed[0] = grant;
			return (grant.fetches() > 1) ? grant.fetched() : null;
		});
		return Optional.ofNullable(claimed[0]).map(Grant::file);
	}

	void revoke(String token) {
		this.grants.remove(token);
	}

	private record Grant(Path file, Instant expiresAt, int fetches) {

		Grant fetched() {
			return new Grant(this.file, this.expiresAt, this.fetches - 1);
		}

		boolean expired(Instant now) {
			return !now.isBefore(this.expiresAt);
		}

	}

}
