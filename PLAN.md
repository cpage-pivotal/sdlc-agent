# SDLC Agent: change pipeline with independent review, dev deploy, and human sign-off

## Context

The design doc "AcpHarnessAgent: ACP coding agents in Spring AI Agent" (application 1) sketches a pipeline: a ticket goes in, and a reviewed, approved pull request comes out. Its stages are Triage → Implement (goose, NAMED session) → parallel Security/Style reviews (Codex, plan mode) → findings loop back to Implement → human Approve (graph interrupt) → Open PR (plain Java node).

We build a working version in `/Users/corby/Projects/goose/sdlc-agent` that runs on Cloud Foundry. It uses:
- `spring-ai-acp-harness-client` 0.9.0-SNAPSHOT from `../acp-spring`. `AcpHarnessAgent` is already merged to `main` (#47, #49) in `integrations/spring-ai-acp-harness-client-agent`.
- Spring AI Agent 0.8.0, groupId `org.springframework.experimental.ai`.
- A2A (Agent-to-Agent protocol) between the orchestrator and the agent hosts.

Additions to the doc's design:
- A **Deploy** ACP agent between the review loop and Approve. It pushes a dev build to CF when the repo is deployable, so the approver can try the running app.
- A **Spring Boot + Angular (Material 3, zoneless, signals) UI**. It shows agent activity as an animated pipeline, with Gemini-generated avatars and prerendered voice lines for alerts.
- **End-to-end user identity.** Every external action runs as the logged-in user.
- **Agents run in their own CF apps** (topology below), not inside the orchestrator.

Decisions made with the user:
- Identity is user-delegated via `agent-credential-broker`.
- Deploys go through an extended `cloud-foundry-mcp`.
- Users log in with Keycloak OIDC, the same issuer the broker trusts.
- Tickets are GitHub Issues or free text.
- Agent workspaces that need more disk get `block-storage` volumes (2026-12-03).
- **The ACP agents run as separate CF apps ("agent hosts"), one per role, reached over A2A** (2026-12-03).
  - We don't invent a protocol: A2A is the standard for this.
  - Spring AI Agent 0.8.0 ships its own A2A modules (`spring-ai-agent-a2a-client`, `-server`, `-test-support`, published 2026-12-02). They provide the `Agent` ↔ A2A mapping: `A2ARemoteAgent` as a graph node, and `ConvertingAgent` plus `AgentExecutorAdapter` on the server. We reuse them (research in 3b, below).
  - What they leave out is built here, in the `a2a-agent-bridge` module, and proposed upstream (work item F): an SSE streaming endpoint, the caller's identity on the server, and forwarding of a run's progress events.
  - The encoding of `AcpHarnessAgentEvent` goes to acp-spring (work item G).

## Topology

```
                 browser (Keycloak login)
                        │
                ┌───────▼────────┐   Postgres (sdlc-db)
                │   sdlc-agent   │── runs, events, checkpoints
                │  orchestrator  │   triage chat model (Tanzu AI Models)
                │ graph · UI · SSE│   broker: github (issues, diff, PR)
                └──┬─────┬─────┬─┘
        A2A + user │     │     │  bearer, over *.apps.internal
         ┌─────────▼┐ ┌──▼─────────┐ ┌▼──────────────┐
         │sdlc-coder│ │sdlc-reviewer│ │ sdlc-deployer │
         │  goose   │ │ codex (plan)│ │    goose      │
         │ volume   │ │             │ │ volume · bits │
         └────┬─────┘ └─────┬──────┘ └──┬────────┬───┘
              └─────────────┴───────────┘        │ MCP (loopback proxy, user's CF token)
        broker (mTLS, each host's own identity)  ▼
                                     cloud-foundry-mcp-server ──► CF API (dev-* apps)
```

| App | Runtime | Host's broker systems | Agent's MCP servers | Disk |
|---|---|---|---|---|
| `sdlc-agent` (orchestrator) | none (graph, UI, triage `ChatClientAgent`) | `github` (issues, compare, PR) | n/a | container |
| `sdlc-coder` | goose | `github` (clone, commit, push) | none | block storage |
| `sdlc-reviewer` | codex, mode `plan`, policy deny | `github` (clone, read-only) | none | container |
| `sdlc-deployer` | goose | `github` (clone), `cloud-foundry` | `cloud-foundry` only | block storage |

Why separate apps instead of agent subprocesses in the orchestrator:
- **Security boundary.** An agent's shell runs as the same `vcap` user as the JVM that started it. Filtering the environment (work item A) stops *inheritance*. It does not stop that shell from reading `/proc/<jvm-pid>/environ` or the CF instance-identity key, or from opening other runs' clones. (To confirm with `cf ssh`.)
  - In its own app, an agent can only reach its host, which holds no OIDC client secret, no database, and only that role's systems.
  - The orchestrator's secrets are out of every agent's reach.
- **Agent identity.** The broker binds a delegation to the mTLS identity that presents it (`CredentialController`: the cert must match the delegation's `agent` claim). Each host exchanges for itself, so a delegation names `app:sdlc-coder`, not the orchestrator.
  - Least privilege is still each host's own choice (which systems it asks for) until the broker adds a per-agent policy (work item H).
- **Resources.**
  - Memory: about 650 MB per agent process, sized per role instead of one 6G container.
  - Disk: block storage only where builds happen.
  - Toolchains: JDK, Maven and Node only on the coder and deployer.
- **Independent restart, scaling and deploy.**

Residual risk to note: runs of the same role still share that host's container. One user's coder run can read another's clone on `sdlc-coder`. Full per-run isolation (e.g. a CF task per run on the host's droplet) is a later option.

## Identity model: yes, the user's identity reaches the agents

No token ever enters an agent process.

1. **User → orchestrator.** The user logs in with Spring Security `oauth2Login` against Keycloak (registration `sso`), as in `spring-ai-acp-chat/.../auth/SecurityConfig.java`.
   - The orchestrator keeps the user's access token fresh via `OAuth2AuthorizedClientManager` (refresh token).
   - Approval resumes always happen with the user present (they click Approve), so a fresh token is available then too.
2. **Orchestrator → host (A2A).** Every A2A call carries the user's access token as a bearer.
   - Each host is an OAuth2 resource server on the Keycloak issuer. It accepts only tokens whose `azp` is the orchestrator's client.
   - CF network policy allows only `sdlc-agent` → hosts.
   - Transport: internal routes with container-to-container TLS: `https://sdlc-<role>.apps.internal:61443`, Envoy with the host's instance identity. **Verified 2026-12-04** (step 9 probe): this foundation offers it, and the cert chains to "Diego Instance Identity Intermediate CA", which the container's system trust store accepts.
3. **Host → broker.**
   - The host exchanges the forwarded user token (RFC 8693, `POST /api/delegations/token`, mTLS with *its own* instance-identity cert) for a delegation: `sub` = the user, `agent` = the host app.
   - It does this once per (user, run) and caches the result.
   - The broker accepts any valid Keycloak user JWT as the subject (`SubjectTokenValidator` checks the signature, issuer and `sub` only), so this needs no broker change.
4. **Broker → agent.** The host's role pool gets a `BrokerMcpCredentialsProvider` for that role's MCP servers. acp-spring's per-session loopback `McpProxy` injects the user's OAuth token upstream. The agent only sees `http://127.0.0.1:<port>/<random>/<server>`.
5. **Principal on every turn.** The host sets `.attribute(AcpHarnessAgent.PRINCIPAL, ctx -> principal)` from the authenticated A2A request. The ThreadLocal resolver isn't relied on.
6. **Git runs as the user, outside the agents.**
   - Hosts clone, and the coder commits and pushes, with JGit and the user's GitHub token from the host's own delegation.
   - The orchestrator lists issues, reads the diff (compare API) and opens the PR with its own `github` delegation.
   - Commits are authored by the user, with `Co-authored-by:` trailers naming the agent role.
   - The PR body records the run id, the agent roster and the review verdicts.
7. **CF deploy runs as the user.**
   - The deployer agent calls `cloud-foundry-mcp` through the loopback proxy with the user's UAA token (`cloud_controller.*` scopes). `cloud-foundry-mcp` relays it to the CF API (`auth/UserScopedCfClientFactory`).
   - Teardown of the dev app is plain Java on the deployer host, with the same token.
8. **Env hygiene.** Still on (`environment.inherit=false`) inside every host. In a host, the agent's reach is that host's own identity and that role's systems.
9. **Missing grants.** At run start, the orchestrator checks the user's broker grant status for `github` and `cloud-foundry` (`BrokerStatusController` pattern). If one is missing, the run doesn't start, and the UI links to the broker's `/grants` page. A host that still gets `user_delegation_required` fails the A2A task with that code, and the orchestrator shows the same link.

## Pipeline graph (orchestrator, Spring AI Agent 0.8.0)

Built with `Graph.builder().inputType(Ticket.class)…` / `GraphBuilder.edge|conditionalEdge|transformingEdge`. The signatures were verified in `~/.m2/.../spring-ai-graph-0.8.0.jar` and `spring-ai-agent-0.8.0.jar`. Remote nodes are Spring AI Agent's `A2ARemoteAgent`, pointed at a host, with the bridge's bearer forwarding and typed output converter.

A pipeline run starts with `RunIdentification(sessionId = runId, runId = runId)`. `A2ARemoteAgent` sends the run's session id as the A2A `contextId`, so every call to a host carries the pipeline's run id.

```
triage       ChatClientAgent (Tanzu AI Models chat model), Ticket → Plan
 → implement  remote: sdlc-coder, A2A contextId = runId (the host's NAMED session),
              Plan|ReviewFeedback → ChangeSummary{headSha, files, summary}
              (the host clones/creates sdlc/<runId> on the first turn; commits and pushes after every turn)
 → reviews    AgentNodes.parallel("reviews", [security, standards], SelectionPolicy.all(), merge → ReviewVerdict)
              remote: sdlc-reviewer, one A2A agent; ReviewRequest{kind, headSha} picks the reviewer, which
              runs in its own ACP session; clones headSha → List<Finding>
 → conditionalEdge(verdict.blocking() && iteration < 3) → implement   (transformingEdge to ReviewFeedback)
 → deploy     remote: sdlc-deployer, DeployRequest{repo, headSha} → DeployResult{deployed, url, reason}
 → approve    AgentNodes.interrupt("approve", ApprovalPacket → ApprovalDecision)
 → conditionalEdge(decision.approved) → openPullRequest (Java: GitHub REST as the user, links the issue)
   else (changes requested) → implement with the approver's comment; (rejected) → cleanup
 → cleanup    (Java, after PR or reject: DELETE /runs/{runId} on every host, with the user's token:
              the deployer deletes the dev app; every host releases the run's sessions and workspace)
```

`prepareWorkspace` and `publishBranch` from the earlier design are gone. The coder host owns the branch, and every turn ends pushed.

Notes:
- **Hosts:**
  - One `AcpHarnessClientPool` per run and role, rooted at `runs/<runId>`, because the workspace is fixed per client.
  - Built with `AcpHarnessSettings.builder(runtimeId, workspace)` plus `.permissions(...)`, `.mcpServers(...)` and `.mcp(...)`, from the bound `AcpProperties` template.
  - Released on the orchestrator's cleanup call or after an idle TTL.
  - Each host has its own `RunCapacity` (concurrent runs, free disk).
- **Coder loop:**
  - The coder's NAMED session hears the findings only.
  - Session reuse across graph-cycle iterations is untested upstream (the name is agentName + sessionId + context path). Over A2A, each call is a new task, and so a new run on the host: `RunIdentification(sessionId = contextId, runId = taskId)`, as `AgentExecutorAdapter` maps it. With `contextId` = the pipeline's run id, the coder's session name is the same on every turn.
  - A host run's conversation starts empty (no `SessionFeature` on hosts). A NAMED session that continues is sent only the input, so nothing more is needed while the session lives.
  - After a host restart the session is gone, and an empty conversation means the fresh session would hear only the findings. So the coder's input always carries the plan as well as the feedback. The host renders only the feedback while its session lives, and both when the session is new. `AcpHarnessAgent.sessionName` is package-private, so in 3d the host either tracks its own sessions per `contextId` or asks acp-spring to expose the name.
  - A wire test through the bridge with `ScriptedAcpAgent` comes first in the host slice.
  - A run is pinned to the host instance that holds its session. Hosts start at 1 instance; with more, the orchestrator records the instance index and calls `<index>.sdlc-coder.apps.internal`.
- **Deploy agent:**
  - The host builds the artifact itself (the Java buildpack does not compile source; see C) and serves a one-time `bitsUrl` on its own internal route.
  - The agent inspects the repo to decide whether it is deployable (a web app with a buildpack-detectable stack), picks memory and env, and calls `pushApplicationFromSource`.
  - It returns a typed `DeployResult`. "Not deployable" is a valid result, not a failure.
  - The app name is `dev-<repo>-<runId>`.
- **Approval:**
  - The UI shows the diff (GitHub compare as the user), review verdicts, deploy URL and agent transcripts.
  - It resumes the run with `agent.resumeRun(runId, ApprovalDecision)`.
  - Run state (run id, stage, events, decision, host instance) persists in Postgres.
  - Checkpointing: `org.springframework.experimental.ai:spring-ai-agent-checkpoint:0.8.0` is on Maven Central (verified in step 1).
    - `CheckpointFeature(CheckpointStore)` is a `Feature` + `RunHook` + `TurnHook` + `NodeInterceptor`.
    - `CheckpointStore` has three methods: `save(RunIdentification, ResumeState)`, `getLatestSnapshot(RunIdentification)` and `delete(RunIdentification)`.
    - It ships `InMemoryCheckpointStore` and `FileCheckpointStore(File)`. We write a small `JdbcCheckpointStore` on Postgres, so an interrupted run survives an orchestrator restart.
  - The branch is pushed after every coder turn. So a host that lost a run's workspace (restart) re-clones `sdlc/<runId>`. A lost coder session is replaced by a fresh one, seeded with the plan and the last feedback.

## Work items by repository

### A. `../acp-spring` (0.9.0-SNAPSHOT): environment control

**Status (2026-12-03):** done. Merged to `main` as `4b73a7a` ([#50](https://github.com/spring-ai-community/spring-ai-acp-harness-client/pull/50)). As built:
- `config/EnvironmentSettings(inherit, passThrough)` is a new `AcpHarnessSettings` component, after `terminal`. The builder has `.environment(...)` and the default is `inherited()`.
- The policy is applied centrally in `AcpHarnessClientFactory`, not in `AcpHarnessEnvironment.layered`:
  - stdio: `Stdio.toAgentParameters(EnvironmentSettings)` → `inheritEnvironment(false)` plus the filtered vars;
  - `AcpHarnessProcessSupervisor` and `WorkspaceTerminals`: `narrow(builder.environment())`.
- `inherit=false` passes a fixed baseline (`PATH, HOME, USER, LOGNAME, SHELL, TERM, LANG, LC_*, TZ, TMPDIR, XDG_*, SSL_CERT_FILE, SSL_CERT_DIR`), plus the adapter's names, plus `pass-through`, which is additive. Matching ignores case, and a trailing `*` is a prefix.
- New SPI `AcpHarnessRuntime.environmentPassThrough()`: goose `GOOSE_*`, codex `CODEX_HOME`, opencode `OPENCODE_*`.
- Boot: `spring.ai.acp.harness.environment.inherit|pass-through`.
- Tests: `EnvironmentSettingsTests`, plus real-process checks that use surefire env vars (`ACP_HARNESS_TEST_APPLICATION_SECRET`, `ACP_HARNESS_TEST_AGENT_SETTING`):
  - stdio via the factory (`AcpHarnessClientFactoryEnvironmentTests`);
  - the supervisor;
  - terminals;
  - Boot binding.
- Docs (`configuration/permissions.md`, `properties.md`) and the CHANGELOG are updated.
- Verified: `./mvnw install` passed across all 18 modules. 836 tests ran with 0 failures; the 71 skipped are the opt-in live-agent suites. Formatting and NullAway are clean, and the SNAPSHOT is installed in `~/.m2` (reinstalled from `e8c2908` on 2026-12-03).
- For sdlc-agent: goose on CF has to get its provider config from `spring.ai.acp.harness.provider.*` (or `GOOSE_*`), not ambient `OPENAI_*` vars.
- Limit, which motivated the separate hosts: env filtering does not stop a same-UID shell from reading the parent JVM's `/proc/<pid>/environ`.

Original scope:

- Add a portable setting `spring.ai.acp.harness.environment.inherit` (default `true`, for compatibility). Add `environment.pass-through` as an allowlist, e.g. `PATH, HOME, LANG, TMPDIR`, plus the agent's own provider vars.
- Plumb it into `AcpHarnessSettings`, then `AcpHarnessEnvironment.layered(...)`, then the launch spec (`AgentParameters.inheritEnvironment(false)`) and the goose-serve `AcpHarnessProcessSupervisor`.
- Apply the same policy to `WorkspaceTerminals.start()`. It runs the agent's ACP `terminal/create` commands in the JVM, and its `ProcessBuilder` also inherits the whole JVM env. Without this, an agent could still run `env` through a terminal. (`GitSkillFetcher` is the harness's own git call and stays as it is.)
- Add tests:
  - A wire/contract test showing a JVM env var does not reach the subprocess when `inherit=false`.
  - The same check for a terminal command started through `terminal/create`.
  - Update `docs/configuration/` and the CHANGELOG.
- Follow `AGENTS.md`: NullAway, `spring-javaformat:apply`, and no vendor names in core.

### B. `../agent-credential-broker`: restore the `cloud-foundry` target

**Status (2026-12-03):** done. On `main`: `2dee3f7` (Boot 4.0.5 → 4.2.0), `756605c` (target). As built:
- The `cloud-foundry` target uses RFC 9728 discovery against `https://cloud-foundry-mcp-server.apps.tas-ndc.kuhn-labs.com/mcp`, which leads to `login.sys` (authorize/token from its `openid-configuration`, PKCE S256). Scopes: `openid cloud_controller.read cloud_controller.write`; the old `cloud_controller.admin` is dropped.
- The client is the `agent-credential-broker-cf` **service key** on `agent-sso` (authorization_code, redirect `https://agent-credential-broker.apps.tas-ndc.kuhn-labs.com/oauth/callback`). It is passed as `CF_MCP_OAUTH_CLIENT_ID/_SECRET` via the manifest and `vars.yaml`. **Do not bind `agent-sso` to the broker**: a p-identity binding overrides its Keycloak login.
- The user granted it on 2026-12-03; the broker reports `CONNECTED`. Access tokens last 12 h (SSO plan default). Not yet verified: that the stored token carries `cloud_controller.*` and works through the delegation API (mTLS). The first sdlc-agent deploy run will exercise this.
- The broker's leftover `CF_API_URL` env var is unused.

Original scope:

- Reinstate the `broker.target-systems` entry removed earlier (`git log -S "name: cloud-foundry"`). It is OAuth authorization code via RFC 9728 discovery against cloud-foundry-mcp, with scopes `openid cloud_controller.read cloud_controller.write`.
- Point `mcpServerUrl` at the deployed cloud-foundry-mcp.

### C. `/Users/corby/Projects/cloudfoundry/cloud-foundry-mcp`: push from source bits

**Status (2026-12-03):** done and deployed. On `main`: `7a0891a` (Boot 4.2.0 / Spring AI 2.1.0 / cf-java-client 5.19 / mcp-server-security 0.1.15), `efbbbc1` (push tool), `cb82661` (logs tool). As built:
- Deployed as `cloud-foundry-mcp-server` in `solution-architects/goose`, bound to `agent-sso` (p-identity `uaa` plan). URL: `https://cloud-foundry-mcp-server.apps.tas-ndc.kuhn-labs.com/mcp`. RFC 9728 metadata advertises `https://login.sys.tas-ndc.kuhn-labs.com`; JWTs are validated against the `uaa.sys` issuer. Env: `CF_ORG/CF_SPACE` defaults, `CF_DEPLOY_ALLOWED_SOURCE_HOSTS=sdlc-agent.apps.internal`, `CF_DEPLOY_ALLOWED_SPACES=goose`, `CF_DEPLOY_APP_NAME_PREFIX=dev-`. Redeploy with `cf push --vars-file=vars.yaml` from the repo. The manifest is parameterized (`02a6bc4`): `SSO_SERVICE`, `CF_ORG/CF_SPACE` and the `CF_DEPLOY_*` guardrails are vars. The goose values live in the local, gitignored `vars.yaml`; `vars.yaml.example` documents the keys.
- `pushApplicationFromSource(applicationName, sourceUrl, buildpacks?, memory?, disk?, instances?, environment?, organization?, space?)` → `DeployResult{succeeded, state, urls, message, recentLogs}`. It uses cf-java-client `pushManifestV3`: create or update, random route on first push, staging up to 15 min, running up to 5 min. A failed staging or start is a result carrying 60 log lines, not a tool error.
- **No CNB**: `diego_cnb` is disabled on this foundation and there are no CNB buildpacks, so the tool uses the buildpack lifecycle and auto-detects unless `buildpacks` is given. **The Java buildpack does not compile source**, so for Spring Boot repos the deployer host must build the jar and serve that, not the source tree (a jar is a zip).
- Guardrails: `allowed-source-hosts` empty disables the tool. Also: http(s) only, no user info, no redirects, 256 MB / 2 min limits, and messages never echo the URL query (the bits token).
- Old `pushApplication` (a path on the server's own disk, hard-coded Java 17) removed. Also removed the `io.modelcontextprotocol=DEBUG` default, which logged full tool arguments.
- New `applicationLogs(applicationName, lines?, sources?, ...)`: reads Log Cache newest-first like `cf logs --recent`, with an optional source filter (`APP`, `STG`, `RTR`, ...). Note that **Log Cache retention here is short** (an app's logs from ~30 min earlier were already evicted), so the deploy agent should read logs right after deploying.
- The public route is behind Cloudflare, which 403s the `Python-urllib` user agent. Java/Reactor Netty UAs are fine.
- **Follow-up for the host topology** (vars only, no code): `CF_DEPLOY_ALLOWED_SOURCE_HOSTS=sdlc-deployer.apps.internal`, and the network policy becomes `cloud-foundry-mcp-server → sdlc-deployer`.
  - ✅ Done 2026-12-04: the value is set in the local `vars.yaml`. The jar was rebuilt from `cb82661` and pushed with `cf push --vars-file=vars.yaml`; `cf env` shows the new value. `/mcp` answers 401 without a token, and the RFC 9728 metadata is unchanged.
  - The network policy waits for step 9, since `sdlc-deployer` isn't pushed yet. It is in the CF post-push list under D.
  - Seen in the startup log: cf-java-client's version-compatibility check fails with `UaaException: invalid_client: Bad credentials`. The app has no credentials of its own (it calls the CF API with each user's token), and it started anyway. It is not known whether earlier deploys logged the same.

Original scope:

- Add a new tool `pushApplicationFromSource(applicationName, sourceUrl, lifecycle=cnb|buildpack, buildpacks?, memory?, disk?, env?, organization?, space?)` in a new `deploy` feature package. The steps:
  1. Download the zip from `sourceUrl` to a temp file.
  2. Create a CF v3 app with a CNB lifecycle (`client.v3.CnbData` exists in cloudfoundry-client 5.16) and Paketo buildpacks by default.
  3. Upload the package, stage, start, map a random route, and return `{url, state, logsTail}`.
- **Guardrails** (properties):
  - `cf.deploy.allowed-source-hosts`: SSRF allowlist, e.g. `sdlc-agent.apps.internal`.
  - `cf.deploy.allowed-spaces`: e.g. `dev`.
  - `cf.deploy.app-name-prefix`: `dev-`.
  - Refuse anything outside these.
- Fix the existing `pushApplication` hard-coded JRE 17 only if it is trivial; otherwise leave it.
- Add unit tests for the guardrails and the request construction.

### D. `sdlc-agent` repo (the main work)

**Build:**
- Multi-module Maven, Boot 4.2.0, Spring AI 2.1.0, Java 21. Package-by-feature, records and lambdas.
- Modules:

| Module | What | CF apps |
|---|---|---|
| `a2a-agent-bridge` | What Spring AI Agent's A2A modules leave to the application (work item F). No sdlc or ACP dependencies. Package `org.tanzu.agent.a2a`, renamed on contribution. | n/a (library) |
| `sdlc-host` | The agent host. One codebase; the role comes from `SDLC_HOST_ROLE=coder\|reviewer\|deployer`. | `sdlc-coder`, `sdlc-reviewer`, `sdlc-deployer` |
| `sdlc-orchestrator` | Graph, UI, persistence. The CF app keeps the name `sdlc-agent`. | `sdlc-agent` |
| `sdlc-contract` | The typed records the orchestrator and hosts exchange (`Plan`, `ChangeSummary`, `Finding`, ...). Plain records, no Spring. Added in 3d with the first record. | n/a (library) |
| `sdlc-broker-client` | The Agent Credential Broker client both sides use (`org.tanzu.sdlc.broker`): token exchange over mTLS, credential requests, grant status. No Spring. Moved out of the host in 3e. | n/a (library) |
| `sdlc-wire-tests` | Tests only (step 4): the orchestrator and the three hosts in one JVM, over A2A. Not installed or deployed. | n/a |

- ✅ 3b split 3a's single-module skeleton into these (`sdlc-agent-parent` is the root aggregator):
  - `AgentRuntimes` and the `AcpProperties` template → `sdlc-host` (`org.tanzu.sdlc.host.agents`), with the acp-spring auto-configuration exclusions and `environment.inherit: false`;
  - schema, Postgres and Flyway → `sdlc-orchestrator`. The orchestrator has no acp-spring dependency; a test asserts that no ACP client class is on its classpath.
- The frontend build (`frontend-maven-plugin` 1.15.1, a profile active once `src/main/frontend/package.json` exists) moved into `sdlc-orchestrator`.
- **Executable jars carry the `exec` classifier** (step 4): `sdlc-host-<version>-exec.jar` and `sdlc-orchestrator-<version>-exec.jar`. The plain jar stays each module's artifact, so `sdlc-wire-tests` can put both apps on its classpath. `cf push` (step 9) pushes the `-exec` jars.
- a2a-java is pinned with `a2a-java-sdk.version` (1.4.0.Final), not with its BOM. The BOM also manages slf4j, logback, JUnit and Mockito, and importing it broke Boot's Micrometer wiring.

**`a2a-agent-bridge`** (from the 3b research below):

**Status (2026-12-03):** built in 3c. As built, under `org.tanzu.agent.a2a`:
- `server`:
  - `A2aServerConfiguration`, an auto-configuration active when the app declares an `AgentExecutor` and an `AgentCard` bean. It builds the SDK objects itself and keeps them out of the context: Spring honours their CDI annotations (`@Inject` fields, `@PostConstruct`) and would re-inject over the builder's settings.
  - `A2aJsonRpcController`: `POST /a2a` (`a2a.server.path`) for every method, SSE for `SendStreamingMessage`/`SubscribeToTask` (`X-Accel-Buffering: no`); `GET /.well-known/agent-card.json`, which resolves a relative interface URL (`/a2a`) against the request, so a host's card names the address it was reached at (`*.apps.internal` on CF, a random port in tests). The SDK gets a `User` wrapping the servlet request's principal (Spring Security's `Authentication`), so the bridge needs no Spring Security API.
  - `ProgressForwardingExecutor` (builder: codec, callers, failure classifiers, flush interval). It runs with model streaming, buffers encoded events for 500 ms and merges what the codec allows (text deltas), then sends one `working` update. Nothing is emitted after a cancel.
  - `A2aCallers`/`A2aCaller`: the caller by run id; `callers.attribute(caller -> ...)` is the agent attribute function.
  - `FailureClassifier`: a `TaskFailedException` anywhere in the cause chain is recognized; anything else fails the task as `internal`, without the exception's message.
  - `TaskOwnership`, the SDK's `TaskAuthorizationProvider`: a task belongs to the caller who created it, and other callers are told it doesn't exist. (The SDK's builder defaults to `authorizationRequired` and, without a provider, refuses every request.)
  - `BoundedTaskStore` around the SDK's `InMemoryTaskStore`: drops progress messages from task history (the SDK moves every status message into history) and forgets a task `a2a.server.task-retention` (1 h) after it ends.
  - `JsonRpcTransportMetadata`, registered with `ServiceLoader`: the SDK checks the card's transports against the ones registered, which only its Quarkus integrations do.
  - Properties `a2a.server.*`: `path`, `stream-timeout` (1 h), `blocking-timeout` (30 min), `task-retention` (1 h).
- `client`: `BearerForwarding.of(tokenSupplier)` (a `configureClient` customizer; the supplier is asked per call) and `DataPartOutput.of(type)`.
- `progress`: `EventCodec` (`encode`, `decode(encoded, clientPath)`, `coalesce`; `EventCodec.of(...)` combines), `EncodedEvent(type, path, data)`, `ModelFrameCodec` (text and reasoning deltas; complete frames aren't forwarded, since the deltas carried them), and `ProgressMessages`, the wire format: a status message marked in its metadata, one data part `{type, path, data}` per event. `ProgressMessages.decode(A2AClientEvent, codec)` is the orchestrator's entry point.
- `failure`: `FailureReason(code, message)` travels as the `failed` status message: a text part `[code] message` (which `A2ANativeRemoteAgent` puts in the client's `RunException`) and a data part. `FailureReason.from(Throwable)` and `.from(Message)` read it back on the client.
- Tests (21): `A2aBridgeWireTests` runs `A2ARemoteAgent` against a real server on a random port, a resource server like the hosts, with a scripted agent behind `ConvertingAgent`: typed round trip streamed and blocking, progress (one merged delta, a custom event, none left in history), a blocking call outliving the SDK's 5 s wait, interrupt and resume of the same task, cancel (task `CANCELED`, server run interrupted), bearer refused, ownership (another user gets "task not found"), failure reasons (given and `internal`), two tasks of one context at once, JSON-RPC parse errors. Unit tests for the codec, the task store and failure reasons.
- Answers to the 3c questions:
  - The SDK does **not** serialize two tasks of one `contextId`: they run at the same time, so the parallel reviewers can share the pipeline's.
  - `ClientCallInterceptor`s **do** apply on the streaming path (`JSONRPCTransport.sendMessageStreaming` applies them; the wire test's streamed calls carry the user).
  - The remote timeout is the orchestrator's to set per host: done in 3f (`sdlc.hosts.<role>.timeout`).
- Found along the way:
  - The SDK's `DefaultRequestHandler.Builder` sets test-oriented waits for a blocking `SendMessage`: 5 s for the agent (after which it answers with the task still `working`, and a non-streaming `A2ANativeRemoteAgent` waits forever) and 2 s for its own event consumer, whose graceful close alone takes ~1.5 s. The bridge sets them by reflection (no setter): `a2a.server.blocking-timeout` and the SDK's production default of 5 s. Even so a blocking call costs ~1.5–3 s more than a streamed one, so the orchestrator should stream.
  - A streamed call's errors (an HTTP 401, a JSON-RPC error) go to the A2A client's streaming error handler, which `A2ANativeRemoteAgent` doesn't set, so the run fails only when its timeout expires. A blocking call fails at once. Upstream item in F; until then the orchestrator should check the user's token before a run.
- For the hosts (3d): security must permit the card path without credentials and `ASYNC` dispatches (which end a streamed response); map the caller to `PRINCIPAL` with `callers.attribute(...)`; add a `FailureClassifier` for the broker's `user_delegation_required` and throw `TaskFailedException("capacity", ...)` from `RunCapacity`; declare the card's interface as `/a2a`.
- **Reused from Spring AI Agent 0.8.0, as is:**
  - `A2ARemoteAgent<I, O>` (client) is the graph node. It already maps:
    - input → parts (`String` → text part, anything else → data part);
    - session id → `contextId`;
    - `input-required`/`auth-required` → `InteractionRequiredException`, and resume → a message on the same task;
    - run cancel → `tasks/cancel`;
    - each client event → an `A2AClientEvent` published on the run.
  - `ConvertingAgent` (server) exposes a typed `Agent<I, O>` as parts in and artifacts out (data part ↔ `I`, `O` → data-part artifact).
- **Built here:**
  - `A2aJsonRpcController`: a JSON-RPC endpoint on Spring MVC (A2A v1.0 only, since both ends are a2a-java 1.4).
    - It serves `SendStreamingMessage`/`SubscribeToTask` as SSE from `JSONRPCHandler.onMessageSendStream`'s `Flow.Publisher`. `A2ARemoteAgent` uses the streaming client whenever its run streams, and only streaming carries progress.
    - It builds the `ServerCallContext` with a `User` adapted from Spring Security's `Authentication`.
  - `A2aServerConfiguration`: the SDK wiring (`DefaultRequestHandler`, `InMemoryTaskStore`, `MainEventBus` and its processor, `InMemoryQueueManager`, an executor, the agent card). Modelled on spring-ai-a2a's auto-configuration.
  - `ProgressForwardingExecutor`: an `AgentExecutor`, extending what `AgentExecutorAdapter` does:
    - runs the agent with `modelStreaming = true`. The adapter's `run(parts, id)` doesn't stream, so `AcpHarnessAgent` would emit no text deltas;
    - forwards progress events (`ModelFrameEvent`, an agent's own events) as `working` status updates whose message carries a data part, through an `EventCodec` SPI (`AgentEvent` → optional data);
    - fails a task with a message carrying a reason code (e.g. `user_delegation_required`, `capacity`); the adapter calls `fail()` with none;
    - records the caller per task id (= the host's run id) in `A2aCallers`, so that an agent attribute (`PRINCIPAL`) can resolve it from `context.getRunId()` on any thread.
  - Client side:
    - `BearerForwarding`, a `ClientCallInterceptor` added through `configureClient(b -> b.withTransport(JSONRPCTransport.class, new JSONRPCTransportConfigBuilder().addInterceptor(...)))`. `A2ANativeRemoteAgent` passes a null `ClientCallContext`, so the token can't travel with a call. The interceptor is bound to one user's token supplier, so the orchestrator builds the remote nodes per run;
    - `DataPartOutput`, the output converter: a single data-part artifact → `O` with Jackson. The default converter only handles `String`;
    - the `EventCodec`'s decode side, applied to `A2ATaskUpdateEvent` status messages by the orchestrator's `RunEventMapper`.
- **Not used:**
  - `spring-ai-a2a` 0.4.0 (server). Its `MessageController` answers the streaming methods with `UnsupportedOperationError`. It always passes `UnauthenticatedUser` (a TODO in its source). It serves one card and executor at `/`. Its auto-configuration activates whenever `ChatClient` is on the classpath, so exclude it if it ever comes in transitively.
  - `spring-ai-agent-utils-a2a` 0.14.0. It is a text-only `ChatClient` subagent tool that blocks for 60 s, on the older `io.a2a` 0.3.x SDK line.
- **Verified in 3c** (status above): two tasks of one `contextId` run at the same time; `ClientCallInterceptor`s apply on the streaming path. `A2ANativeRemoteAgent`'s default timeout is 5 min; since 3f each host has its own (coder 40 min, reviewer 25, deployer 45), above the harness turn timeout (15 min) plus clone and build time.

**`sdlc-host`** packages, under `org.tanzu.sdlc.host`:

**Status (2026-12-03):** built in 3d. One app, three roles (`sdlc.host.role` = `coder` | `reviewer` | `deployer`, from `SDLC_HOST_ROLE`). As built:
- `identity`:
  - `HostSecurity`: a stateless resource server. Permitted without a bearer: the card path, `/bits/*`, `/actuator/health/**`, and `ASYNC`/`ERROR` dispatches. The decoder is lazy (`SupplierJwtDecoder` over `withIssuerLocation`) and validates the issuer and `AuthorizedParty` (`azp` = `sdlc.identity.orchestrator-client-id`).
  - `RunUser` (sub, display name, email, the bearer) is taken from the A2A caller.
  - The broker client was ported from spring-ai-acp-chat as `CredentialBroker`/`HttpCredentialBroker`/`InstanceIdentitySSLContextFactory`, and is active when `broker.base-url` is set. In 3e it moved to the `sdlc-broker-client` module (`org.tanzu.sdlc.broker`), which the orchestrator shares; `HttpCredentialBroker.connect(baseUrl, allowInternalHostnameMismatch)` holds the mTLS setup both apps used to repeat.
  - `RunDelegations` caches one delegation per (run, user) and refreshes it 2 min before it expires. `user_delegation_required` becomes a `TaskFailedException` that carries the grant URL. Without a broker there is no credential: git is anonymous and MCP calls go out without credentials (local runs, tests). `BrokerMcpCredentials` is the per-run `McpCredentialsProvider`.
- `workspace`:
  - `WorkspaceVolume`: root comes from `VCAP_SERVICES` `block-storage[].volume_mounts[].container_dir`, then `sdlc.workspace.root`, then `./runs`. It holds `runs/<runId>` (the id is validated, so it can't name another directory) and `cache/`.
  - `RunWorkspace` (JGit) does `openBranch` (it continues `origin/<branch>` if the branch was pushed already), `checkout(sha)` (reset and clean), `commitAndPush` (as the user, `--no-verify`, unsigned, `HEAD:refs/heads/<branch>`), `diff(base, max)` from the merge base, and `head`.
  - `NoHooksFs` keeps a clone's hooks from running.
  - `GitRemotes` allows only clone URLs under `sdlc.workspace.allowed-repositories` (default `https://github.com/`): no userinfo, query or `..`. Tokens stay in memory and are never written to `.git/config`.
- `toolchain`:
  - The pieces are as planned: `ToolchainRequirements`, `NodeVersions` (npm ranges, `lts/*`, `lts/<name>`, `node`), `Toolchains` (`ReentrantLock` + `FileLock`, SHA-256, `tar -xzf` into a staging directory, then an atomic move, and macOS `Contents/Home`), `PublicToolchainSource` (Adoptium, nodejs.org) and `RunEnvironment`.
  - `RunToolchains.prepare(repo)` is what the turns call. It fails a task as `toolchain_unavailable`, and `sdlc.toolchain.enabled=false` turns it off.
- `run` (a new package; the plan had these pieces under `a2a`):
  - `HostRuns`/`HostRun`: each run has its owner, its workspace, its lazily built pool and agents, and its toolchain environment. A run belongs to its first user, and anyone else gets `run_owned_by_another_user`. An idle sweeper (`sdlc.runs.idle-ttl`, 12 h) releases idle runs and orphan directories.
  - `RunCapacity` (`sdlc.runs.max-runs`, plus the volume's `min-free`) fails a task with `capacity`.
  - `RunController` serves `DELETE /runs/{runId}?repo=`: 403 for anyone but the owner. Otherwise it runs every `RunCleanup` (the deployer's `Teardown`), releases the pools, delegations and workspace, then answers 204.
- `agents`:
  - `HostRole` gives each role its runtime, mode, permissions, broker systems, MCP servers and whether it needs toolchains:
    - coder: goose, auto-approve, `github`;
    - reviewer: codex, mode `plan`, deny, `github`;
    - deployer: goose, auto-approve, `github` + `cloud-foundry`, MCP `cloud-foundry`.
  - `RolePools` maps the `AcpProperties` template plus the role onto a per-run `AcpHarnessClientPool`. The run's env is merged into the template's `runtimes.<id>.env` block. `AgentConnector` is the seam that tests swap.
  - `RunTurns` frames each turn:
    - `begin` takes the caller, opens or joins the run, checks capacity, and gets credentials;
    - `ask` runs a NAMED `AcpHarnessAgent<String, O>` with `PRINCIPAL` = the caller, the instructions from `agents/<name>.md`, and typed output. It says whether the session is **continuing**: the run's pool already has a session named `<agent>.…`.
  - `CoderAgent` (`ImplementRequest` → `ChangeSummary`) works on branch `sdlc/<runId>`. A new session gets the plan (with the feedback, if any); a continuing one gets only the feedback. The host commits as the user with the agent's `commitMessage`, plus `Co-authored-by: sdlc-coder` and `Sdlc-Run: <runId>`.
  - `ReviewerAgent` (`ReviewRequest` → `ReviewReport`) delegates to `security-reviewer` or `standards-reviewer`, each its own session. **Change:** the host checks out the SHA and puts the JGit diff in the prompt, since a reviewer in plan mode with every permission denied can't run `git diff`. This costs no more tokens than the agent reading the same diff as a tool result, and it saves a model round trip. How much is sent:
    - a new session gets the plan and the whole change against the base;
    - a continuing session gets only the commits since the one it last reviewed, plus each file the whole change touches with its +/- counts. `HostRun` records the last reviewed commit per reviewer. Re-sending the full diff every round would leave near-copies of it in the session's history, re-read on every turn;
    - a continuing session whose branch no longer descends from that commit (rewritten) gets the whole change again;
    - a patch over 120k chars is left out, and the files are listed for the reviewer to open.
  - Why plan mode with deny, rather than codex's `agent` sandbox plus our own limits:
    - a reviewer must not change the commit it reviews, and the two reviewers share one clone;
    - it reads untrusted content (an injection surface);
    - on this host a shell could read other users' clones and the model key in its environment, and egress is open;
    - codex's `read-only` mode still writes inside the workspace;
    - whether codex's Linux sandbox works in a CF container is unverified.
    
    Revisit giving reviewers a shell once runs are isolated (CF task per run).
- `a2a`: `HostA2aConfiguration` sets up:
  - `ProgressForwardingExecutor(ConvertingAgent(role agent))` with `EventCodec.of(ModelFrameCodec, AcpHarnessEventCodec)`;
  - `HostFailures`: an ACP capacity error becomes `capacity`, a busy session `session_busy`;
  - the card: `sdlc-<role>`, streaming, JSON in and out, one skill, a `bearer` JWT scheme, interface `/a2a`.
- `progress`: `AcpHarnessEventCodec` (work item G, local first) is versioned (`v: 1`) and carries `runtime`. It encodes `acp.tool-call.started` / `.updated`, `acp.plan`, `acp.usage` and `acp.mode`. A tool call's content (diffs, terminal output) isn't forwarded. Text travels as model frames.
- `deploy` (only when `sdlc.host.role=deployer`):
  - `ArtifactBuilder`: `./mvnw -B -DskipTests package`, or `./gradlew --no-daemon -x test bootJar|assemble`, with the run's `RunEnvironment`. It picks the largest jar that isn't `-plain`/`-sources`/`-javadoc`/`-tests`. Anything else is zipped as source, without `.git`, `node_modules` or build output. A build failure, or a missing wrapper, is a `DeployResult` with the log's tail, not a task failure.
  - `BitsTokens` + `BitsController` serve `GET /bits/<token>` once, before it expires (`sdlc.deploy.bits-ttl`, 30 min). The token is revoked when the turn ends. The URL is built from `sdlc.deploy.bits-base-url` (`SDLC_BITS_BASE_URL`, the internal route).
  - `DeployerAgent` gives one goose turn: decide whether the app is deployable; if so, `pushApplicationFromSource` named `DevApps.name` = `dev-<repo, ≤20>-<runId, ≤12>`, lower case (shortened so random routes stay under DNS limits).
  - `Teardown` deletes that app through the CF v3 API with the user's `cloud-foundry` delegation. With no `sdlc.deploy.cf-api-url` (`CF_API_URL`), it only logs.
- `sdlc-contract` (a new module; records only, jspecify): `Repo`, `Plan`, `ImplementRequest`, `ReviewFeedback`, `ChangeSummary`, `ReviewKind`, `ReviewRequest`, `Severity` (`blocking()` = HIGH or worse), `Finding`, `ReviewReport`, `DeployRequest` and `DeployResult`. `ReviewVerdict`, `ApprovalPacket` and `ApprovalDecision` are orchestrator-side (`pipeline`, built in 3f): the hosts never see them.
- Config: `application.yaml` disables client terminals and sets `environment.inherit: false`.
- Tests (66 in the host, 5 in the contract):
  - **`CoderSessionWireTests`** uses `A2ARemoteAgent` with `BearerForwarding`, a RANDOM_PORT host, a `ScriptedAcpAgent` (`@TestBean AgentConnector`), a test `JwtDecoder` and a bare git origin. It shows:
    - two turns with one `contextId` use one agent process and one ACP session, and the second prompt holds only the feedback;
    - the session's principal is the user;
    - the commit is the user's, with the co-author;
    - the branch is on the origin;
    - the text deltas and the tool call reach the client;
    - another user is refused;
    - `DELETE` works for the owner only;
    - a disallowed repository is refused before any agent starts;
    - the card is as described.
  - **`ReviewerSessionWireTests`**:
    - a second review in the same session gets only the new commit's patch and the file list;
    - the security and standards reviews of a commit run at once, as two sessions;
    - findings carry the request's kind.
  - Unit tests:
    - codec round trip through JSON;
    - `ToolchainRequirements`, with sample repos for Maven, Gradle (Kotlin and Groovy), version files and Node;
    - `NodeVersions`;
    - `Toolchains` with a fake source and archives built in the test: installs once (also under concurrency), macOS home, a SHA mismatch leaves nothing behind;
    - `RunWorkspace` (push, continue a pushed branch, checkout, diff against the base and since a commit, no hooks), `WorkspaceVolume`, `GitRemotes`;
    - reviewer prompts (new, continuing, rewritten branch, unchanged commit, too long);
    - `AuthorizedParty`;
    - `ArtifactBuilder` with fake wrappers;
    - `BitsTokens`, `DevApps`;
    - `RolePools` (reviewer settings);
    - deployer context: one-time `/bits` without a bearer.
- Not covered by tests yet (step 9's end-to-end run; the deployer turn on the wire is covered by step 4):
  - `HttpCredentialBroker` against the broker;
  - `PublicToolchainSource` against Adoptium and nodejs.org;
  - `Teardown` against CF.
- Found along the way:
  - Boot 4 has no `RestClient.Builder` bean without the restclient starter, so `Teardown` falls back to `RestClient.builder()`.
  - The coder's first turn pushes the branch even when the agent changed nothing, so the reviewers always have a SHA.
- `identity`:
  - resource server (Keycloak issuer, `azp` = orchestrator client);
  - broker client, ported from `spring-ai-acp-chat/.../broker/`: `HttpCredentialBroker`, `InstanceIdentitySSLContextFactory`, `BrokerMcpCredentialsProvider`;
  - `RunDelegations`: exchange per (user, run) for this role's systems, cached.
- `workspace`:
  - `WorkspaceVolume` (block storage, below);
  - `RunWorkspace`: JGit clone or fetch, checkout of a SHA, and for the coder, commit and push with `Co-authored-by:`; release.
- `toolchain` (coder and deployer):
  - `ToolchainRequirements` reads what the clone asks for:
    - Java: `maven.compiler.release` or `java.version` in `pom.xml`, a Gradle `toolchain { languageVersion }`, `.java-version`, `.sdkmanrc`; default 21.
    - Node: `.nvmrc`, `.node-version` or `package.json` `engines.node`; default the current LTS; none if there's no `package.json`.
  - `Toolchains` installs a requirement once into `cache/jdks/<major>` and `cache/node/<version>` on the volume. JDKs come from the Adoptium API and Node from `nodejs.org`, each SHA-256 verified. Installs are guarded by a file lock, so concurrent runs share one download.
  - `RunEnvironment` yields the run's env values: `JAVA_HOME`, a `PATH` with the toolchain `bin` directories first, and the cache locations (`MAVEN_OPTS=-Dmaven.repo.local=…`, `GRADLE_USER_HOME`, `npm_config_cache`, `XDG_CACHE_HOME`). `RolePools` merges them into the run's pool settings as the tier-3 `env` block (`RuntimeOptions.of(Map.of("env", …))`). Every adapter applies that block last (`AcpHarnessEnvironment.layered`), for stdio agents and the supervised `goose serve` alike, so no acp-spring change is needed. `PATH` is set whole: the toolchain directories followed by the JVM's own `PATH`.
  - Hosts set `terminal.enabled: false`. ACP client terminals (`terminal/*`) get only the narrowed JVM environment plus what the agent asks for, not the tier-3 block. With them off, goose and codex run commands in their own processes, which carry the run's env.
  - The deployer's `ArtifactBuilder` runs the build with the same `RunEnvironment`.
- `agents`:
  - `HostRole` (CODER, REVIEWER, DEPLOYER) and the role's agents (reviewer: SECURITY, STANDARDS);
  - `RolePools`: a per-run `AcpHarnessClientPool` built from the `AcpProperties` template;
  - the `AcpHarnessAgent` builders, with `PRINCIPAL` and typed output;
  - instructions in `src/main/resources/agents/*.md`;
  - `SkillsProperties` (`sdlc.skills`): the organization's skills, from one Git repository (`../sdlc-standards`) on a branch, so an edit reaches the next run; which skills each role gets is config. The coder gets none, so that the reviewers visibly hold the change to the standards (a deliberate choice for the demo).
- Standards and skills:
  - The standards reviewer applies only the organization's rules (`org-standards` skill), the same for every repository. A repository's own conventions are its owners' and its build's to enforce. Findings cite a rule ID (`Finding.rule`), and each `ReviewReport` lists the skills and the commit of each (`SkillVersion`) that it applied.
  - The harness installs skills into the clone (`.agents/skills/`). `workspace.InstalledSkills` keeps them out of the coder's commit (`.git/info/exclude`), keeps them across checkouts, and keeps them out of the deployer's source zip.
  - Agents read a repository's own instruction files too (`AGENTS.md`, `.agents/`, …). The host reports each one a change touches as a non-blocking security finding (`SDLC-AGENT-001`), whatever the reviewer says.
  - **Done in the orchestrator (3f):** the PR description and the approval packet show the rule IDs of the findings and the skills versions the reviews applied ("Reviewed against org-standards@8ae7aaf85bd1").
- `a2a`:
  - one A2A agent per host, the role's typed agent wrapped in `ConvertingAgent`, behind the bridge's executor. The reviewer host's agent takes a `ReviewRequest{kind, headSha}` and delegates to the security or the standards `AcpHarnessAgent`. Each has its own name, so each gets its own ACP session even though both share the pipeline's `contextId`;
  - the agent card (bearer security scheme, streaming capability);
  - `contextId` = the pipeline's run id, so the NAMED session is stable across turns;
  - `RunCapacity`;
  - `DELETE /runs/{runId}` (plain REST, the user's bearer): releases the run's pools and workspace. On the deployer, it first deletes `dev-<repo>-<runId>`.
- `deploy` (deployer role only):
  - `ArtifactBuilder` builds the jar (or zips the source for non-JVM stacks) on the volume;
  - `BitsController` serves it on `sdlc-deployer.apps.internal` with a token, an expiry and single use;
  - `Teardown` deletes `dev-<repo>-<runId>` via the CF API with the user's token.

**`sdlc-orchestrator`** packages, under `org.tanzu.sdlc`:

**Status (2026-12-04): `identity` and `github` built in 3e.** As built:
- `identity`:
  - `IdentityConfiguration`: one `SecurityFilterChain`. Permitted without a session: health, info, `/auth/status`, `/favicon.ico`, and `ASYNC`/`ERROR` dispatches (for the SSE streams of 3g). `/api/**` answers 401; any other path redirects to `/oauth2/authorization/sso`, whatever the browser accepts. `oauth2Login` with that login page, RP-initiated logout (`OidcClientInitiatedLogoutSuccessHandler`, back to `/`), and `csrf.spa()`: the UI's POSTs carry the `XSRF-TOKEN` cookie as `X-XSRF-TOKEN`, which Angular's `HttpClient` does by itself.
  - `OidcRegistration`: the one registration, `sso`, discovered from `sdlc.identity.issuer-uri` on first use instead of at startup (the app starts and serves health with Keycloak down, like the hosts' lazy decoder; a failed discovery is retried). `client-id`/`client-secret` from `OIDC_CLIENT_ID`/`_SECRET`, scopes `sdlc.identity.scopes` (default `openid, profile, email`). **The principal name is `sub`**, the id the hosts and the broker know the user by, and the key of the user's tokens and runs.
  - `UserTokens`: `AuthorizedClientServiceOAuth2AuthorizedClientManager` with the refresh-token provider over the `InMemoryOAuth2AuthorizedClientService` that sign-in fills (`AuthenticatedPrincipalOAuth2AuthorizedClientRepository`). `accessToken(userId)` works off any request (a run's own threads) and refreshes within the 60 s skew; `bearer(userId)` is the supplier for `BearerForwarding.of(...)`, asked on every A2A call. No tokens, or a refused refresh (which forgets them), is `SignInRequiredException` (`sign_in_required`).
  - `SignedInUser` (id = `sub`, username, display name, email) from the `Authentication`.
  - Broker: `BrokerProperties` (`broker.base-url`, `public-url`, `tls.allow-internal-hostname-mismatch`), the `CredentialBroker` bean when `base-url` has text. `Delegations` caches one delegation per (user, systems), replaced 2 min before expiry; each names `app:sdlc-agent`.
  - `UserCredentials.credential(userId, system)`: the orchestrator's own delegation covers only `sdlc.identity.broker-systems` (`github`); empty without a broker (anonymous GitHub). Not granted → `GrantRequiredException` (`user_delegation_required`, the systems, the broker's grant page); broker failure → `BrokerUnavailableException` (`broker_unavailable`).
  - `GrantCheck` (pre-flight): refreshes the user's token, then asks the broker's `GET /api/credentials/status` (with a delegation for `sdlc.identity.required-systems`: `github`, `cloud-foundry`) which systems are granted. `status(userId)` → `Grants(brokerConfigured, systems, grantUrl, ready)`; `require(userId)` throws `GrantRequiredException` naming every missing system. 3g's `RunController` calls `require` before a run starts.
  - REST: `GET /auth/status` (`authenticated`, `user`, `loginUrl`, `logoutUrl`), `GET /api/grants`. `IdentityErrors` maps the three exceptions to `ProblemDetail`s with a `code` (401 + `loginUrl`, 403 + `systems`/`grantUrl`, 503).
- `github`:
  - `GitHubClient` (`RestClient`, `sdlc.github.api-url`, API version header), each call with the user's broker credential as the bearer, asked per call: `repository` (default branch, clone URL, visibility, `canPush`; `.repo()` gives the contract's `Repo`), `issues` (open, most recently updated, pull requests left out, `sdlc.github.max-issues` 50), `issue`, `compare(base, head)` (files with patches; GitHub caps at 300 files and omits large or binary patches), `openPullRequest(PullRequestDraft)`.
  - Opening is idempotent: a 422 is answered with the pull request already open for the same head and base (`created = false`), so a replayed step opens no second one. Any other 422 keeps GitHub's reason (`No commits between ...`).
  - `GitHubNames` checks repository names and refs before they go into a URL (no `..`, `?`, `&`, leading `-`, ...). Branches with `/` (`sdlc/<runId>`) go into the compare path unencoded, as GitHub expects.
  - `IssueRef`: an issue from its page URL, and its closing keyword (`Closes #12`, or `Closes owner/name#12` across repositories) for 3f's PR body.
  - REST for the new-run page: `GET /api/github/repos/{owner}/{name}` and `/issues`. `GitHubErrors`: 404 → 404, 401/403 → 403, else 502, `code` = `github_<status>`.
- Tests (43 in the orchestrator, 8 in the broker client):
  - `IdentityWebTests` (MockMvc, the whole chain; `@TestBean` registration with fixed endpoints, so no issuer): redirect to sign-in, the authorization request (client, scopes), 401 on the API, `/auth/status` with and without a user (id = `sub`), `/api/grants`, the grant and sign-in problems, logout needs CSRF, health is open.
  - `UserTokensTests`: valid token as is, expired and about-to-expire tokens refreshed once and kept, the bearer asks per call, no tokens, a refused refresh forgets the tokens.
  - `GrantCheckTests` (a recording fake broker): ready, missing systems with the grant page, unreported = not granted, no broker, no session, broker down, the orchestrator's own `github` credential through a `github`-only delegation, refusal of other systems, delegation renewal.
  - `GitHubClientTests` (`MockRestServiceServer`): issues as the user without pull requests, anonymous without a broker, repository push permission, compare with a slashed branch, PR opened, re-opened (existing), refused with GitHub's reason, 404, a missing grant stops the call, names that would leave their path, issue references. `GitHubWebTests`: the endpoints and their problems.
  - `HttpCredentialBrokerTests` (loopback server): the exchange form, both credential answers, grant status, refusals and an unreachable broker as `BrokerException`, URL rules, grant page resolution, no token in `toString`.
- Found along the way:
  - The broker's `GET /api/credentials/status` needs only a delegation, not mTLS, and reports `connected` from the grant alone (a stored token that can no longer be refreshed still shows as connected). Its `user_delegation_required` answer carries a relative `/grants`; both apps resolve it against `broker.public-url`.
  - The pre-flight's delegation covers `cloud-foundry` too, so the orchestrator holds one it never asks a credential with. The broker has no grant-status call by user token; a per-agent system policy (H) would let this become a status-only delegation.
  - Keycloak's refresh token is bound to the SSO session (idle 30 min by default). A run stage that outlasts it without a call (a long coder turn) makes the next call fail with `sign_in_required`. **Seen 2026-12-05:** a run waiting at approval lost its owner's tokens (the refresh was refused, so `UserTokens` forgot them), while the browser session lived on: "Approve and open the PR" answered 401 "Sign in again: there is no session for you here". Fixed by asking for `offline_access` in the manifest (`SDLC_IDENTITY_SCOPES`); each sign-in logs whether it was granted (`OfflineAccessCheck`), and Keycloak refuses the sign-in (`invalid_scope`) if the client lacks the scope. Also: `/auth/status` counts a session without tokens as signed out, so the UI signs in again on load, and the approval page answers a 401 with a sign-in link.
  - Tokens are in memory (`InMemoryOAuth2AuthorizedClientService`): after an orchestrator restart, a run goes on only once its user has signed in again. **Decided in 3f: checkpointed runs wait for that.** A run only goes on when its owner resumes (approves) or retries it, which needs them signed in anyway, so no refresh tokens are kept at rest.
  - `OIDC_CLIENT_ID` must equal the hosts' `SDLC_ORCHESTRATOR_CLIENT_ID` (both default to `sdlc-agent`).
  - The Tanzu AI Models → `spring.ai.openai.*` mapping (a TODO marked 3e in `application.yaml`) moved to 3f, with triage, its only user. Done: `triage.TanzuAiModels`.

**Status (2026-12-04): `ticket`, `triage`, `agents` and `pipeline` built in 3f.** As built:
- `ticket`: `Ticket(repo, title, text, issueUrl)`, from an issue (`Ticket.of(repo, issue)`) or free text (`Ticket.freeText`, titled by its first line, at most 80 characters).
- `triage`:
  - `Triage` (`Ticket` + the node's context → `Plan`). `ModelTriage` is a `ChatClientAgent` with structured output (`title`, `summary`, `steps`), run as an `ISOLATED` subagent of the node. It sees the ticket only; the plan's repository and issue are always the ticket's, and blanks in its answer fall back on the ticket. `DirectTriage` uses the ticket as written: what a run gets with no model (locally, in tests).
  - `TriageConfiguration` picks the model when a `ChatModel` exists and `spring.ai.openai.api-key` is set (not the yaml's `unset` placeholder); `sdlc.triage.use-model=false` turns it off.
  - `TanzuAiModels`, an `EnvironmentPostProcessor` (`META-INF/spring.factories`): the first `genai`/`ai-models` binding becomes `spring.ai.openai.api-key`, `base-url` = `<api_base>/openai/v1`, and `chat.model` = the first model its `config_url` catalog advertises (unless set). An explicit `OPENAI_API_KEY` wins.
  - **Fixed:** Spring AI 2.1's OpenAI module is built on the official OpenAI Java SDK, whose base URL ends with the API version, so the default is now `https://api.openai.com/v1` (it was `https://api.openai.com`).
- `agents`:
  - `RunAgents` (per run: `coder()`, `reviewer()`, `deployer()`, `release(repoName)`) and its `Factory`. `RemoteRoles` is the factory: each call gets an `A2ARemoteAgent` built with `BearerForwarding.of(userTokens.bearer(owner))`, `DataPartOutput.of(type)` and the host's timeout.
  - **Change: the card is read before every call, not once.** It is the liveness probe: a streamed A2A call that can't connect is never failed by the client (F), so a host that is down would otherwise hold the run until its timeout (up to 45 min). A host that doesn't answer within `sdlc.hosts.probe-timeout` (5 s) fails the stage as `host_unavailable`. A host that started after the orchestrator is found too.
  - The card only says which path A2A is served at; the scheme, host and port are always the configured ones, so the user's token goes nowhere else.
  - **Instance pinning without storage:** with `instances > 1`, a run uses `<index>.<host>`, index = `floorMod(runId.hashCode(), instances)`. It survives an orchestrator restart. Scaling a host moves some open runs; those start new sessions from the plan and the latest feedback (the branch is pushed after every turn).
  - `release` sends `DELETE /runs/{runId}?repo=` to every host with the owner's bearer, logs a host that fails (its idle sweeper releases the run), and says whether all did.
  - `HostsProperties` (`sdlc.hosts.coder|reviewer|deployer.url|timeout|instances`, `probe-timeout`, `release-timeout`): locally the hosts are on 8081–8083 (`SDLC_CODER_URL`, ...).
- `pipeline`:
  - The values on the edges carry the run's state, so each node's output is all the next node and a checkpoint need: `Round(plan, feedback, reviewRounds)` → `Change(round, summary)` → `Review(change, report)` per reviewer → `Reviewed(change, ReviewVerdict)` → `Candidate(reviewed, deploy, deployFailure)` → `Decided(candidate, ApprovalDecision)` → `PipelineOutcome(result, repo, branch, headSha, pullRequest, comment)`. `ApprovalPacket` (plan, change, iteration, verdict, deploy, deployFailure; `unresolved()`, `standards()`) is the interrupt's payload. `ApprovalDecision(kind, comment)`: `APPROVED`, `CHANGES_REQUESTED` (needs a comment), `REJECTED`.
  - `PipelineGraph.agent(runId, owner, runAgents)` builds the `GraphAgent<Ticket, PipelineOutcome>` of one run, with `CheckpointFeature(JdbcCheckpointStore)`: nodes `triage`, `implement`, `reviews` (`AgentNodes.parallel` of `security` and `standards`, `SelectionPolicy.all()`), `deploy`, `approve`, `openPullRequest`, `cleanup`. The edges are as in the graph above; the review loop sends back **only the blocking findings**, at most `sdlc.pipeline.max-review-rounds` (3) times, after which the change goes to the approver with its findings shown as open. Changes requested go back with the approver's comment alone and don't count against that limit.
  - Remote agents run as `ISOLATED` subagents of their node: `A2ANativeRemoteAgent` records every status message (forwarded progress included) in its conversation, which would otherwise grow the pipeline's, and every checkpoint (F).
  - `approve` is `AgentNodes.interrupt`'s logic, but its output keeps the candidate, which the nodes after it need.
  - A deployer that fails doesn't fail the run: the approver is shown why (`deployFailure`). `cleanup` never fails it either.
  - The iteration budget (`GraphWalker.MAX_ITERATIONS`) is raised to 500: it counts every node of a run across resumes (a round of changes takes 6).
  - `PullRequestBody`: the plan's summary, `Closes #n` (or `owner/name#n`), what changed, the plan's steps, the reviews (a table per review, the standards' versions, each finding with its rule ID, a warning when blocking findings were left open), the dev deployment, and the run (id, rounds, agents, the approver's comment). Kept under GitHub's limit (60,000 characters, 50 findings).
  - `PipelineRunner`: `start`, `resume(decision)`, `retry` (from the last checkpoint, or from the ticket before the first), `cancel` (waits up to 30 s), `discard` (release on every host, delete the checkpoint) and `isExecuting`. A run's identification is `(runId, runId)`; it always streams. Each executing run has a virtual thread that hands every event to the `PipelineListener`s and ends with a `RunEnd`: `Completed`, `AwaitingApproval(packet)`, `Failed(FailureReason)` or `Cancelled`. A second execution of a run is refused (`RunActiveException`). The caller (3g's `RunController`) owns the run's record (owner, ticket, state) and checks who may act on it.
  - `Failures` gives every failure a code: a host's (`FailureReason`), or `sign_in_required`, `user_delegation_required`, `broker_unavailable`, `github_<status>`, `timeout`, `host_unavailable`, else `internal` (logged; no message leaks).
  - `JdbcCheckpointStore` on the V1 `checkpoints` table: the latest snapshot per run as JSON (update, else insert), `exists(runId)`. No schema change was needed.
  - `RunIds.next()`: 12 characters `[a-z][a-z0-9]{11}`, which `DevApps` keeps whole in the dev app's name.
- Tests (71 in the orchestrator, 28 new):
  - `PipelineRunnerTests` runs the real graph and runner over in-process stand-ins for the hosts (`Scripted` agents), with checkpoints in the database: approval after a **restart** (a second runner over the same database) and the pull request it opens (head, base, title, `Closes #12`, the standards' version); both reviews of a commit run at once (a barrier); every host call carries the run's id as its context; blocking findings sent back alone; the loop stops after 3 rounds and the PR says so; changes requested, then rejected (no PR, released); a failed deployment goes on to approval and its reason survives the checkpoint; a host's failure code, then a retry that doesn't run the coder again; cancel (the agent is interrupted, a second start is refused), then discard; resume with nothing to resume; node events reach the listeners; the latest checkpoint is after `deploy`.
  - `RemoteRolesTests`: one instance, pinned instances, the configured address whatever the card says, a host down fails at once as `host_unavailable`, release on every host as the owner even when one fails, reading a card as a host serves it.
  - `TriageTests` (a stub `ChatModel`: the brief, the prompt, blanks; direct triage; free-text titles), `TanzuAiModelsTests`, `PullRequestBodyTests`.
- Covered since by step 4's wire tests: the remote nodes over real A2A (streaming, progress, bearer) against in-process hosts.

**Status (2026-12-04): `run` built in 3g.** As built:
- `run`:
  - `Run` (id, owner, repository, branch, ticket, status, stage, iteration, decision, pull request, deploy URL, failure; `title`) and `RunStatus`: `RUNNING`, `AWAITING_APPROVAL`, `SUCCEEDED`, `REJECTED`, `FAILED`, `CANCELLED`, and **`DISCARDED`** (new: a failed, cancelled or waiting run its owner ended for good). `QUEUED` is not used: a run is `RUNNING` from the moment it is recorded.
  - **V2 migration:** `runs.failure` (the `FailureReason` as JSON) and `runs.approval` (the last `ApprovalPacket`), so the runs list and the approval panel need no replay and no checkpoint.
  - `RunActivity`, the UI's events (sealed, one record each): `status`, `stage.started` / `stage.completed` / `stage.failed` (stage = the pipeline node; the reviews are the `reviews` stage with actor `security` or `standards`), `decision`, `text` (with `reasoning`), `tool-call` (`pending` = announced or waiting for permission, `in_progress` = acting, then `completed`/`failed`; updates carry the id and status only), `plan`, `usage`, `alert`. `Actor`: `triage`, `coder`, `security`, `standards`, `deployer`, `approver`, `pipeline`.
  - `RunEventMapper` (stateless): node events of the pipeline and of the review branches → stage events; triage's model deltas → text; a host's `A2ATaskUpdateEvent` progress → text, tool calls, plan, usage. The actor comes from the path: `triage/`, `coder/`, `reviews[security]/reviewer/`, `reviews[standards]/reviewer/`, `deployer/` (verified by a probe of the real graph). An interrupt or a cancel is not a stage failure.
  - **Change: the host's ACP events are read from their wire format** (v1 of `AcpHarnessEventCodec`, the `acp.*` types), not decoded back into `AcpHarnessAgentEvent`: the orchestrator has no ACP classes, by design (a test asserts it). A version 2 of the codec needs the mapper updated with it.
  - Alerts, each with its actor (whose voice line plays) and `details`: `started` (triage, on the triage node), `change_ready` (coder, its first turn; added in step 6), `finding_raised` / `all_clear` (per reviewer: blocking findings or not, with counts and rule IDs), `fix_applied` (coder, any turn after the first), `deploy_succeeded` / `deploy_skipped` (deployer; skipped also when the deployer failed, with its code), `awaiting_approval`, `changes_requested` / `rejected` (the owner's decision, on the approve node's completion; added in step 6; an approval is announced by `pr_opened`), `pr_opened` and `failed` (actor `pipeline`, or for `failed` the actor of the stage that failed). Step 6's roster gives `triage` and `pipeline` one voice, the host S.A.N.T.A.
  - `RunRepository` (`JdbcClient`, plain Jackson): the record, with targeted updates (stage, deploy URL, status and failure, awaiting approval, decided, completed, restore), the approval packet, and the event log (`append`, `events(after)`, `lastSeq`).
  - `RunEvents`: stores each activity in the run's log, in order, then hands it to the run's subscribers. Consecutive text of one actor is merged and written once it stops for `sdlc.runs.text-flush` (250 ms, a sweeper) or anything else is published. Subscribing replays the log after the client's place, under the run's lock, so there is no gap and no repeat. A final status ends the subscribers.
  - `RunTracker`, the `PipelineListener`: records the stage (top-level `NodeStartedEvent`), the deploy URL, and how the run ended (`RunEnd` → status, packet, PR, failure), and publishes the mapped events and a `status` at every end.
  - `Runs`, the service behind the API. **Only the owner sees or acts on a run; anyone else gets 404 `run_not_found`** (as the hosts answer "task not found"). The record says `RUNNING` before the runner starts (the runner's thread records from its first event on); if the runner refuses, the record is restored.
    - start: `NewRun{repository, baseBranch?, issue? | text?}`; grant pre-flight (`GrantCheck`); with a broker, the user must be able to push (403 `push_required`); the issue is read as the user;
    - decide: only while `AWAITING_APPROVAL` (409 `not_awaiting_approval`); logs a `decision` event; resumes;
    - cancel (409 `not_running`), retry (failed or cancelled, grant pre-flight again; 409 `not_retryable`), discard (failed, cancelled or waiting; hosts release, checkpoint deleted; 409 `not_discardable`);
    - approval (`ApprovalView`: the packet, `unresolved`, the blocking findings, the standards' versions) and diff (GitHub compare of the base and, while waiting, the commit up for approval).
    - **At startup, runs recorded as `RUNNING` fail as `interrupted`**, to be retried from their checkpoint (an `ApplicationRunner`).
  - `RunController`: `POST /api/runs` (201, `Location`), `GET /api/runs` (the user's, newest first, `sdlc.runs.list-limit` 50), `GET /api/runs/{id}`, `/approval`, `/diff`, `POST /api/runs/{id}/decision` (`{kind: APPROVED | CHANGES_REQUESTED | REJECTED, comment?}`, one endpoint for the three), `/cancel`, `/retry`, `DELETE /api/runs/{id}`. `RunErrors`: `RunRequestException` (status + `code`), `run_active` (409), `invalid_request` (400); identity and GitHub problems keep their own advice.
  - `RunStreamController`: `GET /api/runs/{id}/events`, SSE (`X-Accel-Buffering: no`). Each event's id is its place in the log; its data is `{seq, type, at, data}` on the default event, so one `onmessage` sees everything in order. It starts after `Last-Event-ID` (what `EventSource` sends when it reconnects) or `?after=`. Each client has its own queue and virtual-thread writer, so a slow client never holds the run up; one more than `sdlc.runs.stream-buffer` (10,000) behind is ended and replays when it reconnects. A comment every `keep-alive` (15 s). A client that goes away stops only its stream. The stream stays open while the run can go on (waiting, failed and cancelled runs can be resumed or retried) and ends with a final status: **the UI closes its `EventSource` on a final status**, or it would reconnect.
- `pipeline` touch-ups: `Failures` is public (the mapper and `Runs` classify failures the same way); `PipelineGraph.CODER`/`REVIEWER`/`DEPLOYER` name the subagents (the paths the mapper reads); the runner takes a `RunAgents.Factory`, so a test can replace the hosts.
- **Assumes one orchestrator instance:** a run's log sequence, its subscribers and the executing runs are in memory (the CF app runs 1 instance).
- Tests (97 in the orchestrator, 26 new):
  - `RunEventMapperTests`: stages and their rounds, triage's alert, the first change vs a fix, findings raised vs all clear (counts, rules), the deployment up / skipped / failed, the PR announced once, a stage's failure reason vs an interrupt, triage's text, a host's progress (text, tool call started then updated, plan, usage; mode ignored) by actor, a status message that isn't progress, the run's end, actors by path.
  - `RunEventsTests` (H2): the record and the approval packet round trip, the log in order and its envelope, text merged until something else, text written once it stops, replay then live then unsubscribe, the sequence going on after a restart, a final status ending subscribers.
  - `RunApiTests` (MockMvc over the real runner, graph and database; `ScriptedHosts` through a `@TestBean RunAgents.Factory`, GitHub and the grant check mocked): an issue to a pull request (approval view, the stream joined late then live, `Last-Event-ID` replay, the PR as the user, the hosts released, no second decision); free text on another base branch, changes requested then rejected; cancel, retry from the checkpoint, discard; a host's failure code; another user gets 404 and no session 401; grants, push rights, one ticket, CSRF; a run cut off by a restart fails as `interrupted`.
- Found along the way:
  - `OPENAI_API_KEY` in the developer's environment made the test contexts triage with the real model (slow, and a network call per run). `application-test.yaml` now sets `sdlc.triage.use-model: false`.

Planned:
- `identity`:
  - `SecurityConfig` (`oauth2Login`);
  - `UserTokens` (`OAuth2AuthorizedClientManager`, refresh);
  - the broker client (its own `github` delegation);
  - grant pre-flight;
  - `/auth/status`.
- `ticket`: the `Ticket` record, GitHub issue listing as the user, free-text tickets.
- `github`: compare (diff) and pull requests, as the user.
- `agents`: `RemoteRoles` holds each host's agent card (fetched once). Per run, it builds that run's `A2ARemoteAgent`s with the bridge's `BearerForwarding` bound to the run owner's `UserTokens`, the typed output converter, a timeout per host, and instance pinning.
- `pipeline`:
  - typed records (`Plan`, `ChangeSummary`, `Finding`, `ReviewVerdict`, `DeployRequest`, `DeployResult`, `ApprovalPacket`, `ApprovalDecision`), in the `sdlc-contract` module, which the hosts also use;
  - the `PipelineGraph` factory;
  - `PipelineRunner` (starts, resumes and cancels runs);
  - `JdbcCheckpointStore`.
- `run`: built in 3g (status above).
- `ui`: SPA forwarding.

**Frontend** (`sdlc-orchestrator/src/main/frontend`, Angular 22 (planned as 21), zoneless `provideZonelessChangeDetection()`, signals, `@if`/`@for`, Material 3 tokens):
- Pages: Runs list, New run (issue picker or free text, repo), **Run theater** (the animated pipeline), and Approval panel (diff viewer, findings, deploy link, approve / request changes / reject).
- Components:
  - `AgentAvatarComponent`: states idle / thinking / acting / speaking / done / blocked, with CSS keyframes on M3 motion tokens and `prefers-reduced-motion` handling.
  - `PipelineStageMapComponent`: an SVG flow with animated `stroke-dashoffset` edges (from `security-diagram-dialog`) and a loop-back pulse on findings.
  - `ActivityTickerComponent`: tool calls and plan entries.
  - `VoiceAlertService`: reads `agents/manifest.json` (actor → character, each alert's lines with their text and clip) and plays queued alert clips. For each character and alert it picks a line at random without repeating the last one (a shuffle bag), and shows the line's text as the speaking bubble. It unlocks audio on first user gesture and has a mute toggle.
  - The `approver` actor has no character: the UI shows the signed-in user's GitHub avatar.
- State: `RunStore` with signals fed by `EventSource`.
- The visual direction is "Studio flow" (section E):
  - Theme: an M3 theme from its palette (page `#F4F2F7`, stage plum `#2B1E3A`, marigold `#F2B33D`, done mint `#7FD6AE`) and its fonts (Bricolage Grotesque headings, Inter body, JetBrains Mono code).
  - `PipelineStageMapComponent` draws the cast as the graph's nodes on the stage. Each edge carries a pill naming the hand-off that crossed it last (plan, commit, finding, clear, dev URL), and the round-1 loop-back is drawn too.
  - **Fit text to its container:** on the canvas, the SVG speech bubble and edge pills have fixed sizes, and longer text spills out of them. Build the bubbles and pills as HTML placed over the SVG (or measure the text), so the text sets the size; wrap long lines in the bubble.
  - Below the stage go the "Who told whom" log and the "On stage now" panel. The Approval screen opens with the chain of hand-offs.
  - **Context meter:** an arc around each ACP agent's avatar shows the latest `contextUsed / contextSize` from that actor's `usage` events, with the percentage in a badge. It turns marigold from 70% and stays empty until the agent's first `usage`.
    - The `RunStore` keeps the latest value per actor, never a sum. A drop is a compaction, so show it as one.
    - S.A.N.T.A. (triage) has no meter, because triage runs on the orchestrator's `ChatModel` and sends no `acp.usage`.
    - The "On stage now" panel repeats the active agent's meter as a bar.
    - Frontend only: the events are already in the run's log.
  - **Expand "What changed":** a toggle on the Approval screen (`aria-pressed`, Expand / Collapse) makes the diff fill the window, with the other panels hidden and the diff's height limit lifted. Esc closes it. Collapsed, the diff shows its first lines with a hint to expand.
- **Status (2026-12-04): built in step 8.** As built:
  - Angular 22.3 with Material 22.3, vitest and TypeScript 6 (target ES2023). Lazy routes: `runs`, `new`, `runs/:id` (theater) and `runs/:id/approval`. The theme comes from `ng generate @angular/material:theme-color` (`_theme-colors.scss`) plus `--mat-sys-*` overrides and `--sf-*` stage and motion tokens in `styles.scss`.
  - Folders by feature: `session` (auth status, GitHub user, sign-out), `cast` (`Cast` over the manifest, `VoiceAlerts`, `AgentAvatar`, `ActorFace`), `theater` (the `run-state` reducer, `RunStore`, `PipelineStageMap`, `FlowLog`, `ActivityTicker`, `OnStageNow`, `RunTheater`), `approval` (`ApprovalPage`, `DiffViewer`, `approval-story`), `runs`, `new-run`, `shared`.
  - The names differ from the plan: `VoiceAlerts` (not `VoiceAlertService`), `AgentAvatar`, `PipelineStageMap`, `ActivityTicker` (no `Component` suffix, the Angular 20+ style).
  - **`run-state.ts` is a pure reducer** over the event log; `RunStore` (provided per page) feeds it from `EventSource` with `?after=lastSeq`, and closes the stream on a final status. It derives the hand-offs ("Who told whom"), each edge's last pill, the edges into whoever is working (drawn active), per-actor tool calls, plans, text and context usage, the commits and review rounds, and the stage (`stage.started` as well as `status`, because the backend sends `status` only when it changes). An alert attaches to the latest hand-off of the same voice that expects it; the host voices triage, the pipeline and the approver's decisions.
  - **Live versus replayed alerts:** only alerts under 15 s old are played. Older ones show a line picked by `seq`, so a reload shows the same lines.
  - **Backend additions:** `GET /api/github/user` (the approver's avatar; the GitHub endpoints moved under `/api/github`), `ui.UiRoutes` (forwards the SPA routes to `index.html`), and `logoutForm` in `/auth/status` (the masked CSRF token, so sign-out is a form POST that follows the redirects through Keycloak).
  - **Mock backend:** `npm run mock` (`mock/server.mjs`, no dependencies, port 8090) scripts the design's run (acme/shop #42: a SEC-021 loop, STD-014 open, deploy, approval) and the decisions after it. `npm run start:mock` serves the UI against it. Used to check every screen in the browser, since Keycloak and Postgres don't run locally.
  - **Build:** the Maven `frontend` profile runs Node v26.14.0 (Angular 22 needs `^22.22.3 || ^24.15 || >=26`), `npm ci`, `npm run build`, then `npm test` in the `test` phase, and copies `dist/frontend/browser` to `static/`.
  - Tests: 14 vitest tests (the reducer, the approval story, the voice shuffle bag); the orchestrator's Java tests are 104 (7 new: the GitHub user, the UI routes, the sign-out form).

**Assets** (`tools/media/`, run locally, not on CF). **Status (2026-12-04): built and generated in step 6.** As built:
- The cast, in `agents.json`: each character's name, title, the actors it speaks for, persona, avatar subject and likeness reference, TTS voice (with alternates for auditions) and style, and **four lines per alert** it raises.

  | Character | Speaks for | Voice | Persona |
  |---|---|---|---|
  | **S.A.N.T.A.** (Secure Autonomous Network of Tanzu Agents), a cyborg Santa | `triage`, `pipeline` | Charon | the jolly host: checks every list twice, calls the agents his elves |
  | DaShaun | `coder` | Achird | quick, upbeat builder; takes feedback gladly |
  | Kirti | `standards` | Sulafat | gracious keeper of the house style; kind but unbending |
  | David | `security` | Sadaltager | calm, dry wit, never in a hurry to be impressed |
  | Nick | `deployer` | Umbriel | laid-back platform engineer: "it's live, go click it" |

  `approver` has no character (the person deciding). Every character has `failed` lines, since `failed` carries the actor of the stage that failed.
- The lines are generic (no counts, rule IDs or URLs): the clips are prerendered, and the alert's `message` and `details` give the specifics as text.
- `media.py`, one stdlib script (`python3 -I` can't import a sibling module), with subcommands:
  - `check`: reads `AlertKind` and `Actor` from the orchestrator's sources and fails when an alert kind isn't in its emitter table, an actor (but `approver`) has no character, or a character lacks lines (2+, distinct) for an alert its actors raise. The other commands run it first.
  - `avatars [--count N] [id …]`: `gemini-nano-banana-2.1` candidates → `tools/media/candidates/<id>/avatar-<n>.png`. The request carries the **style anchor (Nick's illustration)** and each character's likeness reference (a photo for the four people, a reference image for S.A.N.T.A.), then the shared style prompt and the subject. It keeps the last image part (the first can be an interim "thought" image).
  - `pick id=n …`: a candidate → `public/agents/<id>/avatar.png`, scaled to 512 px (`sips`).
  - `audition [id …]`: the character's audition line in its voice and each alternate → `candidates/<id>/audition-<voice>.wav`, to choose by ear.
  - `voices [--force] [id …]`: `gemini-3.8-flash-tts` → `public/agents/<id>/voice/<alert>-<n>.mp3` (**MP3, not OGG**: every browser plays it; WAV when ffmpeg is missing). A clip whose text, voice and style are unchanged is kept; clips no longer in the roster are deleted.
  - `manifest`: `public/agents/manifest.json`: `actors` (actor → character) and per character its name, title, role, avatar, voice, and per alert the lines that have a clip (`text`, `src`). `pick` and `voices` rewrite it.
- Vertex REST at `https://aiplatform.googleapis.com/v1/projects/cf-mcp/locations/global/publishers/google/models/<model>:generateContent`, `gcloud auth print-access-token`, the `x-goog-user-project` header, shapes from `~/.config/hyperframes-media/README.md`; retries on 429/5xx (Retry-After, or 10 s doubling to 120 s, six tries); two image requests at a time (the image model's quota is tight), four TTS.
- **Reference photos (`tools/media/refs/`) and candidates (`tools/media/candidates/`) are gitignored.** The picked avatars, the clips and the manifest are committed.

**CF** (one `manifest.yml` with four apps, and `vars.yaml.example`):

| App | Buildpacks | Memory / disk | Services | Instances |
|---|---|---|---|---|
| `sdlc-agent` | `java_buildpack_offline` | 1G / 1G | Tanzu AI Models (triage), `sdlc-db` | 1 |
| `sdlc-coder` | `goose-supply-buildpack`, `java_buildpack_offline` | 4G / 4G | Tanzu AI Models, `sdlc-coder-workspace` | 1 |
| `sdlc-reviewer` | `codex-supply-buildpack`, `java_buildpack_offline` | 2G / 2G | Tanzu AI Models | 1 |
| `sdlc-deployer` | `goose-supply-buildpack`, `java_buildpack_offline` | 3G / 4G | Tanzu AI Models, `sdlc-deployer-workspace` | 1 |

- Env:
  - All: `SPRING_PROFILES_ACTIVE=cloud`, `BROKER_BASE_URL=https://agent-credential-broker.apps.internal:8443`, `OIDC_ISSUER_URI`.
  - Orchestrator: `OIDC_CLIENT_ID/_SECRET`, `BROKER_PUBLIC_URL`, and the host base URLs (`https://sdlc-<role>.apps.internal:61443`, C2C TLS, verified in step 9).
  - Hosts: `SDLC_HOST_ROLE`, `SDLC_ORCHESTRATOR_CLIENT_ID` (the accepted `azp`), and `spring.ai.acp.harness.environment.inherit=false` (the default in the host's `application.yaml`).
  - Deployer: `SDLC_BITS_BASE_URL=http://sdlc-deployer.apps.internal:8080`.
- Post-push:
  - `cf map-route sdlc-<role> apps.internal --hostname sdlc-<role>`, for each host.
  - `cf add-network-policy sdlc-agent sdlc-<role> --port 61443` (C2C TLS), for each host.
  - `cf add-network-policy sdlc-agent agent-credential-broker --port 8443`, and the same for each host.
  - `cf add-network-policy cloud-foundry-mcp-server sdlc-deployer --port 8080`.
- **Toolchain, verified 2026-12-03.** `cf ssh` is not available, so this was checked with one-off `cf run-task` probes on the stopped `spring-ai-acp-chat` droplet (goose-supply + `java_buildpack_offline` v5.3.0, cflinuxfs4).
  - **No JDK.** `.java-buildpack/open_jdk_jre` is BellSoft Liberica **21.0.13 JRE**: no `javac` or `jar`, no `jmods`, no `jdk.compiler` module. It isn't on `PATH` either; the start command calls it by path.
  - **Missing:** `mvn`, `gradle`, `node`, `npm`, `python3`. Repos bring `mvnw`/`gradlew`, which only need a JDK.
  - **Present:** `git`, `curl`, `wget`, `unzip`, `tar`, `gcc`, `make` (Ubuntu 22.04). The goose-supply deps add `goose` and `jq`.
  - **Runtime egress is open:** Maven Central, `services.gradle.org`, the npm registry, GitHub, Adoptium, BellSoft and `nodejs.org` all answer within about 1 s. Builds can resolve dependencies at run time, and a JDK can be downloaded at run time.
  - The foundation now has `java_buildpack_offline` v5.5.0. The probe ran on a v5.3.0 droplet, but the JRE-only layout is the buildpack's design, not a version difference.
  - **Decision (2026-12-03): option 1, host-provisioned per run**, delivered through the tier-3 `env` block (host `toolchain` package). The options that were weighed:
    1. **Host-provisioned, per run (chosen).** At clone time, the host reads the Java version the repo asks for (`maven.compiler.release`/`java.version`, a Gradle toolchain, `.java-version`, `.sdkmanrc`; default 21). It installs that JDK into `cache/jdks/<major>` on the volume, from Adoptium with SHA-256 verification. The run's agent gets `JAVA_HOME` and `PATH` for it. Node works the same way (`.nvmrc` or `engines`, default LTS).
       - The values reach the agent through the tier-3 `env` block of the run's `AcpHarnessSettings`. An acp-spring addition (explicit `EnvironmentSettings` values, "A2") was planned, then dropped on 2026-12-03 once the block was found to cover it.
       - The cache-directory symlinks become plain env vars too.
    2. **A `jdk-supply-buildpack`**, in the pattern of goose/codex-supply. It installs fixed JDKs at staging, and `profile.d` sets `JAVA_HOME` and `PATH`, which agents already receive (`PATH` is in the baseline; `JAVA_HOME` via pass-through). Add `nodejs_buildpack` as a supply buildpack for Node.
       - Deterministic, with no download at run time.
       - Versions are fixed until the next restage, and the repo's own version is not honoured unless several JDKs are shipped.
    3. **Let the agent install what it needs** through its shell. The least work, but nondeterministic and repeated in every run. Not recommended.
- JGit avoids needing a git binary.

**Workspace disk (block storage), coder and deployer hosts:**
- The coder and the deployer need the most disk: a clone, a build (`target/`, `node_modules/`) and the build-tool caches (`~/.m2`, npm, Gradle). Reviewers only read a clone. The container disk also holds the droplet, the JDK and the agent binary.
- Provision the marketplace `block-storage` service (broker `blockstoragebroker`, plan `on-demand-10240`, 10 GB, vSphere only) once per host that needs it:
  - `cf create-service block-storage on-demand-10240 sdlc-coder-workspace`
  - `cf create-service block-storage on-demand-10240 sdlc-deployer-workspace`

  Each is listed under its app's `services` in the manifest.
- `WorkspaceVolume` (host `workspace` package) resolves the workspace root in this order:
  1. the `container_dir` of the first `volume_mounts` entry of a bound `block-storage` service in `VCAP_SERVICES`;
  2. `sdlc.workspace.root` (`SDLC_WORKSPACE_ROOT`);
  3. `./runs` locally.

  Under the root: `runs/<runId>/` (the clone) and `cache/` (build-tool caches shared across runs). `cache/` also holds the toolchains (`cache/jdks`, `cache/node`). Build tools reach the caches through the run's env values (host `toolchain` package, tier-3 `env`), not through symlinks in `$HOME`. Releasing a run removes `runs/<runId>` but keeps `cache/`.
- The host's `RunCapacity` refuses a run when the volume's usable space is below `sdlc.workspace.min-free` (default 2 GB). The A2A task fails with a capacity code, and the orchestrator shows it.
- A mount is fixed when the container starts. Binding a new volume needs a restart, so there is no per-run provisioning; when 10 GB is not enough, move to a larger plan.
- A block volume is assumed to attach to one container, so the volume-backed hosts run as 1 instance and push with the default (stop/start) strategy, not `--strategy rolling`.
- **Verified 2026-12-04** (step 9 probe, `sdlc-coder-workspace` bound to a throwaway app):
  - `VCAP_SERVICES`: `block-storage[0].volume_mounts[0]` = `{"container_dir": "/var/vcap/data/<instance_guid>", "mode": "rw", "device_type": "dedicated"}`, `credentials` empty. `WorkspaceVolume` reads exactly this.
  - A dedicated 9.8 GB ext4 device (9.3 GB free when new), owned by `vcap:vcap`, writable. No bind parameter was needed.
  - It survives a restage: files written before it were there after it.
  - **One-off tasks don't get the mount**: `VCAP_SERVICES` names it, but the directory doesn't exist in a task container. Only the web instance can reach the volume.
  - Not tested: more than one instance. The volume hosts stay at 1 instance, as planned.

### E. UI design proposals (Design artifact)

Before building the Angular UI, make 3 contrasting proposals for the Run theater and Approval screens. The directions:
1. "mission control": dark, telemetry.
2. "studio stage": avatars on a stage, speech bubbles.
3. "transit map": the pipeline as a line map with agents as trains.

All three use the same mock run data and the cast's real avatars. The user picks one, and its tokens and layout drive the Angular build.

**Status (2026-12-04): done. The user chose "Studio flow"** (row 4 of the canvas, described below). Its artboards are the reference for step 8.
- **Tool change.** The proposals are a Design artifact (canvas) made from the account's Design type, not standalone Claude Design (`/design`). Standalone Claude Design closes on 2026-12-14; its designs then become read-only, and its chats and comments are deleted. `/design-login` signs in to the standalone site only.
- Canvas: "SDLC Agent UI proposals", https://claude.ai/artifact/6dq6rRLvP368J1ThP87FU3 (private). It has one row per direction, each with a Run theater and an Approval artboard, 1440 wide and fluid. The Approval artboards can be played: the decision buttons and the diff view switch work.
- The mock run:
  - `acme/shop` #42 "Rate-limit the checkout API", run `k7q2m9x4p1za`;
  - round 1: Kirti all clear with a non-blocking note (STD-014), and David raises HIGH SEC-021 (rate-limit key read from `X-Forwarded-For`), which loops back to the coder;
  - round 2: DaShaun applies the fix, Kirti is clear, and David is reviewing (the theater's moment);
  - approval: deployed to dev as `sdlc-k7q2m9x4p1za`, with S.A.N.T.A.'s `awaiting_approval` line.
  - Speech text comes from `manifest.json`.
- Each direction's palette and type, for the Angular M3 theme:
  - mission control: ground `#0A0E13`, surfaces `#111821`, active cyan `#4CC9F0`, done teal `#2DD4BF`, findings amber `#FFB020`; IBM Plex Sans and Mono;
  - studio stage: page `#F4F2F7`, stage plum `#2B1E3A`, spotlight marigold `#F2B33D`; Bricolage Grotesque and Inter;
  - transit map: ink `#14181D`, one line color per role (coder/main blue `#1660D9`, security orange `#D9480F`, standards teal `#0B7A75`, deployer purple `#6741D9`), board amber `#FFC233`; Barlow and Barlow Condensed.
- **User feedback (2026-12-04):**
  - The transit map ties each avatar to its agent most clearly, but its palette and fonts are disliked and the transit idea feels forced.
  - Studio stage has the preferred palette and fonts, but it shows poorly how information flows between the agents.
  - Mission control shows that flow well.
- **Fourth direction, "Studio flow"** (row 4 of the canvas), combining what the user liked:
  - studio stage's palette and fonts;
  - each avatar is its agent's node in the pipeline graph, drawn on the plum stage;
  - each edge is labeled with what passes along it (plan, commit, finding, clear, dev URL), the round-1 loop-back included;
  - a "who told whom" log (from → to, kind, content);
  - an "on stage now" panel with the active tool call and plan;
  - the Approval screen opens with the chain of hand-offs that led to the user.
- **Scope decisions (2026-12-04), now reflected in the Studio flow artboards:**
  - **No "Since round 1" diff view.** `/diff` stays as it is: the base against the commit up for approval.
  - **No per-agent token totals, and no token count in the header.** ACP's `usage_update` gives how full the context is (`contextUsed` / `contextSize`) as a running total for the session that can drop when the agent compacts; it doesn't give tokens spent. Cost is optional and most agents don't send it, and triage runs on the orchestrator's `ChatModel`, which reports its own token counts. Instead: a **context meter** per agent.
  - **"What changed" can be expanded** to fill the window, for scanning a large change.

### F. Upstream: the A2A gaps in Spring AI Agent and spring-ai-a2a

- **Rescoped 2026-12-03 (3b).** The earlier premise was that Spring AI Agent has no remote-agent support. That held for the core jars, but `spring-ai-agent-a2a-client`/`-server`/`-test-support` 0.8.0 were published to Maven Central on 2026-12-02. They provide the `Agent` ↔ A2A mapping this item meant to build (`A2ARemoteAgent`, `ConvertingAgent`, `AgentExecutorAdapter`), so we reuse them. What is left is smaller and splits by project:
  - **Spring AI Agent** (`spring-ai-agent-a2a-server`), for `AgentExecutorAdapter`:
    - a hook to forward progress events as `working` status updates (today only `RunCompletedEvent` and `RunInterruptedEvent` are translated);
    - ~~running the agent with model streaming when the A2A call streams~~: wrong, found 2026-12-05. The adapter calls `run(parts, id)`, whose default is `modelStreaming = true` in 0.8.0; the deltas are published and dropped, which the progress item covers;
    - a failure message with a reason (today `fail()` carries none);
    - access to the caller (`RequestContext.getCallContext().getUser()`) from the agent's attributes.
  - **Spring AI Agent** (`spring-ai-agent-a2a-client`): a per-call `ClientCallContext` (today `null`), so one `A2ARemoteAgent` can serve many users. We work around it by building the nodes per run.
  - **spring-ai-a2a** (`MessageController`): serve the streaming methods (SSE), and pass the authenticated user instead of `UnauthenticatedUser`. That would let a host use its auto-configuration instead of the bridge's own controller.
  - Found in 3c:
    - **Spring AI Agent** (`A2ANativeRemoteAgent`): pass an error consumer to a streamed `sendMessage` that fails the response. Today a streamed call's HTTP or JSON-RPC error is lost and the run waits out its timeout.
    - **Spring AI Agent** (`A2ANativeRemoteAgent`): every status message is appended to the run's conversation, progress included. With forwarded progress that is one message per flush (500 ms) for a whole turn, in the orchestrator's memory and checkpoints. Skip messages marked as progress, or let the application filter.
    - **a2a-java** (`DefaultRequestHandler.Builder`): setters for the blocking waits, production defaults instead of the test values (5 s / 2 s). **Fixed in 1.5.0.Final** (a2aproject/a2a-java#1249: `agentCompletionTimeoutSeconds(int)` etc., defaults 30 s / 5 s); the bridge can drop its reflection when Spring AI Agent moves to 1.5. A `TransportMetadata` registration in `a2a-java-sdk-transport-jsonrpc` itself is not a gap: the interface is documented as the endpoint implementation's to register, as the Quarkus modules and the bridge do.
- The bridge's mapping is defined entirely by Spring AI Agent concepts (`AgentRun` events, interrupts, sessions). It is not ACP-specific, and it would serve a `ChatClientAgent` or a `GraphAgent` the same way.
- Path:
  1. Build the gaps as `a2a-agent-bridge` here (3c).
  2. Prove them end to end with the hosts.
  3. Propose each upstream, with sdlc-agent as the reference user.

  The pipeline is not blocked on upstream review.
- **Filed (2026-12-05)** from the `cepage` account, as drafted in `tools/upstream/spring-ai-agent-a2a.md`, one issue per section, checked against each project's `main` that day (nothing has changed in spring-ai-agent's A2A modules since 0.8.0):
  1. spring-ai-agent#29, bug: `A2ANativeRemoteAgent` waits out its timeout when a streamed call fails (fix: pass an error handler).
     - **PR spring-ai-agent#32** (2026-12-05, from the fork `cepage/spring-ai-agent`, branch `streamed-call-failure`, `e68d687`; local clone `~/Projects/goose/spring-ai-agent`, remote `fork`). The handler fails the response with a `RunException`, and still calls a handler set through `configureClient(..)`, which an explicit handler would otherwise replace. Test: a server whose stream fails before any event; the run (5 min timeout) must fail within 10 s, and it times out without the fix. `./mvnw clean install`: 601 tests, 1 skipped (already `@Disabled`). DCO passes.
     - The commit is signed and verified with `~/.ssh/id_ed25519_cepage`, a signing key on `cepage` only (GitHub lets a key sign for one account, and `~/.ssh/id_ed25519` is `cpage-pivotal`'s); the clone sets it as `user.signingkey`. Pushes to the fork go as `cepage` (credential helper with `gh auth token -u cepage`).
  2. spring-ai-agent#30, proposal: forward progress from `AgentExecutorAdapter` (codec SPI, batching, a progress marker, nothing after cancel, progress kept out of history and out of the client's conversation).
  3. spring-ai-agent#31, proposal: the caller on both sides (per-call `ClientCallContext`; the server's `User` reachable from an attribute on any thread).
  4. spring-ai-a2a#26: the authenticated user in `MessageController`. Streaming is already tracked there (#14, open PRs #15 and #16), so the issue points to it instead.
  5. a2a-java, `TransportMetadata` for JSON-RPC: **not filed**. The interface is documented as the endpoint implementation's to register, which is what the bridge's `JsonRpcTransportMetadata` does.
  - The sdlc-agent repository has no remote, so the issues describe the bridge instead of linking it. Upstream issues are filed from `cepage` (as spring-ai-agent#27 was): `gh`'s `cpage-pivotal` token is not SAML-authorized for `spring-projects-experimental`. With `gh`, `GH_TOKEN=$(gh auth token -u cepage)`.

### G. `../acp-spring`: `AcpHarnessAgentEvent` codec

- A versioned JSON encoding of `AcpHarnessAgentEvent` (tool call pending/running/finished, plan entries, usage, text) in the agent module.
- It implements the bridge's `EventCodec` SPI: the host encodes into a status update's data part, and the orchestrator decodes from `A2ATaskUpdateEvent`. Until F lands, the agent module only ships a plain encoder/decoder, and the SPI adapter lives in `sdlc-host` (encode) and `sdlc-orchestrator` (decode).
- Built in sdlc-host first (3d), then PR'd to acp-spring.
- **Status (2026-12-03):** built in 3d as `org.tanzu.sdlc.host.progress.AcpHarnessEventCodec`. It implements the bridge's `EventCodec` directly, since the bridge already exists, so the orchestrator can use the same class to decode. Its wire format is documented in its Javadoc.
- **Status (2026-12-05):** PR https://github.com/spring-ai-community/spring-ai-acp-harness-client/pull/53, squash-merged to `main` as `7e2f89d` after CI passed, adds `AcpHarnessAgentEventCodec` to `spring-ai-acp-harness-client-agent`: the same wire format (v1, the `acp.*` types), with no dependency on the bridge. Changes from the host's version:
  - no `Optional` on the API (acp-spring's convention): `encode` and `decode` answer null;
  - `decode` answers null for a version other than 1, and for a missing `v`;
  - a missing required field is refused (`IllegalArgumentException`), including `runtime`, `contextSize` and a plan entry's `priority` and `status`, where the host's version filled in `"unknown"` or `0`.
  - Docs: "Sending them on" in `docs/integrations/spring-ai-agent.md`; CHANGELOG under 0.9.0 Added. `./mvnw install`: 848 tests, 0 failures, 71 skipped.
  - `sdlc-host`'s `AcpHarnessEventCodec` is now a thin adapter: it moves the encoding in and out of the bridge's `EncodedEvent`. The orchestrator still reads the wire format by type name. `./mvnw verify` green against acp-spring `main` installed locally (bridge 21, contract 6, broker client 8, host 77, orchestrator 104, wire 3).

### H. `../agent-credential-broker`: hardening (not blocking)

- **Subject-token audience:** today `SubjectTokenValidator` accepts any valid Keycloak user JWT, from any client. Accept only the clients listed for an agent (here: the orchestrator's `azp`).
- **Per-agent system policy:** e.g. `sdlc-reviewer` may get only `github`, and only `sdlc-deployer` gets `cloud-foundry`. This moves least privilege from each host's configuration into the broker.

## Build order

1. ✅ Verify upstream (2026-12-03):
   - `./mvnw install -DskipTests` in acp-spring at HEAD `1ab688a` succeeded.
   - `CheckpointFeature` exists in `spring-ai-agent-checkpoint:0.8.0` on Maven Central.
2. ✅ A. Environment control in acp-spring (2026-12-03): PR https://github.com/spring-ai-community/spring-ai-acp-harness-client/pull/50 squash-merged to `main` as `4b73a7a` after CI passed.
3. Scaffold the backend: bridge, host, orchestrator. Each slice ends with a green `./mvnw verify` and one commit.
   - ✅ 3a. Skeleton (2026-12-03, `e998fc2`, single module; split in 3b):
     - pom: Boot 4.2.0, Spring AI 2.1.0, acp-spring 0.9.0-SNAPSHOT, spring-ai-agent 0.8.0 plus the checkpoint module, JGit, Flyway, Postgres.
     - acp-spring's `AcpAutoConfiguration` is excluded. The app declares its own runtime beans and binds `AcpProperties` as the template for the role settings.
     - `application.yaml` with a `cloud` profile.
     - Flyway V1: runs, run_events, checkpoints.
     - A context-load test. It runs on H2 in PostgreSQL mode, because Docker isn't running locally; switch to Testcontainers when it is.
   - ✅ 3b. Research and restructure (2026-12-03):
     - Split into `a2a-agent-bridge`, `sdlc-host` and `sdlc-orchestrator` (D, Build). `./mvnw verify` is green with a context test per app.
     - **A2A libraries.** What is reused and what the bridge builds is recorded under D, `a2a-agent-bridge`; the upstream follow-ups are in F.
       - a2a-java `org.a2aproject.sdk` 1.4.0.Final implements A2A spec v1.0: JSON-RPC with ProtoJSON bodies, an `A2A-Version` header, and v0.3 compat modules. 1.5.1.Final is out, but we stay on 1.4.0.Final, the version `spring-ai-agent-a2a-*` 0.8.0 and `spring-ai-a2a` 0.4.0 are built on.
       - Client: `Client.builder(card).withTransport(JSONRPCTransport.class, config)` plus consumers. Streaming is used only when both the client config and the card's capabilities allow it. `ClientCallInterceptor`s are added on the transport config; the SDK's `AuthInterceptor` applies only when the card declares security schemes.
       - Server: `AgentExecutor.execute(RequestContext, AgentEmitter)`. The emitter has `submit`, `startWork`, `updateStatus(state, message)`, `addArtifact`, `complete`, `fail(message)`, `requiresInput` and `cancel`. `JSONRPCHandler.onMessageSendStream` returns a `Flow.Publisher` for SSE.
       - Tests: `InProcessClientTransport` (test support) calls a `RequestHandler` directly, but skips serialization and interceptors. Bearer and SSE tests need a real server (`RANDOM_PORT`).
     - **Events and resume in a custom `Agent`** (0.8.0, from `AcpHarnessAgent` and `A2ANativeRemoteAgent`):
       - Extend `AbstractAgent<I, O>` and implement `execute(I, ExecutionContext)`.
       - Publish with `context.getPipeline().publish(AgentEvent)`. `AcpHarnessAgent` publishes `ModelFrameEvent`s (deltas only when `context.isModelStreaming()`, then complete frames) and `AcpHarnessAgentEvent(path, runtimeId, event)` for everything else. It pulls the turn through a blocking iterator, so that events are published on the run's own thread and interrupting that thread (run cancel) cancels the turn.
       - Interrupt: store what resume needs in `context.getStorage()` (a `SerializableStorage.Key`), invoke `TurnHook.onTurnProgress` so a checkpoint is taken, then throw `InteractionRequiredException(payload, runId, path)`.
       - Resume: override `resume(ExecutionContext)`, call `context.restoreResumeState(ResumeState.class)` and read the answer with `context.consumeResumeValue(type)`. `AcpHarnessAgent` never interrupts and doesn't override `resume`: a checkpointed run restarts before its step (at least once).
       - Attributes are `builder.attribute(key, ctx -> value)`, evaluated per context. Parallel branches run on other threads, so a value must come from the context (its run id), not from a `ThreadLocal`.
   - ✅ 3c. `a2a-agent-bridge` (2026-12-03; as built and findings under D, `a2a-agent-bridge`). `./mvnw verify` green: 21 bridge tests plus the host and orchestrator context tests. Scope was:
     - server: `A2aJsonRpcController` (JSON-RPC + SSE, authenticated `User`), `A2aServerConfiguration`, `ProgressForwardingExecutor`, `A2aCallers`, the `EventCodec` SPI;
     - client: `BearerForwarding` and `DataPartOutput`, used with `A2ARemoteAgent`;
     - tests on a `RANDOM_PORT` server with a scripted `Agent`: typed round trip, streamed progress events, input-required and resume, cancel, the bearer reaching the server's `User`, a failure reason, and the open questions listed under D.
   - ✅ 3d. `sdlc-host` (2026-12-03; as built under D, `sdlc-host`). `./mvnw verify` green: 66 host tests (after the reviewer follow-up), 5 contract tests, plus the bridge's and the orchestrator's. Scope was:
     - identity (resource server, broker client, `RunDelegations`);
     - `WorkspaceVolume` and `RunWorkspace`;
     - `toolchain`: `ToolchainRequirements`, `Toolchains` and `RunEnvironment`. Tests use a fake download source and a sample repo per build tool;
     - `RolePools` and the role agents with `PRINCIPAL`; `agents/*.md`;
     - the `AcpHarnessAgentEvent` codec (G, local first);
     - coder commit and push;
     - the `sdlc-contract` module with the first records;
     - deployer `ArtifactBuilder`, `BitsController` and `Teardown`, and `DELETE /runs/{runId}` on every host;
     - **first:** a `ScriptedAcpAgent` wire test, through the bridge, showing the coder's NAMED session is reused across turns with the same `contextId`.
   - ✅ 3e. Orchestrator identity and GitHub (2026-12-04; as built under D, `sdlc-orchestrator`). `./mvnw verify` green: 43 orchestrator tests, 8 in the new `sdlc-broker-client` module, plus the bridge's 21, the host's 66 and the contract's 5. Scope was:
     - `oauth2Login`, `UserTokens` and token forwarding;
     - the broker client and grant pre-flight (the client moved from the host into `sdlc-broker-client`);
     - the GitHub client (issues, compare, PR).
   - ✅ 3f. Orchestrator pipeline (2026-12-04; as built under D, `sdlc-orchestrator`). `./mvnw verify` green: 71 orchestrator tests (28 new), plus the bridge's 21, the host's 77, the contract's 6 and the broker client's 8. Scope was:
     - the remaining records (orchestrator-side, in `pipeline`), triage and the Tanzu AI Models mapping;
     - `PipelineGraph` with per-run `A2ARemoteAgent` nodes (`agents.RemoteRoles`), `PipelineRunner`, `JdbcCheckpointStore`, instance pinning.
   - ✅ 3g. Orchestrator `run` (2026-12-04; as built under D, `sdlc-orchestrator`). `./mvnw verify` green: 97 orchestrator tests (26 new), plus the bridge's 21, the host's 77, the contract's 6 and the broker client's 8. Scope was:
     - `RunEventMapper` and the alerts, `RunRepository` (and the V2 migration), `RunEvents`, the SSE stream, `RunController`.
4. ✅ Wire tests across the bridge (2026-12-04). `./mvnw verify` green: 3 wire tests in the new `sdlc-wire-tests` module, plus the bridge's 21, the contract's 6, the broker client's 8, the host's 77 and the orchestrator's 97. Scope was:
   - the full graph including the review cycle (coder session reused, only findings sent);
   - parallel reviewers in separate contexts;
   - interrupt/resume of approve;
   - the principal on every turn, from the forwarded bearer;
   - per-role MCP servers;
   - a host rejecting a token with the wrong `azp`.

   As built:
   - **Setup.** `PipelineWireTests` starts four application contexts in one JVM, each on its own port: `sdlc-coder`, `sdlc-reviewer`, `sdlc-deployer` and the orchestrator. The orchestrator's graph reaches the hosts through `RemoteRoles`, over streamed A2A, with the token the user signed in with. Stand-ins:
     - **The ACP agents:** `ScriptedAcpAgent`s behind each host's `AgentConnector` (`ScriptedAgents`), recorded per run. A scripted agent can't edit files, so the coder's edit is made in the run's clone as each `session/prompt` goes out, through a delegating `AcpClientTransport`. Every coder turn then pushes a real commit.
     - **Keycloak:** `TestIssuer`, a local OIDC issuer (Nimbus RS256 key, discovery and JWKS). The hosts run their **production** `JwtDecoder` against it, so the issuer and `AuthorizedParty` checks are the real ones. The orchestrator discovers its `sso` registration from it, and the test stores the user's token the way `oauth2Login` does.
     - **GitHub:** `TestGitHub`, a local API for `acme/shop`. The repository's `clone_url` is a bare repository on disk, and `POST /pulls` is recorded.
     - **The broker:** `RecordingBroker`, one per host, registered as the host's `CredentialBroker`. It records each exchange (whose token, which systems) and each credential asked for. The orchestrator has no broker, so it calls GitHub anonymously.
   - **One classpath, four apps** (`WireApps`):
     - each context reads its own `application.yaml`, by `spring.config.location` next to its application class (classes directory or jar);
     - settings are command-line arguments, which win over the yaml;
     - a `TypeExcludeFilter` keeps the orchestrator's component and properties scan of `org.tanzu.sdlc` out of `org.tanzu.sdlc.host` and the test package;
     - the orchestrator excludes acp-spring's auto-configurations. The hosts turn off Flyway and Spring AI's OpenAI models, which only the orchestrator's classpath brings.
   - **The scenario** (max review rounds 1; the reviewers always find one HIGH problem):
     - Approved run:
       - the coder has one process and one session for two turns; the second prompt holds only the findings of both reviews;
       - both commits are on the origin, authored by the user, with the co-author trailer;
       - the reviewer host has two sessions (security, standards), each reviewing twice, the second time only the commits since;
       - in the run's event log, both reviews of each round start before either ends (the reviewer's turns take 500 ms);
       - the coder's text and tool call reach the log over A2A;
       - the approval packet has iteration 1, the findings open, and the dev deployment;
       - after approval, the PR is opened (head, base, title, body) and every host has released the run.
     - Identity on every host:
       - the run's owner and every ACP session's principal are the user's `sub`;
       - each host's broker exchanged exactly the token the user signed in with, for the role's systems only (`github`; the deployer `github` + `cloud-foundry`).
     - MCP: only the deployer's session declares an MCP server: `cloud-foundry`, at the run's loopback proxy (`http://127.0.0.1:…`), with no header the agent could see. The coder's and the reviewers' sessions declare none.
     - Changes requested, then rejected: after the interrupt the coder's session lives on, and its next prompt is the approver's comment alone. A new commit goes back to approval. Rejected: no PR, and every host has released the run.
     - `azp`: on every host, the user's token from another client of the same issuer is answered 401 `invalid_token` ("The token was not issued to the orchestrator"), and so is no token. The same call with the orchestrator's token gets through. No broker exchange happens.
   - Still not covered: a streamed call that the host refuses (401) still waits out the stage's timeout (F, found in 3c). The wire tests check the refusal with a plain JSON-RPC call.
5. ✅ C. cloud-foundry-mcp `pushApplicationFromSource` (done) and its vars follow-up for `sdlc-deployer` (done 2026-12-04; the network policy waits for step 9); B. the broker target (done).
6. ✅ Media scripts, then generate avatars and voice lines (done 2026-12-04). The scripts, the roster and the three new alerts (`change_ready`, `changes_requested`, `rejected`) are done; the voices were chosen by audition and the 72 lines generated (MP3, 2–7 s each, 2.5 MB in all); the five avatars picked from candidates (S.A.N.T.A.'s redone from a cyborg reference image).
7. ✅ E. Design proposals, then the user's choice (2026-12-04): made as a Design artifact, and the user chose "Studio flow" (see E).
8. ✅ Angular UI per the chosen design (2026-12-04; as built under D, Frontend). `./mvnw verify` green with the `frontend` profile: 14 vitest tests and 104 orchestrator tests. Every screen was checked in the browser against the mock backend (`npm run mock`); the live check against Keycloak and the hosts waits for step 9.
9. Probe block storage, the JDK toolchain and C2C TLS. Then deploy the four apps (the broker and cloud-foundry-mcp are already up), and do an end-to-end run.
   - ✅ **The test target** (2026-12-04): https://github.com/cpage-pivotal/santas-workshop (public, `main`), local at `~/Projects/goose/santas-workshop`.
     - Spring Boot 4.2, Java 21, Thymeleaf, Spring Data JDBC, H2 in memory seeded from `data.sql`. No bound services, so the deployer can push it as-is. `./mvnw verify` green (11 tests). It follows the org standards, so findings come from the change, not from the seed.
     - Features `children`, `toys`, `wishes`, `home`; an `AGENTS.md` for the coder (build, layout, conventions).
     - Eight open issues, labelled `small`/`medium`/`large`, written as a product owner would.
     - **What each issue tests is in `tools/test-target/README.md`, not in the target repo**: the coder reads its whole clone (README, `AGENTS.md`, history). It was first in the repo's README; it moved out before any run, and the repo's one commit was amended and force-pushed so its history doesn't carry it either.
     - **Reset and mirror:** `tools/test-target/test-target.sh reset [OWNER/REPO] [--dry-run]` closes the pipeline's open PRs, deletes `sdlc/*` branches, force-pushes `main` to the baseline and reopens/rewrites the eight issues by title (numbers kept). `mirror OWNER/REPO [--private]` makes a new repo in the baseline state, issues numbered #1–#8. The baseline is in sdlc-agent (`tools/test-target/santas-workshop/`: `baseline.bundle`, tag `baseline` = `17d0259`, and `issues/*.md`), so neither needs the original repo. Tested on a scratch mirror: drift (main moved, `sdlc/` branches, an open PR, a closed and an edited issue, an extra issue) is undone, and a second reset changes nothing.
   - ✅ **A second target** (2026-12-07): https://github.com/cpage-pivotal/santas-workshop-ng (Angular and Material 3, `nodejs_buildpack`), with its own baseline (`dc04530`), issues and catalog. The script picks the target from the repository's `baseline` tag, name or `--target`, and refuses if they disagree. A plain `cf push` works (checked 2026-12-07, after `NPM_CONFIG_PRODUCTION: "false"` went into its manifest).
   - ✅ **The orchestrator's Keycloak client** (2026-12-04): `sdlc-agent` in realm `kuhn-labs` on `kuhn-labs-keycloak` (org `kuhn-labs`, space `auth`), created through the admin API.
     - It is confidential, with the standard flow only (no direct grants or service account) and PKCE S256.
     - Redirect URIs: `https://sdlc-agent.apps.tas-ndc.kuhn-labs.com/login/oauth2/code/sso`, plus `http://localhost:8080/...` for a live local run. Post-logout redirects go to both roots.
     - The issuer, client id and secret are in the local, gitignored `vars.yaml` (mode 600) as `oidc-issuer-uri`, `oidc-client-id` and `oidc-client-secret`.
     - Cloudflare in front of `auth.apps` answers 403 to Python's default `User-Agent`; scripts send their own.
   - ✅ **Services** (2026-12-04):
     - `sdlc-db` is `postgres` `on-demand-postgres-db-small`. Its binding's credentials are `jdbcUrl` (with the user and password as query parameters), `user`, `password`, `uri`, `hosts`, `port` and `db`. The orchestrator's `cloud` profile reads `jdbcUrl`, `user` and `password`.
     - `sdlc-models` is `ai-models` `tanzu-all-models`, bound to all four apps. Its catalog lists `nomic-embed-text-v2-moe` (embedding) first, then `openai/gpt-oss-120b`, Gemma 4 31B, Inkling-2-Mini, Qwen3.8-27B, Qwen3.8-Flash-Next and Nemotron 3.5 Super. The orchestrator now takes the first CHAT model for triage (`72ae7f9`), and the hosts the first TOOLS model (acp-spring): `gpt-oss-120b` for both unless `ACP_MODEL` / `spring.ai.openai.chat.model` says otherwise.
   - ✅ **Models** (decided 2026-12-04): each app names its own model in `manifest.yml`. To start, all four use `google/gemma-4-31B-it-qat-w4a16-ct`: `SPRING_AI_OPENAI_CHAT_MODEL` for triage, `ACP_MODEL` on each host (the reviewer's security and standards agents share the reviewer's).
     - **Changed 2026-12-05**, after comparing the catalog (vendor benchmarks, plus one tool call and one 300-word answer per model through the proxy: every model called the tool correctly):
       - triage, coder and deployer → `nvidia/Qwen3.8-Flash-Next-NVFP4` (MoE, 6B active): SWE-bench Pro 62.5, DeepSWE 58.7, 161 tok/s, 262K context;
       - reviewer → `nvidia/NVIDIA-Nemotron-3.5-Super-VL-120B-A12B-NVFP4`: a different family from the coder's, the highest Artificial Analysis Intelligence Index in the catalog (26), SWE-bench Verified 71.1, 153 tok/s, 262K.
       - Gemma 4 31B (w4a16) was the slowest (63 tok/s) and the weakest agentic model (SWE-rebench 41.6, Artificial Analysis agentic index 6.7). Inkling-2-Mini (182 tok/s, 410K context, SWE-bench Verified 79.2 by its maker's numbers) is the alternative coder; its weak instruction following (MultiChallenge 50) kept it out. `gpt-oss-120b` is the oldest (Aug 2025).
       - Most numbers are vendor-reported, and the proxy serves quantised builds. To compare the models fairly: #4 and #6, not #2, which every model fixes on the first try.
     - **Coder changed 2026-12-05** to `thinkingmachines/Inkling-2-Mini`, on OpenCode (`SDLC_HOST_RUNTIME=opencode`, the opencode-supply-buildpack). Inkling always runs with `reasoning_effort` `low` (its default is high): goose can't send it for this model; OpenCode sends the model's options, set by `OPENCODE_CONFIG_CONTENT` on its entry under the `acp` endpoint. Triage and the deployer stay on Qwen3.8-Flash-Next, on goose.
     - **Reviewer reverted 2026-12-05** to `Qwen/Qwen3.8-27B-FP8`: Nemotron reviewed without its rules, and both reviews passed with no findings. In `smart_approve`, goose (1.61.1) runs a tool annotated read-only and asks the *session's model* whether any other call is read-only; its own `load_skill` has no annotation. Nemotron judged `load_skill`, `git status` and `ls` not read-only, so goose asked, and the deny policy refused (the log: `Permission for tool org-standards -> reject_once`). goose also caches a "not read-only" judgment per tool in `~/.config/goose/permission.yaml` and asks before every later call without judging again, so one bad judgment blinded every later run in that container. Fixes:
       - A goose that asks permission (the reviewer) gets a config directory of the run's own (`XDG_CONFIG_HOME=<runtime home>/config`) whose `permission.yaml` always allows `load_skill`: the model no longer judges it, and no judgment outlives the run (`GoosePermissions`).
       - A review whose session didn't load its skill (no completed `load skill · <skill>` tool call, as the host's listener on the agent sees it) fails with `review_rules_not_loaded` rather than passing with no findings (`ReviewerAgent.requireRules`).
       - **Done 2026-12-05:** the reviewer's shell. A host policy (`ReadOnlyShell`) grants goose's shell a command line that only reads the clone (`ReadOnlyCommands`), `allow_once`, and refuses the rest `reject_once`. Neither answer is "always": goose would write it to the run's `permission.yaml` and stop asking. In run `m0wdm5su6iwe` the security reviewer had 9 of its 20 tool calls refused, mostly `git log`, `git status`, `rg` and `cat`, and retried `git log; git status` six times: 2½ minutes for a review that took under a minute in earlier runs.
         - The list: `git` (log, show, diff, status, blame, grep, ls-files, ls-tree, cat-file, rev-parse, rev-list, describe, merge-base, shortlog, branch listing), `cat`, `head`, `tail`, `ls`, `tree`, `wc`, `grep`, `rg`, `find`, `sort`, `uniq`, `cut`, `nl`, `tr`, `du`, `stat`, `echo`, `pwd`, `basename`, `dirname`, `realpath`, joined by `;`, `&&`, `||` or `|`, with `2>/dev/null` or `2>&1`. Refused: any other command, `cd`, expansions (`$`, backquotes, `~`, braces), other redirects, subshells, background jobs, escapes outside quotes, `#`; options that write, run a program or follow links (`git -c/-C`, `--output`, `--ext-diff`, `--no-index`, `git grep -O`, `rg --pre/-z/-L`, `grep -R`, `find -exec/-delete/-L`, `sort -o`, `tail -f`, `tree -o/-R`), and GNU abbreviations of them.
         - Paths are checked on disk: a word naming an existing file must resolve, through links, inside the clone, and a glob must have no link out of the clone within its reach. git's arguments aren't paths: with `-C`, `--git-dir` and `--no-index` refused it reads only its repository.
         - goose still asks the model whether a shell command is read-only before asking the host; only allowing `shell` always would skip that, and it would run anything. The reviewers' instructions list the commands, so the model stops trying others.
         - The profile says `READ_ONLY` ("read-only shell commands granted, the rest denied").
     - **Run `xh53pmgpdohz` (2026-12-06, #3):** triage 11 s, coder 57 s, security review 29 s and standards 50 s with no shell command refused. The deploy failed: the deployer asked for `java_buildpack`, which the foundation doesn't have (`java_buildpack_offline`), and that push spent the build's one-time URL (cloud-foundry-mcp downloads before Cloud Foundry checks the push), so its corrected retry got a 404.
     - **Deploys name their buildpacks (2026-12-06):** Cloud Foundry's detection is never used; it runs each of the foundation's 36 buildpacks' detect in turn.
       - cloud-foundry-mcp (`3d4db5d`): a `buildpacksList` tool (enabled buildpacks in detection order); `pushApplicationFromSource` checks buildpack names against it before downloading; `CF_DEPLOY_REQUIRE_BUILDPACKS=true` on this server refuses a push without them.
       - `cf-dev-deploy` (sdlc-standards `bb5b5bb`): read the repository's `manifest.yml` (memory, disk, env, buildpacks; not routes, services, instances or command; cloud-foundry-mcp builds its own manifest and the host ships only the jar for Java, so nothing else reads it), call `buildpacksList`, and pass the manifest's buildpacks when the foundation has them, otherwise the one for the stack.
       - The host: a build's URL may be fetched 3 times in its 30 minutes (`sdlc.deploy.bits-fetches`), one per push, and is revoked when the deployer's turn ends.
     - **Run `c0xmjj4zpayd` (2026-12-06, #3 again, with a round of changes requested):** the first deploy took 2½ min. The second took 12½: the Cloud Controller failed the push partway (a server error while cf-java-client waited on the build; it was also returning empty responses to about 1 call in 10), so the build staged but the app stayed on its old droplet. The deployer restarted the app, which restaged it (the build then sat in `STAGING` for 4½ min), pushed again into that staging build, and slept and polled, misled by the apps domain's CDN (Cloudflare, `cache-control: max-age=14400`) serving the old CSS. It ended deployed, on the right droplet.
       - cloud-foundry-mcp (`ca958dc`): when the Cloud Controller fails a push (5xx, unreadable answer; not an app's failed staging or start, which cf-java-client reports as `IllegalStateException`), `PushCompletion` carries it on: waits for the newest package's build, sets its droplet, restarts, waits for an instance, retrying each call. The tool's description says not to restart after a failed push.
       - `cf-dev-deploy` (sdlc-standards `61c1c29`): a platform failure is reported, not retried; never `restartApplication`/`stopApplication`/`startApplication` on a dev build; a static file fetched to check the app gets a fresh query string.
   - ✅ **Manifest** (2026-12-04): `manifest.yml` (four apps as in D, "CF", with the hosts' internal routes), `vars.yaml.example` (`apps-domain`, `system-domain`, `oidc-*`) and `deploy/network-policies.sh`. Every app sets `BROKER_TLS_ALLOW_INTERNAL_HOSTNAME_MISMATCH=true`: the broker's 8443 listener presents its instance identity, whose SAN is the app GUID. No YAML anchors: `yq` showed a merge anchor defined inside a merge losing the shared keys, so the five shared variables are repeated per app.
   - ✅ **Deployed** (2026-12-04) in `solution-architects/goose`, from `cc3b6fe` (`./mvnw -Pfrontend package -DskipTests`, then `cf push <app> --vars-file vars.yaml`, hosts first), then `deploy/network-policies.sh`:
     - `sdlc-coder`, `sdlc-reviewer`, `sdlc-deployer`: started in about 10 s, each on Gemma from `sdlc-models` and the broker over mTLS (with the internal hostname exception). The coder and deployer have their volumes; the reviewer uses container disk, as planned.
     - `sdlc-agent`: triage on Gemma; Flyway applied V1 and V2 on `sdlc-db` (PostgreSQL 17.11); `https://sdlc-agent.apps.tas-ndc.kuhn-labs.com`.
     - Smoke tests: health is UP, `/auth/status` answers, and `/` → `/oauth2/authorization/sso` → Keycloak (`client_id=sdlc-agent`, PKCE S256, the registered redirect URI).
     - Not yet exercised (the end-to-end run will be): the orchestrator's JVM trusting the hosts' C2C TLS certificates on 61443, the broker exchanges, and `cloud-foundry-mcp-server` fetching bits.
   - **First end-to-end run** (2026-12-04, santas-workshop #2, run `kbzav5b9kd1b`, in the `work` browser profile; signed in as the Broadcom Google account through Keycloak, behind a Cloudflare check that clears by itself):
     - Worked: sign-in, the grant pre-flight (the orchestrator reaches the broker over mTLS), the issue list, triage on Gemma, the orchestrator → hosts over C2C TLS on 61443 (the JVM trusts the instance-identity chain), each host's broker exchange and clone, JDK 21 installed on the coder's volume, goose 1.61.1 over ACP. The coder's commit `e87180d` (`ORDER BY LOWER(name)` plus a regression test) is authored by the user with the co-author and `Sdlc-Run` trailers.
     - **Reviewer capacity:** 2G of container disk left 1.3 GB after the droplet, under `min-free` (2 GB): every review failed `capacity`. Now 4G (`manifest.yml`).
     - **Codex can't run on Tanzu AI Models:** codex-acp 2.13 answered `session/new` with "Authentication required", and the proxy doesn't serve the Responses API codex needs (`/v1/responses` 404; `/chat/completions` 200). **Decided 2026-12-04: the reviewer runs goose** (`5a8866e`), in `smart_approve` with the deny policy (read-only tools run; edits, commands and extensions are asked for and refused), on **`Qwen/Qwen3.8-27B-FP8`** so that the review comes from a different model than the coder's. The reviewer logs each permission decision (`AcpHarnessClientFactory` at DEBUG via `SPRING_APPLICATION_JSON`). The codex runtime and starter are gone from the host. With it, both reviews passed with no findings, citing the skills at `97afc4a` (SEC-INJ-001 named).
     - **Liveness:** the coder and deployer were killed in the same second on one Diego cell (`d2304d99`) by CF's default 1 s HTTP health-check timeout; the deployer three times in ten minutes. The orchestrator's card probe found the deployer down, so the deploy failed `host_unavailable` and the run went on to approval without a dev URL, as designed. Every app now has `health-check-invocation-timeout: 10`.
     - **Volume re-attach:** after that, the coder's next start sat in "starting" with no container for 10 minutes (no cell log at all, the droplet downloaded twice); `cf restart` placed it at once. Probably the dedicated volume still attached to the old instance's VM. Watch for it.
     - **UI deep link:** loading `/runs/<id>` directly landed on `/runs`; clicking the run in the list works. To look at.
     - Rejected (no PR; every host released the run; #2 stays open, the branch `sdlc/kbzav5b9kd1b` stays on GitHub).
   - **Second end-to-end run** (2026-12-04, #2 again, run `kt1v3yme1cko`): every stage ran. Implement about 2 min, reviews about 1 min (goose on Qwen, no findings, rules cited), **deploy about 5 min**: `dev-santas-workshop-kt1v3yme1cko` answered with the catalog in the right order, and the deployer's reason names the pages to try. No host crashed with the 10 s health check. The reviewer's shell requests (`cat`, `git`, `echo`) were each refused, and it reviewed from the diff and its read tools.
   - ✅ **Probes** (2026-12-04), from a throwaway app (the workshop jar plus a `.profile.d` script that logged its checks), since `cf ssh` still can't connect from this workstation (port 2222 on `ssh.sys` doesn't answer, though SSH is enabled in the space) and tasks don't get volume mounts:
     - **Block storage:** as recorded under D, "Workspace disk". `sdlc-coder-workspace` now exists (empty, unbound); `sdlc-deployer-workspace` is created with the deploy.
     - **JDK toolchain:** Adoptium's `latest/<v>/ga/linux/x64/jdk/hotspot` downloads and extracts onto the volume in 6–9 s; Temurin 21.0.13.1 and 17.0.21.1 both run `javac`. About 330 MB per JDK on the volume. The probe's JDKs were removed again, so the first real run downloads (and verifies) its own.
     - **C2C TLS:** with a policy on port 61443, `https://<app>.apps.internal:61443` answered 200, under curl's system trust; plain 8080 works too. The orchestrator calls the hosts on 61443, and the policies `sdlc-agent → sdlc-<role>` are on 61443. Still to confirm at deploy: the JVM's trust (the Java buildpack's container security provider adds `/etc/cf-system-certificates`). `cloud-foundry-mcp-server → sdlc-deployer` stays on 8080: the bits URL carries its own one-time token.
   - **Watch compaction in the end-to-end run** (decided 2026-12-04: watch before changing anything).
     - Neither acp-spring nor the hosts compact; goose and codex do it themselves. The hosts set neither `GOOSE_AUTO_COMPACT_THRESHOLD` nor `GOOSE_CONTEXT_LIMIT`, so goose runs on its defaults and may not know the real context size of the model behind Tanzu AI Models. Whether codex compacts in ACP mode is unknown.
     - In a long review loop, note whether the context meter drops (a compaction) and whether the coder's NAMED session loses track of the plan or earlier rounds.
     - Only if it does: set `GOOSE_CONTEXT_LIMIT` (and the threshold) in the coder's and deployer's `env`, or restate the plan in each round's prompt.
10. Upstream: G (acp-spring PR), then F (proposal to Spring AI Agent). H when convenient.
    - ✅ G: PR #53 merged (2026-12-05, `7e2f89d`); sdlc-host delegates to it (see G).
    - F: filed 2026-12-05 as spring-ai-agent#29, #30, #31 and spring-ai-a2a#26, and the fix for #29 as spring-ai-agent#32 (see F). Next: answer the reviews.

## Verification

- **acp-spring:** `./mvnw -pl spring-ai-acp-harness-client test` plus the new env test. `./mvnw spring-javaformat:apply` is clean.
- **sdlc-agent unit and wire tests:** `./mvnw test` at the root.
  - Bridge tests: a real A2A server on a random port (SSE and interceptors need the wire), with the A2A client against it.
  - Graph tests: the real graph over scripted stand-ins for the hosts (`PipelineRunnerTests`, `RunApiTests`): the cycle bound (max 3), resume after interrupt and after a restart.
  - Wire tests (`sdlc-wire-tests`): `ScriptedAcpAgent` behind three in-process hosts, the orchestrator calling them over A2A. They assert the exact prompts per turn, `PRINCIPAL` on parallel branches, per-role MCP servers and the `azp` check.
- **Live local run** (opt-in): the orchestrator and three hosts on different ports, against a scratch GitHub repo, with goose + codex installed locally and broker/Keycloak URLs. Confirm that:
  - the PR is opened by the user's account;
  - the agents' env lacks `OIDC_CLIENT_SECRET` (verified by a debug prompt `env | sort` in a test-only run);
  - the review loop fires on a seeded flaw.
- **cloud-foundry-mcp:** unit tests for the guardrails (rejected host, space and name prefix). A manual push of a sample Spring Boot repo zip via the MCP inspector with a user token.
- **UI:** `npm test` (vitest), and `npm run mock` with `npm run start:mock` for the screens without a backend. Then a Playwright CLI session (`playwright-cli -s=sdlc-ui open http://localhost:8080 --headed --persistent --browser=chrome`). Log in, start a run from an issue, watch the stage animations and voice alerts (with mute), open the deployed dev URL, and approve. Then confirm the PR link.
- **CF end-to-end:** `cf push` the four apps and run the same scenario. Check that:
  - each host's broker exchange shows its own `agent` identity;
  - each MCP call reaches cloud-foundry-mcp with the user's token;
  - a host rejects a direct call without the orchestrator's token;
  - the dev app lands in the allowed space and is deleted on cleanup;
  - the coder builds a Java 17 repo and a Java 21 repo, each with its own JDK (`./mvnw -v` in an agent turn), and the second run of a version doesn't download it again.
  - On `sdlc-coder`, `cat /proc/*/environ` from an agent turn shows nothing of the orchestrator's.
