package org.tanzu.sdlc.host.agents;

import org.jspecify.annotations.Nullable;

/**
 * How goose titles a tool call, which is all a permission request or an event says of
 * the tool: the tool's name, with its server's before it ({@code cloud-foundry: }) unless
 * it is one of goose's own, then {@code ·} and its main argument if it has one. goose uses
 * another title only when the client asks it to generate them, which acp-spring doesn't.
 */
final class GooseTitles {

	/** What goose puts between a tool and its argument. */
	private static final String ARGUMENT = " \u00b7 ";

	/** goose's shell, whose argument is the command. */
	private static final String SHELL = "shell";

	/** {@code load_skill}, whose argument is the skill's name, or one of its files. */
	private static final String LOAD_SKILL = "load skill";

	private GooseTitles() {
	}

	/** Whether the title is a call of goose's shell. */
	static boolean isShell(@Nullable String title) {
		return title != null && (title.equals(SHELL) || title.startsWith(SHELL + ARGUMENT));
	}

	/** Whether the title is a load of a skill, or of a file of one. */
	static boolean isSkillLoad(String title) {
		return title.startsWith(LOAD_SKILL + ARGUMENT);
	}

	/** The title of a load of the given skill. */
	static String skillLoad(String skill) {
		return LOAD_SKILL + ARGUMENT + skill;
	}

	/**
	 * The tool of the given MCP server that the title is a call of, or null when it is
	 * another's.
	 */
	static @Nullable String toolOf(String server, String title) {
		String prefix = server + ": ";
		if (!title.startsWith(prefix)) {
			return null;
		}
		String call = title.substring(prefix.length());
		int argument = call.indexOf(ARGUMENT);
		return (argument < 0) ? call : call.substring(0, argument);
	}

}
