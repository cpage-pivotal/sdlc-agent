package org.tanzu.sdlc.host.deploy;

import java.net.URI;
import java.time.Duration;

import org.jspecify.annotations.Nullable;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The deployer's dev deployments.
 *
 * @param bitsBaseUrl where cloud-foundry-mcp fetches a build from: this host's internal
 * route ({@code SDLC_BITS_BASE_URL})
 * @param bitsTtl how long a build's one-time URL stays valid
 * @param buildTimeout how long a build may take
 * @param cfApiUrl the CF API, for deleting dev apps ({@code CF_API_URL}); unset, dev apps
 * are left for the user to delete
 * @param appNamePrefix the dev apps' name prefix, which cloud-foundry-mcp requires too
 */
@ConfigurationProperties("sdlc.deploy")
public record DeployProperties(@DefaultValue("http://localhost:8080") URI bitsBaseUrl,
		@DefaultValue("30m") Duration bitsTtl, @DefaultValue("15m") Duration buildTimeout, @Nullable URI cfApiUrl,
		@DefaultValue("dev-") String appNamePrefix) {

}
