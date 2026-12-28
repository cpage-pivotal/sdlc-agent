package org.tanzu.sdlc.run;

import java.util.List;
import java.util.Map;

import org.a2aproject.sdk.client.TaskUpdateEvent;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.Task;
import org.a2aproject.sdk.spec.TaskState;
import org.a2aproject.sdk.spec.TaskStatus;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.a2aproject.sdk.spec.TextPart;
import org.junit.jupiter.api.Test;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.agent.a2a.failure.TaskFailedException;
import org.tanzu.agent.a2a.progress.EncodedEvent;
import org.tanzu.agent.a2a.progress.ModelFrameCodec;
import org.tanzu.agent.a2a.progress.ProgressMessages;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.contract.ChangeSummary;
import org.tanzu.sdlc.contract.DeployResult;
import org.tanzu.sdlc.contract.Finding;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.contract.ReviewFeedback;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.ReviewReport;
import org.tanzu.sdlc.contract.Severity;
import org.tanzu.sdlc.github.PullRequest;
import org.tanzu.sdlc.pipeline.AgentProfiled;
import org.tanzu.sdlc.pipeline.ApprovalDecision;
import org.tanzu.sdlc.pipeline.Candidate;
import org.tanzu.sdlc.pipeline.Change;
import org.tanzu.sdlc.pipeline.Decided;
import org.tanzu.sdlc.pipeline.PipelineGraph;
import org.tanzu.sdlc.pipeline.PipelineOutcome;
import org.tanzu.sdlc.pipeline.Review;
import org.tanzu.sdlc.pipeline.Reviewed;
import org.tanzu.sdlc.pipeline.ReviewVerdict;
import org.tanzu.sdlc.pipeline.Round;
import org.tanzu.sdlc.pipeline.RunEnd;
import org.tanzu.sdlc.run.RunActivity.AgentPlan;
import org.tanzu.sdlc.run.RunActivity.Alert;
import org.tanzu.sdlc.run.RunActivity.AlertKind;
import org.tanzu.sdlc.run.RunActivity.StageCompleted;
import org.tanzu.sdlc.run.RunActivity.StageFailed;
import org.tanzu.sdlc.run.RunActivity.StageStarted;
import org.tanzu.sdlc.run.RunActivity.Text;
import org.tanzu.sdlc.run.RunActivity.ToolCall;
import org.tanzu.sdlc.run.RunActivity.Usage;
import org.tanzu.sdlc.ticket.Ticket;

import org.springframework.ai.agent.AgentEvent;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.a2a.client.A2AClientEvent.A2ATaskUpdateEvent;
import org.springframework.ai.agent.graph.NodeEvent.NodeCompletedEvent;
import org.springframework.ai.agent.graph.NodeEvent.NodeFailedEvent;
import org.springframework.ai.agent.graph.NodeEvent.NodeStartedEvent;
import org.springframework.ai.agent.model.ModelEvent.ModelFrameEvent;
import org.springframework.ai.chat.model.frame.ChatModelFrame.ReasoningDelta;
import org.springframework.ai.chat.model.frame.ChatModelFrame.TextDelta;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the UI is told of a run's events, with the paths the pipeline's graph gives them.
 */
class RunEventMapperTests {

	static final Repo REPO = Repo.github("acme/demo", "main");

	static final Ticket TICKET = new Ticket(REPO, "Add a health endpoint", "Expose GET /health.",
			"https://github.com/acme/demo/issues/12");

	static final Plan PLAN = new Plan(REPO, "Add a health endpoint", "Expose GET /health.", List.of("Add it"),
			TICKET.issueUrl());

	private final RunEventMapper mapper = new RunEventMapper();

	@Test
	void triageStartsTheRunAloud() {
		assertThat(this.mapper.map(new NodeStartedEvent("", PipelineGraph.TRIAGE, TICKET))).satisfiesExactly(
				started -> assertThat(started).isEqualTo(new StageStarted("triage", Actor.TRIAGE, 0)),
				alert -> assertThat(alert).isInstanceOfSatisfying(Alert.class, a -> {
					assertThat(a.alert()).isEqualTo(AlertKind.STARTED);
					assertThat(a.actor()).isEqualTo(Actor.TRIAGE);
					assertThat(a.details()).containsEntry("issueUrl", TICKET.issueUrl());
				}));
	}

