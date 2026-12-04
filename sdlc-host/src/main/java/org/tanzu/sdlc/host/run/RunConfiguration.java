package org.tanzu.sdlc.host.run;

import java.time.Clock;

import org.tanzu.sdlc.host.identity.RunDelegations;
import org.tanzu.sdlc.host.workspace.GitRemotes;
import org.tanzu.sdlc.host.workspace.WorkspaceProperties;
import org.tanzu.sdlc.host.workspace.WorkspaceVolume;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RunProperties.class)
class RunConfiguration {

	@Bean
	HostRuns hostRuns(WorkspaceVolume volume, GitRemotes remotes, RunDelegations delegations, RunProperties runs,
			WorkspaceProperties workspace) {
		RunCapacity capacity = new RunCapacity(runs.maxRuns(), workspace.minFree(), volume);
		return new HostRuns(volume, remotes, delegations, capacity, runs.idleTtl(), Clock.systemUTC());
	}

}
