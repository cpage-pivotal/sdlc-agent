package org.tanzu.sdlc.wire;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.StreamSupport;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.transport.URIish;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * GitHub, for one repository, {@code acme/shop}: its REST API on a local port (the
 * repository, as the orchestrator reads it before a run, and pull requests), and its
 * clone URL a bare repository on disk, which the hosts clone and the coder pushes to.
 */
final class TestGitHub implements AutoCloseable {

	static final String REPOSITORY = "acme/shop";

	private static final JsonMapper json = JsonMapper.builder().build();

	private final HttpServer server;

	private final Path origin;

	final List<PullRequestCall> pullRequests = new CopyOnWriteArrayList<>();

	private TestGitHub(HttpServer server, Path origin) {
		this.server = server;
		this.origin = origin;
	}

	static TestGitHub start(Path directory) {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
			TestGitHub github = new TestGitHub(server, origin(directory));
			server.createContext("/repos/" + REPOSITORY, github::handle);
			server.start();
			return github;
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	String apiUrl() {
		return "http://localhost:" + this.server.getAddress().getPort();
	}

	String cloneUrl() {
		return this.origin.toUri().toString();
	}

	/**
	 * The commit a branch of the origin points at, or null.
	 */
	@Nullable RevCommit commit(String branch) throws IOException {
		try (Git git = Git.open(this.origin.toFile()); RevWalk walk = new RevWalk(git.getRepository())) {
			ObjectId head = git.getRepository().resolve("refs/heads/" + branch);
			return (head != null) ? walk.parseCommit(head) : null;
		}
	}

	/**
	 * The commits of a branch that its base doesn't have, newest first.
	 */
	List<RevCommit> log(String branch, String base) throws IOException {
		try (Git git = Git.open(this.origin.toFile())) {
			return StreamSupport
				.stream(git.log()
					.addRange(git.getRepository().resolve("refs/heads/" + base),
							git.getRepository().resolve("refs/heads/" + branch))
					.call()
					.spliterator(), false)
				.toList();
		}
		catch (GitAPIException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private void handle(HttpExchange exchange) throws IOException {
		String path = exchange.getRequestURI().getPath();
		String method = exchange.getRequestMethod();
		if (method.equals("GET") && path.equals("/repos/" + REPOSITORY)) {
			respond(exchange, 200, Map.of("full_name", REPOSITORY, "default_branch", "main", "clone_url", cloneUrl(),
					"html_url", "https://github.com/" + REPOSITORY, "private", false, "visibility", "public",
					"permissions", Map.of("push", true)));
		}
		else if (method.equals("POST") && path.equals("/repos/" + REPOSITORY + "/pulls")) {
			JsonNode body = json.readTree(exchange.getRequestBody().readAllBytes());
			this.pullRequests.add(new PullRequestCall(exchange.getRequestHeaders().getFirst("Authorization"), body));
			int number = 6 + this.pullRequests.size();
			respond(exchange, 201, Map.of("number", number, "html_url",
					"https://github.com/" + REPOSITORY + "/pull/" + number, "state", "open", "draft", false));
		}
		else {
			respond(exchange, 404, Map.of("message", "Not Found"));
		}
	}

	private static void respond(HttpExchange exchange, int status, Object body) throws IOException {
		byte[] bytes = json.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json");
		exchange.sendResponseHeaders(status, bytes.length);
		try (exchange) {
			exchange.getResponseBody().write(bytes);
		}
	}

	/**
	 * A bare repository with one commit on {@code main}.
	 */
	private static Path origin(Path directory) {
		try {
			Path bare = directory.resolve("shop.git");
			Git.init().setBare(true).setInitialBranch("main").setDirectory(bare.toFile()).call().close();
			Path seed = Files.createDirectories(directory.resolve("seed"));
			try (Git git = Git.init().setInitialBranch("main").setDirectory(seed.toFile()).call()) {
				Files.writeString(seed.resolve("README.md"), "# Shop\n");
				Files.writeString(seed.resolve("App.java"), "class App {}\n");
				git.add().addFilepattern(".").call();
				PersonIdent maintainer = new PersonIdent("Maintainer", "maintainer@example.com");
				git.commit()
					.setMessage("Initial commit")
					.setAuthor(maintainer)
					.setCommitter(maintainer)
					.setSign(false)
					.call();
				git.remoteAdd().setName("origin").setUri(new URIish(bare.toUri().toString())).call();
				git.push().setRemote("origin").add("main").call();
			}
			return bare;
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		catch (GitAPIException | URISyntaxException ex) {
			throw new IllegalStateException(ex);
		}
	}

	@Override
	public void close() {
		this.server.stop(0);
	}

	/**
	 * A pull request GitHub was asked to open.
	 * @param authorization the request's {@code Authorization} header, null when
	 * anonymous
	 */
	record PullRequestCall(@Nullable String authorization, JsonNode body) {

	}

}
