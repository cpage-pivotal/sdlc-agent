package org.tanzu.sdlc.contract;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * A question the run's owner asks one of its agents, beside the pipeline: answered by a
 * read-only fork of the agent's session, which the agent itself never hears of.
 *
 * @param id the question's id, by which it can be stopped
 * @param agent the ACP agent asked: {@code coder}, {@code security-reviewer},
 * {@code standards-reviewer} or {@code deployer}
 * @param question what to answer
 * @param earlier the questions this agent answered before in the run, oldest first: each
 * fork is new, so a follow-up brings them along
 * @param repo the repository of the run, for an agent that hasn't worked on it yet
 */
public record AgentQuestion(String id, String agent, String question, List<Exchange> earlier, @Nullable Repo repo) {

	public AgentQuestion {
		Contract.requireText(id, "id");
		Contract.requireText(agent, "agent");
		Contract.requireText(question, "question");
		earlier = Contract.listOf(earlier);
	}

	/** An earlier question and its answer. */
	public record Exchange(String question, String answer) {

		public Exchange {
			Contract.requireText(question, "question");
			Contract.requireText(answer, "answer");
		}

	}

}
