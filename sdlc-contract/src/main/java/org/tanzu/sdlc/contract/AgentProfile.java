package org.tanzu.sdlc.contract;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * What a role's agents run with: a host's agent card says it, as the params of the
 * extension {@value #EXTENSION_URI}, and the orchestrator records it in each run it
 * calls the host for, so that the run shows what its agents ran with even after the
 * hosts change.
 *
 * @param runtime what runs the agent: an ACP runtime ({@code goose}, {@code opencode}),
 * or the orchestrator's own chat client for triage
 * @param model the model, as its provider names it; absent for the runtime's default, or
 * when there is no model
 * @param mode the session mode, absent for the runtime's default
 * @param permissions how the agent's permission requests are answered, absent when it
 * makes none
 * @param skills the skills the agent gets, by the name it loads them by
 * @param skillsFrom where the skills come from: their repository, and {@code @ref} when
 * one is set
 * @param mcpServers the MCP servers the agent is connected to, by name
 */
public record AgentProfile(String runtime, @Nullable String model, @Nullable String mode,
		@Nullable Permissions permissions, List<String> skills, @Nullable String skillsFrom, List<String> mcpServers) {

	/** The agent card extension whose params are a host's profile. */
	public static final String EXTENSION_URI = "urn:tanzu:sdlc:agent-profile:v1";

	public AgentProfile {
		Contract.requireText(runtime, "runtime");
		skills = Contract.listOf(skills);
		mcpServers = Contract.listOf(mcpServers);
	}

	/**
	 * How an agent's requests for permission are answered.
	 */
	public enum Permissions {

		/** Every request is granted: the agent works unattended in its own container. */
		APPROVE,

		/**
		 * Shell commands that only read the agent's workspace are granted, every other
		 * request refused.
		 */
		READ_ONLY,

		/** Every request is refused: the agent runs only what needs no permission. */
		DENY

	}

}
