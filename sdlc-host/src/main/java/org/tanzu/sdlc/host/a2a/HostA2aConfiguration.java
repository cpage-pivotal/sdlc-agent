package org.tanzu.sdlc.host.a2a;

import java.util.List;
import java.util.Map;

import org.a2aproject.sdk.server.agentexecution.AgentExecutor;
import org.a2aproject.sdk.spec.AgentCapabilities;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.AgentInterface;
import org.a2aproject.sdk.spec.AgentSkill;
import org.a2aproject.sdk.spec.Artifact;
import org.a2aproject.sdk.spec.HTTPAuthSecurityScheme;
import org.a2aproject.sdk.spec.Part;
import org.tanzu.agent.a2a.progress.EventCodec;
import org.tanzu.agent.a2a.progress.ModelFrameCodec;
import org.tanzu.agent.a2a.server.A2aCallers;
import org.tanzu.agent.a2a.server.ProgressForwardingExecutor;
import org.tanzu.sdlc.host.agents.HostProperties;
import org.tanzu.sdlc.host.agents.RoleAgent;
import org.tanzu.sdlc.host.progress.AcpHarnessEventCodec;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.a2a.server.ConvertingAgent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The role's agent as an A2A agent: its records in and out as data parts
 * ({@code ConvertingAgent}), run by the bridge's executor, which the bridge's
 * auto-configuration serves at {@code /a2a} with this card.
 */
@Configuration(proxyBeanMethods = false)
class HostA2aConfiguration {

	static final String BEARER = "bearer";

	@Bean
	AgentExecutor agentExecutor(RoleAgent role, A2aCallers callers) {
		return ProgressForwardingExecutor.builder(converting(role.agent()))
			.codec(EventCodec.of(new ModelFrameCodec(), new AcpHarnessEventCodec()))
			.callers(callers)
			.failureClassifier(new HostFailures())
			.build();
	}

	@Bean
	AgentCard agentCard(HostProperties host, RoleAgent role) {
		String name = host.role().appName();
		return AgentCard.builder()
			.name(name)
			.description(role.agent().getDescription())
			.version("0.1.0")
			.capabilities(AgentCapabilities.builder().streaming(true).build())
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

	private static <I, O> Agent<List<Part<?>>, List<Artifact>> converting(Agent<I, O> agent) {
		return ConvertingAgent.builder(agent).build();
	}

}
