package org.tanzu.sdlc.host.identity;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.tanzu.sdlc.broker.CredentialBroker;
import org.tanzu.sdlc.broker.HttpCredentialBroker;
import org.tanzu.sdlc.broker.InstanceIdentity;
import org.tanzu.sdlc.host.agents.HostProperties;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.pem.PemContent;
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
				BrokerConfiguration::instanceIdentity, properties.tls().allowInternalHostnameMismatch());
	}

	/** Reads the app's CF instance identity, whose key may be in PKCS#1, SEC 1 or PKCS#8. */
	static InstanceIdentity instanceIdentity(Path certificates, Path privateKey) throws IOException {
		return new InstanceIdentity(PemContent.load(certificates).getCertificates(),
				Objects.requireNonNull(PemContent.load(privateKey).getPrivateKey()));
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
