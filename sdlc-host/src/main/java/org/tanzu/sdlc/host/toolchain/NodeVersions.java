package org.tanzu.sdlc.host.toolchain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.host.toolchain.ToolchainSource.NodeRelease;

/**
 * Picks the Node release a repository asks for: the newest that matches, LTS releases
 * first. Understands what {@code .nvmrc} and {@code engines.node} hold in practice:
 * versions ({@code 20}, {@code v20.11.0}), x-ranges ({@code 20.x}), npm ranges
 * ({@code ^20.1}, {@code ~20.1}, {@code >=18 <23}, alternatives with {@code ||}) and nvm
 * aliases ({@code lts/*}, {@code lts/iron}, {@code node}).
 */
final class NodeVersions {

	private static final Pattern COMPARATOR = Pattern
		.compile("^(>=|<=|>|<|=|\\^|~)?\\s*v?(\\d+|[xX*])(?:\\.(\\d+|[xX*]))?(?:\\.(\\d+|[xX*]))?(?:[-+].*)?$");

	private NodeVersions() {
	}

	/**
	 * The release to install.
	 * @param spec what the repository asks for, or null for the newest LTS
	 * @throws IllegalArgumentException if no release matches
	 */
	static String resolve(@Nullable String spec, List<NodeRelease> releases) {
		Predicate<NodeRelease> wanted = matcher(spec);
		boolean newest = spec != null && Set.of("node", "latest", "current").contains(spec.strip().toLowerCase(Locale.ROOT));
		Comparator<NodeRelease> byVersion = Comparator.comparing(r -> Version.parse(r.version()));
		Comparator<NodeRelease> preference = newest ? byVersion
				: Comparator.comparing((NodeRelease r) -> r.lts() != null).thenComparing(byVersion);
		return releases.stream()
			.filter(r -> Version.tryParse(r.version()).isPresent())
			.filter(wanted)
			.max(preference)
			.map(NodeRelease::version)
			.orElseThrow(() -> new IllegalArgumentException("No Node release matches '" + spec + "'"));
	}

	private static Predicate<NodeRelease> matcher(@Nullable String spec) {
		String text = (spec != null) ? spec.strip().toLowerCase(Locale.ROOT) : "lts/*";
		if (text.isEmpty() || text.equals("lts/*") || text.equals("lts")) {
			return r -> r.lts() != null;
		}
		if (text.startsWith("lts/")) {
			String codename = text.substring("lts/".length());
			return r -> r.lts() != null && r.lts().toLowerCase(Locale.ROOT).equals(codename);
		}
		if (text.equals("node") || text.equals("latest") || text.equals("current") || text.equals("*")) {
			return r -> true;
		}
		List<List<Range>> alternatives = new ArrayList<>();
		for (String alternative : text.split("\\|\\|")) {
			List<Range> ranges = new ArrayList<>();
			for (String comparator : alternative.trim().replaceAll("(>=|<=|>|<|=)\\s+", "$1").split("\\s+")) {
				if (!comparator.isEmpty()) {
					ranges.add(Range.parse(comparator));
				}
			}
			alternatives.add(ranges);
		}
		return r -> {
			Version version = Version.parse(r.version());
			return alternatives.stream().anyMatch(all -> all.stream().allMatch(range -> range.contains(version)));
		};
	}

	record Version(int major, int minor, int patch) implements Comparable<Version> {

		static Version parse(String text) {
			return tryParse(text).orElseThrow(() -> new IllegalArgumentException("Not a version: " + text));
		}

		static Optional<Version> tryParse(String text) {
			Matcher matcher = Pattern.compile("^v?(\\d+)\\.(\\d+)\\.(\\d+)$").matcher(text.strip());
			if (!matcher.matches()) {
				return Optional.empty();
			}
			return Optional.of(new Version(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
					Integer.parseInt(matcher.group(3))));
		}

		@Override
		public int compareTo(Version other) {
			return Comparator.comparingInt(Version::major)
				.thenComparingInt(Version::minor)
				.thenComparingInt(Version::patch)
				.compare(this, other);
		}

	}

	/** Versions from {@code low} (inclusive) up to {@code high} (exclusive), either open. */
	record Range(@Nullable Version low, @Nullable Version high) {

		boolean contains(Version version) {
			return (this.low == null || version.compareTo(this.low) >= 0)
					&& (this.high == null || version.compareTo(this.high) < 0);
		}

		static Range parse(String comparator) {
			Matcher matcher = COMPARATOR.matcher(comparator);
			if (!matcher.matches()) {
				throw new IllegalArgumentException("Not a Node version range: " + comparator);
			}
			String op = (matcher.group(1) != null) ? matcher.group(1) : "=";
			Integer major = number(matcher.group(2));
			Integer minor = number(matcher.group(3));
			Integer patch = number(matcher.group(4));
			if (major == null) {
				return new Range(null, null);
			}
			Version floor = new Version(major, (minor != null) ? minor : 0, (patch != null) ? patch : 0);
			// The first version past the partial version: 20 -> 21.0.0, 20.1 -> 20.2.0
			Version past = (minor == null) ? new Version(major + 1, 0, 0)
					: (patch == null) ? new Version(major, minor + 1, 0) : new Version(major, minor, patch + 1);
			return switch (op) {
				case ">=" -> new Range(floor, null);
				case ">" -> new Range(past, null);
				case "<" -> new Range(null, floor);
				case "<=" -> new Range(null, past);
				case "^" -> new Range(floor, new Version(major + 1, 0, 0));
				case "~" -> new Range(floor,
						(minor == null) ? new Version(major + 1, 0, 0) : new Version(major, minor + 1, 0));
				default -> new Range(floor, past);
			};
		}

		private static @Nullable Integer number(@Nullable String part) {
			return (part == null || part.equalsIgnoreCase("x") || part.equals("*")) ? null : Integer.parseInt(part);
		}

	}

}
