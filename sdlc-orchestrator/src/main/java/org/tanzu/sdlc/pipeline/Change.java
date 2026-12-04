package org.tanzu.sdlc.pipeline;

import org.tanzu.sdlc.contract.ChangeSummary;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.ReviewRequest;

/**
 * What a coder turn left on the run's branch: the output of the {@code implement} node,
 * and what the reviewers review.
 *
 * @param round the turn
 * @param summary the commit it pushed, and what changed
 */
public record Change(Round round, ChangeSummary summary) {

	public Plan plan() {
		return this.round.plan();
	}

	/**
	 * What the reviewer of the given kind is sent.
	 */
	public ReviewRequest reviewRequest(ReviewKind kind) {
		return new ReviewRequest(kind, plan().repo(), this.summary.headSha(), plan(), this.summary.summary());
	}

}
