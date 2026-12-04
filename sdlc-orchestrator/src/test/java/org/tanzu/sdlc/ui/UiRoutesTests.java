package org.tanzu.sdlc.ui;

import org.junit.jupiter.api.Test;
import org.tanzu.sdlc.identity.TestIdentity;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The UI's routes open its page, for a signed-in user only.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UiRoutesTests {

	@TestBean
	ClientRegistrationRepository clientRegistrations;

	@Autowired
	MockMvc mvc;

	static ClientRegistrationRepository clientRegistrations() {
		return TestIdentity.registrations();
	}

	@Test
	void theUisRoutesAreItsPage() throws Exception {
		for (String route : new String[] { "/runs", "/runs/k7q2m9x4p1za", "/runs/k7q2m9x4p1za/approval", "/new" }) {
			this.mvc
				.perform(get(route).with(oidcLogin().clientRegistration(TestIdentity.registration())
					.idToken(token -> token.subject("u-ada"))))
				.andExpect(status().isOk())
				.andExpect(forwardedUrl("/index.html"));
		}
	}

	@Test
	void withoutASignedInUserARouteSignsIn() throws Exception {
		this.mvc.perform(get("/runs/k7q2m9x4p1za"))
			.andExpect(status().isFound())
			.andExpect(redirectedUrl("/oauth2/authorization/sso"));
	}

}
