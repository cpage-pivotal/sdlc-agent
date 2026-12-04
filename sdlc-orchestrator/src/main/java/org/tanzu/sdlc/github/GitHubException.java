package org.tanzu.sdlc.github;

/**
 * GitHub refused a call, or failed it.
 */
public class GitHubException extends RuntimeException {

	private final int status;

	public GitHubException(int status, String message) {
		super(message);
		this.status = status;
	}

	/**
	 * GitHub's HTTP status.
	 */
	public int status() {
		return this.status;
	}

}
