package org.tanzu.sdlc.github;

import java.net.URI;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tanzu.sdlc.broker.CredentialBroker;
import org.tanzu.sdlc.identity.GrantRequiredException;
import org.tanzu.sdlc.identity.UserCredentials;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * The GitHub calls, each as the user: their broker credential as the bearer.
 */
class GitHubClientTests {

	private static final String API = "https://api.github.com";

	private final UserCredentials credentials = mock(UserCredentials.class);

	private MockRestServiceServer github;

	private GitHubClient client;

	@BeforeEach
	void setUp() {
		RestClient.Builder builder = RestClient.builder();
		this.github = MockRestServiceServer.bindTo(builder).build();
		this.client = new GitHubClient(builder, this.credentials, new GitHubProperties(URI.create(API), 50));
		given(this.credentials.credential("u-ada", "github")).willReturn(Optional.of(
				new CredentialBroker.ResourceAccessToken("gh-ada", null, "Authorization", "Bearer gh-ada", null)));
	}

	@Test
	void listsOpenIssuesAsTheUserLeavingOutPullRequests() {
		this.github
			.expect(requestTo(API + "/repos/octo/demo/issues?state=open&sort=updated&direction=desc&per_page=50"))
			.andExpect(method(HttpMethod.GET))
			.andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer gh-ada"))
			.andExpect(header("X-GitHub-Api-Version", "2022-11-28"))
			.andRespond(withSuccess("""
					[{"number":12,"title":"Greeting is rude","body":"Say hello.","html_url":"https://github.com/octo/demo/issues/12",
					  "user":{"login":"grace"},"labels":[{"name":"bug"}],"updated_at":"2026-12-01T09:30:00Z"},
					 {"number":13,"title":"A pull request","html_url":"https://github.com/octo/demo/pull/13",
					  "user":{"login":"grace"},"labels":[],"pull_request":{"url":"x"}},
					 {"number":14,"title":"No body","body":null,"html_url":"https://github.com/octo/demo/issues/14",
					  "user":{"login":"ada"},"labels":[]}]""", MediaType.APPLICATION_JSON));

		List<Issue> issues = this.client.issues("u-ada", "octo/demo");

		assertThat(issues).extracting(Issue::number).containsExactly(12, 14);
		Issue first = issues.getFirst();
		assertThat(first.title()).isEqualTo("Greeting is rude");
		assertThat(first.body()).isEqualTo("Say hello.");
		assertThat(first.author()).isEqualTo("grace");
		assertThat(first.labels()).containsExactly("bug");
		assertThat(first.updatedAt()).isNotNull();
		assertThat(issues.get(1).body()).isEmpty();
		this.github.verify();
	}

	@Test
	void withoutABrokerCallsAreAnonymous() {
		given(this.credentials.credential("u-ada", "github")).willReturn(Optional.empty());
		this.github.expect(requestTo(API + "/repos/octo/demo/issues/12"))
			.andExpect(headerDoesNotExist(HttpHeaders.AUTHORIZATION))
			.andRespond(withSuccess("""
					{"number":12,"title":"Greeting is rude","html_url":"https://github.com/octo/demo/issues/12",
					 "user":{"login":"grace"},"labels":[]}""", MediaType.APPLICATION_JSON));

		assertThat(this.client.issue("u-ada", "octo/demo", 12).closingReference("octo/demo")).isEqualTo("Closes #12");
	}

	@Test
	void theUserAsGitHubKnowsThem() {
		this.github.expect(requestTo(API + "/user"))
			.andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer gh-ada"))
			.andRespond(withSuccess("""
					{"login":"ada","name":null,"avatar_url":"https://avatars.githubusercontent.com/u/1",
					 "html_url":"https://github.com/ada"}""", MediaType.APPLICATION_JSON));

		GitHubUser user = this.client.user("u-ada");

		assertThat(user).isEqualTo(new GitHubUser("ada", null, "https://avatars.githubusercontent.com/u/1",
				"https://github.com/ada"));
		this.github.verify();
	}

