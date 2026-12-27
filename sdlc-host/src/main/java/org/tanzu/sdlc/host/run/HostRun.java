package org.tanzu.sdlc.host.run;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.client.AcpHarnessClientPool;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.host.toolchain.RunEnvironment;
import org.tanzu.sdlc.host.workspace.RunWorkspace;

import org.springframework.ai.agent.Agent;

/**
 * One pipeline run on this host: its owner, its workspace, and what its tasks share,
 * built on the first task that needs it: the toolchain environment, the agents' pool
 * (rooted at the run's clone, so one per run) and the agents.
 */
public final class HostRun {

	private static final Log logger = LogFactory.getLog(HostRun.class);

	private final String id;

	private final String ownerId;

	private final RunWorkspace workspace;

	private final Clock clock;

	private final AtomicInteger activeTasks = new AtomicInteger();

	private final Map<String, Agent<?, ?>> agents = new ConcurrentHashMap<>();

	private final Map<String, String> reviewed = new ConcurrentHashMap<>();

	private final Map<String, List<String>> reviews = new ConcurrentHashMap<>();

	private final Map<String, ToolCallLog> toolCalls = new ConcurrentHashMap<>();

	private volatile Instant lastUsed;

	private volatile @Nullable Repo repo;

	private @Nullable RunEnvironment environment;

	private volatile @Nullable AcpHarnessClientPool pool;

	private boolean closed;

	HostRun(String id, String ownerId, RunWorkspace workspace, Clock clock) {
		this.id = id;
		this.ownerId = ownerId;
		this.workspace = workspace;
		this.clock = clock;
		this.lastUsed = clock.instant();
	}

	public String id() {
		return this.id;
	}

	/** The id of the user who opened the run. */
	public String ownerId() {
		return this.ownerId;
	}

	public RunWorkspace workspace() {
		return this.workspace;
	}

	/** The repository the run works on, once a task has said. */
	public @Nullable Repo repo() {
		return this.repo;
	}

	public void repo(Repo repo) {
		this.repo = repo;
	}

	/**
	 * Marks a task of the run as running until the returned handle is closed: a run with
	 * a task running is never released for being idle.
	 */
	public Task begin() {
		this.activeTasks.incrementAndGet();
		this.lastUsed = this.clock.instant();
		return () -> {
			this.lastUsed = this.clock.instant();
			this.activeTasks.decrementAndGet();
		};
	}

	/**
	 * The run's toolchain environment, prepared by the first task that asks.
	 */
	public synchronized RunEnvironment environment(Supplier<RunEnvironment> prepare) {
		if (this.environment == null) {
			this.environment = prepare.get();
		}
		return this.environment;
	}

	/**
	 * The run's agents' pool, built by the first task that asks.
	 */
	public synchronized AcpHarnessClientPool pool(Supplier<AcpHarnessClientPool> build) {
		if (this.closed) {
			throw new IllegalStateException("Run " + this.id + " was released");
		}
		if (this.pool == null) {
			this.pool = build.get();
		}
		return this.pool;
	}

	/**
	 * The pool, if a task built one. Doesn't wait for one being built, which can take as
	 * long as installing the run's toolchain.
	 */
	public @Nullable AcpHarnessClientPool pool() {
		return this.pool;
	}

	/**
	 * One of the run's agents, built by the first task that asks for it: built per run,
	 * since it holds the run's pool.
	 */
	@SuppressWarnings("unchecked")
	public <A extends Agent<?, ?>> A agent(String name, Supplier<A> build) {
		return (A) this.agents.computeIfAbsent(name, n -> build.get());
	}

	/**
	 * The tool calls of the given agent's session in this run.
	 */
	public ToolCallLog toolCalls(String agent) {
		return this.toolCalls.computeIfAbsent(agent, a -> new ToolCallLog());
	}

	/**
	 * The commit the given agent last reviewed in this run, if it did.
	 */
	public @Nullable String lastReviewed(String agent) {
		return this.reviewed.get(agent);
	}

	/**
	 * Records that the given agent is starting on a commit.
	 */
	public void reviewing(String agent, String sha) {
		this.reviews.computeIfAbsent(agent, a -> new CopyOnWriteArrayList<>()).add(sha);
	}

	/**
	 * The commits the given agent was sent to review in this run, oldest first, with the
	 * one it may still be reviewing last.
	 */
	public List<String> reviews(String agent) {
		return List.copyOf(this.reviews.getOrDefault(agent, List.of()));
	}

	/**
	 * Records that the given agent reviewed a commit, so that its next review, in the
	 * same session, can be sent only what changed since.
	 */
	public void reviewed(String agent, String sha) {
		this.reviewed.put(agent, sha);
	}

	boolean idleSince(Instant cutoff) {
		return this.activeTasks.get() == 0 && this.lastUsed.isBefore(cutoff);
	}

	/**
	 * Stops the run's agents. Its files are the caller's to remove.
	 */
	synchronized void close() {
		this.closed = true;
		AcpHarnessClientPool pool = this.pool;
		this.pool = null;
		if (pool != null) {
			try {
				pool.close();
			}
			catch (RuntimeException ex) {
				logger.warn("Could not close the agents of run " + this.id, ex);
			}
		}
	}

	/**
	 * A task of the run, running until closed.
	 */
	@FunctionalInterface
	public interface Task extends AutoCloseable {

		@Override
		void close();

	}

}
