package org.tanzu.sdlc.host.agents;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import io.spring.streamsource.Source;
import org.a2aproject.sdk.client.http.A2ACardResolver;
import org.a2aproject.sdk.spec.AgentCard;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springaicommunity.acp.harness.agent.AcpHarnessAgentEvent;
import org.springaicommunity.acp.harness.event.AcpHarnessEvent;
import org.springaicommunity.acp.harness.session.AcpHarnessSession;
import org.springaicommunity.acp.harness.test.ScriptedAcpAgent;
import org.tanzu.agent.a2a.client.BearerForwarding;
import org.tanzu.agent.a2a.client.DataPartOutput;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.agent.a2a.progress.EventCodec;
import org.tanzu.agent.a2a.progress.ModelFrameCodec;
import org.tanzu.agent.a2a.progress.ProgressMessages;
import org.tanzu.sdlc.contract.ChangeSummary;
import org.tanzu.sdlc.contract.Finding;
import org.tanzu.sdlc.contract.ImplementRequest;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.contract.ReviewFeedback;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.Severity;
import org.tanzu.sdlc.host.TestHosts;
import org.tanzu.sdlc.host.progress.AcpHarnessEventCodec;
import org.tanzu.sdlc.host.run.HostRun;
import org.tanzu.sdlc.host.run.HostRuns;
import org.tanzu.sdlc.host.run.NotTheOwnerException;
import org.tanzu.sdlc.host.workspace.WorkspaceVolume;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.AgentEvent;
import org.springframework.ai.agent.AgentRun;
import org.springframework.ai.agent.RunEvent.RunCompletedEvent;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.a2a.client.A2AClientEvent;
import org.springframework.ai.agent.a2a.client.A2ARemoteAgent;
import org.springframework.ai.agent.model.ModelEvent.ModelFrameEvent;
import org.springframework.ai.chat.model.frame.ChatModelFrame.TextDelta;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The coder host on the wire: the orchestrator's {@code A2ARemoteAgent} calling it as a
 * user, a scripted ACP agent behind it, and a bare repository standing in for GitHub.
 * Two calls with the run's id as their {@code contextId} are two turns of one ACP
 * session, which hears the plan once and then only the feedback.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "sdlc.host.role=coder", "sdlc.toolchain.enabled=false",
				"sdlc.workspace.allowed-repositories=file:" })
class CoderSessionWireTests {

	private static final Path tmp = tempDirectory();

	private static final String CODER_ANSWER = """
			{"summary": "Added a health check", "commitMessage": "Add a health check\\n\\nFor the load balancer."}""";

	static final List<ScriptedAcpAgent> agents = TestHosts.recorder();

	private static final EventCodec codec = EventCodec.of(new ModelFrameCodec(), new AcpHarnessEventCodec());

	@TestBean
	AgentConnector agentConnector;

	@TestBean
	JwtDecoder jwtDecoder;

	@Autowired
	HostRuns runs;

	@Autowired
	WorkspaceVolume volume;

	@LocalServerPort
	int port;

	private AgentCard card;

	private Repo repo;

	@DynamicPropertySource
	static void workspace(DynamicPropertyRegistry registry) {
		registry.add("sdlc.workspace.root", () -> tmp.resolve("volume").toString());
	}

	static AgentConnector agentConnector() {
		return TestHosts.scripted(() -> ScriptedAcpAgent.builder()
			.toolCall("developer__text_editor")
			.reply(CODER_ANSWER.substring(0, 20), CODER_ANSWER.substring(20))
			.build(), agents);
	}

	static JwtDecoder jwtDecoder() {
		return TestHosts.jwtDecoder();
	}

	@BeforeEach
	void setUp() throws Exception {
		this.card = A2ACardResolver.builder().baseUrl(baseUrl()).build().getAgentCard();
		Path origin = Files.createDirectories(tmp.resolve("origins").resolve(UUID.randomUUID().toString()));
		this.repo = new Repo("acme/shop", TestHosts.origin(origin), "main");
	}

