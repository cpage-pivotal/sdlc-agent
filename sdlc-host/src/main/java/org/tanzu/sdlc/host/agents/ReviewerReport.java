package org.tanzu.sdlc.host.agents;

import java.util.List;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.contract.Severity;

/**
 * What a reviewer answers.
 *
 * @param summary its overall view of the change
 * @param findings the problems it found, none if the change is fine
 */
public record ReviewerReport(String summary, @Nullable List<Problem> findings) {

	/**
	 * One problem.
	 *
	 * @param severity CRITICAL or HIGH blocks the change; MEDIUM, LOW and INFO don't
	 * @param rule the ID of the skill's rule it breaks, if one covers it
	 * @param file the file's path from the repository root, if the problem is in one
	 * @param line the line, if it has one
	 * @param title what is wrong, in a line
	 * @param detail why it matters and how to fix it
	 */
	public record Problem(Severity severity, @Nullable String rule, @Nullable String file, @Nullable Integer line, String title,
			@Nullable String detail) {

	}

}
