package org.tanzu.sdlc.host.agents;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.permission.PermissionPolicy;

/**
 * The reviewer's permissions: goose's shell may run a command that only reads the clone
 * ({@link ReadOnlyCommands}), once; every other request is refused.
 *
 * <p>
 * In {@code smart_approve}, goose asks the session's model whether a shell command is
 * read-only, and asks the host when the model says no or isn't sure. Refusing every
 * such request cost a reviewer a turn for each {@code git log} or {@code rg} it tried,
 * and it tried again: 9 of the 20 calls of one security review (run
 * {@code m0wdm5su6iwe}). The host now decides by the command itself.
 *
 * <p>
 * Each approval is {@code allow_once}, never {@code allow_always}: goose would record an
 * "always" in the run's {@code permission.yaml} and run every later shell command without
 * asking. A refusal is {@code reject_once} for the same reason, so that a command refused
 * doesn't refuse the next.
 */
final class ReadOnlyShell implements PermissionPolicy {

	private static final Log logger = LogFactory.getLog(ReadOnlyShell.class);

	/** goose's shell tool, as its permission request is titled: {@code shell · <command>}. */
	static final String SHELL = "shell";

	/** What goose's shell takes, and so all its request's input may hold. */
	private static final Set<String> SHELL_INPUT = Set.of("command", "timeout_secs");

	private final Path workspace;

	ReadOnlyShell(Path workspace) {
		this.workspace = workspace;
	}

	@Override
	public AcpSchema.@Nullable PermissionOption decide(@Nullable String toolName,
			List<AcpSchema.PermissionOption> options) {
		return refuse(options);
	}

	@Override
	public AcpSchema.@Nullable PermissionOption decide(AcpSchema.RequestPermissionRequest request,
			@Nullable String toolName) {
		List<AcpSchema.PermissionOption> options = (request.options() != null) ? request.options() : List.of();
		String command = shellCommand(request, toolName);
		if (command == null) {
			return refuse(options);
		}
		Optional<String> refusal = ReadOnlyCommands.refusal(command, this.workspace);
		if (refusal.isPresent()) {
			logger.debug("Refused the reviewer's shell command: " + refusal.get());
			return refuse(options);
		}
		return options.stream()
			.filter(o -> AcpSchema.PermissionOptionKind.ALLOW_ONCE.equals(o.kind()))
			.findFirst()
			.orElseGet(() -> refuse(options));
	}

	/** The command line of a request for goose's shell, or null for any other request. */
	static @Nullable String shellCommand(AcpSchema.RequestPermissionRequest request, @Nullable String toolName) {
		AcpSchema.ToolCallUpdate call = request.toolCall();
		boolean shell = toolName != null && (toolName.equals(SHELL) || toolName.startsWith(SHELL + " · "));
		if (!shell || call == null || !(call.rawInput() instanceof Map<?, ?> input)
				|| !SHELL_INPUT.containsAll(input.keySet())) {
			return null;
		}
		return (input.get("command") instanceof String command && !command.isBlank()) ? command : null;
	}

	/** {@code reject_once}, or null (cancelled) when the agent didn't offer it. */
	private static AcpSchema.@Nullable PermissionOption refuse(List<AcpSchema.PermissionOption> options) {
		return options.stream()
			.filter(o -> AcpSchema.PermissionOptionKind.REJECT_ONCE.equals(o.kind()))
			.findFirst()
			.orElse(null);
	}

}
