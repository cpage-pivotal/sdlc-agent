package org.tanzu.sdlc.github;

import org.tanzu.sdlc.identity.UserCredentials;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GitHubProperties.class)
class GitHubConfiguration {

	@Bean
	GitHubClient gitHubClient(ObjectProvider<RestClient.Builder> builder, UserCredentials credentials,
			GitHubProperties properties) {
		return new GitHubClient(builder.getIfAvailable(RestClient::builder), credentials, properties);
	}

}
