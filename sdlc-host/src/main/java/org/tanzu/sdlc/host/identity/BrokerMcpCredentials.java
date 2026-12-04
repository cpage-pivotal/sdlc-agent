package org.tanzu.sdlc.host.identity;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.config.McpServerSpec;
import org.springaicommunity.acp.harness.mcp.McpCredentials;
import org.springaicommunity.acp.harness.mcp.McpCredentialsProvider;
import org.springaicommunity.acp.harness.session.SessionPrincipal;
import org.tanzu.sdlc.broker.CredentialBroker;

/**
 * Gives one run's agent sessions the broker's credentials for its user, through
 * acp-spring's per-session loopback proxy: the agent is handed a loopback URL, and the
 * proxy adds the user's header to every request. The servers are declared without a URL
 * ({@code McpServerSpec.Http.provided}): the broker answers with the credential and the
 * URL it is good for.
 *
 * <p>
 * Adapted from spring-ai-acp-chat's {@code BrokerMcpCredentialsProvider}, per run rather
 * than per chat user. A server the user hasn't granted is left out of the session; the
 * host checks the role's systems before a run starts, so that only happens when a grant
 * is revoked mid-run.
 */
final class BrokerMcpCredentials implements McpCredentialsProvider {

	private static final Log logger = LogFactory.getLog(BrokerMcpCredentials.class);

	/** How long before expiry a credential is replaced. */
	static final Duration REFRESH_MARGIN = Duration.ofSeconds(60);

	private final CredentialBroker broker;

	private final String userId;

	private final Supplier<Optional<String>> delegation;

	private final Set<String> servers;

	private final Clock clock;

	BrokerMcpCredentials(CredentialBroker broker, String userId, Supplier<Optional<String>> delegation,
			Collection<String> servers, Clock clock) {
		this.broker = broker;
		this.userId = userId;
		this.delegation = delegation;
		this.servers = Set.copyOf(servers);
		this.clock = clock;
	}

	@Override
	public @Nullable McpCredentials credentialsFor(McpServerSpec.Http server, @Nullable SessionPrincipal principal) {
		if (!this.servers.contains(server.name()) || principal == null || !principal.name().equals(this.userId)) {
			return null;
		}
		Optional<String> delegation = this.delegation.get();
		if (delegation.isEmpty()) {
			logger.info("No broker delegation for the run; opening the session without MCP server '" + server.name()
					+ "'");
			return null;
		}
		try {
			return switch (this.broker.requestAccess(server.name(), delegation.get())) {
				case CredentialBroker.ResourceAccessToken token -> {
					validate(token);
					URI upstream = (token.mcpServerUrl() != null && !token.mcpServerUrl().isBlank())
							? URI.create(token.mcpServerUrl()) : server.url();
					if (upstream == null) {
						throw new CredentialBroker.BrokerException(
								"the broker returned no MCP server URL for '" + server.name() + "'");
					}
					yield McpCredentials.routed(upstream, new RefreshingCredential(server.name(), token));
				}
				case CredentialBroker.UserDelegationRequired required -> {
					logger.info("The user has not granted '" + server.name()
							+ "' to the broker; opening the session without it");
					yield null;
				}
			};
		}
		catch (RuntimeException ex) {
			logger.warn("Broker credential request failed for MCP server '" + server.name()
					+ "'; opening the session without it: " + ex.getMessage());
			return null;
		}
	}

	static void validate(CredentialBroker.ResourceAccessToken token) {
		if (token.headerName() == null || !token.headerName().matches("[A-Za-z0-9-]{1,128}")) {
			throw new IllegalArgumentException("Broker returned an invalid header name");
		}
		if (token.headerValue() == null || token.headerValue().contains("\r") || token.headerValue().contains("\n")) {
			throw new IllegalArgumentException("Broker returned an invalid header value");
		}
		if (token.mcpServerUrl() != null && !token.mcpServerUrl().isBlank()) {
			URI uri = URI.create(token.mcpServerUrl());
			String host = uri.getHost();
			boolean secure = "https".equalsIgnoreCase(uri.getScheme());
			boolean internal = "http".equalsIgnoreCase(uri.getScheme()) && host != null
					&& (host.equals("apps.internal") || host.endsWith(".apps.internal"));
			if (host == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
					|| (!secure && !internal)) {
				throw new IllegalArgumentException("Broker returned an unsafe MCP URL");
			}
		}
	}

	/**
	 * One session's credential for one server, replaced shortly before it expires.
	 * Synchronized: the proxy may ask for two tool calls at once, and one refresh is
	 * enough.
	 */
	private final class RefreshingCredential implements McpCredentials {

		private final String server;

		private CredentialBroker.ResourceAccessToken current;

		RefreshingCredential(String server, CredentialBroker.ResourceAccessToken token) {
			this.server = server;
			this.current = token;
		}

		@Override
		public synchronized Map<String, String> headers() {
			Instant expiresAt = this.current.expiresAt();
			if (expiresAt != null && !clock.instant().plus(REFRESH_MARGIN).isBefore(expiresAt)) {
				this.current = refresh();
			}
			return Map.of(this.current.headerName(), this.current.headerValue());
		}

		private CredentialBroker.ResourceAccessToken refresh() {
			String token = delegation.get()
				.orElseThrow(() -> new IllegalStateException("The run's broker delegation has expired"));
			if (broker.requestAccess(this.server, token) instanceof CredentialBroker.ResourceAccessToken fresh) {
				validate(fresh);
				return fresh;
			}
			throw new IllegalStateException("Access to '" + this.server + "' was revoked in the broker");
		}

	}

}
