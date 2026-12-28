package org.tanzu.sdlc.run;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tanzu.agent.a2a.failure.TaskFailedException;
import org.tanzu.agent.a2a.progress.EncodedEvent;
import org.tanzu.agent.a2a.progress.ModelFrameCodec;
import org.tanzu.sdlc.agents.RunAgents;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.contract.AgentProfile.Permissions;
import org.tanzu.sdlc.contract.ChangeSummary;
import org.tanzu.sdlc.contract.DeployRequest;
import org.tanzu.sdlc.contract.DeployResult;
import org.tanzu.sdlc.contract.Finding;
import org.tanzu.sdlc.contract.ImplementRequest;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.contract.ReviewFeedback;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.ReviewReport;
import org.tanzu.sdlc.contract.ReviewRequest;
import org.tanzu.sdlc.contract.Role;
import org.tanzu.sdlc.contract.Severity;
import org.tanzu.sdlc.github.GitHubClient;
import org.tanzu.sdlc.github.Issue;
import org.tanzu.sdlc.github.PullRequest;
import org.tanzu.sdlc.github.Repository;
import org.tanzu.sdlc.identity.GrantCheck;
import org.tanzu.sdlc.identity.Grants;
import org.tanzu.sdlc.identity.SignedInUser;
import org.tanzu.sdlc.identity.TestIdentity;
import org.tanzu.sdlc.pipeline.ApprovalDecision;
import org.tanzu.sdlc.pipeline.ScriptedHosts;
import org.tanzu.sdlc.ticket.Ticket;
import org.tanzu.sdlc.triage.Triage;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.agent.model.ModelEvent.ModelFrameEvent;
import org.springframework.ai.chat.model.frame.ChatModelFrame.TextDelta;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;

/**
 * The event log the UI reads, as the real pipeline writes it: {@code mock/run-log.json}
 * in the UI's folder. The UI's tests read the same file, and so does its mock of this
 * API, so an event that changes here can't leave either of them behind.
 *
 * <p>
 * The hosts are scripted: a round of review that sends a finding back, a fix, a dev
 * deployment, then each of the approver's decisions; and a run whose coder fails. After
 * changing an event on purpose, write the file again and run the UI's tests:
 * <pre>./mvnw test -pl sdlc-orchestrator -am -Dtest=RunLogContractTests
 *     -Dsurefire.failIfNoSpecifiedTests=false -Drun-log.write=true</pre>
 */
@SpringBootTest
@ActiveProfiles("test")
class RunLogContractTests {

	private static final Path FILE = Path.of("src/main/frontend/mock/run-log.json");

	/** Stands for the run's id. The mock puts its own there. */
	private static final String RUN_ID = "RUN-ID";

	/** Stands for what the approver writes. The mock puts what was typed there. */
	private static final String COMMENT = "COMMENT";

	private static final List<String> SHAS = List.of("5b07d13a9e4c2f1b8d6a0c3e5f7a9b1c2d3e4f50",
			"9c41e2a7b3d5f9e1c2a4b6d8f0e2c4a6b8d0f2e4", "a1b2c3d4e5f60718293a4b5c6d7e8f9012345678");

	private static final String SOURCES = "src/main/java/com/acme/shop/checkout/";

	private static final List<String> FILES = List.of(SOURCES + "RateLimitFilter.java",
			SOURCES + "RateLimitProperties.java", "src/main/resources/application.yaml",
			"src/test/java/com/acme/shop/checkout/RateLimitFilterTests.java");

	private static final Finding SEC_021 = new Finding(ReviewKind.SECURITY, Severity.HIGH, "SEC-021", FILES.get(0), 41,
			"Rate-limit key read from X-Forwarded-For",
			"Any client could send a new header per request and skip the limit. Key on the signed-in user.");

	private static final Finding STD_014 = new Finding(ReviewKind.STANDARDS, Severity.MEDIUM, "STD-014", FILES.get(1),
			18, "Default capacity is a magic number", "Name the default as a constant.");

	private static final String SKILLS = "https://github.com/acme/sdlc-standards@main";

	private static final Map<String, ScriptedHosts> HOSTS = new ConcurrentHashMap<>();

	private static final SignedInUser ADA = new SignedInUser("u-ada", "ada", "Ada", "ada@example.com");

	/** How the hosts of the next run behave. */
	private static volatile Consumer<ScriptedHosts> setUp = RunLogContractTests::script;

