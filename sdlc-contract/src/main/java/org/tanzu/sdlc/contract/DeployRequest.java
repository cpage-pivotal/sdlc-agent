package org.tanzu.sdlc.contract;

/**
 * A dev deployment of one commit of the run's branch, for the approver to try.
 *
 * @param repo the repository
 * @param headSha the commit to deploy
 */
public record DeployRequest(Repo repo, String headSha) {

	public DeployRequest {
		Contract.requireText(headSha, "headSha");
	}

}