	@Test
	void reusesTheCodersSessionAcrossTurnsAndSendsItOnlyTheFeedback() throws Exception {
		String runId = unique("run");
		Plan plan = plan();
		int connectedBefore = agents.size();

		Outcome first = run(remote("token-alice"), ImplementRequest.of(plan), runId);
		assertThat(first.failure()).isNull();
		ChangeSummary summary = first.output();
		assertThat(summary.branch()).isEqualTo("sdlc/" + runId);
		assertThat(summary.summary()).isEqualTo("Added a health check");
		assertThat(summary.headSha()).isEqualTo(originHead(summary.branch()));

		// The agent changed a file; the host commits it as the user on the next turn
		Files.writeString(this.volume.run(runId).resolve("repo").resolve("Health.java"), "class Health {}\n");

		Finding finding = new Finding(ReviewKind.SECURITY, Severity.HIGH, "SEC-DATA-002", "Health.java", 1, "Leaks the version",
				"Drop the build version from the response");
		ImplementRequest fix = new ImplementRequest(plan, new ReviewFeedback(1, List.of(finding), null));
		Outcome second = run(remote("token-alice"), fix, runId);
		assertThat(second.failure()).isNull();
		ChangeSummary fixed = second.output();
		assertThat(fixed.headSha()).isNotEqualTo(summary.headSha()).isEqualTo(originHead(fixed.branch()));
		assertThat(fixed.files()).containsExactly("Health.java");

		// One agent process, one ACP session, two prompts
		assertThat(agents).hasSize(connectedBefore + 1);
		ScriptedAcpAgent agent = agents.get(agents.size() - 1);
		assertThat(agent.newSessions()).hasSize(1);
		assertThat(agent.promptTexts()).hasSize(2);
		assertThat(agent.promptTexts().get(0)).contains("[system]", "# Add a health check", "sdlc/" + runId);
		assertThat(agent.promptTexts().get(1))
			.contains("[SECURITY, HIGH, SEC-DATA-002] `Health.java:1` Leaks the version", "Changes requested (round 1)")
			.doesNotContain("[system]", "# Add a health check");

		// The session belongs to the user whose token the orchestrator forwarded
		HostRun run = this.runs.find(runId).orElseThrow();
		List<AcpHarnessSession> sessions = run.pool().sessions().open();
		assertThat(sessions).singleElement()
			.satisfies(session -> assertThat(session.principal().name()).isEqualTo("alice"));

		// The commit is the user's, with the coder as co-author
		RevCommit commit = commit(fixed.branch());
		assertThat(commit.getAuthorIdent().getName()).isEqualTo("Alice");
		assertThat(commit.getAuthorIdent().getEmailAddress()).isEqualTo("alice@example.com");
		assertThat(commit.getFullMessage()).startsWith("Add a health check\n\nFor the load balancer.")
			.contains("Co-authored-by: sdlc-coder", "Sdlc-Run: " + runId);

		// The turn's progress reached the orchestrator: the text, and the agent's tool call
		assertThat(first.progress()).anySatisfy(event -> assertThat(event).isInstanceOfSatisfying(
				ModelFrameEvent.class, frame -> assertThat(frame.frame()).isInstanceOf(TextDelta.class)));
		assertThat(first.progress()).anySatisfy(event -> assertThat(event).isInstanceOfSatisfying(
				AcpHarnessAgentEvent.class,
				e -> assertThat(e.event()).isInstanceOf(AcpHarnessEvent.ToolCallStarted.class)));
	}

	@Test
	void refusesAnotherUsersTaskForTheRun() {
		String runId = unique("run");
		assertThat(run(remote("token-alice"), ImplementRequest.of(plan()), runId).failure()).isNull();

		Outcome bob = run(remote("token-bob"), ImplementRequest.of(plan()), runId);
		assertThat(FailureReason.from(bob.failure()))
			.hasValueSatisfying(reason -> assertThat(reason.code()).isEqualTo(NotTheOwnerException.CODE));
	}

	@Test
	void releasesARunForItsOwnerOnly() {
		String runId = unique("run");
		assertThat(run(remote("token-alice"), ImplementRequest.of(plan()), runId).failure()).isNull();
		assertThat(this.volume.run(runId)).isDirectory();

		assertThat(delete(runId, "token-bob")).isEqualTo(HttpStatus.FORBIDDEN);
		assertThat(this.runs.find(runId)).isPresent();

		assertThat(delete(runId, "token-alice")).isEqualTo(HttpStatus.NO_CONTENT);
		assertThat(this.runs.find(runId)).isEmpty();
		assertThat(this.volume.run(runId)).doesNotExist();
	}

