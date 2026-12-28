package org.tanzu.sdlc.pipeline;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class PipelineOutcomeTests {

	@Test
	void isReadFromACheckpointWithoutItsRound() {
		PipelineOutcome outcome = JsonMapper.builder().build().readValue("""
				{"result": "REJECTED", "branch": "sdlc/x", "headSha": "sha1",
				 "repo": {"fullName": "acme/demo", "cloneUrl": "https://github.com/acme/demo.git", "baseBranch": "main"}}
				""", PipelineOutcome.class);

		assertThat(outcome.iteration()).isZero();
		assertThat(outcome.headSha()).isEqualTo("sha1");
	}

}
