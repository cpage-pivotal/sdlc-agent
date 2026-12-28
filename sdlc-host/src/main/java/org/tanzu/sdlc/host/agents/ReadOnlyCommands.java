package org.tanzu.sdlc.host.agents;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Whether a shell command line only reads the run's clone: what a reviewer, which may
 * change nothing, is let run.
 *
 * <p>
 * goose runs a command line with {@code bash -c} in the clone. A line passes when every
 * command in it is on a short list of read-only commands, with none of the options that
 * would make one write a file, run another program or follow a link out of the clone, and
 * every file it names is in the clone. Anything this can't read with certainty is
 * refused: an expansion ({@code $}, backquotes), a redirect other than discarding errors,
 * a subshell, a background job, an escape outside quotes. So is {@code cd}, which would
 * move what the paths are relative to.
 *
 * <p>
 * The paths are checked on the disk: a word that names an existing file must resolve,
 * through any link, inside the clone. A glob must have no link out of the clone within
 * its reach. The recursive commands don't follow the links they find, and the options
 * that make them are refused. git's arguments are checked as paths too: besides the
 * options that point it elsewhere ({@code -C}, {@code --git-dir}, {@code --no-index}),
 * {@code git diff} compares two files as they are when one is outside the repository, and
 * {@code git blame --contents} prints any file it is given.
 */
final class ReadOnlyCommands {

	/**
	 * What a command may not be given.
	 * @param longOptions long options refused, and any abbreviation of them, which GNU
	 * tools accept
	 * @param shortFlags single-letter options refused, alone or in a cluster
	 * @param words other words refused (find's actions)
	 * @param maxOperands how many words other than options it may have, or -1
	 */
	private record Rule(Set<String> longOptions, String shortFlags, Set<String> words, int maxOperands) {

		static Rule any() {
			return new Rule(Set.of(), "", Set.of(), -1);
		}

		static Rule refusing(String shortFlags, String... longOptions) {
			return new Rule(Set.of(longOptions), shortFlags, Set.of(), -1);
		}

	}

	/** The commands a line may run, and what each may not be given. */
	private static final Map<String, Rule> COMMANDS = Map.ofEntries(Map.entry("cat", Rule.any()),
			Map.entry("head", Rule.any()), Map.entry("tail", Rule.refusing("fF", "--follow")),
			Map.entry("ls", Rule.refusing("L", "--dereference")), Map.entry("tree", Rule.refusing("oRl")),
			Map.entry("wc", Rule.refusing("", "--files0-from")),
			Map.entry("grep", Rule.refusing("R", "--dereference-recursive")),
			Map.entry("rg",
					Rule.refusing("zL", "--pre", "--pre-glob", "--search-zip", "--follow", "--hostname-bin")),
			Map.entry("find",
					new Rule(Set.of(), "",
							Set.of("-exec", "-execdir", "-ok", "-okdir", "-delete", "-fprint", "-fprint0",
									"-fprintf", "-fls", "-L", "-follow"),
							-1)),
			Map.entry("sort", Rule.refusing("oT", "--output", "--compress-program", "--temporary-directory",
					"--files0-from")),
			Map.entry("uniq", new Rule(Set.of(), "", Set.of(), 1)), Map.entry("cut", Rule.any()),
			Map.entry("nl", Rule.any()), Map.entry("tr", Rule.any()), Map.entry("du", Rule.refusing("L",
					"--dereference", "--files0-from")),
			Map.entry("stat", Rule.any()), Map.entry("echo", Rule.any()), Map.entry("pwd", Rule.any()),
			Map.entry("basename", Rule.any()), Map.entry("dirname", Rule.any()), Map.entry("realpath", Rule.any()));

	/** The git commands a line may run: each only reads the repository. */
	private static final Set<String> GIT_COMMANDS = Set.of("log", "show", "diff", "status", "blame", "grep",
			"ls-files", "ls-tree", "cat-file", "rev-parse", "rev-list", "describe", "merge-base", "shortlog",
			"branch");

	/**
	 * Options no git command may be given: they write a file, run a program, or read
	 * outside the repository.
	 */
	private static final Set<String> GIT_REFUSED = Set.of("--output", "--ext-diff", "--textconv", "--filters",
			"--no-index", "--open-files-in-pager");

	/** The only options {@code git branch} may have: those that list. */
	private static final Set<String> GIT_BRANCH_LISTING = Set.of("-a", "--all", "-r", "--remotes", "-v", "-vv",
			"--verbose", "--list", "--show-current");