	@Test
	void aRepositorySaysWhetherTheUserMayPush() {
		this.github.expect(requestTo(API + "/repos/octo/demo")).andRespond(withSuccess("""
				{"full_name":"octo/demo","default_branch":"trunk","clone_url":"https://github.com/octo/demo.git",
				 "html_url":"https://github.com/octo/demo","visibility":"private","permissions":{"push":true}}""",
				MediaType.APPLICATION_JSON));

		Repository repository = this.client.repository("u-ada", "octo/demo");

		assertThat(repository.canPush()).isTrue();
		assertThat(repository.visibility()).isEqualTo("private");
		assertThat(repository.repo().baseBranch()).isEqualTo("trunk");
		assertThat(repository.repo().cloneUrl()).isEqualTo("https://github.com/octo/demo.git");
	}

	@Test
	void comparesARunsBranchWithItsBase() {
		this.github.expect(requestTo(API + "/repos/octo/demo/compare/main...sdlc/run-1"))
			.andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer gh-ada"))
			.andRespond(withSuccess("""
					{"status":"ahead","ahead_by":2,"behind_by":0,"total_commits":2,
					 "html_url":"https://github.com/octo/demo/compare/main...sdlc/run-1",
					 "files":[{"filename":"src/App.java","status":"modified","additions":3,"deletions":1,
					           "patch":"@@ -1 +1 @@\\n-hi\\n+hello"},
					          {"filename":"logo.png","previous_filename":"old.png","status":"renamed","additions":0,
					           "deletions":0}]}""", MediaType.APPLICATION_JSON));

		Comparison comparison = this.client.compare("u-ada", "octo/demo", "main", "sdlc/run-1");

		assertThat(comparison.aheadBy()).isEqualTo(2);
		assertThat(comparison.files()).hasSize(2);
		assertThat(comparison.files().getFirst().patch()).contains("+hello");
		assertThat(comparison.files().get(1).patch()).isNull();
		assertThat(comparison.files().get(1).previousFilename()).isEqualTo("old.png");
	}

	@Test
	void opensThePullRequestAsTheUser() {
		this.github.expect(requestTo(API + "/repos/octo/demo/pulls"))
			.andExpect(method(HttpMethod.POST))
			.andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer gh-ada"))
			.andExpect(content().json("""
					{"title":"Say hello","head":"sdlc/run-1","base":"main","body":"Closes #12","draft":false}"""))
			.andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body("""
					{"number":15,"html_url":"https://github.com/octo/demo/pull/15","state":"open","draft":false}"""));

		PullRequest pull = this.client.openPullRequest("u-ada", draft());

