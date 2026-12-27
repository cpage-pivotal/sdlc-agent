package org.tanzu.sdlc.question;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.Test;
import org.tanzu.sdlc.agents.RunAgents;
import org.tanzu.sdlc.contract.AgentAnswer;
import org.tanzu.sdlc.contract.AgentAnswer.Outcome;
import org.tanzu.sdlc.contract.AgentQuestion;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.github.GitHubClient;
import org.tanzu.sdlc.identity.GrantCheck;
import org.tanzu.sdlc.identity.TestIdentity;
import org.tanzu.sdlc.pipeline.RunIds;
import org.tanzu.sdlc.pipeline.ScriptedHosts;
import org.tanzu.sdlc.question.Question.Status;
import org.tanzu.sdlc.run.Actor;
import org.tanzu.sdlc.run.Run;
import org.tanzu.sdlc.run.RunRepository;
import org.tanzu.sdlc.run.RunStatus;
import org.tanzu.sdlc.ticket.Ticket;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A run's chat over the API, the database and the run's stream, with stand-ins for the
 * hosts.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class QuestionApiTests {

	static final Map<String, ScriptedHosts> HOSTS = new ConcurrentHashMap<>();

	private static final Ticket TICKET = Ticket.freeText(
			new Repo("acme/demo", "https://github.com/acme/demo.git", "main"), "Add a health endpoint");

	@TestBean
	ClientRegistrationRepository clientRegistrations;

	@TestBean
	RunAgents.Factory agents;

	@MockitoBean
	GitHubClient github;

	@MockitoBean
	GrantCheck grants;

	@Autowired
	MockMvc mvc;

	@Autowired
	RunRepository runs;

	@Autowired
	QuestionRepository repository;

	@Autowired
	Questions questions;

	static ClientRegistrationRepository clientRegistrations() {
		return TestIdentity.registrations();
	}

	static RunAgents.Factory agents() {
		return (runId, ownerId) -> HOSTS.computeIfAbsent(runId, ScriptedHosts::new);
	}

	@Test
	void answersOnTheStreamAndKeepsTheChatOutOfTheLog() throws Exception {
		String run = run();
		MvcResult stream = this.mvc.perform(get("/api/runs/{id}/events", run).with(user("u-ada")))
			.andExpect(request().asyncStarted())
			.andReturn();

		ask(run, "standards", "What triggered NG-DI-002?").andExpect(status().isAccepted())
			.andExpect(jsonPath("$.status").value("ANSWERING"))
			.andExpect(jsonPath("$.agent").value("standards"));
		awaitEnded(run, 1);
		ask(run, "standards", "And where?").andExpect(status().isAccepted());
		awaitEnded(run, 2);
		ask(run, "deployer", "How many instances?").andExpect(status().isAccepted());
		awaitEnded(run, 3);

		this.mvc.perform(get("/api/runs/{id}/questions", run).with(user("u-ada")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].question").value("What triggered NG-DI-002?"))
			.andExpect(jsonPath("$[0].status").value("ANSWERED"))
			.andExpect(jsonPath("$[0].answer").value("standards-reviewer says so"))
			.andExpect(jsonPath("$[1].seq").value(2))
			.andExpect(jsonPath("$[2].answer").value("deployer says so"));
		// A follow-up brings the agent's own earlier answers, and nobody else's
		List<AgentQuestion> asked = HOSTS.get(run).questions;
		assertThat(asked.get(0).earlier()).isEmpty();
		assertThat(asked.get(1).earlier()).containsExactly(
				new AgentQuestion.Exchange("What triggered NG-DI-002?", "standards-reviewer says so"));
		assertThat(asked.get(2).earlier()).isEmpty();
		assertThat(asked.get(2).repo()).isEqualTo(TICKET.repo());

		await().untilAsserted(() -> assertThat(stream.getResponse().getContentAsString()).contains("event:question",
				"\"status\":\"ANSWERING\"", "deployer says so"));
		assertThat(stream.getResponse().getContentAsString()).doesNotContain("id:");
		assertThat(this.runs.events(run, 0)).isEmpty();
	}

	@Test
	void takesOneQuestionPerAgentAtATimeAndStopsIt() throws Exception {
		String run = run();
		CountDownLatch let = new CountDownLatch(1);
		ScriptedHosts hosts = HOSTS.computeIfAbsent(run, ScriptedHosts::new);
		hosts.answers = question -> {
			if (question.agent().equals("coder")) {
				try {
					let.await();
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
				return new AgentAnswer(Outcome.STOPPED, "Stopped before the agent answered.");
			}
			return new AgentAnswer(Outcome.UNAVAILABLE, "No session to ask.");
		};

		ask(run, "coder", "Why a filter?").andExpect(status().isAccepted());
		ask(run, "coder", "Hello?").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("agent_busy"));
		// The others can be asked meanwhile
		ask(run, "security", "Is it safe?").andExpect(status().isAccepted());
		await().until(() -> this.repository.findByRun(run).get(1).status() == Status.FAILED);

		String id = this.repository.findByRun(run).get(0).id();
		this.mvc.perform(delete("/api/runs/{id}/questions/{qid}", run, id).with(user("u-grace")).with(csrf()))
			.andExpect(status().isNotFound());
		this.mvc.perform(delete("/api/runs/{id}/questions/{qid}", run, id).with(user("u-ada")).with(csrf()))
			.andExpect(status().isAccepted());
		await().until(() -> hosts.stopped.contains(id));
		let.countDown();
		await().until(() -> this.repository.find(id).orElseThrow().status() == Status.STOPPED);
		ask(run, "coder", "Again").andExpect(status().isAccepted());
	}

	@Test
	void refusesWhatCannotBeAsked() throws Exception {
		String run = run();
		ask(run, "triage", "Why?").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("invalid_request"));
		ask(run, "coder", " ").andExpect(status().isBadRequest());
		ask(run, "coder", "x".repeat(Questions.MAX_LENGTH + 1)).andExpect(status().isBadRequest());
		this.mvc.perform(get("/api/runs/{id}/questions", run).with(user("u-grace")))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("run_not_found"));

		this.runs.completed(run, RunStatus.SUCCEEDED, null);
		ask(run, "coder", "Still there?").andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("run_over"));
		assertThat(this.repository.findByRun(run)).isEmpty();
	}

	@Test
	void saysSoWhenTheHostFailsOrTheOrchestratorRestarted() throws Exception {
		String run = run();
		HOSTS.computeIfAbsent(run, ScriptedHosts::new).answers = question -> {
			throw new IllegalStateException("connection refused");
		};
		ask(run, "deployer", "Anyone?").andExpect(status().isAccepted());
		awaitEnded(run, 1);
		assertThat(this.repository.findByRun(run).get(0).status()).isEqualTo(Status.FAILED);
		assertThat(this.repository.findByRun(run).get(0).answer()).doesNotContain("refused");

		Question cutOff = this.repository.insert("cut-off", run, Actor.CODER, "Why?");
		assertThat(this.questions.failInterrupted()).isPositive();
		assertThat(this.repository.find(cutOff.id()).orElseThrow().answer()).contains("restarted");
	}

	private String run() {
		Run run = Run.started(RunIds.next(), "u-ada", TICKET, Instant.now());
		this.runs.insert(run);
		return run.id();
	}

	private void awaitEnded(String run, int count) {
		await().atMost(Duration.ofSeconds(10)).until(() -> {
			List<Question> chat = this.repository.findByRun(run);
			return chat.size() == count && chat.stream().noneMatch(q -> q.status() == Status.ANSWERING);
		});
	}

	private ResultActions ask(String run, String agent, String question) throws Exception {
		return this.mvc.perform(post("/api/runs/{id}/questions", run).with(user("u-ada"))
			.with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content(JsonMapper.shared().writeValueAsString(Map.of("agent", agent, "question", question))));
	}

	private static RequestPostProcessor user(String subject) {
		return oidcLogin().clientRegistration(TestIdentity.registration()).idToken(token -> token.subject(subject));
	}

}
