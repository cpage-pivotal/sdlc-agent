package org.tanzu.sdlc.contract;

/**
 * A review of one commit of the run's branch.
 *
 * @param kind which review, and so which reviewer
 * @param repo the repository
 * @param headSha the commit to review
 * @param plan what the change is meant to do, so the reviewer can judge it against that
 * @param changeSummary what the coder says it did
 */
public record ReviewRequest(ReviewKind kind, Repo repo, String headSha, Plan plan, String changeSummary) {

	public ReviewRequest {
		Contract.requireText(headSha, "headSha");
		changeSummary = (changeSummary != null) ? changeSummary : "";
	}

}
