package org.tanzu.sdlc.pipeline;

import org.tanzu.agent.a2a.failure.FailureReason;

/**
 * How a run's execution ended: for good, or until someone acts on it.
 */
public sealed interface RunEnd {

	/** The pipeline ran to its end: a pull request, or a rejected change. */
	record Completed(PipelineOutcome outcome) implements RunEnd {
	}

	/** The run waits for the approver; resumed by {@link PipelineRunner#resume}. */
	record AwaitingApproval(ApprovalPacket packet) implements RunEnd {
	}

	/**
	 * The run failed; {@link PipelineRunner#retry} goes on from its last checkpoint.
	 */
	record Failed(FailureReason reason) implements RunEnd {
	}

	/** The run was cancelled. */
	record Cancelled() implements RunEnd {
	}

}
