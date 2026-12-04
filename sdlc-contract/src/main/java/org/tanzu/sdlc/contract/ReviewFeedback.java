package org.tanzu.sdlc.contract;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * Why the change goes back to the coder: the reviewers' findings, or the approver's
 * comment when they asked for changes.
 *
 * @param iteration which round of changes this asks for, from 1
 * @param findings what the reviewers found
 * @param comment what the approver asked for, absent when the reviewers sent the change
 * back
 */
public record ReviewFeedback(int iteration, List<Finding> findings, @Nullable String comment) {

	public ReviewFeedback {
		if (iteration < 1) {
			throw new IllegalArgumentException("iteration must be at least 1, got " + iteration);
		}
		findings = Contract.listOf(findings);
	}

}
