package org.tanzu.agent.a2a.server;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.a2aproject.sdk.server.tasks.InMemoryTaskStore;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.Task;
import org.a2aproject.sdk.spec.TaskState;
import org.a2aproject.sdk.spec.TaskStatus;
import org.a2aproject.sdk.spec.TextPart;
import org.junit.jupiter.api.Test;
import org.tanzu.agent.a2a.progress.EncodedEvent;
import org.tanzu.agent.a2a.progress.ProgressMessages;

import static org.assertj.core.api.Assertions.assertThat;

class BoundedTaskStoreTests {

	private final MutableClock clock = new MutableClock();

	private final List<String> forgotten = new ArrayList<>();

	private final BoundedTaskStore store = new BoundedTaskStore(new InMemoryTaskStore(), Duration.ofHours(1),
			this.clock, this.forgotten::add);

	@Test
	void dropsProgressFromTheHistoryAndKeepsTheRest() {
		Message question = Message.builder().role(Message.Role.ROLE_AGENT).parts(new TextPart("Name?")).build();
		Message progress = Message.builder()
			.role(Message.Role.ROLE_AGENT)
			.parts(ProgressMessages.parts(List.of(new EncodedEvent("model.text-delta", "a", Map.of("text", "x")))))
			.metadata(ProgressMessages.metadata())
			.build();

		this.store.save(task("t1", TaskState.TASK_STATE_WORKING, progress, question, progress), false);

		assertThat(this.store.get("t1").history()).containsExactly(question);
	}

	@Test
	void forgetsATaskOnceItHasEndedForTheRetention() {
		this.store.save(task("running", TaskState.TASK_STATE_WORKING), false);
		this.store.save(task("done", TaskState.TASK_STATE_COMPLETED), false);

		this.clock.advance(Duration.ofMinutes(59));
		this.store.save(task("other", TaskState.TASK_STATE_WORKING), false);
		assertThat(this.store.get("done")).isNotNull();

		this.clock.advance(Duration.ofMinutes(2));
		this.store.save(task("other", TaskState.TASK_STATE_WORKING), false);
		assertThat(this.store.get("done")).isNull();
		assertThat(this.forgotten).containsExactly("done");
		assertThat(this.store.get("running")).isNotNull();
	}

	private static Task task(String id, TaskState state, Message... history) {
		return Task.builder().id(id).contextId("ctx").status(new TaskStatus(state)).history(history).build();
	}

	private static final class MutableClock extends Clock {

		private Instant now = Instant.parse("2026-12-03T12:00:00Z");

		void advance(Duration duration) {
			this.now = this.now.plus(duration);
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return this.now;
		}

	}

}
