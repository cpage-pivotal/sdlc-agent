package org.tanzu.sdlc.host.question;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.client.AcpHarnessClientPool;
import org.springaicommunity.acp.harness.config.AcpHarnessOptions;
import org.springaicommunity.acp.harness.config.UnsupportedAcpHarnessOptionException;
import org.springaicommunity.acp.harness.event.AcpHarnessEvent;
import org.springaicommunity.acp.harness.runtime.AcpHarnessRuntime.PortableOption;
import org.springaicommunity.acp.harness.session.AcpHarnessSession;
import org.springaicommunity.acp.harness.session.AcpHarnessSessions.Operation;
import org.tanzu.agent.a2a.failure.TaskFailedException;
import org.tanzu.sdlc.contract.AgentAnswer;
import org.tanzu.sdlc.contract.AgentAnswer.Outcome;
import org.tanzu.sdlc.contract.AgentQuestion;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.host.agents.AgentInstructions;
import org.tanzu.sdlc.host.agents.HostRole;
import org.tanzu.sdlc.host.agents.RolePools;
import org.tanzu.sdlc.host.agents.RunTurns;
import org.tanzu.sdlc.host.identity.RunDelegations;
import org.tanzu.sdlc.host.identity.RunUser;
import org.tanzu.sdlc.host.run.HostRun;
import org.tanzu.sdlc.host.run.HostRuns;
import reactor.core.publisher.Sinks;

import org.springframework.beans.factory.DisposableBean;

/**
 * Answers questions to a run's agents, beside the pipeline. The agent's session is
 * forked, the fork answers in a mode that only reads ({@link RolePools#questionMode()}),
 * and is deleted, however it ended. The agent may be in the middle of a turn; it carries
 * on, and never sees the question.
 *
 * <p>
 * The deployer can be asked before it has deployed anything, since the Cloud Foundry
 * environment is there all along: it then answers in a session opened for the question,
 * in a process of its own that is stopped afterwards.
 *
 * <p>
 * An agent answers one question of a run at a time.
 */
public class Questions implements DisposableBean {

	private static final Log logger = LogFactory.getLog(Questions.class);

	/** How long a stopped fork has to end its turn before it is deleted regardless. */
	private static final Duration WIND_DOWN = Duration.ofSeconds(10);

	private static final int DELETE_ATTEMPTS = 6;

	private static final String NOT_READ_ONLY = "This agent could not be put in a mode that only reads.";

	private final HostRole role;

	private final HostRuns runs;

	private final RunDelegations delegations;

	private final RolePools pools;

	private final List<QuestionContext> contexts;

	private final Duration timeout;

	private final Map<Asked, Open> open = new ConcurrentHashMap<>();

	private final ScheduledExecutorService cleaner = Executors.newSingleThreadScheduledExecutor(runnable -> {
		Thread thread = new Thread(runnable, "sdlc-question-cleaner");
		thread.setDaemon(true);
		return thread;
	});

	public Questions(HostRole role, HostRuns runs, RunDelegations delegations, RolePools pools,
			List<QuestionContext> contexts, Duration timeout) {
		this.role = role;
		this.runs = runs;
		this.delegations = delegations;
		this.pools = pools;
		this.contexts = List.copyOf(contexts);
		this.timeout = timeout;
	}

	/**
	 * Answers a question, or says why it can't be. Returns once the fork is gone.
	 * @throws NotTheOwnerException if another user opened the run
	 */
	public AgentAnswer ask(String runId, RunUser user, AgentQuestion question) {
		Optional<HostRun> run = this.runs.find(runId);
		if (run.isPresent() && !run.get().ownerId().equals(user.id())) {
			throw new NotTheOwnerException();
		}
		String mode = this.pools.questionMode();
		if (mode == null) {
			return new AgentAnswer(Outcome.UNAVAILABLE, "This agent's runtime has no mode that only reads.");
		}
		Asked asked = new Asked(runId, question.agent());
		Open current = new Open(question.id(), Sinks.empty());
		if (this.open.putIfAbsent(asked, current) != null) {
			return new AgentAnswer(Outcome.BUSY, "This agent is still answering another question.");
		}
		try {
			AgentAnswer answer = answer(run.orElse(null), runId, user, question, mode, current);
			return (answer.outcome() == Outcome.FAILED && this.runs.find(runId).isEmpty())
					? new AgentAnswer(Outcome.FAILED, "The run ended before the agent answered.") : answer;
		}
		catch (TaskFailedException ex) {
			return new AgentAnswer(Outcome.FAILED, Objects.requireNonNullElse(ex.getMessage(), "It failed."));
		}
		catch (UnsupportedAcpHarnessOptionException ex) {
			// A role whose sessions must have what they ask for (on-unsupported: fail)
			logger.warn("A question's session can't have what it needs; not asking it", ex);
			return new AgentAnswer(Outcome.UNAVAILABLE, NOT_READ_ONLY);
		}
		catch (RuntimeException ex) {
			logger.warn("Question " + question.id() + " to the " + question.agent() + " of run " + runId + " failed",
					ex);
			return new AgentAnswer(Outcome.FAILED, "The agent could not answer. The host's log says why.");
		}
		finally {
			this.open.remove(asked, current);
		}
	}

