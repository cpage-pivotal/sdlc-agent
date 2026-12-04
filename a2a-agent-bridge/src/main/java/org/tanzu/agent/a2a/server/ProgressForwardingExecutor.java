package org.tanzu.agent.a2a.server;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import io.spring.streamsource.Source;
import org.a2aproject.sdk.server.ServerCallContext;
import org.a2aproject.sdk.server.agentexecution.AgentExecutor;
import org.a2aproject.sdk.server.agentexecution.RequestContext;
import org.a2aproject.sdk.server.auth.UnauthenticatedUser;
import org.a2aproject.sdk.server.tasks.AgentEmitter;
import org.a2aproject.sdk.spec.A2AError;
import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.InternalError;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.Part;
import org.a2aproject.sdk.spec.TaskState;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.agent.a2a.progress.EncodedEvent;
import org.tanzu.agent.a2a.progress.EventCodec;
import org.tanzu.agent.a2a.progress.ModelFrameCodec;
import org.tanzu.agent.a2a.progress.ProgressMessages;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.AgentEvent;
import org.springframework.ai.agent.AgentRun;
import org.springframework.ai.agent.RunEvent.RunCompletedEvent;
import org.springframework.ai.agent.RunEvent.RunInterruptedEvent;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.util.Assert;

/**
 * An A2A {@link AgentExecutor} running a Spring AI {@link Agent} that takes the parts of
 * a message and answers with artifacts, typically a {@code ConvertingAgent}. It maps
 * tasks to runs as Spring AI Agent's {@code AgentExecutorAdapter} does (the
 * {@code contextId} is the run's session id, the task id its run id, and a task that
 * asked for input is resumed with the next message), and adds what the adapter leaves
 * out:
 * <ul>
 * <li><b>Progress.</b> The agent runs with model streaming, and every event of the run
 * that the {@link EventCodec} encodes is forwarded in a {@code working} status update
 * ({@link ProgressMessages}). Events are buffered for the flush interval and merged where
 * the codec allows, so a model's text deltas don't each become an update.</li>
 * <li><b>Failure reasons.</b> A failed run fails the task with a {@link FailureReason},
 * from the {@link FailureClassifier}s.</li>
 * <li><b>The caller.</b> The task's caller is recorded in {@link A2aCallers} while the
 * run is driven, for the agent's attributes to resolve.</li>
 * </ul>
 *
 * <p>
 * Nothing is emitted for a task once it is cancelled: an update reaching the queue after
 * the SDK started handling the cancel would be taken as the cancel's result.
 */
public final class ProgressForwardingExecutor implements AgentExecutor, AutoCloseable {

	private static final Log logger = LogFactory.getLog(ProgressForwardingExecutor.class);

	private final Agent<List<Part<?>>, List<Artifact>> agent;

	private final EventCodec codec;

	private final A2aCallers callers;

	private final List<FailureClassifier> classifiers;

	private final Duration flushInterval;

	private final ScheduledExecutorService flusher;

	// Tasks whose run is being driven by an execute() call, so that cancel() can stop them
	private final ConcurrentMap<String, ActiveTask> activeTasks = new ConcurrentHashMap<>();

	private ProgressForwardingExecutor(Builder builder) {
		this.agent = builder.agent;
		this.codec = builder.codec;
		this.callers = builder.callers;
		this.classifiers = List.copyOf(builder.classifiers);
		this.flushInterval = builder.flushInterval;
		this.flusher = Executors.newSingleThreadScheduledExecutor(runnable -> {
			Thread thread = new Thread(runnable, "a2a-progress-flush");
			thread.setDaemon(true);
			return thread;
		});
	}

	/**
	 * A builder for an executor running the given agent.
	 */
	public static Builder builder(Agent<List<Part<?>>, List<Artifact>> agent) {
		return new Builder(agent);
	}

	/**
	 * The callers of the running tasks.
	 */
	public A2aCallers callers() {
		return this.callers;
	}

