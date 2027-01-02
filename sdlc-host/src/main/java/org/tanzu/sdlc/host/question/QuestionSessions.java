package org.tanzu.sdlc.host.question;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springaicommunity.acp.harness.client.AcpHarnessClientPool;
import org.springaicommunity.acp.harness.config.AcpHarnessOptions;
import org.springaicommunity.acp.harness.config.PortableOption;
import org.springaicommunity.acp.harness.event.AcpHarnessEvent;
import org.springaicommunity.acp.harness.protocol.SessionOperation;
import org.springaicommunity.acp.harness.session.AcpHarnessSession;
import org.springaicommunity.acp.harness.session.DefaultAcpHarnessSession;
import org.tanzu.sdlc.contract.AgentAnswer;
import org.tanzu.sdlc.contract.AgentAnswer.Outcome;
import org.tanzu.sdlc.contract.AgentQuestion;
import org.tanzu.sdlc.host.agents.AgentInstructions;
import org.tanzu.sdlc.host.agents.RolePools;
import org.tanzu.sdlc.host.agents.RunTurns;
import org.tanzu.sdlc.host.identity.RunDelegations;
import org.tanzu.sdlc.host.identity.RunUser;
import org.tanzu.sdlc.host.run.HostRun;
import reactor.core.publisher.Mono;

/**
 * The agent sessions questions are answered in. The agent's own session is forked, the
 * fork answers in a mode that only reads ({@link RolePools#questionMode()}), and is
 * deleted, however it ended. The agent may be in the middle of a turn; it carries on, and
 * never sees the question.
 *
 * <p>
 * An agent with no session to fork answers in a new one, in a process of its own that is
 * stopped afterwards.
 */
final class QuestionSessions implements AutoCloseable {

	static final String NOT_READ_ONLY = "This agent could not be put in a mode that only reads.";

	private static final Log logger = LogFactory.getLog(QuestionSessions.class);

	/** How long a stopped fork has to end its turn before it is deleted regardless. */
	private static final Duration WIND_DOWN = Duration.ofSeconds(10);

	private static final int DELETE_ATTEMPTS = 6;

	private final RolePools pools;

	private final RunDelegations delegations;

	private final Duration timeout;

	private final ScheduledExecutorService cleaner = Executors.newSingleThreadScheduledExecutor(runnable -> {
		Thread thread = new Thread(runnable, "sdlc-question-cleaner");
		thread.setDaemon(true);
		return thread;
	});

	QuestionSessions(RolePools pools, RunDelegations delegations, Duration timeout) {
		this.pools = pools;
		this.delegations = delegations;
		this.timeout = timeout;
	}

	/**
	 * Asks a copy of the agent's session.
	 */
	AgentAnswer inFork(Asking asking, AcpHarnessClientPool pool, AcpHarnessSession source) {
		if (!pool.sessions().supports(SessionOperation.FORK)) {
			return new AgentAnswer(Outcome.UNAVAILABLE, "This agent's runtime can't copy its session.");
		}
		AcpHarnessSession fork = pool.sessions()
			.fork(source.name(), asking.session(), asking.user().principal(), options(asking));
		try {
			return prompt(asking, pool, fork, asking.prompt());
		}
		finally {
			discard(asking.run(), pool, fork, 1);
		}
	}

	/**
	 * Asks an agent with no session to fork, in a process of its own.
	 */
	AgentAnswer inNewSession(Asking asking) {
		HostRun run = asking.run();
		RunUser user = asking.user();
		Path directory = run.workspace().questions();
		try (AcpHarnessClientPool pool = this.pools.createForQuestion(directory, directory.resolve(".home"),
				this.delegations.mcpCredentials(run.id(), user.id(), this.pools.mcpServers()),
				this.timeout.multipliedBy(2))) {
			AcpHarnessSession session = pool.openSession(asking.session(), user.principal());
			try {
				return prompt(asking, pool, session, AgentInstructions.load(asking.question().agent())
						+ "\n\nYou have not worked on this run yet, and your working directory is empty.\n\n"
						+ asking.prompt());
			}
			finally {
				// The process is about to stop, but goose keeps its sessions on disk
				windDown(session);
				try {
					pool.sessions().delete(session.sessionId());
				}
				catch (RuntimeException ex) {
					logger.warn("Could not delete the session of question " + asking.question().id(), ex);
				}
			}
		}
	}

	/**
	 * Prompts the session and reads its answer: what it says after its last tool call,
	 * since what it says before one is about what it is going to look at.
	 */
	private AgentAnswer prompt(Asking asking, AcpHarnessClientPool pool, AcpHarnessSession session, String prompt) {
		String applied = session.configuration().applied(PortableOption.MODE);
		if (!asking.mode().equals(applied)) {
			// The mode is what makes the session read-only, so without it there is no asking
			logger.warn("A question's session is in mode " + applied + ", not " + asking.mode() + "; not asking it");
			return new AgentAnswer(Outcome.UNAVAILABLE, NOT_READ_ONLY);
		}
		StringBuilder text = new StringBuilder();
		AcpHarnessEvent last = pool.prompt()
			.session(session.name())
			.principal(asking.user().principal())
			.options(options(asking))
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
			.onErrorResume(ex -> Mono.just(new AcpHarnessEvent.Failed(ex)))
			.takeUntilOther(asking.stopped())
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

	/**
	 * Waits for a turn that was stopped to be over on the agent. Only acp-spring's own
	 * session type says so: its turn is free once the agent has ended the last one.
	 */
	private static void windDown(AcpHarnessSession session) {
		try {
			if (!((DefaultAcpHarnessSession) session).tryBeginTurn(WIND_DOWN)) {
				logger.info("A question's agent is still busy " + WIND_DOWN.toSeconds() + " s after it was stopped");
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private AcpHarnessOptions options(Asking asking) {
		return AcpHarnessOptions.builder().mode(asking.mode()).timeout(this.timeout).build();
	}

	@Override
	public void close() {
		this.cleaner.shutdownNow();
	}

	/**
	 * A question being put to an agent.
	 *
	 * @param mode the session mode that only reads
	 * @param prompt the question, with what the agent needs to know to answer it
	 * @param stopped completes when the user stops the question
	 */
	record Asking(HostRun run, RunUser user, AgentQuestion question, String mode, String prompt, Mono<Void> stopped) {

		/** The name of the session that answers. */
		String session() {
			return RunTurns.QUESTION_PREFIX + this.question.id();
		}

	}

}
