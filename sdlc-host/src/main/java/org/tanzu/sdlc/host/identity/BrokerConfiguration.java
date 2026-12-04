package org.tanzu.sdlc.host.identity;

import java.util.Objects;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.tanzu.sdlc.broker.CredentialBroker;
import org.tanzu.sdlc.broker.HttpCredentialBroker;
import org.tanzu.sdlc.host.agents.HostProperties;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.StringUtils;

/**
 * The credential broker client, when {@code broker.base-url} has a value, and the
 * delegations of the runs, which work without one (and then have no credentials).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(BrokerProperties.class)
class BrokerConfiguration {

	private static final Log logger = LogFactory.getLog(BrokerConfiguration.class);

	@Bean
	@Conditional(BrokerConfigured.class)
	CredentialBroker credentialBroker(BrokerProperties properties) {
		return HttpCredentialBroker.connect(Objects.requireNonNull(properties.baseUrl()),
				properties.tls().allowInternalHostnameMismatch());
	}

	@Bean
	RunDelegations runDelegations(ObjectProvider<CredentialBroker> broker, HostProperties host) {
		CredentialBroker available = broker.getIfAvailable();
		if (available == null) {
			logger.warn("broker.base-url (BROKER_BASE_URL) is not set: runs get no credentials");
		}
		return new RunDelegations(available, host.role().brokerSystems());
	}

	/**
	 * {@code @ConditionalOnProperty} treats an empty value as present, and the host sets
	 * {@code broker.base-url=${BROKER_BASE_URL:}}, so require text instead.
	 */
	static final class BrokerConfigured implements Condition {

		@Override
		public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
			return StringUtils.hasText(context.getEnvironment().getProperty("broker.base-url"));
		}

	}

}
