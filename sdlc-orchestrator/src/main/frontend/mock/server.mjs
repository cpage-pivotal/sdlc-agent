// A stand-in for the orchestrator's API, to work on the UI without Keycloak, Postgres or the agent hosts:
// `npm run mock`, then `npm run start:mock` and open http://localhost:4200.
//
// It plays the design's mock run (acme/shop #42 "Rate-limit the checkout API", PLAN.md E) as the orchestrator
// streams it: one round of review that sends a HIGH finding back, a fix, both reviews clear, a dev deploy,
// then the approval. The decision endpoint goes on from there. MOCK_SPEED=2 plays it twice as fast.
//
// The events are the orchestrator's own: its test RunLogContractTests runs the pipeline and writes run-log.json.
// The other shapes are written here, after the orchestrator's (run.Run, run.ApprovalView, github.Comparison).

import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';

const PORT = Number(process.env.MOCK_PORT ?? 8090);
const SPEED = Number(process.env.MOCK_SPEED ?? 1);
const REPO = 'acme/shop';
const ISSUE_URL = 'https://github.com/acme/shop/issues/42';

/** The events of a run up to its approval (`opening`), and those that follow each decision. */
const LOG = JSON.parse(readFileSync(new URL('./run-log.json', import.meta.url), 'utf8'));
const completed = (events, stage, actor) =>
  events.findLast((e) => e.type === 'stage.completed' && e.data.stage === stage && (!actor || e.data.actor === actor))?.data;
const FILES = completed(LOG.opening, 'implement').details.files;
const ROUNDS = LOG.opening.at(-1).data.iteration;

const runs = new Map();

const plan = {
  repo: { fullName: REPO, cloneUrl: `https://github.com/${REPO}.git`, baseBranch: 'main' },
  title: 'Rate-limit the checkout API',
  summary: 'Limit checkout requests per user with a token bucket, and answer 429 with Retry-After.',
  steps: completed(LOG.opening, 'triage').details.steps,
  issueUrl: ISSUE_URL,
};

const skills = {
  SECURITY: [{ name: 'secure-coding', commit: '3f9a1c2b7d10e5f6a7b8c9d0e1f2a3b4c5d6e7f8' }],
  STANDARDS: [{ name: 'org-standards', commit: '8ae7aaf85bd1c2d3e4f5a6b7c8d9e0f1a2b3c4d5' }],
};
/** Seconds before each event, so that the run can be followed. */
function pause({ type, data }) {
  switch (type) {
    case 'text':
      return 1.2;
    case 'tool-call':
      return { pending: 0.8, in_progress: 0.4 }[data.status] ?? 1.4;
    case 'stage.started':
      return 0.4;
    case 'stage.completed':
      return 0.8;
    default:
      return 0;
  }
}

/**
 * A part of the log as this run's: its id, what its approver wrote (or didn't), and the rounds of changes it has
 * been through since the log's own.
 */
function events(part, run, comment = null) {
  const later = Math.max(0, run.iteration - ROUNDS);
  const own = (key, value) => {
    if (key === 'iteration') {
      return value && value + later;
    }
    if (typeof value !== 'string') {
      return value;
    }
    if (value === 'COMMENT') {
      return comment ?? undefined;
    }
    return (comment ? value.replace('COMMENT', () => comment) : value.replace(': COMMENT', ''))
      .replaceAll('RUN-ID', run.id)
      .replace(/^(coder|security|standards|deploy)-\d+-\d+$/, (id) => (later ? `${id}-${later}` : id));
  };
  return JSON.parse(JSON.stringify(LOG[part]), own);
}

const REVIEWERS = ['security', 'standards'];
const DECIDED = { APPROVED: 'approved', REJECTED: 'rejected', CHANGES_REQUESTED: 'changesRequested' };

function newRun(id, ticket) {
  const now = new Date().toISOString();
  const run = {
    id, owner: 'u-mock', repository: REPO, branch: `sdlc/${id}`, ticket, status: 'RUNNING', stage: null, iteration: 0,
    decision: null, pullRequest: null, deployUrl: null, failure: null, createdAt: now, updatedAt: now, title: ticket.title,
  };
  const entry = { run, events: [], played: [], steps: [], questions: [], clients: new Set(), timer: null };
  runs.set(id, entry);
  play(entry, events('opening', run));
  return entry;
}

