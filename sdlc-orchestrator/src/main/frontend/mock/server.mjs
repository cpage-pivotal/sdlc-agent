// A stand-in for the orchestrator's API, to work on the UI without Keycloak, Postgres or the agent hosts:
// `npm run mock`, then `npm run start:mock` and open http://localhost:4200.
//
// It plays the design's mock run (acme/shop #42 "Rate-limit the checkout API", PLAN.md E) as the orchestrator
// would stream it: one round of review that sends a HIGH finding back, a fix, both reviews clear, a dev deploy,
// then the approval. The decision endpoint goes on from there. MOCK_SPEED=2 plays it twice as fast.
//
// The shapes are the orchestrator's (run.Run, run.RunActivity, run.ApprovalView, github.Comparison).

import { createServer } from 'node:http';

const PORT = Number(process.env.MOCK_PORT ?? 8090);
const SPEED = Number(process.env.MOCK_SPEED ?? 1);
const REPO = 'acme/shop';
const ISSUE_URL = 'https://github.com/acme/shop/issues/42';
const SHA1 = '5b07d13a9e4c2f1b8d6a0c3e5f7a9b1c2d3e4f50';
const SHA2 = '9c41e2a7b3d5f9e1c2a4b6d8f0e2c4a6b8d0f2e4';

const runs = new Map();
let toolIds = 0;

const plan = {
  repo: { fullName: REPO, cloneUrl: `https://github.com/${REPO}.git`, baseBranch: 'main' },
  title: 'Rate-limit the checkout API',
  summary: 'Limit checkout requests per user with a token bucket, and answer 429 with Retry-After.',
  steps: [
    'Token-bucket filter on /api/checkout',
    '429 with Retry-After when the bucket is empty',
    'Capacity and refill in configuration',
    'Tests for the limit and the reset',
  ],
  issueUrl: ISSUE_URL,
};

const sec021 = {
  kind: 'SECURITY', severity: 'HIGH', rule: 'SEC-021', file: 'src/main/java/com/acme/shop/checkout/RateLimitFilter.java',
  line: 41, title: 'Rate-limit key read from X-Forwarded-For',
  detail: 'Any client could send a new header per request and skip the limit. Key on the signed-in user.',
};
const std014 = {
  kind: 'STANDARDS', severity: 'MEDIUM', rule: 'STD-014', file: 'src/main/java/com/acme/shop/checkout/RateLimitProperties.java',
  line: 18, title: 'Default capacity is a magic number', detail: 'Name the default as a constant.',
};
const skills = {
  SECURITY: [{ name: 'secure-coding', commit: '3f9a1c2b7d10e5f6a7b8c9d0e1f2a3b4c5d6e7f8' }],
  STANDARDS: [{ name: 'org-standards', commit: '8ae7aaf85bd1c2d3e4f5a6b7c8d9e0f1a2b3c4d5' }],
};
const files1 = [
  'src/main/java/com/acme/shop/checkout/RateLimitFilter.java',
  'src/main/java/com/acme/shop/checkout/RateLimitProperties.java',
  'src/main/resources/application.yaml',
  'src/test/java/com/acme/shop/checkout/RateLimitFilterTests.java',
];

/** What each agent runs with (contract.AgentProfile), as the manifest sets the hosts up. */
const FLASH = 'nvidia/Qwen3.8-Flash-Next-NVFP4';
const profiles = {
  triage: { runtime: 'chat-client', model: FLASH, skills: [], mcpServers: [] },
  coder: { runtime: 'goose', model: FLASH, permissions: 'APPROVE', skills: [], mcpServers: [] },
  reviewer: {
    runtime: 'goose', model: 'Qwen/Qwen3.8-27B-FP8', mode: 'smart_approve', permissions: 'READ_ONLY',
    skills: ['security-review', 'org-standards'], skillsFrom: 'https://github.com/acme/sdlc-standards@main', mcpServers: [],
  },
  deployer: {
    runtime: 'goose', model: FLASH, permissions: 'APPROVE', skills: ['cf-dev-deploy'],
    skillsFrom: 'https://github.com/acme/sdlc-standards@main', mcpServers: ['cloud-foundry'],
  },
};
const profile = (actor, of = actor) => [0, 'agent.profile', { actor, profile: profiles[of] }];

