package org.tanzu.sdlc.pipeline;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;

import io.spring.streamsource.Source;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.sdlc.agents.RunAgents;
import org.tanzu.sdlc.identity.UserTokens;
import org.tanzu.sdlc.ticket.Ticket;

import org.springframework.ai.agent.AgentEvent;
import org.springframework.ai.agent.AgentRun;
import org.springframework.ai.agent.RunEvent.RunCompletedEvent;
import org.springframework.ai.agent.RunEvent.RunInterruptedEvent;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.checkpoint.CheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.util.Assert;

/**
 * Starts, resumes, retries and cancels runs, each on a virtual thread of its own, and
 * tells the {@link PipelineListener}s what they do.
 *
 * <p>
 * A run's identification is {@code (runId, runId)}: its session id is what every A2A call
 * carries as its context, so each host keeps one session per run and role. Runs stream
 * (A2A progress only travels on streamed calls).
 *
 * <p>
 * The caller owns the run's record: who started it (the owner, whose token every call
 * carries), its ticket, and its state. This class keeps only the runs executing now; a
 * run stopped for approval, or one that failed, lives on in its checkpoint, and goes on
 * from there when resumed or retried, after a restart too. The owner's tokens are in
 * memory, so a run goes on only with its owner signed in, which resuming or retrying
 * asks of them anyway.
 */
public class PipelineRunner {

	private static final Log logger = LogFactory.getLog(PipelineRunner.class);

	private static final Duration CANCEL_WAIT = Duration.ofSeconds(30);

	private final PipelineGraph graph;

	private final RunAgents.Factory agents;

	private final UserTokens tokens;

	private final CheckpointStore checkpoints;

	private final List<PipelineListener> listeners;

	private final Map<String, Execution> executing = new ConcurrentHashMap<>();

	public PipelineRunner(PipelineGraph graph, RunAgents.Factory agents, UserTokens tokens,
			CheckpointStore checkpoints, List<PipelineListener> listeners) {
		this.graph = graph;
		this.agents = agents;
		this.tokens = tokens;
		this.checkpoints = checkpoints;
		this.listeners = List.copyOf(listeners);
	}

	/**
	 * Starts a run.
	 * @param runId a new run's id, see {@link RunIds#next()}
	 * @param ownerId who starts it
	 * @param ticket what it starts from
	 * @throws org.tanzu.sdlc.identity.SignInRequiredException if the owner's token can't
	 * be refreshed
	 * @throws RunActiveException if the run is executing
	 */
	public void start(String runId, String ownerId, Ticket ticket) {
		Assert.isTrue(RunIds.isValid(runId), () -> "Not a run id: " + runId);
		launch(runId, ownerId, agent -> agent.run(ticket, id(runId), true));
	}

	/**
	 * Resumes a run waiting for approval with the approver's decision.
	 * @throws IllegalStateException if the run has nothing to resume from
	 */
	public void resume(String runId, String ownerId, ApprovalDecision decision) {
		if (this.checkpoints.getLatestSnapshot(id(runId)) == null) {
			throw new IllegalStateException("Run " + runId + " is not waiting for a decision");
		}
		launch(runId, ownerId, agent -> agent.resumeRun(id(runId), decision, true));
	}

	/**
	 * Runs a failed or interrupted run again, from its last checkpoint: the stage that
	 * failed runs again, with what the stages before it produced. A run that failed before
	 * its first checkpoint starts over from its ticket.
	 */
	public void retry(String runId, String ownerId, Ticket ticket) {
		launch(runId, ownerId, agent -> agent.run(ticket, id(runId), true));
	}

	/**
	 * Cancels a run that is executing, and waits a little for it to stop: the hosts are
	 * told to cancel their tasks.
	 * @return how it ended, if it was executing and stopped in time
	 */
	public Optional<RunEnd> cancel(String runId) {
		Execution execution = this.executing.get(runId);
		if (execution == null) {
			return Optional.empty();
		}
		execution.cancel();
		try {
			return Optional.of(execution.ended.get(CANCEL_WAIT.toMillis(), TimeUnit.MILLISECONDS));
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return Optional.empty();
		}
		catch (ExecutionException | TimeoutException ex) {
			return Optional.empty();
		}
	}

