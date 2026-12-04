package org.tanzu.sdlc.host.agents;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.tanzu.sdlc.contract.Finding;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.ReviewReport;
import org.tanzu.sdlc.contract.ReviewRequest;
import org.tanzu.sdlc.host.agents.RunTurns.Turn;
import org.tanzu.sdlc.host.workspace.RunWorkspace;

import org.springframework.ai.agent.AbstractAgent;
import org.springframework.ai.agent.AbstractAgentBuilder;
import org.springframework.ai.agent.ExecutionContext;
import org.springframework.core.ParameterizedTypeReference;

/**
 * A reviewer: one codex turn, in plan mode with every permission denied, on a commit of
 * the run's branch. The request's kind picks the reviewer, each its own agent with its
 * own session: the security and the style reviews of a commit run at once, as two tasks
 * of the run, on one clone.
 *
 * <p>
 * The host gives the reviewer the diff against the base branch, so it needs no shell to
 * see the change; it reads the rest of the clone with its own tools.
 */
public final class ReviewerAgent extends AbstractAgent<ReviewRequest, ReviewReport> {

	/** The longest diff sent; the reviewer reads the files of a longer one itself. */
	static final int MAX_DIFF = 120_000;

	private final RunTurns turns;

	ReviewerAgent(RunTurns turns) {
		super(new Builder().name("sdlc-reviewer").description("Reviews a commit of the run's branch"),
				ParameterizedTypeReference.forType(ReviewRequest.class),
				ParameterizedTypeReference.forType(ReviewReport.class));
		this.turns = turns;
	}

	/** The ACP agent reviewing for the given kind, e.g. {@code security-reviewer}. */
	public static String agent(ReviewKind kind) {
		return kind.name().toLowerCase(Locale.ROOT) + "-reviewer";
	}

	@Override
	protected ReviewReport execute(ReviewRequest request, ExecutionContext context) {
		try (Turn turn = this.turns.begin(context)) {
			RunWorkspace workspace = turn.run().workspace();
			turn.run().repo(request.repo());
			workspace.checkout(request.repo(), request.headSha(), turn.git());
			String diff = workspace.diff(request.repo().baseBranch(), MAX_DIFF);
			ReviewerReport report = this.turns.ask(turn, context, agent(request.kind()), ReviewerReport.class,
					continuing -> prompt(request, diff, continuing));
			List<Finding> findings = Objects.requireNonNullElse(report.findings(), List.<ReviewerReport.Problem>of())
				.stream()
				.map(p -> new Finding(request.kind(), p.severity(), p.file(), p.line(), p.title(),
						Objects.requireNonNullElse(p.detail(), "")))
				.toList();
			return new ReviewReport(request.kind(), request.headSha(), findings, report.summary());
		}
	}

	static String prompt(ReviewRequest request, String diff, boolean continuing) {
		StringBuilder text = new StringBuilder();
		if (continuing) {
			text.append("The coder changed the branch after your last review. Review commit ")
				.append(request.headSha())
				.append(" again, now checked out. Report what is still wrong or newly wrong; ")
				.append("leave out what was fixed.\n\n");
		}
		else {
			text.append("Review commit ").append(request.headSha()).append(" of ").append(request.repo().fullName())
				.append(", checked out in your working directory.\n\n");
			text.append("## What the change is for\n\n").append(request.plan().title()).append("\n\n")
				.append(request.plan().summary().strip()).append("\n\n");
		}
		if (!request.changeSummary().isBlank()) {
			text.append("## What the coder says it did\n\n").append(request.changeSummary().strip()).append("\n\n");
		}
		text.append("## The change against `").append(request.repo().baseBranch()).append("`\n\n");
		text.append(diff.isBlank() ? "(No changes.)\n" : "```diff\n" + diff + "\n```\n");
		return text.toString();
	}

	static final class Builder extends AbstractAgentBuilder<Builder> {

	}

}