	private ReadOnlyCommands() {
	}

	/**
	 * Why the command line is refused, or empty when it only reads the clone.
	 * @param workspace the clone, which goose runs commands in
	 */
	static Optional<String> refusal(String line, Path workspace) {
		List<List<Word>> commands;
		try {
			commands = Line.parse(line);
		}
		catch (Refused ex) {
			return Optional.of(ex.getMessage());
		}
		if (commands.isEmpty()) {
			return Optional.of("no command");
		}
		Path root;
		try {
			root = workspace.toRealPath();
		}
		catch (IOException ex) {
			return Optional.of("the clone is not there");
		}
		for (List<Word> command : commands) {
			Optional<String> refusal = refusal(command, root);
			if (refusal.isPresent()) {
				return refusal;
			}
		}
		return Optional.empty();
	}

	private static Optional<String> refusal(List<Word> command, Path root) {
		String name = command.getFirst().text();
		List<Word> args = command.subList(1, command.size());
		if (name.equals("git")) {
			return gitRefusal(args, root);
		}
		Rule rule = COMMANDS.get(name);
		if (rule == null) {
			return Optional.of("`" + name + "` is not one of the read-only commands");
		}
		int operands = 0;
		boolean options = true;
		for (Word arg : args) {
			String text = arg.text();
			if (options && text.equals("--")) {
				options = false;
				continue;
			}
			boolean option = options && text.startsWith("-") && text.length() > 1;
			Optional<String> refusal = option ? optionRefusal(name, rule, text) : Optional.empty();
			if (refusal.isEmpty() && rule.words().contains(text)) {
				refusal = Optional.of("`" + name + " " + text + "` is refused");
			}
			if (refusal.isEmpty()) {
				refusal = pathRefusal(arg, option, root);
			}
			if (refusal.isPresent()) {
				return refusal;
			}
			if (!option && rule.maxOperands() >= 0 && ++operands > rule.maxOperands()) {
				return Optional.of("`" + name + "` with more than " + rule.maxOperands() + " operand writes a file");
			}
		}
		return Optional.empty();
	}

	private static Optional<String> optionRefusal(String command, Rule rule, String option) {
		if (option.startsWith("--")) {
			String name = option.contains("=") ? option.substring(0, option.indexOf('=')) : option;
			boolean refused = name.length() > 2 && rule.longOptions().stream().anyMatch(r -> r.startsWith(name));
			return refused ? Optional.of("`" + command + " " + name + "` is refused") : Optional.empty();
		}
		if (rule.words().isEmpty()) {
			for (char flag : option.substring(1).toCharArray()) {
				if (rule.shortFlags().indexOf(flag) >= 0) {
					return Optional.of("`" + command + " -" + flag + "` is refused");
				}
			}
		}
		return Optional.empty();
	}

	private static Optional<String> gitRefusal(List<Word> args, Path root) {
		int i = 0;
		while (i < args.size() && args.get(i).text().equals("--no-pager")) {
			i++;
		}
		if (i == args.size()) {
			return Optional.of("`git` needs one of its read-only commands");
		}
		String command = args.get(i).text();
		if (command.startsWith("-")) {
			return Optional.of("`git " + command + "` is refused: only --no-pager may come before the command");
		}
		if (!GIT_COMMANDS.contains(command)) {
			return Optional.of("`git " + command + "` is not one of git's read-only commands");
		}
		boolean options = true;
		for (Word arg : args.subList(i + 1, args.size())) {
			String text = arg.text();
			if (options && text.equals("--")) {
				options = false;
				continue;
			}
			Optional<String> refusal = options ? gitOptionRefusal(command, text) : Optional.empty();
			if (refusal.isEmpty()) {
				refusal = pathRefusal(arg, options && text.startsWith("-") && text.length() > 1, root);
			}
			if (refusal.isPresent()) {
				return refusal;
			}
		}
		return Optional.empty();
	}

	private static Optional<String> gitOptionRefusal(String command, String arg) {
		if (command.equals("branch") && !GIT_BRANCH_LISTING.contains(arg)) {
			return Optional.of("`git branch` may only list branches");
		}
		if (arg.startsWith("--")) {
			String name = arg.contains("=") ? arg.substring(0, arg.indexOf('=')) : arg;
			if (name.length() > 2 && GIT_REFUSED.stream().anyMatch(r -> r.startsWith(name))) {
				return Optional.of("`git " + command + " " + name + "` is refused");
			}
		}
		else if (command.equals("grep") && arg.startsWith("-") && arg.indexOf('O') > 0) {
			return Optional.of("`git grep -O` is refused");
		}
		return Optional.empty();
	}

