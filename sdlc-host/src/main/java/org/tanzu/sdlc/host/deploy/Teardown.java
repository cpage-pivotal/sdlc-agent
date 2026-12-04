package org.tanzu.sdlc.host.deploy;

import java.net.URI;
import java.util.Optional;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.tanzu.sdlc.host.identity.CredentialBroker;
import org.tanzu.sdlc.host.identity.RunDelegations;
import org.tanzu.sdlc.host.identity.RunUser;
import org.tanzu.sdlc.host.run.HostRun;
import org.tanzu.sdlc.host.run.RunCleanup;

import org.springframework.web.client.RestClient;

/**
 * Deletes a run's dev app when the run is released, through the CF API, with the user's
 * CF token from the broker: the app was pushed as the user, so it is deleted as them.
 */
final class Teardown implements RunCleanup {

	private static final Log logger = LogFactory.getLog(Teardown.class);

	private final DeployProperties properties;

	private final RunDelegations delegations;

	private final RestClient client;

	private final JsonMapper json = new JsonMapper();

	Teardown(DeployProperties properties, RunDelegations delegations, RestClient.Builder client) {
		this.properties = properties;
		this.delegations = delegations;
		this.client = client.build();
	}

	@Override
	public void cleanUp(@Nullable HostRun run, String runId, @Nullable String repoName, RunUser user) {
		URI api = this.properties.cfApiUrl();
		if (api == null || repoName == null) {
			logger.info("Not deleting the dev app of run " + runId
					+ ((api == null) ? ": sdlc.deploy.cf-api-url is not set" : ": its repository is unknown"));
			return;
		}
		String appName = DevApps.name(this.properties.appNamePrefix(), repoName, runId);
		Optional<CredentialBroker.ResourceAccessToken> credential = this.delegations.credential(runId, user,
				"cloud-foundry");
		if (credential.isEmpty()) {
			logger.info("Not deleting " + appName + ": no broker");
			return;
		}
		String header = credential.get().headerName();
		String value = credential.get().headerValue();
		String body = this.client.get()
			.uri(api.resolve("/v3/apps?names=" + appName))
			.header(header, value)
			.retrieve()
			.body(String.class);
		JsonNode apps = this.json.readTree((body != null) ? body : "{}").path("resources");
		for (JsonNode app : apps) {
			String guid = app.path("guid").asString("");
			if (!guid.isEmpty() && appName.equals(app.path("name").asString(""))) {
				this.client.delete().uri(api.resolve("/v3/apps/" + guid)).header(header, value).retrieve().toBodilessEntity();
				logger.info("Deleting dev app " + appName + " of run " + runId);
			}
		}
	}

}
