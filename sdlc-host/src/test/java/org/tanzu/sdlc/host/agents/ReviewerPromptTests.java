package org.tanzu.sdlc.host.agents;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.ReviewRequest;
import org.tanzu.sdlc.host.workspace.RunWorkspace.Diff;
import org.tanzu.sdlc.host.workspace.RunWorkspace.FileChange;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewerPromptTests {

	private static final Repo REPO = Repo.github("acme/shop", "main");

	private static final ReviewRequest REQUEST = new ReviewRequest(ReviewKind.SECURITY, REPO, "bbbbbbbbbbbbbbbb",
			new Plan(REPO, "Add payments", "Take card payments", List.of(), null), "Added Payment");

	private static final Diff CHANGE = new Diff("base",
			List.of(new FileChange("Payment.java", "add", 2, 0), new FileChange("Audit.java", "add", 1, 0)),
			"+class Payment {}\n+class Refund {}\n+class Audit {}\n");

	private static final Diff SINCE = new Diff("aaaaaaaaaaaaaaaa", List.of(new FileChange("Audit.java", "add", 1, 0)),
			"+class Audit {}\n");

	@Test
	void givesANewSessionThePlanAndTheWholeChange() {
		String prompt = ReviewerAgent.prompt(REQUEST, CHANGE, Optional.empty(), false);
		assertThat(prompt).contains("Take card payments", "## The change against `main`", "+class Payment {}",
				"+class Audit {}");
	}

	@Test
	void givesAContinuingSessionOnlyWhatChangedSinceItsLastReview() {
		String prompt = ReviewerAgent.prompt(REQUEST, CHANGE, Optional.of(SINCE), true);
		assertThat(prompt).contains("since your last review (aaaaaaaaaaaa)", "+class Audit {}",
				"- `Payment.java` (add, +2 -0)", "- `Audit.java` (add, +1 -0)")
			.doesNotContain("+class Payment {}", "Take card payments");
	}

	@Test
	void givesAContinuingSessionTheWholeChangeWhenTheBranchWasRewritten() {
		String prompt = ReviewerAgent.prompt(REQUEST, CHANGE, Optional.empty(), true);
		assertThat(prompt).contains("after your last review", "## The change against `main`", "+class Payment {}");
	}

	@Test
	void asksForTheSameFindingsWhenNothingChanged() {
		Diff nothing = new Diff("bbbbbbbbbbbbbbbb", List.of(), "");
		assertThat(ReviewerAgent.prompt(REQUEST, CHANGE, Optional.of(nothing), true))
			.contains("it is the commit you reviewed");
	}

	@Test
	void listsTheFilesOfAChangeTooLongToSend() {
		Diff tooLong = new Diff("base", CHANGE.files(), null);
		assertThat(ReviewerAgent.prompt(REQUEST, tooLong, Optional.empty(), false))
			.contains("too long to include", "- `Payment.java` (add, +2 -0)")
			.doesNotContain("```diff");
	}

}