	/**
	 * Refuses a word that names a file outside the clone: itself, the value of an option
	 * ({@code --file=x}, {@code -fx}), or the files a glob reaches.
	 */
	private static Optional<String> pathRefusal(Word word, boolean option, Path root) {
		List<String> candidates = new ArrayList<>();
		String text = word.text();
		if (!option) {
			candidates.add(text);
		}
		else if (text.startsWith("--")) {
			if (text.contains("=")) {
				candidates.add(text.substring(text.indexOf('=') + 1));
			}
		}
		else if (text.length() > 2) {
			candidates.add(text.substring(2));
		}
		for (String candidate : candidates) {
			if (candidate.isEmpty()) {
				continue;
			}
			Optional<String> refusal = word.glob() ? globRefusal(candidate, root) : fileRefusal(candidate, root);
			if (refusal.isPresent()) {
				return refusal;
			}
		}
		return Optional.empty();
	}

	private static Optional<String> fileRefusal(String name, Path root) {
		Path path;
		try {
			path = root.resolve(name);
		}
		catch (InvalidPathException ex) {
			return Optional.of("`" + name + "` is not a path");
		}
		if (!Files.exists(path)) {
			// Nothing to read: a pattern, a revision, a number
			return Optional.empty();
		}
		return inside(path, root) ? Optional.empty() : Optional.of("`" + name + "` is outside the clone");
	}

	/**
	 * A glob reads what it matches: its fixed directory must be in the clone, no part of
	 * it after that may match {@code ..}, and no link within its reach may lead out.
	 */
	private static Optional<String> globRefusal(String pattern, Path root) {
		String[] parts = pattern.split("/", -1);
		int fixed = 0;
		while (fixed < parts.length && !hasGlob(parts[fixed])) {
			fixed++;
		}
		for (int i = fixed; i < parts.length; i++) {
			if (parts[i].equals("..") || (parts[i].startsWith(".") && hasGlob(parts[i]))) {
				return Optional.of("`" + pattern + "` could match outside the clone");
			}
		}
		String base = String.join("/", List.of(parts).subList(0, fixed));
		if (base.isEmpty()) {
			base = pattern.startsWith("/") ? "/" : ".";
		}
		Path dir;
		try {
			dir = root.resolve(base);
		}
		catch (InvalidPathException ex) {
			return Optional.of("`" + pattern + "` is not a path");
		}
		if (!Files.isDirectory(dir)) {
			return Optional.empty();
		}
		if (!inside(dir, root)) {
			return Optional.of("`" + pattern + "` is outside the clone");
		}
		try (Stream<Path> reach = Files.walk(dir, parts.length - fixed)) {
			Optional<Path> out = reach.filter(Files::isSymbolicLink).filter(p -> !inside(p, root)).findFirst();
			return out.map(p -> "`" + pattern + "` reaches a link out of the clone");
		}
		catch (IOException | UncheckedIOException ex) {
			return Optional.of("`" + pattern + "` could not be checked");
		}
	}

	private static boolean hasGlob(String part) {
		return part.indexOf('*') >= 0 || part.indexOf('?') >= 0 || part.indexOf('[') >= 0;
	}

	/** Whether the path, with every link resolved, is in the clone; a broken link reads nothing. */
	private static boolean inside(Path path, Path root) {
		try {
			return path.toRealPath().startsWith(root);
		}
		catch (IOException ex) {
			return !Files.exists(path);
		}
	}

	/**
	 * A word of a command line, as bash would pass it, and whether bash would expand it as
	 * a glob.
	 */
	record Word(String text, boolean glob) {
	}

	/** A line refused while reading it. */
	private static final class Refused extends Exception {

		Refused(String reason) {
			super(reason, null, false, false);
		}

	}

	/**
	 * Reads a command line as bash would, for the part of bash a read-only command needs:
	 * words, single and double quotes, the separators {@code ;}, {@code &&},
	 * {@code ||}, {@code |} and newlines, and {@code 2>/dev/null} or {@code 2>&1}.
	 * Anything else that bash would treat specially is refused.
	 */
	private static final class Line {

