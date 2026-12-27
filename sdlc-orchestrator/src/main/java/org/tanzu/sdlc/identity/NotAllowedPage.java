package org.tanzu.sdlc.identity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.util.HtmlUtils;

/**
 * What a signed-in user who isn't on the allow list sees instead of a page: which account
 * they are signed in with, and a way to sign out and use another. Without it they would be
 * stuck, since the issuer signs the same account in again. The API, and any other refusal
 * (a missing CSRF token), answer a plain 403.
 */
final class NotAllowedPage implements AccessDeniedHandler {

	private static final Log logger = LogFactory.getLog(NotAllowedPage.class);

	private static final String PAGE = """
			<!doctype html>
			<html lang="en">
			<head>
			<meta charset="utf-8">
			<meta name="viewport" content="width=device-width, initial-scale=1">
			<title>No access · SDLC Agent</title>
			<style>
			:root { color-scheme: light dark; }
			body { font-family: system-ui, sans-serif; line-height: 1.5; max-width: 32rem; margin: 20vh auto 0; padding: 0 1.5rem; }
			button { font: inherit; padding: .5rem 1.25rem; cursor: pointer; }
			</style>
			</head>
			<body>
			<h1>You don't have access</h1>
			<p>You are signed in as <strong>%s</strong>, which isn't on the list of people who can use SDLC Agent.</p>
			<form method="post" action="/logout">
			<input type="hidden" name="%s" value="%s">
			<button type="submit">Sign out and use another account</button>
			</form>
			</body>
			</html>
			""";

	private final AllowedUsers allowedUsers;

	private final AccessDeniedHandler plain = new AccessDeniedHandlerImpl();

	NotAllowedPage(AllowedUsers allowedUsers) {
		this.allowedUsers = allowedUsers;
	}

	@Override
	public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException denied)
			throws IOException, ServletException {
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		SignedInUser user = SignedInUser.ofNullable(authentication);
		if (user == null || this.allowedUsers.allows(authentication) || request.getRequestURI().startsWith("/api/")
				|| !(request.getAttribute(CsrfToken.class.getName()) instanceof CsrfToken csrf)) {
			this.plain.handle(request, response, denied);
			return;
		}
		logger.info("Refused user " + user.id() + ": not on the allow list, or their email isn't verified");
		String account = user.email().isEmpty() ? user.username() : user.email();
		String page = PAGE.formatted(HtmlUtils.htmlEscape(account), HtmlUtils.htmlEscape(csrf.getParameterName()),
				HtmlUtils.htmlEscape(csrf.getToken()));
		response.setStatus(HttpServletResponse.SC_FORBIDDEN);
		response.setContentType(MediaType.TEXT_HTML_VALUE);
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.getWriter().write(page);
	}

}
