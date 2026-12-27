package org.tanzu.sdlc.host.agents;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springaicommunity.acp.harness.boot.AcpProperties;
import org.springaicommunity.acp.harness.goose.GooseRuntime;
import org.springaicommunity.acp.harness.opencode.OpenCodeRuntime;
import org.springaicommunity.acp.harness.runtime.AcpHarnessRuntime;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNoException;

/**
 * A host refuses to start with a reviewer that could write, however its configuration
 * came to say so.
 */
class RolePoolsGuardTests {

	private static final Map<String, String> READ_ONLY = Map.of("mode", "smart_approve", "permissions.policy", "deny",
			"on-unsupported", "fail");

	@Test
	void takesAReviewerThatAsksBeforeItWritesAndIsRefused() {
		assertThatNoException().isThrownBy(() -> pools(HostRole.REVIEWER, new GooseRuntime(), READ_ONLY));
	}

	@ParameterizedTest
	@CsvSource({ "mode, auto", "mode, ''", "permissions.policy, auto-approve", "on-unsupported, warn" })
	void refusesAReviewerThatCouldWrite(String property, String value) {
		Map<String, String> properties = new HashMap<>(READ_ONLY);
		properties.put(property, value);

		assertThatIllegalStateException().isThrownBy(() -> pools(HostRole.REVIEWER, new GooseRuntime(), properties))
			.withMessageContaining("sdlc-reviewer may only read");
	}

	@Test
	void refusesAReviewerOnARuntimeWithoutGoosesModes() {
		assertThatIllegalStateException().isThrownBy(() -> pools(HostRole.REVIEWER, new OpenCodeRuntime(), READ_ONLY))
			.withMessageContaining("it has opencode in smart_approve");
	}

	@Test
	void refusesAPermissionPolicyItWouldNotApply() {
		assertThatIllegalStateException()
			.isThrownBy(() -> pools(HostRole.CODER, new OpenCodeRuntime(), Map.of("permissions.policy", "allowlist")))
			.withMessageContaining("must be deny or auto-approve");
	}

	private static RolePools pools(HostRole role, AcpHarnessRuntime runtime, Map<String, String> properties) {
		Map<String, String> prefixed = properties.entrySet()
			.stream()
			.collect(Collectors.toMap(e -> "spring.ai.acp.harness." + e.getKey(), Map.Entry::getValue));
		AcpProperties template = new Binder(new MapConfigurationPropertySource(prefixed))
			.bindOrCreate("spring.ai.acp.harness", AcpProperties.class);
		return new RolePools(role, runtime, template, List.of(), (r, settings) -> {
			throw new UnsupportedOperationException();
		});
	}

}
