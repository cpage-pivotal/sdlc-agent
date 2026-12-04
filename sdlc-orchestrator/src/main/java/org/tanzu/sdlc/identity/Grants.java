package org.tanzu.sdlc.identity;

import java.net.URI;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.jspecify.annotations.Nullable;

/**
 * Whether a user can start a run: which of the systems it needs they have granted to the
 * credential broker.
 *
 * @param brokerConfigured whether there is a broker; without one, nothing is checked
 * @param systems each system a run needs, {@code true} when granted
 * @param grantUrl the broker's page where the user grants them, null without a broker
 */
public record Grants(boolean brokerConfigured, Map<String, Boolean> systems, @Nullable URI grantUrl) {

	public Grants {
		systems = Map.copyOf(systems);
	}

	/**
	 * The systems not granted yet, in the order given.
	 */
	public List<String> missing(List<String> order) {
		return order.stream().filter(system -> !Boolean.TRUE.equals(this.systems.get(system))).toList();
	}

	/**
	 * Whether every system is granted, or there is no broker to ask.
	 */
	@JsonProperty
	public boolean ready() {
		return !this.brokerConfigured || this.systems.values().stream().allMatch(Boolean::booleanValue);
	}

}
