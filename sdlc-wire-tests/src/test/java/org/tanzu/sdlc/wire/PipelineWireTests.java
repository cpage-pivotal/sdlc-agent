package org.tanzu.sdlc.wire;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.eclipse.jgit.revwalk.RevCommit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springaicommunity.acp.harness.session.AcpHarnessSession;
import org.springaicommunity.acp.harness.test.ScriptedAcpAgent;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.host.run.HostRun;
import org.tanzu.sdlc.host.run.HostRuns;
import org.tanzu.sdlc.identity.SignedInUser;
import org.tanzu.sdlc.pipeline.ApprovalDecision;
import org.tanzu.sdlc.pipeline.ApprovalPacket;
import org.tanzu.sdlc.run.NewRun;
import org.tanzu.sdlc.run.Run;
import org.tanzu.sdlc.run.RunRepository;
import org.tanzu.sdlc.run.RunStatus;
import org.tanzu.sdlc.run.Runs;
import org.tanzu.sdlc.run.StoredEvent;
import org.tanzu.sdlc.wire.RecordingBroker.Access;
import org.tanzu.sdlc.wire.RecordingBroker.Exchange;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The pipeline across the bridge: the orchestrator and the three hosts, each its own
 * application context on its own port, the graph's remote nodes calling the hosts over
 * A2A (streamed) with the token the user signed in with. The ACP agents behind the hosts
 * are scripted; the rest is the apps as they run on Cloud Foundry, down to the hosts'
 * production JWT decoder, whose keys come from a local issuer, and the orchestrator's
 * sign-in registration, discovered from it. GitHub is a local API over a bare repository
 * on disk; each host has a broker that records what it is asked.
 *
 * <p>
 * The reviewers always find one blocking problem, and the reviewers may send a change
 * back once, so every run goes around the review loop once and reaches the approver with
 * its findings open.
 */
class PipelineWireTests {

	/** Alice, as Keycloak names her: the id the orchestrator, the hosts and the broker know. */
	static final String ALICE = "5b0c2a4e-7d1f-4c5a-9e3b-0a11ce000001";

	static final SignedInUser alice = new SignedInUser(ALICE, "alice", "Alice Example", "alice@example.com");

	static final String TICKET = """
			Add a health endpoint

			Expose GET /health for the load balancer, answering UP.""";

	static final String CODER_ANSWER = """
			{"summary": "Added a health endpoint", "commitMessage": "Add a health endpoint\\n\\nFor the load balancer."}""";

	static final String REVIEW = """
			{"summary": "One problem", "findings": [{"severity": "HIGH", "rule": "SEC-INPUT-001", "file": "Health.java",
			 "line": 1, "title": "Echoes the request's headers", "detail": "Answer a fixed body"}]}""";

	static final String DEPLOYED = """
			{"deployed": true, "url": "https://dev-shop.apps.example.com", "reason": "A Spring Boot web app"}""";

	private static final JsonMapper json = JsonMapper.builder().build();

	private static final AtomicInteger edits = new AtomicInteger();

	static TestIssuer issuer;

	static TestGitHub github;

	static Host coder;

	static Host reviewer;

	static Host deployer;

	static ConfigurableApplicationContext orchestrator;

	static String aliceToken;

