package org.tanzu.sdlc.host.agents;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.permission.PermissionPolicy;

/**
 * The permissions of a run's pool once questions are answered in it: the role's own for
 * its agents' sessions, and reading only for every other one, which is a question's.
 *
 * <p>
 * A session counts as an agent's while it is open under the agent's name, and as a
 * question's otherwise. So a request that arrives late, from a fork already deleted, is
 * held to reading only too, and so is one from a session the host can't place.
 *
 * <p>
 * A question may load a skill, run a shell command that only reads the clone
 * ({@link ReadOnlyShell}), and call the Cloud Foundry tools named here. They are listed
 * because cloud-foundry-mcp doesn't annotate its tools: one it adds later is refused
 * until it is listed.
 */
final class QuestionPermissions implements PermissionPolicy {

	private static final Log logger = LogFactory.getLog(QuestionPermissions.class);

	/** How goose titles a call of the {@code cloud-foundry} server's tools. */
	private static final String CLOUD_FOUNDRY = "cloud-foundry: ";

	/** What goose puts between a tool and its argument in a title. */
	private static final String ARGUMENT = " \u00b7 ";

	/** The tools of cloud-foundry-mcp that change nothing. */
	static final Set<String> CLOUD_FOUNDRY_READS = Set.of("applicationsList", "applicationDetails", "applicationLogs",
			"buildpacksList", "serviceInstancesList", "serviceInstanceDetails", "serviceOfferingsList", "routesList",
			"listNetworkPolicies", "spacesList", "getSpaceQuota", "organizationsList", "organizationDetails");

	private final PermissionPolicy agents;

	private final ReadOnlyShell shell;

	private final Predicate<String> agentSession;

	/**
	 * @param agents the role's permissions
	 * @param shell what a question may run
	 * @param agentSession whether the session with an id is an agent's own
	 */
	QuestionPermissions(PermissionPolicy agents, ReadOnlyShell shell, Predicate<String> agentSession) {
		this.agents = agents;
		this.shell = shell;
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
		String title = (request.toolCall() != null) ? request.toolCall().title() : null;
		if (title != null && reads(title)) {
			return allowOnce(request.options());
		}
		AcpSchema.PermissionOption decision = this.shell.decide(request, toolName);
		if (decision == null || !AcpSchema.PermissionOptionKind.ALLOW_ONCE.equals(decision.kind())) {
			logger.info("Refused a question's tool call: " + title);
		}
		return decision;
	}

	/** Whether a call with this title loads a skill or reads from Cloud Foundry. */
	static boolean reads(String title) {
		if (title.startsWith(ReviewerAgent.LOAD_SKILL_TITLE)) {
			return true;
		}
		if (!title.startsWith(CLOUD_FOUNDRY)) {
			return false;
		}
		String call = title.substring(CLOUD_FOUNDRY.length());
		int argument = call.indexOf(ARGUMENT);
		return CLOUD_FOUNDRY_READS.contains((argument < 0) ? call : call.substring(0, argument));
	}

	private static AcpSchema.@Nullable PermissionOption allowOnce(
			@Nullable List<AcpSchema.PermissionOption> options) {
		return (options == null) ? null
				: options.stream()
					.filter(o -> AcpSchema.PermissionOptionKind.ALLOW_ONCE.equals(o.kind()))
					.findFirst()
					.orElse(null);
	}

}
