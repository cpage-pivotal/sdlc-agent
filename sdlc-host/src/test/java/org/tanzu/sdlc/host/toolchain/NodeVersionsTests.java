package org.tanzu.sdlc.host.toolchain;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.tanzu.sdlc.host.toolchain.ToolchainSource.NodeRelease;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class NodeVersionsTests {

	// As nodejs.org lists them: newest first
	private final List<NodeRelease> releases = List.of(new NodeRelease("v25.2.0", null),
			new NodeRelease("v24.11.1", "Krypton"), new NodeRelease("v24.10.0", null),
			new NodeRelease("v22.21.0", "Jod"), new NodeRelease("v22.12.0", "Jod"),
			new NodeRelease("v20.19.5", "Iron"), new NodeRelease("v20.11.0", "Iron"), new NodeRelease("v18.20.8", "Hydrogen"));

	@Test
	void picksTheNewestLtsByDefault() {
		assertThat(resolve(null)).isEqualTo("v24.11.1");
		assertThat(resolve("lts/*")).isEqualTo("v24.11.1");
		assertThat(resolve("lts/iron")).isEqualTo("v20.19.5");
	}

	@Test
	void picksTheNewestForTheLatestAliases() {
		assertThat(resolve("node")).isEqualTo("v25.2.0");
	}

	@Test
	void matchesVersionsAndXRanges() {
		assertThat(resolve("20")).isEqualTo("v20.19.5");
		assertThat(resolve("v20.11.0")).isEqualTo("v20.11.0");
		assertThat(resolve("22.12")).isEqualTo("v22.12.0");
		assertThat(resolve("20.x")).isEqualTo("v20.19.5");
	}

	@Test
	void matchesNpmRangesPreferringLts() {
		assertThat(resolve(">=18")).isEqualTo("v24.11.1");
		assertThat(resolve(">=18 <23")).isEqualTo("v22.21.0");
		assertThat(resolve("^20.5")).isEqualTo("v20.19.5");
		assertThat(resolve("~22.12.0")).isEqualTo("v22.12.0");
		assertThat(resolve("^18 || ^20")).isEqualTo("v20.19.5");
		assertThat(resolve(">= 20 < 21")).isEqualTo("v20.19.5");
		assertThat(resolve("^25")).isEqualTo("v25.2.0");
	}

	@Test
	void refusesWhatNoReleaseMatches() {
		assertThatIllegalArgumentException().isThrownBy(() -> resolve("^30"));
	}

	private String resolve(String spec) {
		return NodeVersions.resolve(spec, this.releases);
	}

}