	@Override
	public void execute(RequestContext context, AgentEmitter emitter) throws A2AError {
		String taskId = context.getTaskId();
		RunIdentification id = new RunIdentification(context.getContextId(), taskId);
		Message message = context.getMessage();
		Assert.notNull(message, "message should not be null in the case of execute()");
		List<Part<?>> parts = message.parts();

		ServerCallContext call = context.getCallContext();
		this.callers.register(taskId, A2aCaller.of((call != null) ? call.getUser() : UnauthenticatedUser.INSTANCE));
		try {
			if (context.getTask() == null) {
				emitter.submit();
				emitter.startWork();
				drive(taskId, emitter, () -> this.agent.run(parts, id, true));
			}
			else {
				emitter.startWork();
				drive(taskId, emitter, () -> this.agent.resumeRun(id, parts, true));
			}
		}
		finally {
			this.callers.remove(taskId);
		}
	}

	@Override
	public void cancel(RequestContext context, AgentEmitter emitter) throws A2AError {
		// No entry means the task has no live run (e.g. it waits for input)
		ActiveTask active = this.activeTasks.remove(context.getTaskId());
		if (active != null) {
			active.cancel();
		}
		emitter.cancel();
	}

	@Override
	public void close() {
		this.flusher.shutdownNow();
	}

	private void drive(String taskId, AgentEmitter emitter, Supplier<AgentRun<List<Artifact>>> start) {
		// Registered before starting the run, so that cancel() cannot miss it
		ActiveTask active = new ActiveTask(emitter);
		Assert.isNull(this.activeTasks.putIfAbsent(taskId, active), () -> "Task " + taskId + " is already running");
		try (AgentRun<List<Artifact>> run = start.get()) {
			active.attach(run);
			forward(run, active, taskId);
		}
		finally {
			active.close();
			this.activeTasks.remove(taskId, active);
		}
	}

	@SuppressWarnings("unchecked")
	private void forward(AgentRun<List<Artifact>> run, ActiveTask active, String taskId) {
		Source<AgentEvent> events = run.events();
		try {
			while (events.receiveNext()) {
				AgentEvent event = events.next();
				if (event instanceof RunCompletedEvent completed) {
					List<Artifact> artifacts = (List<Artifact>) completed.output();
					active.end(emitter -> {
						artifacts.forEach(a -> emitter.addArtifact(a.parts(), a.artifactId(), a.name(), a.metadata()));
						emitter.complete();
					});
				}
				else if (event instanceof RunInterruptedEvent interrupted) {
					List<Part<?>> question = (List<Part<?>>) interrupted.payload();
					active.end(emitter -> emitter.requiresInput(emitter.newAgentMessage(question, null)));
				}
				else {
					this.codec.encode(event).ifPresent(active::progress);
				}
			}
		}
		catch (InterruptedException ex) {
			// The executor thread was interrupted, e.g. on shutdown: the run is cancelled
			// when closed, and the SDK reports the error
			Thread.currentThread().interrupt();
			throw new InternalError("Interrupted while running task " + taskId);
		}
		catch (IOException ex) {
			throw new InternalError(ex.getMessage());
		}
		catch (A2AError ex) {
			// Thrown by the emitter, and reported by the SDK
			throw ex;
		}
		catch (RuntimeException ex) {
			if (active.isCancelled()) {
				// The cancellation of the run, reported by cancel()
				return;
			}
			FailureReason reason = classify(ex, taskId);
			logger.warn("Run " + taskId + " failed (" + reason.code() + "); failing its A2A task", ex);
			active.end(emitter -> emitter.fail(emitter.newAgentMessage(reason.parts(), FailureReason.metadata())));
		}
	}

	private FailureReason classify(Throwable failure, String taskId) {
		return this.classifiers.stream()
			.flatMap(c -> c.classify(failure).stream())
			.findFirst()
			.orElseGet(() -> new FailureReason(FailureReason.INTERNAL,
					"The agent failed. The host's log has the details of task " + taskId + "."));
	}

	/**
	 * A task whose run is being driven, which may be cancelled before the run starts. Its
	 * monitor orders what reaches the emitter: progress, the end of the task, and the
	 * cancellation, after which nothing is emitted.
	 */
	private final class ActiveTask {

		private final AgentEmitter emitter;

		private final List<EncodedEvent> buffer = new ArrayList<>();

		private @Nullable AgentRun<?> run;

		private @Nullable ScheduledFuture<?> pendingFlush;

		private boolean cancelled;

		private boolean ended;

		ActiveTask(AgentEmitter emitter) {
			this.emitter = emitter;
		}

		synchronized void attach(AgentRun<?> run) {
			this.run = run;
			if (this.cancelled) {
				run.cancel();
			}
		}

