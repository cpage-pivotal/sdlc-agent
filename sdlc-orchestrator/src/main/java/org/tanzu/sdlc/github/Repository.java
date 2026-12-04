package org.tanzu.sdlc.github;

import org.tanzu.sdlc.contract.Repo;

/**
 * A repository, as the user sees it.
 *
 * @param fullName {@code owner/name}
 * @param defaultBranch the branch a run starts from unless told otherwise
 * @param cloneUrl the HTTPS URL the hosts clone
 * @param htmlUrl the repository's page
 * @param visibility {@code public}, {@code private} or {@code internal}
 * @param canPush whether the user may push to it, which a run needs (its branch)
 */
public record Repository(String fullName, String defaultBranch, String cloneUrl, String htmlUrl, String visibility,
		boolean canPush) {

	/**
	 * The repository a run changes, starting from the given branch.
	 */
	public Repo repo(String baseBranch) {
		return new Repo(this.fullName, this.cloneUrl, baseBranch);
	}

	/**
	 * The repository a run changes, starting from its default branch.
	 */
	public Repo repo() {
		return repo(this.defaultBranch);
	}

}
