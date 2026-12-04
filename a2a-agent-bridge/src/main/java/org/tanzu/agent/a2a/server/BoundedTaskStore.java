package org.tanzu.agent.a2a.server;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import org.a2aproject.sdk.jsonrpc.common.wrappers.ListTasksResult;
import org.a2aproject.sdk.server.ServerCallContext;
import org.a2aproject.sdk.server.tasks.InMemoryTaskStore;
import org.a2aproject.sdk.server.tasks.TaskStateProvider;
import org.a2aproject.sdk.server.tasks.TaskStore;
import org.a2aproject.sdk.spec.ListTasksParams;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.Task;
import org.jspecify.annotations.Nullable;
import org.tanzu.agent.a2a.progress.ProgressMessages;

/**
 * The SDK's in-memory task store, kept from growing with long runs:
 * <ul>
 * <li>The SDK moves every status message into the task's history when the next one
 * arrives. Forwarded progress is a status message every few hundred milliseconds, so it
 * is dropped from the history: it was streamed when it happened, and a task read later
 * has no use for it.</li>
 * <li>A task is forgotten once it has ended (completed, failed, canceled, rejected) for
 * the retention period. The in-memory store otherwise keeps every task until the host
 * restarts.</li>
 * </ul>
 */
final class BoundedTaskStore implements TaskStore, TaskStateProvider {

	private final InMemoryTaskStore delegate;

	private final Duration retention;

	private final Clock clock;

	private final Consumer<String> onForget;

	private final Map<String, Instant> ended = new ConcurrentHashMap<>();

	BoundedTaskStore(InMemoryTaskStore delegate, Duration retention, Clock clock, Consumer<String> onForget) {
		this.delegate = delegate;
		this.retention = retention;
		this.clock = clock;
		this.onForget = onForget;
	}

	@Override
	public void save(Task task, boolean isReplicated) {
		this.delegate.save(withoutProgress(task), isReplicated);
		if (task.status().state().isFinal()) {
			this.ended.putIfAbsent(task.id(), this.clock.instant());
		}
		forgetExpired();
	}

	@Override
	public @Nullable Task get(String taskId) {
		return this.delegate.get(taskId);
	}

	@Override
	public void delete(String taskId) {
		this.delegate.delete(taskId);
		this.ended.remove(taskId);
		this.onForget.accept(taskId);
	}

	@Override
	public ListTasksResult list(ListTasksParams params, @Nullable ServerCallContext context) {
		return this.delegate.list(params, context);
	}

	@Override
	public boolean isTaskActive(String taskId) {
		return this.delegate.isTaskActive(taskId);
	}

	@Override
	public boolean isTaskFinalized(String taskId) {
		return this.delegate.isTaskFinalized(taskId);
	}

	private static Task withoutProgress(Task task) {
		List<Message> history = task.history();
		if (history == null || history.stream().noneMatch(ProgressMessages::isProgress)) {
			return task;
		}
		return Task.builder(task).history(history.stream().filter(m -> !ProgressMessages.isProgress(m)).toList()).build();
	}

	private void forgetExpired() {
		Instant cutoff = this.clock.instant().minus(this.retention);
		this.ended.forEach((taskId, at) -> {
			if (at.isBefore(cutoff)) {
				delete(taskId);
			}
		});
	}

}
