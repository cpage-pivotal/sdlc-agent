package org.tanzu.sdlc.pipeline;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tanzu.agent.a2a.failure.TaskFailedException;
import org.tanzu.sdlc.contract.Finding;
import org.tanzu.sdlc.contract.ImplementRequest;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.ReviewReport;
import org.tanzu.sdlc.contract.ReviewRequest;
import org.tanzu.sdlc.contract.Severity;
import org.tanzu.sdlc.github.PullRequest;
import org.tanzu.sdlc.github.PullRequestDraft;
import org.tanzu.sdlc.identity.TestIdentity;
import org.tanzu.sdlc.identity.UserTokens;
import org.tanzu.sdlc.ticket.Ticket;
import org.tanzu.sdlc.triage.DirectTriage;

import org.springframework.ai.agent.AgentEvent;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.graph.NodeEvent.NodeCompletedEvent;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * The pipeline graph, run by the runner, over in-process stand-ins for the hosts, with
 * its checkpoints in the database: each runner here is built the way the application
 * builds one, so a second runner over the same database is the orchestrator after a
 * restart.
 */
@SpringBootTest
@ActiveProfiles("test")
class PipelineRunnerTests {

	static final Repo REPO = Repo.github("acme/demo", "main");

	static final Ticket TICKET = new Ticket(REPO, "Add a health endpoint", "Expose GET /health returning UP.",
			"https://github.com/acme/demo/issues/12");

	@Autowired
	JdbcCheckpointStore checkpoints;

	private final UserTokens tokens = TestIdentity.tokensOf("alice", "token-alice");

	private final List<Opened> opened = new CopyOnWriteArrayList<>();

	private final List<String> deleted = new CopyOnWriteArrayList<>();

	private final Recorder recorder = new Recorder();

	private String runId;

	private ScriptedHosts hosts;

	@BeforeEach
	void newRun() {
		this.runId = RunIds.next();
		this.hosts = new ScriptedHosts(this.runId);
	}

	@Test
	void stopsForApprovalAndOpensThePullRequestOnceApprovedAfterARestart() throws Exception {
		// Both reviews of a commit wait for each other: they only pass if they run at once
		CyclicBarrier together = new CyclicBarrier(2);
		this.hosts.reviewer.behave((request, context) -> {
			await(together);
			return ScriptedHosts.clean(request);
		});

		runner().start(this.runId, "alice", TICKET);

		ApprovalPacket packet = awaitingApproval();
		assertThat(packet.plan().title()).isEqualTo("Add a health endpoint");
		assertThat(packet.plan().issueUrl()).isEqualTo(TICKET.issueUrl());
		assertThat(packet.change().headSha()).isEqualTo("sha1");
		assertThat(packet.iteration()).isZero();
		assertThat(packet.verdict().reports()).extracting(ReviewReport::kind)
			.containsExactly(ReviewKind.SECURITY, ReviewKind.STANDARDS);
		assertThat(packet.unresolved()).isFalse();
		assertThat(packet.standards()).containsExactly("org-standards@8ae7aaf85bd1");
		assertThat(packet.deploy().url()).isEqualTo("https://dev-demo-run.apps.example.com");
		assertThat(this.checkpoints.exists(this.runId)).isTrue();
		assertThat(this.hosts.released).isEmpty();

		// Every call to a host carried the run's id as its A2A context
		assertThat(this.hosts.coder.sessions).containsOnly(this.runId);
		assertThat(this.hosts.reviewer.sessions).hasSize(2).containsOnly(this.runId);
		assertThat(this.hosts.deployer.requests).singleElement()
			.satisfies(request -> assertThat(request.headSha()).isEqualTo("sha1"));

		// A new runner, as after a restart, goes on from the checkpoint
		runner().resume(this.runId, "alice", ApprovalDecision.approve());

		PipelineOutcome outcome = completed();
		assertThat(outcome.result()).isEqualTo(PipelineOutcome.Result.PULL_REQUEST_OPENED);
		assertThat(outcome.pullRequest().htmlUrl()).isEqualTo("https://github.com/acme/demo/pull/7");
		assertThat(this.opened).singleElement().satisfies(pr -> {
			assertThat(pr.userId()).isEqualTo("alice");
			PullRequestDraft draft = pr.draft();
			assertThat(draft.repository()).isEqualTo("acme/demo");
			assertThat(draft.head()).isEqualTo("sdlc/" + this.runId);
			assertThat(draft.base()).isEqualTo("main");
			assertThat(draft.title()).isEqualTo("Add a health endpoint");
			assertThat(draft.body()).contains("Closes #12", "`org-standards@8ae7aaf85bd1`", "Run `" + this.runId + "`",
					"https://dev-demo-run.apps.example.com");
		});
		assertThat(this.hosts.released).containsExactly("demo");
		assertThat(this.deleted).isEmpty();
		assertThat(this.hosts.coder.requests).hasSize(1);
		assertThat(this.checkpoints.exists(this.runId)).isFalse();
	}

