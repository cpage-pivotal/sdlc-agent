package org.tanzu.sdlc.triage;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.ticket.Ticket;

import org.springframework.ai.agent.ExecutionContext;

/**
 * The pipeline's first step: a ticket in, the coder's brief out.
 */
@FunctionalInterface
public interface Triage {

	/**
	 * The plan for a ticket.
	 * @param ticket what the run starts from
	 * @param context the {@code triage} node's context, for an agent run as a subagent of
	 * the pipeline (its events then belong to the run)
	 */
	Plan plan(Ticket ticket, ExecutionContext context);

	/**
	 * What triage runs with, for the run to record; null when that isn't known.
	 */
	default @Nullable AgentProfile profile() {
		return null;
	}

}
