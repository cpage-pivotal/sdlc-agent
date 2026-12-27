package org.tanzu.sdlc.host.agents;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import org.tanzu.agent.a2a.failure.TaskFailedException;
import org.tanzu.sdlc.contract.Finding;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.ReviewReport;
import org.tanzu.sdlc.contract.ReviewRequest;
import org.tanzu.sdlc.host.agents.RunTurns.Turn;
import org.tanzu.sdlc.host.run.ToolCallLog;
import org.tanzu.sdlc.host.workspace.RunWorkspace;
import org.tanzu.sdlc.host.workspace.RunWorkspace.Diff;
import org.tanzu.sdlc.host.workspace.RunWorkspace.FileChange;

import org.springframework.ai.agent.AbstractAgent;
import org.springframework.ai.agent.AbstractAgentBuilder;
import org.springframework.ai.agent.ExecutionContext;
import org.springframework.core.ParameterizedTypeReference;

/**
 * A reviewer: one goose turn, in smart_approve with only read-only shell commands granted
 * ({@link ReadOnlyShell}), on a commit of
 * the run's branch. The request's kind picks the reviewer, each its own agent with its
 * own session: the security and the standards reviews of a commit run at once, as two
 * tasks of the run, on one clone. Both apply the organization's skills, and the report
 * says which commit of them it applied.
 *
 * <p>
 * The host gives the reviewer the diff, so it needs no shell to see the change; it reads
 * the rest of the clone with its own tools and read-only commands. A new session gets the whole change against
 * the base branch. A session that reviewed an earlier commit of the branch gets only the
 * commits since, and the list of the files the whole change touches: it has the earlier
 * diff in its history already. A patch longer than {@link #MAX_DIFF} is left out, and
 * the reviewer opens the files it lists.
 *
 * <p>
 * A review whose reviewer did not load its skill fails ({@link #RULES_NOT_LOADED}): the
 * host reads the session's tool calls rather than trust the reviewer's report.
 *
 * <p>
 * The security review also carries the host's own findings: every file the change
 * touches that agents read as instructions ({@link AgentInstructionFiles}), whatever the
 * reviewer, which read them too, says.
 */
public final class ReviewerAgent extends AbstractAgent<ReviewRequest, ReviewReport> {

	/** The failure of a review whose reviewer did not load its rules. */
	public static final String RULES_NOT_LOADED = "review_rules_not_loaded";

	/**
	 * goose's title for a load of a skill, before the skill's name: the tool's name
	 * ({@code load_skill}) with spaces, then its {@code name} argument. goose uses another
	 * title only when the client asks it to generate them, which acp-spring doesn't.
	 */
	static final String LOAD_SKILL_TITLE = "load skill · ";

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
			String agent = agent(request.kind());
			Diff change = workspace.diffAgainstBase(request.repo().baseBranch(), MAX_DIFF);
			String lastReviewed = turn.run().lastReviewed(agent);
			Optional<Diff> since = (lastReviewed != null) ? workspace.diffSince(lastReviewed, MAX_DIFF)
					: Optional.empty();
			turn.run().reviewing(agent, request.headSha());
			ReviewerReport report = this.turns.ask(turn, context, agent, ReviewerReport.class,
					continuing -> prompt(request, change, continuing ? since : Optional.empty(), continuing));
			requireRules(request.kind(), turn.run().toolCalls(agent));
			turn.run().reviewed(agent, request.headSha());
			List<Finding> findings = new ArrayList<>();
			if (request.kind() == ReviewKind.SECURITY) {
				findings.addAll(AgentInstructionFiles.findings(change));
			}
			Objects.requireNonNullElse(report.findings(), List.<ReviewerReport.Problem>of())
				.stream()
				.map(p -> new Finding(request.kind(), p.severity(), p.rule(), p.file(), p.line(), p.title(),
						Objects.requireNonNullElse(p.detail(), "")))
				.forEach(findings::add);
			return new ReviewReport(request.kind(), request.headSha(), findings, report.summary(),
					workspace.installedSkills());
		}
	}

	/**
	 * The skill that holds the rules of a kind of review. The reviewer's instructions
	 * ({@code agents/*-reviewer.md}) and the role's skills ({@code sdlc.skills.roles})
	 * name it too.
	 */
	static String skill(ReviewKind kind) {
		return switch (kind) {
			case SECURITY -> "security-review";
			case STANDARDS -> "org-standards";
		};
	}

	/**
	 * Fails the review unless the reviewer's session loaded its skill. Told to report no
	 * findings without its rules, a reviewer that could not load them would otherwise
	 * pass the change unreviewed.
	 * @throws TaskFailedException ({@value #RULES_NOT_LOADED}) when no load of the skill
	 * completed in the session
	 */
	static void requireRules(ReviewKind kind, ToolCallLog toolCalls) {
		String skill = skill(kind);
		if (!toolCalls.completed(LOAD_SKILL_TITLE + skill)) {
			throw new TaskFailedException(RULES_NOT_LOADED,
					"The " + kind.name().toLowerCase(Locale.ROOT) + " reviewer did not load the " + skill
							+ " skill, so it could not apply the organization's rules. The reviewer's log says why.");
		}
	}

	/**
	 * The prompt for a review.
	 * @param change the whole change against the base branch
	 * @param since the change since the commit this session last reviewed, if it did
	 * and the branch still descends from it
	 * @param continuing whether the session lives on from an earlier review
	 */
	static String prompt(ReviewRequest request, Diff change, Optional<Diff> since, boolean continuing) {
		String base = request.repo().baseBranch();
		StringBuilder text = new StringBuilder();
		if (continuing) {
			text.append("The coder changed the branch after your last review. Review commit ")
				.append(request.headSha())
				.append(", now checked out. Report what is still wrong or newly wrong, ")
				.append("in the whole change; leave out what was fixed.\n\n");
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
		if (since.isPresent()) {
			Diff recent = since.get();
			text.append("## What changed since your last review (").append(shortSha(recent.from())).append(")\n\n");
			if (recent.isEmpty()) {
				text.append("Nothing: it is the commit you reviewed. Report your findings for it again.\n\n");
			}
			else {
				appendDiff(text, recent);
			}
			text.append("## All the files the change touches against `").append(base).append("`\n\n");
			appendFiles(text, change);
		}
		else {
			text.append("## The change against `").append(base).append("`\n\n");
			appendDiff(text, change);
		}
		return text.toString();
	}

	private static void appendDiff(StringBuilder text, Diff diff) {
		if (diff.isEmpty()) {
			text.append("(No changes.)\n");
			return;
		}
		if (diff.patch() != null) {
			text.append("```diff\n").append(diff.patch().stripTrailing()).append("\n```\n\n");
			return;
		}
		text.append("The diff is too long to include. Read these files in your working directory:\n\n");
		appendFiles(text, diff);
	}

	private static void appendFiles(StringBuilder text, Diff diff) {
		if (diff.isEmpty()) {
			text.append("(None.)\n\n");
			return;
		}
		for (FileChange file : diff.files()) {
			text.append("- `").append(file.path()).append("` (").append(file.change()).append(", +")
				.append(file.added()).append(" -").append(file.removed()).append(")\n");
		}
		text.append("\n");
	}

	private static String shortSha(String sha) {
		return (sha.length() > 12) ? sha.substring(0, 12) : sha;
	}

	static final class Builder extends AbstractAgentBuilder<Builder> {

	}

}
