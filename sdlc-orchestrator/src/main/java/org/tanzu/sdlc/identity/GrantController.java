package org.tanzu.sdlc.identity;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The run pre-flight, for the UI: which systems the signed-in user has granted to the
 * broker, and where to grant the rest.
 */
@RestController
class GrantController {

	private final GrantCheck grants;

	GrantController(GrantCheck grants) {
		this.grants = grants;
	}

	@GetMapping("/api/grants")
	Grants grants(Authentication authentication) {
		return this.grants.status(SignedInUser.of(authentication).id());
	}

}
