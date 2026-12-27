package org.tanzu.sdlc.host.agents;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springaicommunity.acp.harness.config.AcpHarnessSettings;
import org.springaicommunity.acp.harness.mcp.McpCredentialsProvider;
import org.tanzu.sdlc.host.toolchain.RunEnvironment;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A coder put on OpenCode by {@code sdlc.host.runtime}: its runs' settings name OpenCode,
 * and the role's own settings (no mode) still apply.
 */
@SpringBootTest(properties = { "sdlc.host.role=coder", "sdlc.host.runtime=opencode",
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
					config -> assertThat(config).contains(String.valueOf(this.pools.questionMode())));
	}

	@Test
	void aBlankRuntimeIsTheRolesOwn() {
		assertThat(new HostProperties(HostRole.CODER, " ").runtimeId()).isEqualTo("goose");
		assertThat(new HostProperties(HostRole.REVIEWER, null).runtimeId()).isEqualTo("goose");
		assertThat(new HostProperties(HostRole.CODER, "opencode").runtimeId()).isEqualTo("opencode");
	}

}
