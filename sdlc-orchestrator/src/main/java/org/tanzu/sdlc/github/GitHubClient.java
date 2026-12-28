package org.tanzu.sdlc.github;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.broker.CredentialBroker;
import org.tanzu.sdlc.contract.BrokerSystems;
import org.tanzu.sdlc.identity.UserCredentials;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * The GitHub REST calls a run makes, each as the user: with their own GitHub credential
 * from the credential broker, asked for on every call. Without a broker the calls are
 * anonymous.
 *
 * <p>
 * Repository names and refs are checked before they go into a URL ({@link GitHubNames}).
 */
public class GitHubClient {

	static final String SYSTEM = BrokerSystems.GITHUB;

	private static final String API_VERSION = "2022-11-28";

	private static final ObjectMapper JSON = new ObjectMapper();

	private final RestClient client;

	private final UserCredentials credentials;

	private final GitHubProperties properties;

	public GitHubClient(RestClient.Builder builder, UserCredentials credentials, GitHubProperties properties) {
		this.client = builder.clone()
			.defaultHeader(HttpHeaders.ACCEPT, "application/vnd.github+json")
			.defaultHeader("X-GitHub-Api-Version", API_VERSION)
			.defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
				throw new GitHubException(response.getStatusCode().value(),
						"GitHub answered " + response.getStatusCode().value() + " to " + request.getMethod() + " "
								+ request.getURI().getPath() + message(response.getBody().readAllBytes()));
			})
			.build();
		this.credentials = credentials;
		this.properties = properties;
	}

	/**
	 * A repository, with whether the user may push to it.
	 */
	public Repository repository(String userId, String fullName) {
		JsonNode repo = get(userId, "/repos/" + GitHubNames.repository(fullName));
		return new Repository(repo.path("full_name").asString(fullName), repo.path("default_branch").asString("main"),
				repo.path("clone_url").asString(), repo.path("html_url").asString(),
				repo.path("visibility").asString(repo.path("private").asBoolean() ? "private" : "public"),
				repo.path("permissions").path("push").asBoolean(false));
	}

	/**
	 * The user themselves, as GitHub knows them by their credential.
	 * @throws GitHubException 401 without a credential (no broker)
	 */
	public GitHubUser user(String userId) {
		JsonNode user = get(userId, "/user");
		return new GitHubUser(user.path("login").asString(), text(user, "name"), user.path("avatar_url").asString(),
				user.path("html_url").asString());
	}

	/**
	 * The repository's open issues, most recently updated first; pull requests, which the
	 * same endpoint lists, are left out.
	 */
	public List<Issue> issues(String userId, String fullName) {
		JsonNode page = get(userId, "/repos/" + GitHubNames.repository(fullName)
				+ "/issues?state=open&sort=updated&direction=desc&per_page=" + this.properties.maxIssues());
		List<Issue> issues = new ArrayList<>();
		for (JsonNode issue : page) {
			if (!issue.has("pull_request")) {
				issues.add(issue(fullName, issue));
			}
		}
		return issues;
	}

	/**
	 * One issue.
	 * @throws GitHubException 404 if it doesn't exist, or is a pull request
	 */
	public Issue issue(String userId, String fullName, int number) {
		JsonNode issue = get(userId, "/repos/" + GitHubNames.repository(fullName) + "/issues/" + number);
		if (issue.has("pull_request")) {
			throw new GitHubException(404, "#" + number + " in " + fullName + " is a pull request, not an issue");
		}
		return issue(fullName, issue);
	}

	/**
	 * What {@code head} changes against {@code base}: the commits since their merge base
	 * and the files they touch, with each file's patch.
	 * @param base a branch or commit
	 * @param head a branch or commit
	 */
	public Comparison compare(String userId, String fullName, String base, String head) {
		JsonNode comparison = get(userId, "/repos/" + GitHubNames.repository(fullName) + "/compare/"
				+ GitHubNames.ref(base) + "..." + GitHubNames.ref(head));
		List<Comparison.ChangedFile> files = new ArrayList<>();
		for (JsonNode file : comparison.path("files")) {
			files.add(new Comparison.ChangedFile(file.path("filename").asString(), text(file, "previous_filename"),
					file.path("status").asString(), file.path("additions").asInt(), file.path("deletions").asInt(),
					text(file, "patch")));
		}
		return new Comparison(base, head, comparison.path("status").asString(), comparison.path("ahead_by").asInt(),
				comparison.path("behind_by").asInt(), comparison.path("total_commits").asInt(),
				comparison.path("html_url").asString(), files);
	}

	/**
	 * Opens the pull request, as the user. If one is open already for the same head and
	 * base, that one is answered instead, so that opening is safe to repeat.
	 */
	public PullRequest openPullRequest(String userId, PullRequestDraft draft) {
		String pulls = "/repos/" + draft.repository() + "/pulls";
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("title", draft.title());
		body.put("head", draft.head());
		body.put("base", draft.base());
		body.put("body", draft.body());
		body.put("draft", draft.draft());
		try {
			JsonNode created = call(userId, this.client.post().uri(uri(pulls)).contentType(MediaType.APPLICATION_JSON)
				.body(body));
			return pullRequest(created, true);
		}
		catch (GitHubException ex) {
			if (ex.status() != 422) {
				throw ex;
			}
			return open(userId, draft).orElseThrow(() -> ex);
		}
	}

	/**
	 * Deletes a branch, as the user. A branch already gone is no error.
	 */
	public void deleteBranch(String userId, String fullName, String branch) {
		try {
			this.client.delete()
				.uri(uri("/repos/" + fullName + "/git/refs/heads/" + branch))
				.headers(as(userId))
				.retrieve()
				.toBodilessEntity();
		}
		catch (GitHubException ex) {
			// GitHub answers 422 "Reference does not exist" for a branch that is gone
			if (ex.status() != 404 && ex.status() != 422) {
				throw ex;
			}
		}
	}

	private Optional<PullRequest> open(String userId, PullRequestDraft draft) {
		JsonNode existing = get(userId, "/repos/" + draft.repository() + "/pulls?state=open&head="
				+ GitHubNames.owner(draft.repository()) + ":" + draft.head() + "&base=" + draft.base());
		for (JsonNode pull : existing) {
			return Optional.of(pullRequest(pull, false));
		}
		return Optional.empty();
	}

	private JsonNode get(String userId, String path) {
		return call(userId, this.client.get().uri(uri(path)));
	}

	private JsonNode call(String userId, RestClient.RequestHeadersSpec<?> request) {
		JsonNode body = request.headers(as(userId)).retrieve().body(JsonNode.class);
		if (body == null) {
			throw new GitHubException(502, "GitHub answered without a body");
		}
		return body;
	}

	/**
	 * The user's GitHub credential, if there is a broker.
	 */
	private Consumer<HttpHeaders> as(String userId) {
		Optional<CredentialBroker.ResourceAccessToken> credential = this.credentials.credential(userId, SYSTEM);
		return headers -> credential.ifPresent(token -> headers.setBearerAuth(token.token()));
	}

	private URI uri(String path) {
		String base = this.properties.apiUrl().toString();
		return URI.create((base.endsWith("/") ? base.substring(0, base.length() - 1) : base) + path);
	}

	private static Issue issue(String fullName, JsonNode issue) {
		List<String> labels = new ArrayList<>();
		issue.path("labels").forEach(label -> labels.add(label.path("name").asString()));
		String updated = text(issue, "updated_at");
		return new Issue(fullName, issue.path("number").asInt(), issue.path("title").asString(),
				issue.path("body").asString(""), issue.path("html_url").asString(),
				issue.path("user").path("login").asString(""), labels,
				(updated != null) ? Instant.parse(updated) : null);
	}

	private static PullRequest pullRequest(JsonNode pull, boolean created) {
		return new PullRequest(pull.path("number").asInt(), pull.path("html_url").asString(),
				pull.path("state").asString(), pull.path("draft").asBoolean(false), created);
	}

	private static @Nullable String text(JsonNode node, String field) {
		JsonNode value = node.path(field);
		return (value.isString()) ? value.asString() : null;
	}

	/**
	 * GitHub's own message from an error's body, with the messages of its validation
	 * errors (a 422's reason).
	 */
	static String message(byte[] body) {
		try {
			JsonNode error = JSON.readTree(body);
			StringBuilder message = new StringBuilder(error.path("message").asString(""));
			for (JsonNode detail : error.path("errors")) {
				String text = detail.path("message").asString("");
				if (!text.isEmpty()) {
					message.append((message.isEmpty()) ? "" : "; ").append(text);
				}
			}
			String text = message.toString();
			return text.isEmpty() ? "" : ": " + text.substring(0, Math.min(text.length(), 500));
		}
		catch (RuntimeException ex) {
			return "";
		}
	}

}
