package org.tanzu.sdlc.host.agents;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOptionKind;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class OpenCodeAgentRuntimeTests {

	private final OpenCodeAgentRuntime runtime = new OpenCodeAgentRuntime();

	@Test
	void addsAReadOnlyAgentToTheConfigurationItWasDeployedWith() {
		String deployed = "{\"provider\":{\"acp\":{\"models\":{\"m\":{\"options\":{\"reasoningEffort\":\"low\"}}}}}}";

		Map<String, String> env = this.runtime.environment(Map.of("OPENCODE_CONFIG_CONTENT", deployed),
				Path.of("home"), true);

		assertThat(env).containsOnlyKeys("OPENCODE_CONFIG_CONTENT");
		JsonNode config = JsonMapper.shared().readTree(env.get("OPENCODE_CONFIG_CONTENT"));
		assertThat(config.at("/provider/acp/models/m/options/reasoningEffort").asString()).isEqualTo("low");
		String mode = this.runtime.questionMode();
		assertThat(mode).startsWith("sdlc-question-");
		assertThat(config.at("/agent/" + mode + "/permission"))
			.hasToString("{\"*\":\"deny\",\"read\":\"allow\",\"glob\":\"allow\",\"grep\":\"allow\"}");
	}

	@Test
	void needsNoConfigurationToAddTo() {
		assertThat(JsonMapper.shared().readTree(this.runtime.withQuestionAgent(null)).path("agent").size())
			.isEqualTo(1);
		assertThat(JsonMapper.shared().readTree(this.runtime.withQuestionAgent(" ")).path("agent").size())
			.isEqualTo(1);
	}

	@Test
	void grantsAQuestionNothingItAsksFor() {
		AcpSchema.PermissionOption decision = this.runtime.questionPermissions(Path.of("clone"))
			.decide("read", List.of(new AcpSchema.PermissionOption("allow", "Allow", PermissionOptionKind.ALLOW_ONCE),
					new AcpSchema.PermissionOption("reject", "Reject", PermissionOptionKind.REJECT_ONCE)));

		assertThat(decision).extracting(AcpSchema.PermissionOption::kind).isEqualTo(PermissionOptionKind.REJECT_ONCE);
	}

	@Test
	void tellsAQuestionItsThreeTools() {
		assertThat(this.runtime.questionTools(List.of("cloud-foundry")))
			.isEqualTo("You have three tools here: read, glob and grep.");
	}

	/** So a review on it fails, rather than pass without its rules. */
	@Test
	void cannotTellThatASkillWasLoaded() {
		assertThat(this.runtime.skillLoadTitle("org-standards")).isNull();
	}

}
