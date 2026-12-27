package org.tanzu.sdlc.host.question;

import org.tanzu.sdlc.contract.Repo;

/**
 * What a role's agent should know of a run to answer a question about it, beyond what is
 * in its session.
 */
@FunctionalInterface
public interface QuestionContext {

	/** A sentence for the prompt. */
	String describe(String runId, Repo repo);

}
