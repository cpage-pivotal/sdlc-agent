package org.tanzu.sdlc.host.agents;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.agentclientprotocol.sdk.spec.AcpSchema;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springaicommunity.acp.harness.config.AcpHarnessSettings;
import org.springaicommunity.acp.harness.config.SkillSpec;
import org.springaicommunity.acp.harness.mcp.McpCredentialsProvider;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.host.toolchain.RunEnvironment;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * A reviewer's run settings: goose, in smart_approve, only read-only shell commands granted, the run's
 * toolchain in its environment block, a goose configuration of the run's own, and the
 * reviewer's skills.
 */
@SpringBootTest(properties = { "sdlc.host.role=reviewer", "spring.ai.acp.harness.runtimes.goose.env.LANG=C.UTF-8",
		"sdlc.workspace.root=${java.io.tmpdir}/sdlc-host-role-pools",
		"sdlc.skills.repository=https://github.com/acme/sdlc-standards" })
class RolePoolsTests {

	@Autowired
	RolePools pools;

	@TempDir
	Path run;

	@Test
	void mapsTheTemplateAndTheRoleOntoARunsSettings() {
		AcpHarnessSettings settings = this.pools.settings(this.run, this.run.resolve("home"),
				new RunEnvironment(Map.of("JAVA_HOME", "/cache/jdks/21")), McpCredentialsProvider.none(),
				Duration.ofHours(12));

		assertThat(settings.runtime()).isEqualTo("goose");
		assertThat(settings.workspace()).isEqualTo(this.run.toAbsolutePath());
		assertThat(settings.runtimeHome()).isEqualTo(this.run.resolve("home"));
		assertThat(settings.mode()).isEqualTo("smart_approve");
		List<AcpSchema.PermissionOption> options = List.of(
				new AcpSchema.PermissionOption("allow", "Allow", AcpSchema.PermissionOptionKind.ALLOW_ONCE),
				new AcpSchema.PermissionOption("reject", "Reject", AcpSchema.PermissionOptionKind.REJECT_ONCE));
		assertThat(settings.permissions()).isInstanceOf(ReadOnlyShell.class);
		AcpSchema.PermissionOption decision = settings.permissions().decide("shell", options);
		assertThat((decision != null) ? decision.kind() : null).isNotEqualTo(AcpSchema.PermissionOptionKind.ALLOW_ONCE);
		assertThat(settings.timeout()).hasMinutes(15);
		assertThat(settings.sessionTtl()).hasHours(12);
		assertThat(settings.mcpServers()).isEmpty();
		assertThat(settings.skills()).map(SkillSpec.Git.class::cast)
			.extracting(SkillSpec.Git::name, SkillSpec.Git::url, SkillSpec.Git::ref, SkillSpec.Git::path)
			.containsExactly(
					tuple("security-review", URI.create("https://github.com/acme/sdlc-standards"), "main",
							"security-review"),
					tuple("org-standards", URI.create("https://github.com/acme/sdlc-standards"), "main",
							"org-standards"));
		assertThat(settings.runtimeOptions().textSection("env")).containsEntry("JAVA_HOME", "/cache/jdks/21")
			.containsEntry("LANG", "C.UTF-8")
			.containsEntry("XDG_CONFIG_HOME", this.run.resolve("home/config").toAbsolutePath().toString());
	}

	@Test
	void describesWhatTheReviewersAgentsRunWith() {
		assertThat(this.pools.profile()).isEqualTo(new AgentProfile("goose", "gpt-5.6-terra", "smart_approve",
				AgentProfile.Permissions.READ_ONLY, List.of("security-review", "org-standards"),
				"https://github.com/acme/sdlc-standards@main", List.of()));
	}

	@Test
	void givesGooseItsOwnPermissionsThatAlwaysAllowLoadingASkill() throws IOException {
		this.pools.settings(this.run, this.run.resolve("home"), RunEnvironment.none(), McpCredentialsProvider.none(),
				Duration.ofHours(12));

		assertThat(this.run.resolve("home/config/goose/permission.yaml")).content().isEqualTo("""
				user:
				  always_allow:
				  - load_skill
				  ask_before: []
				  never_allow: []
				""");
	}

}
