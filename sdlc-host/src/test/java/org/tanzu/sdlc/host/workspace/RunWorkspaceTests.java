package org.tanzu.sdlc.host.workspace;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.host.TestHosts;
import org.tanzu.sdlc.host.workspace.RunWorkspace.Commit;
import org.tanzu.sdlc.host.workspace.RunWorkspace.FileChange;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A run's clone against a bare repository standing in for GitHub.
 */
class RunWorkspaceTests {

	private static final PersonIdent ALICE = new PersonIdent("Alice", "alice@example.com");

	private static final GitRemotes FILES = new GitRemotes(List.of("file:"));

	@TempDir
	Path tmp;

	private Repo repo;

	@BeforeEach
	void setUp() {
		this.repo = new Repo("acme/shop", TestHosts.origin(this.tmp.resolve("origin")), "main");
	}

	@Test
	void commitsTheTurnsChangesAsTheUserAndPushesTheBranch() throws IOException {
		RunWorkspace workspace = new RunWorkspace(this.tmp.resolve("run"), FILES);
		workspace.openBranch(this.repo, "sdlc/run-1", GitAuth.anonymous());
		Files.writeString(workspace.repository().resolve("Health.java"), "class Health {}\n");
		Files.delete(workspace.repository().resolve("README.md"));

		Commit commit = workspace.commitAndPush(this.repo, "sdlc/run-1", "Add a health check\n", ALICE,
				GitAuth.anonymous());
		assertThat(commit.committed()).isTrue();
		assertThat(commit.files()).containsExactlyInAnyOrder("Health.java", "README.md");
		assertThat(commit.headSha()).isEqualTo(originRef("refs/heads/sdlc/run-1"));

		Commit again = workspace.commitAndPush(this.repo, "sdlc/run-1", "Nothing\n", ALICE, GitAuth.anonymous());
		assertThat(again.committed()).isFalse();
		assertThat(again.headSha()).isEqualTo(commit.headSha());
	}

	@Test
	void continuesABranchThatIsAlreadyPushed() throws IOException {
		RunWorkspace first = new RunWorkspace(this.tmp.resolve("first"), FILES);
		first.openBranch(this.repo, "sdlc/run-1", GitAuth.anonymous());
		Files.writeString(first.repository().resolve("Health.java"), "class Health {}\n");
		String head = first.commitAndPush(this.repo, "sdlc/run-1", "Add\n", ALICE, GitAuth.anonymous()).headSha();

		// Another host instance, or the same after a restart that lost the clone
		RunWorkspace second = new RunWorkspace(this.tmp.resolve("second"), FILES);
		second.openBranch(this.repo, "sdlc/run-1", GitAuth.anonymous());
		assertThat(second.head()).isEqualTo(head);
		assertThat(second.repository().resolve("Health.java")).exists();
	}

	@Test
	void checksOutACommitForReviewAndDiffsItAgainstTheBase() throws IOException {
		RunWorkspace coder = new RunWorkspace(this.tmp.resolve("coder"), FILES);
		coder.openBranch(this.repo, "sdlc/run-1", GitAuth.anonymous());
		Files.writeString(coder.repository().resolve("App.java"), "class App { int port = 8080; }\n");
		String head = coder.commitAndPush(this.repo, "sdlc/run-1", "Port\n", ALICE, GitAuth.anonymous()).headSha();

		RunWorkspace reviewer = new RunWorkspace(this.tmp.resolve("reviewer"), FILES);
		reviewer.checkout(this.repo, head, GitAuth.anonymous());
		assertThat(reviewer.head()).isEqualTo(head);

		// A leftover change is dropped by the next checkout
		Files.writeString(reviewer.repository().resolve("Stray.java"), "x");
		reviewer.checkout(this.repo, head, GitAuth.anonymous());
		assertThat(reviewer.repository().resolve("Stray.java")).doesNotExist();

		RunWorkspace.Diff diff = reviewer.diffAgainstBase("main", 10_000);
		assertThat(diff.files()).containsExactly(new FileChange("App.java", "modify", 1, 1));
		assertThat(diff.patch()).contains("App.java", "+class App { int port = 8080; }", "-class App {}");

		// Too long to send: the files are listed only
		RunWorkspace.Diff tooLong = reviewer.diffAgainstBase("main", 20);
		assertThat(tooLong.patch()).isNull();
		assertThat(tooLong.files()).isEqualTo(diff.files());
	}

	@Test
	void diffsACommitAgainstAnEarlierOneOfTheBranch() throws IOException {
		RunWorkspace coder = new RunWorkspace(this.tmp.resolve("coder"), FILES);
		coder.openBranch(this.repo, "sdlc/run-1", GitAuth.anonymous());
		Files.writeString(coder.repository().resolve("Payment.java"), "class Payment {}\n");
		String first = coder.commitAndPush(this.repo, "sdlc/run-1", "Pay\n", ALICE, GitAuth.anonymous()).headSha();
		Files.writeString(coder.repository().resolve("Payment.java"), "class Payment {}\nclass Refund {}\n");
		Files.writeString(coder.repository().resolve("Audit.java"), "class Audit {}\n");
		String second = coder.commitAndPush(this.repo, "sdlc/run-1", "Fix\n", ALICE, GitAuth.anonymous())
			.headSha();

		RunWorkspace reviewer = new RunWorkspace(this.tmp.resolve("reviewer"), FILES);
		reviewer.checkout(this.repo, second, GitAuth.anonymous());
		RunWorkspace.Diff since = reviewer.diffSince(first, 10_000).orElseThrow();
		assertThat(since.from()).isEqualTo(first);
		assertThat(since.files()).containsExactlyInAnyOrder(new FileChange("Audit.java", "add", 1, 0),
				new FileChange("Payment.java", "modify", 1, 0));
		assertThat(since.patch()).contains("+class Refund {}").doesNotContain("+class Payment {}");

		assertThat(reviewer.diffSince(second, 10_000)).hasValueSatisfying(d -> assertThat(d.isEmpty()).isTrue());
		// Unknown here, or not an ancestor of the commit checked out: no diff to send
		assertThat(reviewer.diffSince("0123456789abcdef0123456789abcdef01234567", 10_000)).isEmpty();
		reviewer.checkout(this.repo, first, GitAuth.anonymous());
		assertThat(reviewer.diffSince(second, 10_000)).isEmpty();
	}

	@Test
	void runsNoHooksFromTheRepository() throws IOException {
		RunWorkspace workspace = new RunWorkspace(this.tmp.resolve("run"), FILES);
		workspace.openBranch(this.repo, "sdlc/run-1", GitAuth.anonymous());
		Path hook = workspace.repository().resolve(".git/hooks/pre-commit");
		Files.createDirectories(hook.getParent());
		Path marker = this.tmp.resolve("hook-ran");
		Files.writeString(hook, "#!/bin/sh\ntouch " + marker + "\nexit 1\n");
		hook.toFile().setExecutable(true);
		Files.writeString(workspace.repository().resolve("Health.java"), "class Health {}\n");

		assertThat(workspace.commitAndPush(this.repo, "sdlc/run-1", "Add\n", ALICE, GitAuth.anonymous()).committed())
			.isTrue();
		assertThat(marker).doesNotExist();
	}

	private String originRef(String ref) throws IOException {
		try (Git git = Git.open(Path.of(URI.create(this.repo.cloneUrl())).toFile())) {
			return git.getRepository().resolve(ref).name();
		}
	}

}
