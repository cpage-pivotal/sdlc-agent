package org.tanzu.sdlc.host.workspace;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.tanzu.agent.a2a.failure.TaskFailedException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class GitRemotesTests {

	private final GitRemotes remotes = new GitRemotes(List.of("https://github.com/"));

	@Test
	void allowsPlainCloneUrlsUnderAPrefix() {
		assertThat(this.remotes.check("https://github.com/acme/shop.git")).isEqualTo("https://github.com/acme/shop.git");
	}

	@Test
	void refusesOtherHostsCredentialsAndTricks() {
		for (String url : List.of("https://gitlab.com/acme/shop.git", "https://github.com.evil.io/acme/shop.git",
				"https://token@github.com/acme/shop.git", "https://github.com/acme/shop.git?x=1",
				"https://github.com/../evil/shop.git", "file:///etc/passwd", "ssh://git@github.com/acme/shop.git")) {
			assertThatExceptionOfType(TaskFailedException.class).as(url)
				.isThrownBy(() -> this.remotes.check(url))
				.satisfies(ex -> assertThat(ex.reason().code()).isEqualTo(GitRemotes.REPOSITORY_NOT_ALLOWED));
		}
	}

}