	@Test
	void sendsTheBlockingFindingsBackToTheCoderUntilTheReviewsPass() {
		Finding sqlInjection = finding(ReviewKind.SECURITY, Severity.HIGH, "SEC-001");
		Finding naming = finding(ReviewKind.STANDARDS, Severity.LOW, "JAVA-NAME-002");
		this.hosts.reviewer.behave((request, context) -> request.headSha().equals("sha1")
				? report(request, request.kind() == ReviewKind.SECURITY ? sqlInjection : naming)
				: ScriptedHosts.clean(request));

		runner().start(this.runId, "alice", TICKET);

		ApprovalPacket packet = awaitingApproval();
		assertThat(packet.change().headSha()).isEqualTo("sha2");
		assertThat(packet.iteration()).isEqualTo(1);
		assertThat(packet.unresolved()).isFalse();

		List<ImplementRequest> turns = this.hosts.coder.requests;
		assertThat(turns).hasSize(2);
		assertThat(turns.get(0).feedback()).isNull();
		assertThat(turns.get(1).plan()).isEqualTo(turns.get(0).plan());
		assertThat(turns.get(1).feedback()).satisfies(feedback -> {
			assertThat(feedback.iteration()).isEqualTo(1);
			// Only what blocks: the low finding doesn't send the change back
			assertThat(feedback.findings()).containsExactly(sqlInjection);
			assertThat(feedback.comment()).isNull();
		});
		assertThat(this.hosts.reviewer.requests).extracting(ReviewRequest::headSha)
			.containsExactlyInAnyOrder("sha1", "sha1", "sha2", "sha2");
	}

	@Test
	void goesToTheApproverWithFindingsStillOpenAfterTheLastReviewRound() {
		this.hosts.reviewer.behave(
				(request, context) -> report(request, finding(request.kind(), Severity.CRITICAL, "SEC-009")));

		runner().start(this.runId, "alice", TICKET);

		ApprovalPacket packet = awaitingApproval();
		// The first turn, then one for each of the three rounds the reviewers may ask for
		assertThat(this.hosts.coder.requests).hasSize(4);
		assertThat(packet.iteration()).isEqualTo(3);
		assertThat(packet.unresolved()).isTrue();

		runner().resume(this.runId, "alice", ApprovalDecision.approve());
		completed();
		assertThat(this.opened).singleElement()
			.satisfies(pr -> assertThat(pr.draft().body()).contains("[!WARNING]", "back 3 times", "SEC-009"));
	}

