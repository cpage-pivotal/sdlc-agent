package org.tanzu.sdlc.run;

/**
 * Where a run is.
 */
public enum RunStatus {

	/** Executing now: started, resumed or retried. */
	RUNNING,

	/** Stopped for its owner's decision on the change. */
	AWAITING_APPROVAL,

	/** Approved: the pull request is open. */
	SUCCEEDED,

	/** The approver rejected the change: no pull request. */
	REJECTED,

	/** A stage failed; it can be retried from the last checkpoint. */
	FAILED,

	/** Cancelled by its owner; it can be retried from the last checkpoint. */
	CANCELLED,

	/** Ended for good by its owner: the hosts released it and its checkpoint is gone. */
	DISCARDED;

	/**
	 * Whether nothing more can happen to the run.
	 */
	public boolean isFinal() {
		return this == SUCCEEDED || this == REJECTED || this == DISCARDED;
	}

	/**
	 * Whether the run can go on from its last checkpoint.
	 */
	public boolean canRetry() {
		return this == FAILED || this == CANCELLED;
	}

	/**
	 * Whether the run can be ended for good.
	 */
	public boolean canDiscard() {
		return this == FAILED || this == CANCELLED || this == AWAITING_APPROVAL;
	}

}
