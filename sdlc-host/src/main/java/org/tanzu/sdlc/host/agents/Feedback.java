package org.tanzu.sdlc.host.agents;

import java.util.stream.Collectors;

import org.tanzu.sdlc.contract.Finding;
import org.tanzu.sdlc.contract.ReviewFeedback;

/**
 * Findings and comments as an agent reads them.
 */
final class Feedback {

	private Feedback() {
	}

	static String render(ReviewFeedback feedback) {
		StringBuilder text = new StringBuilder();
		text.append("## Changes requested (round ").append(feedback.iteration()).append(")\n\n");
		if (feedback.comment() != null && !feedback.comment().isBlank()) {
			text.append("The approver asks:\n\n").append(feedback.comment().strip()).append("\n\n");
		}
		if (!feedback.findings().isEmpty()) {
			text.append("The reviewers found:\n\n");
			text.append(feedback.findings().stream().map(Feedback::render).collect(Collectors.joining("\n")));
			text.append("\n");
		}
		return text.toString();
	}

	static String render(Finding finding) {
		String where = (finding.file() == null) ? ""
				: " `" + finding.file() + ((finding.line() != null) ? ":" + finding.line() : "") + "`";
		String rule = (finding.rule() != null) ? ", " + finding.rule() : "";
		return "- [" + finding.kind() + ", " + finding.severity() + rule + "]" + where + " " + finding.title()
				+ (finding.detail().isBlank() ? "" : "\n  " + finding.detail().strip().replace("\n", "\n  "));
	}

}
