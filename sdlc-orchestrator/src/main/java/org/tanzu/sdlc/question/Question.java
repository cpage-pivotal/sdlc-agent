package org.tanzu.sdlc.question;

import java.time.Instant;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.run.Actor;

/**
 * A question to one of a run's agents, and what came of it.
 *
 * @param seq its place in the run's chat, from 1
 * @param agent who was asked
 * @param answer the answer, in Markdown, or why there is none; absent while
 * {@link Status#ANSWERING}
 */
public record Question(String id, String runId, long seq, Actor agent, String question, Status status,
		@Nullable String answer, Instant askedAt, @Nullable Instant answeredAt) {

	/** Where a question is. */
	public enum Status {

		ANSWERING,

		ANSWERED,

		/** Its asker stopped it. */
		STOPPED,

		FAILED

	}

}