	@TestBean
	ClientRegistrationRepository clientRegistrations;

	@TestBean
	RunAgents.Factory agents;

	@TestBean
	Triage triage;

	@MockitoBean
	GitHubClient github;

	@MockitoBean
	GrantCheck grants;

	@Autowired
	OAuth2AuthorizedClientService clients;

	@Autowired
	RunRepository repository;

	@Autowired
	Runs runs;

	/** Writes keys in one order: a stage's details have none. */
	private final JsonMapper json = JsonMapper.builder()
		.enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
		.build();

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

	static Triage triage() {
		return new Triage() {

			@Override
			public Plan plan(Ticket ticket, ExecutionContext context) {
				context.getPipeline()
					.publish(new ModelFrameEvent("triage/",
							new TextDelta("A per-user token bucket in front of checkout, configurable, with tests.")));
				return new Plan(ticket.repo(), ticket.title(),
						"Limit checkout requests per user with a token bucket, and answer 429 with Retry-After.",
						List.of("Token-bucket filter on /api/checkout", "429 with Retry-After when the bucket is empty",
								"Capacity and refill in configuration", "Tests for the limit and the reset"),
						ticket.issueUrl());
			}

			@Override
			public AgentProfile profile() {
				return new AgentProfile("chat-client", "nvidia/Qwen3.8-Flash-Next-NVFP4", null, null, List.of(), null,
						List.of());
			}

		};
	}

	@BeforeEach
	void signIn() {
		TestIdentity.signIn(this.clients, ADA.id(), "token-ada", Duration.ofMinutes(5));
		given(this.grants.status(ADA.id())).willReturn(new Grants(false, Map.of(), null));
		given(this.github.repository(ADA.id(), "acme/shop")).willReturn(new Repository("acme/shop", "main",
				"https://github.com/acme/shop.git", "https://github.com/acme/shop", "public", true));
		given(this.github.issue(ADA.id(), "acme/shop", 42)).willReturn(new Issue("acme/shop", 42,
				"Rate-limit the checkout API", "Checkout gets hammered by retries.",
				"https://github.com/acme/shop/issues/42", "grace", List.of(), null));
		given(this.github.openPullRequest(eq(ADA.id()), any()))
			.willReturn(new PullRequest(57, "https://github.com/acme/shop/pull/57", "open", false, true));
	}

	@AfterEach
	void reset() {
		setUp = RunLogContractTests::script;
	}

	@Test
	void theUiReadsTheLogThePipelineWrites() throws IOException {
		Map<String, List<Event>> logs = new LinkedHashMap<>();
		String approved = start();
		List<Event> opening = log(approved, RunStatus.AWAITING_APPROVAL, 0);
		logs.put("opening", opening);
		logs.put("approved", decide(approved, ApprovalDecision.approve(), RunStatus.SUCCEEDED, opening.size()));
		logs.put("rejected", decide(start(), ApprovalDecision.reject(COMMENT), RunStatus.REJECTED, opening.size()));
		logs.put("changesRequested", decide(start(), ApprovalDecision.requestChanges(COMMENT),
				RunStatus.AWAITING_APPROVAL, opening.size()));
		setUp = hosts -> {
			script(hosts);
			hosts.coder.behave((request, context) -> {
				throw new TaskFailedException("capacity", "This host's workspace volume has 12 MB left");
			});
		};
		logs.put("failed", log(start(), RunStatus.FAILED, 0));

		assertThat(logs.values().stream().flatMap(List::stream).map(Event::type))
			.as("every type of event is in the file")
			.containsAll(Arrays.stream(RunActivity.class.getPermittedSubclasses())
				.filter(Class::isRecord)
				.map(RunLogContractTests::type)
				.toList());
		String written = write(logs);
		if (Boolean.getBoolean("run-log.write")) {
			Files.writeString(FILE, written);
		}
		assertThat(written)
			.as("The UI reads events as %s has them. If the change is meant, write the file again (see this class).",
					FILE)
			.isEqualTo(Files.readString(FILE));
	}

	private String start() {
		return this.runs.start(ADA, new NewRun("acme/shop", null, 42, null)).id();
	}

	private List<Event> decide(String runId, ApprovalDecision decision, RunStatus end, int after) {
		await().atMost(Duration.ofSeconds(30)).until(() -> ended(runId, RunStatus.AWAITING_APPROVAL, 0));
		this.runs.decide(ADA, runId, decision);
		return log(runId, end, after);
	}

