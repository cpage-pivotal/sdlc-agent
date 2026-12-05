package org.tanzu.sdlc.host.run;

import java.util.LinkedHashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.agent.AcpHarnessAgentEvent;
import org.springaicommunity.acp.harness.event.AcpHarnessEvent;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.springframework.ai.agent.AgentListener;

/**
 * The tool calls one agent of a run made in its current session, each by the title the
 * agent gave it and how it ended: what the host knows the agent did, rather than what
 * the agent says it did.
 *
 * <p>
 * Filled by a {@link #listener() listener} on the agent, which sees every event the
 * agent publishes. A run's agent reports each turn's events before its turn returns, so
 * the log is complete when the caller reads it.
 */
public final class ToolCallLog {

	private final Map<String, Call> calls = new LinkedHashMap<>();

	/** The listener that fills this log, for the agent's builder. */
	public AgentListener<AcpHarnessAgentEvent> listener() {
		return AgentListener.of(AcpHarnessAgentEvent.class, event -> record(event.event()));
	}

	synchronized void record(AcpHarnessEvent event) {
		switch (event) {
			case AcpHarnessEvent.ToolCallStarted started ->
				this.calls.put(started.id(), new Call(started.title(), started.status()));
			case AcpHarnessEvent.ToolCallUpdated updated when updated.status() != null ->
				this.calls.computeIfPresent(updated.id(), (id, call) -> new Call(call.title(), updated.status()));
			default -> {
			}
		}
	}

	/** Whether a call with exactly this title completed. */
	public synchronized boolean completed(String title) {
		return this.calls.values()
			.stream()
			.anyMatch(call -> title.equals(call.title()) && call.status() == AcpSchema.ToolCallStatus.COMPLETED);
	}

	/** Forgets the calls: the agent's session is new, and knows none of them. */
	public synchronized void clear() {
		this.calls.clear();
	}

	private record Call(@Nullable String title, AcpSchema.ToolCallStatus status) {
	}

}
