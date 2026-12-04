package org.tanzu.sdlc.pipeline;

import java.util.List;
import java.util.Locale;

import org.jspecify.annotations.Nullable;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.sdlc.contract.DeployResult;
import org.tanzu.sdlc.contract.Finding;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.ReviewReport;
import org.tanzu.sdlc.contract.SkillVersion;
import org.tanzu.sdlc.github.IssueRef;

/**
 * The description of a run's pull request: what changed and why, the issue it closes,
 * the reviews (each finding with the rule it cites, and the version of the standards the
 * change was held to), the dev deployment, and the run with its agents.
 */
final class PullRequestBody {

	/** GitHub refuses bodies over 65,536 characters; findings are cut first. */
	static final int MAX_LENGTH = 60_000;

	static final int MAX_FINDINGS = 50;

	private PullRequestBody() {
	}

	static String render(String runId, Decided decided) {
		Change change = decided.change();
		Plan plan = change.plan();
		Candidate candidate = decided.candidate();
		ReviewVerdict verdict = candidate.reviewed().verdict();
		StringBuilder body = new StringBuilder();

		body.append(plan.summary().strip()).append("\n\n");
		String issueUrl = plan.issueUrl();
		if (issueUrl != null) {
			IssueRef.parse(issueUrl)
				.ifPresent(issue -> body.append(issue.closingReference(plan.repo().fullName())).append("\n\n"));
		}

		body.append("## What changed\n\n");
		String summary = change.summary().summary().strip();
		body.append(summary.isEmpty() ? "_The coder gave no summary._" : summary).append("\n\n");
		if (!plan.steps().isEmpty()) {
			body.append("<details><summary>The plan's steps</summary>\n\n");
			for (int i = 0; i < plan.steps().size(); i++) {
				body.append(i + 1).append(". ").append(plan.steps().get(i)).append("\n");
			}
			body.append("\n</details>\n\n");
		}

		reviews(body, verdict, change.round().reviewRounds());
		deployment(body, candidate.deploy(), candidate.deployFailure());

		body.append("## Run\n\n");
		body.append("- Run `").append(runId).append("`, ");
		int rounds = change.round().iteration();
		body.append((rounds == 0) ? "no rounds of changes" : rounds + ((rounds == 1) ? " round" : " rounds") + " of changes")
			.append("\n");
		body.append("- Agents: sdlc-coder (goose), sdlc-reviewer (goose, read-only: security and standards), ")
			.append("sdlc-deployer (goose)\n");
		String comment = decided.decision().comment();
		if (comment != null) {
			body.append("- Approved with: ").append(quote(comment)).append("\n");
		}
		body.append("\n<sub>Opened by sdlc-agent as the user who started and approved the run.</sub>\n");
		return (body.length() > MAX_LENGTH) ? body.substring(0, MAX_LENGTH - 2) + "…\n" : body.toString();
	}

	private static void reviews(StringBuilder body, ReviewVerdict verdict, int reviewRounds) {
		body.append("## Reviews\n\n");
		body.append("Commit `").append(shortSha(verdict.headSha())).append("` was reviewed");
		List<SkillVersion> skills = verdict.skills();
		if (!skills.isEmpty()) {
			body.append(" against ")
				.append(String.join(", ", skills.stream().map(s -> "`" + s.describe() + "`").toList()));
		}
		body.append(".\n\n");
		body.append("| Review | Findings | Blocking | Summary |\n|---|---|---|---|\n");
		for (ReviewReport report : verdict.reports()) {
			long blocking = report.findings().stream().filter(Finding::blocking).count();
			body.append("| ")
				.append(label(report.kind()))
				.append(" | ")
				.append(report.findings().size())
				.append(" | ")
				.append(blocking)
				.append(" | ")
				.append(cell(report.summary()))
				.append(" |\n");
		}
		body.append("\n");
		if (verdict.blocking()) {
			body.append("> [!WARNING]\n> Blocking findings were still open after the reviewers had sent the change back ")
				.append(reviewRounds)
				.append((reviewRounds == 1) ? " time" : " times")
				.append("; the approver approved it as it is.\n\n");
		}
		List<Finding> findings = verdict.findings();
		if (!findings.isEmpty()) {
			body.append("<details><summary>Findings</summary>\n\n");
			findings.stream().limit(MAX_FINDINGS).forEach(finding -> body.append(finding(finding)).append("\n"));
			if (findings.size() > MAX_FINDINGS) {
				body.append("- … and ").append(findings.size() - MAX_FINDINGS).append(" more\n");
			}
			body.append("\n</details>\n\n");
		}
	}

	private static void deployment(StringBuilder body, @Nullable DeployResult deploy,
			@Nullable FailureReason failure) {
		body.append("## Dev deployment\n\n");
		if (deploy != null && deploy.deployed() && deploy.url() != null) {
			body.append("Deployed as `").append(deploy.appName()).append("` at ").append(deploy.url());
			body.append(" (deleted when the run ends).\n\n");
		}
		else if (deploy != null) {
			body.append("Not deployed: ")
				.append(deploy.reason().isBlank() ? "the deployer gave no reason" : deploy.reason().strip())
				.append("\n\n");
		}
		else if (failure != null) {
			body.append("The deployer failed (`").append(failure.code()).append("`): ").append(failure.message());
			body.append("\n\n");
		}
	}

	static String finding(Finding finding) {
		StringBuilder line = new StringBuilder("- **[").append(label(finding.kind()))
			.append(", ")
			.append(finding.severity());
		if (finding.rule() != null) {
			line.append(", ").append(finding.rule());
		}
		line.append("]**");
		if (finding.file() != null) {
			line.append(" `").append(finding.file());
			if (finding.line() != null) {
				line.append(":").append(finding.line());
			}
			line.append("`");
		}
		return line.append(" ").append(oneLine(finding.title())).toString();
	}

	private static String label(ReviewKind kind) {
		String name = kind.name().toLowerCase(Locale.ROOT);
		return Character.toUpperCase(name.charAt(0)) + name.substring(1);
	}

	private static String shortSha(String sha) {
		return sha.substring(0, Math.min(12, sha.length()));
	}

	private static String cell(String text) {
		String line = oneLine(text).replace("|", "\\|");
		return (line.length() > 200) ? line.substring(0, 199) + "…" : line;
	}

	private static String oneLine(String text) {
		return text.strip().replaceAll("\\s*\\R\\s*", " ");
	}

	private static String quote(String text) {
		return "“" + oneLine(text) + "”";
	}

}
