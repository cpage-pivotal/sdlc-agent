package org.tanzu.sdlc.pipeline;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.agents.RunAgents;
import org.tanzu.sdlc.contract.AgentAnswer;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.contract.AgentQuestion;
import org.tanzu.sdlc.contract.ChangeSummary;
import org.tanzu.sdlc.contract.DeployRequest;
import org.tanzu.sdlc.contract.DeployResult;
import org.tanzu.sdlc.contract.ImplementRequest;
import org.tanzu.sdlc.contract.ReviewReport;
import org.tanzu.sdlc.contract.ReviewRequest;
import org.tanzu.sdlc.contract.Role;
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

	/** What each host says it runs: goose, the reviewer denying every permission and with the standards. */
	public final Map<Role, AgentProfile> profiles = new ConcurrentHashMap<>(Map.of(Role.CODER,
			new AgentProfile("goose", "coder-model", null, AgentProfile.Permissions.APPROVE, List.of(), null, List.of()),
			Role.REVIEWER,
			new AgentProfile("goose", "reviewer-model", "smart_approve", AgentProfile.Permissions.DENY,
					List.of(STANDARDS.name()), null, List.of()),
			Role.DEPLOYER, new AgentProfile("goose", "coder-model", null, AgentProfile.Permissions.APPROVE,
					List.of("cf-dev-deploy"), null, List.of("cloud-foundry"))));

	public final List<@Nullable String> released = new CopyOnWriteArrayList<>();

	public final List<AgentQuestion> questions = new CopyOnWriteArrayList<>();

	public final List<String> stopped = new CopyOnWriteArrayList<>();

	/** How the hosts answer questions. */
	public volatile Function<AgentQuestion, AgentAnswer> answers = question -> new AgentAnswer(
			AgentAnswer.Outcome.ANSWERED, question.agent() + " says so");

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
	public AgentProfile profile(Role role) {
		return Objects.requireNonNull(this.profiles.get(role));
	}

	@Override
	public AgentAnswer ask(Role role, AgentQuestion question) {
		this.questions.add(question);
		return this.answers.apply(question);
	}

	@Override
	public void stopQuestion(Role role, String questionId) {
		this.stopped.add(questionId);
	}

	@Override
	public boolean release(@Nullable String repoName) {
		this.released.add(repoName);
		return true;
	}

}
