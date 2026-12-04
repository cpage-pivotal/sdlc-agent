package org.tanzu.sdlc.triage;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.github.Issue;
import org.tanzu.sdlc.ticket.Ticket;

import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.graph.Graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class TriageTests {

	static final Repo REPO = Repo.github("acme/demo", "main");

	static final Ticket ISSUE = Ticket.of(REPO, new Issue("acme/demo", 12, "Add a health endpoint",
			"Ops need GET /health.", "https://github.com/acme/demo/issues/12", "octocat", List.of(), null));

	@Test
	void plansFromTheModelsBriefKeepingTheTicketsRepositoryAndIssue() {
		AtomicReference<Prompt> asked = new AtomicReference<>();
		ChatModel model = prompt -> {
			asked.set(prompt);
			return new ChatResponse(List.of(new Generation(new AssistantMessage("""
					{"title": "Add GET /health", "summary": "Expose a health endpoint returning UP.",
					 "steps": ["Add the controller", " ", "Test it"]}"""))));
		};

		Plan plan = plan(new ModelTriage(model), ISSUE);

		assertThat(plan.title()).isEqualTo("Add GET /health");
		assertThat(plan.summary()).isEqualTo("Expose a health endpoint returning UP.");
		assertThat(plan.steps()).containsExactly("Add the controller", "Test it");
		assertThat(plan.repo()).isEqualTo(REPO);
		assertThat(plan.issueUrl()).isEqualTo("https://github.com/acme/demo/issues/12");
		assertThat(asked.get().getSystemMessage().getText()).contains("coding agent's brief");
		assertThat(asked.get().getUserMessage().getText()).contains("Repository: acme/demo (branch main)",
				"GitHub issue: Add a health endpoint", "Ops need GET /health.");
	}

	@Test
	void fallsBackOnTheTicketWhereTheModelLeftBlanks() {
		ChatModel model = prompt -> new ChatResponse(
				List.of(new Generation(new AssistantMessage("{\"title\": \" \", \"summary\": \"\"}"))));

		Plan plan = plan(new ModelTriage(model), ISSUE);

		assertThat(plan.title()).isEqualTo("Add a health endpoint");
		assertThat(plan.summary()).isEqualTo("Ops need GET /health.");
		assertThat(plan.steps()).isEmpty();
	}

	@Test
	void usesTheTicketAsWrittenWithoutAModel() {
		Ticket ticket = Ticket.freeText(REPO, "Rename the Foo service to Bar\n\nIt confuses everyone.");

		Plan plan = plan(new DirectTriage(), ticket);

		assertThat(plan.title()).isEqualTo("Rename the Foo service to Bar");
		assertThat(plan.summary()).isEqualTo("Rename the Foo service to Bar\n\nIt confuses everyone.");
		assertThat(plan.issueUrl()).isNull();
	}

	@Test
	void titlesAFreeTextTicketByItsFirstLine() {
		assertThat(Ticket.freeText(REPO, "x".repeat(200)).title()).hasSize(Ticket.TITLE_LENGTH).endsWith("…");
		assertThatIllegalArgumentException().isThrownBy(() -> Ticket.freeText(REPO, "  "));
	}

	// Triage runs as a node of the pipeline: here, of a graph of its own
	private static Plan plan(Triage triage, Ticket ticket) {
		Graph<Ticket, Plan> graph = Graph.sequence(AgentNodes.builder("triage")
			.inputType(Ticket.class)
			.outputType(Plan.class)
			.action(triage::plan)
			.build()).build();
		return GraphAgent.builder(graph).build().result(ticket).output();
	}

}