/** [seconds after the previous step, type, data] */
function opening(id) {
  const app = `dev-shop-${id}`;
  return [
    [0, 'status', { status: 'RUNNING', iteration: 0 }],
    [0.3, 'stage.started', { stage: 'triage', actor: 'triage', iteration: 0 }],
    profile('triage'),
    [0, 'alert', { alert: 'started', actor: 'triage', message: 'Reading the ticket: Rate-limit the checkout API', details: { issueUrl: ISSUE_URL } }],
    [1.5, 'text', { actor: 'triage', text: 'A per-user token bucket in front of checkout, configurable, with tests.', reasoning: false }],
    [1.5, 'stage.completed', { stage: 'triage', actor: 'triage', summary: plan.title, details: { steps: plan.steps } }],
    ...coderTurn(0, SHA1, files1, 'Add a token-bucket rate limit to checkout', [
      'read_file CheckoutController.java', 'write RateLimitFilter.java', 'write RateLimitProperties.java',
      'edit application.yaml', 'write RateLimitFilterTests.java', './mvnw -q test',
    ], [9, 22, 31, 38, 44]),
    [0, 'alert', { alert: 'change_ready', actor: 'coder', message: `Pushed ${SHA1.slice(0, 7)} for review`, details: { headSha: SHA1, files: 4 } }],
    ...reviews(0, SHA1, [std014], [sec021]),
    [0.3, 'stage.started', { stage: 'implement', actor: 'coder', iteration: 1 }],
    ...coderTurn(1, SHA2, [files1[0], files1[3]], 'Key the bucket on the principal, not a header', [
      'read_file RateLimitFilter.java', 'edit RateLimitFilter.java', 'grep -rn X-Forwarded-For src', './mvnw -q test',
    ], [58, 66, 71, 74], true),
    [0, 'alert', { alert: 'fix_applied', actor: 'coder', message: `Pushed ${SHA2.slice(0, 7)} for round 1`, details: { headSha: SHA2, iteration: 1, files: 2 } }],
    ...reviews(1, SHA2, [std014], []),
    ...deployAndWait(1, app, id),
  ];
}

function coderTurn(round, sha, files, summary, tools, usage, started = false) {
  const steps = started ? [] : [[0.3, 'stage.started', { stage: 'implement', actor: 'coder', iteration: round }]];
  steps.push(profile('coder'));
  steps.push([0.6, 'plan', { actor: 'coder', entries: tools.slice(0, 4).map((content, i) => ({ content, status: i === 0 ? 'in_progress' : 'pending' })) }]);
  tools.forEach((title, i) => {
    const toolId = `coder-${round}-${i}-${(toolIds += 1)}`;
    steps.push([0.8, 'tool-call', { actor: 'coder', id: toolId, title, kind: title.startsWith('read') || title.startsWith('grep') ? 'read' : title.startsWith('./') ? 'execute' : 'edit', status: 'pending' }]);
    steps.push([0.4, 'tool-call', { actor: 'coder', id: toolId, status: 'in_progress' }]);
    steps.push([1.4, 'tool-call', { actor: 'coder', id: toolId, status: 'completed' }]);
    if (usage[i] !== undefined) {
      steps.push([0, 'usage', { actor: 'coder', contextUsed: Math.round(usage[i] * 1280), contextSize: 128000 }]);
    }
    steps.push([0, 'plan', { actor: 'coder', entries: tools.slice(0, 4).map((content, j) => ({ content, status: j <= i ? 'completed' : j === i + 1 ? 'in_progress' : 'pending' })) }]);
  });
  steps.push([0.5, 'text', { actor: 'coder', text: `${summary}. Tests pass.`, reasoning: false }]);
  steps.push([0.8, 'stage.completed', { stage: 'implement', actor: 'coder', summary, details: { headSha: sha, branch: 'sdlc/run', files } }]);
  return steps;
}

