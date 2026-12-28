package org.tanzu.sdlc.host.agents;

import java.net.URI;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.config.SkillSpec;
import org.tanzu.sdlc.host.role.HostRole;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The organization's skills, and which of them each role's agents get.
 *
 * <p>
 * The skills live in one Git repository, kept by the people who own the standards they
 * describe, apart from this codebase. Each run fetches them afresh, so a ref that is a
 * branch takes a change to a skill into the next run. Which skills a role gets is
 * configuration, so giving a role another skill needs no new build.
 *
 * @param repository the skills' repository, over HTTPS; none means no role gets skills
 * @param ref the branch, tag or commit to fetch; none means the repository's default
 * branch
 * @param token a token that can read the repository, if it is private
 * @param roles each role's skills, by their directory in the repository; each is
 * installed under the last segment of its directory
 */
@ConfigurationProperties("sdlc.skills")
public record SkillsProperties(@Nullable URI repository, @Nullable String ref, @Nullable String token,
		@Nullable Map<HostRole, List<String>> roles) {

	public SkillsProperties {
		roles = (roles != null) ? Map.copyOf(roles) : Map.of();
	}

	/** The directories of the role's skills in the repository. */
	public List<String> namesFor(HostRole role) {
		return (this.roles != null) ? this.roles.getOrDefault(role, List.of()) : List.of();
	}

	/**
	 * The role's skills, to fetch from the repository; none without a repository.
	 */
	public List<SkillSpec> forRole(HostRole role) {
		URI repository = this.repository;
		if (repository == null) {
			return List.of();
		}
		return namesFor(role).stream()
			.<SkillSpec>map(path -> new SkillSpec.Git("", repository, this.ref, path, this.token, null))
			.toList();
	}

}
