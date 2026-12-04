package org.tanzu.sdlc.run;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.sdlc.contract.DeployResult;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.Severity;
import org.tanzu.sdlc.pipeline.ApprovalDecision;
import org.tanzu.sdlc.pipeline.ApprovalPacket;
import org.tanzu.sdlc.pipeline.Candidate;
import org.tanzu.sdlc.pipeline.Reviewed;
import org.tanzu.sdlc.pipeline.ReviewVerdict;
import org.tanzu.sdlc.pipeline.RunIds;
import org.tanzu.sdlc.run.RunActivity.StageStarted;
import org.tanzu.sdlc.run.RunActivity.Text;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The runs' records and event logs in the database, and the event log's publication:
 * order, merged text, replay, and subscribers.
 */
@SpringBootTest
@ActiveProfiles("test")
class RunEventsTests {

	@Autowired
	RunRepository repository;

	private final JsonMapper json = JsonMapper.builder().build();

	private RunEvents events;

	private Run run;

	@BeforeEach
	void newRun() {
		this.run = Run.started(RunIds.next(), "alice", RunEventMapperTests.TICKET, Instant.now());
		this.repository.insert(this.run);
		this.events = events(Duration.ofMillis(50));
	}

	@AfterEach
	void close() {
		this.events.close();
	}

	@Test
	void aRunsRecordRoundTrips() {
		Run found = this.repository.find(this.run.id()).orElseThrow();
		assertThat(found.ticket()).isEqualTo(RunEventMapperTests.TICKET);
		assertThat(found.status()).isEqualTo(RunStatus.RUNNING);
		assertThat(found.branch()).isEqualTo("sdlc/" + this.run.id());
		assertThat(found.title()).isEqualTo("Add a health endpoint");

		this.repository.stage(this.run.id(), "implement", 2);
		this.repository.status(this.run.id(), RunStatus.FAILED, new FailureReason("capacity", "Full"));
		found = this.repository.find(this.run.id()).orElseThrow();
		assertThat(found.stage()).isEqualTo("implement");
		assertThat(found.iteration()).isEqualTo(2);
		assertThat(found.failure()).isEqualTo(new FailureReason("capacity", "Full"));
		assertThat(this.repository.findRunning()).doesNotContain(this.run.id());

		this.repository.restore(this.run);
		assertThat(this.repository.find(this.run.id()).orElseThrow().failure()).isNull();
		assertThat(this.repository.findByOwner("alice", 50)).extracting(Run::id).contains(this.run.id());
		assertThat(this.repository.findByOwner("bob", 50)).extracting(Run::id).doesNotContain(this.run.id());
	}

	@Test
	void theApprovalPacketAndTheDecisionAreKept() {
		Reviewed reviewed = new Reviewed(RunEventMapperTests.change(RunEventMapperTests.round(1), "sha2"),
				new ReviewVerdict("sha2", List.of(RunEventMapperTests.report(ReviewKind.SECURITY,
						RunEventMapperTests.finding(ReviewKind.SECURITY, Severity.HIGH, "SEC-001")))));
		ApprovalPacket packet = new Candidate(reviewed,
				new DeployResult(true, "dev-demo-x", "https://dev.example.com", "Up"), null).packet();

		this.repository.awaitingApproval(this.run.id(), packet);
		Run waiting = this.repository.find(this.run.id()).orElseThrow();
		assertThat(waiting.status()).isEqualTo(RunStatus.AWAITING_APPROVAL);
		assertThat(waiting.deployUrl()).isEqualTo("https://dev.example.com");
		assertThat(this.repository.approval(this.run.id())).contains(packet);

		this.repository.decided(this.run.id(), ApprovalDecision.requestChanges("Return JSON"));
		Run decided = this.repository.find(this.run.id()).orElseThrow();
		assertThat(decided.status()).isEqualTo(RunStatus.RUNNING);
		assertThat(decided.decision()).isEqualTo(ApprovalDecision.requestChanges("Return JSON"));
	}

