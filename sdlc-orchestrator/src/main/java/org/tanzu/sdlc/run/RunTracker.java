package org.tanzu.sdlc.run;

import org.tanzu.sdlc.contract.DeployResult;
import org.tanzu.sdlc.github.PullRequest;
import org.tanzu.sdlc.pipeline.Candidate;
import org.tanzu.sdlc.pipeline.PipelineListener;
import org.tanzu.sdlc.pipeline.PipelineOutcome;
import org.tanzu.sdlc.pipeline.RunEnd;

import org.springframework.ai.agent.AgentEvent;
import org.springframework.ai.agent.graph.NodeEvent.NodeCompletedEvent;
import org.springframework.ai.agent.graph.NodeEvent.NodeStartedEvent;

/**
 * Follows every run as it executes: records where it is and how it ended
 * ({@link RunRepository}), and publishes what the UI is told of it ({@link RunEvents}).
 * Runs on each run's consumer thread, so a run's records and events stay in its order.
 */
class RunTracker implements PipelineListener {

	private final RunRepository repository;

	private final RunEvents events;

	private final RunEventMapper mapper;

	RunTracker(RunRepository repository, RunEvents events, RunEventMapper mapper) {
		this.repository = repository;
		this.events = events;
		this.mapper = mapper;
	}

	@Override
	public void onEvent(String runId, AgentEvent event) {
		if (event instanceof NodeStartedEvent started && started.path().isEmpty()) {
			this.repository.stage(runId, started.node(), RunEventMapper.iteration(started.input()));
		}
		else if (event instanceof NodeCompletedEvent completed && completed.path().isEmpty()
				&& completed.output() instanceof Candidate candidate) {
			DeployResult deploy = candidate.deploy();
			this.repository.deployUrl(runId, (deploy != null && deploy.deployed()) ? deploy.url() : null);
		}
		this.mapper.map(event).forEach(activity -> this.events.publish(runId, activity));
	}

	@Override
	public void onEnd(String runId, RunEnd end) {
		switch (end) {
			case RunEnd.Completed(PipelineOutcome outcome) -> {
				PullRequest pullRequest = outcome.pullRequest();
				this.repository.completed(runId,
						(outcome.result() == PipelineOutcome.Result.PULL_REQUEST_OPENED) ? RunStatus.SUCCEEDED
								: RunStatus.REJECTED,
						(pullRequest != null) ? pullRequest.htmlUrl() : null);
			}
			case RunEnd.AwaitingApproval awaiting -> this.repository.awaitingApproval(runId, awaiting.packet());
			case RunEnd.Failed failed -> this.repository.status(runId, RunStatus.FAILED, failed.reason());
			case RunEnd.Cancelled cancelled -> this.repository.status(runId, RunStatus.CANCELLED, null);
		}
		this.repository.find(runId).ifPresent(run -> {
			this.mapper.map(end, run.stage()).forEach(activity -> this.events.publish(runId, activity));
			this.events.publish(runId, RunActivity.Status.of(run));
		});
	}

}
