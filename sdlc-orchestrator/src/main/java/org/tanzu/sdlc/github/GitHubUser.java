package org.tanzu.sdlc.github;

import org.jspecify.annotations.Nullable;

/**
 * The signed-in user as GitHub knows them: the approver's face in the run theater.
 *
 * @param login their GitHub login
 * @param name their display name, null if they set none
 * @param avatarUrl their avatar image
 * @param htmlUrl their profile page
 */
public record GitHubUser(String login, @Nullable String name, String avatarUrl, String htmlUrl) {
}
