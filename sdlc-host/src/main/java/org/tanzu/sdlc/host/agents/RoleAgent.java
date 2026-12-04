package org.tanzu.sdlc.host.agents;

import java.util.List;

import org.springframework.ai.agent.Agent;

/**
 * The agent this host serves over A2A, typed with the pipeline's records, and how its
 * card describes it.
 *
 * @param agent the agent
 * @param skill what it does, in a sentence
 * @param tags the card's tags for the skill
 */
public record RoleAgent(Agent<?, ?> agent, String skill, List<String> tags) {

}
