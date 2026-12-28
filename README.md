# SDLC Agent

A ticket goes in; a reviewed, deployed and approved pull request comes out.

SDLC Agent is a change pipeline of AI coding agents on Cloud Foundry. A coder implements a GitHub issue (or a free-text ticket), independent security and standards reviewers check each commit, findings go back to the coder until nothing is blocking, a deployer pushes the change to a dev space, and a human approves before the pull request opens. Every external action runs as the signed-in user.

> **Built with [Spring AI Agent](https://github.com/spring-projects-experimental/spring-ai-agent).** The pipeline is a Spring AI Agent graph, every stage is a Spring AI `Agent`, and the agents in other apps are called over A2A through Spring AI Agent's A2A modules. See [How it uses Spring AI Agent](#how-it-uses-spring-ai-agent).

![A run in progress: the security reviewer sends a HIGH finding back to the coder](docs/images/run-review-loop.png)

## The pipeline

```
ticket ─► Triage ─► Implement ─► Security review ┐
                       ▲         Standards review ┘─► Deploy (dev) ─► Approve ─► Pull request
                       └──── blocking findings ────┘
```

| Stage | Agent | What it does |
|---|---|---|
| Triage | chat model | Reads the issue and writes a plan of steps. |
| Implement | coder (OpenCode) | Makes the change in a clone of the repository, runs the build and the tests. The host commits as the user and pushes to an `sdlc/<run>` branch. |
| Review | security and standards reviewers (goose, read-only) | Review the commit in parallel against the organization's rules, kept as [skills in their own repository](https://github.com/cpage-pivotal/sdlc-standards). Findings cite a rule ID and a severity; HIGH and CRITICAL ones go back to the coder, up to `max-review-rounds` (3). |
| Deploy | deployer (goose + Cloud Foundry MCP) | Decides whether the repository is a deployable app and, if it is, pushes it to a dev space as `dev-<run>`, so the approver can try it. |
| Approve | you | Approve and open the PR, request changes (back to the coder with your note), or reject. The dev app and, on rejection, the branch are cleaned up. |

The coder doesn't get the standards skills on purpose: the reviewers are the ones who hold the change to them.

## Screenshots

**Start a run** from an open issue, or describe the change in your own words.

![The New run page, with an issue picked](docs/images/new-run.png)

**Watch it.** Each agent is on stage: the outer ring shows how much of its context is used, edges carry commits and findings, and voice lines announce the moments that matter (mute them from the header).

![The run once every stage is done, awaiting approval](docs/images/run-awaiting-approval.png)

**Who told whom**: the run as a conversation between the agents, from the ticket to your decision.

![The flow log of a run](docs/images/flow-log.png)

**Decide.** The approval page puts the diff, the findings (with what was fixed and in which round), the skills versions the review used and a link to the running dev app in one place.

![The approval page](docs/images/approval.png)

## Architecture

Each agent role runs in its own Cloud Foundry app (an *agent host*), reached from the orchestrator over [A2A](https://a2a-protocol.org). An agent's shell can only reach its own host, which holds no OIDC client secret, no database, and only the credentials its role needs.

```
                 browser (Keycloak login)
                        │
                ┌───────▼────────┐   Postgres
                │   sdlc-agent   │── runs, events, checkpoints
                │  orchestrator  │   triage chat model (Tanzu AI Models)
                │graph · UI · SSE│   broker: github (issues, diff, PR)
                └──┬─────┬─────┬─┘
        A2A + user │     │     │  bearer, over C2C TLS
         ┌─────────▼┐ ┌──▼──────────┐ ┌▼──────────────┐
         │sdlc-coder│ │sdlc-reviewer│ │ sdlc-deployer │
         │ OpenCode │ │ goose (r/o) │ │    goose      │
         │ volume   │ │             │ │ volume · bits │
         └────┬─────┘ └─────┬───────┘ └──┬────────┬───┘
              └──────┬──────┴────────────┘        │ MCP (the user's CF token)
                     ▼ mTLS, each host's identity ▼
            credential broker        cloud-foundry-mcp-server ──► CF API (dev-* apps)
```

- **Identity.** Users sign in with Keycloak (OIDC). The orchestrator passes the user's token to the hosts, which accept only tokens issued to it. Only users on an allow list of verified emails (`allowed-emails` in `vars.yaml`) can use the app; anyone else who signs in is refused. Hosts exchange that token with a credential broker for the user's GitHub and Cloud Foundry credentials, so clones, commits, pushes, deploys and pull requests are all done as the user. Before a run starts, the UI checks that the user has granted the broker every system the run needs.
- **Agents.** The hosts drive coding agents (goose, OpenCode) over ACP with [spring-ai-acp-harness-client](https://github.com/spring-ai-community/spring-ai-acp-harness-client). Their progress (plans, tool calls, context use) streams back over A2A to the orchestrator, then over SSE to the UI.
- **Orchestration.** The pipeline is a [Spring AI Agent](https://github.com/spring-projects-experimental/spring-ai-agent) graph with checkpoints in Postgres, so a run waiting for approval survives restarts.
- **Workspaces.** The coder and deployer keep their clones on block-storage volumes. Each run gets the JDK and Node versions its repository asks for.

### How it uses Spring AI Agent

[Spring AI Agent](https://github.com/spring-projects-experimental/spring-ai-agent) (`org.springframework.experimental.ai`, 0.8.1) gives Spring AI a common `Agent` abstraction, a graph to compose agents in, and checkpointing. This project is built on it from end to end:

| Spring AI Agent | Where it's used |
|---|---|
| `GraphAgent`, `AgentNodes` | The pipeline itself ([`PipelineGraph`](sdlc-orchestrator/src/main/java/org/tanzu/sdlc/pipeline/PipelineGraph.java)): triage → implement → reviews → deploy → approve → pull request, with the review loop as a graph edge. |
| `AgentNodes.parallel` with `SelectionPolicy.all()` | The security and standards reviews of a commit, run at once. |
| `InteractionRequiredException` and resume | The approval step: the run interrupts with the approval packet and resumes with the approver's decision. |
| `CheckpointFeature`, `CheckpointStore` | A `JdbcCheckpointStore` on Postgres, so a run waiting for approval outlives an orchestrator restart. |
| `ChatClientAgent` | Triage: a chat model turns the ticket into a plan. |
| `spring-ai-agent-a2a-client` (`A2ARemoteAgent`) | Each agent host appears in the graph as an ordinary `Agent` node, called over A2A. |
| `spring-ai-agent-a2a-server` (`ConvertingAgent`) | Each host serves its agent over A2A. |
| `AgentEvent`, `ModelFrameEvent`, `NodeEvent` | Agents' progress (plans, tool calls, context use) streamed to the UI. |

The coding agents themselves are Spring AI `Agent`s too: `AcpHarnessAgent`, from [spring-ai-acp-harness-client](https://github.com/spring-ai-community/spring-ai-acp-harness-client), drives goose or OpenCode over ACP. What the A2A modules don't cover yet (SSE streaming, the caller's identity on the server, forwarding progress events) is in `a2a-agent-bridge`, written to be proposed upstream.

### Modules

| Module | What it is |
|---|---|
| `sdlc-orchestrator` | Spring Boot app: the pipeline graph, GitHub, identity, the run API and SSE stream, and the Angular UI (`src/main/frontend`). |
| `sdlc-host` | Spring Boot app: one agent host, run as `sdlc-coder`, `sdlc-reviewer` or `sdlc-deployer` (`SDLC_HOST_ROLE`). What each role's agents run on is in `src/main/resources/roles`, and their instructions are in `src/main/resources/agents`. |
| `sdlc-contract` | The records the orchestrator and the hosts exchange (plans, findings, review reports, deploy results), and the names they share. |
| `a2a-agent-bridge` | What Spring AI Agent's A2A modules leave out: SSE streaming, the caller's identity on the server, and forwarding a run's progress events. |
| `sdlc-broker-client` | The hosts' client for the credential broker, authenticated with the CF instance identity (mTLS). |
| `sdlc-wire-tests` | End-to-end tests of the orchestrator and hosts together, with scripted agents, GitHub and broker. |

## Asking the agents

On the run page and the approval page, **S.A.N.T.A. asks** puts your questions to an agent by name, such as `@Kirti What triggered NG-DI-002?`, and shows the answer under the question. It works while the run goes on, waits for approval, or has failed.

- **Nothing reaches the pipeline.** The agent's session is forked (`session/fork`), the fork answers and is then deleted, whether it answered, was stopped or ran out of its 2 minutes. The agent never sees the question, and the run's log doesn't show it.
- **A fork can only read.** On goose it runs in `approve` mode, and the host refuses every tool call except reading the clone (`git show` and the like), loading a skill, and 13 named `cloud-foundry` tools that change nothing. On OpenCode it runs as an agent that has only `read`, `glob` and `grep`. If the mode doesn't take effect, the question isn't asked.
- **The deployer answers any time**, since the Cloud Foundry environment is there before it has deployed. Until then it answers in a temporary session.
- **The chat is kept with the run**, in a table of its own, and stays readable once the run is over.

## Running it

Requires Java 21. The Angular UI uses Node and npm (the Maven `frontend` profile installs its own).

### The UI, without any infrastructure

A mock of the orchestrator's API plays a scripted run (a rate-limit change with one round of review findings, a fix, a dev deploy, then the approval):

```shell
cd sdlc-orchestrator/src/main/frontend
npm install
npm run mock          # the mock API on :8090 (MOCK_SPEED=2 plays it twice as fast)
npm run start:mock    # in another terminal; open http://localhost:4200
```

The screenshots above come from it.

### Build and test

```shell
./mvnw verify                             # all modules, wire tests included
cd sdlc-orchestrator/src/main/frontend && npm test
```

The UI's tests and its mock read a run's events from [`mock/run-log.json`](sdlc-orchestrator/src/main/frontend/mock/run-log.json), which `RunLogContractTests` checks against the real pipeline. After changing an event, write the file again, then run the UI's tests:

```shell
./mvnw test -pl sdlc-orchestrator -am -Dtest=RunLogContractTests \
    -Dsurefire.failIfNoSpecifiedTests=false -Drun-log.write=true
```

### Deploy to Cloud Foundry

The full system needs:
- a Tanzu Platform for Cloud Foundry foundation with Tanzu AI Models (`ai-models`), Postgres and block storage;
- a Keycloak realm and a confidential client for the orchestrator (with the `offline_access` scope);
- the credential broker (`agent-credential-broker`) and `cloud-foundry-mcp-server`, deployed alongside it.

```shell
cf create-service postgres on-demand-postgres-db-small sdlc-db
cf create-service ai-models tanzu-all-models sdlc-models
cf create-service block-storage on-demand-10240 sdlc-coder-workspace
cf create-service block-storage on-demand-10240 sdlc-deployer-workspace

cp vars.yaml.example vars.yaml            # then fill it in; vars.yaml is gitignored
./mvnw -Pfrontend package -DskipTests
cf push --vars-file vars.yaml
./deploy/network-policies.sh              # container-to-container policies, after the first push
```

[`manifest.yml`](manifest.yml) explains each app's settings, including which model each agent runs and why the reviewer's differs from the coder's.

## Test targets

[`tools/test-target`](tools/test-target) holds two small apps the pipeline is tested on, [santas-workshop](https://github.com/cpage-pivotal/santas-workshop) (Spring Boot) and [santas-workshop-ng](https://github.com/cpage-pivotal/santas-workshop-ng) (Angular and Material 3), each with eight issues from a one-line fix to a change that should be sent back. What each issue tests is kept here rather than in those repositories, so the coder can't read the answer. `test-target.sh` puts a repository back to its baseline.

## Related

- [Spring AI Agent](https://github.com/spring-projects-experimental/spring-ai-agent): the agent abstraction, graph, checkpoints and A2A modules this project is built on.
- [sdlc-standards](https://github.com/cpage-pivotal/sdlc-standards): the organization's security and coding standards, as skills the reviewers and deployer load.
- [spring-ai-acp-harness-client](https://github.com/spring-ai-community/spring-ai-acp-harness-client): Spring AI client for ACP coding agents.
- [goose-supply-buildpack](https://github.com/cpage-pivotal/goose-supply-buildpack) and [opencode-supply-buildpack](https://github.com/cpage-pivotal/opencode-supply-buildpack): put the agents in the hosts' containers.
