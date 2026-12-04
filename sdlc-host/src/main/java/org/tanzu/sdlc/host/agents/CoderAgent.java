package org.tanzu.sdlc.host.agents;

import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.eclipse.jgit.lib.PersonIdent;
import org.tanzu.sdlc.contract.ChangeSummary;
import org.tanzu.sdlc.contract.ImplementRequest;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.host.agents.RunTurns.Turn;
import org.tanzu.sdlc.host.identity.RunUser;
import org.tanzu.sdlc.host.workspace.RunWorkspace;

import org.springframework.ai.agent.AbstractAgent;
import org.springframework.ai.agent.AbstractAgentBuilder;
import org.springframework.ai.agent.ExecutionContext;
import org.springframework.core.ParameterizedTypeReference;

/**
 * The coder: one goose turn on the run's branch, which the host then commits as the user
 * and pushes.
 *
 * <p>
 * Every turn of a run is a turn of the same ACP session, named after the run, so the
 * coder remembers the plan and its earlier work: a session that lives on is sent only the
 * feedback. One that is new (the first turn, or after the host lost the session) is sent
 * the plan as well, which is why every request carries it.
 */
public final class CoderAgent extends AbstractAgent<ImplementRequest, ChangeSummary> {

	/** The ACP agent's name, which names its session and its instructions. */
	public static final String AGENT = "coder";

	private static final String CO_AUTHOR = "Co-authored-by: sdlc-coder <sdlc-coder@users.noreply.github.com>";

	private final RunTurns turns;

	CoderAgent(RunTurns turns) {
		super(new Builder().name("sdlc-coder").description("Implements a plan on the run's branch"),
				ParameterizedTypeReference.forType(ImplementRequest.class),
				ParameterizedTypeReference.forType(ChangeSummary.class));
		this.turns = turns;
	}

	/** The run's branch. */
	public static String branch(String runId) {
		return "sdlc/" + runId;
	}

	@Override
	protected ChangeSummary execute(ImplementRequest request, ExecutionContext context) {
		Repo repo = request.plan().repo();
		try (Turn turn = this.turns.begin(context)) {
			String runId = turn.run().id();
			String branch = branch(runId);
			RunWorkspace workspace = turn.run().workspace();
			turn.run().repo(repo);
			workspace.openBranch(repo, branch, turn.git());
			CoderReport report = this.turns.ask(turn, context, AGENT, CoderReport.class,
					continuing -> prompt(request, branch, continuing));
			RunWorkspace.Commit commit = workspace.commitAndPush(repo, branch,
					message(report, request.plan(), runId), author(turn.user()), turn.git());
			return new ChangeSummary(branch, commit.headSha(), commit.files(), report.summary());
		}
	}

	/**
	 * The plan, unless the session has heard it; then the feedback.
	 */
	static String prompt(ImplementRequest request, String branch, boolean continuing) {
		if (continuing && request.feedback() != null) {
			return Feedback.render(request.feedback()) + "\nAddress all of it, then answer as before.";
		}
		Plan plan = request.plan();
		StringBuilder text = new StringBuilder();
		text.append("# ").append(plan.title()).append("\n\n");
		text.append("Repository: ").append(plan.repo().fullName()).append(", on branch `").append(branch)
			.append("` (from `").append(plan.repo().baseBranch()).append("`), checked out in your working directory.\n");
		if (plan.issueUrl() != null) {
			text.append("Issue: ").append(plan.issueUrl()).append("\n");
		}
		text.append("\n").append(plan.summary().strip()).append("\n");
		if (!plan.steps().isEmpty()) {
			text.append("\n## Steps\n\n");
			text.append(IntStream.range(0, plan.steps().size())
				.mapToObj(i -> (i + 1) + ". " + plan.steps().get(i))
				.collect(Collectors.joining("\n")));
			text.append("\n");
		}
		if (request.feedback() != null) {
			text.append("\nAn earlier attempt was reviewed. Its commits are on the branch already.\n\n");
			text.append(Feedback.render(request.feedback()));
		}
		return text.toString();
	}

	/**
	 * The coder's message, or the plan's title, with the co-author and the run.
	 */
	static String message(CoderReport report, Plan plan, String runId) {
		String message = (report.commitMessage() != null && !report.commitMessage().isBlank())
				? report.commitMessage().strip() : plan.title();
		return message + "\n\n" + CO_AUTHOR + "\nSdlc-Run: " + runId + "\n";
	}

	private static PersonIdent author(RunUser user) {
		return new PersonIdent(user.displayName(), user.email());
	}

	static final class Builder extends AbstractAgentBuilder<Builder> {

	}

}
