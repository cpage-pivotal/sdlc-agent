package org.tanzu.sdlc.pipeline;

import java.security.SecureRandom;
import java.util.regex.Pattern;

/**
 * Run ids: 12 lower-case letters and digits, starting with a letter. They name the run's
 * branch ({@code sdlc/<runId>}, which the coder host creates), its workspace on each
 * host, its A2A context, and its dev app ({@code dev-<repo>-<runId>}, which keeps 12
 * characters of it).
 */
public final class RunIds {

	static final int LENGTH = 12;

	private static final Pattern VALID = Pattern.compile("[a-z][a-z0-9]{" + (LENGTH - 1) + "}");

	private static final String LETTERS = "abcdefghijklmnopqrstuvwxyz";

	private static final String ALPHABET = LETTERS + "0123456789";

	private static final SecureRandom random = new SecureRandom();

	private RunIds() {
	}

	public static String next() {
		StringBuilder id = new StringBuilder(LENGTH);
		id.append(LETTERS.charAt(random.nextInt(LETTERS.length())));
		while (id.length() < LENGTH) {
			id.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
		}
		return id.toString();
	}

	public static boolean isValid(String runId) {
		return runId != null && VALID.matcher(runId).matches();
	}

}
