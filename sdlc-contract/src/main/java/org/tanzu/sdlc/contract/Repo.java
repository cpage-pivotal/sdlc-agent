package org.tanzu.sdlc.contract;

import java.util.Objects;

/**
 * The repository a run changes.
 *
 * @param fullName {@code owner/name}, as GitHub names it
 * @param cloneUrl where the hosts clone it from and push to; each host only accepts
 * URLs under its configured prefixes
 * @param baseBranch the branch the run's changes start from, and the pull request's base
 */
public record Repo(String fullName, String cloneUrl, String baseBranch) {

	public Repo {
		Contract.requireText(fullName, "fullName");
		Contract.requireText(cloneUrl, "cloneUrl");
		Contract.requireText(baseBranch, "baseBranch");
		if (fullName.indexOf('/') <= 0 || fullName.endsWith("/")) {
			throw new IllegalArgumentException("fullName must be owner/name, got '" + fullName + "'");
		}
	}

	/**
	 * A GitHub repository, cloned over HTTPS.
	 */
	public static Repo github(String fullName, String baseBranch) {
		return new Repo(fullName, "https://github.com/" + Objects.requireNonNull(fullName) + ".git", baseBranch);
	}

	/**
	 * The repository's name, without its owner.
	 */
	public String name() {
		return this.fullName.substring(this.fullName.lastIndexOf('/') + 1);
	}

}
