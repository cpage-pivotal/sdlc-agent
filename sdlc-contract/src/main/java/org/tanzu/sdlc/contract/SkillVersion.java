package org.tanzu.sdlc.contract;

import org.jspecify.annotations.Nullable;

/**
 * A skill an agent had, and where it came from.
 *
 * @param name the skill
 * @param commit the commit of the skills' repository it was installed from, absent for
 * a skill that didn't come from one
 */
public record SkillVersion(String name, @Nullable String commit) {

	public SkillVersion {
		Contract.requireText(name, "name");
	}

	/**
	 * The skill and its short commit, e.g. {@code org-standards@8ae7aaf85bd1}.
	 */
	public String describe() {
		String commit = this.commit;
		return (commit == null) ? this.name : this.name + "@" + commit.substring(0, Math.min(12, commit.length()));
	}

}