	/**
	 * The run's events after the given one, once the last of them says it got to the
	 * status.
	 */
	private List<Event> log(String runId, RunStatus status, int after) {
		await().atMost(Duration.ofSeconds(30)).until(() -> ended(runId, status, after));
		List<Event> events = this.repository.events(runId, after)
			.stream()
			.map(event -> new Event(event.type(), this.json.readValue(event.payload(), Map.class)))
			.toList();
		return takingTurns(events);
	}

	private boolean ended(String runId, RunStatus status, int after) {
		List<StoredEvent> events = this.repository.events(runId, after);
		return !events.isEmpty() && events.getLast().type().equals("status")
				&& this.json.readTree(events.getLast().payload()).path("status").asString().equals(status.name());
	}

	/**
	 * The reviewers work at once, in an order that is never the same: here they take
	 * turns, each keeping its own order.
	 */
	private static List<Event> takingTurns(List<Event> events) {
		List<Event> ordered = new ArrayList<>();
		Map<Object, List<Event>> reviews = new TreeMap<>();
		for (Event event : events) {
			Object actor = event.data().get("actor");
			if ("security".equals(actor) || "standards".equals(actor)) {
				reviews.computeIfAbsent(actor, a -> new ArrayList<>()).add(event);
			}
			else {
				ordered.addAll(turns(reviews));
				ordered.add(event);
			}
		}
		return ordered;
	}

	private static List<Event> turns(Map<Object, List<Event>> reviews) {
		record Turn(int number, Event event) {
		}
		List<Event> turns = reviews.values().stream().flatMap(own -> {
			List<Turn> numbered = new ArrayList<>();
			own.forEach(event -> numbered.add(new Turn(numbered.size(), event)));
			return numbered.stream();
		}).sorted(Comparator.comparingInt(Turn::number)).map(Turn::event).toList();
		reviews.clear();
		return turns;
	}

	/** One event a line, so that a change reads as one. */
	private String write(Map<String, List<Event>> logs) {
		return logs.entrySet()
			.stream()
			.map(log -> "  \"" + log.getKey() + "\": [\n" + log.getValue()
				.stream()
				.map(event -> "    " + this.json.writeValueAsString(event))
				.collect(Collectors.joining(",\n")) + "\n  ]")
			.collect(Collectors.joining(",\n", "{\n", "\n}\n"));
	}

	private static String type(Class<?> activity) {
		return switch (activity.getSimpleName()) {
			case "Status" -> "status";
			case "StageStarted" -> "stage.started";
			case "StageCompleted" -> "stage.completed";
			case "StageFailed" -> "stage.failed";
			case "Decision" -> "decision";
			case "Text" -> "text";
			case "ToolCall" -> "tool-call";
			case "AgentPlan" -> "plan";
			case "Profile" -> "agent.profile";
			case "Usage" -> "usage";
			case "Alert" -> "alert";
			default -> throw new IllegalArgumentException("Add " + activity.getSimpleName() + " here and to the script");
		};
	}

	private static void script(ScriptedHosts hosts) {
		// As the hosts' roles/<role>.yaml and manifest.yml set them up
		hosts.profiles.put(Role.CODER, new AgentProfile("opencode", "thinkingmachines/Inkling-2-Mini", null,
				Permissions.APPROVE, List.of(), null, List.of()));
		hosts.profiles.put(Role.REVIEWER, new AgentProfile("goose", "Qwen/Qwen3.8-27B-FP8", "smart_approve",
				Permissions.READ_ONLY, List.of("security-review", "org-standards"), SKILLS, List.of()));
		hosts.profiles.put(Role.DEPLOYER, new AgentProfile("goose", "nvidia/Qwen3.8-Flash-Next-NVFP4", null,
				Permissions.APPROVE, List.of("cf-dev-deploy"), SKILLS, List.of("cloud-foundry")));
		hosts.coder.behave(RunLogContractTests::implement);
		hosts.reviewer.behave(RunLogContractTests::review);
		hosts.deployer.behave(RunLogContractTests::deploy);
	}

