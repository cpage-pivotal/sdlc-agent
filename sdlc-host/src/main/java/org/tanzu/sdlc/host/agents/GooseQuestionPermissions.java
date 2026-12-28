package org.tanzu.sdlc.host.agents;

import java.util.List;
import java.util.Set;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.permission.PermissionPolicy;
import org.tanzu.sdlc.contract.BrokerSystems;

/**
 * What a question's fork may do on goose: load a skill, run a shell command that only
 * reads the clone ({@link ReadOnlyShell}), and call the Cloud Foundry tools named here.
 * They are listed because cloud-foundry-mcp doesn't annotate its tools: one it adds later
 * is refused until it is listed.
 */
final class GooseQuestionPermissions implements PermissionPolicy {

	/** The MCP server a question may read from. */
	static final String CLOUD_FOUNDRY = BrokerSystems.CLOUD_FOUNDRY;

	/** The tools of cloud-foundry-mcp that change nothing. */
	static final Set<String> CLOUD_FOUNDRY_READS = Set.of("applicationsList", "applicationDetails", "applicationLogs",
			"buildpacksList", "serviceInstancesList", "serviceInstanceDetails", "serviceOfferingsList", "routesList",
			"listNetworkPolicies", "spacesList", "getSpaceQuota", "organizationsList", "organizationDetails");

	private final ReadOnlyShell shell;

	GooseQuestionPermissions(ReadOnlyShell shell) {
		this.shell = shell;
	}

	@Override
	public AcpSchema.@Nullable PermissionOption decide(@Nullable String toolName,
			List<AcpSchema.PermissionOption> options) {
		return this.shell.decide(toolName, options);
	}

	@Override
	public AcpSchema.@Nullable PermissionOption decide(AcpSchema.RequestPermissionRequest request,
			@Nullable String toolName) {
		String title = (request.toolCall() != null) ? request.toolCall().title() : null;
		if (title != null && reads(title)) {
			return allowOnce(request.options());
		}
		return this.shell.decide(request, toolName);
	}

	/** Whether a call with this title loads a skill or reads from Cloud Foundry. */
	private static boolean reads(String title) {
		if (GooseTitles.isSkillLoad(title)) {
			return true;
		}
		String tool = GooseTitles.toolOf(CLOUD_FOUNDRY, title);
		return tool != null && CLOUD_FOUNDRY_READS.contains(tool);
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
