package org.tanzu.sdlc.host.question;

import java.util.List;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.contract.AgentQuestion;

/**
 * What a question's fork is sent.
 */
final class QuestionPrompt {

	private QuestionPrompt() {
	}

	/**
	 * @param asker the run's owner, whom S.A.N.T.A. asks for
	 * @param tools what the fork can use
	 * @param commits the commits the agent reviewed, oldest first
	 * @param context what else the agent should know, or null
	 */
	static String of(AgentQuestion question, String asker, String tools, List<String> commits,
			@Nullable String context) {
		StringBuilder text = new StringBuilder();
		text.append("S.A.N.T.A., who runs this pipeline, asks you a question for ").append(asker)
			.append(", the owner of the run.\n\n");
		text.append("""
				Only answer it. This is a copy of your session, deleted once you have answered: don't carry on with \
				your work, and don't change, push, deploy or fix anything. Only if the question asks you to do such \
				a thing, say that a question can't change anything and that the approval step can; otherwise don't \
				bring that up.

				""");
		text.append(tools).append("\n\n");
		if (context != null) {
			text.append(context).append("\n\n");
		}
		if (!commits.isEmpty()) {
			text.append("You were sent these commits to review, oldest first: ")
				.append(String.join(", ", commits.stream().map(sha -> "`" + sha + "`").toList()))
				.append(". The clone may be on a later one than the question is about: read a file as it was with ")
				.append("`git show <commit>:<path>`.\n\n");
		}
		if (!question.earlier().isEmpty()) {
			text.append("You already answered these questions about the run:\n\n");
			question.earlier()
				.forEach(e -> text.append("Question: ").append(e.question().strip()).append("\nYour answer: ")
					.append(e.answer().strip()).append("\n\n"));
		}
		text.append("""
				Answer in plain language, in a few sentences or a short list, and name the files, lines, commits, \
				rules or apps you mean. Use Markdown, not the JSON your other answers end with. If you don't know, \
				say so.

				The question:

				""");
		return text.append(question.question().strip()).append("\n").toString();
	}

}