	@BeforeAll
	static void start(@TempDir Path tmp) {
		issuer = TestIssuer.start();
		github = TestGitHub.start(tmp.resolve("github"));
		// The coder edits Health.java on every turn; the host commits and pushes what it finds
		coder = Host.start("coder", tmp, () -> ScriptedAcpAgent.builder()
			.toolCall("developer__text_editor")
			.reply(CODER_ANSWER.substring(0, 30), CODER_ANSWER.substring(30))
			.build(), PipelineWireTests::editHealth);
		// A turn takes a while, so that the two reviews of a commit overlap only if they run at once
		reviewer = Host.start("reviewer", tmp,
				// goose's titles for loading each review's skill: a review whose skill wasn't loaded fails
				// Nor does a reviewer run that can't have its mode, model or provider (roles/reviewer.yaml)
				() -> ScriptedAcpAgent.builder()
					.select("provider", "provider", "openai", "openai")
					.select("model", "model", "gpt-5.6-terra", "gpt-5.6-terra")
					.select("mode", "mode", "auto", "auto", "approve", "smart_approve")
					.promptDelay(Duration.ofMillis(500))
					.toolCall("load skill · security-review")
					.toolCall("load skill · org-standards")
					.reply(REVIEW)
					.build(),
				null);
		deployer = Host.start("deployer", tmp, () -> ScriptedAcpAgent.builder().reply(DEPLOYED).build(), null);
		orchestrator = WireApps.orchestrator(Map.of("sdlc.identity.issuer-uri", issuer.uri(), "sdlc.github.api-url",
				github.apiUrl(), "sdlc.hosts.coder.url", coder.url(), "sdlc.hosts.coder.timeout", "60s",
				"sdlc.hosts.reviewer.url", reviewer.url(), "sdlc.hosts.reviewer.timeout", "60s",
				"sdlc.hosts.deployer.url", deployer.url(), "sdlc.hosts.deployer.timeout", "60s",
				"sdlc.pipeline.max-review-rounds", "1"));
		aliceToken = issuer.token(ALICE, "Alice Example", "alice@example.com", WireApps.ORCHESTRATOR_CLIENT);
		signIn(ALICE, aliceToken);
	}

	@AfterAll
	static void stop() {
		for (AutoCloseable closeable : new AutoCloseable[] { orchestrator, deployer, reviewer, coder, github,
				issuer }) {
			try {
				if (closeable != null) {
					closeable.close();
				}
			}
			catch (Exception ex) {
				// best effort
			}
		}
	}

