package org.tanzu.agent.a2a;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import jakarta.servlet.DispatcherType;
import org.a2aproject.sdk.server.agentexecution.AgentExecutor;
import org.a2aproject.sdk.spec.AgentCapabilities;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.AgentInterface;
import org.a2aproject.sdk.spec.AgentSkill;
import org.tanzu.agent.a2a.progress.EventCodec;
import org.tanzu.agent.a2a.progress.ModelFrameCodec;
import org.tanzu.agent.a2a.server.A2aCaller;
import org.tanzu.agent.a2a.server.A2aCallers;
import org.tanzu.agent.a2a.server.A2aJsonRpcController;
import org.tanzu.agent.a2a.server.ProgressForwardingExecutor;

import org.springframework.ai.agent.a2a.server.ConvertingAgent;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.InMemoryCheckpointStore;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

/**
 * An A2A server as a host is one: an OAuth2 resource server whose agent is a typed agent
 * behind {@code ConvertingAgent} and {@link ProgressForwardingExecutor}. Its JWT decoder
 * takes {@code token-<user>} as a token for {@code <user>}.
 */
@SpringBootApplication
class BridgeTestApplication {

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
		return http
			.authorizeHttpRequests(requests -> requests.dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR)
				.permitAll()
				.requestMatchers(A2aJsonRpcController.AGENT_CARD_PATH)
				.permitAll()
				.anyRequest()
				.authenticated())
			.oauth2ResourceServer(server -> server.jwt(Customizer.withDefaults()))
			.csrf(csrf -> csrf.disable())
			.build();
	}

	@Bean
	JwtDecoder jwtDecoder() {
		return token -> {
			if (!token.startsWith("token-")) {
				throw new BadJwtException("Not a test token");
			}
			Instant now = Instant.now();
			return Jwt.withTokenValue(token)
				.header("alg", "none")
				.subject(token.substring("token-".length()))
				.issuedAt(now)
				.expiresAt(now.plusSeconds(3600))
				.build();
		};
	}

	@Bean
	A2aCallers callers() {
		return new A2aCallers();
	}

	@Bean
	AgentExecutor agentExecutor(A2aCallers callers) {
		ScriptedAgent scripted = ScriptedAgent.builder()
			.attribute(ScriptedAgent.CALLER, callers.attribute(A2aCaller::name))
			.build();
		var served = ConvertingAgent.builder(scripted)
			.enable(new CheckpointFeature(new InMemoryCheckpointStore()))
			.build();
		return ProgressForwardingExecutor.builder(served)
			.codec(EventCodec.of(new ModelFrameCodec(), new ScriptedAgent.StepCodec()))
			.callers(callers)
			.flushInterval(Duration.ofMillis(200))
			.build();
	}

	@Bean
	AgentCard agentCard() {
		return AgentCard.builder()
			.name("scripted")
			.description("A scripted agent")
			.version("1.0.0")
			.capabilities(AgentCapabilities.builder().streaming(true).build())
			.defaultInputModes(List.of("application/json"))
			.defaultOutputModes(List.of("application/json"))
			.skills(List.<AgentSkill>of())
			.supportedInterfaces(List.of(new AgentInterface("JSONRPC", "/a2a")))
			.build();
	}

}
