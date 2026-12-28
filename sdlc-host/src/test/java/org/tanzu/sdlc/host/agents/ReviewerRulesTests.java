package org.tanzu.sdlc.host.agents;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.junit.jupiter.api.Test;
import org.springaicommunity.acp.harness.agent.AcpHarnessAgentEvent;
import org.springaicommunity.acp.harness.event.AcpHarnessEvent;
import org.tanzu.agent.a2a.failure.TaskFailedException;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.host.run.ToolCallLog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A review stands only if its reviewer's session loaded the review's skill, as the
 * session's tool calls show it.
 */
class ReviewerRulesTests {

	private final ToolCallLog toolCalls = new ToolCallLog();

	@Test
	void passesAReviewWhoseSkillLoaded() {
		started("1", "load skill · org-standards", AcpSchema.ToolCallStatus.PENDING);
		updated("1", AcpSchema.ToolCallStatus.COMPLETED);

		assertThatNoException().isThrownBy(() -> requireRules(ReviewKind.STANDARDS));
	}

	@Test
	void failsAReviewWhoseSkillLoadWasRefused() {
		// What goose reports when the host refuses the load it asked permission for
		started("1", "load skill · org-standards", AcpSchema.ToolCallStatus.PENDING);
		updated("1", AcpSchema.ToolCallStatus.FAILED);

		assertThatThrownBy(() -> requireRules(ReviewKind.STANDARDS))
			.isInstanceOfSatisfying(TaskFailedException.class, ex -> {
				assertThat(ex.reason().code()).isEqualTo(ReviewerAgent.RULES_NOT_LOADED);
				assertThat(ex.reason().message()).contains("standards reviewer", "org-standards");
			});
	}

	@Test
	void failsAReviewThatLoadedOnlyAnotherReviewsSkill() {
		started("1", "load skill · org-standards", AcpSchema.ToolCallStatus.COMPLETED);
		started("2", "load skill · org-standards/references/java-spring.md", AcpSchema.ToolCallStatus.COMPLETED);

		assertThatThrownBy(() -> requireRules(ReviewKind.SECURITY))
			.isInstanceOf(TaskFailedException.class);
	}

	@Test
	void failsAReviewWhoseSessionStartedAgain() {
		started("1", "load skill · security-review", AcpSchema.ToolCallStatus.COMPLETED);
		this.toolCalls.clear();

		assertThatThrownBy(() -> requireRules(ReviewKind.SECURITY))
			.isInstanceOf(TaskFailedException.class);
	}

	private void requireRules(ReviewKind kind) {
		String title = new GooseAgentRuntime().skillLoadTitle(ReviewerAgent.skill(kind));
		ReviewerAgent.requireRules(kind, this.toolCalls.completed(title));
	}

	private void started(String id, String title, AcpSchema.ToolCallStatus status) {
		publish(new AcpHarnessEvent.ToolCallStarted(id, title, AcpSchema.ToolKind.OTHER, status));
	}

	private void updated(String id, AcpSchema.ToolCallStatus status) {
		publish(new AcpHarnessEvent.ToolCallUpdated(id, status, null));
	}

	private void publish(AcpHarnessEvent event) {
		this.toolCalls.listener().onEvent(new AcpHarnessAgentEvent("security-reviewer", "goose", event));
	}

}