	@Test
	void tellsWhatEachAgentRunsWith() {
		AgentProfile reviewer = new AgentProfile("goose", "Qwen/Qwen3.8-27B-FP8", "smart_approve",
				AgentProfile.Permissions.DENY, List.of("security-review", "org-standards"), null, List.of());
		AgentProfile triage = new AgentProfile("chat-client", "nvidia/Qwen3.8-Flash-Next-NVFP4", null, null, List.of(),
				null, List.of());

		assertThat(this.mapper.map(new AgentProfiled("reviews[standards]/reviewer/", reviewer)))
			.containsExactly(new RunActivity.Profile(Actor.STANDARDS, reviewer));
		assertThat(this.mapper.map(new AgentProfiled("triage/", triage)))
			.containsExactly(new RunActivity.Profile(Actor.TRIAGE, triage));
	}

	@Test
	void eachStageSaysWhichRoundItWorksOn() {
		Round second = round(1);
		assertThat(this.mapper.map(new NodeStartedEvent("", PipelineGraph.IMPLEMENT, second)))
			.containsExactly(new StageStarted("implement", Actor.CODER, 1));
		assertThat(this.mapper.map(new NodeStartedEvent("", PipelineGraph.DEPLOY, reviewed(change(second, "sha2")))))
			.containsExactly(new StageStarted("deploy", Actor.DEPLOYER, 1));
		assertThat(this.mapper.map(new NodeStartedEvent("reviews[standards]/", "standards", change(second, "sha2"))))
			.containsExactly(new StageStarted("reviews", Actor.STANDARDS, 1));
	}

	@Test
	void theFirstChangeIsReadyForReviewAndALaterOneIsAFix() {
		assertThat(this.mapper.map(new NodeCompletedEvent("", PipelineGraph.IMPLEMENT, change(round(0), "sha1"))))
			.satisfiesExactly(done -> assertThat(done).isInstanceOfSatisfying(StageCompleted.class, d -> {
				assertThat(d.actor()).isEqualTo(Actor.CODER);
				assertThat(d.summary()).isEqualTo("Added the endpoint");
				assertThat(d.details()).containsEntry("headSha", "sha1");
			}), alert -> assertThat(alert).isInstanceOfSatisfying(Alert.class, a -> {
				assertThat(a.alert()).isEqualTo(AlertKind.CHANGE_READY);
				assertThat(a.actor()).isEqualTo(Actor.CODER);
				assertThat(a.message()).isEqualTo("Pushed sha1 for review");
			}));

		assertThat(this.mapper.map(new NodeCompletedEvent("", PipelineGraph.IMPLEMENT, change(round(2), "sha3c0ffee99"))))
			.filteredOn(Alert.class::isInstance)
			.singleElement()
			.isInstanceOfSatisfying(Alert.class, alert -> {
				assertThat(alert.alert()).isEqualTo(AlertKind.FIX_APPLIED);
				assertThat(alert.message()).isEqualTo("Pushed sha3c0f for round 2");
			});
	}

	@Test
	void aReviewWithBlockingFindingsRaisesThemAndOneWithoutIsAllClear() {
		Change change = change(round(0), "sha1");
		Finding injection = finding(ReviewKind.SECURITY, Severity.HIGH, "SEC-001");
		Finding naming = finding(ReviewKind.STANDARDS, Severity.LOW, "JAVA-NAME-002");

		List<RunActivity> security = this.mapper.map(new NodeCompletedEvent("reviews[security]/", "security",
				new Review(change, report(ReviewKind.SECURITY, injection, naming))));
		assertThat(security).first()
			.isInstanceOfSatisfying(StageCompleted.class, done -> assertThat(done.actor()).isEqualTo(Actor.SECURITY));
		assertThat(security).last().isInstanceOfSatisfying(Alert.class, alert -> {
			assertThat(alert.alert()).isEqualTo(AlertKind.FINDING_RAISED);
			assertThat(alert.actor()).isEqualTo(Actor.SECURITY);
			assertThat(alert.message()).isEqualTo("2 findings, 1 blocking in sha1");
			assertThat(alert.details()).containsEntry("blocking", 1).containsEntry("rules", List.of("SEC-001", "JAVA-NAME-002"));
		});

		List<RunActivity> standards = this.mapper.map(new NodeCompletedEvent("reviews[standards]/", "standards",
				new Review(change, report(ReviewKind.STANDARDS, naming))));
		assertThat(standards).last().isInstanceOfSatisfying(Alert.class, alert -> {
			assertThat(alert.alert()).isEqualTo(AlertKind.ALL_CLEAR);
			assertThat(alert.actor()).isEqualTo(Actor.STANDARDS);
			assertThat(alert.message()).isEqualTo("Nothing blocking in sha1; 1 finding");
		});
	}