	@Test
	void takesATicketAroundTheReviewLoopToApprovalThenOpensThePullRequestAsTheUser() throws Exception {
		int coderExchanges = coder.broker().exchanges.size();
		int reviewerExchanges = reviewer.broker().exchanges.size();
		int deployerExchanges = deployer.broker().exchanges.size();
		int deployerAccesses = deployer.broker().accesses.size();

		String runId = runs().start(alice, new NewRun(TestGitHub.REPOSITORY, null, null, TICKET)).id();
		Run waiting = await(runId, RunStatus.AWAITING_APPROVAL);
		ApprovalPacket packet = repository().approval(runId).orElseThrow();
		String branch = "sdlc/" + runId;

		// The coder: one agent process and one ACP session for the run, two turns. The
		// first heard the plan; the second, the same session, only the reviewers' findings
		assertThat(coder.agents().of(runId)).hasSize(1);
		assertThat(coder.agents().sessions(runId)).hasSize(1);
		List<String> coderPrompts = coder.agents().prompts(runId);
		assertThat(coderPrompts).hasSize(2);
		assertThat(coderPrompts.get(0)).contains("[system]", "Add a health endpoint", "Expose GET /health", branch);
		assertThat(coderPrompts.get(1))
			.contains("Changes requested (round 1)",
					"[SECURITY, HIGH, SEC-INPUT-001] `Health.java:1` Echoes the request's headers",
					"[STANDARDS, HIGH, SEC-INPUT-001] `Health.java:1` Echoes the request's headers")
			.doesNotContain("[system]", "Expose GET /health");

		// Each turn's change is on the branch, committed as the user who started the run
		List<RevCommit> commits = github.log(branch, "main");
		assertThat(commits).hasSize(2);
		assertThat(commits.get(0).getName()).isEqualTo(packet.change().headSha());
		assertThat(commits).allSatisfy(commit -> {
			assertThat(commit.getAuthorIdent().getName()).isEqualTo("Alice Example");
			assertThat(commit.getAuthorIdent().getEmailAddress()).isEqualTo("alice@example.com");
			assertThat(commit.getFullMessage()).startsWith("Add a health endpoint")
				.contains("Co-authored-by: sdlc-coder", "Sdlc-Run: " + runId);
		});

		// The reviewers: two sessions of the run, one per kind, each reviewing twice;
		// the second time, only the commit since its last review
		assertThat(reviewer.agents().sessions(runId)).hasSize(2);
		List<String> reviews = reviewer.agents().prompts(runId);
		assertThat(reviews).hasSize(4);
		assertThat(reviews).filteredOn(prompt -> prompt.contains("since your last review")).hasSize(2);
		assertThat(sessionNames(reviewer, runId)).containsExactlyInAnyOrder("security-reviewer", "standards-reviewer");

		// ... and the two reviews of each commit ran at once
		List<StoredEvent> events = repository().events(runId, 0);
		for (int round = 0; round <= 1; round++) {
			long lastStarted = Math.max(seq(events, "stage.started", "security", round),
					seq(events, "stage.started", "standards", round));
			long firstCompleted = Math.min(seq(events, "stage.completed", "security", round),
					seq(events, "stage.completed", "standards", round));
			assertThat(lastStarted).as("both reviews of round %d started before either ended", round)
				.isLessThan(firstCompleted);
		}

		// The hosts' progress reached the run's log over A2A: the coder's text and tool call
		assertThat(events).anySatisfy(event -> {
			assertThat(event.type()).isEqualTo("text");
			assertThat(data(event).path("actor").asString()).isEqualTo("coder");
			assertThat(data(event).path("text").asString()).contains("Added a health endpoint");
		});
		assertThat(events).anySatisfy(event -> {
			assertThat(event.type()).isEqualTo("tool-call");
			assertThat(data(event).path("actor").asString()).isEqualTo("coder");
		});

		// The approver gets the second round's change, its findings still open, and the
		// dev deployment of it
		assertThat(packet.iteration()).isEqualTo(1);
		assertThat(packet.unresolved()).isTrue();
		assertThat(packet.verdict().reports()).extracting(report -> report.kind())
			.containsExactlyInAnyOrder(ReviewKind.SECURITY, ReviewKind.STANDARDS);
		assertThat(packet.deploy()).isNotNull();
		assertThat(packet.deploy().deployed()).isTrue();
		assertThat(packet.deploy().url()).isEqualTo("https://dev-shop.apps.example.com");
		assertThat(packet.deploy().appName()).isEqualTo("dev-shop-" + runId);
		assertThat(waiting.deployUrl()).isEqualTo("https://dev-shop.apps.example.com");

		// Every host ran the run as the user whose token the orchestrator forwarded: the
		// run is hers, every ACP session's principal is hers, and the broker exchanged her
		// token, for the role's systems only
		for (Host host : List.of(coder, reviewer, deployer)) {
			HostRun run = host.runs().find(runId).orElseThrow();
			assertThat(run.ownerId()).isEqualTo(ALICE);
			assertThat(run.pool().sessions().open()).isNotEmpty()
				.allSatisfy(session -> assertThat(session.principal().name()).isEqualTo(ALICE));
		}
		assertThat(coder.broker().exchanges.subList(coderExchanges, coder.broker().exchanges.size()))
			.singleElement()
			.isEqualTo(new Exchange(aliceToken, ALICE, List.of("github")));
		assertThat(reviewer.broker().exchanges.subList(reviewerExchanges, reviewer.broker().exchanges.size()))
			.singleElement()
			.isEqualTo(new Exchange(aliceToken, ALICE, List.of("github")));
		assertThat(deployer.broker().exchanges.subList(deployerExchanges, deployer.broker().exchanges.size()))
			.singleElement()
			.isEqualTo(new Exchange(aliceToken, ALICE, List.of("github", "cloud-foundry")));
		assertThat(coder.broker().accesses).extracting(Access::system).containsOnly("github");
		assertThat(reviewer.broker().accesses).extracting(Access::system).containsOnly("github");
		assertThat(deployer.broker().accesses.subList(deployerAccesses, deployer.broker().accesses.size()))
			.contains(new Access("cloud-foundry", ALICE));

		// Each role's agent gets its role's MCP servers: only the deployer's has one,
		// cloud-foundry, behind the run's loopback proxy, with no credential in sight
		assertThat(coder.agents().sessions(runId)).allSatisfy(session -> assertThat(session.mcpServers()).isEmpty());
		assertThat(reviewer.agents().sessions(runId))
			.allSatisfy(session -> assertThat(session.mcpServers()).isEmpty());
		assertThat(deployer.agents().sessions(runId)).singleElement()
			.satisfies(session -> assertThat(session.mcpServers()).singleElement()
				.isInstanceOfSatisfying(AcpSchema.McpServerHttp.class, server -> {
					assertThat(server.name()).isEqualTo("cloud-foundry");
					assertThat(server.url()).startsWith("http://127.0.0.1:").doesNotContain("example.com");
					assertThat(server.headers()).isNullOrEmpty();
				}));

		// Approved: the run goes on from where it stopped, and opens the pull request
		runs().decide(alice, runId, ApprovalDecision.approve());
		Run done = await(runId, RunStatus.SUCCEEDED);

		assertThat(done.pullRequest()).startsWith("https://github.com/acme/shop/pull/");
		assertThat(github.pullRequests).filteredOn(call -> call.body().path("head").asString().equals(branch))
			.singleElement()
			.satisfies(call -> {
				assertThat(call.body().path("base").asString()).isEqualTo("main");
				assertThat(call.body().path("title").asString()).isEqualTo("Add a health endpoint");
				assertThat(call.body().path("body").asString()).contains("Run `" + runId + "`", "SEC-INPUT-001",
						"https://dev-shop.apps.example.com");
			});
		// No more agent turns after the approval
		assertThat(coder.agents().prompts(runId)).hasSize(2);

		// Every host released the run, at the orchestrator's request as the user
		for (Host host : List.of(coder, reviewer, deployer)) {
			assertThat(host.runs().find(runId)).as(host.role() + " released the run").isEmpty();
		}
	}

