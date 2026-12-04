package org.tanzu.sdlc.identity;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.tanzu.sdlc.broker.CredentialBroker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The run pre-flight, and the user's credentials for the orchestrator's own calls, against
 * a broker that records what it is asked.
 */
class GrantCheckTests {

	private static final String BROKER_URL = "https://broker.example.com";

	private static final List<String> REQUIRED = List.of("github", "cloud-foundry");

	private final FakeBroker broker = new FakeBroker();

	private final UserTokens tokens = TestIdentity.tokensOf("u-1", "user-jwt");

	private final Delegations delegations = new Delegations(this.broker, this.tokens,
			Clock.fixed(Instant.parse("2026-12-04T10:00:00Z"), ZoneOffset.UTC));

	private final GrantCheck check = new GrantCheck(this.tokens, this.broker, this.delegations, REQUIRED, BROKER_URL);

	@Test
	void aUserWhoGrantedEverySystemIsReady() {
		this.broker.granted.put("github", true);
		this.broker.granted.put("cloud-foundry", true);

		Grants grants = this.check.status("u-1");

		assertThat(grants.ready()).isTrue();
		assertThat(grants.systems()).containsOnly(Map.entry("github", true), Map.entry("cloud-foundry", true));
		assertThat(grants.grantUrl()).hasToString(BROKER_URL + "/grants");
		this.check.require("u-1");
		// The user's token, exchanged once for the systems a run needs
		assertThat(this.broker.exchanges).containsExactly("user-jwt -> [github, cloud-foundry]");
	}

	@Test
	void aRunCantStartUntilEverySystemIsGranted() {
		this.broker.granted.put("github", true);

		assertThatThrownBy(() -> this.check.require("u-1")).isInstanceOfSatisfying(GrantRequiredException.class,
				ex -> {
					assertThat(ex.systems()).containsExactly("cloud-foundry");
					assertThat(ex.grantUrl()).hasToString(BROKER_URL + "/grants");
				});
	}

	@Test
	void aSystemTheBrokerDoesntReportIsNotGranted() {
		assertThat(this.check.status("u-1").missing(REQUIRED)).containsExactly("github", "cloud-foundry");
	}

	@Test
	void withoutABrokerThereIsNothingToCheck() {
		GrantCheck check = new GrantCheck(this.tokens, null, null, REQUIRED, "");

		Grants grants = check.status("u-1");

		assertThat(grants.brokerConfigured()).isFalse();
		assertThat(grants.ready()).isTrue();
	}

	@Test
	void aUserWithoutASessionMustSignInFirst() {
		assertThatThrownBy(() -> this.check.status("u-2")).isInstanceOf(SignInRequiredException.class);
		assertThat(this.broker.exchanges).isEmpty();
	}

	@Test
	void aFailingBrokerIsUnavailable() {
		this.broker.failing = true;

		assertThatThrownBy(() -> this.check.status("u-1")).isInstanceOf(BrokerUnavailableException.class);
	}

	@Test
	void theOrchestratorGetsTheUsersGitHubCredential() {
		UserCredentials credentials = new UserCredentials(this.broker, this.delegations, List.of("github"), BROKER_URL);

		assertThat(credentials.credential("u-1", "github")).hasValueSatisfying(
				token -> assertThat(token.token()).isEqualTo("github-token-for-delegation-1"));
		assertThat(credentials.credential("u-1", "github")).isPresent();
		// One delegation, for the orchestrator's own systems only
		assertThat(this.broker.exchanges).containsExactly("user-jwt -> [github]");
	}

	@Test
	void aCredentialNotGrantedSendsTheUserToTheBroker() {
		this.broker.notGranted = true;
		UserCredentials credentials = new UserCredentials(this.broker, this.delegations, List.of("github"), BROKER_URL);

		assertThatThrownBy(() -> credentials.credential("u-1", "github"))
			.isInstanceOfSatisfying(GrantRequiredException.class, ex -> {
				assertThat(ex.systems()).containsExactly("github");
				assertThat(ex.grantUrl()).hasToString(BROKER_URL + "/grants");
			});
	}

	@Test
	void theOrchestratorAsksOnlyForItsOwnSystems() {
		UserCredentials credentials = new UserCredentials(this.broker, this.delegations, List.of("github"), BROKER_URL);

		assertThatIllegalArgumentException().isThrownBy(() -> credentials.credential("u-1", "cloud-foundry"));
	}

	@Test
	void withoutABrokerCallsAreAnonymous() {
		assertThat(new UserCredentials(null, null, List.of("github"), "").credential("u-1", "github")).isEmpty();
	}

	@Test
	void aDelegationAboutToExpireIsReplaced() {
		this.broker.lifetimeSeconds = 60;

		this.check.status("u-1");
		this.check.status("u-1");

		assertThat(this.broker.exchanges).hasSize(2);
	}

	static final class FakeBroker implements CredentialBroker {

		final List<String> exchanges = new ArrayList<>();

		final Map<String, Boolean> granted = new LinkedHashMap<>();

		boolean failing;

		boolean notGranted;

		long lifetimeSeconds = 600;

		@Override
		public Delegation createDelegation(String userJwt, List<String> allowedSystems) {
			fail();
			this.exchanges.add(userJwt + " -> " + allowedSystems);
			return new Delegation("delegation-" + this.exchanges.size(),
					Instant.parse("2026-12-04T10:00:00Z").plusSeconds(this.lifetimeSeconds));
		}

		@Override
		public CredentialResponse requestAccess(String targetSystem, String delegationToken) {
			fail();
			if (this.notGranted) {
				return new UserDelegationRequired(targetSystem, "/grants");
			}
			return new ResourceAccessToken(targetSystem + "-token-for-" + delegationToken, null, "Authorization",
					"Bearer x", null);
		}

		@Override
		public Map<String, Boolean> grants(String delegationToken) {
			fail();
			return Map.copyOf(this.granted);
		}

		private void fail() {
			if (this.failing) {
				throw new BrokerException("down");
			}
		}

	}

}
