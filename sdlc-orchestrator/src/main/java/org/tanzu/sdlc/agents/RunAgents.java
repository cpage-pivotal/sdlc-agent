package org.tanzu.sdlc.agents;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.contract.AgentAnswer;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.contract.AgentQuestion;
import org.tanzu.sdlc.contract.ChangeSummary;
import org.tanzu.sdlc.contract.DeployRequest;
import org.tanzu.sdlc.contract.DeployResult;
import org.tanzu.sdlc.contract.ImplementRequest;
import org.tanzu.sdlc.contract.ReviewReport;
import org.tanzu.sdlc.contract.ReviewRequest;
import org.tanzu.sdlc.contract.Role;

import org.springframework.ai.agent.Agent;

/**
 * One run's agents, which act as the run's owner: what the pipeline's remote nodes call.
 * Each call to {@link #coder()}, {@link #reviewer()} or {@link #deployer()} gives an agent
 * for one call, so a host that was down earlier in the run is found again when it is
 * back.
 */
public interface RunAgents {

	/**
	 * The coder: a plan, or feedback on its last change, in; the commit it pushed out.
	 */
	Agent<ImplementRequest, ChangeSummary> coder();

	/**
	 * A reviewer: the request's kind picks the review, each in its own session.
	 */
	Agent<ReviewRequest, ReviewReport> reviewer();

	/**
	 * The deployer: a dev deployment of one commit.
	 */
	Agent<DeployRequest, DeployResult> deployer();

	/**
	 * What the role's host says its agents run with, on the card read for the role's
	 * latest agent in this run.
	 * @return the profile, or null before the role's first agent, or when its host
	 * doesn't say
	 */
	default @Nullable AgentProfile profile(Role role) {
		return null;
	}

	/**
	 * Tells every host the run is over: the deployer deletes the dev app, and every host
	 * releases the run's sessions, workspace and delegations. A host that can't be reached
	 * releases the run on its own once it has been idle long enough.
	 * @param repoName the repository's name, which the dev app is named after
	 * @return whether every host released the run
	 */
	boolean release(@Nullable String repoName);

	/**
	 * Asks an agent of the run a question beside the pipeline, and waits for its answer.
	 * The role's host answers from a copy of the agent's session, which it deletes.
	 */
	AgentAnswer ask(Role role, AgentQuestion question);

	/**
	 * Tells the role's host to stop answering a question. Its {@link #ask} then returns.
	 */
	void stopQuestion(Role role, String questionId);

	/**
	 * Builds a run's agents.
	 */
	@FunctionalInterface
	interface Factory {

		/**
		 * The agents of a run, acting as its owner.
		 * @param runId the run, which is also the A2A context of every call
		 * @param ownerId the user who started it, whose token every call carries
		 */
		RunAgents forRun(String runId, String ownerId);

	}

}
