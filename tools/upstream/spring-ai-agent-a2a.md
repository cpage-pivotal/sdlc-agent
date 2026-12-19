# Upstream proposals: the A2A gaps (work item F)

Filed 2026-12-05 from the `cepage` account: 1 → spring-projects-experimental/spring-ai-agent#29, 2 → #30, 3 → #31, 4 → spring-ai-community/spring-ai-a2a#26. 5 was not filed (see there). Each section is the issue as filed.
Checked on 2026-12-05 against spring-ai-agent `main` (`6801e18`, nothing in the A2A modules since v0.8.0), spring-ai-a2a `main` (`75b9d5f`) and a2a-java `main` (`bc7f9d74`).

Already fixed upstream, so not proposed: a2a-java 1.5.0.Final (#1249) added builder setters for `DefaultRequestHandler`'s blocking waits, with production defaults (30 s / 5 s instead of 5 s / 2 s). Spring AI Agent 0.8.0 and the bridge are on 1.4.0.Final; the bridge can drop its reflection once both move to 1.5.

**Status on 0.8.1 (2026-12-19).** The project is on Spring AI Agent 0.8.1.
- 1 is fixed: a streamed call's error fails the run at once (`A2aBridgeWireTests` asserts it).
- 3, client side: `callContext(..)` adds a per-call `ClientCallContext`, but `ResponseConsumer.cancelTask()` still calls `cancelTask` without it, so a bearer sent that way is missing from `tasks/cancel`. `BearerForwarding` stays until it is passed there too; worth a small follow-up issue or pull request.
- 2, partly: `AgentExecutorAdapter` gained an `eventsTranslator` hook, on which `ProgressForwardingExecutor`'s progress could be rebuilt. Failure reasons, the caller registry and cancel-safe batching are still the bridge's.
- 3 server side and 4 are still open in Spring AI Agent's own JSON-RPC endpoint (`spring-ai-agent-a2a-server-jsonrpc`): it builds every `ServerCallContext` with `UnauthenticatedUser`, and its request handler has `authorizationRequired(false)`, an in-memory task store and a fixed 120 s completion wait. The bridge's server stays.

1 is a bug with a small fix, for which a pull request is offered; 2 and 3 are API proposals for discussion first; 4 goes to spring-ai-a2a.

---

## 1. spring-ai-agent (bug): `A2ANativeRemoteAgent` waits out its timeout when a streamed call fails

**Title:** `A2ANativeRemoteAgent` waits out its timeout when a streamed call fails

`A2ANativeRemoteAgent.sendAndAwait` passes `null` as the streaming error handler:

```java
clientToUse.sendMessage(params, List.of(consumer), null, null);
```

On the streaming path, the A2A client reports a failed call (an HTTP 401 or 503, a JSON-RPC error, a dropped SSE stream) only to that handler, so nothing completes `consumer.response`, and the run fails only when `timeout` expires (5 minutes by default). A blocking call fails at once, since its error is thrown from `sendMessage`.

Seen with a remote agent behind a resource server: a streamed call with a token the server refused waited out the whole timeout, while the same call without streaming failed at once with the 401.

**Fix:** pass a handler that fails the response:

```java
clientToUse.sendMessage(params, List.of(consumer), consumer::fail, null);

// ResponseConsumer
void fail(Throwable error) {
    this.response.completeExceptionally(new RunException(this.context.getRunId(), error));
}
```

`completeExceptionally` is a no-op once the task has completed, so an error reported after the last event changes nothing. I can send the pull request, with a test against a server that refuses the streamed call.

---

## 2. spring-ai-agent (proposal): Forward an agent's progress over A2A

**Title:** Forward an agent's progress from `AgentExecutorAdapter` as `working` status updates

`AgentExecutorAdapter` runs the agent with model streaming, but translates only `RunCompletedEvent` and `RunInterruptedEvent`. A client calling `SendStreamingMessage` sees `submitted`, `working`, then nothing until the end, however long the run. On the client, `A2ANativeRemoteAgent` publishes an `A2AClientEvent` per update, so a graph using a remote agent sees only these protocol events, not the remote run's text or tool calls.

I've been running remote agents that work for minutes (ACP coding agents, wrapped as `Agent`s and exposed with A2A) behind a graph whose UI shows each agent at work. What that took, beside the adapter:

**On the server**

- An encoder from `AgentEvent` to a data part, as an SPI: the framework can encode its own events (`ModelFrameEvent` text and reasoning deltas), and an agent with its own event type (`AcpHarnessAgentEvent`, see #27) brings its encoder. Events it does not encode are not forwarded.
  ```java
  public interface AgentEventCodec {
      @Nullable EncodedEvent encode(AgentEvent event);
      @Nullable AgentEvent decode(EncodedEvent event, String path);
      default @Nullable EncodedEvent coalesce(EncodedEvent previous, EncodedEvent next) { return null; }
  }
  record EncodedEvent(String type, String path, Map<String, Object> data) {}
  ```
- Batching: events are buffered for a flush interval (500 ms here) and adjacent text deltas merged (`coalesce`), then sent as one `working` update whose message has one data part per event. One update per token would put one message per token in the task store.
- A marker in the message's metadata (`{"<namespace>/progress": 1}`), so a client can tell progress from a status message the agent meant for it (a question, a failure).
- Nothing emitted once the task is cancelled. The adapter's own comment explains why it emits nothing besides the end: an update reaching the queue after the SDK started handling a cancel is taken as the cancel's result. Here every emit, flush or end, checks the cancelled flag under the lock `cancel()` takes.
- Progress messages kept out of the task's history: the SDK moves every status message into it, which for a long run is thousands of messages. Here a `TaskStore` wrapper drops marked messages from `history`; an option on the adapter, or a note in the docs, would do.

**On the client**

- `A2ANativeRemoteAgent` appends every status message to the run's conversation (`recordTaskStatusMessageIfPresent`), progress included: one message per flush for the whole remote run, in the client's memory and checkpoints. It should skip marked messages.
- Optionally, the same codec on the client: decode each data part and publish the event on the client's run, at the remote agent's path. A consumer of `AgentRun#events()` then streams a remote agent's text as it streams a local one's.

**Questions**

- Is an SPI on the adapter the right place, or would you rather the adapter forward a fixed set (model frames) and leave other events to a subclass?
- Should the wire format (a data part `{type, path, data}` per event, marked in metadata) be the framework's, so that any Spring AI Agent client can read any Spring AI Agent server's progress?
- Should a remote agent's tool calls, once #27 settles an event for them, travel the same way?

I have this working as a separate `AgentExecutor` beside the adapter, with tests against a real server on a random port (streamed and blocking calls, merged deltas, cancel, nothing left in history), and can turn it into a pull request against `AgentExecutorAdapter` once the shape is agreed.

---

## 3. spring-ai-agent (proposal): The caller, on both sides of A2A

**Title:** Carry the caller across A2A: a per-call `ClientCallContext` and the server's `User`

An A2A server usually authenticates its caller, and an agent acting for a user needs to know which one: whose credentials to use, whose session to resume. Neither side of the A2A modules carries it.

**Client:** `A2ANativeRemoteAgent` passes `null` as the `ClientCallContext`, so per-call headers can't be set, and one `A2ARemoteAgent` can't serve many users. The workaround is a `ClientCallInterceptor` bound to one user's token, which means building the remote agent, and the graph that holds it, per user or per run.

Proposal: a builder option evaluated per call, from the run's context:

```java
A2ARemoteAgent.builder(card)
    .callContext(context -> new ClientCallContext(Map.of(), Map.of("Authorization", "Bearer " + tokenFor(context))))
    .build();
```

**Server:** `AgentExecutorAdapter` has the caller in `RequestContext.getCallContext().getUser()`, but the agent can't reach it. A `ThreadLocal` set around the run doesn't work: parallel branches and nested agents run on other threads. What works here is a registry keyed by run id (the task id), filled by the executor while it drives the run and read by an agent attribute from `context.getRunId()`:

```java
AcpHarnessAgent.builder(client)
    .attribute(PRINCIPAL, callers.attribute(caller -> toPrincipal(caller)))
```

Proposal: the adapter puts the `ServerCallContext` (or its `User`) where an attribute function can read it from the `ExecutionContext`, on any thread of the run. For example, a run-scoped value that `RunIdentification` or the context carries, or a lookup like the registry above, owned by the adapter.

**Question:** is there a run-scoped place for values like this in the design already, or would you rather add one?

---

## 4. spring-ai-a2a: the authenticated user in `MessageController`

**Repository:** spring-ai-community/spring-ai-a2a

**Title:** Pass the authenticated user to the SDK in `MessageController`

Streaming was in the draft too, but spring-ai-a2a already tracks it (#14, with open PRs #15 and #16), so the issue points there.

`MessageController.createCallContext` always builds the `ServerCallContext` with `UnauthenticatedUser.INSTANCE` ("TODO: Add support for authenticated users"). An A2A server usually authenticates its caller, and an agent acting for a user needs to know which one: whose credentials to use, whose session to resume. The SDK's own task authorization (`TaskAuthorizationProvider`, a task readable only by the user who created it) needs it too.

A `User` adapted from the request's principal would give the SDK, and the agent, the caller without a hard dependency on Spring Security:

- `request.getUserPrincipal()` (or the `Principal` argument Spring MVC resolves), which is Spring Security's `Authentication` when it is on the classpath;
- `isAuthenticated()` true when the request has a principal (Spring Security sets one only for an authenticated request; an anonymous one is `UnauthenticatedUser`, as today);
- `getUsername()` from `Principal#getName()` (`sub` for a JWT resource server).

I have this working in a separate Spring MVC controller, with tests against a resource server on a random port, and can send a pull request.

Related: streaming (`SendStreamingMessage`, `SubscribeToTask`) is the other gap that keeps an application using Spring AI Agent's A2A modules on its own controller, since `A2ARemoteAgent` streams by default; that is tracked in #14.

---

## 5. a2a-java: register `TransportMetadata` for JSON-RPC in its transport module (not filed)

**Not filed.** a2a-java documents `TransportMetadata` as the endpoint implementation's to register ("for transport endpoint implementations to provide metadata about their transport"), and its Quarkus reference modules each register their own. A Spring MVC endpoint registering its own, as the bridge's `JsonRpcTransportMetadata` does, is the intended use, not a workaround. The draft is kept for the record.

**Repository:** a2aproject/a2a-java

**Title:** Register `TransportMetadata` for JSON-RPC in `a2a-java-sdk-transport-jsonrpc`

The server checks the agent card's transports against the `TransportMetadata` registered with `ServiceLoader`. Only the Quarkus reference modules register one for JSON-RPC, so an application serving `JSONRPCHandler` from another framework (Spring MVC here) has to register its own `META-INF/services/org.a2aproject.sdk.server.TransportMetadata`. The transport module itself could register it, as its tests already do (`JSONRPCTestTransportMetadata`).