		/** Characters that mean nothing to bash outside quotes. */
		private static final String PLAIN = "-_./=:,@+%^!]";

		private final String line;

		private final List<List<Word>> commands = new ArrayList<>();

		private List<Word> command = new ArrayList<>();

		private final StringBuilder word = new StringBuilder();

		private boolean inWord;

		private boolean glob;

		private int at;

		private Line(String line) {
			this.line = line;
		}

		static List<List<Word>> parse(String line) throws Refused {
			Line parser = new Line(line);
			parser.read();
			return parser.commands;
		}

		private void read() throws Refused {
			while (this.at < this.line.length()) {
				char c = this.line.charAt(this.at);
				switch (c) {
					case ' ', '\t' -> endWord();
					case '\n', ';' -> endCommand();
					case '&' -> {
						if (!next('&')) {
							throw new Refused("`&` would run a command in the background");
						}
						this.at++;
						endCommand();
					}
					case '|' -> {
						if (next('&')) {
							throw new Refused("`|&` is refused");
						}
						if (next('|')) {
							this.at++;
						}
						endCommand();
					}
					case '>' -> discardErrors();
					case '\'' -> singleQuoted();
					case '"' -> doubleQuoted();
					case '*', '?', '[' -> {
						this.glob = true;
						append(c);
					}
					case '~' -> {
						if (this.word.isEmpty() || "=:".indexOf(this.word.charAt(this.word.length() - 1)) >= 0) {
							throw new Refused("`~` would expand to a home directory");
						}
						append(c);
					}
					default -> {
						if (!Character.isLetterOrDigit(c) || c > 127) {
							if (PLAIN.indexOf(c) < 0) {
								throw new Refused("`" + c + "` outside quotes is refused");
							}
						}
						append(c);
					}
				}
				this.at++;
			}
			endCommand();
		}

		private boolean next(char c) {
			return this.at + 1 < this.line.length() && this.line.charAt(this.at + 1) == c;
		}

		private void append(char c) {
			this.word.append(c);
			this.inWord = true;
		}

		/** {@code 2>/dev/null} and {@code 2>&1}, which write nothing; no other redirect. */
		private void discardErrors() throws Refused {
			boolean errors = this.inWord && !this.glob && this.word.toString().equals("2");
			String rest = this.line.substring(this.at + 1);
			String target = rest.startsWith("/dev/null") ? "/dev/null" : rest.startsWith("&1") ? "&1" : null;
			int end = this.at + 1 + ((target != null) ? target.length() : 0);
			boolean bounded = end == this.line.length() || " \t\n;&|".indexOf(this.line.charAt(end)) >= 0;
			if (!errors || target == null || !bounded) {
				throw new Refused("a redirect other than `2>/dev/null` or `2>&1` is refused");
			}
			this.word.setLength(0);
			this.inWord = false;
			this.at = end - 1;
		}

		private void singleQuoted() throws Refused {
			int close = this.line.indexOf('\'', this.at + 1);
			if (close < 0) {
				throw new Refused("a quote is not closed");
			}
			this.word.append(this.line, this.at + 1, close);
			this.inWord = true;
			this.at = close;
		}

		private void doubleQuoted() throws Refused {
			this.inWord = true;
			for (int i = this.at + 1; i < this.line.length(); i++) {
				char c = this.line.charAt(i);
				if (c == '"') {
					this.at = i;
					return;
				}
				if (c == '$' || c == '`') {
					throw new Refused("`" + c + "` would expand");
				}
				if (c == '\\' && i + 1 < this.line.length() && "$`\"\\\n".indexOf(this.line.charAt(i + 1)) >= 0) {
					i++;
					c = this.line.charAt(i);
				}
				this.word.append(c);
			}
			throw new Refused("a quote is not closed");
		}

		private void endWord() {
			if (this.inWord) {
				this.command.add(new Word(this.word.toString(), this.glob));
			}
			this.word.setLength(0);
			this.inWord = false;
			this.glob = false;
		}

		private void endCommand() throws Refused {
			endWord();
			if (!this.command.isEmpty()) {
				String name = this.command.getFirst().text();
				if (name.contains("/") || name.contains("=") || this.command.getFirst().glob()) {
					throw new Refused("`" + name + "` is not one of the read-only commands");
				}
				this.commands.add(this.command);
			}
			this.command = new ArrayList<>();
		}

	}

}
