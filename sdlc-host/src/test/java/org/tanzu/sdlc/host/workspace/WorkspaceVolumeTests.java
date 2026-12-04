package org.tanzu.sdlc.host.workspace;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.util.unit.DataSize;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class WorkspaceVolumeTests {

	@TempDir
	Path tmp;

	@Test
	void usesTheMountOfABoundBlockStorageVolume() {
		String vcap = """
				{"block-storage": [{"name": "sdlc-coder-workspace", "label": "block-storage",
				  "volume_mounts": [{"container_dir": "/var/vcap/data/abc", "mode": "rw", "device_type": "shared"}]}],
				 "genai": [{"name": "models"}]}""";
		assertThat(WorkspaceVolume.mountedVolume(vcap)).contains(Path.of("/var/vcap/data/abc"));
	}

	@Test
	void fallsBackToTheConfiguredRoot() {
		WorkspaceVolume volume = WorkspaceVolume.resolve("{\"genai\": []}", properties(this.tmp.resolve("root")));
		assertThat(volume.root()).isEqualTo(this.tmp.resolve("root"));
		assertThat(this.tmp.resolve("root/runs")).isDirectory();
		assertThat(this.tmp.resolve("root/cache")).isDirectory();
		assertThat(WorkspaceVolume.mountedVolume(null)).isEmpty();
	}

	@Test
	void keepsRunIdsFromNamingOtherDirectories() {
		WorkspaceVolume volume = WorkspaceVolume.resolve(null, properties(this.tmp));
		assertThat(volume.run("run-1.a_b")).isEqualTo(this.tmp.resolve("runs/run-1.a_b"));
		assertThatIllegalArgumentException().isThrownBy(() -> volume.run("../cache"));
		assertThatIllegalArgumentException().isThrownBy(() -> volume.run("a/b"));
		assertThatIllegalArgumentException().isThrownBy(() -> volume.run(".."));
	}

	private static WorkspaceProperties properties(Path root) {
		return new WorkspaceProperties(root, DataSize.ofGigabytes(2), List.of("https://github.com/"));
	}

}
