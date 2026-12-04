package org.tanzu.sdlc.host.agents;

import org.springaicommunity.acp.harness.client.AcpHarnessClient;
import org.springaicommunity.acp.harness.config.AcpHarnessSettings;
import org.springaicommunity.acp.harness.runtime.AcpHarnessRuntime;

/**
 * Starts one agent connection of a run's pool: by default the runtime's own process
 * ({@code AcpHarnessClientFactory}); in tests, a scripted agent.
 */
@FunctionalInterface
public interface AgentConnector {

	AcpHarnessClient connect(AcpHarnessRuntime runtime, AcpHarnessSettings settings);

}