	@Test
	void theDeploymentIsAnnouncedOrSkippedWithItsReason() {
		Reviewed reviewed = reviewed(change(round(0), "sha1"));
		assertThat(this.mapper.map(new NodeCompletedEvent("", PipelineGraph.DEPLOY,
				new Candidate(reviewed, new DeployResult(true, "dev-demo-x", "https://dev.example.com", "Up"), null))))
			.last()
			.isInstanceOfSatisfying(Alert.class, alert -> {
				assertThat(alert.alert()).isEqualTo(AlertKind.DEPLOY_SUCCEEDED);
				assertThat(alert.details()).containsEntry("url", "https://dev.example.com");
			});
		assertThat(this.mapper.map(new NodeCompletedEvent("", PipelineGraph.DEPLOY,
				new Candidate(reviewed, DeployResult.skipped("dev-demo-x", "A library: nothing to run"), null))))
			.last()
			.isInstanceOfSatisfying(Alert.class, alert -> {
				assertThat(alert.alert()).isEqualTo(AlertKind.DEPLOY_SKIPPED);
				assertThat(alert.message()).isEqualTo("A library: nothing to run");
			});
		assertThat(this.mapper.map(new NodeCompletedEvent("", PipelineGraph.DEPLOY,
				new Candidate(reviewed, null, new FailureReason("capacity", "No space left")))))
			.last()
			.isInstanceOfSatisfying(Alert.class, alert -> {
				assertThat(alert.alert()).isEqualTo(AlertKind.DEPLOY_SKIPPED);
				assertThat(alert.message()).isEqualTo("The deployer failed: No space left");
				assertThat(alert.details()).containsEntry("code", "capacity");
			});
	}

	@Test
	void askingForChangesOrRejectingIsAnnouncedButAnApprovalIsNot() {
		Candidate candidate = new Candidate(reviewed(change(round(0), "sha1")), null, null);
		assertThat(this.mapper.map(new NodeCompletedEvent("", PipelineGraph.APPROVE,
				new Decided(candidate, ApprovalDecision.approve()))))
			.singleElement()
			.isInstanceOf(StageCompleted.class);
		assertThat(this.mapper.map(new NodeCompletedEvent("", PipelineGraph.APPROVE,
				new Decided(candidate, ApprovalDecision.requestChanges("Return JSON")))))
			.last()
			.isInstanceOfSatisfying(Alert.class, alert -> {
				assertThat(alert.alert()).isEqualTo(AlertKind.CHANGES_REQUESTED);
				assertThat(alert.actor()).isEqualTo(Actor.PIPELINE);
				assertThat(alert.message()).isEqualTo("Changes requested: Return JSON");
				assertThat(alert.details()).containsEntry("comment", "Return JSON");
			});
		assertThat(this.mapper.map(new NodeCompletedEvent("", PipelineGraph.APPROVE,
				new Decided(candidate, ApprovalDecision.reject(null)))))
			.last()
			.isInstanceOfSatisfying(Alert.class, alert -> {
				assertThat(alert.alert()).isEqualTo(AlertKind.REJECTED);
				assertThat(alert.actor()).isEqualTo(Actor.PIPELINE);
				assertThat(alert.message()).isEqualTo("Rejected");
			});
	}

