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
  - We don't invent a protocol: A2A is the standard for this, and Spring already has A2A support (`spring-ai-community/spring-ai-a2a` for servers, `spring-ai-agent-utils-a2a` for clients).
  - The missing generic piece is a bridge between Spring AI Agent's `Agent` and A2A, in both directions. It is built here as a standalone module and proposed upstream (work item F).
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
   - Transport: internal routes. Use container-to-container TLS (port 61443, Envoy with instance identity) if this foundation offers it; otherwise plain HTTP on the overlay. **To verify.**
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

Built with `Graph.builder().inputType(Ticket.class)…` / `GraphBuilder.edge|conditionalEdge|transformingEdge`. The signatures were verified in `~/.m2/.../spring-ai-graph-0.8.0.jar` and `spring-ai-agent-0.8.0.jar`. Remote nodes are the bridge's `Agent` implementation (work item F) pointed at a host.

```
triage       ChatClientAgent (Tanzu AI Models chat model), Ticket → Plan
 → implement  remote: sdlc-coder, A2A contextId = runId (the host's NAMED session),
              Plan|ReviewFeedback → ChangeSummary{headSha, files, summary}
              (the host clones/creates sdlc/<runId> on the first turn; commits and pushes after every turn)
 → reviews    AgentNodes.parallel("reviews", [security, style], SelectionPolicy.all(), merge → ReviewVerdict)
              remote: sdlc-reviewer, one A2A skill per reviewer, each in its own context; clones headSha → List<Finding>
 → conditionalEdge(verdict.blocking() && iteration < 3) → implement   (transformingEdge to ReviewFeedback)
 → deploy     remote: sdlc-deployer, DeployRequest{repo, headSha} → DeployResult{deployed, url, reason}
 → approve    AgentNodes.interrupt("approve", ApprovalPacket → ApprovalDecision)
 → conditionalEdge(decision.approved) → openPullRequest (Java: GitHub REST as the user, links the issue)
   else (changes requested) → implement with the approver's comment; (rejected) → cleanup
 → cleanup    (Java, after PR or reject: deployer host's teardown skill deletes the dev app;
              every host releases the run's sessions and workspace)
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
  - Session reuse across graph-cycle iterations is untested upstream (the name is agentName + sessionId + context path). Over A2A, the host keys the session by `contextId`.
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

### A2. `../acp-spring`: explicit environment values for an agent

**Status:** to do, before 3d.

Why: the host gives each run's agent its own `JAVA_HOME`, `PATH` and cache locations (decision of 2026-12-03, CF toolchain section). Today `EnvironmentSettings(inherit, passThrough)` can only pass or drop variables the JVM already has. It cannot set a value.

Scope:
- Add `values` (name → value) to `EnvironmentSettings`, e.g. `EnvironmentSettings.isolated(passThrough).withValues(Map)`. Values apply after inheritance and pass-through and win over both. Mirror #50's naming and builder style.
- Apply the values everywhere #50 applies the policy: `Stdio.toAgentParameters`, the `AcpHarnessProcessSupervisor` (goose serve), and `WorkspaceTerminals`.
- Boot: `spring.ai.acp.harness.environment.values.<NAME>=…`.
- Never log the values, only their names. A value may be sensitive, although sdlc-host puts none there.
- Tests: extend `EnvironmentSettingsTests`. Add real-process checks, as in #50, that a set value reaches the agent's stdio process, the supervised process and a `terminal/create` command, and that it overrides an inherited variable of the same name.
- Docs (`configuration/permissions.md`, `properties.md`) and the CHANGELOG.
- Follow `AGENTS.md`: NullAway, `spring-javaformat:apply`, no vendor names in core. One PR, CI green, squash-merge, reinstall the SNAPSHOT.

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
| `a2a-agent-bridge` | Generic `Agent` ↔ A2A bridge (work item F). No sdlc or ACP dependencies. Package `org.tanzu.agent.a2a`, renamed on contribution. | n/a (library) |
| `sdlc-host` | The agent host. One codebase; the role comes from `SDLC_HOST_ROLE=coder\|reviewer\|deployer`. | `sdlc-coder`, `sdlc-reviewer`, `sdlc-deployer` |
| `sdlc-orchestrator` | Graph, UI, persistence. The CF app keeps the name `sdlc-agent`. | `sdlc-agent` |

- 3a's single-module skeleton is split into these:
  - `AgentRuntimes` and the `AcpProperties` template → `sdlc-host`;
  - schema, Postgres and Flyway → `sdlc-orchestrator`.
- The frontend build (`frontend-maven-plugin` 1.15.1, a profile active once `src/main/frontend/package.json` exists) moves into `sdlc-orchestrator`.

**`a2a-agent-bridge`** (design gated on the research in 3b):
- `RemoteA2aAgent<I, O>`: a Spring AI Agent `Agent` backed by an A2A client, usable as a graph node.
- `AgentA2aExecutor`: exposes any `Agent` as an a2a-java `AgentExecutor` on the server side.
- Mapping:
  - input → message (text part + JSON data part);
  - typed output ← artifact data part, deserialized to `O`;
  - `AgentRun` events ↔ status updates, through an `EventCodec` SPI (acp-spring supplies one for `AcpHarnessAgentEvent`, work item G);
  - session ↔ `contextId`;
  - interrupt / `InteractionRequiredException` ↔ `input-required`;
  - run cancel ↔ `tasks/cancel`;
  - caller identity ↔ the A2A security scheme (bearer). A client interceptor forwards the user's token.
- Reuse `spring-ai-a2a` (server auto-config) and `spring-ai-agent-utils-a2a` (client) where 3b shows they fit; otherwise build on the a2a-java SDK directly.

**`sdlc-host`** packages, under `org.tanzu.sdlc.host`:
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
  - `RunEnvironment` yields the run's env values: `JAVA_HOME`, a `PATH` with the toolchain `bin` directories first, and the cache locations (`MAVEN_OPTS=-Dmaven.repo.local=…`, `GRADLE_USER_HOME`, `npm_config_cache`, `XDG_CACHE_HOME`). `RolePools` sets them on the run's pool through A2's `EnvironmentSettings` values.
  - The deployer's `ArtifactBuilder` runs the build with the same `RunEnvironment`.
- `agents`:
  - `HostRole` (CODER, REVIEWER, DEPLOYER) and the role's agents (reviewer: SECURITY, STYLE);
  - `RolePools`: a per-run `AcpHarnessClientPool` built from the `AcpProperties` template;
  - the `AcpHarnessAgent` builders, with `PRINCIPAL` and typed output;
  - instructions in `src/main/resources/agents/*.md`.
- `a2a`:
  - the agent card and one skill per agent, exposed through the bridge;
  - `contextId` = runId (the NAMED session);
  - `RunCapacity`;
  - release and cleanup.
- `deploy` (deployer role only):
  - `ArtifactBuilder` builds the jar (or zips the source for non-JVM stacks) on the volume;
  - `BitsController` serves it on `sdlc-deployer.apps.internal` with a token, an expiry and single use;
  - `Teardown` deletes `dev-<repo>-<runId>` via the CF API with the user's token.

**`sdlc-orchestrator`** packages, under `org.tanzu.sdlc`:
- `identity`:
  - `SecurityConfig` (`oauth2Login`);
  - `UserTokens` (`OAuth2AuthorizedClientManager`, refresh);
  - the broker client (its own `github` delegation);
  - grant pre-flight;
  - `/auth/status`.
- `ticket`: the `Ticket` record, GitHub issue listing as the user, free-text tickets.
- `github`: compare (diff) and pull requests, as the user.
- `agents`: `RemoteRoles` holds the bridge clients per host, the token-forwarding interceptor and instance pinning.
- `pipeline`:
  - typed records (`Plan`, `ChangeSummary`, `Finding`, `ReviewVerdict`, `DeployRequest`, `DeployResult`, `ApprovalPacket`, `ApprovalDecision`), in a small shared `contract` package that the host also uses;
  - the `PipelineGraph` factory;
  - `PipelineRunner` (starts, resumes and cancels runs);
  - `JdbcCheckpointStore`.
- `run`:
  - `RunEventMapper` maps `AgentRun#events()` to UI events:
    - `NodeEvent` → stage enter/exit;
    - `ModelFrameEvent` → text deltas;
    - `AcpHarnessAgentEvent` (rebuilt by the bridge from the host's stream) → tool/plan/usage. Since acp-spring #51 (`e8c2908`), `ToolCallStarted.status()` tells a `PENDING` call (announced, maybe awaiting permission) from one that is running, so the UI can show "waiting" and "acting" separately;
    - `RunInterruptedEvent` → awaiting approval.
  - It derives semantic **alerts** (`started`, `finding_raised`, `all_clear`, `fix_applied`, `deploy_succeeded`, `deploy_skipped`, `awaiting_approval`, `pr_opened`, `failed`).
  - `RunRepository` (Postgres: runs and an event log for replay and late join).
  - `RunStreamController` provides SSE, reusing `SseTurn` techniques: `X-Accel-Buffering: no`, text batching, and dispose-on-disconnect, which here does not cancel the run.
  - `RunController` covers start, approve, request changes, reject and cancel.
- `ui`: SPA forwarding.

**Frontend** (`sdlc-orchestrator/src/main/frontend`, Angular 21, zoneless `provideZonelessChangeDetection()`, signals, `@if`/`@for`, Material 3 tokens):
- Pages: Runs list, New run (issue picker or free text, repo), **Run theater** (the animated pipeline), and Approval panel (diff viewer, findings, deploy link, approve / request changes / reject).
- Components:
  - `AgentAvatarComponent`: states idle / thinking / acting / speaking / done / blocked, with CSS keyframes on M3 motion tokens and `prefers-reduced-motion` handling.
  - `PipelineStageMapComponent`: an SVG flow with animated `stroke-dashoffset` edges (from `security-diagram-dialog`) and a loop-back pulse on findings.
  - `ActivityTickerComponent`: tool calls and plan entries.
  - `VoiceAlertService`: plays queued alert WAV/OGG clips. It unlocks audio on first user gesture and has a mute toggle.
- State: `RunStore` with signals fed by `EventSource`.
- The visual direction comes from the chosen design proposal (section E).

**Assets** (`tools/media/`, run locally, not on CF):
- `agents.json` holds the roster: each agent's name, persona, avatar prompt, TTS voice and style, and one or two lines per alert.
- `generate_avatars.py` uses `gemini-nano-banana-2.1` → `public/agents/<id>/avatar.png`. It keeps the last image part, since the first can be an interim "thought" image.
- `generate_voice_lines.py` uses `gemini-3.8-flash-tts` → `public/agents/<id>/voice/<alert>.wav`, then converts to OGG with ffmpeg if present.
- Both scripts:
  - call Vertex REST at `https://aiplatform.googleapis.com/v1/projects/cf-mcp/locations/global/publishers/google/models/<model>:generateContent`;
  - use `gcloud auth print-access-token` and the `x-goog-user-project` header;
  - follow the shapes in `~/.config/hyperframes-media/README.md`;
  - are adapted from `platform-video/scripts/vertex_tts.py`;
  - use stdlib only and run with `python3 -I`.
- The generated assets are committed.

**CF** (one `manifest.yml` with four apps, and `vars.yaml.example`):

| App | Buildpacks | Memory / disk | Services | Instances |
|---|---|---|---|---|
| `sdlc-agent` | `java_buildpack_offline` | 1G / 1G | Tanzu AI Models (triage), `sdlc-db` | 1 |
| `sdlc-coder` | `goose-supply-buildpack`, `java_buildpack_offline` | 4G / 4G | Tanzu AI Models, `sdlc-coder-workspace` | 1 |
| `sdlc-reviewer` | `codex-supply-buildpack`, `java_buildpack_offline` | 2G / 2G | Tanzu AI Models | 1 |
| `sdlc-deployer` | `goose-supply-buildpack`, `java_buildpack_offline` | 3G / 4G | Tanzu AI Models, `sdlc-deployer-workspace` | 1 |

- Env:
  - All: `SPRING_PROFILES_ACTIVE=cloud`, `BROKER_BASE_URL=https://agent-credential-broker.apps.internal:8443`, `OIDC_ISSUER_URI`.
  - Orchestrator: `OIDC_CLIENT_ID/_SECRET`, `BROKER_PUBLIC_URL`, and the host base URLs (`http://sdlc-<role>.apps.internal:8080`).
  - Hosts: `SDLC_HOST_ROLE`, `SDLC_ORCHESTRATOR_CLIENT_ID` (the accepted `azp`), and `spring.ai.acp.harness.environment.inherit=false` (the default in the host's `application.yaml`).
  - Deployer: `SDLC_BITS_BASE_URL=http://sdlc-deployer.apps.internal:8080`.
- Post-push:
  - `cf map-route sdlc-<role> apps.internal --hostname sdlc-<role>`, for each host.
  - `cf add-network-policy sdlc-agent sdlc-<role> --port 8080` (or 61443 with C2C TLS), for each host.
  - `cf add-network-policy sdlc-agent agent-credential-broker --port 8443`, and the same for each host.
  - `cf add-network-policy cloud-foundry-mcp-server sdlc-deployer --port 8080`.
- **Toolchain, verified 2026-12-03.** `cf ssh` is not available, so this was checked with one-off `cf run-task` probes on the stopped `spring-ai-acp-chat` droplet (goose-supply + `java_buildpack_offline` v5.3.0, cflinuxfs4).
  - **No JDK.** `.java-buildpack/open_jdk_jre` is BellSoft Liberica **21.0.13 JRE**: no `javac` or `jar`, no `jmods`, no `jdk.compiler` module. It isn't on `PATH` either; the start command calls it by path.
  - **Missing:** `mvn`, `gradle`, `node`, `npm`, `python3`. Repos bring `mvnw`/`gradlew`, which only need a JDK.
  - **Present:** `git`, `curl`, `wget`, `unzip`, `tar`, `gcc`, `make` (Ubuntu 22.04). The goose-supply deps add `goose` and `jq`.
  - **Runtime egress is open:** Maven Central, `services.gradle.org`, the npm registry, GitHub, Adoptium, BellSoft and `nodejs.org` all answer within about 1 s. Builds can resolve dependencies at run time, and a JDK can be downloaded at run time.
  - The foundation now has `java_buildpack_offline` v5.5.0. The probe ran on a v5.3.0 droplet, but the JRE-only layout is the buildpack's design, not a version difference.
  - **Decision (2026-12-03): option 1, host-provisioned per run**, with acp-spring work item A2 (explicit env values). The options that were weighed:
    1. **Host-provisioned, per run (chosen).** At clone time, the host reads the Java version the repo asks for (`maven.compiler.release`/`java.version`, a Gradle toolchain, `.java-version`, `.sdkmanrc`; default 21). It installs that JDK into `cache/jdks/<major>` on the volume, from Adoptium with SHA-256 verification. The run's agent gets `JAVA_HOME` and `PATH` for it. Node works the same way (`.nvmrc` or `engines`, default LTS).
       - The agent can only get those values if acp-spring can inject them. `EnvironmentSettings` has only inherit and pass-through, so this needs a small acp-spring addition: explicit values, applied to stdio, the supervisor and terminals.
       - With it, the cache-directory symlinks become plain env vars too.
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

  Under the root: `runs/<runId>/` (the clone) and `cache/` (build-tool caches shared across runs). `cache/` also holds the toolchains (`cache/jdks`, `cache/node`). Build tools reach the caches through the run's env values (host `toolchain` package, acp-spring A2), not through symlinks in `$HOME`. Releasing a run removes `runs/<runId>` but keeps `cache/`.
- The host's `RunCapacity` refuses a run when the volume's usable space is below `sdlc.workspace.min-free` (default 2 GB). The A2A task fails with a capacity code, and the orchestrator shows it.
- A mount is fixed when the container starts. Binding a new volume needs a restart, so there is no per-run provisioning; when 10 GB is not enough, move to a larger plan.
- A block volume is assumed to attach to one container, so the volume-backed hosts run as 1 instance and push with the default (stop/start) strategy, not `--strategy rolling`.
- **To verify** (the Broadcom docs cover setup only):
  - the `VCAP_SERVICES` shape and default mount path;
  - any bind parameter for a mount path;
  - file ownership as `vcap`;
  - whether the volume survives a restage;
  - whether an app with more than one instance gets one volume per instance or is limited to one instance.

  Probe before step 9: create the instance, bind it, then `cf ssh` and check `df -h`, `ls -ld` and `VCAP_SERVICES`.

### E. UI design proposals (Claude Design)

Before building the Angular UI, generate 3 contrasting proposals for the Run theater and Approval screens with `/design`. The directions:
1. "mission control": dark, telemetry.
2. "studio stage": avatars on a stage, speech bubbles.
3. "transit map": the pipeline as a line map with agents as trains.

All three use the same mock run data and avatar placeholders. The user picks one, and its tokens and layout drive the Angular build. Note: the `claude_design` MCP server failed to connect this session (403). Run `/design-login` before this step.

### F. Upstream: `Agent` ↔ A2A bridge for Spring AI Agent

- Spring AI Agent 0.8.0 has no remote-agent support. The `spring-ai-agent` and `spring-ai-graph` jars contain no A2A, remote or HTTP client classes.
- The bridge's mapping is defined entirely by Spring AI Agent concepts (`AgentRun` events, `ResumeState`, interrupts, sessions). It is not ACP-specific, and it would serve a `ChatClientAgent` or a `GraphAgent` the same way.
- Its natural home is Spring AI Agent, e.g. a `spring-ai-agent-a2a` module. The alternative is `spring-ai-a2a`, which today is `ChatClient`-centric and server-only. That choice is for the maintainers.
- Path:
  1. Build it as `a2a-agent-bridge` here.
  2. Prove it end to end with the hosts.
  3. Propose it upstream with sdlc-agent as the reference user.

  The pipeline is not blocked on upstream review.

### G. `../acp-spring`: `AcpHarnessAgentEvent` codec

- A versioned JSON encoding of `AcpHarnessAgentEvent` (tool call pending/running/finished, plan entries, usage, text) in the agent module.
- It implements the bridge's `EventCodec` SPI. Until F lands, the agent module only ships a plain encoder/decoder, and the SPI adapter lives in `sdlc-host`.
- Built in sdlc-host first (3d), then PR'd to acp-spring.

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
   - 3b. Research and restructure:
     - Read `spring-ai-a2a`, `spring-ai-agent-utils-a2a` and the a2a-java SDK they use (version, spec level). Record here what is reused and what the bridge builds.
     - Check how a custom `Agent` emits events and supports resume in 0.8.0 (how `AcpHarnessAgent` does it).
     - Split the repo into `a2a-agent-bridge`, `sdlc-host` and `sdlc-orchestrator`, moving 3a's code.
   - 3c. `a2a-agent-bridge`:
     - `RemoteA2aAgent` and `AgentA2aExecutor`;
     - typed input and output; the `EventCodec` SPI; `contextId` sessions; cancel; bearer forwarding.
     - Tests run an in-process A2A server against the client.
   - A2. acp-spring explicit environment values (PR, merge, reinstall the SNAPSHOT). It's independent of 3b and 3c, so it can land anytime before 3d.
   - 3d. `sdlc-host` (needs A2):
     - identity (resource server, broker client, `RunDelegations`);
     - `WorkspaceVolume` and `RunWorkspace`;
     - `toolchain`: `ToolchainRequirements`, `Toolchains` and `RunEnvironment`. Tests use a fake download source and a sample repo per build tool;
     - `RolePools` and the role agents with `PRINCIPAL`; `agents/*.md`;
     - the `AcpHarnessAgentEvent` codec (G, local first);
     - coder commit and push;
     - deployer `ArtifactBuilder`, `BitsController` and `Teardown`;
     - **first:** a `ScriptedAcpAgent` wire test, through the bridge, showing the coder's NAMED session is reused across turns with the same `contextId`.
   - 3e. Orchestrator identity and GitHub:
     - `oauth2Login`, `UserTokens` and token forwarding;
     - the broker client and grant pre-flight;
     - the GitHub client (issues, compare, PR).
   - 3f. Orchestrator pipeline: records and the shared `contract`, `PipelineGraph` with remote nodes, `PipelineRunner`, `JdbcCheckpointStore`, instance pinning.
   - 3g. Orchestrator `run`: `RunEventMapper` and the alerts, `RunRepository`, the SSE stream, `RunController`.
4. Wire tests across the bridge, with `ScriptedAcpAgent` in in-process hosts. Cover:
   - the full graph including the review cycle (coder session reused, only findings sent);
   - parallel reviewers in separate contexts;
   - interrupt/resume of approve;
   - the principal on every turn, from the forwarded bearer;
   - per-role MCP servers;
   - a host rejecting a token with the wrong `azp`.
5. C. cloud-foundry-mcp `pushApplicationFromSource` (done) and its vars follow-up for `sdlc-deployer`; B. the broker target (done).
6. Media scripts, then generate avatars and voice lines.
7. E. Design proposals, then the user's choice.
8. Angular UI per the chosen design.
9. Probe block storage, the JDK toolchain and C2C TLS. Then deploy the four apps (the broker and cloud-foundry-mcp are already up), and do an end-to-end run.
10. Upstream: G (acp-spring PR), then F (proposal to Spring AI Agent). H when convenient.

## Verification

- **acp-spring:** `./mvnw -pl spring-ai-acp-harness-client test` plus the new env test. `./mvnw spring-javaformat:apply` is clean.
- **sdlc-agent unit and wire tests:** `./mvnw test` at the root.
  - Bridge tests: an in-process A2A server and client.
  - Graph tests: `ScriptedAcpAgent` behind in-process hosts. They assert the exact prompts per turn, the cycle bound (max 3), resume after interrupt, and `PRINCIPAL` on parallel branches.
- **Live local run** (opt-in): the orchestrator and three hosts on different ports, against a scratch GitHub repo, with goose + codex installed locally and broker/Keycloak URLs. Confirm that:
  - the PR is opened by the user's account;
  - the agents' env lacks `OIDC_CLIENT_SECRET` (verified by a debug prompt `env | sort` in a test-only run);
  - the review loop fires on a seeded flaw.
- **cloud-foundry-mcp:** unit tests for the guardrails (rejected host, space and name prefix). A manual push of a sample Spring Boot repo zip via the MCP inspector with a user token.
- **UI:** Playwright CLI session (`playwright-cli -s=sdlc-ui open http://localhost:8080 --headed --persistent --browser=chrome`). Log in, start a run from an issue, watch the stage animations and voice alerts (with mute), open the deployed dev URL, and approve. Then confirm the PR link.
- **CF end-to-end:** `cf push` the four apps and run the same scenario. Check that:
  - each host's broker exchange shows its own `agent` identity;
  - each MCP call reaches cloud-foundry-mcp with the user's token;
  - a host rejects a direct call without the orchestrator's token;
  - the dev app lands in the allowed space and is deleted on cleanup;
  - the coder builds a Java 17 repo and a Java 21 repo, each with its own JDK (`./mvnw -v` in an agent turn), and the second run of a version doesn't download it again.
  - On `sdlc-coder`, `cat /proc/*/environ` from an agent turn shows nothing of the orchestrator's.