	@Test
	void eventsAreLoggedInOrder() {
		this.events.publish(this.run.id(), new StageStarted("triage", Actor.TRIAGE, 0));
		this.events.publish(this.run.id(), new StageStarted("implement", Actor.CODER, 0));

		List<StoredEvent> log = this.repository.events(this.run.id(), 0);
		assertThat(log).extracting(StoredEvent::seq).containsExactly(1L, 2L);
		assertThat(log).extracting(StoredEvent::type).containsOnly("stage.started");
		assertThat(this.json.readTree(log.get(1).payload()).path("actor").asString()).isEqualTo("coder");
		assertThat(this.json.readTree(log.get(1).envelope()).path("data").path("stage").asString())
			.isEqualTo("implement");
		assertThat(this.repository.events(this.run.id(), 1)).extracting(StoredEvent::seq).containsExactly(2L);
	}

	@Test
	void textOfOneActorIsMergedUntilSomethingElseHappens() {
		RunEvents slow = events(Duration.ofHours(1));
		try {
			slow.publish(this.run.id(), new Text(Actor.CODER, "Adding ", false));
			slow.publish(this.run.id(), new Text(Actor.CODER, "the endpoint", false));
			assertThat(this.repository.events(this.run.id(), 0)).isEmpty();

			slow.publish(this.run.id(), new Text(Actor.CODER, "Should I?", true));
			slow.publish(this.run.id(), new StageStarted("reviews", Actor.PIPELINE, 0));

			List<StoredEvent> log = this.repository.events(this.run.id(), 0);
			assertThat(log).extracting(StoredEvent::type).containsExactly("text", "text", "stage.started");
			assertThat(this.json.readTree(log.get(0).payload()).path("text").asString()).isEqualTo("Adding the endpoint");
			assertThat(this.json.readTree(log.get(1).payload()).path("reasoning").asBoolean()).isTrue();
		}
		finally {
			slow.close();
		}
	}

	@Test
	void textThatStopsComingIsWrittenSoon() {
		this.events.publish(this.run.id(), new Text(Actor.SECURITY, "Checking", false));
		await().atMost(Duration.ofSeconds(5))
			.untilAsserted(() -> assertThat(this.repository.events(this.run.id(), 0)).hasSize(1));
	}

	@Test
	void aSubscriberHearsTheLogFromWhereItIsThenWhatFollows() {
		this.events.publish(this.run.id(), new StageStarted("triage", Actor.TRIAGE, 0));
		this.events.publish(this.run.id(), new StageStarted("implement", Actor.CODER, 0));
		Recorder recorder = new Recorder();

		RunEvents.Subscription subscription = this.events.subscribe(this.run.id(), 1, recorder);
		this.events.publish(this.run.id(), new StageStarted("reviews", Actor.PIPELINE, 0));
		assertThat(recorder.events).extracting(StoredEvent::seq).containsExactly(2L, 3L);

		subscription.close();
		this.events.publish(this.run.id(), new StageStarted("deploy", Actor.DEPLOYER, 0));
		assertThat(recorder.events).hasSize(2);
	}

	@Test
	void theLogGoesOnAfterARestartAndEndsWithTheRun() {
		this.events.publish(this.run.id(), new StageStarted("triage", Actor.TRIAGE, 0));
		this.events.close();
		this.events = events(Duration.ofMillis(50));
		Recorder recorder = new Recorder();
		this.events.subscribe(this.run.id(), 0, recorder);

		this.events.publish(this.run.id(), new RunActivity.Status(RunStatus.AWAITING_APPROVAL, "approve", 0, null,
				null, null));
		assertThat(recorder.ended).isFalse();
		this.events.publish(this.run.id(), new RunActivity.Status(RunStatus.SUCCEEDED, "cleanup", 0, null,
				"https://github.com/acme/demo/pull/7", null));

		assertThat(recorder.events).extracting(StoredEvent::seq).containsExactly(1L, 2L, 3L);
		assertThat(recorder.ended).isTrue();
	}

	private RunEvents events(Duration textFlush) {
		return new RunEvents(this.repository, this.json, Clock.systemUTC(), textFlush);
	}

	static final class Recorder implements RunEvents.Subscriber {

		final List<StoredEvent> events = new CopyOnWriteArrayList<>();

		boolean ended;

		@Override
		public void deliver(StoredEvent event) {
			this.events.add(event);
		}

		@Override
		public void end() {
			this.ended = true;
		}

	}

}
