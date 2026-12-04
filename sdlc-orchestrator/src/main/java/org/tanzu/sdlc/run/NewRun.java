package org.tanzu.sdlc.run;

import org.jspecify.annotations.Nullable;

/**
 * What a run is started from: an open issue of the repository, or free text.
 *
 * @param repository {@code owner/name}
 * @param baseBranch the branch to start from, the repository's default if absent
 * @param issue the number of the issue, or
 * @param text a description of the change
 */
public record NewRun(String repository, @Nullable String baseBranch, @Nullable Integer issue, @Nullable String text) {

	/**
	 * @throws IllegalArgumentException unless the request names a repository and exactly
	 * one of an issue or a text
	 */
	void validate() {
		if (this.repository == null || this.repository.isBlank()) {
			throw new IllegalArgumentException("Name the repository, owner/name");
		}
		boolean hasText = this.text != null && !this.text.isBlank();
		if ((this.issue != null) == hasText) {
			throw new IllegalArgumentException("Start from an issue or from a description, not both or neither");
		}
		if (this.issue != null && this.issue < 1) {
			throw new IllegalArgumentException("Not an issue number: " + this.issue);
		}
	}

}
