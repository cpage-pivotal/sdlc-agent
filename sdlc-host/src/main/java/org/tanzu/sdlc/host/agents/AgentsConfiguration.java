package org.tanzu.sdlc.host.agents;

import java.util.List;

import org.springaicommunity.acp.harness.boot.AcpProperties;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springaicommunity.acp.harness.client.AcpHarnessClientFactory;
import org.springaicommunity.acp.harness.config.SkillSpec;
import org.springaicommunity.acp.harness.observation.AcpHarnessObservations;
import org.springaicommunity.acp.harness.runtime.AcpHarnessRuntime;
import org.tanzu.agent.a2a.server.A2aCallers;
import org.tanzu.sdlc.host.identity.RunDelegations;
import org.tanzu.sdlc.host.run.HostRuns;
import org.tanzu.sdlc.host.run.RunProperties;
import org.tanzu.sdlc.host.toolchain.RunToolchains;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The role's agents: the pools they run in and the turns they take. The coder and the
 * reviewer are declared here, the deployer with the rest of the deploy feature.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ HostProperties.class, SkillsProperties.class })
class AgentsConfiguration {

	private static final Log logger = LogFactory.getLog(AgentsConfiguration.class);

	@Bean
	AgentConnector agentConnector(ObjectProvider<AcpHarnessObservations> observations) {
		return (runtime, settings) -> AcpHarnessClientFactory.create(runtime, settings,
				observations.getIfAvailable(() -> AcpHarnessObservations.NONE));
	}

	@Bean
	RolePools rolePools(HostProperties host, List<AcpHarnessRuntime> runtimes, AcpProperties template,
			SkillsProperties skills, AgentConnector connector) {
		String id = host.runtimeId();
		AcpHarnessRuntime runtime = runtimes.stream()
			.filter(r -> r.id().equals(id))
			.findFirst()
			.orElseThrow(() -> new IllegalStateException("No ACP runtime '" + id + "' for role " + host.role()));
		if (!id.equals(host.role().runtimeId())) {
			logger.info("The " + host.role().appName() + " agents run on " + id + " (sdlc.host.runtime), not "
					+ host.role().runtimeId());
		}
		return new RolePools(host.role(), runtime, template, roleSkills(host.role(), skills, template), connector);
	}

	/**
	 * The role's skills. The harness's own {@code skills} would go to every role, so they
	 * are refused rather than ignored.
	 */
	static List<SkillSpec> roleSkills(HostRole role, SkillsProperties skills, AcpProperties template) {
		if (!template.toSkillSpecs().isEmpty()) {
			throw new IllegalStateException("spring.ai.acp.harness.skills would give every role the same skills; "
					+ "list each role's under sdlc.skills.roles instead");
		}
		List<SkillSpec> specs = skills.forRole(role);
		if (specs.isEmpty() && !skills.namesFor(role).isEmpty()) {
			logger.warn("sdlc.skills.repository (SDLC_SKILLS_REPOSITORY) is not set, so the " + role.appName()
					+ " agents get none of their skills " + skills.namesFor(role));
		}
		else if (!specs.isEmpty()) {
			logger.info("The " + role.appName() + " agents get " + specs.stream().map(SkillSpec::describe).toList());
		}
		return specs;
	}

	@Bean
	A2aCallers a2aCallers() {
		return new A2aCallers();
	}

	@Bean
	RunTurns runTurns(HostProperties host, HostRuns runs, RunDelegations delegations, RunToolchains toolchains,
			RolePools pools, A2aCallers callers, RunProperties properties) {
		return new RunTurns(host.role(), runs, delegations, toolchains, pools, callers, properties.idleTtl());
	}

	@Bean
	@ConditionalOnProperty(name = "sdlc.host.role", havingValue = "coder")
	RoleAgent coderAgent(RunTurns turns) {
		return new RoleAgent(new CoderAgent(turns),
				"Implements a plan, or the feedback on an earlier attempt, on the run's branch, "
						+ "commits as the user and pushes",
				List.of("code", "git"));
	}

	@Bean
	@ConditionalOnProperty(name = "sdlc.host.role", havingValue = "reviewer")
	RoleAgent reviewerAgent(RunTurns turns) {
		return new RoleAgent(new ReviewerAgent(turns),
				"Reviews a commit of the run's branch for security or against the organization's standards, "
						+ "and reports findings",
				List.of("review", "security", "standards"));
	}

}
