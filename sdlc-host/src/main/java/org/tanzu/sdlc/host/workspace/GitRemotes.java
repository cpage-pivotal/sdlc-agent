package org.tanzu.sdlc.host.workspace;

import java.net.URI;
import java.util.List;

import org.tanzu.agent.a2a.failure.TaskFailedException;

import org.springframework.util.Assert;

/**
 * The repositories runs may clone and push to: the host does both as the user, with
 * their GitHub credential, so a request can't point it anywhere else.
 */
public final class GitRemotes {

	/** The failure code of a repository the host won't clone. */
	public static final String REPOSITORY_NOT_ALLOWED = "repository_not_allowed";

	private final List<String> allowedPrefixes;

	public GitRemotes(List<String> allowedPrefixes) {
		Assert.notEmpty(allowedPrefixes, "allowedPrefixes must not be empty");
		this.allowedPrefixes = List.copyOf(allowedPrefixes);
	}

	/**
	 * Checks a clone URL.
	 * @throws TaskFailedException {@value #REPOSITORY_NOT_ALLOWED} for a URL outside the
	 * allowed prefixes, or carrying credentials, a query or a fragment
	 */
	public String check(String cloneUrl) {
		URI uri;
		try {
			uri = URI.create(cloneUrl);
		}
		catch (IllegalArgumentException ex) {
			throw notAllowed(cloneUrl);
		}
		if (uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
				|| cloneUrl.contains("..")) {
			throw notAllowed(cloneUrl);
		}
		if (this.allowedPrefixes.stream().noneMatch(cloneUrl::startsWith)) {
			throw notAllowed(cloneUrl);
		}
		return cloneUrl;
	}

	private static TaskFailedException notAllowed(String cloneUrl) {
		return new TaskFailedException(REPOSITORY_NOT_ALLOWED,
				"This host does not work on " + URI.create(cloneUrl.replaceAll("[?#].*$", "")).getHost()
						+ " repositories, or the URL is not a plain clone URL.");
	}

}