function reviews(round, sha, standards, security) {
  const tool = (actor, i, title) => [
    [0.5, 'tool-call', { actor, id: `${actor}-${round}-${i}`, title, kind: 'read', status: 'in_progress' }],
    [1.6, 'tool-call', { actor, id: `${actor}-${round}-${i}`, status: 'completed' }],
  ];
  const report = (actor, findings) => {
    const blocking = findings.filter((f) => f.severity === 'HIGH' || f.severity === 'CRITICAL');
    const rules = findings.map((f) => f.rule);
    const short = sha.slice(0, 7);
    const count = findings.length ? `${findings.length} ${findings.length === 1 ? 'finding' : 'findings'}${blocking.length ? `, ${blocking.length} blocking` : ''}` : 'No findings';
    return [
      [0.6, 'stage.completed', { stage: 'reviews', actor, summary: count, details: { headSha: sha, findings } }],
      [0, 'alert', blocking.length
        ? { alert: 'finding_raised', actor, message: `${count} in ${short}`, details: { findings: findings.length, blocking: blocking.length, rules } }
        : { alert: 'all_clear', actor, message: findings.length ? `Nothing blocking in ${short}; ${count}` : `Nothing to flag in ${short}`, details: { findings: findings.length, rules } }],
    ];
  };
  return [
    [0.4, 'stage.started', { stage: 'reviews', actor: 'pipeline', iteration: round }],
    [0, 'stage.started', { stage: 'reviews', actor: 'security', iteration: round }],
    [0, 'stage.started', { stage: 'reviews', actor: 'standards', iteration: round }],
    profile('security', 'reviewer'),
    profile('standards', 'reviewer'),
    [0.5, 'plan', { actor: 'security', entries: [
      { content: 'Where does the bucket key come from?', status: 'in_progress' },
      { content: 'Look for other trusted client headers', status: 'pending' },
      { content: 'The 429 response leaks nothing', status: 'pending' }] }],
    ...tool('standards', 0, 'read_file RateLimitProperties.java'),
    [0, 'usage', { actor: 'standards', contextUsed: 14000 + round * 8000, contextSize: 128000 }],
    ...tool('security', 0, 'read_file RateLimitFilter.java'),
    [0, 'usage', { actor: 'security', contextUsed: 16000 + round * 11000, contextSize: 128000 }],
    ...tool('standards', 1, 'read_file application.yaml'),
    ...report('standards', standards),
    [0, 'plan', { actor: 'security', entries: [
      { content: 'Where does the bucket key come from?', status: 'completed' },
      { content: 'Look for other trusted client headers', status: 'in_progress' },
      { content: 'The 429 response leaks nothing', status: 'pending' }] }],
    ...tool('security', 1, 'grep -rn getHeader src/main'),
    ...tool('security', 2, 'read_file CheckoutController.java'),
    ...report('security', security),
    [0, 'stage.completed', { stage: 'reviews', actor: 'pipeline', summary: '', details: { headSha: sha, blocking: security.length > 0 } }],
  ];
}

