package org.tanzu.sdlc.host.agents;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import com.agentclientprotocol.sdk.spec.AcpSchema.PermissionOptionKind;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springaicommunity.acp.harness.permission.PermissionPolicy;

import static org.assertj.core.api.Assertions.assertThat;

class QuestionPermissionsTests {

	private static final List<AcpSchema.PermissionOption> OPTIONS = List.of(
			new AcpSchema.PermissionOption("always", "Always", PermissionOptionKind.ALLOW_ALWAYS),
			new AcpSchema.PermissionOption("allow", "Allow", PermissionOptionKind.ALLOW_ONCE),
			new AcpSchema.PermissionOption("reject", "Reject", PermissionOptionKind.REJECT_ONCE));

	@TempDir
	Path workspace;

	@Test
	void leavesTheAgentsOwnSessionToItsRole() {
		assertThat(decide("deployer-session", "cloud-foundry: deleteApplication", Map.of()))
			.isEqualTo(PermissionOptionKind.ALLOW_ONCE);
	}

	@ParameterizedTest
	@ValueSource(strings = { "cloud-foundry: applicationsList", "cloud-foundry: applicationDetails \u00b7 dev-shop",
			"cloud-foundry: getSpaceQuota", "load skill \u00b7 org-standards" })
	void letsAQuestionRead(String title) {
		assertThat(decide("fork", title, Map.of())).isEqualTo(PermissionOptionKind.ALLOW_ONCE);
	}

	@ParameterizedTest
	@ValueSource(strings = { "cloud-foundry: pushApplicationFromSource", "cloud-foundry: scaleApplication \u00b7 dev-shop",
			"cloud-foundry: applicationsListAndDelete", "cloud-foundry: aToolAddedLater", "applicationsList",
			"other: applicationsList", "write \u00b7 cloud-foundry: applicationsList", "edit \u00b7 App.java", "delegate",
			"extensionmanager: manage extensions" })
	void refusesAQuestionEverythingElse(String title) {
		assertThat(decide("fork", title, Map.of())).isEqualTo(PermissionOptionKind.REJECT_ONCE);
	}

	@Test
	void letsAQuestionsShellOnlyRead() {
		assertThat(decide("fork", "shell \u00b7 git show HEAD:App.java", Map.of("command", "git show HEAD:App.java")))
			.isEqualTo(PermissionOptionKind.ALLOW_ONCE);
		assertThat(decide("fork", "shell \u00b7 rm App.java", Map.of("command", "rm App.java")))
			.isEqualTo(PermissionOptionKind.REJECT_ONCE);
	}

	@Test
	void refusesARequestItCannotPlace() {
		AcpSchema.PermissionOption decision = permissions().decide("shell", OPTIONS);
		assertThat((decision != null) ? decision.kind() : null).isEqualTo(PermissionOptionKind.REJECT_ONCE);
	}

	/** The tools of cloud-foundry-mcp, by whether they change anything (2026-12-26). */
	@Test
	void listsNoToolThatChangesSomething() {
		assertThat(GooseQuestionPermissions.CLOUD_FOUNDRY_READS).hasSize(13)
			.doesNotContain("pushApplicationFromSource", "cloneApp", "scaleApplication", "startApplication",
					"stopApplication", "restartApplication", "deleteApplication", "bindServiceInstance",
					"unbindServiceInstance", "deleteServiceInstance", "createRoute", "deleteRoute",
					"deleteOrphanedRoutes", "mapRoute", "unmapRoute", "createSpace", "deleteSpace", "renameSpace",
					"addNetworkPolicy", "removeNetworkPolicy");
	}

	private @Nullable PermissionOptionKind decide(String session, String title, Map<String, Object> input) {
		AcpSchema.ToolCallUpdate call = new AcpSchema.ToolCallUpdate("call", title, null, null, null, null, null, input,
				null, null);
		AcpSchema.PermissionOption decision = permissions()
			.decide(new AcpSchema.RequestPermissionRequest(session, call, OPTIONS), title);
		return (decision != null) ? decision.kind() : null;
	}

	private QuestionPermissions permissions() {
		return new QuestionPermissions(PermissionPolicy.autoApprove(),
				new GooseAgentRuntime().questionPermissions(this.workspace), "deployer-session"::equals);
	}

}
