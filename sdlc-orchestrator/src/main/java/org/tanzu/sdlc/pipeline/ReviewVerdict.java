package org.tanzu.sdlc.pipeline;

import java.util.List;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.contract.Finding;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.ReviewReport;
import org.tanzu.sdlc.contract.SkillVersion;

/**
 * Every review of one commit, merged.
 *
 * @param headSha the commit reviewed
 * @param reports each reviewer's report, in the order the reviews are declared
 */
public record ReviewVerdict(String headSha, List<ReviewReport> reports) {

	public ReviewVerdict {
		reports = List.copyOf(reports);
	}

	/**
	 * Whether any finding sends the change back to the coder.
	 */
	public boolean blocking() {
		return this.reports.stream().anyMatch(ReviewReport::blocking);
	}

	/**
	 * Every finding, in report order.
	 */
	public List<Finding> findings() {
		return this.reports.stream().flatMap(report -> report.findings().stream()).toList();
	}

	/**
	 * The findings that send the change back: what the coder is asked to fix.
	 */
	public List<Finding> blockingFindings() {
		return findings().stream().filter(Finding::blocking).toList();
	}

	/**
	 * The skills the reviews applied, each once: which version of the organization's
	 * standards the commit was held to.
	 */
	public List<SkillVersion> skills() {
		return this.reports.stream().flatMap(report -> report.skills().stream()).distinct().toList();
	}

	/**
	 * The report of the given review, if it ran.
	 */
	public @Nullable ReviewReport report(ReviewKind kind) {
		return this.reports.stream().filter(report -> report.kind() == kind).findFirst().orElse(null);
	}

}