	/**
	 * Stops a question, if it is still being answered.
	 * @throws NotTheOwnerException if another user opened the run
	 */
	public void stop(String runId, RunUser user, String questionId) {
		if (this.runs.find(runId).filter(run -> !run.ownerId().equals(user.id())).isPresent()) {
			throw new NotTheOwnerException();
		}
		this.open.forEach((asked, question) -> {
			if (asked.runId().equals(runId) && question.id().equals(questionId)) {
				question.stop().tryEmitEmpty();
			}
		});
	}

	private AgentAnswer answer(@Nullable HostRun run, String runId, RunUser user, AgentQuestion question, String mode,
			Open current) {
		AcpHarnessClientPool pool = (run != null) ? run.pool() : null;
		AcpHarnessSession source = (pool != null) ? RunTurns.session(pool, question.agent()).orElse(null) : null;
		boolean environment = this.role == HostRole.DEPLOYER;
		if (source == null && !environment) {
			return new AgentAnswer(Outcome.UNAVAILABLE,
					"This agent has no session for the run: it hasn't worked on it yet, or its host restarted since.");
		}
		HostRun asked = (run != null) ? run : this.runs.open(runId, user);
		try (HostRun.Task task = asked.begin()) {
			// The fork's own route to its MCP servers needs a delegation that hasn't expired
			this.delegations.require(runId, user, this.pools.mcpServers());
			AcpHarnessOptions options = AcpHarnessOptions.builder().mode(mode).timeout(this.timeout).build();
			String prompt = prompt(asked, user, question);
			if (pool != null && source != null) {
				return inFork(asked, pool, source, user, question, options, prompt, current);
			}
			return inNewSession(asked, user, question, options, prompt, current);
		}
	}

	private AgentAnswer inFork(HostRun run, AcpHarnessClientPool pool, AcpHarnessSession source, RunUser user,
			AgentQuestion question, AcpHarnessOptions options, String prompt, Open current) {
		if (!pool.sessions().supports(Operation.FORK)) {
			return new AgentAnswer(Outcome.UNAVAILABLE, "This agent's runtime can't copy its session.");
		}
		AcpHarnessSession fork = pool.sessions()
			.fork(source.name(), RunTurns.QUESTION_PREFIX + question.id(), user.principal(), options);
		try {
			return prompt(pool, fork, user, options, prompt, current);
		}
		finally {
			discard(run, pool, fork, 1);
		}
	}

	/**
	 * Asks an agent with no session to fork, in a process of its own.
	 */
	private AgentAnswer inNewSession(HostRun run, RunUser user, AgentQuestion question, AcpHarnessOptions options,
			String prompt, Open current) {
		try (AcpHarnessClientPool pool = this.pools.createForQuestion(run.workspace().questions(),
				run.workspace().questions().resolve(".home"),
				this.delegations.mcpCredentials(run.id(), user.id(), this.pools.mcpServers()), this.timeout.multipliedBy(2))) {
			AcpHarnessSession session = pool.openSession(RunTurns.QUESTION_PREFIX + question.id(), user.principal());
			try {
				return prompt(pool, session, user, options, AgentInstructions.load(question.agent())
						+ "\n\nYou have not worked on this run yet, and your working directory is empty.\n\n" + prompt,
						current);
			}
			finally {
				// The process is about to stop, but goose keeps its sessions on disk
				windDown(session);
				try {
					pool.sessions().delete(session.sessionId());
				}
				catch (RuntimeException ex) {
					logger.warn("Could not delete the session of question " + question.id(), ex);
				}
			}
		}
	}

