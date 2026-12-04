package org.tanzu.sdlc.host.toolchain;

import org.tanzu.sdlc.host.workspace.WorkspaceVolume;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ToolchainProperties.class)
class ToolchainConfiguration {

	@Bean
	ToolchainSource toolchainSource(ToolchainProperties properties) {
		return new PublicToolchainSource(properties.adoptium(), properties.nodeDist());
	}

	@Bean
	RunToolchains runToolchains(ToolchainProperties properties, ToolchainSource source, WorkspaceVolume volume) {
		// cache/jdks/<major>, cache/node/<version>, and the build tools' caches next to them
		Toolchains toolchains = new Toolchains(volume.cache(""), source, Platform.current());
		return new RunToolchains(properties.enabled(), properties.defaultJava(), toolchains, volume.cache(""));
	}

}
