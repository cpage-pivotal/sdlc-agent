package org.tanzu.sdlc.host.deploy;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BitsTokensTests {

	private final MutableClock clock = new MutableClock();

	private final BitsTokens tokens = new BitsTokens(this.clock);

	private final Path build = Path.of("/runs/r/artifacts/shop.jar");

	@Test
	void servesABuildOnceAPushForAFewPushes() {
		String token = this.tokens.issue(this.build, Duration.ofMinutes(30), 3);
		assertThat(token).hasSizeGreaterThanOrEqualTo(43);
		assertThat(this.tokens.claim(token)).contains(this.build);
		assertThat(this.tokens.claim(token)).contains(this.build);
		assertThat(this.tokens.claim(token)).contains(this.build);
		assertThat(this.tokens.claim(token)).isEmpty();
	}

	@Test
	void servesABuildAtLeastOnce() {
		String token = this.tokens.issue(this.build, Duration.ofMinutes(30), 0);
		assertThat(this.tokens.claim(token)).contains(this.build);
		assertThat(this.tokens.claim(token)).isEmpty();
	}

	@Test
	void forgetsExpiredAndRevokedTokens() {
		String expiring = this.tokens.issue(this.build, Duration.ofMinutes(30), 3);
		String revoked = this.tokens.issue(this.build, Duration.ofMinutes(30), 3);
		this.tokens.revoke(revoked);
		this.clock.advance(Duration.ofMinutes(30));
		assertThat(this.tokens.claim(expiring)).isEmpty();
		assertThat(this.tokens.claim(revoked)).isEmpty();
		assertThat(this.tokens.claim("guess")).isEmpty();
	}

	@Test
	void namesARunsDevAppTheSameWayEveryTime() {
		assertThat(DevApps.name("dev-", "Shop_Service", "3f1c2a9b-77aa-4e1e-9d1f-0123456789ab"))
			.isEqualTo("dev-shop-service-3f1c2a9b-77a");
		assertThat(DevApps.name("dev-", "a-really-long-repository-name-indeed", "run"))
			.isEqualTo("dev-a-really-long-reposi-run")
			.hasSizeLessThanOrEqualTo(4 + 20 + 1 + 12);
		assertThat(DevApps.name("dev-", "---", "...")).isEqualTo("dev-x-x");
	}

	static final class MutableClock extends Clock {

		private Instant now = Instant.parse("2026-12-01T10:00:00Z");

		void advance(Duration duration) {
			this.now = this.now.plus(duration);
		}

		@Override
		public ZoneOffset getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(java.time.ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return this.now;
		}

	}

}