	private static ChangeSummary implement(ImplementRequest request, ExecutionContext context) {
		ReviewFeedback feedback = request.feedback();
		int round = (feedback != null) ? feedback.iteration() : 0;
		Progress progress = new Progress(context, "coder-" + round);
		String summary = switch (round) {
			case 0 -> {
				progress.works(9, "read CheckoutController.java", "write RateLimitFilter.java",
						"write RateLimitProperties.java", "write RateLimitFilterTests.java", "bash ./mvnw -q test");
				yield "Add a token-bucket rate limit to checkout";
			}
			case 1 -> {
				progress.works(58, "read RateLimitFilter.java", "edit RateLimitFilter.java", "bash ./mvnw -q test");
				yield "Key the bucket on the principal, not a header";
			}
			default -> {
				progress.works(74, "edit RateLimitFilter.java", "bash ./mvnw -q test");
				yield "Log the rejected key at debug level";
			}
		};
		progress.says(summary + ". Tests pass.");
		return new ChangeSummary("sdlc/" + RUN_ID, SHAS.get(round), FILES, summary);
	}

	private static ReviewReport review(ReviewRequest request, ExecutionContext context) {
		int round = SHAS.indexOf(request.headSha());
		Progress progress = new Progress(context, request.kind().name().toLowerCase(Locale.ROOT) + "-" + round);
		if (request.kind() == ReviewKind.STANDARDS) {
			progress.works(11 + 6 * round, "read RateLimitProperties.java", "read application.yaml");
			return new ReviewReport(request.kind(), request.headSha(), List.of(STD_014),
					"One constant to name; the rest follows the standards.", List.of(ScriptedHosts.STANDARDS));
		}
		progress.works(12 + 8 * round, "read RateLimitFilter.java", "grep -rn getHeader src/main",
				"read CheckoutController.java");
		return (round == 0)
				? new ReviewReport(request.kind(), request.headSha(), List.of(SEC_021),
						"The limit can be skipped with a header.", List.of(ScriptedHosts.STANDARDS))
				: new ReviewReport(request.kind(), request.headSha(), List.of(), "The key is the signed-in user now.",
						List.of(ScriptedHosts.STANDARDS));
	}

	private static DeployResult deploy(DeployRequest request, ExecutionContext context) {
		String app = "dev-shop-" + RUN_ID;
		new Progress(context, "deploy-" + SHAS.indexOf(request.headSha())).works(7, "read pom.xml",
				"pushApplicationFromSource " + app);
		return new DeployResult(true, app, "https://" + app + ".apps.dev.example.com",
				"A Spring Boot web app: deployed with 1G");
	}

	/** What a host forwards of its agent's turn, in the wire format its events come in. */
	private record Progress(ExecutionContext context, String turn) {

		/**
		 * Makes a plan of the calls, and each of them in turn.
		 * @param percent how much of its context the agent has used after the first
		 */
		void works(int percent, String... calls) {
			for (int i = 0; i < calls.length; i++) {
				String id = this.turn + "-" + i;
				String tool = calls[i].substring(0, calls[i].indexOf(' '));
				String kind = switch (tool) {
					case "read", "grep" -> "read";
					case "write", "edit" -> "edit";
					default -> "execute";
				};
				send(plan(calls, i),
						new EncodedEvent(RunEventMapper.TOOL_CALL_STARTED, "",
								Map.of("id", id, "title", calls[i], "kind", kind, "status", "pending")),
						new EncodedEvent(RunEventMapper.TOOL_CALL_UPDATED, "", Map.of("id", id, "status", "in_progress")));
				send(new EncodedEvent(RunEventMapper.TOOL_CALL_UPDATED, "", Map.of("id", id, "status", "completed")),
						new EncodedEvent(RunEventMapper.USAGE, "", Map.of("contextUsed", (percent + 4 * i) * 1280,
								"contextSize", 128000)));
			}
			send(plan(calls, calls.length));
		}

		void says(String text) {
			send(new EncodedEvent(ModelFrameCodec.TEXT_DELTA, "", Map.of("text", text)));
		}

		private void send(EncodedEvent... events) {
			this.context.getPipeline().publish(RunEventMapperTests.progress(this.context.getPath(), events));
		}

		private static EncodedEvent plan(String[] calls, int current) {
			List<Map<String, String>> entries = new ArrayList<>();
			for (int i = 0; i < calls.length; i++) {
				entries.add(Map.of("content", calls[i], "priority", "medium", "status",
						(i < current) ? "completed" : (i == current) ? "in_progress" : "pending"));
			}
			return new EncodedEvent(RunEventMapper.PLAN, "", Map.of("entries", entries));
		}

	}

	/** An event as the file has it: the UI's reader numbers and dates them. */
	private record Event(String type, Map<?, ?> data) {
	}

}
