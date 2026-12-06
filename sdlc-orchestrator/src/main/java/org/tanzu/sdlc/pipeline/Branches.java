package org.tanzu.sdlc.pipeline;

/**
 * Deletes a run's branch, as the user: GitHub's, in the application.
 */
@FunctionalInterface
public interface Branches {

	/**
	 * Deletes the branch; one already gone is no error.
	 */
	void delete(String userId, String repository, String branch);

}
