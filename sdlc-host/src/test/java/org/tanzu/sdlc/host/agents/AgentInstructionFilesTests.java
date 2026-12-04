package org.tanzu.sdlc.host.agents;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.tanzu.sdlc.contract.Severity;
import org.tanzu.sdlc.host.workspace.RunWorkspace.Diff;
import org.tanzu.sdlc.host.workspace.RunWorkspace.FileChange;

import static org.assertj.core.api.Assertions.assertThat;

class AgentInstructionFilesTests {

	@Test
	void matchesWhatAgentsReadAsInstructionsWhereverItIs() {
		assertThat(List.of("AGENTS.md", "service/AGENTS.md", "CLAUDE.md", "docs/claude.md", ".goosehints",
				".agents/skills/review/SKILL.md", "web/.claude/skills/x/SKILL.md", ".goose/skills/x/SKILL.md",
				".codex/config.toml", ".github/instructions/java.instructions.md",
				".github/copilot-instructions.md"))
			.allMatch(AgentInstructionFiles::matches);
	}

	@Test
	void leavesTheRestOfTheCodeAlone() {
		assertThat(List.of("README.md", "src/main/java/Agents.java", "docs/agents/overview.md", "my.agents/notes.md",
				".github/workflows/ci.yml"))
			.noneMatch(AgentInstructionFiles::matches);
	}

	@Test
	void reportsEachInstructionFileTheChangeTouchesWithoutBlockingIt() {
		Diff change = new Diff("base", List.of(new FileChange("Payment.java", "add", 1, 0),
				new FileChange(".agents/skills/org-standards/SKILL.md", "modify", 3, 1)), "");

		assertThat(AgentInstructionFiles.findings(change)).singleElement().satisfies(finding -> {
			assertThat(finding.file()).isEqualTo(".agents/skills/org-standards/SKILL.md");
			assertThat(finding.rule()).isEqualTo(AgentInstructionFiles.RULE);
			assertThat(finding.severity()).isEqualTo(Severity.MEDIUM);
			assertThat(finding.title()).contains("(modify)");
		});
	}

}
