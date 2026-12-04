package org.tanzu.sdlc.ui;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Forwards the UI's own routes to its page, so that a reload or a link to a run opens
 * the app on that route. The paths are the Angular router's ({@code app.routes.ts}); the
 * root is served as the welcome page. Like every page, they need a signed-in user.
 */
@Controller
class UiRoutes {

	/** The UI's page, from the frontend build. */
	static final String PAGE = "forward:/index.html";

	@GetMapping({ "/runs", "/runs/{id}", "/runs/{id}/approval", "/new" })
	String page() {
		return PAGE;
	}

}
