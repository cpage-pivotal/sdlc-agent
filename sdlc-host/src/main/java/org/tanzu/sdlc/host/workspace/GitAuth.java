package org.tanzu.sdlc.host.workspace;

import org.jspecify.annotations.Nullable;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;

/**
 * The user's GitHub token for one git call, held in memory only: nothing is written to
 * the clone's configuration, where the agent could read it.
 *
 * @param token the token, or null for an anonymous call (a public repository, or a host
 * without a broker)
 */
public record GitAuth(@Nullable String token) {

	public static GitAuth anonymous() {
		return new GitAuth(null);
	}

	@Nullable CredentialsProvider credentials() {
		return (this.token != null) ? new UsernamePasswordCredentialsProvider("x-access-token", this.token) : null;
	}

	@Override
	public String toString() {
		return (this.token != null) ? "GitAuth[token]" : "GitAuth[anonymous]";
	}

}
