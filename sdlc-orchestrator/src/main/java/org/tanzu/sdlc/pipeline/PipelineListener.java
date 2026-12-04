package org.tanzu.sdlc.pipeline;

import org.springframework.ai.agent.AgentEvent;

/**
 * Hears what runs do: every event of a run (its nodes, the hosts' forwarded progress, the
 * model's text), then how it ended. Called on the run's consumer thread, in order: the
 * run waits while a listener works, so a listener hands slow work off. A listener's
 * exception is logged, and the run goes on.
 */
public interface PipelineListener {

	default void onEvent(String runId, AgentEvent event) {
	}

	default void onEnd(String runId, RunEnd end) {
	}

}
