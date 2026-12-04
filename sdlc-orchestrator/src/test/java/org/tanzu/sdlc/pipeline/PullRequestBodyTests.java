package org.tanzu.sdlc.pipeline;

import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.tanzu.sdlc.contract.ChangeSummary;
import org.tanzu.sdlc.contract.DeployResult;
import org.tanzu.sdlc.contract.Finding;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.ReviewReport;
import org.tanzu.sdlc.contract.Severity;
import org.tanzu.sdlc.contract.SkillVersion;

import static org.assertj.core.api.Assertions.assertThat;

class PullRequestBodyTests {

	static final Repo REPO = Repo.github("acme/demo", "main");

	@Test
	void describesTheChangeItsReviewsAndTheRun() {
		Finding finding = new Finding(ReviewKind.STANDARDS, Severity.MEDIUM, "JAVA-ARCH-001",
				"src/main/java/App.java", 3, "Package by layer", "Group by feature");
		String body = PullRequestBody.render("abc123def456",
				decided(plan("https://github.com/other/repo/issues/4", List.of("Add it", "Test it")),
						List.of(finding), ApprovalDecision.approve()));

		assertThat(body).startsWith("Expose GET /health.\n\nCloses other/repo#4\n")
			.contains("## What changed\n\nAdded the endpoint")
			.contains("1. Add it\n2. Test it")
			.contains("Commit `0123456789ab` was reviewed against `org-standards@8ae7aaf85bd1`.")
			.contains("| Standards | 1 | 0 | Found one |")
			.contains("- **[Standards, MEDIUM, JAVA-ARCH-001]** `src/main/java/App.java:3` Package by layer")
			.contains("Deployed as `dev-demo-x` at https://dev.example.com")
			.contains("- Run `abc123def456`, no rounds of changes")
			.doesNotContain("[!WARNING]", "Approved with");
	}

	@Test
	void namesNoIssueForAFreeTextTicket() {
		String body = PullRequestBody.render("abc123def456",
				decided(plan(null, List.of()), List.of(), ApprovalDecision.approve()));

		assertThat(body).doesNotContain("Closes", "The plan's steps", "<details><summary>Findings");
	}

	@Test
	void staysUnderGitHubsLimit() {
		List<Finding> findings = IntStream.range(0, 80)
			.mapToObj(i -> new Finding(ReviewKind.SECURITY, Severity.LOW, "SEC-" + i, null, null,
					"x".repeat(2000), ""))
			.toList();
		String body = PullRequestBody.render("abc123def456",
				decided(plan(null, List.of()), findings, new ApprovalDecision(ApprovalDecision.Kind.APPROVED, "ok")));

		assertThat(body).hasSizeLessThanOrEqualTo(PullRequestBody.MAX_LENGTH);
		assertThat(body).doesNotContain("SEC-79");
	}

	private static Plan plan(String issueUrl, List<String> steps) {
		return new Plan(REPO, "Add a health endpoint", "Expose GET /health.", steps, issueUrl);
	}

	private static Decided decided(Plan plan, List<Finding> findings, ApprovalDecision decision) {
		ChangeSummary summary = new ChangeSummary("sdlc/abc123def456", "0123456789abcdef", List.of("App.java"),
				"Added the endpoint");
		Change change = new Change(Round.first(plan), summary);
		SkillVersion skills = new SkillVersion("org-standards", "8ae7aaf85bd1f00d");
		ReviewVerdict verdict = new ReviewVerdict(summary.headSha(),
				List.of(new ReviewReport(ReviewKind.SECURITY, summary.headSha(), List.of(), "Clean", List.of()),
						new ReviewReport(ReviewKind.STANDARDS, summary.headSha(),
								findings.stream().filter(f -> f.kind() == ReviewKind.STANDARDS).toList(), "Found one",
								List.of(skills)),
						new ReviewReport(ReviewKind.SECURITY, summary.headSha(),
								findings.stream().filter(f -> f.kind() == ReviewKind.SECURITY).toList(), "More",
								List.of())));
		Candidate candidate = new Candidate(new Reviewed(change, verdict),
				new DeployResult(true, "dev-demo-x", "https://dev.example.com", "ok"), null);
		return new Decided(candidate, decision);
	}

}
