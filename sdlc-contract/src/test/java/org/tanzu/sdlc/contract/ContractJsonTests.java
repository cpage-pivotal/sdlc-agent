package org.tanzu.sdlc.contract;

import java.util.List;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * The records travel as JSON data parts: each side must read what the other wrote.
 */
class ContractJsonTests {

	private final JsonMapper json = new JsonMapper();

	private final Plan plan = new Plan(Repo.github("acme/shop", "main"), "Add a health check",
			"Expose /health for the load balancer", List.of("Add the endpoint", "Test it"),
			"https://github.com/acme/shop/issues/7");

	@Test
	void roundTripsEveryRequestAndAnswer() {
		Finding finding = new Finding(ReviewKind.SECURITY, Severity.HIGH, "SEC-DATA-002", "src/Health.java", 12, "Leaks the version",
				"Drop the build version from the response");
		List<Object> values = List.of(plan, ImplementRequest.of(plan),
				new ImplementRequest(plan, new ReviewFeedback(1, List.of(finding), null)),
				new ChangeSummary("sdlc/run-1", "abc123", List.of("src/Health.java"), "Added it"),
				new ReviewRequest(ReviewKind.STANDARDS, plan.repo(), "abc123", plan, "Added it"),
				new ReviewReport(ReviewKind.SECURITY, "abc123", List.of(finding), "One problem",
						List.of(new SkillVersion("security-review", "8ae7aaf85bd1283dedb449d7fdb2192e05e27b5a"))),
				new DeployRequest(plan.repo(), "abc123"),
				new DeployResult(true, "dev-shop-run-1", "https://dev-shop.example.com", "Deployed"));

		for (Object value : values) {
			String text = this.json.writeValueAsString(value);
			assertThat(this.json.readValue(text, value.getClass())).isEqualTo(value);
		}
	}

	@Test
	void readsMissingListsAsEmpty() {
		ReviewReport report = this.json.readValue("{\"kind\":\"STANDARDS\",\"headSha\":\"abc\"}", ReviewReport.class);
		assertThat(report.findings()).isEmpty();
		assertThat(report.skills()).isEmpty();
		assertThat(report.summary()).isEmpty();
		assertThat(report.blocking()).isFalse();
	}

	@Test
	void writesOnlyTheComponents() {
		String text = this.json.writeValueAsString(plan.repo());
		assertThat(this.json.readTree(text).propertyNames()).containsExactlyInAnyOrder("fullName", "cloneUrl",
				"baseBranch");
	}

	@Test
	void describesASkillByItsShortCommit() {
		assertThat(new SkillVersion("org-standards", "8ae7aaf85bd1283dedb449d7fdb2192e05e27b5a").describe())
			.isEqualTo("org-standards@8ae7aaf85bd1");
		assertThat(new SkillVersion("bundled", null).describe()).isEqualTo("bundled");
	}

	@Test
	void onlyHighAndCriticalFindingsBlock() {
		assertThat(Severity.MEDIUM.blocking()).isFalse();
		assertThat(Severity.HIGH.blocking()).isTrue();
		assertThat(Severity.CRITICAL.blocking()).isTrue();
	}

	@Test
	void namesARepositoryByOwnerAndName() {
		assertThat(Repo.github("acme/shop", "main").name()).isEqualTo("shop");
		assertThat(Repo.github("acme/shop", "main").cloneUrl()).isEqualTo("https://github.com/acme/shop.git");
		assertThatIllegalArgumentException().isThrownBy(() -> Repo.github("shop", "main"));
	}

}
