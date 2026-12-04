package org.tanzu.sdlc.contract;

import java.util.List;

/**
 * What one reviewer found in one commit.
 *
 * @param kind the review
 * @param headSha the commit reviewed
 * @param findings the problems found, none for a clean review
 * @param summary the reviewer's overall view
 * @param skills the skills the reviewer had, and the commit of each: which version of
 * the standards the commit was reviewed against
 */
public record ReviewReport(ReviewKind kind, String headSha, List<Finding> findings, String summary,
		List<SkillVersion> skills) {

	public ReviewReport {
		Contract.requireText(headSha, "headSha");
		findings = Contract.listOf(findings);
		summary = (summary != null) ? summary : "";
		skills = Contract.listOf(skills);
	}

	/**
	 * Whether any finding sends the change back to the coder.
	 */
	public boolean blocking() {
		return this.findings.stream().anyMatch(Finding::blocking);
	}

}
