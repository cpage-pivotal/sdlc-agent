package org.tanzu.agent.a2a.failure;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.Part;
import org.a2aproject.sdk.spec.TextPart;
import org.jspecify.annotations.Nullable;

import org.springframework.util.Assert;

/**
 * Why a task failed, in terms the caller can act on: a stable code (e.g.
 * {@code user_delegation_required}, {@code capacity}) and a message for people.
 *
 * <p>
 * It travels as the message of the {@code failed} status: a text part
 * {@code [code] message}, which {@code A2ANativeRemoteAgent} puts in the
 * {@code RunException} it fails the client's run with, and a data part with both fields
 * for clients that read the task's status.
 *
 * @param code a lower-case identifier, stable across releases
 * @param message what happened, for people
 */
public record FailureReason(String code, String message) {

	/** The metadata key marking a status message as a failure reason. */
	public static final String METADATA_KEY = "org.tanzu.agent.a2a/failure";

	/** The code of a failure the agent gave no reason for. */
	public static final String INTERNAL = "internal";

	private static final Pattern CODE = Pattern.compile("[a-z0-9][a-z0-9_.-]*");

	private static final Pattern TEXT = Pattern.compile("^\\[(" + CODE.pattern() + ")] (.*)$", Pattern.DOTALL);

	public FailureReason {
		Assert.isTrue(code != null && CODE.matcher(code).matches(), () -> "Invalid failure code: " + code);
		Assert.notNull(message, "message must not be null");
	}

	/**
	 * The parts of the {@code failed} status message.
	 */
	public List<Part<?>> parts() {
		return List.of(new TextPart(text()), new DataPart(Map.of("code", this.code, "message", this.message)));
	}

	/**
	 * The metadata of the {@code failed} status message.
	 */
	public static Map<String, Object> metadata() {
		return Map.of(METADATA_KEY, 1);
	}

	/**
	 * The reason as text: {@code [code] message}.
	 */
	public String text() {
		return "[" + this.code + "] " + this.message;
	}

	/**
	 * The reason a {@code failed} status message carries, if any.
	 */
	public static Optional<FailureReason> from(@Nullable Message message) {
		if (message == null || message.metadata() == null || !message.metadata().containsKey(METADATA_KEY)) {
			return Optional.empty();
		}
		return message.parts()
			.stream()
			.filter(DataPart.class::isInstance)
			.map(p -> ((DataPart) p).data())
			.filter(Map.class::isInstance)
			.map(Map.class::cast)
			.filter(m -> m.get("code") instanceof String c && CODE.matcher(c).matches())
			.map(m -> new FailureReason((String) m.get("code"), Objects.toString(m.get("message"), "")))
			.findFirst();
	}

	/**
	 * The reason a client's run failed with, from the text the remote task failed with.
	 * The cause chain is searched, since the run wraps it.
	 */
	public static Optional<FailureReason> from(@Nullable Throwable failure) {
		for (Throwable t = failure; t != null; t = (t.getCause() != t) ? t.getCause() : null) {
			if (t instanceof TaskFailedException tfe) {
				return Optional.of(tfe.reason());
			}
			if (t.getMessage() != null) {
				Matcher matcher = TEXT.matcher(t.getMessage());
				if (matcher.matches()) {
					return Optional.of(new FailureReason(matcher.group(1), matcher.group(2)));
				}
			}
		}
		return Optional.empty();
	}

}