	@Test
	void takesTheApproversCommentToTheCodersLiveSessionThenEndsWithoutAPullRequestWhenRejected() {
		String runId = runs().start(alice, new NewRun(TestGitHub.REPOSITORY, null, null, TICKET)).id();
		await(runId, RunStatus.AWAITING_APPROVAL);
		String firstHead = repository().approval(runId).orElseThrow().change().headSha();

		runs().decide(alice, runId, ApprovalDecision.requestChanges("Answer JSON, not plain text"));
		await(runId, RunStatus.AWAITING_APPROVAL);

		// The interrupt didn't end the coder's session: the approver's comment went to it alone
		assertThat(coder.agents().of(runId)).hasSize(1);
		assertThat(coder.agents().sessions(runId)).hasSize(1);
		List<String> prompts = coder.agents().prompts(runId);
		assertThat(prompts).hasSizeGreaterThanOrEqualTo(3);
		assertThat(prompts.get(2)).contains("The approver asks:", "Answer JSON, not plain text")
			.doesNotContain("[system]", "Expose GET /health");
		assertThat(repository().approval(runId).orElseThrow().change().headSha()).isNotEqualTo(firstHead);

		int pullRequests = github.pullRequests.size();
		runs().decide(alice, runId, ApprovalDecision.reject("Not needed after all"));
		await(runId, RunStatus.REJECTED);

		assertThat(github.pullRequests).hasSize(pullRequests);
		for (Host host : List.of(coder, reviewer, deployer)) {
			assertThat(host.runs().find(runId)).as(host.role() + " released the run").isEmpty();
		}
	}

