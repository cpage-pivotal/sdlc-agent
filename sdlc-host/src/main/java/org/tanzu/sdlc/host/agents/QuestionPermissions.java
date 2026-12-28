package org.tanzu.sdlc.host.agents;

import java.util.List;
import java.util.function.Predicate;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.permission.PermissionPolicy;

/**
 * The permissions of a run's pool once questions are answered in it: the role's own for
 * its agents' sessions, and the runtime's for a question
 * ({@link AgentRuntime#questionPermissions}), which only read, for every other one.
 *
 * <p>
 * A session counts as an agent's while it is open under the agent's name, and as a
 * question's otherwise. So a request that arrives late, from a fork already deleted, is
 * held to reading only too, and so is one from a session the host can't place.
 */
final class QuestionPermissions implements PermissionPolicy {

	private static final Log logger = LogFactory.getLog(QuestionPermissions.class);

	private final PermissionPolicy agents;

	private final PermissionPolicy questions;

	private final Predicate<String> agentSession;

	/**
	 * @param agents the role's permissions
	 * @param questions a question's permissions
	 * @param agentSession whether the session with an id is an agent's own
	 */
	QuestionPermissions(PermissionPolicy agents, PermissionPolicy questions, Predicate<String> agentSession) {
		this.agents = agents;
		this.questions = questions;
		this.agentSession = agentSession;
	}

	@Override
	public AcpSchema.@Nullable PermissionOption decide(@Nullable String toolName,
			List<AcpSchema.PermissionOption> options) {
		// Without the request there is no telling whose it is
		return PermissionPolicy.deny().decide(toolName, options);
	}

	@Override
	public AcpSchema.@Nullable PermissionOption decide(AcpSchema.RequestPermissionRequest request,
			@Nullable String toolName) {
		if (request.sessionId() != null && this.agentSession.test(request.sessionId())) {
			return this.agents.decide(request, toolName);
		}
		AcpSchema.PermissionOption decision = this.questions.decide(request, toolName);
		if (decision == null || !AcpSchema.PermissionOptionKind.ALLOW_ONCE.equals(decision.kind())) {
			String title = (request.toolCall() != null) ? request.toolCall().title() : null;
			logger.info("Refused a question's tool call: " + title);
		}
		return decision;
	}

}
