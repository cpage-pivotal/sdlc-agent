package org.tanzu.sdlc.host.agents;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springaicommunity.acp.harness.boot.AcpProperties;
import org.springaicommunity.acp.harness.config.SkillSpec;
import org.tanzu.sdlc.host.role.HostRole;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * Which skills each role's agents get, bound as the host binds them.
 */
class SkillsPropertiesTests {

	private static final Map<String, String> ROLES = Map.of("sdlc.skills.roles.reviewer[0]", "security-review",
			"sdlc.skills.roles.reviewer[1]", "standards/java-spring", "sdlc.skills.roles.deployer[0]", "cf-dev-deploy");

	@Test
	void givesEachRoleItsOwnSkillsFromTheRepository() {
		SkillsProperties skills = skills(with(ROLES, "sdlc.skills.repository", "https://github.com/acme/standards",
				"sdlc.skills.ref", "main", "sdlc.skills.token", "ghp_example0123456789"));

		assertThat(skills.forRole(HostRole.REVIEWER)).map(SkillSpec.Git.class::cast).satisfiesExactly(security -> {
			assertThat(security.name()).isEqualTo("security-review");
			assertThat(security.ref()).isEqualTo("main");
			assertThat(security.token()).isEqualTo("ghp_example0123456789");
			assertThat(security.isPinned()).isFalse();
		}, java -> {
			// Installed under the last segment of its directory
			assertThat(java.name()).isEqualTo("java-spring");
			assertThat(java.path()).isEqualTo("standards/java-spring");
		});
		assertThat(skills.forRole(HostRole.DEPLOYER)).map(SkillSpec::name).containsExactly("cf-dev-deploy");
		assertThat(skills.forRole(HostRole.CODER)).isEmpty();
	}

	@Test
	void givesNoSkillsWithoutARepository() {
		SkillsProperties skills = skills(ROLES);

		assertThat(skills.namesFor(HostRole.REVIEWER)).containsExactly("security-review", "standards/java-spring");
		assertThat(skills.forRole(HostRole.REVIEWER)).isEmpty();
		assertThat(AgentsConfiguration.roleSkills(HostRole.REVIEWER, skills, template(Map.of()))).isEmpty();
	}

	@Test
	void refusesTheHarnessesOwnSkillsWhichEveryRoleWouldGet() {
		SkillsProperties skills = skills(with(ROLES, "sdlc.skills.repository", "https://github.com/acme/standards"));
		AcpProperties template = template(Map.of("spring.ai.acp.harness.skills[0].path", "skills/anything"));

		assertThatIllegalStateException()
			.isThrownBy(() -> AgentsConfiguration.roleSkills(HostRole.CODER, skills, template))
			.withMessageContaining("sdlc.skills.roles");
	}

	private static SkillsProperties skills(Map<String, String> properties) {
		return new Binder(new MapConfigurationPropertySource(properties)).bindOrCreate("sdlc.skills",
				SkillsProperties.class);
	}

	private static AcpProperties template(Map<String, String> properties) {
		return new Binder(new MapConfigurationPropertySource(properties)).bindOrCreate("spring.ai.acp.harness",
				AcpProperties.class);
	}

	private static Map<String, String> with(Map<String, String> base, String... pairs) {
		Map<String, String> all = new HashMap<>(base);
		for (int i = 0; i < pairs.length; i += 2) {
			all.put(pairs[i], pairs[i + 1]);
		}
		return all;
	}

}
