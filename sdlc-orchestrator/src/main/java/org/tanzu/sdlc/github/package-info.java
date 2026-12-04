/**
 * GitHub, as the signed-in user: the repositories and issues a run starts from, the diff
 * the approver reads, and the pull request a run ends with. Every call carries the user's
 * own GitHub credential from the credential broker; without a broker, calls are anonymous
 * (public repositories, read only).
 */
@NullMarked
package org.tanzu.sdlc.github;

import org.jspecify.annotations.NullMarked;