	/**
	 * Ends a run that is not executing for good: every host releases it (the deployer
	 * deletes the dev app), and its checkpoint is deleted, so it can no longer go on.
	 * @param repoName the repository's name, which the dev app is named after
	 * @throws RunActiveException if the run is executing: cancel it first
	 */
	public void discard(String runId, String ownerId, @Nullable String repoName) {
		if (this.executing.containsKey(runId)) {
			throw new RunActiveException(runId);
		}
		this.agents.forRun(runId, ownerId).release(repoName);
		this.checkpoints.delete(id(runId));
	}

	/**
	 * Whether the run is executing.
	 */
	public boolean isExecuting(String runId) {
		return this.executing.containsKey(runId);
	}

	private void launch(String runId, String ownerId,
			Function<GraphAgent<Ticket, PipelineOutcome>, AgentRun<PipelineOutcome>> starter) {
		// Every call of the run needs the owner's token: no point starting without one
		this.tokens.accessToken(ownerId);
		Execution execution = new Execution();
		if (this.executing.putIfAbsent(runId, execution) != null) {
			throw new RunActiveException(runId);
		}
		try {
			AgentRun<PipelineOutcome> run = starter
				.apply(this.graph.agent(runId, ownerId, this.agents.forRun(runId, ownerId)));
			execution.run(run);
			Thread.ofVirtual().name("run-" + runId).start(() -> consume(runId, run, execution));
		}
		catch (RuntimeException ex) {
			this.executing.remove(runId, execution);
			throw ex;
		}
	}

	private void consume(String runId, AgentRun<PipelineOutcome> run, Execution execution) {
		RunEnd end;
		try (run) {
			Source<AgentEvent> events = run.events();
			RunEnd last = null;
			while (events.receiveNext()) {
				AgentEvent event = events.next();
				notify(runId, listener -> listener.onEvent(runId, event));
				if (event instanceof RunCompletedEvent completed && completed.output() instanceof PipelineOutcome outcome) {
					last = new RunEnd.Completed(outcome);
				}
				else if (event instanceof RunInterruptedEvent interrupted
						&& interrupted.payload() instanceof ApprovalPacket packet) {
					last = new RunEnd.AwaitingApproval(packet);
				}
			}
			end = (last != null) ? last : ended(execution, null);
		}
		catch (Exception ex) {
			end = ended(execution, ex);
		}
		this.executing.remove(runId, execution);
		RunEnd result = end;
		if (result instanceof RunEnd.Failed failed) {
			logger.warn("Run " + runId + " failed: " + failed.reason().text());
		}
		notify(runId, listener -> listener.onEnd(runId, result));
		execution.ended.complete(result);
	}

	private static RunEnd ended(Execution execution, @Nullable Exception failure) {
		if (execution.cancelled || failure instanceof InterruptedException) {
			return new RunEnd.Cancelled();
		}
		Throwable cause = (failure != null) ? failure : new IllegalStateException("The run ended without an outcome");
		FailureReason reason = Failures.reason(cause);
		if (FailureReason.INTERNAL.equals(reason.code())) {
			logger.error("A run failed unexpectedly", cause);
		}
		return new RunEnd.Failed(reason);
	}

	private void notify(String runId, Consumer<PipelineListener> call) {
		for (PipelineListener listener : this.listeners) {
			try {
				call.accept(listener);
			}
			catch (RuntimeException ex) {
				logger.warn("A listener of run " + runId + " failed", ex);
			}
		}
	}

	private static RunIdentification id(String runId) {
		return new RunIdentification(runId, runId);
	}

	/**
	 * A run executing now.
	 */
	private static final class Execution {

		final CompletableFuture<RunEnd> ended = new CompletableFuture<>();

		private @Nullable AgentRun<PipelineOutcome> run;

		volatile boolean cancelled;

		synchronized void run(AgentRun<PipelineOutcome> run) {
			this.run = run;
			if (this.cancelled) {
				run.cancel();
			}
		}

		synchronized void cancel() {
			this.cancelled = true;
			if (this.run != null) {
				this.run.cancel();
			}
		}

	}

}
