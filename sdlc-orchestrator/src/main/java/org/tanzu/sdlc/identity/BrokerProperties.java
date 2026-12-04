package org.tanzu.sdlc.identity;

import org.jspecify.annotations.Nullable;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.StringUtils;

/**
 * The Agent Credential Broker.
 *
 * @param baseUrl its internal URL ({@code BROKER_BASE_URL}), called over mTLS with this
 * app's instance identity; unset runs without a broker: GitHub is called anonymously and
 * no grants are checked
 * @param publicUrl where a browser reaches it ({@code BROKER_PUBLIC_URL}), for the page
 * that grants a system; defaults to the base URL
 * @param tls TLS exceptions for the internal route
 */
@ConfigurationProperties("broker")
public record BrokerProperties(@Nullable String baseUrl, @Nullable String publicUrl, @DefaultValue Tls tls) {

	/**
	 * Whether there is a broker.
	 */
	public boolean configured() {
		return StringUtils.hasText(this.baseUrl);
	}

	/**
	 * Where to send a browser: the public URL when there is one.
	 */
	public String urlForBrowser() {
		String url = StringUtils.hasText(this.publicUrl) ? this.publicUrl : this.baseUrl;
		return (url != null) ? url : "";
	}

	/**
	 * @param allowInternalHostnameMismatch the broker's {@code .apps.internal} route
	 * presents the CF instance identity certificate, whose SAN is the app GUID rather than
	 * the route
	 */
	public record Tls(boolean allowInternalHostnameMismatch) {

	}

}
