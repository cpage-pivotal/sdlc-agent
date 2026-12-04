package org.tanzu.sdlc.pipeline;

import org.jspecify.annotations.Nullable;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.sdlc.contract.DeployResult;

/**
 * A reviewed change and its dev deployment: the output of the {@code deploy} node, and
 * what the approver decides on.
 *
 * @param reviewed the change and its reviews
 * @param deploy how the dev deployment went, absent if the deployer failed
 * @param deployFailure why the deployer failed, if it did. A failed deployment doesn't
 * stop the run: the approver can still read the change.
 */
public record Candidate(Reviewed reviewed, @Nullable DeployResult deploy, @Nullable FailureReason deployFailure) {

	/**
	 * What the approver is shown.
	 */
	public ApprovalPacket packet() {
		Change change = this.reviewed.change();
		return new ApprovalPacket(change.plan(), change.summary(), change.round().iteration(),
				this.reviewed.verdict(), this.deploy, this.deployFailure);
	}

}
