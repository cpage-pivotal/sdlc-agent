package org.tanzu.sdlc.contract;

import org.jspecify.annotations.Nullable;

/**
 * One problem a reviewer found.
 *
 * @param kind the review that found it
 * @param severity how much it matters
 * @param rule the ID of the written rule it breaks, e.g. {@code JAVA-ARCH-001}, absent
 * for a finding no rule covers
 * @param file the path of the file, relative to the repository root, absent for a
 * finding about the change as a whole
 * @param line the line in that file, if the finding has one
 * @param title what is wrong, in a line
 * @param detail why it matters and how to fix it
 */
public record Finding(ReviewKind kind, Severity severity, @Nullable String rule, @Nullable String file,
		@Nullable Integer line, String title, String detail) {

	public Finding {
		Contract.requireText(title, "title");
		rule = (rule != null && !rule.isBlank()) ? rule.strip() : null;
		detail = (detail != null) ? detail : "";
	}

	/**
	 * Whether this finding sends the change back to the coder.
	 */
	public boolean blocking() {
		return this.severity.blocking();
	}

}
