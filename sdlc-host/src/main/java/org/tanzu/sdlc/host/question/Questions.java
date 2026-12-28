package org.tanzu.sdlc.host.question;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.client.AcpHarnessClientPool;
import org.springaicommunity.acp.harness.config.UnsupportedAcpHarnessOptionException;
import org.springaicommunity.acp.harness.session.AcpHarnessSession;
import org.tanzu.agent.a2a.failure.TaskFailedException;
import org.tanzu.sdlc.contract.AgentAnswer;
import org.tanzu.sdlc.contract.AgentAnswer.Outcome;
import org.tanzu.sdlc.contract.AgentQuestion;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.host.agents.RolePools;
import org.tanzu.sdlc.host.agents.RunTurns;
import org.tanzu.sdlc.host.identity.RunDelegations;
import org.tanzu.sdlc.host.identity.RunUser;
import org.tanzu.sdlc.host.question.QuestionSessions.Asking;
import org.tanzu.sdlc.host.role.HostRole;
import org.tanzu.sdlc.host.run.HostRun;
import org.tanzu.sdlc.host.run.HostRuns;
import org.tanzu.sdlc.host.run.NotTheOwnerException;
import reactor.core.publisher.Sinks;

import org.springframework.beans.factory.DisposableBean;

/**
 * Answers questions to a run's agents, beside the pipeline: who may ask, whom, and when.
 * An agent answers one question of a run at a time, in a copy of its session
 * ({@link QuestionSessions}).
 *
 * <p>
 * The deployer can be asked before it has deployed anything, since the Cloud Foundry
 * environment is there all along: it then answers in a session opened for the question.
 */
public class Questions implements DisposableBean {

	private static final Log logger = LogFactory.getLog(Questions.class);

	private final HostRole role;

	private final HostRuns runs;

	private final RunDelegations delegations;

	private final RolePools pools;

	private final List<QuestionContext> contexts;

	private final QuestionSessions sessions;

	private final Map<Asked, Open> open = new ConcurrentHashMap<>();

	public Questions(HostRole role, HostRuns runs, RunDelegations delegations, RolePools pools,
			List<QuestionContext> contexts, Duration timeout) {
		this.role = role;
		this.runs = runs;
		this.delegations = delegations;
		this.pools = pools;
		this.contexts = List.copyOf(contexts);
		this.sessions = new QuestionSessions(pools, delegations, timeout);
	}

	/**
	 * Answers a question, or says why it can't be. Returns once the fork is gone.
	 * @throws NotTheOwnerException if another user opened the run
	 */
	public AgentAnswer ask(String runId, RunUser user, AgentQuestion question) {
		HostRun run = this.runs.findOwned(runId, user).orElse(null);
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
			AgentAnswer answer = answer(run, runId, user, question, mode, current);
			return (answer.outcome() == Outcome.FAILED && this.runs.find(runId).isEmpty())
					? new AgentAnswer(Outcome.FAILED, "The run ended before the agent answered.") : answer;
		}
		catch (TaskFailedException ex) {
			return new AgentAnswer(Outcome.FAILED, Objects.requireNonNullElse(ex.getMessage(), "It failed."));
		}
		catch (UnsupportedAcpHarnessOptionException ex) {
			// A role whose sessions must have what they ask for (on-unsupported: fail)
			logger.warn("A question's session can't have what it needs; not asking it", ex);
			return new AgentAnswer(Outcome.UNAVAILABLE, QuestionSessions.NOT_READ_ONLY);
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
		this.runs.findOwned(runId, user);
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
			Asking asking = new Asking(asked, user, question, mode, prompt(asked, user, question),
					current.stop().asMono());
			return (pool != null && source != null) ? this.sessions.inFork(asking, pool, source)
					: this.sessions.inNewSession(asking);
		}
	}

	private String prompt(HostRun run, RunUser user, AgentQuestion question) {
		Repo repo = (run.repo() != null) ? run.repo() : question.repo();
		String context = (repo == null) ? null
				: this.contexts.stream()
					.map(c -> c.describe(run.id(), repo))
					.collect(Collectors.collectingAndThen(Collectors.joining(" "), s -> s.isEmpty() ? null : s));
		return QuestionPrompt.of(question, user.displayName(), this.pools.questionTools(),
				run.reviews(question.agent()).commits(), context);
	}

	@Override
	public void destroy() {
		this.sessions.close();
	}

	/** One agent of one run. */
	private record Asked(String runId, String agent) {
	}

	/** A question being answered, and what stops it. */
	private record Open(String id, Sinks.Empty<Void> stop) {
	}

}
