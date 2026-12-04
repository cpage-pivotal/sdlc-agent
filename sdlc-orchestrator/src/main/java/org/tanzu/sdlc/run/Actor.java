package org.tanzu.sdlc.run;

import java.util.Locale;

import com.fasterxml.jackson.annotation.JsonValue;
import org.tanzu.sdlc.pipeline.PipelineGraph;

/**
 * Who does something in a run, as the UI casts it: one avatar each.
 */
public enum Actor {

	/** Turns the ticket into a plan (the orchestrator's chat model). */
	TRIAGE,

	/** sdlc-coder. */
	CODER,

	/** sdlc-reviewer, the security review. */
	SECURITY,

	/** sdlc-reviewer, the standards review. */
	STANDARDS,

	/** sdlc-deployer. */
	DEPLOYER,

	/** The run's owner, deciding on the change. */
	APPROVER,

	/** The run itself: what no agent does (the pull request, cleanup, the run's own fate). */
	PIPELINE;

	@JsonValue
	public String id() {
		return name().toLowerCase(Locale.ROOT);
	}

	/**
	 * Who works in a node of the pipeline.
	 * @param node a node of the pipeline, or a branch of {@value PipelineGraph#REVIEWS}
	 */
	public static Actor ofNode(String node) {
		return switch (node) {
			case PipelineGraph.TRIAGE -> TRIAGE;
			case PipelineGraph.IMPLEMENT -> CODER;
			case PipelineGraph.DEPLOY -> DEPLOYER;
			case PipelineGraph.APPROVE -> APPROVER;
			default -> ofBranch(node);
		};
	}

	/**
	 * The reviewer of a branch of {@value PipelineGraph#REVIEWS}, or {@link #PIPELINE}.
	 */
	static Actor ofBranch(String branch) {
		if (SECURITY.id().equals(branch)) {
			return SECURITY;
		}
		if (STANDARDS.id().equals(branch)) {
			return STANDARDS;
		}
		return PIPELINE;
	}

}