	@Test
	void theOpenedPullRequestIsAnnounced() {
		PipelineOutcome outcome = new PipelineOutcome(PipelineOutcome.Result.PULL_REQUEST_OPENED, REPO, "sdlc/x",
				"sha1", 1, new PullRequest(7, "https://github.com/acme/demo/pull/7", "open", false, true), null);
		assertThat(this.mapper.map(new NodeCompletedEvent("", PipelineGraph.OPEN_PULL_REQUEST, outcome))).last()
			.isInstanceOfSatisfying(Alert.class, alert -> {
				assertThat(alert.alert()).isEqualTo(AlertKind.PR_OPENED);
				assertThat(alert.details()).containsEntry("url", "https://github.com/acme/demo/pull/7");
			});
		// cleanup passes the same outcome on: no second announcement
		assertThat(this.mapper.map(new NodeCompletedEvent("", PipelineGraph.CLEANUP, outcome)))
			.noneMatch(Alert.class::isInstance);
		assertThat(this.mapper.map(new NodeStartedEvent("", PipelineGraph.CLEANUP, outcome)))
			.containsExactly(new StageStarted("cleanup", Actor.PIPELINE, 1));
	}

	@Test
	void aStageFailsWithItsReasonButAnInterruptIsNoFailure() {
		assertThat(this.mapper.map(new NodeFailedEvent("reviews[security]/", "security", change(round(0), "sha1"),
				new TaskFailedException("user_delegation_required", "Grant github first"))))
			.containsExactly(new StageFailed("reviews", Actor.SECURITY,
					new FailureReason("user_delegation_required", "Grant github first")));

		assertThat(this.mapper.map(new NodeFailedEvent("", PipelineGraph.APPROVE, "candidate",
				new InteractionRequiredException("packet", new RunIdentification("r", "r"), "approve"))))
			.isEmpty();
	}

	@Test
	void triageTextIsTriages() {
		assertThat(this.mapper.map(new ModelFrameEvent("triage/", new TextDelta("Reading"))))
			.containsExactly(new Text(Actor.TRIAGE, "Reading", false));
		assertThat(this.mapper.map(new ModelFrameEvent("triage/", new ReasoningDelta("", "Weighing it"))))
			.containsExactly(new Text(Actor.TRIAGE, "Weighing it", true));
		assertThat(this.mapper.map(new ModelFrameEvent("triage/", new TextDelta("")))).isEmpty();
	}

	@Test
	void aHostsProgressIsReadForWhoeverSentIt() {
		List<RunActivity> activities = this.mapper.map(progress("reviews[security]/reviewer/",
				new EncodedEvent(ModelFrameCodec.TEXT_DELTA, "", Map.of("text", "Looking at the SQL")),
				new EncodedEvent(RunEventMapper.TOOL_CALL_STARTED, "security-reviewer/",
						Map.of("v", 1, "runtime", "codex", "id", "call-1", "title", "Read App.java", "kind", "read",
								"status", "pending")),
				new EncodedEvent(RunEventMapper.TOOL_CALL_UPDATED, "security-reviewer/",
						Map.of("v", 1, "runtime", "codex", "id", "call-1", "status", "in_progress")),
				new EncodedEvent(RunEventMapper.PLAN, "security-reviewer/",
						Map.of("v", 1, "entries", List.of(Map.of("content", "Check inputs", "status", "pending")))),
				new EncodedEvent(RunEventMapper.USAGE, "security-reviewer/",
						Map.of("v", 1, "contextUsed", 1200, "contextSize", 200000, "costAmount", 0.02)),
				new EncodedEvent("acp.mode", "security-reviewer/", Map.of("v", 1, "modeId", "plan"))));

		assertThat(activities).containsExactly(new Text(Actor.SECURITY, "Looking at the SQL", false),
				new ToolCall(Actor.SECURITY, "call-1", "Read App.java", "read", "pending"),
				new ToolCall(Actor.SECURITY, "call-1", null, null, "in_progress"),
				new AgentPlan(Actor.SECURITY, List.of(new AgentPlan.Entry("Check inputs", null, "pending"))),
				new Usage(Actor.SECURITY, 1200, 200000, 0.02, null));

		assertThat(this.mapper.map(progress("coder/", new EncodedEvent(ModelFrameCodec.REASONING_DELTA, "",
				Map.of("text", "Hmm", "summary", ""))))).containsExactly(new Text(Actor.CODER, "Hmm", true));
		assertThat(this.mapper.map(progress("deployer/", new EncodedEvent(ModelFrameCodec.TEXT_DELTA, "",
				Map.of("text", "Pushing"))))).containsExactly(new Text(Actor.DEPLOYER, "Pushing", false));
	}

