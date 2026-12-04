package org.tanzu.sdlc.pipeline;

import java.util.List;

import org.jspecify.annotations.Nullable;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.sdlc.contract.ChangeSummary;
import org.tanzu.sdlc.contract.DeployResult;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.contract.SkillVersion;

/**
 * What the approver is shown when the run stops for their decision: the payload of the
 * {@code approve} interrupt. The diff itself is the UI's to fetch (GitHub's compare of
 * the plan's base branch and the change's branch, as the user).
 *
 * @param plan what the run set out to do
 * @param change the commit up for approval
 * @param iteration how many rounds of changes it took
 * @param verdict the reviews of that commit, with the rule each finding cites
 * @param deploy the dev deployment, absent if the deployer failed
 * @param deployFailure why the deployer failed, if it did
 */
public record ApprovalPacket(Plan plan, ChangeSummary change, int iteration, ReviewVerdict verdict,
		@Nullable DeployResult deploy, @Nullable FailureReason deployFailure) {

	/**
	 * Whether findings that should have blocked the change are still open: the reviewers
	 * sent it back as many times as the pipeline allows.
	 */
	public boolean unresolved() {
		return this.verdict.blocking();
	}

	/**
	 * The standards the change was reviewed against, e.g.
	 * {@code org-standards@8ae7aaf85bd1}.
	 */
	public List<String> standards() {
		return this.verdict.skills().stream().map(SkillVersion::describe).toList();
	}

}