	/**
	 * Prompts the session and reads its answer: what it says after its last tool call,
	 * since what it says before one is about what it is going to look at.
	 */
	private AgentAnswer prompt(AcpHarnessClientPool pool, AcpHarnessSession session, RunUser user,
			AcpHarnessOptions options, String prompt, Open current) {
		String applied = session.configuration().applied(PortableOption.MODE);
		if (!Objects.equals(applied, options.mode())) {
			// The mode is what makes the session read-only, so without it there is no asking
			logger.warn("A question's session is in mode " + applied + ", not " + options.mode() + "; not asking it");
			return new AgentAnswer(Outcome.UNAVAILABLE, NOT_READ_ONLY);
		}
		StringBuilder text = new StringBuilder();
		AcpHarnessEvent last = pool.prompt()
			.session(session.name())
			.principal(user.principal())
			.options(options)
			.user(prompt)
			.stream()
			.events()
			.doOnNext(event -> {
				if (event instanceof AcpHarnessEvent.Text said) {
					text.append(said.text());
				}
				else if (event instanceof AcpHarnessEvent.ToolCallStarted) {
					text.setLength(0);
				}
			})
			.onErrorResume(ex -> reactor.core.publisher.Mono.just(new AcpHarnessEvent.Failed(ex)))
			.takeUntilOther(current.stop().asMono())
			.blockLast(this.timeout.plus(WIND_DOWN));
		if (last instanceof AcpHarnessEvent.Completed && !text.toString().isBlank()) {
			return new AgentAnswer(Outcome.ANSWERED, text.toString().strip());
		}
		if (last instanceof AcpHarnessEvent.Failed failed) {
			if (timedOut(failed.cause())) {
				return new AgentAnswer(Outcome.FAILED, "The agent didn't answer within " + this.timeout.toSeconds()
						+ " seconds, so the question was stopped.");
			}
			logger.warn("A question's turn failed", failed.cause());
			return new AgentAnswer(Outcome.FAILED, "The agent's turn failed. The host's log says why.");
		}
		if (last instanceof AcpHarnessEvent.Completed) {
			return new AgentAnswer(Outcome.FAILED, "The agent ended its turn without an answer.");
		}
		return new AgentAnswer(Outcome.STOPPED, "Stopped before the agent answered.");
	}

	private static boolean timedOut(Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof TimeoutException) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Deletes a fork, never closing it first: goose gives a deleted session's id to the
	 * next one, and refuses an id that was closed. Tried again if it fails, until the run
	 * is released, which stops the fork's process.
	 */
	private void discard(HostRun run, AcpHarnessClientPool pool, AcpHarnessSession fork, int attempt) {
		windDown(fork);
		try {
			pool.sessions().delete(fork.sessionId());
		}
		catch (RuntimeException ex) {
			if (attempt >= DELETE_ATTEMPTS || run.pool() != pool) {
				logger.warn("Gave up deleting the session of a question in run " + run.id(), ex);
				return;
			}
			logger.info("Could not delete the session of a question in run " + run.id() + "; trying again: "
					+ ex.getMessage());
			this.cleaner.schedule(() -> discard(run, pool, fork, attempt + 1), 5L << attempt, TimeUnit.SECONDS);
		}
	}

	/** Waits for a turn that was stopped to be over on the agent. */
	private static void windDown(AcpHarnessSession session) {
		try {
			if (!session.tryBeginTurn(WIND_DOWN)) {
				logger.info("A question's agent is still busy " + WIND_DOWN.toSeconds() + " s after it was stopped");
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private String prompt(HostRun run, RunUser user, AgentQuestion question) {
		Repo repo = (run.repo() != null) ? run.repo() : question.repo();
		String context = (repo == null) ? null
				: this.contexts.stream()
					.map(c -> c.describe(run.id(), repo))
					.collect(Collectors.collectingAndThen(Collectors.joining(" "), s -> s.isEmpty() ? null : s));
		return QuestionPrompt.of(question, user.displayName(), this.pools.questionTools(),
				run.reviews(question.agent()), context);
	}

	@Override
	public void destroy() {
		this.cleaner.shutdownNow();
	}

	/** One agent of one run. */
	private record Asked(String runId, String agent) {
	}

	/** A question being answered, and what stops it. */
	private record Open(String id, Sinks.Empty<Void> stop) {
	}

	/** The run is another user's. */
	public static final class NotTheOwnerException extends RuntimeException {

	}

}
