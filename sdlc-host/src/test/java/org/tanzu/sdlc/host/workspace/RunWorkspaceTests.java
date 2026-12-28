package org.tanzu.sdlc.host.workspace;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springaicommunity.acp.harness.config.SkillSpec;
import org.springaicommunity.acp.harness.skill.SkillFetcher;
import org.springaicommunity.acp.harness.skill.SkillInstaller;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.contract.SkillVersion;
import org.tanzu.sdlc.host.TestHosts;
import org.tanzu.sdlc.host.workspace.RunWorkspace.Commit;
import org.tanzu.sdlc.host.workspace.Diff.FileChange;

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

		Diff diff = reviewer.diffAgainstBase("main", 10_000);
		assertThat(diff.files()).containsExactly(new FileChange("App.java", "modify", 1, 1));
		assertThat(diff.patch()).contains("App.java", "+class App { int port = 8080; }", "-class App {}");

		// Too long to send: the files are listed only
		Diff tooLong = reviewer.diffAgainstBase("main", 20);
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
		Diff since = reviewer.diffSince(first, 10_000).orElseThrow();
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
	void aRenamedFileIsOneChangeToReviewAndTwoFilesOfTheCommit() throws IOException {
		RunWorkspace workspace = new RunWorkspace(this.tmp.resolve("run"), FILES);
		workspace.openBranch(this.repo, "sdlc/run-1", GitAuth.anonymous());
		Files.move(workspace.repository().resolve("App.java"), workspace.repository().resolve("Main.java"));

		Commit commit = workspace.commitAndPush(this.repo, "sdlc/run-1", "Rename\n", ALICE, GitAuth.anonymous());
		assertThat(commit.files()).containsExactlyInAnyOrder("App.java", "Main.java");
		assertThat(workspace.diffAgainstBase("main", 10_000).files())
			.containsExactly(new FileChange("Main.java", "rename", 0, 0));
	}

	@Test
	void leavesTheSkillsTheHarnessInstalledOutOfTheCommit() throws IOException {
		RunWorkspace workspace = new RunWorkspace(this.tmp.resolve("run"), FILES);
		workspace.openBranch(this.repo, "sdlc/run-1", GitAuth.anonymous());
		installSkill(workspace, "org-standards");
		// The repository's own skill, which the coder may change like any other file
		Path own = workspace.repository().resolve(".agents/skills/own/SKILL.md");
		Files.createDirectories(own.getParent());
		Files.writeString(own, "---\nname: own\n---\n");
		Files.writeString(workspace.repository().resolve("Health.java"), "class Health {}\n");

		Commit commit = workspace.commitAndPush(this.repo, "sdlc/run-1", "Add\n", ALICE, GitAuth.anonymous());
		assertThat(commit.files()).containsExactlyInAnyOrder("Health.java", ".agents/skills/own/SKILL.md");
		assertThat(workspace.repository().resolve(".agents/skills/org-standards/SKILL.md")).exists();

		// Only the installed skill left: nothing to commit
		assertThat(workspace.commitAndPush(this.repo, "sdlc/run-1", "Nothing\n", ALICE, GitAuth.anonymous())
			.committed()).isFalse();
	}

	@Test
	void keepsTheSkillsTheHarnessInstalledAcrossCheckouts() throws IOException {
		RunWorkspace coder = new RunWorkspace(this.tmp.resolve("coder"), FILES);
		coder.openBranch(this.repo, "sdlc/run-1", GitAuth.anonymous());
		Files.writeString(coder.repository().resolve("App.java"), "class App { int port = 8080; }\n");
		String first = coder.commitAndPush(this.repo, "sdlc/run-1", "Port\n", ALICE, GitAuth.anonymous()).headSha();
		Files.writeString(coder.repository().resolve("App.java"), "class App { int port = 8081; }\n");
		String second = coder.commitAndPush(this.repo, "sdlc/run-1", "Fix\n", ALICE, GitAuth.anonymous())
			.headSha();

		RunWorkspace reviewer = new RunWorkspace(this.tmp.resolve("reviewer"), FILES);
		reviewer.checkout(this.repo, first, GitAuth.anonymous());
		Path skill = installSkill(reviewer, "org-standards");

		// The other reviewer of the commit: the clone is clean, so it is left as it is
		reviewer.checkout(this.repo, first, GitAuth.anonymous());
		assertThat(skill.resolve("SKILL.md")).exists();

		// The next commit: leftovers go, the installed skill stays
		Files.writeString(reviewer.repository().resolve("Stray.java"), "x");
		reviewer.checkout(this.repo, second, GitAuth.anonymous());
		assertThat(reviewer.head()).isEqualTo(second);
		assertThat(reviewer.repository().resolve("Stray.java")).doesNotExist();
		assertThat(skill.resolve("SKILL.md")).exists();
		assertThat(skill.resolve(SkillInstaller.MARKER)).exists();
		assertThat(this.tmp.resolve("reviewer/skills-aside")).doesNotExist();
	}

	@Test
	void saysWhichCommitEachInstalledSkillCameFrom() throws IOException {
		RunWorkspace workspace = new RunWorkspace(this.tmp.resolve("run"), FILES);
		workspace.openBranch(this.repo, "sdlc/run-1", GitAuth.anonymous());
		String sha = "8ae7aaf85bd1283dedb449d7fdb2192e05e27b5a";
		// The harness's own installer, with a fetcher standing in for Git
		SkillFetcher fetcher = (skill, into) -> {
			try {
				Path directory = Files.createDirectories(into.resolve(skill.name()));
				Files.writeString(directory.resolve("SKILL.md"),
						"---\nname: " + skill.name() + "\ndescription: Standards\n---\n");
				return new SkillFetcher.Fetched(directory, sha);
			}
			catch (IOException ex) {
				throw new UncheckedIOException(ex);
			}
		};
		new SkillInstaller(fetcher).install(workspace.repository(),
				List.of(SkillSpec.Git.of(URI.create("https://github.com/acme/standards"), "org-standards")));
		// The repository's own skill isn't one of them
		Path own = workspace.repository().resolve(".agents/skills/own/SKILL.md");
		Files.createDirectories(own.getParent());
		Files.writeString(own, "---\nname: own\n---\n");

		assertThat(workspace.installedSkills()).containsExactly(new SkillVersion("org-standards", sha));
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

	/** A skill as the harness installs it: in the clone, with its marker. */
	private static Path installSkill(RunWorkspace workspace, String name) throws IOException {
		Path skill = SkillInstaller.skillsDirectory(workspace.repository()).resolve(name);
		Files.createDirectories(skill);
		Files.writeString(skill.resolve("SKILL.md"), "---\nname: " + name + "\n---\n");
		Files.writeString(skill.resolve(SkillInstaller.MARKER), "classpath:skills/" + name + "\n");
		return skill;
	}

	private String originRef(String ref) throws IOException {
		try (Git git = Git.open(Path.of(URI.create(this.repo.cloneUrl())).toFile())) {
			return git.getRepository().resolve(ref).name();
		}
	}

}
