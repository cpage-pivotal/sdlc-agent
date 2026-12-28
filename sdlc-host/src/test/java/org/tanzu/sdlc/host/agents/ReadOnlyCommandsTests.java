package org.tanzu.sdlc.host.agents;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which shell command lines a reviewer may run: those that only read the clone.
 */
class ReadOnlyCommandsTests {

	@TempDir
	Path dir;

	Path clone;

	@BeforeEach
	void aClone() throws IOException {
		this.clone = Files.createDirectories(this.dir.resolve("clone"));
		Files.createDirectories(this.clone.resolve("src/main/java"));
		Files.writeString(this.clone.resolve("pom.xml"), "<project/>");
		Files.writeString(this.clone.resolve("src/main/java/App.java"), "class App {}");
		Files.writeString(this.dir.resolve("secret.txt"), "outside");
	}

	/** What a security reviewer tried, and was refused, in run m0wdm5su6iwe; and the like. */
	@ParameterizedTest
	@ValueSource(strings = { "git log --oneline -3 && git status --short",
			"git log --oneline -3; git status --short; rg -il \"security|auth\" .",
			"git log --oneline -3; git status --short; echo ---; rg -n \"Secur\" src",
			"cat pom.xml src/main/resources/application.yaml src/main/java/App.java",
			"grep -rn \"security\\|spring-boot-starter-security\" pom.xml src",
			"git --no-pager diff main..HEAD --stat", "git diff HEAD~1 -- src", "git show HEAD^:pom.xml",
			"git log -p --output-indicator-new=+ -1", "find . -name '*.java' -not -path './target/*' | head -20",
			"rg -n 'password' -g '*.yaml' 2>/dev/null | head", "ls -la src/main/java/*", "wc -l src/main/java/*.java",
			"cat src/main/java/App.java | sort | uniq -c", "git branch --show-current", "tail -n 20 pom.xml",
			"echo \"a \\\"quoted\\\" word\"" })
	void readingTheCloneRuns(String line) {
		assertThat(ReadOnlyCommands.refusal(line, this.clone)).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "rm -rf src", "sed -i s/a/b/ pom.xml", "xargs cat", "bash -c ls", "./mvnw test",
			"/bin/cat pom.xml", "FOO=bar ls", "cd .. && cat secret.txt", "cat ../secret.txt", "cat ../*",
			"ls .*", "cat ~/.ssh/id_rsa", "ls ~", "echo $(id)", "echo \"$HOME\"", "echo `id`", "echo $HOME",
			"git log > log.txt", "ls 2>errors.txt", "cat < pom.xml", "sleep 1 &", "ls |& cat", "ls (src)",
			"ls {src,..}", "ls # '\nrm -rf src\n'", "ls 'unclosed", "ls \\; rm -rf src",
			"git -c core.pager=sh log", "git -C .. log", "git push", "git checkout main", "git branch -D main",
			"git diff --output=out.txt", "git diff --outp=out.txt", "git diff --no-index pom.xml ../secret.txt",
			"git diff --ext-diff", "git grep -O foo", "git", "find . -delete", "find . -exec cat",
			"find -L . -name x", "rg --pre cat foo", "rg -L foo", "rg -zn foo", "grep -R foo .",
			"sort -o out.txt pom.xml", "sort --out=out.txt pom.xml", "tail -f pom.xml", "uniq pom.xml out.txt",
			"tree -o out.txt", "" })
	void anythingElseIsRefused(String line) {
		assertThat(ReadOnlyCommands.refusal(line, this.clone)).isPresent();
	}

	@Test
	void aFileOutsideTheCloneIsRefusedByItsPathOrAnOptionsValue() {
		String secret = this.dir.resolve("secret.txt").toString();

		assertThat(ReadOnlyCommands.refusal("cat " + secret, this.clone)).hasValueSatisfying(
				reason -> assertThat(reason).contains("outside the clone"));
		assertThat(ReadOnlyCommands.refusal("grep -f" + secret + " -r src", this.clone)).isPresent();
		assertThat(ReadOnlyCommands.refusal("rg --ignore-file=" + secret + " foo", this.clone)).isPresent();
		assertThat(ReadOnlyCommands.refusal("cat " + this.clone.resolve("pom.xml"), this.clone)).isEmpty();
	}

	/**
	 * git diff compares two files as they are when one is outside the repository, without
	 * being told {@code --no-index}.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "git diff /dev/null ../secret.txt", "git diff pom.xml ../secret.txt",
			"git diff -- /dev/null ../secret.txt", "git diff pom.xml ../secret*", "git --no-pager diff pom.xml ../secret.txt",
			"git blame --contents ../secret.txt pom.xml", "git blame --contents=../secret.txt pom.xml",
			"git grep -f ../secret.txt", "git grep -f../secret.txt" })
	void gitIsRefusedAFileOutsideTheClone(String line) {
		assertThat(ReadOnlyCommands.refusal(line, this.clone))
			.hasValueSatisfying(reason -> assertThat(reason).contains("outside the clone"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "git diff HEAD -- pom.xml src/main/java/*.java", "git log --since=2.weeks -- src",
			"git show HEAD:src/main/java/App.java", "git blame -L 1,20 pom.xml", "git grep -n \"/dev/null-ish\" -- src",
			"git ls-files '*.java'", "git diff --stat origin/main...HEAD" })
	void gitReadsTheClone(String line) {
		assertThat(ReadOnlyCommands.refusal(line, this.clone)).isEmpty();
	}

	@Test
	void aLinkOutOfTheCloneIsRefusedNamedOrGlobbed() throws IOException {
		Files.createSymbolicLink(this.clone.resolve("src/main/java/leak.txt"), this.dir.resolve("secret.txt"));

		assertThat(ReadOnlyCommands.refusal("cat src/main/java/leak.txt", this.clone)).isPresent();
		assertThat(ReadOnlyCommands.refusal("cat src/main/java/*", this.clone)).isPresent();
		assertThat(ReadOnlyCommands.refusal("cat src/*/*/*", this.clone)).isPresent();
		assertThat(ReadOnlyCommands.refusal("cat src/main/java/App.java", this.clone)).isEmpty();
	}

	@Test
	void aPatternThatIsNoFileIsNotAPath() {
		assertThat(ReadOnlyCommands.refusal("grep -rn \"/api/deliveries\" src", this.clone)).isEmpty();
		assertThat(ReadOnlyCommands.refusal("rg -n /etc/not-a-file src", this.clone)).isEmpty();
	}

}
