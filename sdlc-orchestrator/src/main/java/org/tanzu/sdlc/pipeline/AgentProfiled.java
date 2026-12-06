package org.tanzu.sdlc.pipeline;

import org.tanzu.sdlc.contract.AgentProfile;

import org.springframework.ai.agent.AgentEvent;

/**
 * What an agent of the run runs with, published as the pipeline calls it: a host's agent,
 * as its card says, or triage's chat model.
 *
 * @param path the agent's path, as its own events have it: {@code coder/},
 * {@code reviews[security]/reviewer/}
 * @param profile what it runs with
 */
public record AgentProfiled(String path, AgentProfile profile) implements AgentEvent {

}
