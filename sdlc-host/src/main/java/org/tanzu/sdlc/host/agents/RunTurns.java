package org.tanzu.sdlc.host.agents;

import java.time.Duration;
import java.util.Optional;
import java.util.function.Function;

import org.springaicommunity.acp.harness.agent.AcpHarnessAgent;
import org.springaicommunity.acp.harness.client.AcpHarnessClientPool;
import org.springaicommunity.acp.harness.session.AcpHarnessSession;
import org.springaicommunity.acp.harness.session.SessionPrincipal;
import org.tanzu.agent.a2a.server.A2aCallers;
import org.tanzu.sdlc.broker.CredentialBroker;
import org.tanzu.sdlc.contract.BrokerSystems;
import org.tanzu.sdlc.host.identity.RunDelegations;
import org.tanzu.sdlc.host.identity.RunUser;
import org.tanzu.sdlc.host.role.HostRole;
import org.tanzu.sdlc.host.run.HostRun;
import org.tanzu.sdlc.host.run.HostRuns;
import org.tanzu.sdlc.host.run.ToolCallLog;
import org.tanzu.sdlc.host.toolchain.RunEnvironment;
import org.tanzu.sdlc.host.toolchain.RunToolchains;
import org.tanzu.sdlc.host.workspace.GitAuth;

import org.springframework.ai.agent.ExecutionContext;

/**
 * What every role's A2A task does around its agent's turn:
 * <ol>
 * <li>{@link #begin}: opens the task's run for its caller (the A2A {@code contextId} is
 * the pipeline's run id), and checks that the user granted the role's systems, which
 * also gets the GitHub credential for the host's git calls;</li>
 * <li>the role prepares the run's clone;</li>
 * <li>{@link #ask}: runs one turn of a named ACP session of the run's pool, as the user,
 * and reads its typed answer.</li>
 * </ol>
 */
public final class RunTurns {

	/**
	 * What the name of a question's session starts with. Not an agent's name, or
	 * {@link #session} would take a fork for the agent's own session.
	 */
	public static final String QUESTION_PREFIX = "question.";

	private final HostRole role;

	private final HostRuns runs;

	private final RunDelegations delegations;

	private final RunToolchains toolchains;

	private final RolePools pools;

	private final A2aCallers callers;

	private final Duration sessionTtl;

	public RunTurns(HostRole role, HostRuns runs, RunDelegations delegations, RunToolchains toolchains,
			RolePools pools, A2aCallers callers, Duration sessionTtl) {
		this.role = role;
		this.runs = runs;
		this.delegations = delegations;
		this.toolchains = toolchains;
		this.pools = pools;
		this.callers = callers;
		this.sessionTtl = sessionTtl;
	}

	/**
	 * Opens the run of a task for its caller.
	 * @throws org.tanzu.agent.a2a.failure.TaskFailedException when the run belongs to
	 * another user, doesn't fit, or the user hasn't granted a system the role needs
	 */
	public Turn begin(ExecutionContext context) {
		RunUser user = RunUser.of(this.callers.require(context));
		HostRun run = this.runs.open(context.getRunId().sessionId(), user);
		HostRun.Task task = run.begin();
		try {
			GitAuth git = GitAuth.anonymous();
			for (String system : this.role.brokerSystems()) {
				var credential = this.delegations.credential(run.id(), user, system);
				if (BrokerSystems.GITHUB.equals(system) && credential.isPresent()) {
					git = new GitAuth(credential.map(CredentialBroker.ResourceAccessToken::token).orElseThrow());
				}
			}
			return new Turn(run, user, git, task);
		}
		catch (RuntimeException ex) {
			task.close();
			throw ex;
		}
	}

	/**
	 * The run's toolchain environment, installed on first use, once its clone exists.
	 */
	public RunEnvironment environment(Turn turn) {
		if (!this.role.needsToolchains()) {
			return RunEnvironment.none();
		}
		HostRun run = turn.run();
		return run.environment(() -> this.toolchains.prepare(run.workspace().repository()));
	}

	/**
	 * Runs one turn of the named agent, in its ACP session for the run, as the user. The
	 * run's {@link HostRun#toolCalls(String) log} of the session's tool calls includes the
	 * turn's when this returns.
	 * @param prompt the text to send, given whether the agent's session lives on from an
	 * earlier task (it has heard what that task sent) or is new
	 */
	public <O> O ask(Turn turn, ExecutionContext context, String agentName, Class<O> answerType,
			Function<Boolean, String> prompt) {
		HostRun run = turn.run();
		AcpHarnessClientPool pool = run.pool(() -> this.pools.create(run.workspace().repository(),
				run.workspace().runtimeHome(), environment(turn),
				this.delegations.mcpCredentials(run.id(), run.ownerId(), this.pools.mcpServers()), this.sessionTtl));
		ToolCallLog toolCalls = run.toolCalls(agentName);
		AcpHarnessAgent<String, O> agent = run.agent(agentName,
				() -> AcpHarnessAgent.builder(pool, String.class, answerType)
					.name(agentName)
					.description("The " + agentName + " of " + this.role.appName())
					.instructions(AgentInstructions.load(agentName))
					.sessionMode(AcpHarnessAgent.SessionMode.NAMED)
					.attribute(AcpHarnessAgent.PRINCIPAL, this.callers.attribute(c -> SessionPrincipal.of(c.name())))
					.listener(toolCalls.listener())
					.build());
		boolean continuing = session(pool, agentName).isPresent();
		if (!continuing) {
			toolCalls.clear();
		}
		return agent.nestedResult(prompt.apply(continuing), context, agentName).output();
	}

	/**
	 * Whether the named agent loaded a skill in its current session for the run, by the
	 * session's tool calls rather than the agent's word. False when the host can't tell.
	 */
	boolean loaded(Turn turn, String agentName, String skill) {
		String title = this.pools.skillLoadTitle(skill);
		return title != null && turn.run().toolCalls(agentName).completed(title);
	}

	/**
	 * The agent's session for the run, if it is open. The pool is the run's own, so its
	 * sessions are the run's; an agent's session name starts with the agent's name.
	 */
	public static Optional<AcpHarnessSession> session(AcpHarnessClientPool pool, String agentName) {
		return pool.sessions().open().stream().filter(session -> session.name().startsWith(agentName + ".")).findFirst();
	}

	/**
	 * A task of a run, for its user, with the user's GitHub credential.
	 */
	public record Turn(HostRun run, RunUser user, GitAuth git, HostRun.Task task) implements AutoCloseable {

		@Override
		public void close() {
			this.task.close();
		}

	}

}
