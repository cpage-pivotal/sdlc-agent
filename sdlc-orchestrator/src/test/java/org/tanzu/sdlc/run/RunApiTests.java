package org.tanzu.sdlc.run;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tanzu.sdlc.agents.RunAgents;
import org.tanzu.sdlc.github.GitHubClient;
import org.tanzu.sdlc.github.Issue;
import org.tanzu.sdlc.github.PullRequest;
import org.tanzu.sdlc.github.PullRequestDraft;
import org.tanzu.sdlc.github.Repository;
import org.tanzu.sdlc.identity.GrantCheck;
import org.tanzu.sdlc.identity.GrantRequiredException;
import org.tanzu.sdlc.identity.Grants;
import org.tanzu.sdlc.identity.TestIdentity;
import org.tanzu.sdlc.pipeline.RunIds;
import org.tanzu.sdlc.pipeline.ScriptedHosts;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The runs API over the real pipeline, runner and database, with in-process stand-ins for
 * the hosts and GitHub: a run started, followed on its stream, decided, cancelled,
 * retried and discarded, by its owner only.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RunApiTests {

	static final Map<String, ScriptedHosts> HOSTS = new ConcurrentHashMap<>();

	/** How the hosts of the next run behave. */
	static volatile Consumer<ScriptedHosts> setUp = hosts -> {
	};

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
	OAuth2AuthorizedClientService clients;

	@Autowired
	RunRepository repository;

	@Autowired
	Runs runs;

	private final JsonMapper json = JsonMapper.builder().build();

	static ClientRegistrationRepository clientRegistrations() {
		return TestIdentity.registrations();
	}

	static RunAgents.Factory agents() {
		return (runId, ownerId) -> HOSTS.computeIfAbsent(runId, id -> {
			ScriptedHosts hosts = new ScriptedHosts(id);
			setUp.accept(hosts);
			return hosts;
		});
	}

	@BeforeEach
	void signIn() {
		TestIdentity.signIn(this.clients, "u-ada", "token-ada", Duration.ofMinutes(5));
		given(this.grants.status("u-ada")).willReturn(new Grants(false, Map.of(), null));
		given(this.github.repository("u-ada", "acme/demo")).willReturn(new Repository("acme/demo", "main",
				"https://github.com/acme/demo.git", "https://github.com/acme/demo", "public", true));
		given(this.github.issue("u-ada", "acme/demo", 12)).willReturn(new Issue("acme/demo", 12,
				"Add a health endpoint", "Expose GET /health.", "https://github.com/acme/demo/issues/12", "grace",
				List.of(), null));
		given(this.github.openPullRequest(eq("u-ada"), any()))
			.willReturn(new PullRequest(7, "https://github.com/acme/demo/pull/7", "open", false, true));
	}

	@AfterEach
	void reset() {
		setUp = hosts -> {
		};
	}

	@Test
	void startsARunFromAnIssueAndFollowsItToItsPullRequest() throws Exception {
		String id = start("{\"repository\": \"acme/demo\", \"issue\": 12}");

		awaitStatus(id, RunStatus.AWAITING_APPROVAL);
		this.mvc.perform(get("/api/runs/{id}", id).with(ada()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.title").value("Add a health endpoint"))
			.andExpect(jsonPath("$.stage").value("approve"))
			.andExpect(jsonPath("$.deployUrl").value("https://dev-demo-run.apps.example.com"));
		this.mvc.perform(get("/api/runs/{id}/approval", id).with(ada()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.packet.change.headSha").value("sha1"))
			.andExpect(jsonPath("$.packet.plan.issueUrl").value("https://github.com/acme/demo/issues/12"))
			.andExpect(jsonPath("$.unresolved").value(false))
			.andExpect(jsonPath("$.standards[0]").value("org-standards@8ae7aaf85bd1"));
		this.mvc.perform(get("/api/runs").with(ada())).andExpect(jsonPath("$[0].id").value(id));

		// Joining late: the log so far, then the stream stays open while the run can go on
		MvcResult stream = this.mvc.perform(get("/api/runs/{id}/events", id).with(ada()))
			.andExpect(request().asyncStarted())
			.andExpect(header().string("X-Accel-Buffering", "no"))
			.andReturn();
		await().untilAsserted(() -> assertThat(types(stream)).contains("alert:awaiting_approval"));
		assertThat(types(stream)).startsWith("status:RUNNING", "stage.started:triage", "alert:started")
			.contains("stage.started:implement", "stage.completed:implement", "alert:change_ready", "alert:all_clear",
					"alert:deploy_succeeded", "status:AWAITING_APPROVAL")
			.contains("agent.profile:triage", "agent.profile:coder", "agent.profile:security",
					"agent.profile:standards", "agent.profile:deployer");
		assertThat(data(stream)).filteredOn(event -> event.path("type").asString().equals("agent.profile"))
			.filteredOn(event -> event.path("data").path("actor").asString().equals("deployer"))
			.singleElement()
			.satisfies(event -> assertThat(event.path("data").path("profile").path("mcpServers").path(0).asString())
				.isEqualTo("cloud-foundry"));
		assertThat(seqs(stream)).isSorted().doesNotHaveDuplicates();

		this.mvc.perform(post("/api/runs/{id}/decision", id).with(ada())
			.with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"kind\": \"APPROVED\"}")).andExpect(status().isOk());

		awaitStatus(id, RunStatus.SUCCEEDED);
		// The open stream heard the rest, then ended with the run
		await().untilAsserted(() -> assertThat(types(stream)).contains("decision:APPROVED", "alert:pr_opened",
				"status:SUCCEEDED"));
		Run done = this.repository.find(id).orElseThrow();
		assertThat(done.pullRequest()).isEqualTo("https://github.com/acme/demo/pull/7");
		assertThat(done.deployUrl()).isNull();
		assertThat(done.decision().kind().name()).isEqualTo("APPROVED");
		verify(this.github).openPullRequest(eq("u-ada"),
				org.mockito.ArgumentMatchers.<PullRequestDraft>argThat(draft -> draft.head().equals("sdlc/" + id)
						&& draft.body().contains("Closes #12")));
		assertThat(HOSTS.get(id).released).containsExactly("demo");

		// A finished run's stream replays from where the client was, then ends
		MvcResult replay = this.mvc.perform(get("/api/runs/{id}/events", id).with(ada()).header("Last-Event-ID", "3"))
			.andExpect(request().asyncStarted())
			.andReturn();
		await().untilAsserted(() -> assertThat(types(replay)).last().isEqualTo("status:SUCCEEDED"));
		assertThat(seqs(replay).get(0)).isEqualTo(4L);

		this.mvc.perform(post("/api/runs/{id}/decision", id).with(ada())
			.with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"kind\": \"APPROVED\"}"))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("not_awaiting_approval"));
	}

	@Test
	void aFreeTextRunGoesBackToTheCoderWithTheApproversCommentThenIsRejected() throws Exception {
		String id = start("{\"repository\": \"acme/demo\", \"baseBranch\": \"develop\", "
				+ "\"text\": \"Add a health endpoint\\nIt should return UP.\"}");
		awaitStatus(id, RunStatus.AWAITING_APPROVAL);
		assertThat(this.repository.find(id).orElseThrow().ticket().repo().baseBranch()).isEqualTo("develop");

		this.mvc.perform(post("/api/runs/{id}/decision", id).with(ada())
			.with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"kind\": \"CHANGES_REQUESTED\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("invalid_request"));

		decide(id, "{\"kind\": \"CHANGES_REQUESTED\", \"comment\": \"Return JSON\"}");
		await().until(() -> HOSTS.get(id).coder.requests.size() == 2);
		awaitStatus(id, RunStatus.AWAITING_APPROVAL);
		assertThat(HOSTS.get(id).coder.requests.get(1).feedback().comment()).isEqualTo("Return JSON");
		this.mvc.perform(get("/api/runs/{id}/approval", id).with(ada()))
			.andExpect(jsonPath("$.packet.change.headSha").value("sha2"))
			.andExpect(jsonPath("$.packet.iteration").value(1));

		decide(id, "{\"kind\": \"REJECTED\", \"comment\": \"Not needed\"}");
		awaitStatus(id, RunStatus.REJECTED);
		assertThat(this.repository.find(id).orElseThrow().pullRequest()).isNull();
		assertThat(eventTypes(id))
			.containsSubsequence("alert:change_ready", "decision:CHANGES_REQUESTED", "alert:changes_requested",
					"alert:fix_applied", "decision:REJECTED", "alert:rejected")
			.doesNotContain("alert:pr_opened");
	}

	@Test
	void cancelsARunThenRetriesItThenDiscardsIt() throws Exception {
		CountDownLatch working = new CountDownLatch(1);
		setUp = hosts -> {
			hosts.coder.behave((request, context) -> {
				working.countDown();
				try {
					Thread.sleep(Long.MAX_VALUE);
				}
				catch (InterruptedException ex) {
					Thread.currentThread().interrupt();
				}
				throw new IllegalStateException("interrupted");
			});
		};
		String id = start("{\"repository\": \"acme/demo\", \"issue\": 12}");
		assertThat(working.await(10, TimeUnit.SECONDS)).isTrue();

		this.mvc.perform(post("/api/runs/{id}/retry", id).with(ada()).with(csrf()))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("not_retryable"));
		this.mvc.perform(post("/api/runs/{id}/cancel", id).with(ada()).with(csrf()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("CANCELLED"));
		this.mvc.perform(post("/api/runs/{id}/cancel", id).with(ada()).with(csrf()))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.code").value("not_running"));

		ScriptedHosts hosts = HOSTS.get(id);
		hosts.coder.behave((request, context) -> new org.tanzu.sdlc.contract.ChangeSummary("sdlc/" + id, "sha9",
				List.of("App.java"), "Done this time"));
		this.mvc.perform(post("/api/runs/{id}/retry", id).with(ada()).with(csrf()))
			.andExpect(status().isOk());
		awaitStatus(id, RunStatus.AWAITING_APPROVAL);
		this.mvc.perform(get("/api/runs/{id}/approval", id).with(ada()))
			.andExpect(jsonPath("$.packet.change.headSha").value("sha9"));

		this.mvc.perform(delete("/api/runs/{id}", id).with(ada()).with(csrf()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("DISCARDED"));
		assertThat(hosts.released).containsExactly("demo");
		this.mvc.perform(post("/api/runs/{id}/retry", id).with(ada()).with(csrf()))
			.andExpect(status().isConflict());
	}

	@Test
	void aFailedStageFailsTheRunWithTheHostsReason() throws Exception {
		setUp = hosts -> hosts.coder.behave((request, context) -> {
			throw new org.tanzu.agent.a2a.failure.TaskFailedException("capacity", "No space left on the volume");
		});
		String id = start("{\"repository\": \"acme/demo\", \"issue\": 12}");

		awaitStatus(id, RunStatus.FAILED);
		this.mvc.perform(get("/api/runs/{id}", id).with(ada()))
			.andExpect(jsonPath("$.failure.code").value("capacity"))
			.andExpect(jsonPath("$.stage").value("implement"));
		assertThat(eventTypes(id)).contains("stage.failed:implement", "alert:failed", "status:FAILED");
	}

	@Test
	void aRunIsItsOwnersAlone() throws Exception {
		String id = start("{\"repository\": \"acme/demo\", \"issue\": 12}");
		awaitStatus(id, RunStatus.AWAITING_APPROVAL);

		this.mvc.perform(get("/api/runs/{id}", id).with(grace()))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("run_not_found"));
		this.mvc.perform(get("/api/runs/{id}/events", id).with(grace())).andExpect(status().isNotFound());
		this.mvc.perform(post("/api/runs/{id}/decision", id).with(grace())
			.with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"kind\": \"APPROVED\"}")).andExpect(status().isNotFound());
		this.mvc.perform(get("/api/runs").with(grace()))
			.andExpect(jsonPath("$[?(@.id == '" + id + "')]").isEmpty());
		this.mvc.perform(get("/api/runs/{id}", id)).andExpect(status().isUnauthorized());
	}

	@Test
	void aRunNeedsEveryGrantAndPushRightsAndOneTicket() throws Exception {
		this.mvc.perform(post("/api/runs").with(ada())
			.with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"repository\": \"acme/demo\", \"issue\": 12, \"text\": \"Both\"}"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("invalid_request"));

		given(this.grants.status("u-ada")).willReturn(new Grants(true, Map.of("github", true, "cloud-foundry", false),
				URI.create("https://broker.example.com/grants")));
		willThrow(new GrantRequiredException(List.of("cloud-foundry"), URI.create("https://broker.example.com/grants")))
			.given(this.grants)
			.require("u-ada");
		this.mvc.perform(post("/api/runs").with(ada())
			.with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"repository\": \"acme/demo\", \"issue\": 12}"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("user_delegation_required"))
			.andExpect(jsonPath("$.systems[0]").value("cloud-foundry"));

		given(this.grants.status("u-ada")).willReturn(new Grants(true, Map.of("github", true, "cloud-foundry", true),
				URI.create("https://broker.example.com/grants")));
		given(this.github.repository("u-ada", "acme/demo")).willReturn(new Repository("acme/demo", "main",
				"https://github.com/acme/demo.git", "https://github.com/acme/demo", "public", false));
		this.mvc.perform(post("/api/runs").with(ada())
			.with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"repository\": \"acme/demo\", \"issue\": 12}"))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("push_required"));

		this.mvc.perform(post("/api/runs").with(ada())
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"repository\": \"acme/demo\", \"issue\": 12}")).andExpect(status().isForbidden());
	}

	@Test
	void aRunCutOffByARestartFailsToBeRetried() {
		Run cutOff = Run.started(RunIds.next(), "u-ada", RunEventMapperTests.TICKET, Instant.now());
		this.repository.insert(cutOff);
		this.repository.stage(cutOff.id(), "implement", 0);

		assertThat(this.runs.failInterrupted()).isPositive();

		Run failed = this.repository.find(cutOff.id()).orElseThrow();
		assertThat(failed.status()).isEqualTo(RunStatus.FAILED);
		assertThat(failed.failure().code()).isEqualTo(Runs.INTERRUPTED);
		assertThat(eventTypes(cutOff.id())).containsExactly("alert:failed", "status:FAILED");
	}

	private String start(String body) throws Exception {
		MvcResult result = this.mvc
			.perform(post("/api/runs").with(ada())
				.with(csrf())
				.contentType(MediaType.APPLICATION_JSON)
				.content(body))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("RUNNING"))
			.andReturn();
		String id = this.json.readTree(result.getResponse().getContentAsString()).path("id").asString();
		assertThat(result.getResponse().getHeader("Location")).isEqualTo("/api/runs/" + id);
		return id;
	}

	private void decide(String id, String body) throws Exception {
		this.mvc.perform(post("/api/runs/{id}/decision", id).with(ada())
			.with(csrf())
			.contentType(MediaType.APPLICATION_JSON)
			.content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RUNNING"));
	}

	private void awaitStatus(String id, RunStatus status) {
		await().atMost(Duration.ofSeconds(30))
			.until(() -> this.repository.find(id).map(Run::status).orElse(null) == status);
	}

	/**
	 * The run's log as {@code type:detail}.
	 */
	private List<String> eventTypes(String id) {
		return this.repository.events(id, 0).stream().map(e -> describe(this.json.readTree(e.envelope()))).toList();
	}

	/**
	 * What a stream sent so far, as {@code type:detail}.
	 */
	private List<String> types(MvcResult stream) throws Exception {
		return data(stream).stream().map(RunApiTests::describe).toList();
	}

	private List<Long> seqs(MvcResult stream) throws Exception {
		return data(stream).stream().map(event -> event.path("seq").asLong()).toList();
	}

	private List<JsonNode> data(MvcResult stream) throws Exception {
		List<JsonNode> events = new ArrayList<>();
		for (String line : stream.getResponse().getContentAsString().split("\n")) {
			if (line.startsWith("data:")) {
				events.add(this.json.readTree(line.substring("data:".length())));
			}
		}
		return events;
	}

	private static String describe(JsonNode event) {
		JsonNode data = event.path("data");
		String detail = switch (event.path("type").asString()) {
			case "status" -> data.path("status").asString();
			case "stage.started", "stage.completed", "stage.failed" -> data.path("stage").asString();
			case "alert" -> data.path("alert").asString();
			case "decision" -> data.path("kind").asString();
			default -> data.path("actor").asString();
		};
		return event.path("type").asString() + ":" + detail;
	}

	private static RequestPostProcessor ada() {
		return oidcLogin().clientRegistration(TestIdentity.registration()).idToken(token -> token.subject("u-ada"));
	}

	private static RequestPostProcessor grace() {
		return oidcLogin().clientRegistration(TestIdentity.registration()).idToken(token -> token.subject("u-grace"));
	}

}
