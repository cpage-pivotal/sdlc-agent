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
 * Built here:
 * <ul>
 * <li>{@link org.tanzu.agent.a2a.server}: the JSON-RPC binding on Spring MVC, streaming
 * included (SSE), that hands the SDK the caller Spring Security authenticated; an
 * executor that forwards a run's progress, fails a task with a reason and records the
 * caller for the agent's attributes; the SDK's wiring, with tasks owned by their caller.
 * An application serving an agent declares an {@code AgentExecutor} and an
 * {@code AgentCard} bean. Its security must let the card
 * ({@code /.well-known/agent-card.json}) through without credentials, and permit
 * {@code ASYNC} dispatches, which end a streamed response.</li>
 * <li>{@link org.tanzu.agent.a2a.client}: the run owner's bearer on every call, and typed
 * output.</li>
 * <li>{@link org.tanzu.agent.a2a.progress} and {@link org.tanzu.agent.a2a.failure}: what
 * travels in status messages, written by the server and read by the client.</li>
 * </ul>
 *
 * <p>
 * The package is renamed on contribution upstream (PLAN.md, work item F).
 */
package org.tanzu.agent.a2a;
