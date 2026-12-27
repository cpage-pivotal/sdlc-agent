package org.tanzu.sdlc.identity;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Sign-in and the identity API, through the whole security chain.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class IdentityWebTests {

	@TestBean
	ClientRegistrationRepository clientRegistrations;

	@MockitoBean
	GrantCheck grants;

	@Autowired
	MockMvc mvc;

	@Autowired
	OAuth2AuthorizedClientService clients;

	static ClientRegistrationRepository clientRegistrations() {
		return TestIdentity.registrations();
	}

	@AfterEach
	void forgetTokens() {
		this.clients.removeAuthorizedClient(OidcRegistration.REGISTRATION_ID, "u-ada");
	}

	@Test
	void aBrowserWithoutASessionIsSentToSignIn() throws Exception {
		this.mvc.perform(get("/runs/42")).andExpect(status().isFound()).andExpect(redirectedUrl("/oauth2/authorization/sso"));
	}

	@Test
	void signingInGoesToTheIssuerForTheOrchestratorsClient() throws Exception {
		this.mvc.perform(get("/oauth2/authorization/sso"))
			.andExpect(status().isFound())
			.andExpect(header().string("Location",
					org.hamcrest.Matchers.allOf(
							org.hamcrest.Matchers.startsWith(TestIdentity.ISSUER + "/protocol/openid-connect/auth?"),
							org.hamcrest.Matchers.containsString("client_id=sdlc-agent"),
							org.hamcrest.Matchers.containsString("scope=openid%20profile%20email"))));
	}

	@Test
	void theApiAnswers401WithoutASession() throws Exception {
		this.mvc.perform(get("/api/grants")).andExpect(status().isUnauthorized());
		this.mvc.perform(get("/api/github/repos/octo/demo/issues")).andExpect(status().isUnauthorized());
	}

	@Test
	void authStatusTellsTheUiWhereToSignIn() throws Exception {
		this.mvc.perform(get("/auth/status"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.authenticated").value(false))
			.andExpect(jsonPath("$.user").doesNotExist())
			.andExpect(jsonPath("$.loginUrl").value("/oauth2/authorization/sso"));
	}

	@Test
	void authStatusNamesTheUserByTheirSubject() throws Exception {
		adaHasTokens();
		this.mvc.perform(get("/auth/status").with(ada()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.authenticated").value(true))
			.andExpect(jsonPath("$.user.id").value("u-ada"))
			.andExpect(jsonPath("$.user.username").value("ada"))
			.andExpect(jsonPath("$.user.displayName").value("Ada Lovelace"))
			.andExpect(jsonPath("$.user.email").value("ada@example.com"))
			.andExpect(jsonPath("$.logoutUrl").value("/logout"))
			.andExpect(jsonPath("$.logoutForm.parameter").value("_csrf"));
	}

	@Test
	void aSessionWhoseTokensAreGoneIsNoSignIn() throws Exception {
		// The issuer refused a refresh, and the tokens were forgotten: the API would refuse
		this.mvc.perform(get("/auth/status").with(ada()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.authenticated").value(false))
			.andExpect(jsonPath("$.user").doesNotExist())
			.andExpect(jsonPath("$.logoutForm").doesNotExist())
			.andExpect(jsonPath("$.loginUrl").value("/oauth2/authorization/sso"));
	}

	@Test
	void theSignOutFormFromAuthStatusSignsOut() throws Exception {
		adaHasTokens();
		MvcResult status = this.mvc.perform(get("/auth/status").with(ada())).andReturn();
		Cookie cookie = status.getResponse().getCookie("XSRF-TOKEN");
		String token = JsonPath.read(status.getResponse().getContentAsString(), "$.logoutForm.token");

		assertThat(cookie).isNotNull();
		this.mvc.perform(post("/logout").with(ada()).cookie(cookie).param("_csrf", token))
			.andExpect(status().isFound());
	}

	@Test
	void grantsAreTheSignedInUsers() throws Exception {
		given(this.grants.status("u-ada")).willReturn(new Grants(true,
				Map.of("github", true, "cloud-foundry", false), URI.create("https://broker.example.com/grants")));

		this.mvc.perform(get("/api/grants").with(ada()))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.brokerConfigured").value(true))
			.andExpect(jsonPath("$.ready").value(false))
			.andExpect(jsonPath("$.systems.cloud-foundry").value(false))
			.andExpect(jsonPath("$.grantUrl").value("https://broker.example.com/grants"));
	}

	@Test
	void aMissingGrantIsAProblemWithTheBrokersPage() throws Exception {
		given(this.grants.status("u-ada")).willThrow(
				new GrantRequiredException(List.of("cloud-foundry"), URI.create("https://broker.example.com/grants")));

		this.mvc.perform(get("/api/grants").with(ada()))
			.andExpect(status().isForbidden())
			.andExpect(jsonPath("$.code").value("user_delegation_required"))
			.andExpect(jsonPath("$.systems[0]").value("cloud-foundry"))
			.andExpect(jsonPath("$.grantUrl").value("https://broker.example.com/grants"));
	}

	@Test
	void anEndedSessionIsAProblemWithWhereToSignIn() throws Exception {
		given(this.grants.status("u-ada")).willThrow(new SignInRequiredException("Your session has ended"));

		this.mvc.perform(get("/api/grants").with(ada()))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("sign_in_required"))
			.andExpect(jsonPath("$.loginUrl").value("/oauth2/authorization/sso"));
	}

	@Test
	void signingOutNeedsTheCsrfToken() throws Exception {
		this.mvc.perform(post("/logout").with(ada())).andExpect(status().isForbidden());
		this.mvc.perform(post("/logout").with(ada()).with(csrf())).andExpect(status().isFound());
	}

	@Test
	void healthNeedsNoSession() throws Exception {
		this.mvc.perform(get("/actuator/health")).andExpect(status().isOk());
	}

	@Test
	void aUserWhoIsNotOnTheAllowListGetsNoPageAndNoApi() throws Exception {
		this.mvc.perform(get("/api/grants").with(TestIdentity.user("u-mallory"))).andExpect(status().isForbidden());
		// As Angular sends the token. Not csrf(), which leaves the shared context without the cookie.
		this.mvc
			.perform(post("/api/runs").with(TestIdentity.user("u-mallory"))
				.cookie(new Cookie("XSRF-TOKEN", "t"))
				.header("X-XSRF-TOKEN", "t"))
			.andExpect(status().isForbidden());
		for (String page : List.of("/", "/index.html", "/runs", "/runs/42")) {
			this.mvc.perform(get(page).with(TestIdentity.user("u-mallory")))
				.andExpect(status().isForbidden())
				.andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
				.andExpect(content().string(org.hamcrest.Matchers.containsString("mallory@example.com")));
		}
		verifyNoInteractions(this.grants);
	}

	@Test
	void aRefusedUserCanSignOutFromThePageToUseAnotherAccount() throws Exception {
		MvcResult refused = this.mvc.perform(get("/").with(TestIdentity.user("u-mallory"))).andReturn();
		Cookie cookie = refused.getResponse().getCookie("XSRF-TOKEN");
		Matcher token = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"")
			.matcher(refused.getResponse().getContentAsString());

		assertThat(cookie).isNotNull();
		assertThat(token.find()).isTrue();
		this.mvc
			.perform(post("/logout").with(TestIdentity.user("u-mallory")).cookie(cookie).param("_csrf", token.group(1)))
			.andExpect(status().isFound());
	}

	@Test
	void theRefusalEscapesTheEmail() throws Exception {
		this.mvc
			.perform(get("/").with(oidcLogin().clientRegistration(TestIdentity.registration())
				.idToken(token -> token.subject("u-x").claim("email", "<script>@example.com"))))
			.andExpect(status().isForbidden())
			.andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("<script>"))));
	}

	private void adaHasTokens() {
		TestIdentity.signIn(this.clients, "u-ada", "token-ada", Duration.ofMinutes(5));
	}

	private static RequestPostProcessor ada() {
		return oidcLogin().clientRegistration(TestIdentity.registration())
			.idToken(token -> token.subject("u-ada")
				.claim("preferred_username", "ada")
				.claim("name", "Ada Lovelace")
				.claim("email", "ada@example.com")
				.claim("email_verified", true));
	}

}