	@Test
	void refusesTheRepositoriesItIsNotAllowedToCloneBeforeStartingAnAgent() {
		int connectedBefore = agents.size();
		Plan plan = new Plan(Repo.github("acme/shop", "main"), "Add a health check", "Expose /health", List.of(),
				null);
		Outcome outcome = run(remote("token-alice"), ImplementRequest.of(plan), unique("run"));

		assertThat(FailureReason.from(outcome.failure()))
			.hasValueSatisfying(reason -> assertThat(reason.code()).isEqualTo("repository_not_allowed"));
		assertThat(agents).hasSize(connectedBefore);
	}

	@Test
	void servesACardWithTheRolesSkillAndABearerScheme() {
		assertThat(this.card.name()).isEqualTo("sdlc-coder");
		assertThat(this.card.capabilities().streaming()).isTrue();
		assertThat(this.card.securitySchemes()).containsKey("bearer");
		assertThat(this.card.supportedInterfaces()).singleElement()
			.satisfies(i -> assertThat(i.url()).isEqualTo(baseUrl() + "/a2a"));
	}

	private Plan plan() {
		return new Plan(this.repo, "Add a health check", "Expose /health for the load balancer",
				List.of("Add the endpoint", "Test it"), null);
	}

	private Agent<ImplementRequest, ChangeSummary> remote(String token) {
		return A2ARemoteAgent.builder(this.card)
			.inputType(ImplementRequest.class)
			.outputConverter(ChangeSummary.class, DataPartOutput.of(ChangeSummary.class))
			.configureClient(BearerForwarding.of(() -> token))
			.timeout(Duration.ofSeconds(30))
			.build();
	}

	private static Outcome run(Agent<ImplementRequest, ChangeSummary> agent, ImplementRequest request,
			String runId) {
		List<AgentEvent> events = new ArrayList<>();
		AgentRun<ChangeSummary> run = agent.run(request, new RunIdentification(runId, unique("turn")), true);
		try (run) {
			Source<AgentEvent> source = run.events();
			ChangeSummary output = null;
			while (source.receiveNext()) {
				AgentEvent event = source.next();
				events.add(event);
				if (event instanceof RunCompletedEvent completed && completed.runId().equals(run.getRunId())) {
					output = (ChangeSummary) completed.output();
				}
			}
			return new Outcome(events, output, null);
		}
		catch (Exception ex) {
			return new Outcome(events, null, ex);
		}
	}

	private HttpStatusCode delete(String runId, String token) {
		return RestClient.create(baseUrl())
			.delete()
			.uri("/runs/{runId}", runId)
			.header("Authorization", "Bearer " + token)
			.retrieve()
			.onStatus(status -> true, (request, response) -> {
			})
			.toBodilessEntity()
			.getStatusCode();
	}

	private String originHead(String branch) throws IOException {
		try (Git git = Git.open(Path.of(java.net.URI.create(this.repo.cloneUrl())).toFile())) {
			ObjectId head = git.getRepository().resolve("refs/heads/" + branch);
			return (head != null) ? head.name() : "";
		}
	}

	private RevCommit commit(String branch) throws IOException {
		try (Git git = Git.open(Path.of(java.net.URI.create(this.repo.cloneUrl())).toFile());
				RevWalk walk = new RevWalk(git.getRepository())) {
			return walk.parseCommit(git.getRepository().resolve("refs/heads/" + branch));
		}
	}

	private String baseUrl() {
		return "http://localhost:" + this.port;
	}

	private static String unique(String prefix) {
		return prefix + "-" + UUID.randomUUID();
	}

	private static Path tempDirectory() {
		try {
			return Files.createTempDirectory("sdlc-host-wire");
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	record Outcome(List<AgentEvent> events, ChangeSummary output, Throwable failure) {

		List<AgentEvent> progress() {
			return this.events.stream()
				.filter(A2AClientEvent.class::isInstance)
				.flatMap(e -> ProgressMessages.decode((A2AClientEvent) e, codec).stream())
				.toList();
		}

	}

}
