package org.tanzu.sdlc.host.question;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.a2aproject.sdk.client.http.A2ACardResolver;
import org.a2aproject.sdk.spec.AgentCard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springaicommunity.acp.harness.test.ScriptedAcpAgent;
import org.tanzu.agent.a2a.client.BearerForwarding;
import org.tanzu.agent.a2a.client.DataPartOutput;
import org.tanzu.sdlc.contract.AgentAnswer;
import org.tanzu.sdlc.contract.AgentAnswer.Outcome;
import org.tanzu.sdlc.contract.AgentQuestion;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.ReviewReport;
import org.tanzu.sdlc.contract.ReviewRequest;
import org.tanzu.sdlc.host.TestHosts;
import org.tanzu.sdlc.host.agents.AgentConnector;

import org.springframework.ai.agent.AgentRun;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.a2a.client.A2ARemoteAgent;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Questions to the reviewers on the wire, with a scripted ACP agent that takes a second
 * over every turn.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = { "sdlc.host.role=reviewer",
		"sdlc.workspace.allowed-repositories=file:", "sdlc.runs.max-runs=20" })
class ReviewerQuestionWireTests {

	private static final Path tmp = tempDirectory();

	private static final String REVIEW = "{\"summary\": \"Fine\", \"findings\": []}";

	static final List<ScriptedAcpAgent> agents = TestHosts.recorder();

	/** What the next agent offers as its modes; the first is the current one. */
	static volatile String[] modes = { "smart_approve", "approve" };

	@TestBean
	AgentConnector agentConnector;

	@TestBean
	JwtDecoder jwtDecoder;

	@LocalServerPort
	int port;

	private AgentCard card;

	private Repo repo;

	private String head;

	@DynamicPropertySource
	static void workspace(DynamicPropertyRegistry registry) {
		registry.add("sdlc.workspace.root", () -> tmp.resolve("volume").toString());
	}

	static AgentConnector agentConnector() {
		return TestHosts.scripted(() -> ScriptedAcpAgent.builder()
			.select("provider", "provider", "openai", "openai")
			.select("model", "model", "gpt-5.6-terra", "gpt-5.6-terra")
			.sessionOperations("fork", "delete", "close")
			.select("mode", "mode", modes[0], modes)
			.toolCall("load skill \u00b7 org-standards")
			.promptDelay(Duration.ofSeconds(1))
			.reply(REVIEW)
			.build(), agents);
	}

	static JwtDecoder jwtDecoder() {
		return TestHosts.jwtDecoder();
	}

	@BeforeEach
	void setUp() throws Exception {
		modes = new String[] { "smart_approve", "approve" };
		this.card = A2ACardResolver.builder().baseUrl("http://localhost:" + this.port).build().getAgentCard();
		Path origin = Files.createDirectories(tmp.resolve("origins").resolve(UUID.randomUUID().toString()));
		this.repo = new Repo("acme/shop", TestHosts.origin(origin), "main");
		try (var git = org.eclipse.jgit.api.Git.open(origin.resolve("seed").toFile())) {
			this.head = git.getRepository().resolve("HEAD").name();
		}
	}

	@Test
	void answersFromAForkThatIsDeletedAndNeverClosed() {
		String runId = "run-" + UUID.randomUUID();
		review(runId);
		ScriptedAcpAgent agent = agents.getLast();

		AgentAnswer first = ask("alice", runId, question("What triggered NG-DI-002?"));
		AgentAnswer second = ask("alice", runId,
				new AgentQuestion("q2", "standards-reviewer", "And where?",
						List.of(new AgentQuestion.Exchange("What triggered NG-DI-002?", "A constructor.")), null));

		assertThat(first).isEqualTo(new AgentAnswer(Outcome.ANSWERED, REVIEW));
		assertThat(second.outcome()).isEqualTo(Outcome.ANSWERED);
		assertThat(agent.forked()).containsExactly("session-1", "session-1");
		assertThat(agent.storedSessions()).isEmpty();
		assertThat(agent.methods()).contains("session/delete").doesNotContain("session/close");
		assertThat(agent.promptTexts().get(1)).contains("S.A.N.T.A.", "Alice", "What triggered NG-DI-002?", this.head,
				"git show");
		assertThat(agent.promptTexts().get(2)).contains("Your answer: A constructor.", "And where?");

		// The reviewer goes on in its own session, which heard none of it
		review(runId);
		assertThat(agent.newSessions()).hasSize(1);
		assertThat(agent.promptTexts().get(3)).contains("after your last review").doesNotContain("S.A.N.T.A.");
	}

