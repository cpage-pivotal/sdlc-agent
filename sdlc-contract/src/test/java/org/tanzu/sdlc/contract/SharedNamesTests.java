package org.tanzu.sdlc.contract;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The names as others know them: Cloud Foundry, the broker, GitHub, and the runs already
 * open when a new version is pushed.
 */
class SharedNamesTests {

	@Test
	void aRunNeedsTheSystemsOfEveryRole() {
		assertThat(Role.CODER.brokerSystems()).containsExactly("github");
		assertThat(Role.DEPLOYER.brokerSystems()).containsExactly("github", "cloud-foundry");
		assertThat(Role.allBrokerSystems()).containsExactly("github", "cloud-foundry");
	}

	@Test
	void eachKindOfReviewHasItsOwnAgent() {
		assertThat(AgentNames.reviewer(ReviewKind.SECURITY)).isEqualTo("security-reviewer");
		assertThat(AgentNames.reviewer(ReviewKind.STANDARDS)).isEqualTo("standards-reviewer");
	}

	@Test
	void knowsARunsBranchByItsPrefix() {
		assertThat(RunBranch.of("run-1")).isEqualTo("sdlc/run-1");
		assertThat(RunBranch.isOne("sdlc/run-1")).isTrue();
		assertThat(RunBranch.isOne("main")).isFalse();
		assertThat(RunBranch.isOne(null)).isFalse();
	}

}