function play(entry, steps) {
  Object.assign(entry, { played: [], steps });
  const next = () => {
    if (entry.steps.length === 0) {
      entry.timer = null;
      return;
    }
    const event = entry.steps[0];
    entry.steps = entry.steps.slice(1);
    entry.played.push(event);
    emit(entry, event.type, event.data);
    entry.timer = setTimeout(next, ((entry.steps.length > 0 ? pause(entry.steps[0]) : 0) * 1000) / SPEED);
  };
  entry.timer = setTimeout(next, (pause(steps[0]) * 1000) / SPEED);
}

function emit(entry, type, data) {
  const event = { seq: entry.events.length + 1, type, at: new Date().toISOString(), data };
  entry.events.push(event);
  const run = entry.run;
  run.updatedAt = event.at;
  if (type === 'status') {
    Object.assign(run, { status: data.status, stage: data.stage ?? run.stage, iteration: data.iteration,
      pullRequest: data.pullRequest ?? run.pullRequest, deployUrl: data.deployUrl ?? null, failure: data.failure ?? null });
  }
  if (type === 'stage.started' && !REVIEWERS.includes(data.actor)) {
    Object.assign(run, { stage: data.stage, iteration: data.iteration });
  }
  for (const client of entry.clients) {
    send(client, event);
  }
  if (type === 'status' && ['SUCCEEDED', 'REJECTED', 'DISCARDED'].includes(data.status)) {
    for (const client of entry.clients) {
      client.end();
    }
    entry.clients.clear();
  }
}

/** The run's questions come as named events without an id: they are no part of its log. */
function announce(entry, question) {
  for (const client of entry.clients) {
    client.write(`event: question\ndata: ${JSON.stringify(question)}\n\n`);
  }
}

function endQuestion(entry, question, status, answer) {
  if (question.status === 'ANSWERING') {
    Object.assign(question, { status, answer, answeredAt: new Date().toISOString() });
    announce(entry, question);
  }
}

const answers = {
  coder: 'A servlet filter runs before Spring MVC, so a limited request costs nothing further. An interceptor would have run after argument binding.',
  security: 'SEC-021. The first version read the key from `X-Forwarded-For`, which any client can set:\n\n```java\nString key = request.getHeader("X-Forwarded-For");\n```\n\nRound 1 keys on the signed-in user instead.',
  standards: '**STD-014**, in `RateLimitProperties.java` line 18: the default capacity `20` is a bare number.\n\n- It is only a MEDIUM, so it did not send the change back.\n- Naming it `DEFAULT_CAPACITY` would clear it.',
  deployer: 'Two apps are running in `sdlc-dev`:\n\n| App | Memory | Inst. | State |\n|---|---|---|---|\n| `dev-shop` | 1G | 1/1 | STARTED |\n| `cart-api` | 768M | 2/2 | STARTED |',
};

function send(response, event) {
  response.write(`id: ${event.seq}\ndata: ${JSON.stringify(event)}\n\n`);
}

function approvalView(entry) {
  const run = entry.run;
  const change = completed(entry.events, 'implement');
  const head = change.details.headSha;
  const deploy = completed(entry.events, 'deploy');
  const report = (kind) => {
    const { summary, details } = completed(entry.events, 'reviews', kind.toLowerCase());
    return { kind, headSha: head, findings: details.findings, summary, skills: skills[kind] };
  };
  return {
    packet: {
      plan,
      change: { branch: run.branch, headSha: head, files: change.details.files, summary: change.summary },
      iteration: run.iteration,
      verdict: { headSha: head, reports: [report('SECURITY'), report('STANDARDS')] },
      deploy: { deployed: true, ...deploy.details, reason: deploy.summary },
      deployFailure: null,
    },
    unresolved: false,
    blockingFindings: [],
    standards: ['secure-coding@3f9a1c2b7d10', 'org-standards@8ae7aaf85bd1'],
  };
}

