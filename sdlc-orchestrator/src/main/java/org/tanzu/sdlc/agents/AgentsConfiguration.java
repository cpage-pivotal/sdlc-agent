package org.tanzu.sdlc.agents;

import java.net.http.HttpClient;

import org.tanzu.sdlc.identity.UserTokens;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(HostsProperties.class)
class AgentsConfiguration {

	@Bean
	RemoteRoles remoteRoles(HostsProperties hosts, UserTokens tokens, ObjectProvider<RestClient.Builder> builder) {
		RestClient.Builder base = builder.getIfAvailable(RestClient::builder);
		HttpClient http = HttpClient.newBuilder().connectTimeout(hosts.probeTimeout()).build();
		JdkClientHttpRequestFactory probe = new JdkClientHttpRequestFactory(http);
		probe.setReadTimeout(hosts.probeTimeout());
		JdkClientHttpRequestFactory release = new JdkClientHttpRequestFactory(http);
		release.setReadTimeout(hosts.releaseTimeout());
		JdkClientHttpRequestFactory questions = new JdkClientHttpRequestFactory(http);
		questions.setReadTimeout(hosts.questionTimeout());
		return new RemoteRoles(hosts, tokens, new HttpCardSource(base.clone().requestFactory(probe).build()),
				base.clone().requestFactory(release).build(), base.clone().requestFactory(questions).build());
	}

}
