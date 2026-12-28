package org.tanzu.sdlc.broker;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

class DelegationCacheTests {

	private static final Instant NOW = Instant.parse("2026-12-28T12:00:00Z");

	private final CredentialBroker broker = mock(CredentialBroker.class);

	private final Clock clock = mock(Clock.class);

	private final DelegationCache<String> cache = new DelegationCache<>(this.broker, this.clock);

	private final List<String> exchanged = new ArrayList<>();

	DelegationCacheTests() {
		given(this.clock.instant()).willReturn(NOW);
		given(this.broker.createDelegation(anyString(), anyList())).willAnswer(call -> {
			this.exchanged.add(call.getArgument(0));
			return new CredentialBroker.Delegation("delegation-" + this.exchanged.size(),
					this.clock.instant().plus(Duration.ofMinutes(10)));
		});
	}

	@Test
	void keepsADelegationUntilTwoMinutesBeforeItExpires() {
		assertThat(get("alice")).isEqualTo("delegation-1");
		given(this.clock.instant()).willReturn(NOW.plus(Duration.ofMinutes(8)).minusSeconds(1));
		assertThat(get("alice")).isEqualTo("delegation-1");
		assertThat(this.cache.peek("alice")).contains("delegation-1");

		given(this.clock.instant()).willReturn(NOW.plus(Duration.ofMinutes(8)));
		assertThat(this.cache.peek("alice")).isEmpty();
		assertThat(get("alice")).isEqualTo("delegation-2");
	}

	@Test
	void keepsOneForEachKeyUntilItIsForgotten() {
		get("alice");
		get("bob");
		assertThat(this.exchanged).containsExactly("alice's token", "bob's token");

		this.cache.removeIf("alice"::equals);
		assertThat(this.cache.peek("alice")).isEmpty();
		assertThat(this.cache.peek("bob")).contains("delegation-2");
	}

	@Test
	void triesAgainAfterAFailedExchange() {
		given(this.broker.createDelegation("alice's token", List.of("github")))
			.willThrow(new CredentialBroker.BrokerException("HTTP 503"))
			.willReturn(new CredentialBroker.Delegation("delegation", null));

		assertThatThrownBy(() -> get("alice")).isInstanceOf(CredentialBroker.BrokerException.class);
		assertThat(get("alice")).isEqualTo("delegation");
	}

	private String get(String user) {
		return this.cache.get(user, () -> user + "'s token", List.of("github"));
	}

}