const comparison = {
  base: 'main', head: completed(LOG.opening, 'implement').details.headSha, status: 'ahead', aheadBy: 2, behindBy: 0, totalCommits: 2,
  htmlUrl: `https://github.com/${REPO}/compare/main...sdlc/run`,
  files: [
    { filename: FILES[0], previousFilename: null, status: 'added', additions: 68, deletions: 0, patch: [
      '@@ -0,0 +1,68 @@',
      '+package com.acme.shop.checkout;',
      '+',
      '+class RateLimitFilter extends OncePerRequestFilter {',
      '+',
      '+  @Override',
      '+  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,',
      '+      FilterChain chain) throws ServletException, IOException {',
      '+    Principal principal = request.getUserPrincipal();',
      '+    String key = (principal != null) ? principal.getName() : request.getRemoteAddr();',
      '+    Bucket bucket = this.buckets.computeIfAbsent(key, this::newBucket);',
      '+    if (!bucket.tryConsume(1)) {',
      '+      response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());',
      '+      response.setHeader(HttpHeaders.RETRY_AFTER, retryAfter(bucket));',
      '+      return;',
      '+    }',
      '+    chain.doFilter(request, response);',
      '+  }',
      '+}'].join('\n') },
    { filename: FILES[1], previousFilename: null, status: 'added', additions: 24, deletions: 0, patch: [
      '@@ -0,0 +1,24 @@',
      '+@ConfigurationProperties("shop.rate-limit")',
      '+public record RateLimitProperties(@DefaultValue("20") int capacity,',
      '+    @DefaultValue("20") int refillPerMinute, @DefaultValue("/api/checkout") String paths) {',
      '+}'].join('\n') },
    { filename: 'src/main/java/com/acme/shop/checkout/CheckoutController.java', previousFilename: null, status: 'modified', additions: 0, deletions: 3, patch: [
      '@@ -27,9 +27,6 @@ class CheckoutController {',
      '   @PostMapping("/api/checkout")',
      '   ResponseEntity<Order> checkout(@RequestBody Cart cart, Principal principal) {',
      '-    // TODO: throttle repeated checkouts',
      '-    // (see #42)',
      '-',
      '     return ResponseEntity.ok(this.orders.place(cart, principal));'].join('\n') },
    { filename: FILES[2], previousFilename: null, status: 'modified', additions: 5, deletions: 0, patch: [
      '@@ -12,0 +13,5 @@',
      '+shop:',
      '+  rate-limit:',
      '+    capacity: 20',
      '+    refill-per-minute: 20',
      '+    paths: /api/checkout'].join('\n') },
    { filename: FILES[3], previousFilename: null, status: 'added', additions: 112, deletions: 0, patch: null },
  ],
};

const issues = [
  { repository: REPO, number: 42, title: 'Rate-limit the checkout API', body: 'Checkout gets hammered by retries.', htmlUrl: ISSUE_URL, author: 'grace', labels: ['enhancement'], updatedAt: new Date().toISOString() },
  { repository: REPO, number: 39, title: 'Cart total ignores coupons on sale items', body: '', htmlUrl: 'https://github.com/acme/shop/issues/39', author: 'ada', labels: ['bug'], updatedAt: new Date().toISOString() },
];

let counter = 0;
function nextId() {
  counter += 1;
  return `m${Date.now().toString(36).slice(-7)}${counter.toString(36).padStart(4, '0')}`.slice(0, 12);
}

function json(response, status, body) {
  response.writeHead(status, { 'Content-Type': 'application/json' });
  response.end(JSON.stringify(body));
}

function problem(response, status, code, detail) {
  json(response, status, { status, code, detail, title: code });
}

async function body(request) {
  let text = '';
  for await (const chunk of request) {
    text += chunk;
  }
  return text ? JSON.parse(text) : {};
}

newRun('k7q2m9x4p1za', { repo: plan.repo, title: plan.title, text: 'Checkout gets hammered by retries.', issueUrl: ISSUE_URL });

