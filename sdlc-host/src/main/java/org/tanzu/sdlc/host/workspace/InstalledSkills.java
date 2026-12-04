package org.tanzu.sdlc.host.workspace;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springaicommunity.acp.harness.skill.SkillInstaller;
import org.tanzu.sdlc.contract.SkillVersion;

/**
 * The skills the agent harness installed into a clone: the directories under
 * {@code .agents/skills/} that carry its {@value SkillInstaller#MARKER} file. The harness
 * puts them in the agent's workspace, which here is the clone of the user's repository,
 * but they are the run's, not the repository's, so the host keeps them out of what it
 * does with the clone's files:
 * <ul>
 * <li>they are listed in the clone's {@code .git/info/exclude}, so the coder's commit
 * leaves them out, and a clone that has only them besides the commit is clean;</li>
 * <li>a checkout moves them aside while it discards the working tree's leftovers, and
 * puts them back: the harness installs them once per run, before the agent starts, and
 * would not install them again;</li>
 * <li>the deployer's source zip leaves them out.</li>
 * </ul>
 * Their markers say which commit each came from, which is how a report says which
 * version of the standards it applied.
 * A skill the repository has itself carries no marker, and none of this touches it.
 */
public final class InstalledSkills {

	private static final Log logger = LogFactory.getLog(InstalledSkills.class);

	private static final String EXCLUDE_BEGIN = "# sdlc-host: the skills the agent harness installed";

	private static final String EXCLUDE_END = "# sdlc-host: end of the installed skills";

	private InstalledSkills() {
	}

	/**
	 * Whether a directory of the clone is a skill the harness installed.
	 */
	public static boolean isInstalled(Path repository, Path directory) {
		Path parent = directory.getParent();
		return parent != null && parent.equals(SkillInstaller.skillsDirectory(repository))
				&& Files.isRegularFile(directory.resolve(SkillInstaller.MARKER), LinkOption.NOFOLLOW_LINKS);
	}

	/**
	 * The installed skills' directories, by name.
	 */
	static List<Path> in(Path repository) throws IOException {
		Path skills = SkillInstaller.skillsDirectory(repository);
		if (!Files.isDirectory(skills, LinkOption.NOFOLLOW_LINKS)) {
			return List.of();
		}
		try (Stream<Path> entries = Files.list(skills)) {
			return entries.filter(d -> Files.isDirectory(d, LinkOption.NOFOLLOW_LINKS) && isInstalled(repository, d))
				.sorted()
				.toList();
		}
	}

	/**
	 * The installed skills, each with the commit its marker names: the harness writes
	 * {@code commit <sha>} on a line of its own for a skill fetched from Git.
	 */
	static List<SkillVersion> versions(Path repository) throws IOException {
		List<SkillVersion> versions = new ArrayList<>();
		for (Path skill : in(repository)) {
			String commit = Files.readAllLines(skill.resolve(SkillInstaller.MARKER))
				.stream()
				.filter(line -> line.startsWith("commit "))
				.map(line -> line.substring("commit ".length()).strip())
				.filter(sha -> !sha.isEmpty())
				.findFirst()
				.orElse(null);
			versions.add(new SkillVersion(skill.getFileName().toString(), commit));
		}
		return List.copyOf(versions);
	}

	/**
	 * Lists the installed skills in the clone's {@code info/exclude}, in place of what an
	 * earlier call listed; the file's other lines are kept.
	 * @param gitDirectory the clone's {@code .git}
	 */
	static void exclude(Path repository, Path gitDirectory) throws IOException {
		Path file = gitDirectory.resolve("info").resolve("exclude");
		List<String> lines = new ArrayList<>();
		if (Files.isRegularFile(file)) {
			boolean listed = false;
			for (String line : Files.readAllLines(file)) {
				if (line.equals(EXCLUDE_BEGIN)) {
					listed = true;
				}
				else if (listed && line.equals(EXCLUDE_END)) {
					listed = false;
				}
				else if (!listed) {
					lines.add(line);
				}
			}
		}
		List<Path> skills = in(repository);
		if (!skills.isEmpty()) {
			lines.add(EXCLUDE_BEGIN);
			for (Path skill : skills) {
				lines.add("/" + pattern(repository.relativize(skill)) + "/");
			}
			lines.add(EXCLUDE_END);
		}
		Files.createDirectories(file.getParent());
		Files.write(file, lines);
	}

	/**
	 * Moves the installed skills out of the clone, into {@code holding} (on the same
	 * volume, so each move is a rename). Anything left in {@code holding} by a move that
	 * was never put back is discarded first.
	 * @return what to put back once the clone is checked out
	 */
	static Aside moveAside(Path repository, Path holding) throws IOException {
		delete(holding);
		List<Path> skills = in(repository);
		if (skills.isEmpty()) {
			return new Aside(repository, holding, List.of());
		}
		Files.createDirectories(holding);
		List<String> moved = new ArrayList<>();
		for (Path skill : skills) {
			String name = skill.getFileName().toString();
			Files.move(skill, holding.resolve(name));
			moved.add(name);
		}
		return new Aside(repository, holding, List.copyOf(moved));
	}

	private static String pattern(Path relative) {
		String path = relative.toString().replace('\\', '/');
		StringBuilder escaped = new StringBuilder(path.length());
		for (char c : path.toCharArray()) {
			if ("\\*?[]!#".indexOf(c) >= 0) {
				escaped.append('\\');
			}
			escaped.append(c);
		}
		return escaped.toString();
	}

	private static void delete(Path path) throws IOException {
		if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
			return;
		}
		try (Stream<Path> tree = Files.walk(path)) {
			for (Path entry : tree.sorted(Comparator.reverseOrder()).toList()) {
				Files.delete(entry);
			}
		}
	}

	/**
	 * Installed skills moved out of a clone.
	 *
	 * @param repository the clone
	 * @param holding where they are
	 * @param names the skills, by directory name
	 */
	record Aside(Path repository, Path holding, List<String> names) {

		/**
		 * Puts the skills back. One whose place the checked-out commit now takes with a
		 * directory of its own is left out: the repository's files win, and the agent
		 * reads that one instead.
		 */
		void restore() {
			try {
				if (this.names.isEmpty()) {
					return;
				}
				Path skills = SkillInstaller.skillsDirectory(this.repository);
				Files.createDirectories(skills);
				for (String name : this.names) {
					Path target = skills.resolve(name);
					if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
						logger.warn("The checked-out commit has its own skill '" + name + "' in " + target
								+ "; the installed one is not put back");
						continue;
					}
					Files.move(this.holding.resolve(name), target);
				}
				delete(this.holding);
			}
			catch (IOException ex) {
				throw new UncheckedIOException(ex);
			}
		}

	}

}
