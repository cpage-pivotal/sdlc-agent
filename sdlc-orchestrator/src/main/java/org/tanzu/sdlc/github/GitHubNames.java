package org.tanzu.sdlc.github;

import java.util.regex.Pattern;

/**
 * The repository names and git refs that may go into a GitHub API path. Anything else is
 * refused before a URL is built from it, so a name can't reach another endpoint.
 */
public final class GitHubNames {

	private static final Pattern REPOSITORY = Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9-]*)/[A-Za-z0-9._-]+");

	private static final Pattern REF = Pattern.compile("[A-Za-z0-9._/-]+");

	private GitHubNames() {
	}

	/**
	 * @throws IllegalArgumentException unless the name is {@code owner/name}
	 */
	static String repository(String fullName) {
		if (fullName == null || !REPOSITORY.matcher(fullName).matches() || fullName.endsWith("/..")
				|| fullName.endsWith("/.")) {
			throw new IllegalArgumentException("Not a GitHub repository name: '" + fullName + "'");
		}
		return fullName;
	}

	/**
	 * A branch name or commit SHA, as git allows it (and fewer characters).
	 * @throws IllegalArgumentException otherwise
	 */
	public static String ref(String ref) {
		if (ref == null || !REF.matcher(ref).matches() || ref.contains("..") || ref.contains("//")
				|| ref.startsWith("/") || ref.startsWith("-") || ref.endsWith("/") || ref.endsWith(".")
				|| ref.endsWith(".lock")) {
			throw new IllegalArgumentException("Not a git ref: '" + ref + "'");
		}
		return ref;
	}

	/**
	 * The owner of a repository.
	 */
	static String owner(String fullName) {
		return fullName.substring(0, fullName.indexOf('/'));
	}

}