createServer(async (request, response) => {
  const url = new URL(request.url, `http://localhost:${PORT}`);
  const path = url.pathname;
  const method = request.method;
  let match;
  if (path === '/auth/status') {
    return json(response, 200, {
      authenticated: true,
      user: { id: 'u-mock', username: 'mock', displayName: 'Mock Approver', email: 'mock@example.com' },
      loginUrl: '/oauth2/authorization/sso', logoutUrl: '/logout', logoutForm: { parameter: '_csrf', token: 'mock' },
    });
  }
  if (path === '/api/github/user') {
    return problem(response, 403, 'github_401', 'GitHub answered 401 to GET /user: Requires authentication');
  }
  if (path === '/api/grants') {
    return json(response, 200, { brokerConfigured: false, systems: {}, grantUrl: null, ready: true });
  }
  if ((match = path.match(/^\/api\/github\/repos\/([^/]+)\/([^/]+)(\/issues)?$/))) {
    const fullName = `${match[1]}/${match[2]}`;
    if (match[3]) {
      return json(response, 200, fullName === REPO ? issues : []);
    }
    return json(response, 200, { fullName, defaultBranch: 'main', cloneUrl: `https://github.com/${fullName}.git`, htmlUrl: `https://github.com/${fullName}`, visibility: 'public', canPush: true });
  }
  if (path === '/api/runs' && method === 'GET') {
    return json(response, 200, [...runs.values()].map((e) => e.run).reverse());
  }
  if (path === '/api/runs' && method === 'POST') {
    const request_ = await body(request);
    const issue = issues.find((i) => i.number === request_.issue);
    const title = issue?.title ?? (request_.text ?? '').split('\n')[0].slice(0, 80);
    const entry = newRun(nextId(), { repo: { ...plan.repo, fullName: request_.repository }, title, text: issue?.body ?? request_.text, issueUrl: issue?.htmlUrl ?? null });
    return json(response, 201, entry.run);
  }
  if ((match = path.match(/^\/api\/runs\/([^/]+)\/questions\/([^/]+)$/)) && method === 'DELETE') {
    const entry = runs.get(match[1]);
    const question = entry?.questions.find((q) => q.id === match[2]);
    if (!question) {
      return problem(response, 404, 'question_not_found', `No question ${match[2]}`);
    }
    setTimeout(() => endQuestion(entry, question, 'STOPPED', 'Stopped before the agent answered.'), 500);
    response.writeHead(202);
    return response.end();
  }
  if ((match = path.match(/^\/api\/runs\/([^/]+)(\/[a-z]+)?$/))) {
    const entry = runs.get(match[1]);
    if (!entry) {
      return problem(response, 404, 'run_not_found', `No run ${match[1]}`);
    }
    const action = match[2] ?? '';
    if (action === '/events') {
      response.writeHead(200, { 'Content-Type': 'text/event-stream', 'Cache-Control': 'no-cache', Connection: 'keep-alive' });
      const after = Number(request.headers['last-event-id'] ?? url.searchParams.get('after') ?? 0);
      entry.events.filter((e) => e.seq > after).forEach((e) => send(response, e));
      if (['SUCCEEDED', 'REJECTED', 'DISCARDED'].includes(entry.run.status)) {
        return response.end();
      }
      entry.clients.add(response);
      request.on('close', () => entry.clients.delete(response));
      return;
    }
    if (action === '/questions') {
      if (method === 'GET') {
        return json(response, 200, entry.questions);
      }
      if (method === 'POST') {
        const { agent, question } = await body(request);
        const asked = { id: `q${entry.questions.length + 1}`, runId: entry.run.id, seq: entry.questions.length + 1, agent, question,
          status: 'ANSWERING', answer: null, askedAt: new Date().toISOString(), answeredAt: null };
        entry.questions.push(asked);
        announce(entry, asked);
        setTimeout(() => endQuestion(entry, asked, 'ANSWERED', answers[agent]), 4000 / SPEED);
        return json(response, 202, asked);
      }
    }
    if (action === '' && method === 'GET') {
      return json(response, 200, entry.run);
    }
    if (action === '/approval') {
      return entry.run.status === 'AWAITING_APPROVAL'
        ? json(response, 200, approvalView(entry))
        : problem(response, 409, 'not_awaiting_approval', 'The run is not waiting for a decision');
    }
    if (action === '/diff') {
      return json(response, 200, comparison);
    }
    if (action === '/decision' && method === 'POST') {
      const { kind, comment } = await body(request);
      if (entry.run.status !== 'AWAITING_APPROVAL') {
        return problem(response, 409, 'not_awaiting_approval', 'The run is not waiting for a decision');
      }
      if (kind === 'CHANGES_REQUESTED' && !comment?.trim()) {
        return problem(response, 400, 'invalid_request', 'Say what to change');
      }
      entry.run.status = 'RUNNING';
      entry.run.decision = { kind, comment: comment ?? null };
      play(entry, events(DECIDED[kind], entry.run, comment?.trim() || null));
      return json(response, 200, entry.run);
    }
    if (action === '/cancel' && method === 'POST') {
      clearTimeout(entry.timer);
      emit(entry, 'status', { status: 'CANCELLED', stage: entry.run.stage, iteration: entry.run.iteration });
      return json(response, 200, entry.run);
    }
    if (action === '/retry' && method === 'POST') {
      emit(entry, 'status', { status: 'RUNNING', stage: entry.run.stage, iteration: entry.run.iteration });
      // From the start of the stage it was at, as a checkpoint has it
      const stage = entry.played.findLastIndex((e) => e.type === 'stage.started' && !REVIEWERS.includes(e.data.actor));
      play(entry, [...entry.played, ...entry.steps].slice(Math.max(stage, 0)));
      return json(response, 200, entry.run);
    }
    if (action === '' && method === 'DELETE') {
      emit(entry, 'status', { status: 'DISCARDED', stage: entry.run.stage, iteration: entry.run.iteration });
      return json(response, 200, entry.run);
    }
  }
  return problem(response, 404, 'not_found', `${method} ${path}`);
}).listen(PORT, () => console.log(`Mock orchestrator API on http://localhost:${PORT} (speed ×${SPEED})`));
