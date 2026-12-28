package org.tanzu.sdlc.host.deploy;

import java.net.URI;

import org.tanzu.sdlc.contract.AgentNames;
import org.tanzu.sdlc.contract.DeployRequest;
import org.tanzu.sdlc.contract.DeployResult;
import org.tanzu.sdlc.contract.Role;
import org.tanzu.sdlc.host.agents.RunTurns;
import org.tanzu.sdlc.host.agents.RunTurns.Turn;
import org.tanzu.sdlc.host.deploy.ArtifactBuilder.Artifact;
import org.tanzu.sdlc.host.deploy.ArtifactBuilder.BuildFailedException;
import org.tanzu.sdlc.host.toolchain.RunEnvironment;
import org.tanzu.sdlc.host.workspace.RunWorkspace;

import org.springframework.ai.agent.AbstractAgent;
import org.springframework.ai.agent.AbstractAgentBuilder;
import org.springframework.ai.agent.ExecutionContext;
import org.springframework.core.ParameterizedTypeReference;

/**
 * The deployer: the host checks out the commit and builds it, then one goose turn decides
 * whether the repository is a deployable app and, if it is, pushes the build through
 * cloud-foundry-mcp as the user, from a one-time URL on this host.
 *
 * <p>
 * A repository that isn't deployable, or whose build fails, is a result with a reason,
 * not a failure: the approver still reviews the change.
 */
final class DeployerAgent extends AbstractAgent<DeployRequest, DeployResult> {

	private static final int MAX_OUTPUT = 4_000;

	private final RunTurns turns;

	private final ArtifactBuilder builder;

	private final BitsTokens tokens;

	private final DeployProperties properties;

	DeployerAgent(RunTurns turns, ArtifactBuilder builder, BitsTokens tokens, DeployProperties properties) {
		super(new Builder().name(Role.DEPLOYER.appName()).description("Deploys a commit of the run's branch as a dev app"),
				ParameterizedTypeReference.forType(DeployRequest.class),
				ParameterizedTypeReference.forType(DeployResult.class));
		this.turns = turns;
		this.builder = builder;
		this.tokens = tokens;
		this.properties = properties;
	}

	@Override
	protected DeployResult execute(DeployRequest request, ExecutionContext context) {
		try (Turn turn = this.turns.begin(context)) {
			String appName = DevApps.name(this.properties.appNamePrefix(), request.repo().name(), turn.run().id());
			RunWorkspace workspace = turn.run().workspace();
			turn.run().repo(request.repo());
			workspace.checkout(request.repo(), request.headSha(), turn.git());
			RunEnvironment environment = this.turns.environment(turn);
			Artifact artifact;
			try {
				artifact = this.builder.build(workspace.repository(), workspace.artifacts(), environment);
			}
			catch (BuildFailedException ex) {
				return DeployResult.skipped(appName, "The build failed: " + ex.getMessage() + "."
						+ (ex.output().isBlank() ? "" : "\n\n" + tail(ex.output())));
			}
			String token = this.tokens.issue(artifact.file(), this.properties.bitsTtl(),
					this.properties.bitsFetches());
			try {
				URI bits = this.properties.bitsBaseUrl().resolve("/bits/" + token);
				DeployerReport report = this.turns.ask(turn, context, AgentNames.DEPLOYER, DeployerReport.class,
						continuing -> prompt(request, appName, artifact, bits));
				return new DeployResult(report.deployed(), appName, report.deployed() ? report.url() : null,
						report.reason());
			}
			finally {
				this.tokens.revoke(token);
			}
		}
	}

	static String prompt(DeployRequest request, String appName, Artifact artifact, URI bits) {
		return """
				Deploy commit %s of %s as a dev app, for the approver to try, if it is a deployable app.

				The host built %s. cloud-foundry-mcp fetches it for each push from:
				%s
				Don't fetch that URL yourself: it works only for a few pushes.

				If the repository is an application that serves HTTP and a buildpack can run it, call the \
				cloud-foundry tool `pushApplicationFromSource` with `applicationName` %s and `sourceUrl` \
				the URL above, `freshRoute` true, the buildpacks you chose from `buildpacksList`, and the \
				memory, disk and environment the app needs. Report the URL the push returns: a redeploy \
				moves the app to a new hostname. Read the app's logs if it fails to stage or start, and say \
				why.

				If it isn't deployable (a library, a command-line tool, a service that needs what a dev \
				space doesn't have), don't push it: say why.
				""".formatted(request.headSha(), request.repo().fullName(), artifact.description(), bits, appName);
	}

	private static String tail(String output) {
		return (output.length() <= MAX_OUTPUT) ? output : output.substring(output.length() - MAX_OUTPUT);
	}

	static final class Builder extends AbstractAgentBuilder<Builder> {

	}

}
