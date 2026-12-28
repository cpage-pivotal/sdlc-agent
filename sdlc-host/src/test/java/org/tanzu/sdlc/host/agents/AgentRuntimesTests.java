package org.tanzu.sdlc.host.agents;

import org.junit.jupiter.api.Test;

import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class AgentRuntimesTests {

	@Test
	void declaresGooseAndOpenCode() {
		new ApplicationContextRunner().withUserConfiguration(AgentRuntimes.class)
			.run(context -> assertThat(context.getBeansOfType(AgentRuntime.class).values()).extracting(AgentRuntime::id)
				.containsExactlyInAnyOrder("goose", "opencode"));
	}

}