		synchronized void progress(EncodedEvent event) {
			if (this.cancelled || this.ended) {
				return;
			}
			int last = this.buffer.size() - 1;
			Optional<EncodedEvent> merged = (last >= 0) ? codec.coalesce(this.buffer.get(last), event)
					: Optional.empty();
			if (merged.isPresent()) {
				this.buffer.set(last, merged.get());
			}
			else {
				this.buffer.add(event);
			}
			if (this.pendingFlush == null) {
				this.pendingFlush = flusher.schedule(this::scheduledFlush, flushInterval.toMillis(),
						TimeUnit.MILLISECONDS);
			}
		}

		// Ends the task (completes it, asks for input, fails it) after the progress buffered
		// so far, unless it was cancelled
		synchronized void end(Consumer<AgentEmitter> ending) {
			if (this.cancelled || this.ended) {
				return;
			}
			cancelPendingFlush();
			flush();
			this.ended = true;
			ending.accept(this.emitter);
		}

		synchronized void cancel() {
			this.cancelled = true;
			cancelPendingFlush();
			this.buffer.clear();
			if (this.run != null) {
				this.run.cancel();
			}
		}

		synchronized boolean isCancelled() {
			return this.cancelled;
		}

		synchronized void close() {
			cancelPendingFlush();
			this.buffer.clear();
			this.ended = true;
		}

		private synchronized void scheduledFlush() {
			this.pendingFlush = null;
			try {
				flush();
			}
			catch (RuntimeException ex) {
				// The task's queue may be gone (a client disconnecting doesn't stop the run)
				logger.debug("Could not forward the progress of an A2A task", ex);
			}
		}

		private void flush() {
			if (this.cancelled || this.ended || this.buffer.isEmpty()) {
				return;
			}
			List<Part<?>> parts = ProgressMessages.parts(this.buffer);
			this.buffer.clear();
			this.emitter.updateStatus(TaskState.TASK_STATE_WORKING,
					this.emitter.newAgentMessage(parts, ProgressMessages.metadata()));
		}

		private void cancelPendingFlush() {
			if (this.pendingFlush != null) {
				this.pendingFlush.cancel(false);
				this.pendingFlush = null;
			}
		}

	}

	/**
	 * Builder of {@link ProgressForwardingExecutor}.
	 */
	public static final class Builder {

		private final Agent<List<Part<?>>, List<Artifact>> agent;

		private EventCodec codec = new ModelFrameCodec();

		private A2aCallers callers = new A2aCallers();

		private final List<FailureClassifier> classifiers = new ArrayList<>(
				List.of(FailureClassifier.taskFailedException()));

		private Duration flushInterval = Duration.ofMillis(500);

		private Builder(Agent<List<Part<?>>, List<Artifact>> agent) {
			Assert.notNull(agent, "agent must not be null");
			this.agent = agent;
		}

		/**
		 * Set the codec of the forwarded events, {@link ModelFrameCodec} by default. Combine
		 * codecs with {@link EventCodec#of(EventCodec...)}.
		 */
		public Builder codec(EventCodec codec) {
			Assert.notNull(codec, "codec must not be null");
			this.codec = codec;
			return this;
		}

		/**
		 * Set where the callers of running tasks are recorded, a new {@link A2aCallers} by
		 * default. Pass the one the agent's attributes resolve from.
		 */
		public Builder callers(A2aCallers callers) {
			Assert.notNull(callers, "callers must not be null");
			this.callers = callers;
			return this;
		}

		/**
		 * Add a classifier of run failures, consulted before those added earlier. A
		 * {@code TaskFailedException} in the cause chain is always recognized.
		 */
		public Builder failureClassifier(FailureClassifier classifier) {
			Assert.notNull(classifier, "classifier must not be null");
			this.classifiers.add(0, classifier);
			return this;
		}

		/**
		 * Set how long progress is buffered before it is sent, 500 ms by default.
		 */
		public Builder flushInterval(Duration flushInterval) {
			Assert.isTrue(flushInterval != null && !flushInterval.isNegative(),
					"flushInterval must not be negative");
			this.flushInterval = flushInterval;
			return this;
		}

		public ProgressForwardingExecutor build() {
			return new ProgressForwardingExecutor(this);
		}

	}

}
