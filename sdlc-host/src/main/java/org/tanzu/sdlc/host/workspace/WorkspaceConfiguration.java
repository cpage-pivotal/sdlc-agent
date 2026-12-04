package org.tanzu.sdlc.host.workspace;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(WorkspaceProperties.class)
class WorkspaceConfiguration {

	@Bean
	WorkspaceVolume workspaceVolume(Environment environment, WorkspaceProperties properties) {
		return WorkspaceVolume.resolve(environment.getProperty("VCAP_SERVICES"), properties);
	}

	@Bean
	GitRemotes gitRemotes(WorkspaceProperties properties) {
		return new GitRemotes(properties.allowedRepositories());
	}

}