	@Test
	void aStatusMessageThatIsntProgressSaysNothing() {
		Message question = Message.builder()
			.role(Message.Role.ROLE_AGENT)
			.parts(List.of(new TextPart("Which branch?")))
			.build();
		assertThat(this.mapper.map(update("coder/", question))).isEmpty();
	}

	@Test
	void theRunsEndIsAnnounced() {
		Reviewed reviewed = new Reviewed(change(round(3), "sha4"), new ReviewVerdict("sha4",
				List.of(report(ReviewKind.SECURITY, finding(ReviewKind.SECURITY, Severity.CRITICAL, "SEC-009")))));
		Candidate candidate = new Candidate(reviewed,
				new DeployResult(true, "dev-demo-x", "https://dev.example.com", "Up"), null);

		assertThat(this.mapper.map(new RunEnd.AwaitingApproval(candidate.packet()), PipelineGraph.APPROVE))
			.singleElement()
			.isInstanceOfSatisfying(Alert.class, alert -> {
				assertThat(alert.alert()).isEqualTo(AlertKind.AWAITING_APPROVAL);
				assertThat(alert.message()).endsWith("(blocking findings are still open)");
				assertThat(alert.details()).containsEntry("deployUrl", "https://dev.example.com")
					.containsEntry("unresolved", true);
			});
		assertThat(this.mapper.map(new RunEnd.Failed(new FailureReason("capacity", "Full")), PipelineGraph.IMPLEMENT))
			.singleElement()
			.isInstanceOfSatisfying(Alert.class, alert -> {
				assertThat(alert.alert()).isEqualTo(AlertKind.FAILED);
				assertThat(alert.actor()).isEqualTo(Actor.CODER);
				assertThat(alert.details()).containsEntry("code", "capacity").containsEntry("stage", "implement");
			});
		assertThat(this.mapper.map(new RunEnd.Cancelled(), null)).isEmpty();
	}

	@Test
	void anActorIsKnownByItsPath() {
		assertThat(RunEventMapper.actorOf("")).isEqualTo(Actor.PIPELINE);
		assertThat(RunEventMapper.actorOf("triage/")).isEqualTo(Actor.TRIAGE);
		assertThat(RunEventMapper.actorOf("coder/")).isEqualTo(Actor.CODER);
		assertThat(RunEventMapper.actorOf("reviews[security]/reviewer/")).isEqualTo(Actor.SECURITY);
		assertThat(RunEventMapper.actorOf("reviews[standards]/reviewer/")).isEqualTo(Actor.STANDARDS);
		assertThat(RunEventMapper.actorOf("deployer/")).isEqualTo(Actor.DEPLOYER);
		assertThat(RunEventMapper.actorOf("reviews[other]/x/")).isEqualTo(Actor.PIPELINE);
	}

	static Round round(int iteration) {
		return (iteration == 0) ? Round.first(PLAN)
				: new Round(PLAN, new ReviewFeedback(iteration, List.of(), "Again"), iteration);
	}

	static Change change(Round round, String sha) {
		return new Change(round, new ChangeSummary("sdlc/x", sha, List.of("App.java"), "Added the endpoint"));
	}

	static Reviewed reviewed(Change change) {
		String sha = change.summary().headSha();
		return new Reviewed(change, new ReviewVerdict(sha, List.of(report(ReviewKind.SECURITY))));
	}

	static ReviewReport report(ReviewKind kind, Finding... findings) {
		return new ReviewReport(kind, "sha1", List.of(findings), "Reviewed", List.of());
	}

	static Finding finding(ReviewKind kind, Severity severity, String rule) {
		return new Finding(kind, severity, rule, "App.java", 3, "Problem " + rule, "Fix it");
	}

	static AgentEvent progress(String path, EncodedEvent... events) {
		return update(path, Message.builder()
			.role(Message.Role.ROLE_AGENT)
			.parts(ProgressMessages.parts(List.of(events)))
			.metadata(ProgressMessages.metadata())
			.build());
	}

	private static AgentEvent update(String path, Message message) {
		TaskStatus status = new TaskStatus(TaskState.TASK_STATE_WORKING, message, null);
		Task task = Task.builder().id("task-1").contextId("run-1").status(status).build();
		return new A2ATaskUpdateEvent(path,
				new TaskUpdateEvent(task, new TaskStatusUpdateEvent("task-1", status, "run-1", Map.of())));
	}

}
