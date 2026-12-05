package org.tanzu.sdlc.identity;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;

/**
 * Says, at each sign-in, whether the issuer granted {@value #OFFLINE_ACCESS} when the
 * registration asks for it: whether a run can wait longer than the user's SSO session
 * (for an approval, say) and still call the hosts with the user's token.
 *
 * <p>
 * Wraps the repository sign-in stores the tokens through; refreshes, which go to the
 * client service directly, are not logged.
 */
final class OfflineAccessCheck implements OAuth2AuthorizedClientRepository {

	static final String OFFLINE_ACCESS = "offline_access";

	private static final Log logger = LogFactory.getLog(OfflineAccessCheck.class);

	private final OAuth2AuthorizedClientRepository delegate;

	OfflineAccessCheck(OAuth2AuthorizedClientRepository delegate) {
		this.delegate = delegate;
	}

	@Override
	public <T extends OAuth2AuthorizedClient> @Nullable T loadAuthorizedClient(String clientRegistrationId,
			Authentication principal, HttpServletRequest request) {
		return this.delegate.loadAuthorizedClient(clientRegistrationId, principal, request);
	}

	@Override
	public void saveAuthorizedClient(OAuth2AuthorizedClient authorizedClient, Authentication principal,
			HttpServletRequest request, HttpServletResponse response) {
		this.delegate.saveAuthorizedClient(authorizedClient, principal, request, response);
		Boolean granted = offlineAccessGranted(authorizedClient);
		if (Boolean.TRUE.equals(granted)) {
			logger.info("Sign-in: the issuer granted offline_access");
		}
		else if (Boolean.FALSE.equals(granted)) {
			logger.warn("Sign-in: offline_access was asked for but not granted, so a run that waits longer "
					+ "than the SSO session's idle time needs the user to sign in again. "
					+ "Allow the client the offline_access scope.");
		}
	}

	@Override
	public void removeAuthorizedClient(String clientRegistrationId, Authentication principal,
			HttpServletRequest request, HttpServletResponse response) {
		this.delegate.removeAuthorizedClient(clientRegistrationId, principal, request, response);
	}

	/**
	 * Whether the issuer granted offline access, or null if it was not asked for.
	 */
	static @Nullable Boolean offlineAccessGranted(OAuth2AuthorizedClient client) {
		if (!client.getClientRegistration().getScopes().contains(OFFLINE_ACCESS)) {
			return null;
		}
		return client.getAccessToken().getScopes().contains(OFFLINE_ACCESS);
	}

}
