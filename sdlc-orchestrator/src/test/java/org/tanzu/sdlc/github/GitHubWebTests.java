package org.tanzu.sdlc.github;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.tanzu.sdlc.identity.TestIdentity;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The new-run page's GitHub reads, as the signed-in user, and GitHub's refusals as
 * problems.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GitHubWebTests {

	@TestBean
	ClientRegistrationRepository clientRegistrations;

	@MockitoBean
	GitHubClient github;

	@Autowired
	MockMvc mvc;

	static ClientRegistrationRepository clientRegistrations() {
		return TestIdentity.registrations();
	}

	@Test
	void listsTheIssuesAsTheSignedInUser() throws Exception {
		given(this.github.issues("u-ada", "octo/demo")).willReturn(List.of(new Issue("octo/demo", 12,
				"Greeting is rude", "", "https://github.com/octo/demo/issues/12", "grace", List.of("bug"), null)));

		this.mvc.perform(get("/api/github/repos/octo/demo/issues").with(ada()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[0].number").value(12))
			.andExpect(jsonPath("$[0].labels[0]").value("bug"));
	}

	@Test
	void theSignedInUserAsGitHubKnowsThem() throws Exception {
		given(this.github.user("u-ada")).willReturn(new GitHubUser("ada", "Ada Lovelace",
				"https://avatars.githubusercontent.com/u/1", "https://github.com/ada"));

		this.mvc.perform(get("/api/github/user").with(ada()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.login").value("ada"))
			.andExpect(jsonPath("$.avatarUrl").value("https://avatars.githubusercontent.com/u/1"));
	}

	@Test
	void withoutAGitHubCredentialTheUserIsRefused() throws Exception {
		given(this.github.user("u-ada")).willThrow(new GitHubException(401, "Requires authentication"));

		this.mvc.perform(get("/api/github/user").with(ada()))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("github_401"));
	}

	@Test
	void aRepositoryGitHubDoesntShowTheUserIs404() throws Exception {
		given(this.github.repository("u-ada", "octo/secret")).willThrow(new GitHubException(404, "Not Found"));

		this.mvc.perform(get("/api/github/repos/octo/secret").with(ada()))
			.andExpect(status().isNotFound())
			.andExpect(jsonPath("$.code").value("github_404"));
	}

	@Test
	void anInvalidNameIsABadRequest() throws Exception {
		given(this.github.issues("u-ada", "octo/demo.git?")).willThrow(new IllegalArgumentException("Not a name"));

		this.mvc.perform(get("/api/github/repos/octo/{name}/issues", "demo.git?").with(ada()))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("invalid_request"));
	}

	private static RequestPostProcessor ada() {
		return oidcLogin().clientRegistration(TestIdentity.registration()).idToken(token -> token.subject("u-ada"));
	}

}
