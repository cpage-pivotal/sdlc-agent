package org.tanzu.sdlc.host;

import java.util.Map;

import org.a2aproject.sdk.server.agentexecution.AgentExecutor;
import org.a2aproject.sdk.spec.AgentCard;
import org.junit.jupiter.api.Test;
import org.springaicommunity.acp.harness.boot.AcpProperties;
import org.springaicommunity.acp.harness.client.AcpHarnessClient;
import org.springaicommunity.acp.harness.observation.AcpHarnessObservations;
import org.springaicommunity.acp.harness.observation.MicrometerAcpHarnessObservations;
import org.springaicommunity.acp.harness.runtime.AcpHarnessRuntime;
import org.tanzu.sdlc.host.agents.CoderAgent;
import org.tanzu.sdlc.host.agents.RoleAgent;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "sdlc.workspace.root=${java.io.tmpdir}/sdlc-host-application")
class SdlcHostApplicationTests {

	@Autowired
	ApplicationContext context;

	@Test
	void declaresGooseAndOpenCodeAndNoApplicationWideClient() {
		Map<String, AcpHarnessRuntime> runtimes = context.getBeansOfType(AcpHarnessRuntime.class);
		assertThat(runtimes.values()).extracting(AcpHarnessRuntime::id).containsExactlyInAnyOrder("goose", "opencode");
		assertThat(context.getBeanNamesForType(AcpHarnessClient.class)).isEmpty();
	}

	@Test
	void servesTheCoderByDefaultWithTheBridgesExecutorAndCard() {
		assertThat(context.getBean(RoleAgent.class).agent()).isInstanceOf(CoderAgent.class);
		assertThat(context.getBean(AgentCard.class).name()).isEqualTo("sdlc-coder");
		assertThat(context.getBean(AgentExecutor.class)).isNotNull();
		assertThat(context.containsBean("bitsController")).isFalse();
	}

	@Test
	void reportsTheAgentsTurnsToMicrometerThoughTheAutoConfigurationIsExcluded() {
		assertThat(context.getBean(AcpHarnessObservations.class)).isInstanceOf(MicrometerAcpHarnessObservations.class);
	}

	@Test
	void bindsHarnessPropertiesAsTheRunTemplate() {
		AcpProperties properties = context.getBean(AcpProperties.class);
		assertThat(properties.environment().inherit()).isFalse();
		assertThat(properties.timeout()).hasMinutes(15);
	}

}
