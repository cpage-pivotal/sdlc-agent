package org.tanzu.sdlc.host.agents;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class QuestionModeTests {

	@Test
	void addsAReadOnlyAgentToOpenCodesConfiguration() {
		String deployed = "{\"provider\":{\"acp\":{\"models\":{\"m\":{\"options\":{\"reasoningEffort\":\"low\"}}}}}}";

		JsonNode config = JsonMapper.shared().readTree(QuestionMode.openCodeConfig(deployed));

		assertThat(config.at("/provider/acp/models/m/options/reasoningEffort").asString()).isEqualTo("low");
		String mode = QuestionMode.of("opencode");
		assertThat(mode).startsWith("sdlc-question-");
		assertThat(config.at("/agent/" + mode + "/permission"))
			.hasToString("{\"*\":\"deny\",\"read\":\"allow\",\"glob\":\"allow\",\"grep\":\"allow\"}");
	}

	@Test
	void needsNoConfigurationToAddTo() {
		assertThat(JsonMapper.shared().readTree(QuestionMode.openCodeConfig(null)).path("agent").size()).isEqualTo(1);
		assertThat(JsonMapper.shared().readTree(QuestionMode.openCodeConfig(" ")).path("agent").size()).isEqualTo(1);
	}

	@Test
	void aRuntimeItDoesNotKnowHasNoSuchMode() {
		assertThat(QuestionMode.of("codex")).isNull();
	}

}
