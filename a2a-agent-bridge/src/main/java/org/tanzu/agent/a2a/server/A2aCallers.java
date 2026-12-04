package org.tanzu.agent.a2a.server;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.springframework.ai.agent.ExecutionContext;

/**
 * The caller of every task an executor is running, by run id (the A2A task id), so that
 * an agent attribute can resolve it from its context on any thread:
 *
 * <pre class="code">
 * AcpHarnessAgent.builder(pool)
 *     .attribute(AcpHarnessAgent.PRINCIPAL, callers.attribute(caller -&gt; toPrincipal(caller)))
 * </pre>
 *
 * The context's run id is the one {@code ProgressForwardingExecutor} started the run
 * with, for nested agents and parallel branches alike, unlike a {@code ThreadLocal}.
 */
public final class A2aCallers {

	private final Map<String, A2aCaller> callers = new ConcurrentHashMap<>();

	void register(String runId, A2aCaller caller) {
		this.callers.put(runId, caller);
	}

	void remove(String runId) {
		this.callers.remove(runId);
	}

	/**
	 * The caller of the task running as the given run, if it is running.
	 */
	public Optional<A2aCaller> find(String runId) {
		return Optional.ofNullable(this.callers.get(runId));
	}

	/**
	 * The caller of the task the context belongs to.
	 * @throws IllegalStateException if the context doesn't belong to a running task
	 */
	public A2aCaller require(ExecutionContext context) {
		String runId = context.getRunId().runId();
		return find(runId).orElseThrow(() -> new IllegalStateException("No A2A caller for run " + runId));
	}

	/**
	 * An agent attribute resolving to a value derived from the caller of the context's
	 * task.
	 */
	public <T> Function<ExecutionContext, T> attribute(Function<A2aCaller, T> mapping) {
		return context -> mapping.apply(require(context));
	}

}
