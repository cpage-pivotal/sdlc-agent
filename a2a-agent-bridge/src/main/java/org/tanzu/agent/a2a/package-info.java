/**
 * Spring AI Agent {@code Agent}s over A2A, both ways: the parts Spring AI Agent's own A2A
 * modules ({@code spring-ai-agent-a2a-client} and {@code -server}, 0.8.0) leave to the
 * application.
 *
 * <p>
 * Reused from those modules: {@code A2ARemoteAgent} as the graph node that calls a remote
 * agent ({@code contextId} = the run's session id, input-required ↔ interrupt,
 * {@code tasks/cancel} on run cancel), and {@code ConvertingAgent} to expose a typed
 * agent as parts in and artifacts out.
 *
 * <p>
 * Built here (PLAN.md, step 3c):
 * <ul>
 * <li>A JSON-RPC endpoint on Spring MVC that serves the SDK's streaming methods as SSE,
 * which {@code A2ARemoteAgent} uses whenever its run streams, and that hands the SDK the
 * authenticated caller from Spring Security.</li>
 * <li>An {@code AgentExecutor} that forwards a run's progress events (model frames, an
 * agent's own events) as {@code working} status updates through an {@code EventCodec},
 * fails a task with a reason, and makes the caller available to the agent's
 * attributes.</li>
 * <li>Client side: a call interceptor that forwards the run owner's bearer token, and an
 * output converter from a data part to a typed value.</li>
 * </ul>
 *
 * <p>
 * The package is renamed on contribution upstream (work item F).
 */
package org.tanzu.agent.a2a;
