# SDLC Agent: change pipeline with independent review, dev deploy, and human sign-off

## Context

The design doc "AcpHarnessAgent: ACP coding agents in Spring AI Agent" (application 1) sketches a pipeline: a ticket goes in, and a reviewed, approved pull request comes out. Its stages are Triage → Implement (goose, NAMED session) → parallel Security/Style reviews (Codex, plan mode) → findings loop back to Implement → human Approve (graph interrupt) → Open PR (plain Java node).

We build a working version as a new app in `/Users/corby/Projects/goose/sdlc-agent` (currently empty) that runs on Cloud Foundry. It uses:
- `spring-ai-acp-harness-client` 0.9.0-SNAPSHOT from `../acp-spring`. `AcpHarnessAgent` is already merged to `main` (#47, #49) in `integrations/spring-ai-acp-harness-client-agent`.
- Spring AI Agent 0.8.0, groupId `org.springframework.experimental.ai`.

Additions to the doc's design:
- A **Deploy** ACP agent between the review loop and Approve. It pushes a dev build to CF when the repo is deployable, so the approver can try the running app.
- A **Spring Boot + Angular (Material 3, zoneless, signals) UI**. It shows agent activity as an animated pipeline, with Gemini-generated avatars and prerendered voice lines for alerts.
- **End-to-end user identity.** Every external action runs as the logged-in user.

Decisions made with the user:
- Identity is user-delegated via `agent-credential-broker`.
- Deploys go through an extended `cloud-foundry-mcp`.
- Users log in with Keycloak OIDC, the same issuer the broker trusts.
- Tickets are GitHub Issues or free text.

## Identity model: yes, the user's identity reaches the agents

The token never enters an agent process.

1. **User → UI.** The user logs in with Spring Security `oauth2Login` against Keycloak (registration `sso`). This is the pattern in `spring-ai-acp-chat/.../auth/SecurityConfig.java`.
2. **UI → broker.**
   - At run start, the app exchanges the user's access token for a broker delegation JWT (RFC 8693, `POST /api/delegations/token`, mTLS with the CF instance-identity cert).
   - The delegation's `sub` is the user. Its `agent` claim is this app's workload identity (`organization:…/space:…/app:…`).
   - **Per-role delegations:** each ACP role gets its own delegation, scoped to only the systems it needs:

     | Role | Systems |
     |---|---|
     | coder | `github` |
     | reviewers | none |
     | deployer | `cloud-foundry` |
     | app's own Java nodes | `github` |

     This is both agent identity and least privilege.
3. **Broker → agent.** Each role's `AcpHarnessClient` gets its own `BrokerMcpCredentialsProvider` with that role's servers. acp-spring's per-session loopback `McpProxy` routes MCP calls upstream and injects the user's OAuth token. The agent only sees `http://127.0.0.1:<port>/<random>/<server>`.
4. **Principal on every turn.** Set `.attribute(AcpHarnessAgent.PRINCIPAL, ctx -> principal)` on every agent. Do not rely on the ThreadLocal resolver, because the parallel reviewers run on other threads.
5. **Git and PRs run as the user, outside the agents.** Plain-Java nodes call the broker for the user's GitHub token, then:
   - clone and push with JGit;
   - list issues and open the PR with the GitHub REST API.

   Commits are authored by the user, with `Co-authored-by:` trailers naming each agent role. The PR body records the run id, the agent roster and the review verdicts.
6. **CF deploy runs as the user.** The broker's `cloud-foundry` target is restored. The user grants it once on the broker's grants page, and the token is a UAA token with `cloud_controller.*` scopes. `cloud-foundry-mcp` already relays a user JWT to the CF API (`auth/UserScopedCfClientFactory`).
7. **Env hygiene (prerequisite).** Agent subprocesses currently inherit the whole JVM environment, including `VCAP_SERVICES`, `OIDC_CLIENT_SECRET` and broker URLs (acp-core `AgentParameters.inheritEnvironment=true`). Without a fix, an agent could read the app's secrets. This needs a change in acp-spring (below).
8. **Missing grants.** If the broker returns `user_delegation_required` for a system, the run pauses before starting. The UI links to the broker's `/grants` page (`BrokerStatusController` pattern).

## Pipeline graph (Spring AI Agent 0.8.0)

Built with `Graph.builder().inputType(Ticket.class)…` / `GraphBuilder.edge|conditionalEdge|transformingEdge`. The signatures were verified in `~/.m2/.../spring-ai-graph-0.8.0.jar` and `spring-ai-agent-0.8.0.jar`.

```
prepareWorkspace (Java: broker github token → JGit clone into runs/<runId>, branch sdlc/<runId>)
 → triage      ChatClientAgent (Tanzu AI Models chat model), Ticket → Plan
 → implement   AcpHarnessAgent goose, NAMED, auto-approve in jailed workspace, Plan|ReviewFeedback → ChangeSummary
 → reviews     AgentNodes.parallel("reviews", [security, style], SelectionPolicy.all(), merge → ReviewVerdict)
               AcpHarnessAgent codex, mode "plan", policy deny, typed List<Finding>
 → conditionalEdge(verdict.blocking() && iteration < 3) → implement   (transformingEdge to ReviewFeedback)
 → publishBranch (Java: commit + push sdlc/<runId> as the user)
 → deploy      AcpHarnessAgent goose, allowlist = cloud-foundry MCP tools only, DeployRequest → DeployResult{deployed, url, reason}
 → approve     AgentNodes.interrupt("approve", ApprovalPacket → ApprovalDecision)
 → conditionalEdge(decision.approved) → openPullRequest (Java: GitHub REST as the user, links issue)
   else (changes requested) → implement with the approver's comment; (rejected) → cleanup
 → cleanup     (Java, after PR or reject: delete the dev app via the CF API with the user's broker CF token; close role pools; remove workspace)
```

Notes:
- **One `AcpHarnessClientPool` per run and role**, with workspace `runs/<runId>`. This is required because the workspace is fixed per client.
  - The pool is built with `AcpHarnessSettings.builder(runtimeId, workspace)` plus `.permissions(...)`, `.mcpServers(...)` and `.mcp(...)`.
  - Pools are closed in `cleanup`.
  - A `RunCapacity` semaphore caps concurrent runs (default 2), because each process takes about 650 MB.
- **Coder loop:** the coder's NAMED session hears the findings only. Session reuse across graph-cycle iterations is untested upstream (the name is agentName + sessionId + context path). The first build step adds a wire test for it in our app using `ScriptedAcpAgent` from `spring-ai-acp-harness-client-test`.
- **Deploy agent:**
  - Its input carries a one-time `bitsUrl`. It inspects the repo to decide whether it is deployable (a web app, with a buildpack/CNB-detectable stack), picks memory, env and lifecycle, and calls `pushApplicationFromSource`.
  - It returns a typed `DeployResult`. "Not deployable" is a valid result, not a failure.
  - The app name is `dev-<repo>-<runId>`.
- **Approval:**
  - The UI shows the diff, review verdicts, deploy URL and agent transcripts. It resumes the run with `agent.resumeRun(runId, ApprovalDecision)`.
  - Run state (run id, stage, events, decision) persists in Postgres.
  - Checkpointing: `org.springframework.experimental.ai:spring-ai-agent-checkpoint:0.8.0` is on Maven Central (verified in step 1). `CheckpointFeature(CheckpointStore)` is a `Feature` + `RunHook` + `TurnHook` + `NodeInterceptor`. `CheckpointStore` has three methods: `save(RunIdentification, ResumeState)`, `getLatestSnapshot(RunIdentification)` and `delete(RunIdentification)`. It ships `InMemoryCheckpointStore` and `FileCheckpointStore(File)`. We write a small `JdbcCheckpointStore` on Postgres, so an interrupted run survives a restart.
  - Because the branch is already pushed before Approve, a resumed run after a restart rebuilds its workspace by re-cloning the branch.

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
- Verified: `./mvnw install` passed across all 18 modules. 836 tests ran with 0 failures; the 71 skipped are the opt-in live-agent suites. Formatting and NullAway are clean, and the SNAPSHOT is installed in `~/.m2`.
- For sdlc-agent: goose on CF has to get its provider config from `spring.ai.acp.harness.provider.*` (or `GOOSE_*`), not ambient `OPENAI_*` vars.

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
- **No CNB**: `diego_cnb` is disabled on this foundation and there are no CNB buildpacks, so the tool uses the buildpack lifecycle and auto-detects unless `buildpacks` is given. **The Java buildpack does not compile source**, so for Spring Boot repos the sdlc-agent must build the jar and serve that, not the source tree (a jar is a zip).
- Guardrails: `allowed-source-hosts` empty disables the tool. Also: http(s) only, no user info, no redirects, 256 MB / 2 min limits, and messages never echo the URL query (the bits token).
- Old `pushApplication` (a path on the server's own disk, hard-coded Java 17) removed. Also removed the `io.modelcontextprotocol=DEBUG` default, which logged full tool arguments.
- New `applicationLogs(applicationName, lines?, sources?, ...)`: reads Log Cache newest-first like `cf logs --recent`, with an optional source filter (`APP`, `STG`, `RTR`, ...). Note that **Log Cache retention here is short** (an app's logs from ~30 min earlier were already evicted), so the deploy agent should read logs right after deploying.
- The public route is behind Cloudflare, which 403s the `Python-urllib` user agent. Java/Reactor Netty UAs are fine.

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

### D. `sdlc-agent` (new app, the main work)

**Build and dependencies:**
- Maven, Boot 4.2.0, Spring AI 2.1.0, Java 21.
- `spring-ai-acp-harness-client-boot-starter-goose` and `-codex`, `spring-ai-acp-harness-client-agent`, `spring-ai-agent` 0.8.0, `spring-ai-agent-session`.
- `spring-boot-starter-webmvc`, `-security`, `-oauth2-client`, `-data-jdbc` + Postgres, Flyway, JGit.
- Disable the auto-configured single `AcpHarnessClient` and build role pools ourselves.
- The frontend build reuses `spring-ai-acp-chat`'s `pom.xml` setup: `frontend-maven-plugin` 1.15.1 (`npm ci`/`npm run build` in `src/main/frontend`), then copy to `static/`.

**Packages** (package-by-feature, records and lambdas), under `org.tanzu.sdlc`:
- `identity`
  - SecurityConfig, auth status.
  - Broker client, ported from `spring-ai-acp-chat/.../broker/`: `HttpCredentialBroker`, `InstanceIdentitySSLContextFactory`, `BrokerMcpCredentialsProvider`.
  - `DelegationTokens`, extended to key by (principal, role).
  - `RoleDelegations` performs the per-role token exchange.
- `ticket`: `Ticket` record, GitHub issue listing as the user, free-text tickets.
- `workspace`: `RunWorkspace` (clone, branch, commit, push with JGit and the user's token; cleanup).
- `agents`: `AgentRole` enum (TRIAGE, CODER, SECURITY_REVIEWER, STYLE_REVIEWER, DEPLOYER, APPROVER), `RolePools` (per-run `AcpHarnessClientPool` per role and its settings), agent builders, instructions in `src/main/resources/agents/*.md`.
- `pipeline`: typed records (`Plan`, `ChangeSummary`, `Finding`, `ReviewVerdict`, `DeployRequest`, `DeployResult`, `ApprovalPacket`, `ApprovalDecision`), the `PipelineGraph` factory, `PipelineRunner` (starts, resumes and cancels runs; `RunCapacity`).
- `deploy`: the `BitsController` serves the one-time zip of `runs/<runId>` (excluding `.git`) on the internal route, with token, expiry and single use.
- `run`:
  - `RunEventMapper` maps `AgentRun#events()` to UI events:
    - `NodeEvent` → stage enter/exit;
    - `ModelFrameEvent` → text deltas;
    - `AcpHarnessAgentEvent` → tool/plan/usage. Since acp-spring #51 (`e8c2908`), `ToolCallStarted.status()` tells a `PENDING` call (announced, maybe awaiting permission) from one that is running, so the UI can show "waiting" and "acting" separately;
    - `RunInterruptedEvent` → awaiting approval.
  - It derives semantic **alerts** (`started`, `finding_raised`, `all_clear`, `fix_applied`, `deploy_succeeded`, `deploy_skipped`, `awaiting_approval`, `pr_opened`, `failed`).
  - `RunRepository` (Postgres: runs and an event log for replay and late join).
  - `RunStreamController` provides SSE, reusing `SseTurn` techniques: `X-Accel-Buffering: no`, text batching, and dispose-on-disconnect, which here does not cancel the run.
  - `RunController` covers start, approve, request changes, reject and cancel.
- `ui`: SPA forwarding, `/auth/status`.

**Frontend** (`src/main/frontend`, Angular 21, zoneless `provideZonelessChangeDetection()`, signals, `@if`/`@for`, Material 3 tokens):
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

**CF** (`manifest.yml` and `vars.yaml.example`):
- Buildpacks: `goose-supply-buildpack`, `codex-supply-buildpack`, then `java_buildpack_offline`.
- 6G memory and 4G disk.
- Services: Tanzu AI Models (for goose, codex and triage), `sdlc-db` (Postgres), `sdlc-workspace` (block storage, below).
- 1 instance.
- Env:
  - `SPRING_PROFILES_ACTIVE=cloud`, `OIDC_*`, `BROKER_BASE_URL=https://agent-credential-broker.apps.internal:8443`, `BROKER_PUBLIC_URL`.
  - `SDLC_WORKSPACE_ROOT=/home/vcap/app/runs`, `SDLC_BITS_BASE_URL=http://sdlc-agent.apps.internal:8080`.
  - `spring.ai.acp.harness.environment.inherit=false`.
- Post-push:
  - `cf map-route sdlc-agent apps.internal --hostname sdlc-agent`
  - `cf add-network-policy sdlc-agent agent-credential-broker --port 8443`
  - `cf add-network-policy cloud-foundry-mcp-server sdlc-agent --port 8080`
- Check git availability on cflinuxfs4 with `cf ssh`. JGit avoids needing it.

**Workspace disk (block storage):**
- The agents are subprocesses in the sdlc-agent container, so they share its disk. The coder and the deployer need the most: a clone, a build (`target/`, `node_modules/`) and the build-tool caches (`~/.m2`, npm, Gradle). Reviewers only read. The 4G container disk also has to hold the droplet, the JDK and the agent binaries, so it is not enough for real repos.
- Provision the marketplace `block-storage` service (broker `blockstoragebroker`, plan `on-demand-10240`, 10 GB, vSphere only) and bind it to sdlc-agent: `cf create-service block-storage on-demand-10240 sdlc-workspace`. The manifest lists it under `services`.
- `WorkspaceVolume` (`workspace` package) resolves the workspace root in this order:
  1. the `container_dir` of the first `volume_mounts` entry of a bound `block-storage` service in `VCAP_SERVICES`;
  2. `sdlc.workspace.root` (`SDLC_WORKSPACE_ROOT`);
  3. `./runs` locally.

  Under the root: `runs/<runId>/` (the clone) and `cache/` (build-tool caches shared across runs). At startup, `WorkspaceVolume` symlinks the tool caches in `$HOME` (`~/.m2`, `~/.npm`, `~/.gradle`, `~/.cache`) into `cache/`. Agents get only `HOME` plus pass-through env (`EnvironmentSettings` has no way to inject values), so the symlinks reach every build tool without new env vars. Run cleanup removes `runs/<runId>` but keeps `cache/`.
- `RunCapacity` refuses to start a run when the volume's usable space is below `sdlc.workspace.min-free` (default 2 GB). The UI shows that refusal as a capacity message.
- A mount is fixed when the container starts. Binding a new volume needs a restart, so there is no per-run provisioning; when 10 GB is not enough, move to a larger plan.
- A block volume is assumed to attach to one container. sdlc-agent therefore runs as 1 instance, which it already needs for its in-process role pools and `RunCapacity`. Push with the default (stop/start) strategy, not `--strategy rolling`.
- **To verify** (the Broadcom docs cover setup only): the `VCAP_SERVICES` shape and default mount path, any bind parameter for a mount path, file ownership as `vcap`, and whether the volume survives a restage. Probe before step 9: create the instance, bind it, then `cf ssh` and check `df -h`, `ls -ld` and `VCAP_SERVICES`.

### E. UI design proposals (Claude Design)

Before building the Angular UI, generate 3 contrasting proposals for the Run theater and Approval screens with `/design`. The directions:
1. "mission control": dark, telemetry.
2. "studio stage": avatars on a stage, speech bubbles.
3. "transit map": the pipeline as a line map with agents as trains.

All three use the same mock run data and avatar placeholders. The user picks one, and its tokens and layout drive the Angular build. Note: the `claude_design` MCP server failed to connect this session (403). Run `/design-login` before this step.

## Build order

1. ✅ Verify upstream (2026-12-03):
   - `./mvnw install -DskipTests` in acp-spring at HEAD `1ab688a` succeeded.
   - `CheckpointFeature` exists in `spring-ai-agent-checkpoint:0.8.0` on Maven Central.
2. ✅ A. Environment control in acp-spring (2026-12-03): PR https://github.com/spring-ai-community/spring-ai-acp-harness-client/pull/50 squash-merged to `main` as `4b73a7a` after CI passed.
3. Scaffold the `sdlc-agent` backend: identity, broker, workspace, role pools, pipeline graph, run events, SSE. Each slice ends with a green `./mvnw verify` and one commit.
   - ✅ 3a. Skeleton (2026-12-03):
     - pom: Boot 4.2.0, Spring AI 2.1.0, acp-spring 0.9.0-SNAPSHOT, spring-ai-agent 0.8.0 plus the checkpoint module, JGit, Flyway, Postgres.
     - acp-spring's `AcpAutoConfiguration` is excluded. The app declares its own runtime beans and binds `AcpProperties` as the template for the role settings.
     - `application.yaml` with a `cloud` profile.
     - Flyway V1: runs, run_events, checkpoints.
     - A context-load test. It runs on H2 in PostgreSQL mode, because Docker isn't running locally; switch to Testcontainers when it is.
   - 3b. `identity`:
     - Port `SecurityConfig` and the broker client.
     - `DelegationTokens` keyed by (principal, role); `RoleDelegations`.
     - Missing-grant detection; `/auth/status`.
   - 3c. `workspace` + `ticket`:
     - `WorkspaceVolume` (block storage);
     - `RunWorkspace` on JGit;
     - the GitHub REST client: issues and PRs, as the user.
   - 3d. `agents`:
     - `AgentRole`, `RolePools`, and the agent builders with `PRINCIPAL` set;
     - `agents/*.md`;
     - **pulled forward from step 4:** a `ScriptedAcpAgent` wire test showing the coder's NAMED session is reused across graph-cycle iterations.
   - 3e. `pipeline` + `deploy`: records, `PipelineGraph`, `PipelineRunner`, `RunCapacity`, `JdbcCheckpointStore`, `BitsController`.
   - 3f. `run`: `RunEventMapper` and the alerts, `RunRepository`, the SSE stream, `RunController`.
4. Wire tests with `ScriptedAcpAgent`. Cover:
   - the full graph including the review cycle (coder session reused, only findings sent);
   - parallel reviewers in separate sessions;
   - interrupt/resume of approve;
   - the principal on every turn;
   - per-role MCP servers.
5. C. cloud-foundry-mcp `pushApplicationFromSource`, and B. the broker target.
6. Media scripts, then generate avatars and voice lines.
7. E. Design proposals, then the user's choice.
8. Angular UI per the chosen design.
9. Deploy all three apps to CF, then an end-to-end run.

## Verification

- **acp-spring:** `./mvnw -pl spring-ai-acp-harness-client test` plus the new env test. `./mvnw spring-javaformat:apply` is clean.
- **sdlc-agent unit and wire tests:** `./mvnw test`. The graph tests use `ScriptedAcpAgent` and assert the exact prompts per turn, the cycle bound (max 3), resume after interrupt, and `PRINCIPAL` on parallel branches.
- **Live local run** (opt-in): run against a scratch GitHub repo with goose + codex installed locally and broker/Keycloak URLs. Confirm that:
  - the PR is opened by the user's account;
  - the agents' env lacks `OIDC_CLIENT_SECRET` (verified by a debug prompt `env | sort` in a test-only run);
  - the review loop fires on a seeded flaw.
- **cloud-foundry-mcp:** unit tests for the guardrails (rejected host, space and name prefix). A manual push of a sample Spring Boot repo zip via the MCP inspector with a user token.
- **UI:** Playwright CLI session (`playwright-cli -s=sdlc-ui open http://localhost:8080 --headed --persistent --browser=chrome`). Log in, start a run from an issue, watch the stage animations and voice alerts (with mute), open the deployed dev URL, and approve. Then confirm the PR link.
- **CF end-to-end:** `cf push` all three apps and run the same scenario. Check in `cf logs` that each MCP call reaches cloud-foundry-mcp with the user's token, and that the dev app lands in the allowed space and is deleted on cleanup.
