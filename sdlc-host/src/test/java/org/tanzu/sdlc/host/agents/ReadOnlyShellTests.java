package org.tanzu.sdlc.host.agents;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The reviewer's permissions: goose's shell runs a read-only command once; every other
 * request is refused once.
 */
class ReadOnlyShellTests {

	/** What goose offers with every request. */
	static final List<AcpSchema.PermissionOption> GOOSE_OPTIONS = List.of(
			new AcpSchema.PermissionOption("allow_always", "allow_always", AcpSchema.PermissionOptionKind.ALLOW_ALWAYS),
			new AcpSchema.PermissionOption("allow_once", "allow_once", AcpSchema.PermissionOptionKind.ALLOW_ONCE),
			new AcpSchema.PermissionOption("reject_once", "reject_once", AcpSchema.PermissionOptionKind.REJECT_ONCE),
			new AcpSchema.PermissionOption("reject_always", "reject_always",
					AcpSchema.PermissionOptionKind.REJECT_ALWAYS));

	@TempDir
	Path clone;

	@Test
	void aReadOnlyCommandRunsOnceNeverAlways() {
		assertThat(decide("shell · git log --oneline -3", Map.of("command", "git log --oneline -3 && git status")))
			.isEqualTo(AcpSchema.PermissionOptionKind.ALLOW_ONCE);
		assertThat(decide("shell · rg -n foo", Map.of("command", "rg -n foo", "timeout_secs", 30)))
			.isEqualTo(AcpSchema.PermissionOptionKind.ALLOW_ONCE);
	}

	@Test
	void theShellIsKnownByItsNameAsWellAsByItsTitle() {
		assertThat(decide("shell · ls", "shell", Map.of("command", "ls")))
			.isEqualTo(AcpSchema.PermissionOptionKind.ALLOW_ONCE);
		assertThat(decide("shell · rm -rf src", "shell", Map.of("command", "rm -rf src")))
			.isEqualTo(AcpSchema.PermissionOptionKind.REJECT_ONCE);
		assertThat(decide("shell · ls", "write", Map.of("command", "ls")))
			.isEqualTo(AcpSchema.PermissionOptionKind.REJECT_ONCE);
	}

	@Test
	void anyOtherCommandIsRefusedOnceSoTheNextIsStillAsked() {
		assertThat(decide("shell · rm -rf src", Map.of("command", "rm -rf src")))
			.isEqualTo(AcpSchema.PermissionOptionKind.REJECT_ONCE);
	}

	@Test
	void anyOtherToolIsRefused() {
		assertThat(decide("write · src/App.java", Map.of("path", "src/App.java", "content", "x")))
			.isEqualTo(AcpSchema.PermissionOptionKind.REJECT_ONCE);
		assertThat(decide("org-standards", Map.of("command", "ls")))
			.isEqualTo(AcpSchema.PermissionOptionKind.REJECT_ONCE);
	}

	@Test
	void aShellRequestCarryingMoreThanACommandIsRefused() {
		assertThat(decide("shell · ls", Map.of("command", "ls", "env", Map.of("PATH", "."))))
			.isEqualTo(AcpSchema.PermissionOptionKind.REJECT_ONCE);
	}

	@Test
	void aDecisionByToolNameAloneIsARefusal() {
		AcpSchema.PermissionOption decision = new ReadOnlyShell(this.clone).decide("shell", GOOSE_OPTIONS);

		assertThat(decision).isNotNull().extracting(AcpSchema.PermissionOption::kind)
			.isEqualTo(AcpSchema.PermissionOptionKind.REJECT_ONCE);
	}

	/** A subagent's request, which goose's runtime can name only by its title. */
	private AcpSchema.PermissionOptionKind decide(String title, Map<String, Object> input) {
		return decide(title, title, input);
	}

	private AcpSchema.PermissionOptionKind decide(String title, String toolName, Map<String, Object> input) {
		AcpSchema.ToolCallUpdate call = new AcpSchema.ToolCallUpdate("call-1", title, null, null,
				AcpSchema.ToolCallStatus.PENDING, null, null, input, null, null);
		AcpSchema.RequestPermissionRequest request = new AcpSchema.RequestPermissionRequest("session-1", call,
				GOOSE_OPTIONS);
		AcpSchema.PermissionOption decision = new ReadOnlyShell(this.clone).decide(request, toolName);
		return (decision != null) ? decision.kind() : null;
	}

}
