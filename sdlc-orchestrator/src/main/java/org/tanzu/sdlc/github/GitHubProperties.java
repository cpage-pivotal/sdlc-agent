package org.tanzu.sdlc.github;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Where GitHub is.
 *
 * @param apiUrl the REST API, {@code https://api.github.com} for github.com
 * @param maxIssues how many open issues a repository's listing shows, most recently
 * updated first (at most 100, one page)
 */
@ConfigurationProperties("sdlc.github")
public record GitHubProperties(@DefaultValue("https://api.github.com") URI apiUrl,
		@DefaultValue("50") int maxIssues) {

	public GitHubProperties {
		if (maxIssues < 1 || maxIssues > 100) {
			throw new IllegalArgumentException("sdlc.github.max-issues must be between 1 and 100");
		}
	}

}
