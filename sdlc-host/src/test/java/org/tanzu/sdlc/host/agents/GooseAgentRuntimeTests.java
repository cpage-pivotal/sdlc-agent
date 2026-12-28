package org.tanzu.sdlc.host.agents;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class GooseAgentRuntimeTests {

	private final GooseAgentRuntime runtime = new GooseAgentRuntime();

	@TempDir
	Path home;

	@Test
	void configuresOnlyAnAgentWhoseRequestsAreNotAllGranted() {
		assertThat(this.runtime.environment(Map.of(), this.home, true)).isEmpty();
		assertThat(this.home).isEmptyDirectory();

		assertThat(this.runtime.environment(Map.of(), this.home, false)).containsOnlyKeys("XDG_CONFIG_HOME");
		assertThat(this.home.resolve("config/goose/permission.yaml")).exists();
	}

	@Test
	void asksAboutEveryToolOfAQuestion() {
		assertThat(this.runtime.questionMode()).isEqualTo("approve");
	}

	@Test
	void tellsAQuestionOfTheCloudFoundryToolsOnlyWhereItHasThem() {
		assertThat(this.runtime.questionTools(List.of("cloud-foundry"))).contains("`git log`",
				"only these run: `applicationDetails`, `applicationLogs`, `applicationsList`, `buildpacksList`");
		assertThat(this.runtime.questionTools(List.of())).contains("`git log`").doesNotContain("cloud-foundry");
	}

	@Test
	void titlesALoadOfASkillByItsName() {
		assertThat(this.runtime.skillLoadTitle("org-standards")).isEqualTo("load skill \u00b7 org-standards");
	}

}