function deployAndWait(round, app, id) {
  const url = `https://${app}.apps.dev.example.com`;
  return [
    [0.4, 'stage.started', { stage: 'deploy', actor: 'deployer', iteration: round }],
    profile('deployer'),
    [0.6, 'tool-call', { actor: 'deployer', id: `deploy-${round}-0`, title: 'read_file pom.xml', kind: 'read', status: 'in_progress' }],
    [1.2, 'tool-call', { actor: 'deployer', id: `deploy-${round}-0`, status: 'completed' }],
    [0, 'usage', { actor: 'deployer', contextUsed: 9000, contextSize: 128000 }],
    [0.4, 'tool-call', { actor: 'deployer', id: `deploy-${round}-1`, title: `pushApplicationFromSource ${app}`, kind: 'execute', status: 'pending' }],
    [0.4, 'tool-call', { actor: 'deployer', id: `deploy-${round}-1`, status: 'in_progress' }],
    [5, 'tool-call', { actor: 'deployer', id: `deploy-${round}-1`, status: 'completed' }],
    [0, 'usage', { actor: 'deployer', contextUsed: 17000, contextSize: 128000 }],
    [0.6, 'stage.completed', { stage: 'deploy', actor: 'deployer', summary: 'A Spring Boot web app: deployed with 1G', details: { appName: app, url } }],
    [0, 'alert', { alert: 'deploy_succeeded', actor: 'deployer', message: `Running at ${url}`, details: { url, appName: app } }],
    [0.4, 'stage.started', { stage: 'approve', actor: 'approver', iteration: round }],
    [0.2, 'alert', { alert: 'awaiting_approval', actor: 'pipeline', message: 'Ready for your decision: Rate-limit the checkout API', details: { headSha: SHA2, unresolved: false, deployUrl: url } }],
    [0, 'status', { status: 'AWAITING_APPROVAL', stage: 'approve', iteration: round, deployUrl: url }],
  ];
}

function afterDecision(run, kind, comment) {
  const round = run.iteration;
  const done = [[0, 'decision', comment ? { kind, comment } : { kind }],
    [0.2, 'status', { status: 'RUNNING', stage: 'approve', iteration: round }],
    [0.2, 'stage.completed', { stage: 'approve', actor: 'approver', summary: kind, details: comment ? { comment } : {} }]];
  const cleanup = [
    [0.4, 'stage.started', { stage: 'cleanup', actor: 'pipeline', iteration: round }],
    [1.2, 'stage.completed', { stage: 'cleanup', actor: 'pipeline', summary: 'APPROVED', details: {} }],
  ];
  if (kind === 'APPROVED') {
    const pr = 'https://github.com/acme/shop/pull/57';
    return [...done,
      [0.4, 'stage.started', { stage: 'openPullRequest', actor: 'pipeline', iteration: round }],
      [1.5, 'stage.completed', { stage: 'openPullRequest', actor: 'pipeline', summary: 'APPROVED', details: { pullRequest: pr } }],
      [0, 'alert', { alert: 'pr_opened', actor: 'pipeline', message: 'Pull request #57 is open', details: { url: pr, number: 57, created: true } }],
      ...cleanup,
      [0.2, 'status', { status: 'SUCCEEDED', stage: 'cleanup', iteration: round, pullRequest: pr }]];
  }
  if (kind === 'REJECTED') {
    return [...done,
      [0, 'alert', { alert: 'rejected', actor: 'pipeline', message: comment ? `Rejected: ${comment}` : 'Rejected', details: comment ? { comment } : {} }],
      ...cleanup,
      [0.2, 'status', { status: 'REJECTED', stage: 'cleanup', iteration: round }]];
  }
  const sha = 'a1b2c3d4e5f60718293a4b5c6d7e8f9012345678';
  return [...done,
    [0, 'alert', { alert: 'changes_requested', actor: 'pipeline', message: `Changes requested: ${comment}`, details: { comment } }],
    [0.4, 'stage.started', { stage: 'implement', actor: 'coder', iteration: round }],
    ...coderTurn(round, sha, [files1[0]], 'Log the rejected key at debug level', ['edit RateLimitFilter.java', './mvnw -q test'], [62, 65], true),
    [0, 'alert', { alert: 'fix_applied', actor: 'coder', message: `Pushed ${sha.slice(0, 7)} for round ${round}`, details: { headSha: sha, iteration: round, files: 1 } }],
    ...reviews(round, sha, [std014], []),
    ...deployAndWait(round, `dev-shop-${run.id}`, run.id)];
}

