package org.tanzu.sdlc.host.deploy;

import java.util.Locale;

/**
 * The name of a run's dev app: {@code <prefix><repo>-<run>}, lower case, letters, digits
 * and dashes, short enough that a random route's host name built from it stays under
 * DNS's 63 characters. The same inputs always give the same name, so cleanup finds the
 * app without remembering it.
 */
final class DevApps {

	private static final int REPO_LENGTH = 20;

	private static final int RUN_LENGTH = 12;

	private DevApps() {
	}

	static String name(String prefix, String repoName, String runId) {
		return prefix + part(repoName, REPO_LENGTH) + "-" + part(runId, RUN_LENGTH);
	}

	private static String part(String text, int length) {
		String clean = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
		clean = (clean.length() > length) ? clean.substring(0, length).replaceAll("-+$", "") : clean;
		return clean.isEmpty() ? "x" : clean;
	}

}