	@Test
	void takesTheApproversCommentBackToTheCoderThenEndsWithoutAPullRequestWhenRejected() {
		PipelineRunner runner = runner();
		runner.start(this.runId, "alice", TICKET);
		awaitingApproval();

		runner.resume(this.runId, "alice", ApprovalDecision.requestChanges("Return JSON, not text"));

		ApprovalPacket second = awaitingApproval();
		assertThat(second.change().headSha()).isEqualTo("sha2");
		assertThat(this.hosts.coder.requests.get(1).feedback()).satisfies(feedback -> {
			assertThat(feedback.iteration()).isEqualTo(1);
			assertThat(feedback.comment()).isEqualTo("Return JSON, not text");
			assertThat(feedback.findings()).isEmpty();
		});
		assertThat(this.hosts.deployer.requests).hasSize(2);

		runner.resume(this.runId, "alice", ApprovalDecision.reject("Not needed after all"));

		PipelineOutcome outcome = completed();
		assertThat(outcome.result()).isEqualTo(PipelineOutcome.Result.REJECTED);
		assertThat(outcome.pullRequest()).isNull();
		assertThat(outcome.comment()).isEqualTo("Not needed after all");
		assertThat(this.opened).isEmpty();
		assertThat(this.hosts.released).containsExactly("demo");
		assertThat(this.deleted).containsExactly("alice acme/demo sdlc/" + this.runId);
	}

	@Test
	void goesOnToApprovalWhenTheDeployerFails() {
		this.hosts.deployer.behave((request, context) -> {
			throw new TaskFailedException("capacity", "No space left on the volume");
		});

		runner().start(this.runId, "alice", TICKET);

		ApprovalPacket packet = awaitingApproval();
		assertThat(packet.deploy()).isNull();
		assertThat(packet.deployFailure().code()).isEqualTo("capacity");

		// The failure is in the checkpoint the approval goes on from
		runner().resume(this.runId, "alice", ApprovalDecision.approve());
		completed();
		assertThat(this.opened).singleElement()
			.satisfies(pr -> assertThat(pr.draft().body())
				.contains("The deployer failed (`capacity`): No space left on the volume"));
	}

	@Test
	void failsWithTheHostsReasonAndRetriesFromTheLastCheckpoint() {
		AtomicBoolean granted = new AtomicBoolean();
		this.hosts.reviewer.behave((request, context) -> {
			if (!granted.get()) {
				throw new TaskFailedException("user_delegation_required", "Grant github first");
			}
			return ScriptedHosts.clean(request);
		});
		PipelineRunner runner = runner();

		runner.start(this.runId, "alice", TICKET);

		RunEnd end = this.recorder.next(this.runId);
		assertThat(end).isInstanceOfSatisfying(RunEnd.Failed.class,
				failed -> assertThat(failed.reason().code()).isEqualTo("user_delegation_required"));

		granted.set(true);
		runner.retry(this.runId, "alice", TICKET);

		awaitingApproval();
		// The change made before the failure was kept: only the reviews ran again
		assertThat(this.hosts.coder.requests).hasSize(1);
	}

	@Test
	void cancelsARunThenDiscardsIt() throws Exception {
		CountDownLatch started = new CountDownLatch(1);
		CountDownLatch interrupted = new CountDownLatch(1);
		this.hosts.coder.behave((request, context) -> {
			started.countDown();
			try {
				Thread.sleep(Long.MAX_VALUE);
			}
			catch (InterruptedException ex) {
				interrupted.countDown();
				Thread.currentThread().interrupt();
			}
			throw new IllegalStateException("interrupted");
		});
		PipelineRunner runner = runner();
		runner.start(this.runId, "alice", TICKET);
		assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();

		assertThatExceptionOfType(RunActiveException.class)
			.isThrownBy(() -> runner.start(this.runId, "alice", TICKET));
		assertThatExceptionOfType(RunActiveException.class)
			.isThrownBy(() -> runner.discard(this.runId, "alice", "demo"));

		assertThat(runner.cancel(this.runId)).containsInstanceOf(RunEnd.Cancelled.class);
		assertThat(interrupted.await(10, TimeUnit.SECONDS)).isTrue();
		assertThat(runner.isExecuting(this.runId)).isFalse();

		runner.discard(this.runId, "alice", "demo");
		assertThat(this.hosts.released).containsExactly("demo");
		assertThat(this.checkpoints.exists(this.runId)).isFalse();
	}

	@Test
	void refusesToResumeARunThatIsNotWaiting() {
		assertThatIllegalStateException()
			.isThrownBy(() -> runner().resume(this.runId, "alice", ApprovalDecision.approve()))
			.withMessageContaining("not waiting");
	}