	@Test
	void hostsRefuseATokenTheOrchestratorDidNotObtain() {
		// Alice's token from another client of the same issuer: the broker would take it as
		// a subject token, so the hosts must not
		String otherClients = issuer.token(ALICE, "Alice Example", "alice@example.com", "another-client");
		for (Host host : List.of(coder, reviewer, deployer)) {
			int exchanges = host.broker().exchanges.size();

			ResponseEntity<String> refused = a2a(host, otherClients);
			assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
			assertThat(refused.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).contains("invalid_token",
					"The token was not issued to the orchestrator");
			assertThat(a2a(host, null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

			// The same call with the orchestrator's token gets past the resource server
			ResponseEntity<String> accepted = a2a(host, aliceToken);
			assertThat(accepted.getStatusCode()).isEqualTo(HttpStatus.OK);
			assertThat(accepted.getBody()).contains("\"error\"");

			assertThat(host.broker().exchanges).hasSize(exchanges);
		}
	}

	/**
	 * A JSON-RPC call for a task that doesn't exist.
	 */
	private static ResponseEntity<String> a2a(Host host, @Nullable String token) {
		return RestClient.create(host.url())
			.post()
			.uri("/a2a")
			.contentType(MediaType.APPLICATION_JSON)
			.header("A2A-Version", "1.0")
			.headers(headers -> {
				if (token != null) {
					headers.setBearerAuth(token);
				}
			})
			.body("{\"jsonrpc\": \"2.0\", \"id\": 1, \"method\": \"GetTask\", \"params\": {\"id\": \"no-such-task\"}}")
			.retrieve()
			.onStatus(status -> true, (request, response) -> {
			})
			.toEntity(String.class);
	}

	/**
	 * Signs the user in to the orchestrator, as {@code oauth2Login} stores her tokens.
	 */
	private static void signIn(String userId, String accessToken) {
		ClientRegistration registration = orchestrator.getBean(ClientRegistrationRepository.class)
			.findByRegistrationId("sso");
		Instant now = Instant.now();
		OAuth2AccessToken token = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, accessToken, now,
				now.plusSeconds(3600));
		orchestrator.getBean(OAuth2AuthorizedClientService.class)
			.saveAuthorizedClient(
					new OAuth2AuthorizedClient(registration, userId, token, new OAuth2RefreshToken("refresh", now)),
					UsernamePasswordAuthenticationToken.authenticated(userId, null, List.of()));
	}

	private static Runs runs() {
		return orchestrator.getBean(Runs.class);
	}

	private static RunRepository repository() {
		return orchestrator.getBean(RunRepository.class);
	}

	/**
	 * Waits for the run to reach the status, failing at once if it ends otherwise.
	 */
	private static Run await(String runId, RunStatus status) {
		Instant deadline = Instant.now().plusSeconds(60);
		while (Instant.now().isBefore(deadline)) {
			Run run = repository().find(runId).orElseThrow();
			if (run.status() == status) {
				return run;
			}
			if (run.status() != RunStatus.RUNNING && run.status() != RunStatus.AWAITING_APPROVAL) {
				throw new AssertionError("Run " + runId + " ended " + run.status() + " (" + run.failure()
						+ ") instead of " + status);
			}
			try {
				Thread.sleep(50);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(ex);
			}
		}
		throw new AssertionError("Run " + runId + " is still " + repository().find(runId).orElseThrow().status()
				+ ", not " + status);
	}

	/**
	 * The names of the agents whose sessions the run has on the host.
	 */
	private static List<String> sessionNames(Host host, String runId) {
		return host.runs()
			.find(runId)
			.orElseThrow()
			.pool()
			.sessions()
			.open()
			.stream()
			.map(AcpHarnessSession::name)
			.map(name -> name.substring(0, name.indexOf('.')))
			.toList();
	}

	/**
	 * Where in the run's log the reviews' stage event of a round is.
	 */
	private static long seq(List<StoredEvent> events, String type, String actor, int round) {
		List<StoredEvent> matching = new ArrayList<>();
		for (StoredEvent event : events) {
			JsonNode data = data(event);
			if (event.type().equals(type) && data.path("stage").asString().equals("reviews")
					&& data.path("actor").asString().equals(actor)) {
				matching.add(event);
			}
		}
		assertThat(matching).as("%s events of the %s review", type, actor).hasSizeGreaterThan(round);
		return matching.get(round).seq();
	}

	private static JsonNode data(StoredEvent event) {
		return json.readTree(event.payload());
	}

	/**
	 * Writes the coder's change for this turn.
	 */
	private static void editHealth(Path workspace) {
		try {
			Files.writeString(workspace.resolve("Health.java"),
					"class Health { String status() { return \"UP\"; } // edit " + edits.incrementAndGet() + "\n}\n");
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	/**
	 * A host in one role, with its scripted agents and its broker.
	 */
	record Host(String role, ConfigurableApplicationContext context, ScriptedAgents agents,
			RecordingBroker broker) implements AutoCloseable {

		static Host start(String role, Path tmp, Supplier<ScriptedAcpAgent> script, @Nullable Consumer<Path> edit) {
			ScriptedAgents agents = new ScriptedAgents(script);
			if (edit != null) {
				agents.editing(edit);
			}
			RecordingBroker broker = new RecordingBroker(role);
			return new Host(role, WireApps.host(role, tmp.resolve(role), issuer.uri(), agents, broker), agents,
					broker);
		}

		String url() {
			return WireApps.url(this.context);
		}

		HostRuns runs() {
			return this.context.getBean(HostRuns.class);
		}

		@Override
		public void close() {
			this.context.close();
		}

	}

}
