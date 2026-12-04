package org.tanzu.sdlc.host.identity;

import org.jspecify.annotations.Nullable;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The Agent Credential Broker.
 *
 * @param baseUrl its internal URL ({@code BROKER_BASE_URL}), called over mTLS with this
 * host's instance identity; unset runs the host without a broker, with no credentials
 * for anything (public repositories can still be cloned)
 * @param tls TLS exceptions for the internal route
 */
@ConfigurationProperties("broker")
public record BrokerProperties(@Nullable String baseUrl, @DefaultValue Tls tls) {

	/**
	 * @param allowInternalHostnameMismatch the broker's {@code .apps.internal} route
	 * presents the CF instance identity certificate, whose SAN is the app GUID rather
	 * than the route
	 */
	public record Tls(boolean allowInternalHostnameMismatch) {

	}

}