function newRun(id, ticket) {
  const now = new Date().toISOString();
  const run = {
    id, owner: 'u-mock', repository: REPO, branch: `sdlc/${id}`, ticket, status: 'RUNNING', stage: null, iteration: 0,
    decision: null, pullRequest: null, deployUrl: null, failure: null, createdAt: now, updatedAt: now, title: ticket.title,
  };
  const entry = { run, events: [], questions: [], clients: new Set(), timer: null };
  runs.set(id, entry);
  play(entry, opening(id));
  return entry;
}

function play(entry, steps) {
  let i = 0;
  const next = () => {
    if (i >= steps.length) {
      entry.timer = null;
      return;
    }
    const [, type, data] = steps[i++];
    emit(entry, type, data);
    entry.timer = setTimeout(next, ((steps[i]?.[0] ?? 0) * 1000) / SPEED);
  };
  entry.timer = setTimeout(next, ((steps[0]?.[0] ?? 0) * 1000) / SPEED);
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
  if (type === 'stage.started' && data.actor !== 'security' && data.actor !== 'standards') {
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
  const head = [...entry.events].reverse().find((e) => e.type === 'stage.completed' && e.data.stage === 'implement')?.data.details.headSha ?? SHA2;
  const report = (kind, findings) => ({ kind, headSha: head, findings, summary: findings.length ? '1 finding' : 'No findings', skills: skills[kind] });
  return {
    packet: {
      plan,
      change: { branch: run.branch, headSha: head, files: files1, summary: 'Key the bucket on the principal, not a header' },
      iteration: run.iteration,
      verdict: { headSha: head, reports: [report('SECURITY', []), report('STANDARDS', [std014])] },
      deploy: { deployed: true, appName: `dev-shop-${run.id}`, url: run.deployUrl, reason: 'A Spring Boot web app: deployed with 1G' },
      deployFailure: null,
    },
    unresolved: false,
    blockingFindings: [],
    standards: ['secure-coding@3f9a1c2b7d10', 'org-standards@8ae7aaf85bd1'],
  };
}

const comparison = {
  base: 'main', head: SHA2, status: 'ahead', aheadBy: 2, behindBy: 0, totalCommits: 2,
  htmlUrl: `https://github.com/${REPO}/compare/main...sdlc/run`,
  files: [
    { filename: files1[0], previousFilename: null, status: 'added', additions: 68, deletions: 0, patch: [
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
    { filename: files1[1], previousFilename: null, status: 'added', additions: 24, deletions: 0, patch: [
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
    { filename: files1[2], previousFilename: null, status: 'modified', additions: 5, deletions: 0, patch: [
      '@@ -12,0 +13,5 @@',
      '+shop:',
      '+  rate-limit:',
      '+    capacity: 20',
      '+    refill-per-minute: 20',
      '+    paths: /api/checkout'].join('\n') },
    { filename: files1[3], previousFilename: null, status: 'added', additions: 112, deletions: 0, patch: null },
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
      play(entry, afterDecision(entry.run, kind, comment?.trim() || null));
      return json(response, 200, entry.run);
    }
    if (action === '/cancel' && method === 'POST') {
      clearTimeout(entry.timer);
      emit(entry, 'status', { status: 'CANCELLED', stage: entry.run.stage, iteration: entry.run.iteration });
      return json(response, 200, entry.run);
    }
    if (action === '/retry' && method === 'POST') {
      emit(entry, 'status', { status: 'RUNNING', stage: entry.run.stage, iteration: entry.run.iteration });
      play(entry, deployAndWait(entry.run.iteration, `dev-shop-${entry.run.id}`, entry.run.id));
      return json(response, 200, entry.run);
    }
    if (action === '' && method === 'DELETE') {
      emit(entry, 'status', { status: 'DISCARDED', stage: entry.run.stage, iteration: entry.run.iteration });
      return json(response, 200, entry.run);
    }
  }
  return problem(response, 404, 'not_found', `${method} ${path}`);
}).listen(PORT, () => console.log(`Mock orchestrator API on http://localhost:${PORT} (speed ×${SPEED})`));
