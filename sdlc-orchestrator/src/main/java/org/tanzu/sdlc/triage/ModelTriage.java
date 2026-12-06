package org.tanzu.sdlc.triage;

import java.util.List;

import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.ticket.Ticket;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.agent.ExecutionContextPropagation;
import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;

/**
 * Triage by a chat model ({@code ChatClientAgent}, structured output): the ticket becomes
 * a short, ordered brief for the coder. The model sees the ticket only, not the code; the
 * coder works out the details in the repository. The plan's repository and issue are the
 * ticket's, never the model's.
 */
public class ModelTriage implements Triage {

	/** The subagent's name, and its context's below the {@code triage} node. */
	static final String NAME = "triage";

	static final String INSTRUCTIONS = """
			You triage tickets for a pipeline in which a coding agent implements the change, two reviewers \
			(security, and the organization's standards) review it, and a person approves it.

			Turn the ticket into the coding agent's brief:
			- title: what the change does, imperative, at most 72 characters; it also titles the pull request.
			- summary: what to change and why, and how to tell it is done, in a few sentences. Keep every \
			requirement the ticket states, and add none it doesn't.
			- steps: the steps you would take, in order, at most 8, each one line. Leave them out when the \
			change is a single obvious edit.

			You see the ticket only, not the code: don't name files, classes or commands you can't see in it.
			""";

	/** The runtime of triage by a chat model: Spring AI's {@code ChatClient}. */
	public static final String RUNTIME = "chat-client";

	private final Agent<String, Answer> agent;

	private final AgentProfile profile;

	public ModelTriage(ChatModel model) {
		ChatOptions options = model.getDefaultOptions();
		this.profile = new AgentProfile(RUNTIME, (options != null) ? options.getModel() : null, null, null, List.of(),
				null, List.of());
		ChatClient client = ChatClient.builder(model).defaultSystem(INSTRUCTIONS).build();
		this.agent = ChatClientAgent.builder(client)
			.name(NAME)
			.description("Turns a ticket into the coder's brief")
			.outputType(Answer.class)
			.build();
	}

	@Override
	public AgentProfile profile() {
		return this.profile;
	}

	@Override
	public Plan plan(Ticket ticket, ExecutionContext context) {
		Answer answer = this.agent.nestedResult(prompt(ticket), context, NAME, ExecutionContextPropagation.ISOLATED)
			.output();
		return answer.plan(ticket);
	}

	static String prompt(Ticket ticket) {
		StringBuilder text = new StringBuilder();
		text.append("Repository: ")
			.append(ticket.repo().fullName())
			.append(" (branch ")
			.append(ticket.repo().baseBranch())
			.append(")\n");
		text.append(ticket.fromIssue() ? "GitHub issue: " : "Ticket: ").append(ticket.title()).append("\n\n");
		text.append(ticket.text().isEmpty() ? "(no description)" : ticket.text()).append("\n");
		return text.toString();
	}

	/**
	 * What the model answers.
	 */
	record Answer(String title, String summary, List<String> steps) {

		Plan plan(Ticket ticket) {
			String title = (this.title != null && !this.title.isBlank()) ? this.title.strip() : ticket.title();
			String summary = (this.summary != null && !this.summary.isBlank()) ? this.summary.strip()
					: DirectTriage.summary(ticket);
			List<String> steps = (this.steps != null)
					? this.steps.stream().filter(s -> s != null && !s.isBlank()).map(String::strip).toList() : List.of();
			return new Plan(ticket.repo(), title, summary, steps, ticket.issueUrl());
		}

	}

}