		assertThat(pull).isEqualTo(new PullRequest(15, "https://github.com/octo/demo/pull/15", "open", false, true));
	}

	@Test
	void deletesARejectedRunsBranchAsTheUserAndOneAlreadyGoneIsNoError() {
		this.github.expect(requestTo(API + "/repos/octo/demo/git/refs/heads/sdlc/run-1"))
			.andExpect(method(HttpMethod.DELETE))
			.andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer gh-ada"))
			.andRespond(withStatus(HttpStatus.NO_CONTENT));
		this.github.expect(requestTo(API + "/repos/octo/demo/git/refs/heads/sdlc/run-1"))
			.andExpect(method(HttpMethod.DELETE))
			.andRespond(withStatus(HttpStatus.UNPROCESSABLE_CONTENT).contentType(MediaType.APPLICATION_JSON)
				.body("""
						{"message":"Reference does not exist"}"""));

		this.client.deleteBranch("u-ada", "octo/demo", "sdlc/run-1");
		this.client.deleteBranch("u-ada", "octo/demo", "sdlc/run-1");

		this.github.verify();
	}

	@Test
	void openingAgainAnswersThePullRequestAlreadyOpen() {
		this.github.expect(requestTo(API + "/repos/octo/demo/pulls"))
			.andRespond(withStatus(HttpStatus.UNPROCESSABLE_CONTENT).contentType(MediaType.APPLICATION_JSON).body("""
					{"message":"Validation Failed","errors":[{"resource":"PullRequest","code":"custom",
					 "message":"A pull request already exists for octo:sdlc/run-1."}]}"""));
		this.github.expect(requestTo(API + "/repos/octo/demo/pulls?state=open&head=octo:sdlc/run-1&base=main"))
			.andExpect(method(HttpMethod.GET))
			.andRespond(withSuccess("""
					[{"number":15,"html_url":"https://github.com/octo/demo/pull/15","state":"open","draft":false}]""",
					MediaType.APPLICATION_JSON));

		PullRequest pull = this.client.openPullRequest("u-ada", draft());

		assertThat(pull.number()).isEqualTo(15);
		assertThat(pull.created()).isFalse();
	}

	@Test
	void aPullRequestGitHubRefusesIsAnErrorWithItsReason() {
		this.github.expect(requestTo(API + "/repos/octo/demo/pulls"))
			.andRespond(withStatus(HttpStatus.UNPROCESSABLE_CONTENT).contentType(MediaType.APPLICATION_JSON).body("""
					{"message":"Validation Failed","errors":[{"resource":"PullRequest","code":"custom",
					 "message":"No commits between main and sdlc/run-1"}]}"""));
		this.github.expect(requestTo(API + "/repos/octo/demo/pulls?state=open&head=octo:sdlc/run-1&base=main"))
			.andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> this.client.openPullRequest("u-ada", draft()))
			.isInstanceOfSatisfying(GitHubException.class, ex -> assertThat(ex.status()).isEqualTo(422))
			.hasMessageContaining("No commits between main and sdlc/run-1");
	}

	@Test
	void aMissingRepositoryIs404() {
		this.github.expect(requestTo(API + "/repos/octo/gone/issues/1"))
			.andRespond(withStatus(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON)
				.body("{\"message\":\"Not Found\"}"));

		assertThatThrownBy(() -> this.client.issue("u-ada", "octo/gone", 1))
			.isInstanceOfSatisfying(GitHubException.class, ex -> assertThat(ex.status()).isEqualTo(404))
			.hasMessageContaining("Not Found")
			.hasMessageNotContaining("gh-ada");
	}

	@Test
	void aGrantMissingStopsTheCallBeforeGitHub() {
		given(this.credentials.credential("u-ada", "github")).willThrow(
				new GrantRequiredException(List.of("github"), URI.create("https://broker.example.com/grants")));

		assertThatThrownBy(() -> this.client.issues("u-ada", "octo/demo")).isInstanceOf(GrantRequiredException.class);
		this.github.verify();
	}

	@Test
	void namesThatWouldLeaveTheirPathAreRefused() {
		assertThatIllegalArgumentException().isThrownBy(() -> this.client.issues("u-ada", "octo/demo/../../user"));
		assertThatIllegalArgumentException().isThrownBy(() -> this.client.issues("u-ada", "octo/.."));
		assertThatIllegalArgumentException().isThrownBy(() -> this.client.issues("u-ada", "octo"));
		assertThatIllegalArgumentException().isThrownBy(() -> this.client.issues("u-ada", "octo/demo?x=1"));
		assertThatIllegalArgumentException()
			.isThrownBy(() -> this.client.compare("u-ada", "octo/demo", "main", "../../../user"));
		assertThatIllegalArgumentException()
			.isThrownBy(() -> this.client.compare("u-ada", "octo/demo", "main", "a...b"));
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new PullRequestDraft("octo/demo", "sdlc/run-1&base=x", "main", "t", "", false));
		this.github.verify();
	}

	@Test
	void issueReferencesCloseAcrossRepositories() {
		IssueRef ref = IssueRef.parse("https://github.com/octo/tracker/issues/7").orElseThrow();

		assertThat(ref).isEqualTo(new IssueRef("octo/tracker", 7));
		assertThat(ref.closingReference("octo/demo")).isEqualTo("Closes octo/tracker#7");
		assertThat(ref.closingReference("octo/tracker")).isEqualTo("Closes #7");
		assertThat(IssueRef.parse("https://github.com/octo/demo/pull/15")).isEmpty();
		assertThat(IssueRef.parse("not a url")).isEmpty();
	}

	private static PullRequestDraft draft() {
		return new PullRequestDraft("octo/demo", "sdlc/run-1", "main", "Say hello", "Closes #12", false);
	}

}
