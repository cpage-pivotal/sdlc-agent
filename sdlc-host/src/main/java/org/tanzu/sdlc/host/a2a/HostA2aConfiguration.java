package org.tanzu.sdlc.host.a2a;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.a2aproject.sdk.server.agentexecution.AgentExecutor;
import org.a2aproject.sdk.spec.AgentCapabilities;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.AgentExtension;
import org.a2aproject.sdk.spec.AgentInterface;
import org.a2aproject.sdk.spec.AgentSkill;
import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.HTTPAuthSecurityScheme;
import org.a2aproject.sdk.spec.Part;
import org.tanzu.agent.a2a.progress.EventCodec;
import org.tanzu.agent.a2a.progress.ModelFrameCodec;
import org.tanzu.agent.a2a.server.A2aCallers;
import org.tanzu.agent.a2a.server.ProgressForwardingExecutor;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.host.agents.HostProperties;
import org.tanzu.sdlc.host.agents.RoleAgent;
import org.tanzu.sdlc.host.agents.RolePools;
import org.tanzu.sdlc.host.progress.AcpHarnessEventCodec;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.a2a.server.ConvertingAgent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The role's agent as an A2A agent: its records in and out as data parts
 * ({@code ConvertingAgent}), run by the bridge's executor, which the bridge's
 * auto-configuration serves at {@code /a2a} with this card. The card says what the role's
 * agents run with, in the extension {@value AgentProfile#EXTENSION_URI}, which the
 * orchestrator records in each run and the UI shows on the stage.
 */
@Configuration(proxyBeanMethods = false)
class HostA2aConfiguration {

	static final String BEARER = "bearer";

	private static final JsonMapper PARAMS = new JsonMapper();

	private static final TypeReference<Map<String, Object>> PROFILE_MAP = new TypeReference<>() {
	};

	@Bean
	AgentExecutor agentExecutor(RoleAgent role, A2aCallers callers) {
		return ProgressForwardingExecutor.builder(converting(role.agent()))
			.codec(EventCodec.of(new ModelFrameCodec(), new AcpHarnessEventCodec()))
			.callers(callers)
			.failureClassifier(new HostFailures())
			.build();
	}

	@Bean
	AgentCard agentCard(HostProperties host, RoleAgent role, RolePools pools) {
		String name = host.role().appName();
		return AgentCard.builder()
			.name(name)
			.description(role.agent().getDescription())
			.version("0.1.0")
			.capabilities(AgentCapabilities.builder()
				.streaming(true)
				.extensions(List.of(profileExtension(pools.profile())))
				.build())
			.defaultInputModes(List.of("application/json"))
			.defaultOutputModes(List.of("application/json"))
			.skills(List.of(AgentSkill.builder()
				.id(name)
				.name(role.agent().getName())
				.description(role.skill())
				.tags(role.tags())
				.build()))
			.securitySchemes(Map.of(BEARER,
					HTTPAuthSecurityScheme.builder()
						.scheme("bearer")
						.bearerFormat("JWT")
						.description("The user's access token, forwarded by the orchestrator")
						.build()))
			// Relative: the card names the address it was reached at
			.supportedInterfaces(List.of(new AgentInterface("JSONRPC", "/a2a")))
			.build();
	}

	/**
	 * The profile as the params of an optional extension. A value that is absent is left
	 * out, rather than sent as null.
	 */
	static AgentExtension profileExtension(AgentProfile profile) {
		Map<String, Object> params = new LinkedHashMap<>(PARAMS.convertValue(profile, PROFILE_MAP));
		params.values().removeIf(Objects::isNull);
		return AgentExtension.builder()
			.uri(AgentProfile.EXTENSION_URI)
			.description("What the role's agents run with: runtime, model, mode, permissions, skills, MCP servers")
			.required(false)
			.params(params)
			.build();
	}

	private static <I, O> Agent<List<Part<?>>, List<Artifact>> converting(Agent<I, O> agent) {
		return ConvertingAgent.builder(agent).build();
	}

}
