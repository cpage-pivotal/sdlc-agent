package org.tanzu.sdlc.host.agents;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springaicommunity.acp.harness.config.AcpHarnessSettings;
import org.springaicommunity.acp.harness.mcp.McpCredentialsProvider;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.host.toolchain.RunEnvironment;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A coder's run settings ({@code roles/coder.yaml}): OpenCode, in its default mode, with
 * every request granted and the model's reasoning effort low.
 */
@SpringBootTest(properties = { "sdlc.host.role=coder", "spring.ai.acp.harness.model=thinkingmachines/Inkling-2-Mini",
		"sdlc.workspace.root=${java.io.tmpdir}/sdlc-host-opencode-pools" })
class OpenCodeRolePoolsTests {

	@Autowired
	RolePools pools;

	@TempDir
	Path run;

	@Test
	void theCoderRunsOnOpenCode() {
		AcpHarnessSettings settings = this.pools.settings(this.run, this.run.resolve("home"),
				new RunEnvironment(Map.of("JAVA_HOME", "/cache/jdks/21")), McpCredentialsProvider.none(),
				Duration.ofHours(12));

		assertThat(settings.runtime()).isEqualTo("opencode");
		assertThat(settings.mode()).isNull();
		assertThat(settings.runtimeOptions().textSection("env")).containsKey("JAVA_HOME")
			.hasEntrySatisfying("OPENCODE_CONFIG_CONTENT",
					config -> assertThat(config).contains(String.valueOf(this.pools.questionMode()))
						.contains("{\"thinkingmachines/Inkling-2-Mini\":{\"options\":{\"reasoningEffort\":\"low\"}}}"));
		assertThat(this.pools.profile().permissions()).isEqualTo(AgentProfile.Permissions.APPROVE);
	}

}
