package org.tanzu.agent.a2a.server;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.a2aproject.sdk.server.ServerCallContext;
import org.a2aproject.sdk.server.auth.TaskAuthorizationProvider;
import org.a2aproject.sdk.server.auth.TaskOperation;

/**
 * A task belongs to the caller who created it: only an authenticated caller creates
 * tasks, and only the task's owner reads, resumes, subscribes to or cancels it. Another
 * caller is told the task doesn't exist.
 *
 * <p>
 * On an agent host every caller is a user the orchestrator forwards, so this keeps one
 * user's runs out of another's reach on a shared host.
 */
final class TaskOwnership implements TaskAuthorizationProvider {

	private final Map<String, String> owners = new ConcurrentHashMap<>();

	@Override
	public boolean checkCreate(ServerCallContext context, TaskOperation operation) {
		return context.getUser().isAuthenticated();
	}

	@Override
	public boolean checkRead(ServerCallContext context, String taskId, TaskOperation operation) {
		return isOwner(context, taskId);
	}

	@Override
	public boolean checkWrite(ServerCallContext context, String taskId, TaskOperation operation) {
		return isOwner(context, taskId);
	}

	@Override
	public boolean isTaskRecorded(String taskId) {
		return this.owners.containsKey(taskId);
	}

	@Override
	public void recordOwnership(ServerCallContext context, String taskId, TaskOperation operation) {
		this.owners.putIfAbsent(taskId, context.getUser().getUsername());
	}

	void forget(String taskId) {
		this.owners.remove(taskId);
	}

	private boolean isOwner(ServerCallContext context, String taskId) {
		if (!context.getUser().isAuthenticated()) {
			return false;
		}
		String owner = this.owners.get(taskId);
		// An unknown task (or the list scope, "") is left to the handler, which reports it
		// missing or filters the list per task
		return owner == null || owner.equals(context.getUser().getUsername());
	}

}
