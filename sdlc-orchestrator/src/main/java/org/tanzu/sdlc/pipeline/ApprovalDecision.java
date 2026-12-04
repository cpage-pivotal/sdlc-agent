package org.tanzu.sdlc.pipeline;

import org.jspecify.annotations.Nullable;

/**
 * The approver's decision, which resumes a run stopped at {@code approve}.
 *
 * @param kind approve, ask for changes, or reject
 * @param comment what to change (required when asking for changes), or why the change
 * was rejected
 */
public record ApprovalDecision(Kind kind, @Nullable String comment) {

	public ApprovalDecision {
		if (kind == null) {
			throw new IllegalArgumentException("A decision needs a kind");
		}
		comment = (comment != null && !comment.isBlank()) ? comment.strip() : null;
		if (kind == Kind.CHANGES_REQUESTED && comment == null) {
			throw new IllegalArgumentException("Say what to change");
		}
	}

	public static ApprovalDecision approve() {
		return new ApprovalDecision(Kind.APPROVED, null);
	}

	public static ApprovalDecision requestChanges(String comment) {
		return new ApprovalDecision(Kind.CHANGES_REQUESTED, comment);
	}

	public static ApprovalDecision reject(@Nullable String comment) {
		return new ApprovalDecision(Kind.REJECTED, comment);
	}

	public enum Kind {

		/** Open the pull request. */
		APPROVED,

		/** Back to the coder with the comment, then through the reviews again. */
		CHANGES_REQUESTED,

		/** No pull request: the run cleans up and ends. */
		REJECTED

	}

}
