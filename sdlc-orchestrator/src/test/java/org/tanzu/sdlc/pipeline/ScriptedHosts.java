package org.tanzu.sdlc.pipeline;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.agents.RunAgents;
import org.tanzu.sdlc.contract.ChangeSummary;
import org.tanzu.sdlc.contract.DeployRequest;
import org.tanzu.sdlc.contract.DeployResult;
import org.tanzu.sdlc.contract.ImplementRequest;
import org.tanzu.sdlc.contract.ReviewReport;
import org.tanzu.sdlc.contract.ReviewRequest;
import org.tanzu.sdlc.contract.SkillVersion;

import org.springframework.ai.agent.Agent;

/**
 * The three hosts of a run, in process: by default the coder pushes commit
 * {@code sha<n>} on its n-th turn, the reviewers find nothing, and the deployer deploys.
 */
public final class ScriptedHosts implements RunAgents {

	public static final SkillVersion STANDARDS = new SkillVersion("org-standards", "8ae7aaf85bd1f00d");

	public final AtomicInteger turns = new AtomicInteger();

	public final Scripted<ImplementRequest, ChangeSummary> coder;

	public final Scripted<ReviewRequest, ReviewReport> reviewer = new Scripted<>("sdlc-reviewer", ReviewRequest.class,
			ReviewReport.class, (request, context) -> clean(request));

	public final Scripted<DeployRequest, DeployResult> deployer = new Scripted<>("sdlc-deployer", DeployRequest.class,
			DeployResult.class, (request, context) -> new DeployResult(true, "dev-demo-run",
					"https://dev-demo-run.apps.example.com", "Deployed " + request.headSha()));

	public final List<@Nullable String> released = new CopyOnWriteArrayList<>();

	public ScriptedHosts(String runId) {
		this.coder = new Scripted<>("sdlc-coder", ImplementRequest.class, ChangeSummary.class,
				(request, context) -> new ChangeSummary("sdlc/" + runId, "sha" + this.turns.incrementAndGet(),
						List.of("src/main/java/App.java"), "Added the endpoint"));
	}

	public static ReviewReport clean(ReviewRequest request) {
		return new ReviewReport(request.kind(), request.headSha(), List.of(), "Looks fine", List.of(STANDARDS));
	}

	@Override
	public Agent<ImplementRequest, ChangeSummary> coder() {
		return this.coder;
	}

	@Override
	public Agent<ReviewRequest, ReviewReport> reviewer() {
		return this.reviewer;
	}

	@Override
	public Agent<DeployRequest, DeployResult> deployer() {
		return this.deployer;
	}

	@Override
	public boolean release(@Nullable String repoName) {
		this.released.add(repoName);
		return true;
	}

}
