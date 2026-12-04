package org.tanzu.sdlc.host.workspace;

import java.nio.file.Path;
import java.util.List;

import org.jspecify.annotations.Nullable;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * Where runs keep their files, and which repositories they may clone.
 *
 * @param root the workspace root when no {@code block-storage} volume is bound
 * ({@code SDLC_WORKSPACE_ROOT}), {@code ./runs} by default
 * @param minFree the free space below which the host refuses new runs
 * @param allowedRepositories the URL prefixes a repository's clone URL must start with:
 * the host clones and pushes as the user, so only to where it is meant to
 */
@ConfigurationProperties("sdlc.workspace")
public record WorkspaceProperties(@Nullable Path root, @DefaultValue("2GB") DataSize minFree,
		@DefaultValue("https://github.com/") List<String> allowedRepositories) {

}
