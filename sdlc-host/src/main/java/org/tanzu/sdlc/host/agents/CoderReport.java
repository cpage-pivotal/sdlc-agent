package org.tanzu.sdlc.host.agents;

import org.jspecify.annotations.Nullable;

/**
 * What the coder answers after a turn.
 *
 * @param summary what it changed and why, for the reviewers and the approver
 * @param commitMessage the commit message: a subject line under 72 characters, a blank
 * line, then the body
 */
public record CoderReport(String summary, @Nullable String commitMessage) {

}
