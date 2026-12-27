package org.tanzu.sdlc.contract;

/**
 * What became of an {@link AgentQuestion}.
 *
 * @param outcome whether it was answered
 * @param text the answer, in Markdown, or why there is none
 */
public record AgentAnswer(Outcome outcome, String text) {

	public AgentAnswer {
		Contract.requireText(text, "text");
	}

	/** How a question ended. */
	public enum Outcome {

		ANSWERED,

		/** The user stopped it. */
		STOPPED,

		/** The agent has no session to ask, or can't be held to reading only. */
		UNAVAILABLE,

		/** The agent is answering another question of the run. */
		BUSY,

		FAILED

	}

}