	@Test
	void answersWhileTheReviewIsStillGoing() throws Exception {
		String runId = "run-" + UUID.randomUUID();
		int before = agents.size();
		CompletableFuture<ReviewReport> reviewing = CompletableFuture.supplyAsync(() -> review(runId));
		until(() -> agents.size() > before && agents.getLast().prompts() == 1);

		AgentAnswer answer = ask("alice", runId, question("What are you looking at?"));

		assertThat(answer.outcome()).isEqualTo(Outcome.ANSWERED);
		assertThat(reviewing.join().summary()).isEqualTo("Fine");
		assertThat(agents.getLast().cancellations()).isZero();
	}

	@Test
	void takesOneQuestionAtATimeAndStopsItWhenTold() throws Exception {
		String runId = "run-" + UUID.randomUUID();
		review(runId);
		ScriptedAcpAgent agent = agents.getLast();
		CompletableFuture<AgentAnswer> asked = CompletableFuture
			.supplyAsync(() -> ask("alice", runId, question("Slow one")));
		until(() -> agent.prompts() == 2);

		assertThat(ask("alice", runId, question("Another")).outcome()).isEqualTo(Outcome.BUSY);
		rest("alice").delete().uri("/runs/{run}/questions/{id}", runId, "q1").retrieve().toBodilessEntity();

		assertThat(asked.join().outcome()).isEqualTo(Outcome.STOPPED);
		assertThat(agent.cancellations()).isEqualTo(1);
		assertThat(agent.storedSessions()).isEmpty();
		assertThat(ask("alice", runId, question("Again")).outcome()).isEqualTo(Outcome.ANSWERED);
	}

	@Test
	void doesNotAskAForkItCannotHoldToReading() {
		modes = new String[] { "smart_approve" };
		String runId = "run-" + UUID.randomUUID();
		review(runId);

		AgentAnswer answer = ask("alice", runId, question("What triggered NG-DI-002?"));

		assertThat(answer.outcome()).isEqualTo(Outcome.UNAVAILABLE);
		assertThat(agents.getLast().prompts()).isEqualTo(1);
		assertThat(agents.getLast().storedSessions()).isEmpty();
	}

	@Test
	void saysWhenThereIsNoSessionToAsk() {
		AgentAnswer unknown = ask("alice", "run-" + UUID.randomUUID(), question("Anyone?"));
		assertThat(unknown.outcome()).isEqualTo(Outcome.UNAVAILABLE);

		String runId = "run-" + UUID.randomUUID();
		review(runId);
		AgentAnswer other = ask("alice", runId,
				new AgentQuestion("q1", "security-reviewer", "Anyone?", List.of(), null));
		assertThat(other.outcome()).isEqualTo(Outcome.UNAVAILABLE);
	}

	@Test
	void refusesAnotherUsersRun() {
		String runId = "run-" + UUID.randomUUID();
		review(runId);

		assertThatThrownBy(() -> ask("bob", runId, question("What did Alice do?")))
			.isInstanceOfSatisfying(HttpClientErrorException.class,
					ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
		assertThatThrownBy(() -> rest("bob").delete().uri("/runs/{run}/questions/q1", runId).retrieve().toBodilessEntity())
			.isInstanceOf(HttpClientErrorException.Forbidden.class);
	}

	private static AgentQuestion question(String text) {
		return new AgentQuestion("q1", "standards-reviewer", text, List.of(), null);
	}

	private AgentAnswer ask(String user, String runId, AgentQuestion question) {
		return rest(user).post().uri("/runs/{run}/questions", runId).body(question).retrieve().body(AgentAnswer.class);
	}

	private RestClient rest(String user) {
		return RestClient.builder()
			.baseUrl("http://localhost:" + this.port)
			.defaultHeaders(headers -> headers.setBearerAuth("token-" + user))
			.build();
	}

	private ReviewReport review(String runId) {
		var reviewer = A2ARemoteAgent.builder(this.card)
			.inputType(ReviewRequest.class)
			.outputConverter(ReviewReport.class, DataPartOutput.of(ReviewReport.class))
			.configureClient(BearerForwarding.of(() -> "token-alice"))
			.timeout(Duration.ofSeconds(30))
			.build();
		ReviewRequest request = new ReviewRequest(ReviewKind.STANDARDS, this.repo, this.head,
				new Plan(this.repo, "Take payments", "Take card payments", List.of(), null), "Added payments");
		try (AgentRun<ReviewReport> run = reviewer.run(request, new RunIdentification(runId, "turn-" + UUID.randomUUID()),
				true)) {
			return run.output();
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

	private static void until(java.util.function.BooleanSupplier condition) throws InterruptedException {
		long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
		while (!condition.getAsBoolean()) {
			assertThat(System.nanoTime()).isLessThan(deadline);
			Thread.sleep(10);
		}
	}

	private static Path tempDirectory() {
		try {
			return Files.createTempDirectory("sdlc-host-question-wire");
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

}