	@Test
	void tellsTheListenersEveryNode() {
		runner().start(this.runId, "alice", TICKET);
		awaitingApproval();

		assertThat(this.recorder.events(this.runId)).filteredOn(NodeCompletedEvent.class::isInstance)
			.extracting(e -> ((NodeCompletedEvent) e).node())
			.containsSubsequence(PipelineGraph.TRIAGE, PipelineGraph.IMPLEMENT, PipelineGraph.REVIEWS,
					PipelineGraph.DEPLOY)
			.contains(PipelineGraph.reviewBranch(ReviewKind.SECURITY), PipelineGraph.reviewBranch(ReviewKind.STANDARDS));
	}

	@Test
	void checkpointsReplaceEachOther() {
		RunIdentification id = new RunIdentification(this.runId, this.runId);
		runner().start(this.runId, "alice", TICKET);
		awaitingApproval();
		// The latest is after the deployment, which the approval goes on from
		assertThat(this.checkpoints.getLatestSnapshot(id).getName()).isEqualTo(PipelineGraph.DEPLOY);
		this.checkpoints.delete(id);
		assertThat(this.checkpoints.getLatestSnapshot(id)).isNull();
	}

	private PipelineRunner runner() {
		PipelineGraph graph = new PipelineGraph(new DirectTriage(), (userId, draft) -> {
			this.opened.add(new Opened(userId, draft));
			return new PullRequest(7, "https://github.com/acme/demo/pull/7", "open", false, true);
		}, (userId, repository, branch) -> this.deleted.add(userId + " " + repository + " " + branch), this.checkpoints,
				new PipelineProperties(3, false));
		return new PipelineRunner(graph, (runId, ownerId) -> this.hosts, this.tokens, this.checkpoints,
				List.of(this.recorder));
	}

	private ApprovalPacket awaitingApproval() {
		RunEnd end = this.recorder.next(this.runId);
		assertThat(end).isInstanceOf(RunEnd.AwaitingApproval.class);
		return ((RunEnd.AwaitingApproval) end).packet();
	}

	private PipelineOutcome completed() {
		RunEnd end = this.recorder.next(this.runId);
		assertThat(end).isInstanceOf(RunEnd.Completed.class);
		return ((RunEnd.Completed) end).outcome();
	}

	private static Finding finding(ReviewKind kind, Severity severity, String rule) {
		return new Finding(kind, severity, rule, "src/main/java/App.java", 12, "Problem " + rule, "Fix it");
	}

	private static ReviewReport report(ReviewRequest request, Finding finding) {
		return new ReviewReport(request.kind(), request.headSha(), List.of(finding), "Found one",
				List.of(ScriptedHosts.STANDARDS));
	}

	private static void await(CyclicBarrier barrier) {
		try {
			barrier.await(10, TimeUnit.SECONDS);
		}
		catch (Exception ex) {
			throw new IllegalStateException("The other review never came", ex);
		}
	}

	record Opened(String userId, PullRequestDraft draft) {
	}

	static final class Recorder implements PipelineListener {

		private final Map<String, BlockingQueue<RunEnd>> ends = new ConcurrentHashMap<>();

		private final Map<String, List<AgentEvent>> events = new ConcurrentHashMap<>();

		private final AtomicInteger count = new AtomicInteger();

		@Override
		public void onEvent(String runId, AgentEvent event) {
			this.events.computeIfAbsent(runId, id -> new CopyOnWriteArrayList<>()).add(event);
			this.count.incrementAndGet();
		}

		@Override
		public void onEnd(String runId, RunEnd end) {
			this.ends.computeIfAbsent(runId, id -> new LinkedBlockingQueue<>()).add(end);
		}

		RunEnd next(String runId) {
			try {
				RunEnd end = this.ends.computeIfAbsent(runId, id -> new LinkedBlockingQueue<>())
					.poll(30, TimeUnit.SECONDS);
				assertThat(end).as("how run " + runId + " ended").isNotNull();
				return end;
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(ex);
			}
		}

		List<AgentEvent> events(String runId) {
			return new ArrayList<>(this.events.getOrDefault(runId, List.of()));
		}

	}

}
